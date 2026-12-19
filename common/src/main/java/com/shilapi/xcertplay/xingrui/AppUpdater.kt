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
import java.net.URL

/**
 * 极简纯标准库在线升级器（零新增第三方依赖）。
 * 仅请求 GitHub xiwenran/xingrui-carplay 的最新 Release，支持国内 HTTPS 镜像加速与自动回退直连，
 * 下载完成后通过 FileProvider 拉起系统安装器覆盖升级。
 */
object AppUpdater {
    private const val REPO = "xiwenran/xingrui-carplay"
    private const val RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CN_MIRROR_PREFIX = "https://gh-proxy.com/"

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
                    // 优先选 automotive release APK，其次任意 .apk
                    for (i in 0 until assets.length()) {
                        val item = assets.optJSONObject(i) ?: continue
                        val name = item.optString("name")
                        val url = item.optString("browser_download_url")
                        if (!name.endsWith(".apk", ignoreCase = true) || !url.startsWith("https://")) {
                            continue
                        }
                        val isPreferred = name.contains("automotive", ignoreCase = true)
                        if (chosenUrl.isEmpty() || isPreferred) {
                            chosenName = name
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
                    return@withContext CheckOutcome.Failed("发现新版本 $tag，但该 Release 下未找到 APK 文件")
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
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val tempFile = File(updatesDir, "update.apk.part")
            val finalFile = File(updatesDir, release.apkName.ifBlank { "xingrui-carplay-update.apk" })

            val urls = buildList {
                if (useCnMirror) add("$CN_MIRROR_PREFIX${release.downloadUrl}")
                add(release.downloadUrl)
            }

            var downloaded = false
            var lastError: Throwable? = null
            for (url in urls) {
                if (!url.startsWith("https://")) continue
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

    private fun launchApkInstaller(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(permIntent) }
        }
        val authority = "${context.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    private fun fetchTextWithFallback(useCnMirror: Boolean): String {
        // GitHub Releases JSON 仅几 KB，直连 api.github.com 最稳；gh-proxy 仅用于下方大体积 APK 下载加速
        val urls = buildList {
            add(RELEASE_API)
            if (useCnMirror) add("$CN_MIRROR_PREFIX$RELEASE_API")
        }
        var lastError: Throwable? = null
        for (url in urls) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "XingruiCarPlay-Updater")
                }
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
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "XingruiCarPlay-Updater")
        }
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
