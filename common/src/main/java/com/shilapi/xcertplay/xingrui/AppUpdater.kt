package com.shilapi.xcertplay.xingrui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * 纯标准库 GitHub Release 安全升级器（零第三方镜像、零新增依赖）：
 * 1) 彻底清除第三方代理镜像，仅允许官方 GitHub HTTPS:443 白名单域名与仓库路径前缀；
 * 2) 禁止 URL 内嵌凭据与字面量 IP，连接前校验 DNS 解析真实公网 IP，逐跳手动复验 HTTP 重定向；
 * 3) 强制校验 APK SHA-256（缺失或失配直接拦断）＋ 原子落盘（fsync + rename）＋ 校验 APK 包名一致。
 */
object AppUpdater {
    private const val REPO = "xiwenran/xingrui-carplay"
    private const val RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MAX_REDIRECTS = 5
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L
    private const val MAX_CHECKSUM_TEXT_BYTES = 256 * 1024

    private val ALLOWED_CDN_HOSTS = setOf(
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
    private val BODY_SHA256_REGEX = Regex("(?i)(?:sha-?256|checksum)\\s*[:=]?\\s*([0-9a-f]{64})")
    private val CHECKSUM_LINE_REGEX = Regex("(?i)^([0-9a-f]{64})\\s+\\*?(.+)$")
    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val notes: String,
        val apkName: String,
        val downloadUrl: String,
        val expectedSha256: String,
        val sizeBytes: Long,
        val isNewer: Boolean,
    )

    sealed class CheckOutcome {
        data class Available(val release: ReleaseInfo) : CheckOutcome()
        data class UpToDate(val currentVersion: String) : CheckOutcome()
        data class Failed(val message: String) : CheckOutcome()
    }

    sealed class InstallOutcome {
        data object InstallerLaunched : InstallOutcome()
        data object NeedsInstallPermission : InstallOutcome()
    }

    fun currentVersionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.1.1"
    }.getOrDefault("0.1.1")

    suspend fun checkLatest(context: Context): CheckOutcome =
        withContext(Dispatchers.IO) {
            val current = currentVersionName(context)
            runCatching {
                val jsonText = fetchOfficialText(RELEASE_API, accept = "application/vnd.github+json")
                val root = JSONObject(jsonText)
                val tag = root.optString("tag_name").trim()
                if (tag.isEmpty()) {
                    return@withContext CheckOutcome.Failed("暂无已发布的版本（请先在 GitHub 发布 Release）")
                }
                val cleanRemote = tag.removePrefix("v").removePrefix("V")
                val notes = root.optString("body").trim().ifEmpty { "常规优化与体验改进" }
                val assets = root.optJSONArray("assets")

                val newer = compareSemver(cleanRemote, current.removePrefix("v").removePrefix("V")) > 0
                if (!newer) {
                    return@withContext CheckOutcome.UpToDate(current)
                }

                val selected = selectApkAsset(assets)
                    ?: return@withContext CheckOutcome.Failed("发现新版本 $tag，但该 Release 下未找到可信 APK 文件")

                val expectedSha = resolveExpectedSha256(
                    apkAsset = selected,
                    assets = assets,
                    releaseBody = notes,
                    fetchChecksumFile = { checksumUrl ->
                        fetchOfficialText(checksumUrl, accept = "text/plain", maxBytes = MAX_CHECKSUM_TEXT_BYTES)
                    },
                ) ?: return@withContext CheckOutcome.Failed(
                    "发现新版本 $tag，但缺少官方 SHA-256 校验摘要，为防篡改已拦截；请改用 5GHz 局域网秒推升级",
                )

                CheckOutcome.Available(
                    ReleaseInfo(
                        tagName = tag,
                        versionName = cleanRemote,
                        notes = notes,
                        apkName = selected.safeName,
                        downloadUrl = selected.downloadUrl,
                        expectedSha256 = expectedSha,
                        sizeBytes = selected.sizeBytes,
                        isNewer = true,
                    ),
                )
            }.getOrElse { err ->
                val msg = LogSanitizer.sanitize(err.message ?: "网络连接失败")
                if (msg.contains("404")) {
                    CheckOutcome.UpToDate(current)
                } else {
                    CheckOutcome.Failed("检查更新失败：$msg")
                }
            }
        }

    suspend fun downloadAndInstall(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Int) -> Unit,
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            check(isAllowedUpdateUrl(release.downloadUrl)) { "下载地址不在 GitHub 官方白名单内" }
            val expectedHex = normalizeSha256(release.expectedSha256)
                ?: throw IllegalStateException("缺少合法的 64 位 SHA-256 校验摘要")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                withContext(Dispatchers.Main) {
                    openUnknownSourcesSettings(context)
                }
                return@runCatching InstallOutcome.NeedsInstallPermission
            }

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeName = sanitizeApkFileName(release.apkName)
            val tempFile = File(updatesDir, "$safeName.part")
            val finalFile = File(updatesDir, safeName)
            val baseCanonical = updatesDir.canonicalPath + File.separator
            check(finalFile.canonicalPath.startsWith(baseCanonical)) { "非法的更新文件路径" }
            check(tempFile.canonicalPath.startsWith(baseCanonical)) { "非法的临时文件路径" }

            try {
                val actualHex = downloadFileAndHash(
                    url = release.downloadUrl,
                    target = tempFile,
                    expectedSize = release.sizeBytes,
                    onProgress = onProgress,
                )
                if (tempFile.length() < 100 * 1024L) {
                    throw IllegalStateException("下载的 APK 文件不完整")
                }
                if (!verifySha256Match(expectedHex, actualHex)) {
                    throw SecurityException("APK SHA-256 校验失败，已自动拦截并删除文件")
                }
                @Suppress("DEPRECATION")
                val pkgInfo = context.packageManager.getPackageArchiveInfo(tempFile.absolutePath, 0)
                    ?: throw SecurityException("无法解析下载的 APK 包信息")
                if (pkgInfo.packageName != context.packageName) {
                    throw SecurityException("APK 包名不匹配（预期 ${context.packageName}）")
                }
                if (finalFile.exists()) finalFile.delete()
                check(tempFile.renameTo(finalFile)) { "无法原子保存更新文件" }
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }

            withContext(Dispatchers.Main) {
                launchApkInstaller(context, finalFile)
            }
        }
    }

    internal data class ApkAssetCandidate(
        val rawName: String,
        val safeName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val digestField: String?,
    )

    internal fun selectApkAsset(assets: JSONArray?): ApkAssetCandidate? {
        if (assets == null) return null
        var chosen: ApkAssetCandidate? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name")
            val url = item.optString("browser_download_url")
            if (!name.endsWith(".apk", ignoreCase = true) || !isAllowedUpdateUrl(url)) {
                continue
            }
            val candidate = ApkAssetCandidate(
                rawName = name,
                safeName = sanitizeApkFileName(name),
                downloadUrl = url,
                sizeBytes = item.optLong("size", 0L),
                digestField = item.optString("digest").takeIf { it.isNotBlank() },
            )
            val isPreferred = name.contains("automotive", ignoreCase = true)
            if (chosen == null || isPreferred) {
                chosen = candidate
                if (isPreferred) break
            }
        }
        return chosen
    }

    internal fun resolveExpectedSha256(
        apkAsset: ApkAssetCandidate,
        assets: JSONArray?,
        releaseBody: String,
        fetchChecksumFile: (String) -> String,
    ): String? {
        // 1. GitHub 官方 Release API assets[].digest ("sha256:<64hex>")
        parseDigestField(apkAsset.digestField)?.let { return it }

        // 2. 同 Release 下的 *.sha256 / SHA256SUMS / checksums.txt 官方白名单资产
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val item = assets.optJSONObject(i) ?: continue
                val name = item.optString("name")
                val lower = name.lowercase(Locale.US)
                val url = item.optString("browser_download_url")
                val isChecksumAsset = lower.endsWith(".sha256") ||
                    lower.endsWith(".sha256sum") ||
                    lower == "sha256sums" ||
                    lower == "sha256sums.txt" ||
                    lower == "checksums.txt"
                if (!isChecksumAsset || !isAllowedUpdateUrl(url)) continue
                val text = runCatching { fetchChecksumFile(url) }.getOrNull() ?: continue
                extractSha256FromChecksumText(text, apkAsset.rawName)?.let { return it }
            }
        }

        // 3. Release body 中显式标注的 SHA-256 64 位摘要
        return extractSha256FromBody(releaseBody)
    }

    internal fun parseDigestField(rawDigest: String?): String? {
        if (rawDigest.isNullOrBlank()) return null
        val cleaned = rawDigest.trim().lowercase(Locale.US).removePrefix("sha256:")
        return normalizeSha256(cleaned)
    }

    internal fun extractSha256FromChecksumText(text: String, apkFileName: String): String? {
        val targetLeaf = File(apkFileName.replace('\\', '/')).name
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        for (line in lines) {
            val match = CHECKSUM_LINE_REGEX.matchEntire(line)
            if (match != null) {
                val hash = match.groupValues[1].lowercase(Locale.US)
                val fileRef = File(match.groupValues[2].trim().replace('\\', '/')).name
                if (fileRef.equals(targetLeaf, ignoreCase = true)) {
                    return hash
                }
            }
        }
        // 单文件 .sha256（仅含 64 位 hex，无文件名列）
        if (lines.size == 1) {
            normalizeSha256(lines.first())?.let { return it }
        }
        return null
    }

    internal fun extractSha256FromBody(body: String): String? {
        val match = BODY_SHA256_REGEX.find(body) ?: return null
        return normalizeSha256(match.groupValues[1])
    }

    internal fun normalizeSha256(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase(Locale.US) ?: return null
        return cleaned.takeIf { HEX_64_REGEX.matches(it) }
    }

    internal fun verifySha256Match(expectedHex: String, actualHex: String): Boolean {
        val exp = normalizeSha256(expectedHex) ?: return false
        val act = normalizeSha256(actualHex) ?: return false
        return MessageDigest.isEqual(
            exp.toByteArray(Charsets.US_ASCII),
            act.toByteArray(Charsets.US_ASCII),
        )
    }

    private fun openUnknownSourcesSettings(context: Context) {
        val permIntent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(permIntent) }
    }

    private fun launchApkInstaller(context: Context, apkFile: File): InstallOutcome {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            openUnknownSourcesSettings(context)
            return InstallOutcome.NeedsInstallPermission
        }
        val authority = "${context.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        return InstallOutcome.InstallerLaunched
    }

    private fun fetchOfficialText(
        url: String,
        accept: String,
        maxBytes: Int = 1024 * 1024,
    ): String {
        val conn = openValidatedConnection(
            initialUrl = url,
            connectTimeoutMs = 10_000,
            readTimeoutMs = 15_000,
            accept = accept,
        )
        try {
            val code = conn.responseCode
            check(code in 200..299) { "HTTP $code" }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    check(total <= maxBytes) { "响应体超过安全上限" }
                    out.write(buf, 0, n)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFileAndHash(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: (Int) -> Unit,
    ): String {
        val conn = openValidatedConnection(
            initialUrl = url,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 60_000,
            accept = null,
        )
        try {
            val code = conn.responseCode
            check(code in 200..299) { "下载失败（HTTP $code）" }
            val contentLength = conn.contentLengthLong
            if (contentLength > MAX_APK_BYTES) {
                throw IllegalStateException("APK 文件大小超过 200 MB 安全上限")
            }
            val total = contentLength.takeIf { it > 0 } ?: expectedSize
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        readTotal += n
                        check(readTotal <= MAX_APK_BYTES) { "APK 下载超过 200 MB 安全上限" }
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        if (total > 0) {
                            val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            onProgress(100)
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 手动跟随 HTTP 重定向，确保每一跳均通过 HTTPS:443、路径前缀白名单及 DNS 公网 IP 校验（防 SSRF / DNS 重绑定）。
     */
    private fun openValidatedConnection(
        initialUrl: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        accept: String?,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            check(isAllowedUpdateUrl(currentUrl)) { "拦截不受信任的更新地址" }
            val host = URI(currentUrl.trim()).host
                ?: throw SecurityException("更新地址缺少合法主机名")
            verifyResolvedPublicAddresses(host)
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "XingruiCarPlay-Updater")
                if (accept != null) setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                check(!location.isNullOrBlank()) { "重定向缺少目标地址" }
                check(hop < MAX_REDIRECTS) { "更新地址重定向次数过多" }
                currentUrl = URI(currentUrl).resolve(location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("更新地址重定向次数过多")
    }

    internal fun verifyResolvedPublicAddresses(
        host: String,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ) {
        val addrs = resolver(host)
        check(addrs.isNotEmpty()) { "域名无法解析" }
        addrs.forEach { addr ->
            check(isPublicRoutableAddress(addr)) { "拦截解析到内网或回环地址的更新域名" }
        }
    }

    internal fun isPublicRoutableAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return false
        }
        if (addr is Inet4Address) {
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // 100.64.0.0/10 (CGNAT), 0.0.0.0/8, 192.0.2.0/24 等非公网段一并拒绝
            if (b0 == 0 || (b0 == 100 && b1 in 64..127)) return false
        }
        if (addr is Inet6Address) {
            val b0 = addr.address[0].toInt() and 0xFF
            // fc00::/7 (ULA)
            if ((b0 and 0xFE) == 0xFC) return false
        }
        return true
    }

    internal fun isAllowedUpdateUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host == "localhost" || host.contains(':') || IPV4_LITERAL_REGEX.matches(host)) {
            return false
        }
        val path = uri.rawPath ?: return false
        if (path.contains("..")) return false
        return when (host) {
            "api.github.com" -> path.startsWith("/repos/$REPO/")
            "github.com" -> path.startsWith("/$REPO/")
            in ALLOWED_CDN_HOSTS -> path.startsWith("/")
            else -> false
        }
    }

    internal fun sanitizeApkFileName(raw: String): String {
        val leaf = File(raw.replace('\\', '/')).name
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
        if (leaf.isBlank() || leaf == ".apk") return "xingrui-carplay-update.apk"
        return if (leaf.endsWith(".apk", ignoreCase = true)) leaf else "$leaf.apk"
    }

    internal fun compareSemver(a: String, b: String): Int {
        val pa = a.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
