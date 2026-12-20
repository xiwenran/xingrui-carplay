package com.shilapi.xcertplay.xingrui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.update.LanApkInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
 * 纯标准库国内高速加速 + SHA-256 双保险免 U 盘自更新器（零新增依赖）：
 * 1) 优先直连官方 GitHub API / CDN（3.5s 连接/读取快速超时），国内车机 4G 超时或网络失败后按序回退
 *    受控 HTTPS:443 Release 加速镜像白名单（ghfast.top / mirror.ghproxy.com）；
 * 2) 禁止 URL 内嵌凭据、非 443 端口、明文 HTTP、路径穿越与 IP 字面量，连接前强制 DNS 解析真实公网 IP 防 SSRF，
 *    手动跟随 HTTP 重定向并逐跳复验白名单与公网 IP；
 * 3) 强制获取 64 位 SHA-256 摘要，下载落盘（fsync）后 100% 常量时间比对 SHA-256 并核验 APK 包名一致，
 *    失配立即销毁临时文件拦截；
 * 4) 校验通过后统一交由 LanApkInstaller.installConfirmedApk 走 uid 1000 PackageInstaller.Session 原地覆盖安装，
 *    并自动写入 3 分钟自动重开标志，安装完毕由 SelfUpdateRestartReceiver 拉起新版。
 */
object AppUpdater {
    private const val REPO = "xiwenran/xingrui-carplay"
    private const val RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val MAX_REDIRECTS = 5
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L
    private const val MAX_CHECKSUM_TEXT_BYTES = 256 * 1024
    private const val MIN_APK_BYTES = 100 * 1024L

    internal const val DIRECT_CONNECT_TIMEOUT_MS = 3_500
    internal const val DIRECT_READ_TIMEOUT_MS = 3_500
    internal const val MIRROR_CONNECT_TIMEOUT_MS = 6_000
    internal const val MIRROR_TEXT_READ_TIMEOUT_MS = 10_000
    internal const val MIRROR_DOWNLOAD_READ_TIMEOUT_MS = 30_000

    private val ALLOWED_CDN_HOSTS = setOf(
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    internal val ALLOWED_MIRROR_HOSTS = listOf(
        "ghfast.top",
        "mirror.ghproxy.com",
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

    internal data class FetchCandidate(
        val url: String,
        val isMirror: Boolean,
        val connectTimeoutMs: Int,
        val readTimeoutMs: Int,
    )

    internal data class RedirectHopOutcome(
        val statusCode: Int,
        val location: String? = null,
    )

    fun currentVersionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.1.1"
    }.getOrDefault("0.1.1")

    suspend fun checkLatest(context: Context): CheckOutcome =
        withContext(Dispatchers.IO) {
            val current = currentVersionName(context)
            runCatching {
                // 元数据与 SHA-256 信任根必须直连官方 GitHub TLS 获取（allowMirrors = false），防止第三方镜像同时篡改摘要与二进制包
                val jsonText = fetchOfficialTrustedText(
                    officialUrl = RELEASE_API,
                    accept = "application/vnd.github+json",
                )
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
                        fetchOfficialTrustedText(
                            officialUrl = checksumUrl,
                            accept = "text/plain",
                            maxBytes = MAX_CHECKSUM_TEXT_BYTES,
                        )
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

            val installedSigDigest = readInstalledSigningDigest(context)
            downloadAndVerifyApkWithFallback(
                officialUrl = release.downloadUrl,
                expectedSha256 = expectedHex,
                expectedPackageName = context.packageName,
                tempFile = tempFile,
                finalFile = finalFile,
                minSizeBytes = MIN_APK_BYTES,
                downloader = { candidate, target ->
                    downloadFileAndHash(
                        candidate = candidate,
                        target = target,
                        expectedSize = release.sizeBytes,
                        onProgress = onProgress,
                    )
                },
                packageNameInspector = { file ->
                    inspectArchiveAndVerifySameSigner(context, file, installedSigDigest)
                },
            )

            // 校验通过后统一交由 LanApkInstaller 走 uid 1000 PackageInstaller.Session 原地覆盖安装
            when (val outcome = LanApkInstaller.installConfirmedApk(context, finalFile)) {
                is LanApkInstaller.InstallOutcome.SessionCommitted,
                LanApkInstaller.InstallOutcome.FallbackInstallerLaunched,
                -> InstallOutcome.InstallerLaunched
                LanApkInstaller.InstallOutcome.NeedsInstallPermission -> InstallOutcome.NeedsInstallPermission
                is LanApkInstaller.InstallOutcome.Failed -> throw IllegalStateException(outcome.message)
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

        // 3. Release body 中显式标注的 SHA-256 64 位摘要（优先匹配绑定目标 APK 文件名的行）
        return extractSha256FromBody(releaseBody, apkAsset.rawName)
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
        if (lines.size == 1) {
            normalizeSha256(lines.first())?.let { return it }
        }
        return null
    }

    internal fun extractSha256FromBody(body: String, targetApkName: String? = null): String? {
        if (!targetApkName.isNullOrBlank()) {
            val leaf = File(targetApkName.replace('\\', '/')).name
            // 1) 优先匹配同行带目标 APK 文件名的 checksum 行或描述行
            for (rawLine in body.lineSequence()) {
                val line = rawLine.trim()
                if (line.contains(leaf, ignoreCase = true)) {
                    CHECKSUM_LINE_REGEX.matchEntire(line)?.let { m ->
                        normalizeSha256(m.groupValues[1])?.let { return it }
                    }
                    BODY_SHA256_REGEX.find(line)?.let { m ->
                        normalizeSha256(m.groupValues[1])?.let { return it }
                    }
                    Regex("(?i)\\b([0-9a-f]{64})\\b").find(line)?.let { m ->
                        normalizeSha256(m.groupValues[1])?.let { return it }
                    }
                }
            }
            // 若正文显式列出了其他 .apk 的校验行但未包含当前目标 APK，拒绝误绑其他包摘要
            val mentionsOtherApk = body.lineSequence().any { line ->
                line.contains(".apk", ignoreCase = true) && !line.contains(leaf, ignoreCase = true) &&
                    Regex("(?i)\\b[0-9a-f]{64}\\b").containsMatchIn(line)
            }
            if (mentionsOtherApk) return null
        }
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

    /**
     * 构造「官方直连（3.5s 快速超时） -> 受控 HTTPS:443 加速镜像白名单」按序回退候选链。
     */
    internal fun buildCandidateUrls(
        officialUrl: String,
        forBinaryDownload: Boolean,
    ): List<FetchCandidate> {
        check(isAllowedUpdateUrl(officialUrl)) { "仅允许官方 GitHub 仓库更新地址" }
        val normalized = officialUrl.trim()
        val list = ArrayList<FetchCandidate>(1 + ALLOWED_MIRROR_HOSTS.size)
        list.add(
            FetchCandidate(
                url = normalized,
                isMirror = false,
                connectTimeoutMs = DIRECT_CONNECT_TIMEOUT_MS,
                readTimeoutMs = DIRECT_READ_TIMEOUT_MS,
            ),
        )
        val uri = URI(normalized)
        val host = uri.host?.lowercase(Locale.US)
        if (host == "github.com" || host == "api.github.com") {
            val mirrorReadTimeout = if (forBinaryDownload) {
                MIRROR_DOWNLOAD_READ_TIMEOUT_MS
            } else {
                MIRROR_TEXT_READ_TIMEOUT_MS
            }
            for (mirrorHost in ALLOWED_MIRROR_HOSTS) {
                val mirrorUrl = "https://$mirrorHost/$normalized"
                if (isAllowedMirrorUrl(mirrorUrl)) {
                    list.add(
                        FetchCandidate(
                            url = mirrorUrl,
                            isMirror = true,
                            connectTimeoutMs = MIRROR_CONNECT_TIMEOUT_MS,
                            readTimeoutMs = mirrorReadTimeout,
                        ),
                    )
                }
            }
        }
        return list
    }

    internal fun fetchOfficialTrustedText(
        officialUrl: String,
        accept: String,
        maxBytes: Int = 1024 * 1024,
    ): String {
        check(isAllowedUpdateUrl(officialUrl)) { "仅允许官方 GitHub 信任根地址" }
        val candidate = FetchCandidate(
            url = officialUrl.trim(),
            isMirror = false,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 10_000,
        )
        return fetchTextFromCandidate(candidate = candidate, accept = accept, maxBytes = maxBytes)
    }

    @Suppress("DEPRECATION")
    private fun readInstalledSigningDigest(context: Context): ByteArray? = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val certBytes = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            ?: return@runCatching null
        MessageDigest.getInstance("SHA-256").digest(certBytes)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun inspectArchiveAndVerifySameSigner(
        context: Context,
        apkFile: File,
        expectedSignerDigest: ByteArray?,
    ): String? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(
            apkFile.absolutePath,
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
        ) ?: return null
        if (expectedSignerDigest != null) {
            val archiveCert = info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                ?: throw SecurityException("下载的 APK 缺少有效签名证书，已拦截")
            val archiveDigest = MessageDigest.getInstance("SHA-256").digest(archiveCert)
            if (!MessageDigest.isEqual(expectedSignerDigest, archiveDigest)) {
                throw SecurityException("下载的 APK 签名证书与本机系统公签不一致，已拦截防篡改")
            }
        }
        return info.packageName
    }

    internal fun fetchTextWithMirrorFallback(
        officialUrl: String,
        accept: String,
        maxBytes: Int = 1024 * 1024,
        fetcher: (FetchCandidate) -> String = { candidate ->
            fetchTextFromCandidate(candidate = candidate, accept = accept, maxBytes = maxBytes)
        },
    ): String {
        val candidates = buildCandidateUrls(officialUrl, forBinaryDownload = false)
        var lastError: Throwable? = null
        for (candidate in candidates) {
            try {
                return fetcher(candidate)
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("所有更新通道均不可达")
    }

    internal fun downloadAndVerifyApkWithFallback(
        officialUrl: String,
        expectedSha256: String,
        expectedPackageName: String,
        tempFile: File,
        finalFile: File,
        minSizeBytes: Long = MIN_APK_BYTES,
        downloader: (FetchCandidate, File) -> String,
        packageNameInspector: (File) -> String?,
    ): FetchCandidate {
        val expectedHex = normalizeSha256(expectedSha256)
            ?: throw SecurityException("缺少合法的 64 位 SHA-256 校验摘要")
        val candidates = buildCandidateUrls(officialUrl, forBinaryDownload = true)
        var lastError: Throwable? = null

        for (candidate in candidates) {
            if (tempFile.exists()) tempFile.delete()
            try {
                val actualHex = downloader(candidate, tempFile)
                if (tempFile.length() < minSizeBytes) {
                    throw IllegalStateException("下载的 APK 文件不完整")
                }
                if (!verifySha256Match(expectedHex, actualHex)) {
                    throw SecurityException("APK SHA-256 校验失败，已自动拦截并删除文件")
                }
                val parsedPackage = packageNameInspector(tempFile)
                    ?: throw SecurityException("无法解析下载的 APK 包信息")
                if (parsedPackage != expectedPackageName) {
                    throw SecurityException("APK 包名不匹配（预期 $expectedPackageName）")
                }
                if (finalFile.exists()) finalFile.delete()
                check(tempFile.renameTo(finalFile)) { "无法原子保存更新文件" }
                return candidate
            } catch (sec: SecurityException) {
                // SHA-256 / 包名 / SSRF 安全校验失败立即销毁临时文件并硬拦截
                tempFile.delete()
                throw sec
            } catch (t: Throwable) {
                tempFile.delete()
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("下载更新包失败")
    }

    private fun openUnknownSourcesSettings(context: Context) {
        val permIntent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(permIntent) }
    }

    private fun fetchTextFromCandidate(
        candidate: FetchCandidate,
        accept: String,
        maxBytes: Int,
    ): String {
        val conn = openValidatedConnection(
            candidate = candidate,
            accept = accept,
        )
        try {
            val code = conn.responseCode
            check(code in 200..299) { "HTTP $code" }
            val out = ByteArrayOutputStream()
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
        candidate: FetchCandidate,
        target: File,
        expectedSize: Long,
        onProgress: (Int) -> Unit,
    ): String {
        val conn = openValidatedConnection(
            candidate = candidate,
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
     * 手动跟随 HTTP 重定向，确保每一跳均通过 HTTPS:443、无内嵌凭据、受控白名单及 DNS 公网 IP 校验（防 SSRF）。
     */
    private fun openValidatedConnection(
        candidate: FetchCandidate,
        accept: String?,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ): HttpURLConnection {
        var openedConn: HttpURLConnection? = null
        resolveValidatedRedirectChain(
            initialUrl = candidate.url,
            allowMirrors = candidate.isMirror,
            resolver = resolver,
        ) { currentUrl ->
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = candidate.connectTimeoutMs
                readTimeout = candidate.readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "XingruiCarPlay-Updater")
                if (accept != null) setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (isRedirectStatus(code)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                RedirectHopOutcome(statusCode = code, location = location)
            } else {
                openedConn = conn
                RedirectHopOutcome(statusCode = code, location = null)
            }
        }
        return openedConn ?: throw IllegalStateException("未能建立受控更新连接")
    }

    internal fun resolveValidatedRedirectChain(
        initialUrl: String,
        allowMirrors: Boolean,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
        executeHop: (String) -> RedirectHopOutcome,
    ): String {
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            if (!isAllowedFetchUrl(currentUrl, allowMirrors = allowMirrors)) {
                throw SecurityException("拦截不受信任的更新地址")
            }
            val host = URI(currentUrl.trim()).host
                ?: throw SecurityException("更新地址缺少合法主机名")
            verifyResolvedPublicAddresses(host, resolver)

            val outcome = executeHop(currentUrl)
            if (isRedirectStatus(outcome.statusCode)) {
                val location = outcome.location
                if (location.isNullOrBlank()) {
                    throw SecurityException("重定向缺少目标地址")
                }
                if (hop >= MAX_REDIRECTS) {
                    throw SecurityException("更新地址重定向次数过多")
                }
                currentUrl = URI(currentUrl).resolve(location).toString()
            } else {
                return currentUrl
            }
        }
        throw SecurityException("更新地址重定向次数过多")
    }

    private fun isRedirectStatus(code: Int): Boolean =
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308

    internal fun verifyResolvedPublicAddresses(
        host: String,
        resolver: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    ) {
        val addrs = resolver(host)
        if (addrs.isEmpty()) {
            throw SecurityException("域名无法解析")
        }
        addrs.forEach { addr ->
            if (!isPublicRoutableAddress(addr)) {
                throw SecurityException("拦截解析到内网或回环地址的更新域名")
            }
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
            // 100.64.0.0/10 (CGNAT), 0.0.0.0/8, 198.18.0.0/15 等非公网段一并拒绝
            if (b0 == 0 || (b0 == 100 && b1 in 64..127) || (b0 == 198 && (b1 == 18 || b1 == 19))) {
                return false
            }
        }
        if (addr is Inet6Address) {
            val b0 = addr.address[0].toInt() and 0xFF
            // fc00::/7 (ULA)
            if ((b0 and 0xFE) == 0xFC) return false
        }
        return true
    }

    /**
     * 严格校验官方 GitHub 仓库与官方 CDN 地址（Release 资产发现与基准白名单）。
     */
    internal fun isAllowedUpdateUrl(rawUrl: String): Boolean {
        val uri = parseSafeHttps443Uri(rawUrl) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        val path = uri.rawPath ?: return false
        return when (host) {
            "api.github.com" -> path.startsWith("/repos/$REPO/")
            "github.com" -> path.startsWith("/$REPO/")
            in ALLOWED_CDN_HOSTS -> path.startsWith("/")
            else -> false
        }
    }

    /**
     * 严格校验受控 HTTPS:443 国内加速镜像白名单 URL：
     * 1) 外层必须是 https:443、无内嵌凭据、无路径穿越、主机名属于 ALLOWED_MIRROR_HOSTS；
     * 2) 路径内嵌目标地址必须且仅能指向本仓库官方 GitHub 地址（再次通过 isAllowedUpdateUrl 校验）。
     */
    internal fun isAllowedMirrorUrl(rawUrl: String): Boolean {
        val uri = parseSafeHttps443Uri(rawUrl) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host !in ALLOWED_MIRROR_HOSTS) return false
        val rawPath = uri.rawPath ?: return false
        if (!rawPath.startsWith("/https://")) return false
        val embeddedTarget = rawPath.removePrefix("/") + (uri.rawQuery?.let { "?$it" } ?: "")
        return isAllowedUpdateUrl(embeddedTarget)
    }

    internal fun isAllowedFetchUrl(rawUrl: String, allowMirrors: Boolean): Boolean {
        return isAllowedUpdateUrl(rawUrl) || (allowMirrors && isAllowedMirrorUrl(rawUrl))
    }

    private fun parseSafeHttps443Uri(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        if ('\\' in trimmed) return null
        val lowerRaw = trimmed.lowercase(Locale.US)
        if ("%2e" in lowerRaw || "%2f" in lowerRaw || "%5c" in lowerRaw || "%00" in lowerRaw) {
            return null
        }
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.port != -1 && uri.port != 443) return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host == "localhost" || host.contains(':') || IPV4_LITERAL_REGEX.matches(host)) {
            return null
        }
        val rawPath = uri.rawPath ?: return null
        val decodedPath = uri.path ?: return null
        if (rawPath.contains("..") || decodedPath.contains("..") || '\\' in decodedPath) return null
        return uri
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
