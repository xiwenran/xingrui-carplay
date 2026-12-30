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
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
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
    private val extraVideoRoots: List<File> = emptyList(),
) : NanoHTTPD(boundHost, requestedPort) {

    data class MediaItem(
        val relativePath: String,
        val fileName: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val extension: String,
        val lockedEvent: Boolean,
        val category: String = if (lockedEvent) CATEGORY_LOCKED else CATEGORY_LOOP,
        val eventId: String? = null,
        val triggerReasons: List<String> = emptyList(),
        val dateGroup: String = "",
        val displayTitle: String = fileName,
        val usbRootIndex: Int? = null,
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
            subPath.startsWith("/usb/") -> {
                val rest = subPath.substring("/usb/".length)
                val idxSlash = rest.indexOf('/')
                val rootIdx = if (idxSlash > 0) rest.substring(0, idxSlash).toIntOrNull() else null
                val encodedRel = if (idxSlash > 0) rest.substring(idxSlash + 1) else ""
                if (rootIdx == null || rootIdx !in extraVideoRoots.indices) {
                    plainText(Response.Status.FORBIDDEN, "Forbidden media path")
                } else {
                    serveMediaFileFromRoot(
                        session = session,
                        rootDir = extraVideoRoots[rootIdx],
                        encodedRelativePath = encodedRel,
                        allowedExtensions = ALLOWED_USB_VIDEO_EXTENSIONS,
                        headOnly = (method == Method.HEAD),
                    )
                }
            }
            else -> plainText(Response.Status.NOT_FOUND, "Not Found")
        }
    }

    /** 严格双端 canonicalPath + 隐藏项跳过 + 纯媒体后缀小写白名单校验。 */
    internal fun resolveSafeMediaFile(encodedRelativePath: String): File? =
        resolveSafeMediaFileUnderRoot(dvrRootDir, encodedRelativePath, ALLOWED_MEDIA_EXTENSIONS)

    internal fun resolveSafeMediaFileUnderRoot(
        rootDir: File,
        encodedRelativePath: String,
        allowedExtensions: Set<String>,
    ): File? {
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
        if (extLower !in allowedExtensions) return null

        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull() ?: return null
        if (!canonicalRoot.exists() || !canonicalRoot.isDirectory) return null
        val rootPrefix = ensureDirSuffix(canonicalRoot.path)

        val candidate = File(canonicalRoot, rawSegments.joinToString(File.separator))
        val canonicalTarget = runCatching { candidate.canonicalFile }.getOrNull() ?: return null

        // 双端对称 canonicalPath 前缀校验（彻底阻断 ../ 与目录内 symlink 逃逸）
        if (!canonicalTarget.path.startsWith(rootPrefix)) return null
        if (!canonicalTarget.exists() || !canonicalTarget.isFile) return null

        // 复核规范化后真实文件名后缀与每一级相对父目录，防止 symlink 指向磁盘 .html 或隐藏目录
        val canonicalExt = canonicalTarget.extension.lowercase(Locale.US)
        if (canonicalExt !in allowedExtensions) return null
        if (hasHiddenSegmentRelativeTo(canonicalRoot, canonicalTarget)) return null

        return canonicalTarget
    }

    /**
     * 按类别分桶的安全目录扫描（彻底解决海量锁存目录挤爆前 200 条导致看不到行车循环与车位留证的问题）：
     * - 行车循环 / 紧急锁定 / 车位留证 / 外置 U 盘视频各自拥有独立配额，按最新修改时间倒序，绝不互相挤占；
     * - 严格执行双端 canonicalPath 前缀、跳过一切隐藏项与纯媒体后缀白名单。
     */
    fun listSafeMediaFiles(): List<MediaItem> {
        val canonicalRoot = runCatching { dvrRootDir.canonicalFile }.getOrNull()
        val loopItems = mutableListOf<MediaItem>()
        val lockedItems = mutableListOf<MediaItem>()
        val parkItems = mutableListOf<MediaItem>()
        val usbItems = mutableListOf<MediaItem>()

        if (canonicalRoot != null && canonicalRoot.exists() && canonicalRoot.isDirectory) {
            val rootPrefix = ensureDirSuffix(canonicalRoot.path)
            val lockedDirNameLower = AutoIncidentLocker.LOCKED_DIR_NAME.lowercase(Locale.US)
            val parkDirNameLower = DvrClipRepository.PARKING_SNAPSHOTS_DIR_NAME.lowercase(Locale.US)
            val eventReasonsCache = HashMap<String, List<String>>()

            val perCategoryCap = maxListItems.coerceAtLeast(1)
            val loopCap = minOf(perCategoryCap, DEFAULT_MAX_LOOP_ITEMS)
            val lockedCap = minOf(perCategoryCap, DEFAULT_MAX_LOCKED_ITEMS)
            val parkCap = minOf(perCategoryCap, DEFAULT_MAX_PARK_ITEMS)

            fun addDvrMediaFile(childCanonical: File, categoryHint: String? = null) {
                if (!childCanonical.path.startsWith(rootPrefix)) return
                if (hasHiddenSegmentRelativeTo(canonicalRoot, childCanonical)) return
                val extLower = childCanonical.extension.lowercase(Locale.US)
                if (extLower !in ALLOWED_MEDIA_EXTENSIONS) return
                val relPath = childCanonical.path.removePrefix(rootPrefix).replace(File.separatorChar, '/')
                val relLower = relPath.lowercase(Locale.US)
                val isLocked = categoryHint == CATEGORY_LOCKED || relLower.startsWith("$lockedDirNameLower/")
                val isPark = categoryHint == CATEGORY_PARK ||
                    (extLower == "jpg" && relLower.startsWith("$parkDirNameLower/")) ||
                    (extLower == "jpg" && !isLocked)
                val category = when {
                    isPark -> CATEGORY_PARK
                    isLocked -> CATEGORY_LOCKED
                    else -> CATEGORY_LOOP
                }
                val segments = relPath.split('/')
                val eventId = if (isLocked && segments.size >= 3) segments[1] else null
                val reasons = if (eventId != null) {
                    eventReasonsCache.getOrPut(eventId) {
                        readEventReasonLabelsQuietly(File(File(canonicalRoot, AutoIncidentLocker.LOCKED_DIR_NAME), eventId))
                    }
                } else {
                    emptyList()
                }
                val effectiveTs = DvrClipRepository.parseTimestampFromDvrName(childCanonical.name)
                    ?: childCanonical.lastModified()
                val item = MediaItem(
                    relativePath = relPath,
                    fileName = childCanonical.name,
                    sizeBytes = childCanonical.length().coerceAtLeast(0L),
                    lastModifiedMs = childCanonical.lastModified(),
                    extension = extLower,
                    lockedEvent = isLocked,
                    category = category,
                    eventId = eventId,
                    triggerReasons = reasons,
                    dateGroup = formatDateGroup(effectiveTs),
                    displayTitle = formatNaturalTitle(childCanonical.name, effectiveTs, category),
                )
                when (category) {
                    CATEGORY_LOCKED -> lockedItems.add(item)
                    CATEGORY_PARK -> parkItems.add(item)
                    else -> loopItems.add(item)
                }
            }

            val topChildren = runCatching { canonicalRoot.listFiles() }.getOrNull().orEmpty()
            var nodesVisited = 0
            val otherSubdirs = ArrayDeque<Pair<File, Int>>()
            val visitedDirs = HashSet<String>().apply { add(canonicalRoot.path) }

            // 1) 优先直扫根目录循环录像（按最新倒序，保证最新行车视频永远不会因扫描预算耗尽被漏掉）
            topChildren
                .filter { !it.name.startsWith(".") && it.isFile }
                .sortedByDescending { it.lastModified() }
                .forEach { child ->
                    if (nodesVisited < maxScanNodes && loopItems.size < loopCap) {
                        nodesVisited++
                        runCatching { child.canonicalFile }.getOrNull()?.let { addDvrMediaFile(it, CATEGORY_LOOP) }
                    }
                }

            // 2) 独立分桶扫 P 档车位留证照（最新优先）
            val parkDir = topChildren.firstOrNull { it.isDirectory && it.name.equals(DvrClipRepository.PARKING_SNAPSHOTS_DIR_NAME, true) }
            if (parkDir != null && !parkDir.name.startsWith(".")) {
                val parkCanonical = runCatching { parkDir.canonicalFile }.getOrNull()
                if (parkCanonical != null && parkCanonical.path.startsWith(rootPrefix) && visitedDirs.add(parkCanonical.path)) {
                    runCatching { parkCanonical.listFiles() }.getOrNull().orEmpty()
                        .filter { !it.name.startsWith(".") && it.isFile }
                        .sortedByDescending { it.lastModified() }
                        .forEach { snap ->
                            if (nodesVisited < maxScanNodes && parkItems.size < parkCap) {
                                nodesVisited++
                                runCatching { snap.canonicalFile }.getOrNull()?.let { addDvrMediaFile(it, CATEGORY_PARK) }
                            }
                        }
                }
            }

            // 3) 独立分桶扫紧急锁定事件目录（按事件目录名/时间倒序，避免 786 个历史目录把节点预算吃光）
            val lockedDir = topChildren.firstOrNull { it.isDirectory && it.name.equals(AutoIncidentLocker.LOCKED_DIR_NAME, true) }
            if (lockedDir != null && !lockedDir.name.startsWith(".")) {
                val lockedCanonical = runCatching { lockedDir.canonicalFile }.getOrNull()
                if (lockedCanonical != null && lockedCanonical.path.startsWith(rootPrefix) && visitedDirs.add(lockedCanonical.path)) {
                    val eventNodes = runCatching { lockedCanonical.listFiles() }.getOrNull().orEmpty()
                        .filter { !it.name.startsWith(".") }
                        .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
                    for (node in eventNodes) {
                        if (lockedItems.size >= lockedCap || nodesVisited >= maxScanNodes) break
                        val nodeCanonical = runCatching { node.canonicalFile }.getOrNull() ?: continue
                        if (!nodeCanonical.path.startsWith(rootPrefix)) continue
                        nodesVisited++
                        if (nodeCanonical.isFile) {
                            addDvrMediaFile(nodeCanonical, CATEGORY_LOCKED)
                        } else if (nodeCanonical.isDirectory && visitedDirs.add(nodeCanonical.path)) {
                            runCatching { nodeCanonical.listFiles() }.getOrNull().orEmpty()
                                .filter { !it.name.startsWith(".") && it.isFile }
                                .sortedByDescending { it.lastModified() }
                                .forEach { seg ->
                                    if (lockedItems.size < lockedCap && nodesVisited < maxScanNodes) {
                                        nodesVisited++
                                        runCatching { seg.canonicalFile }.getOrNull()?.let { addDvrMediaFile(it, CATEGORY_LOCKED) }
                                    }
                                }
                        }
                    }
                }
            }

            // 4) 兼容其他合法子目录（如外部测试构造的子目录结构）
            topChildren
                .filter { !it.name.startsWith(".") && it.isDirectory }
                .sortedBy { it.name }
                .forEach { sub ->
                    val subCanonical = runCatching { sub.canonicalFile }.getOrNull() ?: return@forEach
                    if (subCanonical.path.startsWith(rootPrefix) && visitedDirs.add(subCanonical.path)) {
                        otherSubdirs.addLast(subCanonical to 1)
                    }
                }
            while (otherSubdirs.isNotEmpty() && nodesVisited < maxScanNodes && loopItems.size < loopCap) {
                val (dir, depth) = otherSubdirs.removeFirst()
                val children = runCatching { dir.listFiles() }.getOrNull()?.sortedByDescending { it.lastModified() } ?: continue
                for (child in children) {
                    if (nodesVisited >= maxScanNodes || loopItems.size >= loopCap) break
                    if (child.name.startsWith(".")) continue
                    val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (!childCanonical.path.startsWith(rootPrefix)) continue
                    if (hasHiddenSegmentRelativeTo(canonicalRoot, childCanonical)) continue
                    nodesVisited++
                    if (childCanonical.isDirectory) {
                        if (depth < maxScanDepth && visitedDirs.add(childCanonical.path)) {
                            otherSubdirs.addLast(childCanonical to (depth + 1))
                        }
                    } else if (childCanonical.isFile) {
                        addDvrMediaFile(childCanonical)
                    }
                }
            }
        }

        // 5) 外置 U 盘普通视频独立分桶（不混入记录仪，受深度与纯媒体白名单严格保护）
        if (extraVideoRoots.isNotEmpty()) {
            val usbCap = minOf(maxListItems.coerceAtLeast(1), DEFAULT_MAX_USB_ITEMS)
            val seenUsbPaths = HashSet<String>()
            extraVideoRoots.forEachIndexed { rootIdx, rootDir ->
                if (usbItems.size >= usbCap) return@forEachIndexed
                val cRoot = runCatching { rootDir.canonicalFile }.getOrNull() ?: return@forEachIndexed
                if (!cRoot.exists() || !cRoot.isDirectory) return@forEachIndexed
                val rPrefix = ensureDirSuffix(cRoot.path)
                val q = ArrayDeque<Pair<File, Int>>()
                val visited = HashSet<String>().apply { add(cRoot.path) }
                q.add(cRoot to 0)
                var visitedCount = 0
                while (q.isNotEmpty() && visitedCount < 400 && usbItems.size < usbCap) {
                    val (dir, depth) = q.removeFirst()
                    val children = runCatching { dir.listFiles() }.getOrNull()?.sortedByDescending { it.lastModified() } ?: continue
                    for (child in children) {
                        if (visitedCount >= 400 || usbItems.size >= usbCap) break
                        val name = child.name
                        if (name.startsWith(".")) continue
                        val cChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
                        if (!cChild.path.startsWith(rPrefix)) continue
                        if (hasHiddenSegmentRelativeTo(cRoot, cChild)) continue
                        visitedCount++
                        if (cChild.isDirectory) {
                            if (depth < 3 && name.lowercase(Locale.US) !in SKIPPED_USB_DIR_NAMES && visited.add(cChild.path)) {
                                q.addLast(cChild to (depth + 1))
                            }
                        } else if (cChild.isFile) {
                            val extLower = cChild.extension.lowercase(Locale.US)
                            if (extLower !in ALLOWED_USB_VIDEO_EXTENSIONS) continue
                            if (cChild.name.startsWith("dvr_", ignoreCase = true)) continue
                            if (!seenUsbPaths.add(cChild.path)) continue
                            val relPath = cChild.path.removePrefix(rPrefix).replace(File.separatorChar, '/')
                            val ts = cChild.lastModified()
                            usbItems.add(
                                MediaItem(
                                    relativePath = relPath,
                                    fileName = cChild.name,
                                    sizeBytes = cChild.length().coerceAtLeast(0L),
                                    lastModifiedMs = ts,
                                    extension = extLower,
                                    lockedEvent = false,
                                    category = CATEGORY_USB,
                                    dateGroup = formatDateGroup(ts),
                                    displayTitle = cChild.nameWithoutExtension.take(36).ifBlank { cChild.name },
                                    usbRootIndex = rootIdx,
                                ),
                            )
                        }
                    }
                }
            }
        }

        val sortedLoop = loopItems.sortedByDescending { it.lastModifiedMs }
        val sortedLocked = lockedItems.sortedByDescending { it.lastModifiedMs }
        val sortedPark = parkItems.sortedByDescending { it.lastModifiedMs }
        val sortedUsb = usbItems.sortedByDescending { it.lastModifiedMs }

        return (sortedLocked + sortedLoop + sortedPark + sortedUsb).take(maxListItems.coerceAtLeast(1) * 4)
    }

    private fun readEventReasonLabelsQuietly(eventDir: File): List<String> {
        val metaFile = File(eventDir, "event_meta.json")
        if (!metaFile.exists() || !metaFile.isFile || metaFile.length() > 16_384L) return emptyList()
        val text = runCatching { metaFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val reasonsBlock = Regex("\"reasons\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.getOrNull(1) ?: return emptyList()
        return Regex("\"([A-Z0-9_]+)\"")
            .findAll(reasonsBlock)
            .map { match ->
                when (match.groupValues[1]) {
                    "HARD_BRAKE" -> "急刹"
                    "ABS_ACTIVE" -> "ABS 防抱死"
                    "TCS_ACTIVE" -> "防滑介入"
                    "SHARP_STEER" -> "急转向"
                    "MANUAL_LOCK" -> "手动锁存"
                    else -> match.groupValues[1]
                }
            }
            .distinct()
            .toList()
    }

    private fun formatDateGroup(epochMs: Long): String {
        if (epochMs <= 0L) return "未知日期"
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochMs))
    }

    private fun formatNaturalTitle(fileName: String, epochMs: Long, category: String): String {
        if (category == CATEGORY_USB) return fileName.substringBeforeLast('.').ifBlank { fileName }
        if (epochMs <= 0L) return fileName
        val hhmmss = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(epochMs))
        val mmdd = SimpleDateFormat("MM-dd", Locale.US).format(Date(epochMs))
        return when (category) {
            CATEGORY_PARK -> "$mmdd $hhmmss 车位留证"
            CATEGORY_LOCKED -> "$mmdd $hhmmss"
            else -> "$mmdd $hhmmss"
        }
    }

    private fun mediaUrlFor(item: MediaItem): String {
        val safeRelEncoded = encodePathSegments(item.relativePath)
        return if (item.usbRootIndex != null) {
            "/dvr/$sessionToken/usb/${item.usbRootIndex}/$safeRelEncoded"
        } else {
            "/dvr/$sessionToken/media/$safeRelEncoded"
        }
    }

    private fun serveMediaFile(
        session: IHTTPSession,
        encodedRelativePath: String,
        headOnly: Boolean,
    ): Response = serveMediaFileFromRoot(
        session = session,
        rootDir = dvrRootDir,
        encodedRelativePath = encodedRelativePath,
        allowedExtensions = ALLOWED_MEDIA_EXTENSIONS,
        headOnly = headOnly,
    )

    private fun serveMediaFileFromRoot(
        session: IHTTPSession,
        rootDir: File,
        encodedRelativePath: String,
        allowedExtensions: Set<String>,
        headOnly: Boolean,
    ): Response {
        val file = resolveSafeMediaFileUnderRoot(rootDir, encodedRelativePath, allowedExtensions)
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
                "countsByCategory" to mapOf(
                    CATEGORY_LOOP to items.count { it.category == CATEGORY_LOOP },
                    CATEGORY_LOCKED to items.count { it.category == CATEGORY_LOCKED },
                    CATEGORY_PARK to items.count { it.category == CATEGORY_PARK },
                    CATEGORY_USB to items.count { it.category == CATEGORY_USB },
                ),
                "items" to items.map { item ->
                    mapOf(
                        "path" to item.relativePath,
                        "url" to mediaUrlFor(item),
                        "name" to item.fileName,
                        "title" to item.displayTitle,
                        "sizeBytes" to item.sizeBytes,
                        "lastModifiedMs" to item.lastModifiedMs,
                        "ext" to item.extension,
                        "locked" to item.lockedEvent,
                        "category" to item.category,
                        "eventId" to (item.eventId ?: ""),
                        "reasons" to item.triggerReasons,
                        "dateGroup" to item.dateGroup,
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
        val loopItems = items.filter { it.category == CATEGORY_LOOP }
        val lockedItems = items.filter { it.category == CATEGORY_LOCKED }
        val parkItems = items.filter { it.category == CATEGORY_PARK }
        val usbItems = items.filter { it.category == CATEGORY_USB }

        // 紧急锁定按 eventId 聚合，避免同一事件下多个文件铺满列表
        val lockedGroups = linkedMapOf<String, MutableList<MediaItem>>()
        for (it in lockedItems) {
            val key = it.eventId ?: it.relativePath
            lockedGroups.getOrPut(key) { mutableListOf() }.add(it)
        }

        val allDates = items.mapNotNull { it.dateGroup.takeIf { d -> d.isNotBlank() && d != "未知日期" } }
            .distinct()
            .sortedDescending()

        val defaultTab = when {
            loopItems.isNotEmpty() -> CATEGORY_LOOP
            lockedGroups.isNotEmpty() -> CATEGORY_LOCKED
            parkItems.isNotEmpty() -> CATEGORY_PARK
            usbItems.isNotEmpty() -> CATEGORY_USB
            else -> CATEGORY_LOOP
        }

        fun renderVideoCard(item: MediaItem, badgeHtml: String, isQuad: Boolean): String {
            val safeTitle = escapeHtml(item.displayTitle)
            val safeName = escapeHtml(item.fileName)
            val mediaUrl = mediaUrlFor(item)
            val downloadUrl = "$mediaUrl?download=1"
            val sizeMb = String.format(Locale.US, "%.1f MB", item.sizeBytes / (1024.0 * 1024.0))
            val safeMediaAttr = escapeHtml(mediaUrl)
            val safeDlAttr = escapeHtml(downloadUrl)
            val safeDateAttr = escapeHtml(item.dateGroup)
            return buildString {
                append("<div class=\"card\" data-cat=\"${item.category}\" data-date=\"$safeDateAttr\">")
                append("<div class=\"row-top\">$badgeHtml<span class=\"title\">$safeTitle</span><span class=\"size\">$sizeMb</span></div>")
                append("<div class=\"sub\">$safeName</div>")
                append("<div class=\"actions\">")
                append("<button class=\"btn primary\" data-src=\"$safeMediaAttr\" data-name=\"$safeTitle\" data-quad=\"${if (isQuad) "1" else "0"}\">60fps 秒看</button>")
                append("<a class=\"btn\" href=\"$safeDlAttr\">存到手机</a>")
                append("</div></div>")
            }
        }

        val loopHtml = buildString {
            if (loopItems.isEmpty()) {
                append("<p class=\"empty\">暂无行车循环录像片段。</p>")
            } else {
                loopItems.groupBy { it.dateGroup }.forEach { (date, group) ->
                    append("<div class=\"date-hdr\" data-date=\"${escapeHtml(date)}\">${escapeHtml(date)} · ${group.size} 段</div>")
                    group.forEach { item ->
                        append(renderVideoCard(item, "<span class=\"badge loop\">行车循环</span>", isQuad = true))
                    }
                }
            }
        }

        val lockedHtml = buildString {
            if (lockedGroups.isEmpty()) {
                append("<p class=\"empty\">暂无紧急锁定事件（仅真正急刹 ≥0.65g / ABS / 防滑介入时自动锁定）。</p>")
            } else {
                for ((evtKey, group) in lockedGroups) {
                    val first = group.first()
                    val reasons = first.triggerReasons.ifEmpty { listOf("紧急锁定") }
                    val badges = reasons.joinToString(" ") { r ->
                        "<span class=\"badge locked\">${escapeHtml(r)}</span>"
                    }
                    val totalMb = String.format(Locale.US, "%.1f MB", group.sumOf { it.sizeBytes } / (1024.0 * 1024.0))
                    val safeDateAttr = escapeHtml(first.dateGroup)
                    val safeEvtTitle = escapeHtml(first.displayTitle)
                    val safeEvtId = escapeHtml(evtKey)
                    append("<div class=\"card evt-card\" data-cat=\"locked\" data-date=\"$safeDateAttr\">")
                    append("<div class=\"row-top\">$badges<span class=\"title\">$safeEvtTitle</span><span class=\"size\">${group.size}段 · $totalMb</span></div>")
                    append("<div class=\"sub\">事件编号：$safeEvtId</div>")
                    append("<div class=\"seg-list\">")
                    group.forEachIndexed { idx, seg ->
                        val mUrl = escapeHtml(mediaUrlFor(seg))
                        val dUrl = escapeHtml("${mediaUrlFor(seg)}?download=1")
                        val segName = escapeHtml(seg.fileName)
                        val label = if (group.size > 1) "第 ${idx + 1} 段 · 60fps 秒看" else "60fps 秒看"
                        append("<div class=\"seg-row\">")
                        append("<button class=\"btn primary\" data-src=\"$mUrl\" data-name=\"$safeEvtTitle ($segName)\" data-quad=\"1\">$label</button>")
                        append("<a class=\"btn\" href=\"$dUrl\">保存</a>")
                        append("</div>")
                    }
                    append("</div></div>")
                }
            }
        }

        val parkHtml = buildString {
            if (parkItems.isEmpty()) {
                append("<p class=\"empty\">暂无 P 档四向车位留证照片。</p>")
            } else {
                append("<div class=\"snap-grid\">")
                for (item in parkItems) {
                    val mUrl = escapeHtml(mediaUrlFor(item))
                    val dUrl = escapeHtml("${mediaUrlFor(item)}?download=1")
                    val title = escapeHtml(item.displayTitle)
                    val safeDateAttr = escapeHtml(item.dateGroup)
                    append("<div class=\"snap-card\" data-cat=\"park\" data-date=\"$safeDateAttr\">")
                    append("<a href=\"$mUrl\"><img class=\"snap\" src=\"$mUrl\" loading=\"lazy\" alt=\"$title\" /></a>")
                    append("<div class=\"snap-foot\"><span class=\"snap-title\">$title</span><a class=\"btn\" href=\"$dUrl\">存图</a></div>")
                    append("</div>")
                }
                append("</div>")
            }
        }

        val usbHtml = buildString {
            if (usbItems.isEmpty()) {
                append("<p class=\"empty\">未检测到外置 U 盘普通 MP4/TS 视频（把电影放入 U 盘任意文件夹即可在此单独归栏查看）。</p>")
            } else {
                usbItems.forEach { item ->
                    append(renderVideoCard(item, "<span class=\"badge usb\">U 盘视频</span>", isQuad = false))
                }
            }
        }

        val datePillsHtml = buildString {
            if (allDates.size > 1) {
                append("<div class=\"dates\" id=\"dateBar\">")
                append("<button class=\"pill active\" data-date=\"ALL\">全部日期</button>")
                allDates.take(10).forEach { d ->
                    val sd = escapeHtml(d)
                    append("<button class=\"pill\" data-date=\"$sd\">$sd</button>")
                }
                append("</div>")
            }
        }

        val emptyHintHtml = if (items.isEmpty() && emptyDiagnosticHint.isNotBlank()) {
            "<p class=\"empty\">${escapeHtml(LogSanitizer.sanitize(emptyDiagnosticHint.trim()))}</p>"
        } else {
            ""
        }

        val html = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
            <title>星瑞记录仪 · 手机分类快传</title>
            <style>
            :root{--bg:#0b0d12;--card:#161b24;--line:rgba(255,255,255,.09);--txt:#f4f7fb;--sub:#8f9bb0;--blue:#0a84ff;--red:#ff5e66;--green:#32d74b;--purple:#bf5af2;}
            *{box-sizing:border-box;}
            body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:var(--bg);color:var(--txt);margin:0;padding:0 0 32px;}
            .wrap{max-width:820px;margin:0 auto;padding:12px 14px;}
            .hdr{display:flex;justify-content:space-between;align-items:baseline;margin-bottom:10px;}
            h1{font-size:18px;margin:0;letter-spacing:.2px;}
            .stat{font-size:12px;color:var(--sub);}
            .sticky-player{position:sticky;top:0;z-index:20;background:rgba(11,13,18,.94);backdrop-filter:blur(12px);padding:8px 0 10px;border-bottom:1px solid var(--line);margin-bottom:12px;}
            .stage{position:relative;width:100%;aspect-ratio:16/9;background:#000;border-radius:14px;overflow:hidden;border:1px solid var(--line);}
            video{width:100%;height:100%;object-fit:contain;background:#000;transform-origin:0 0;transition:transform .18s ease;}
            .stage.v-front video{object-fit:fill;transform:scale(2) translate(0%,0%);}
            .stage.v-rear video{object-fit:fill;transform:scale(2) translate(-50%,0%);}
            .stage.v-left video{object-fit:fill;transform:scale(2) translate(0%,-50%);}
            .stage.v-right video{object-fit:fill;transform:scale(2) translate(-50%,-50%);}
            .ctrl-bar{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:6px;margin-top:8px;}
            .seg-ctrl{display:flex;gap:4px;flex-wrap:wrap;}
            .chip{border:1px solid var(--line);background:#1b2230;color:var(--txt);border-radius:999px;padding:5px 10px;font-size:12px;cursor:pointer;}
            .chip.active{background:var(--blue);border-color:var(--blue);font-weight:600;}
            #now{font-size:12px;color:var(--sub);margin-top:6px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
            .tabs{display:grid;grid-template-columns:repeat(4,1fr);gap:6px;margin-bottom:10px;}
            .tab{border:1px solid var(--line);background:var(--card);color:var(--sub);border-radius:12px;padding:9px 4px;font-size:13px;font-weight:600;cursor:pointer;text-align:center;}
            .tab .cnt{display:block;font-size:11px;font-weight:500;margin-top:2px;opacity:.85;}
            .tab.active{background:var(--blue);border-color:var(--blue);color:#fff;}
            .dates{display:flex;gap:6px;overflow-x:auto;padding-bottom:6px;margin-bottom:8px;}
            .pill{flex:0 0 auto;border:1px solid var(--line);background:var(--card);color:var(--sub);border-radius:999px;padding:5px 11px;font-size:12px;cursor:pointer;}
            .pill.active{background:#293449;color:#fff;border-color:#4f7cff;}
            .pane{display:none;}
            .pane.active{display:block;}
            .date-hdr{font-size:12px;font-weight:600;color:var(--sub);margin:12px 2px 6px;}
            .card{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:12px 13px;margin-bottom:9px;}
            .row-top{display:flex;flex-wrap:wrap;align-items:center;gap:7px;}
            .title{font-size:14px;font-weight:600;}
            .size{margin-left:auto;font-size:12px;color:var(--sub);}
            .sub{font-size:11px;color:var(--sub);margin:4px 0 9px;word-break:break-all;}
            .badge{font-size:11px;padding:2px 8px;border-radius:999px;font-weight:600;}
            .badge.loop{background:#1d2c44;color:#8cc0ff;}
            .badge.locked{background:#4f1c24;color:#ff949a;}
            .badge.usb{background:#33214a;color:#deb3ff;}
            .actions,.seg-row{display:flex;gap:8px;flex-wrap:wrap;align-items:center;}
            .seg-list{display:flex;flex-direction:column;gap:6px;}
            .btn{display:inline-block;padding:7px 13px;border-radius:999px;border:none;background:#263042;color:#f4f7fb;font-size:12.5px;text-decoration:none;cursor:pointer;}
            .btn.primary{background:var(--blue);font-weight:600;}
            .snap-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:10px;}
            .snap-card{background:var(--card);border:1px solid var(--line);border-radius:14px;overflow:hidden;}
            .snap{width:100%;aspect-ratio:16/9;object-fit:cover;display:block;background:#000;}
            .snap-foot{display:flex;justify-content:space-between;align-items:center;gap:6px;padding:8px 10px;}
            .snap-title{font-size:12px;color:var(--txt);overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}
            .empty{color:var(--sub);font-size:13.5px;padding:18px 6px;text-align:center;}
            .hidden{display:none !important;}
            </style>
            </head>
            <body>
            <div class="wrap">
              <div class="hdr">
                <h1>星瑞行车记录仪 · 分类秒看</h1>
                <span class="stat">循环 ${loopItems.size} · 锁定 ${lockedGroups.size} · 留证 ${parkItems.size}</span>
              </div>
              <div class="sticky-player">
                <div class="stage" id="stage">
                  <video id="player" controls playsinline preload="metadata"></video>
                </div>
                <div class="ctrl-bar">
                  <div class="seg-ctrl" id="angleBar">
                    <button class="chip active" data-angle="quad">四向全览</button>
                    <button class="chip" data-angle="front">前视</button>
                    <button class="chip" data-angle="rear">后视</button>
                    <button class="chip" data-angle="left">左盲区</button>
                    <button class="chip" data-angle="right">右盲区</button>
                  </div>
                  <div class="seg-ctrl" id="rateBar">
                    <button class="chip" data-rate="0.5">0.5×</button>
                    <button class="chip active" data-rate="1">1×</button>
                    <button class="chip" data-rate="2">2×</button>
                  </div>
                </div>
                <div id="now">点击下方任意片段开始 206 零拷贝拖拽秒看</div>
              </div>
              $emptyHintHtml
              <div class="tabs" id="tabBar">
                <button class="tab${if (defaultTab == CATEGORY_LOOP) " active" else ""}" data-tab="loop">行车循环<span class="cnt">${loopItems.size} 段</span></button>
                <button class="tab${if (defaultTab == CATEGORY_LOCKED) " active" else ""}" data-tab="locked">紧急锁定<span class="cnt">${lockedGroups.size} 件</span></button>
                <button class="tab${if (defaultTab == CATEGORY_PARK) " active" else ""}" data-tab="park">车位留证<span class="cnt">${parkItems.size} 张</span></button>
                <button class="tab${if (defaultTab == CATEGORY_USB) " active" else ""}" data-tab="usb">U 盘视频<span class="cnt">${usbItems.size} 部</span></button>
              </div>
              $datePillsHtml
              <div class="pane${if (defaultTab == CATEGORY_LOOP) " active" else ""}" id="pane-loop">$loopHtml</div>
              <div class="pane${if (defaultTab == CATEGORY_LOCKED) " active" else ""}" id="pane-locked">$lockedHtml</div>
              <div class="pane${if (defaultTab == CATEGORY_PARK) " active" else ""}" id="pane-park">$parkHtml</div>
              <div class="pane${if (defaultTab == CATEGORY_USB) " active" else ""}" id="pane-usb">$usbHtml</div>
            </div>
            <script>
            const player = document.getElementById('player');
            const stage = document.getElementById('stage');
            const nowEl = document.getElementById('now');
            const angleBar = document.getElementById('angleBar');
            let currentAngle = 'quad';
            let currentIsQuad = true;

            function applyAngle(angle) {
              currentAngle = angle;
              stage.className = 'stage' + (currentIsQuad && angle !== 'quad' ? (' v-' + angle) : '');
              angleBar.querySelectorAll('.chip').forEach((b) => {
                b.classList.toggle('active', b.getAttribute('data-angle') === angle);
              });
            }

            angleBar.querySelectorAll('.chip').forEach((btn) => {
              btn.addEventListener('click', () => applyAngle(btn.getAttribute('data-angle') || 'quad'));
            });

            document.querySelectorAll('#rateBar .chip').forEach((btn) => {
              btn.addEventListener('click', () => {
                const r = parseFloat(btn.getAttribute('data-rate') || '1');
                player.playbackRate = r;
                document.querySelectorAll('#rateBar .chip').forEach((b) => b.classList.toggle('active', b === btn));
              });
            });

            document.querySelectorAll('#tabBar .tab').forEach((btn) => {
              btn.addEventListener('click', () => {
                const tab = btn.getAttribute('data-tab');
                document.querySelectorAll('#tabBar .tab').forEach((b) => b.classList.toggle('active', b === btn));
                document.querySelectorAll('.pane').forEach((p) => p.classList.toggle('active', p.id === 'pane-' + tab));
              });
            });

            document.querySelectorAll('#dateBar .pill').forEach((btn) => {
              btn.addEventListener('click', () => {
                const d = btn.getAttribute('data-date') || 'ALL';
                document.querySelectorAll('#dateBar .pill').forEach((b) => b.classList.toggle('active', b === btn));
                document.querySelectorAll('[data-date]').forEach((el) => {
                  if (el.classList.contains('pill')) return;
                  el.classList.toggle('hidden', d !== 'ALL' && el.getAttribute('data-date') !== d);
                });
              });
            });

            document.querySelectorAll('button[data-src]').forEach((btn) => {
              btn.addEventListener('click', () => {
                currentIsQuad = btn.getAttribute('data-quad') === '1';
                angleBar.classList.toggle('hidden', !currentIsQuad);
                applyAngle(currentIsQuad ? currentAngle : 'quad');
                player.src = btn.getAttribute('data-src');
                nowEl.textContent = '正在播放：' + (btn.getAttribute('data-name') || '');
                player.play().catch(() => {});
                window.scrollTo({ top: 0, behavior: 'smooth' });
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
        const val CATEGORY_LOOP = "loop"
        const val CATEGORY_LOCKED = "locked"
        const val CATEGORY_PARK = "park"
        const val CATEGORY_USB = "usb"
        val ALLOWED_MEDIA_EXTENSIONS: Set<String> = setOf("mp4", "ts", "jpg")
        val ALLOWED_USB_VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "ts")
        private val SKIPPED_USB_DIR_NAMES: Set<String> = setOf(
            "xingruidvr",
            "xingruilockedevents",
            "parkingsnapshots",
            "android",
            "lost.dir",
            "system volume information",
            "mfi",
        )
        const val DEFAULT_MAX_SCAN_DEPTH = 4
        const val DEFAULT_MAX_SCAN_NODES = 1_000
        const val DEFAULT_MAX_LIST_ITEMS = 200
        const val DEFAULT_MAX_LOOP_ITEMS = 120
        const val DEFAULT_MAX_LOCKED_ITEMS = 80
        const val DEFAULT_MAX_PARK_ITEMS = 60
        const val DEFAULT_MAX_USB_ITEMS = 40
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
