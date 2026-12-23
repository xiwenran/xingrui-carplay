package com.shilapi.xcertplay.xingrui.dvr

import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.trip.TripAtomicJsonStore
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Locale

/**
 * 60fps 记录仪手机局域网零拷贝秒看与原片下载服务（严格对齐安全五标尺）：
 * 1) 单次 128-bit 高熵随机 Token（仅驻留主进程内存，恒定时间比对）+ Host == "<boundIp>:<port>" 白名单防 DNS 重绑定；
 * 2) 零拷贝 HTTP 206 Partial Content Range 引擎（支持 Safari bytes=0-1 / bytes=start-end / bytes=start- / bytes=-suffix，
 *    底层 RandomAccessFile 定点 seek 流式输出，不将大视频读入 JVM 堆内存）；
 * 3) 双端对称 canonicalPath 前缀校验（防 ../ 与 symlink 逃逸）+ 跳过一切 . 开头隐藏目录与文件 +
 *    仅放行小写 .mp4/.ts/.jpg 纯媒体后缀白名单（严禁放行磁盘 .html/.js/.svg 防同源存储型 XSS）；
 * 4) 服务端硬夹紧目录扫描深度（<=4）与最大节点数（<=1000）；
 * 5) 内存渲染控制页对全部动态字段执行 HTML 实体转义 + 严格 CSP + 错误返回统一脱敏。
 */
class DvrLanStreamServer(
    private val dvrRootDir: File,
    private val boundHost: String,
    requestedPort: Int = 0,
    private val maxScanDepth: Int = DEFAULT_MAX_SCAN_DEPTH,
    private val maxScanNodes: Int = DEFAULT_MAX_SCAN_NODES,
    private val maxListItems: Int = DEFAULT_MAX_LIST_ITEMS,
    private val emptyDiagnosticHint: String = "",
) : NanoHTTPD(boundHost, requestedPort) {

    data class MediaItem(
        val relativePath: String,
        val fileName: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val extension: String,
        val lockedEvent: Boolean,
    )

    data class ByteRange(
        val start: Long,
        val end: Long,
    ) {
        val length: Long get() = end - start + 1L
    }

    sealed class RangeParseResult {
        data object NoRange : RangeParseResult()
        data class Satisfiable(val range: ByteRange) : RangeParseResult()
        data object Unsatisfiable : RangeParseResult()
    }

    private val sessionToken: String = generateSecureTokenHex(16) // 128-bit (32 hex)
    private val tokenBytes: ByteArray = sessionToken.toByteArray(Charsets.US_ASCII)

    fun galleryUrl(): String = "http://$boundHost:$listeningPort/dvr/$sessionToken"

    internal fun currentTokenForTest(): String = sessionToken

    override fun serve(session: IHTTPSession): Response {
        val expectedHost = "$boundHost:$listeningPort"
        val hostHeader = session.headers["host"]?.trim()?.lowercase(Locale.US)
        if (hostHeader != expectedHost.lowercase(Locale.US)) {
            return plainText(Response.Status.FORBIDDEN, "Forbidden host")
        }

        val method = session.method
        if (method != Method.GET && method != Method.HEAD) {
            return plainText(Response.Status.METHOD_NOT_ALLOWED, "Only GET/HEAD supported")
        }

        val rawUri = session.uri.orEmpty()
        val prefix = "/dvr/"
        if (!rawUri.startsWith(prefix)) {
            return plainText(Response.Status.NOT_FOUND, "Not Found")
        }

        val afterPrefix = rawUri.substring(prefix.length)
        val slashIdx = afterPrefix.indexOf('/')
        val candidateToken = if (slashIdx < 0) afterPrefix else afterPrefix.substring(0, slashIdx)
        if (!constantTimeTokenEquals(candidateToken)) {
            return plainText(Response.Status.FORBIDDEN, "Invalid token")
        }

        val subPath = if (slashIdx < 0) "" else afterPrefix.substring(slashIdx)
        return when {
            subPath.isEmpty() || subPath == "/" -> serveGalleryHtml(method == Method.HEAD)
            subPath == "/api/list" -> serveMediaListJson(method == Method.HEAD)
            subPath.startsWith("/media/") -> {
                val encodedRel = subPath.substring("/media/".length)
                serveMediaFile(session, encodedRel, headOnly = (method == Method.HEAD))
            }
            else -> plainText(Response.Status.NOT_FOUND, "Not Found")
        }
    }

    /** 严格双端 canonicalPath + 隐藏项跳过 + 纯媒体后缀小写白名单校验。 */
    internal fun resolveSafeMediaFile(encodedRelativePath: String): File? {
        if (encodedRelativePath.isEmpty() || encodedRelativePath.length > MAX_REL_PATH_CHARS) return null
        val decoded = runCatching {
            URLDecoder.decode(encodedRelativePath.replace("+", "%2B"), "UTF-8")
        }.getOrNull() ?: return null
        if (decoded.isEmpty() || '\u0000' in decoded || '\\' in decoded) return null
        val decodedLower = decoded.lowercase(Locale.US)
        if ("%2e" in decodedLower || "%2f" in decodedLower || "%5c" in decodedLower) return null

        val rawSegments = decoded.split('/')
        if (rawSegments.size > maxScanDepth + 1) return null
        for (seg in rawSegments) {
            if (seg.isEmpty() || seg == "." || seg == ".." || seg.startsWith(".")) return null
        }

        val fileNameLower = rawSegments.last().lowercase(Locale.US)
        val dotIdx = fileNameLower.lastIndexOf('.')
        if (dotIdx <= 0 || dotIdx == fileNameLower.lastIndex) return null
        val extLower = fileNameLower.substring(dotIdx + 1)
        // 严格纯媒体白名单：严禁放行磁盘 .html/.htm/.js/.svg 等任何脚本/文档文件防同源 XSS
        if (extLower !in ALLOWED_MEDIA_EXTENSIONS) return null

        val canonicalRoot = runCatching { dvrRootDir.canonicalFile }.getOrNull() ?: return null
        if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) return null
        val rootPrefix = ensureDirSuffix(canonicalRoot.path)

        val candidate = File(canonicalRoot, rawSegments.joinToString(File.separator))
        val canonicalTarget = runCatching { candidate.canonicalFile }.getOrNull() ?: return null

        // 双端对称 canonicalPath 前缀校验（彻底阻断 ../ 与目录内 symlink 逃逸）
        if (!canonicalTarget.path.startsWith(rootPrefix)) return null
        if (!canonicalTarget.exists() || !canonicalTarget.isFile) return null

        // 复核规范化后真实文件名后缀与每一级相对父目录，防止 symlink 指向磁盘 .html 或隐藏目录
        val canonicalExt = canonicalTarget.extension.lowercase(Locale.US)
        if (canonicalExt !in ALLOWED_MEDIA_EXTENSIONS) return null
        if (hasHiddenSegmentRelativeTo(canonicalRoot, canonicalTarget)) return null

        return canonicalTarget
    }

    /** 受深度与节点数硬上限保护的安全目录扫描，跳过一切隐藏项与非媒体文件。 */
    fun listSafeMediaFiles(): List<MediaItem> {
        val canonicalRoot = runCatching { dvrRootDir.canonicalFile }.getOrNull() ?: return emptyList()
        if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) return emptyList()
        val rootPrefix = ensureDirSuffix(canonicalRoot.path)

        val results = mutableListOf<MediaItem>()
        val queue = ArrayDeque<Pair<File, Int>>()
        val visitedDirs = HashSet<String>()
        queue.add(canonicalRoot to 0)
        visitedDirs.add(canonicalRoot.path)

        var nodesVisited = 0
        while (queue.isNotEmpty() && nodesVisited < maxScanNodes && results.size < maxListItems) {
            val (dir, depth) = queue.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull()?.sortedBy { it.name } ?: continue
            for (child in children) {
                if (nodesVisited >= maxScanNodes || results.size >= maxListItems) break
                nodesVisited++

                val name = child.name
                if (name.startsWith(".")) continue
                val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!childCanonical.path.startsWith(rootPrefix)) continue
                if (hasHiddenSegmentRelativeTo(canonicalRoot, childCanonical)) continue

                if (childCanonical.isDirectory) {
                    if (depth < maxScanDepth && visitedDirs.add(childCanonical.path)) {
                        queue.addLast(childCanonical to (depth + 1))
                    }
                } else if (childCanonical.isFile) {
                    val extLower = childCanonical.extension.lowercase(Locale.US)
                    if (extLower !in ALLOWED_MEDIA_EXTENSIONS) continue
                    val relPath = childCanonical.path.removePrefix(rootPrefix).replace(File.separatorChar, '/')
                    val locked = relPath.lowercase(Locale.US)
                        .startsWith("${AutoIncidentLocker.LOCKED_DIR_NAME.lowercase(Locale.US)}/")
                    results.add(
                        MediaItem(
                            relativePath = relPath,
                            fileName = childCanonical.name,
                            sizeBytes = childCanonical.length().coerceAtLeast(0L),
                            lastModifiedMs = childCanonical.lastModified(),
                            extension = extLower,
                            lockedEvent = locked,
                        ),
                    )
                }
            }
        }
        return results.sortedWith(
            compareByDescending<MediaItem> { it.lockedEvent }
                .thenByDescending { it.lastModifiedMs },
        )
    }

    private fun serveMediaFile(
        session: IHTTPSession,
        encodedRelativePath: String,
        headOnly: Boolean,
    ): Response {
        val file = resolveSafeMediaFile(encodedRelativePath)
            ?: return plainText(Response.Status.FORBIDDEN, "Forbidden media path")

        val totalLength = file.length()
        if (totalLength <= 0L) {
            return plainText(Response.Status.NOT_FOUND, "Empty media file")
        }

        val mime = mimeTypeForExtension(file.extension.lowercase(Locale.US))
        val downloadRequested = session.parameters["download"]?.firstOrNull() == "1"
        val rangeHeader = session.headers["range"]

        val parsedRange = parseByteRangeHeader(rangeHeader, totalLength)
        return when (parsedRange) {
            RangeParseResult.Unsatisfiable -> {
                plainText(STATUS_RANGE_NOT_SATISFIABLE, "Requested range not satisfiable").apply {
                    addHeader("Content-Range", "bytes */$totalLength")
                    addHeader("Accept-Ranges", "bytes")
                }
            }
            RangeParseResult.NoRange -> {
                val resp = if (headOnly) {
                    newFixedLengthResponse(Response.Status.OK, mime, "").apply {
                        addHeader("Content-Length", totalLength.toString())
                    }
                } else {
                    val stream = BoundedRandomAccessInputStream(file, 0L, totalLength)
                    newFixedLengthResponse(Response.Status.OK, mime, stream, totalLength)
                }
                applyMediaHeaders(resp, file.name, downloadRequested)
                resp
            }
            is RangeParseResult.Satisfiable -> {
                val r = parsedRange.range
                val resp = if (headOnly) {
                    newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, "").apply {
                        addHeader("Content-Length", r.length.toString())
                    }
                } else {
                    val stream = BoundedRandomAccessInputStream(file, r.start, r.length)
                    newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, stream, r.length)
                }
                resp.addHeader("Content-Range", "bytes ${r.start}-${r.end}/$totalLength")
                applyMediaHeaders(resp, file.name, downloadRequested)
                resp
            }
        }
    }

    private fun serveMediaListJson(headOnly: Boolean): Response {
        val items = listSafeMediaFiles()
        val json = TripAtomicJsonStore.encode(
            mapOf(
                "count" to items.size,
                "items" to items.map { item ->
                    mapOf(
                        "path" to item.relativePath,
                        "name" to item.fileName,
                        "sizeBytes" to item.sizeBytes,
                        "lastModifiedMs" to item.lastModifiedMs,
                        "ext" to item.extension,
                        "locked" to item.lockedEvent,
                    )
                },
            ),
        )
        val resp = if (headOnly) {
            newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", "")
        } else {
            newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json)
        }
        applyPageSecurityHeaders(resp)
        return resp
    }

    private fun serveGalleryHtml(headOnly: Boolean): Response {
        val items = listSafeMediaFiles()
        val listHtml = buildString {
            if (items.isEmpty()) {
                append("<p class=\"empty\">当前目录暂无可播放的 .mp4 / .ts / .jpg 录像文件。</p>")
                val safeHint = escapeHtml(LogSanitizer.sanitize(emptyDiagnosticHint.trim()))
                if (safeHint.isNotEmpty()) {
                    append("<p class=\"empty\">$safeHint</p>")
                }
            } else {
                for (item in items) {
                    val safeName = escapeHtml(item.fileName)
                    val safeRelEncoded = encodePathSegments(item.relativePath)
                    val mediaUrl = "/dvr/$sessionToken/media/$safeRelEncoded"
                    val downloadUrl = "$mediaUrl?download=1"
                    val isParkSnap = item.extension == "jpg" &&
                        item.relativePath.lowercase(Locale.US).startsWith("parkingsnapshots/")
                    val badge = when {
                        isParkSnap -> "<span class=\"badge park\">P 档车位四向留证</span>"
                        item.lockedEvent -> "<span class=\"badge locked\">自动锁存</span>"
                        else -> "<span class=\"badge\">普通分段</span>"
                    }
                    val sizeMb = String.format(Locale.US, "%.2f MB", item.sizeBytes / (1024.0 * 1024.0))
                    val safeMediaUrlAttr = escapeHtml(mediaUrl)
                    val safeDownloadUrlAttr = escapeHtml(downloadUrl)
                    append("<div class=\"item\">")
                    append("<div class=\"meta\">$badge <span class=\"name\">$safeName</span> <span class=\"size\">$sizeMb</span></div>")
                    if (isParkSnap) {
                        append("<img class=\"snap\" src=\"$safeMediaUrlAttr\" loading=\"lazy\" alt=\"$safeName\" />")
                    }
                    append("<div class=\"actions\">")
                    if (item.extension == "jpg") {
                        append("<a class=\"btn primary\" href=\"$safeMediaUrlAttr\">查看高清原图</a>")
                    } else {
                        append("<button class=\"btn primary\" data-src=\"$safeMediaUrlAttr\" data-name=\"$safeName\">60fps 秒看</button>")
                    }
                    append("<a class=\"btn\" href=\"$safeDownloadUrlAttr\">保存至手机</a>")
                    append("</div></div>")
                }
            }
        }

        val html = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width,initial-scale=1" />
            <title>星瑞记录仪 60fps 手机秒看</title>
            <style>
            body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#0e1116;color:#f5f7fa;margin:0;padding:18px;}
            .wrap{max-width:760px;margin:0 auto;}
            h1{font-size:20px;margin:0 0 12px;}
            video{width:100%;max-height:52vh;background:#000;border-radius:14px;margin-bottom:14px;}
            #now{font-size:13px;color:#98a4b8;margin-bottom:12px;word-break:break-all;}
            .item{background:#181d26;border:1px solid rgba(255,255,255,.1);border-radius:14px;padding:12px 14px;margin-bottom:10px;}
            .meta{display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin-bottom:8px;}
            .name{font-size:14px;font-weight:600;word-break:break-all;}
            .size{font-size:12px;color:#98a4b8;}
            .badge{font-size:11px;padding:2px 8px;border-radius:999px;background:#273042;color:#cfe0ff;}
            .badge.locked{background:#522026;color:#ff8a8a;}
            .badge.park{background:#153e28;color:#5ce085;}
            .snap{width:100%;border-radius:10px;margin:4px 0 10px;display:block;background:#000;}
            .actions{display:flex;gap:8px;}
            .btn{display:inline-block;padding:7px 12px;border-radius:999px;border:none;background:#262e3d;color:#f5f7fa;font-size:13px;text-decoration:none;cursor:pointer;}
            .btn.primary{background:#0a84ff;font-weight:600;}
            .empty{color:#98a4b8;font-size:14px;}
            </style>
            </head>
            <body>
            <div class="wrap">
              <h1>星瑞行车记录仪 · 60fps 局域网秒看</h1>
              <video id="player" controls playsinline preload="metadata"></video>
              <div id="now">请选择下方视频开始 206 零拷贝拖拽秒看</div>
              $listHtml
            </div>
            <script>
            const player = document.getElementById('player');
            const nowEl = document.getElementById('now');
            document.querySelectorAll('button[data-src]').forEach((btn) => {
              btn.addEventListener('click', () => {
                player.src = btn.getAttribute('data-src');
                nowEl.textContent = '正在播放：' + (btn.getAttribute('data-name') || '');
                player.play().catch(() => {});
              });
            });
            </script>
            </body>
            </html>
        """.trimIndent()

        val resp = if (headOnly) {
            newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", "")
        } else {
            newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
        }
        applyPageSecurityHeaders(resp)
        return resp
    }

    private fun applyMediaHeaders(response: Response, fileName: String, downloadRequested: Boolean) {
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Referrer-Policy", "no-referrer")
        response.addHeader("Content-Security-Policy", "default-src 'none'; sandbox")
        if (downloadRequested) {
            val safeDownloadName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            response.addHeader("Content-Disposition", "attachment; filename=\"$safeDownloadName\"")
        }
    }

    private fun applyPageSecurityHeaders(response: Response) {
        response.addHeader(
            "Content-Security-Policy",
            "default-src 'none'; media-src 'self'; img-src 'self' data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'",
        )
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Referrer-Policy", "no-referrer")
    }

    private fun plainText(status: Response.IStatus, text: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", LogSanitizer.sanitize(text)).apply {
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("Content-Security-Policy", "default-src 'none'")
            if (status.requestStatus >= 400) {
                addHeader("Connection", "close")
            }
        }

    private fun constantTimeTokenEquals(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        return MessageDigest.isEqual(tokenBytes, candidate.toByteArray(Charsets.US_ASCII))
    }

    private fun hasHiddenSegmentRelativeTo(root: File, target: File): Boolean {
        var cur: File? = target
        while (cur != null && cur != root) {
            if (cur.name.startsWith(".")) return true
            cur = cur.parentFile
        }
        return false
    }

    private fun ensureDirSuffix(path: String): String =
        if (path.endsWith(File.separator)) path else "$path${File.separator}"

    private fun encodePathSegments(relPath: String): String =
        relPath.split('/').joinToString("/") { seg ->
            java.net.URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }

    /**
     * 零拷贝有界流：直接 RandomAccessFile.seek(offset) 并最多输出 length 字节，
     * 严禁将整段 60fps MP4 拷贝至 ByteArray 堆内存。
     */
    private class BoundedRandomAccessInputStream(
        file: File,
        offset: Long,
        length: Long,
    ) : InputStream() {
        private val raf = RandomAccessFile(file, "r")
        private var remaining = length

        init {
            raf.seek(offset)
        }

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = raf.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = raf.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }

        override fun close() {
            runCatching { raf.close() }
        }
    }

    companion object {
        val ALLOWED_MEDIA_EXTENSIONS: Set<String> = setOf("mp4", "ts", "jpg")
        const val DEFAULT_MAX_SCAN_DEPTH = 4
        const val DEFAULT_MAX_SCAN_NODES = 1_000
        const val DEFAULT_MAX_LIST_ITEMS = 200
        private const val MAX_REL_PATH_CHARS = 512

        private val STATUS_RANGE_NOT_SATISFIABLE = object : Response.IStatus {
            override fun getRequestStatus(): Int = 416
            override fun getDescription(): String = "416 Range Not Satisfiable"
        }

        /** 解析 RFC 7233 单段 Range 头：支持 bytes=start-end / bytes=start- / bytes=-suffix。 */
        fun parseByteRangeHeader(rangeHeader: String?, totalLength: Long): RangeParseResult {
            if (rangeHeader.isNullOrBlank()) return RangeParseResult.NoRange
            if (totalLength <= 0L) return RangeParseResult.Unsatisfiable
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
                return RangeParseResult.Unsatisfiable
            }
            val spec = trimmed.substring(6).trim()
            if (spec.isEmpty() || ',' in spec) {
                return RangeParseResult.Unsatisfiable
            }
            val dash = spec.indexOf('-')
            if (dash < 0) return RangeParseResult.Unsatisfiable
            val startPart = spec.substring(0, dash).trim()
            val endPart = spec.substring(dash + 1).trim()

            return if (startPart.isEmpty()) {
                // bytes=-suffixLength
                val suffix = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (suffix <= 0L) return RangeParseResult.Unsatisfiable
                val start = (totalLength - suffix).coerceAtLeast(0L)
                RangeParseResult.Satisfiable(ByteRange(start = start, end = totalLength - 1L))
            } else {
                val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (start < 0L || start >= totalLength) return RangeParseResult.Unsatisfiable
                val end = if (endPart.isEmpty()) {
                    totalLength - 1L
                } else {
                    val parsedEnd = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                    if (parsedEnd < start) return RangeParseResult.Unsatisfiable
                    minOf(parsedEnd, totalLength - 1L)
                }
                RangeParseResult.Satisfiable(ByteRange(start = start, end = end))
            }
        }

        internal fun mimeTypeForExtension(extLower: String): String = when (extLower) {
            "mp4" -> "video/mp4"
            "ts" -> "video/mp2t"
            "jpg" -> "image/jpeg"
            else -> "application/octet-stream"
        }

        internal fun generateSecureTokenHex(byteLength: Int): String {
            val bytes = ByteArray(byteLength)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        internal fun escapeHtml(raw: String): String = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }
}
