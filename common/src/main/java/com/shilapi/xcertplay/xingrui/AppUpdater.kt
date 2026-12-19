package com.shilapi.xcertplay.xingrui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale

/**
 * 极简纯标准库在线升级器（零新增第三方依赖）。
 * 仅请求 GitHub xiwenran/xingrui-carplay 的最新 Release，支持国内 HTTPS 镜像加速与自动回退直连，
 * 所有网络请求强制 HTTPS 域名白名单并逐跳校验重定向，下载完成后经路径边界检查再拉起系统安装器。
 */
object AppUpdater {
    private const val REPO = "xiwenran/xingrui-carplay"
    private const val RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CN_MIRROR_PREFIX = "https://gh-proxy.com/"
    private const val MAX_REDIRECTS = 5

    private val ALLOWED_GITHUB_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )

    private val ALLOWED_MIRROR_HOSTS = setOf(
        "gh-proxy.com",
    )

    data class ReleaseInfo(
        val tagName: String,
        val versionName: String,
        val notes: String,
        val apkName: String,
        val downloadUrl: String,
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
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.1.0"
    }.getOrDefault("0.1.0")

    suspend fun checkLatest(context: Context, useCnMirror: Boolean): CheckOutcome =
        withContext(Dispatchers.IO) {
            val current = currentVersionName(context)
            runCatching {
                val jsonText = fetchTextWithFallback(useCnMirror)
                val root = JSONObject(jsonText)
                val tag = root.optString("tag_name").trim()
                if (tag.isEmpty()) {
                    return@withContext CheckOutcome.Failed("暂无已发布的版本（请先在 GitHub 发布 Release）")
                }
                val cleanRemote = tag.removePrefix("v").removePrefix("V")
                val notes = root.optString("body").trim().ifEmpty { "常规优化与体验改进" }
                val assets = root.optJSONArray("assets")
                var chosenUrl = ""
                var chosenName = ""
                var chosenSize = 0L

                if (assets != null) {
                    // 优先选 automotive APK，其次任意合法 GitHub .apk
                    for (i in 0 until assets.length()) {
                        val item = assets.optJSONObject(i) ?: continue
                        val name = item.optString("name")
                        val url = item.optString("browser_download_url")
                        if (!name.endsWith(".apk", ignoreCase = true) || !isAllowedUpdateUrl(url)) {
                            continue
                        }
                        val isPreferred = name.contains("automotive", ignoreCase = true)
                        if (chosenUrl.isEmpty() || isPreferred) {
                            chosenName = sanitizeApkFileName(name)
                            chosenUrl = url
                            chosenSize = item.optLong("size", 0L)
                            if (isPreferred) break
                        }
                    }
                }

                val newer = compareSemver(cleanRemote, current.removePrefix("v").removePrefix("V")) > 0
                if (!newer) {
                    return@withContext CheckOutcome.UpToDate(current)
                }
                if (chosenUrl.isEmpty()) {
                    return@withContext CheckOutcome.Failed("发现新版本 $tag，但该 Release 下未找到可信 APK 文件")
                }
                CheckOutcome.Available(
                    ReleaseInfo(
                        tagName = tag,
                        versionName = cleanRemote,
                        notes = notes,
                        apkName = chosenName,
                        downloadUrl = chosenUrl,
                        sizeBytes = chosenSize,
                        isNewer = true,
                    ),
                )
            }.getOrElse { err ->
                val msg = err.message ?: "网络连接失败"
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
        useCnMirror: Boolean,
        onProgress: (Int) -> Unit,
    ): Result<InstallOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            check(isAllowedUpdateUrl(release.downloadUrl)) { "下载地址不在可信域名白名单内" }

            // 若系统尚未允许本应用安装未知来源 APK，先引导授权，避免下载完发生弹窗撞车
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
            val tempFile = File(updatesDir, "update.apk.part")
            val finalFile = File(updatesDir, safeName)
            val baseCanonical = updatesDir.canonicalPath + File.separator
            check(finalFile.canonicalPath.startsWith(baseCanonical)) { "非法的更新文件路径" }

            val urls = buildList {
                if (useCnMirror) add("$CN_MIRROR_PREFIX${release.downloadUrl}")
                add(release.downloadUrl)
            }

            var downloaded = false
            var lastError: Throwable? = null
            for (url in urls) {
                if (!isAllowedUpdateUrl(url)) continue
                try {
                    downloadFile(url, tempFile, release.sizeBytes, onProgress)
                    downloaded = true
                    break
                } catch (t: Throwable) {
                    lastError = t
                    tempFile.delete()
                }
            }
            if (!downloaded) {
                throw lastError ?: IllegalStateException("APK 下载失败")
            }
            if (tempFile.length() < 100 * 1024L) {
                tempFile.delete()
                throw IllegalStateException("下载的 APK 文件不完整")
            }
            if (finalFile.exists()) finalFile.delete()
            check(tempFile.renameTo(finalFile)) { "无法保存更新文件" }

            withContext(Dispatchers.Main) {
                launchApkInstaller(context, finalFile)
            }
        }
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

    private fun fetchTextWithFallback(useCnMirror: Boolean): String {
        val urls = buildList {
            add(RELEASE_API)
            if (useCnMirror) add("$CN_MIRROR_PREFIX$RELEASE_API")
        }
        var lastError: Throwable? = null
        for (url in urls) {
            try {
                val conn = openValidatedConnection(
                    initialUrl = url,
                    connectTimeoutMs = 10_000,
                    readTimeoutMs = 15_000,
                    accept = "application/vnd.github+json",
                )
                try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }
                    lastError = IllegalStateException("HTTP $code")
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("网络不可达")
    }

    private fun downloadFile(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: (Int) -> Unit,
    ) {
        val conn = openValidatedConnection(
            initialUrl = url,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 60_000,
            accept = null,
        )
        try {
            val code = conn.responseCode
            check(code in 200..299) { "下载失败（HTTP $code）" }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize
            var readTotal = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        if (total > 0) {
                            val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            onProgress(100)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 手动跟随 HTTP 重定向，确保每一跳都严格满足 HTTPS:443 与域名白名单校验。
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

    internal fun isAllowedUpdateUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (host in ALLOWED_GITHUB_HOSTS) return true
        if (host in ALLOWED_MIRROR_HOSTS) {
            val embedded = rawUrl.trim().removePrefix(CN_MIRROR_PREFIX)
            val targetUri = runCatching { URI(embedded) }.getOrNull() ?: return false
            val targetHost = targetUri.host?.lowercase(Locale.US) ?: return false
            return targetUri.scheme.equals("https", ignoreCase = true) &&
                (targetUri.port == -1 || targetUri.port == 443) &&
                targetHost in ALLOWED_GITHUB_HOSTS
        }
        return false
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
