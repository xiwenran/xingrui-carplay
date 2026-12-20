package com.shilapi.xcertplay.xingrui.update

import android.content.Context
import android.os.Build
import com.shilapi.xcertplay.network.LocalOnlyHotspotManager
import com.shilapi.xcertplay.network.System5GhzSoftApManager
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.xingrui.AppUpdater
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 手机 5GHz 局域网秒推 APK 升级服务（严格对齐本地工具安全五标尺）：
 * 1) 单次高熵 128-bit 随机 Token（仅驻留进程内存，绝不落盘/不进日志/不放环境变量，确认或取消即作废）；
 * 2) 强校 Host == "<boundIp>:<port>" 防 DNS 重绑定；POST /upload 强制使用 X-Xingrui-Token 请求头 + Origin 校验；
 * 3) 强制校验 Content-Length（100KB..200MB）拒绝 chunked 与超限防 Keep-Alive 挂死，互斥锁防并发写竞争；
 * 4) 双端 canonicalPath 锁死 cacheDir/lan_updates/ + ZIP 魔数 + 边写边算 SHA-256 + fsync 原子落盘 + 包名校验；
 * 5) 接收后锁定待确认态，严禁自动安装，必须由车机屏幕弹窗人工核验版本与完整 SHA-256 后点确认；
 * 6) 若进入设置页时无现成局域网 IPv4，支持按需拉起临时 LocalOnlyHotspot 伴生热点并在退出/STRMODE 同步关闭。
 */
class LanApkPushServer(
    private val storageDir: File,
    private val expectedPackageName: String,
    private val boundHost: String,
    private val requestedPort: Int = 0,
    private val apkInspector: ApkInspector,
    private val onApkPendingConfirmation: (PendingLanApk) -> Unit,
) : NanoHTTPD(boundHost, requestedPort) {

    data class InspectedApk(
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
    )

    fun interface ApkInspector {
        fun inspect(apkFile: File): InspectedApk?
    }

    data class PendingLanApk(
        val file: File,
        val fileName: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val sizeBytes: Long,
        val sha256: String,
    )

    data class ActiveSessionInfo(
        val url: String,
        val host: String,
        val port: Int,
        val temporaryHotspotSsid: String? = null,
        val temporaryHotspotPassphrase: String? = null,
    )

    private val sessionToken: String = generateSecureTokenHex(16) // 128-bit (32 hex chars)
    private val tokenBytes: ByteArray = sessionToken.toByteArray(Charsets.US_ASCII)
    private val uploadInProgress = AtomicBoolean(false)
    @Volatile private var tokenConsumed = false
    @Volatile private var pendingApk: PendingLanApk? = null

    fun pushPageUrl(): String = "http://$boundHost:$listeningPort/push/$sessionToken"

    internal fun currentTokenForTest(): String = sessionToken

    fun currentPendingApk(): PendingLanApk? = pendingApk

    /** 用户在车机端取消本次更新：删除暂存 APK 并重置等待状态。 */
    fun rejectPendingApk() {
        val current = pendingApk
        pendingApk = null
        current?.file?.delete()
    }

    /** 用户在车机端确认安装：标记本次 Token 作废（APK 保留供安装器读取）。 */
    fun markConfirmedAndConsumeToken(): PendingLanApk? {
        tokenConsumed = true
        return pendingApk
    }

    override fun serve(session: IHTTPSession): Response {
        val expectedHostHeader = "$boundHost:$listeningPort"
        val hostHeader = session.headers["host"]?.trim()?.lowercase(Locale.US)
        if (hostHeader != expectedHostHeader.lowercase(Locale.US)) {
            return plainText(Response.Status.FORBIDDEN, "Forbidden host")
        }

        if (tokenConsumed) {
            return plainText(STATUS_GONE, "本次升级会话已结束，请在车机重新开启")
        }

        val uri = session.uri.orEmpty()
        return when {
            session.method == Method.GET && uri == "/push/$sessionToken" -> {
                serveUploadPage()
            }
            session.method == Method.POST && uri == "/upload" -> {
                handleUpload(session, expectedHostHeader)
            }
            else -> {
                plainText(Response.Status.NOT_FOUND, "Not Found")
            }
        }
    }

    private fun serveUploadPage(): Response {
        val safePkg = escapeHtml(expectedPackageName)
        val safeToken = escapeHtml(sessionToken)
        val html = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width,initial-scale=1" />
            <title>星瑞 CarPlay 局域网秒推升级</title>
            <style>
            body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#111318;color:#f5f5f7;margin:0;padding:24px;}
            .card{max-width:460px;margin:24px auto;background:#1c1f26;border-radius:18px;padding:22px;}
            h1{font-size:20px;margin:0 0 8px;}
            p{font-size:14px;color:#aeb4c0;line-height:1.5;}
            input[type=file]{width:100%;margin:16px 0;color:#f5f5f7;}
            button{width:100%;height:46px;border:none;border-radius:999px;background:#0a84ff;color:#fff;font-size:16px;font-weight:600;}
            button:disabled{opacity:.5;}
            #status{margin-top:14px;font-size:14px;word-break:break-all;}
            </style>
            </head>
            <body>
            <div class="card">
              <h1>星瑞 CarPlay 5GHz 局域网升级</h1>
              <p>仅接收包名 <b>$safePkg</b> 的 APK。上传完成后请在车机屏幕核对版本与 SHA-256 并点击「确认安装」。</p>
              <input id="file" type="file" accept=".apk,application/vnd.android.package-archive" />
              <button id="btn">推送到车机</button>
              <div id="status"></div>
            </div>
            <script>
            const TOKEN = "$safeToken";
            const btn = document.getElementById('btn');
            const status = document.getElementById('status');
            btn.onclick = () => {
              const input = document.getElementById('file');
              const f = input.files && input.files[0];
              if (!f) { status.textContent = '请先选择 .apk 安装包'; return; }
              if (!f.name.toLowerCase().endsWith('.apk')) { status.textContent = '仅支持 .apk 文件'; return; }
              btn.disabled = true;
              status.textContent = '正在推送 0%…';
              const xhr = new XMLHttpRequest();
              xhr.open('POST', '/upload', true);
              xhr.setRequestHeader('X-Xingrui-Token', TOKEN);
              xhr.setRequestHeader('X-Apk-Filename', encodeURIComponent(f.name));
              xhr.setRequestHeader('Content-Type', 'application/octet-stream');
              xhr.upload.onprogress = (e) => {
                if (e.lengthComputable) {
                  const pct = Math.min(100, Math.round(e.loaded * 100 / e.total));
                  status.textContent = '正在推送 ' + pct + '%…';
                }
              };
              xhr.onload = () => {
                btn.disabled = false;
                status.textContent = xhr.responseText || ('状态码 ' + xhr.status);
              };
              xhr.onerror = () => {
                btn.disabled = false;
                status.textContent = '网络中断，请确认手机仍连在车机同一 5GHz 网络';
              };
              xhr.send(f);
            };
            </script>
            </body>
            </html>
        """.trimIndent()
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
            applySecurityHeaders(this)
        }
    }

    private fun handleUpload(session: IHTTPSession, expectedHostHeader: String): Response {
        val headerToken = session.headers["x-xingrui-token"]?.trim().orEmpty()
        if (!constantTimeEquals(headerToken)) {
            return plainText(Response.Status.FORBIDDEN, "无效或缺失安全令牌")
        }
        val origin = session.headers["origin"]?.trim()
        if (!origin.isNullOrEmpty() && !origin.equals("http://$expectedHostHeader", ignoreCase = true)) {
            return plainText(Response.Status.FORBIDDEN, "非法的请求来源 Origin")
        }
        if (pendingApk != null) {
            return plainText(Response.Status.CONFLICT, "已有安装包等待车机屏幕确认，请先在车机操作")
        }
        val contentLength = session.headers["content-length"]?.trim()?.toLongOrNull()
            ?: return plainText(STATUS_LENGTH_REQUIRED, "仅支持带明确 Content-Length 的直传上传")
        if (contentLength < MIN_APK_BYTES || contentLength > MAX_APK_BYTES) {
            return plainText(STATUS_PAYLOAD_TOO_LARGE, "APK 体积超出允许范围（100KB–200MB）")
        }
        if (!uploadInProgress.compareAndSet(false, true)) {
            return plainText(Response.Status.CONFLICT, "已有上传正在进行，请稍候")
        }

        var tempFile: File? = null
        try {
            if (!storageDir.exists()) storageDir.mkdirs()
            val rawNameHeader = session.headers["x-apk-filename"]?.trim().orEmpty()
            val decodedName = runCatching {
                java.net.URLDecoder.decode(rawNameHeader, "UTF-8")
            }.getOrDefault(rawNameHeader)
            val safeName = AppUpdater.sanitizeApkFileName(decodedName.ifBlank { "lan-push.apk" })
            val baseCanonical = storageDir.canonicalPath + File.separator
            val finalFile = File(storageDir, safeName)
            check(finalFile.canonicalPath.startsWith(baseCanonical)) { "路径越界" }

            tempFile = File(storageDir, "$safeName.${System.nanoTime()}.part")
            check(tempFile.canonicalPath.startsWith(baseCanonical)) { "临时路径越界" }

            val digest = MessageDigest.getInstance("SHA-256")
            val input = session.inputStream
            var remaining = contentLength
            var checkedMagic = false
            val magicBuf = ByteArray(4)
            var magicRead = 0
            val buf = ByteArray(32 * 1024)

            FileOutputStream(tempFile).use { fos ->
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) {
                        throw IllegalStateException("上传连接提前中断")
                    }
                    if (!checkedMagic) {
                        val take = minOf(4 - magicRead, n)
                        System.arraycopy(buf, 0, magicBuf, magicRead, take)
                        magicRead += take
                        if (magicRead == 4) {
                            checkedMagic = true
                            val isZip = magicBuf[0] == 0x50.toByte() &&
                                magicBuf[1] == 0x4B.toByte() &&
                                magicBuf[2] == 0x03.toByte() &&
                                magicBuf[3] == 0x04.toByte()
                            if (!isZip) {
                                throw SecurityException("上传文件不是有效的 APK/ZIP 归档")
                            }
                        }
                    }
                    digest.update(buf, 0, n)
                    fos.write(buf, 0, n)
                    remaining -= n
                }
                fos.flush()
                fos.fd.sync()
            }

            val inspected = apkInspector.inspect(tempFile)
                ?: throw SecurityException("无法解析 APK 清单信息，已拒收")
            if (inspected.packageName != expectedPackageName) {
                throw SecurityException("APK 包名不匹配（预期 $expectedPackageName）")
            }

            if (finalFile.exists()) finalFile.delete()
            check(tempFile.renameTo(finalFile)) { "原子保存安装包失败" }
            tempFile = null

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val pending = PendingLanApk(
                file = finalFile,
                fileName = safeName,
                packageName = inspected.packageName,
                versionName = inspected.versionName,
                versionCode = inspected.versionCode,
                sizeBytes = finalFile.length(),
                sha256 = sha256,
            )
            pendingApk = pending
            onApkPendingConfirmation(pending)
            return plainText(
                Response.Status.OK,
                "已接收 v${inspected.versionName} (${inspected.versionCode})，SHA-256: ${sha256.take(16)}… 请在车机屏幕点击「确认安装」。",
            )
        } catch (err: SecurityException) {
            tempFile?.delete()
            return plainText(Response.Status.BAD_REQUEST, LogSanitizer.sanitize(err.message ?: "安全校验未通过"))
        } catch (err: Throwable) {
            tempFile?.delete()
            return plainText(Response.Status.INTERNAL_ERROR, "接收失败：${LogSanitizer.sanitize(err.message)}")
        } finally {
            uploadInProgress.set(false)
        }
    }

    private fun constantTimeEquals(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        return MessageDigest.isEqual(tokenBytes, candidate.toByteArray(Charsets.US_ASCII))
    }

    private fun plainText(status: Response.IStatus, text: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", text).apply {
            applySecurityHeaders(this)
            if (status.requestStatus >= 400) {
                // 早退错误响应可能未消费完请求体，显式关闭连接避免 HTTP/1.1 Keep-Alive 流错位与 Broken pipe。
                addHeader("Connection", "close")
            }
        }

    private fun applySecurityHeaders(response: Response) {
        response.addHeader(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'; form-action 'self'",
        )
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Referrer-Policy", "no-referrer")
    }

    companion object {
        const val MIN_APK_BYTES = 100L * 1024L
        const val MAX_APK_BYTES = 200L * 1024L * 1024L

        private fun statusOf(code: Int, description: String): Response.IStatus = object : Response.IStatus {
            override fun getRequestStatus(): Int = code
            override fun getDescription(): String = "$code $description"
        }

        private val STATUS_GONE = statusOf(410, "Gone")
        private val STATUS_LENGTH_REQUIRED = statusOf(411, "Length Required")
        private val STATUS_PAYLOAD_TOO_LARGE = statusOf(413, "Payload Too Large")

        fun defaultAndroidInspector(context: Context): ApkInspector = ApkInspector { file ->
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return@ApkInspector null
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            InspectedApk(
                packageName = info.packageName ?: return@ApkInspector null,
                versionName = info.versionName ?: "unknown",
                versionCode = vCode,
            )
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

        /** 优先返回车机活动热点/Wi-Fi 的私有 IPv4，便于手机 5GHz 直连。 */
        fun findPreferredLanIpv4(): String? {
            val candidates = mutableListOf<Pair<Int, String>>()
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                    val name = iface.name.lowercase(Locale.US)
                    val priority = when {
                        name.startsWith("ap") || name.startsWith("swlan") || name.contains("p2p") -> 0
                        name.startsWith("wlan") -> 1
                        else -> 2
                    }
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            candidates.add(priority to addr.hostAddress!!)
                        }
                    }
                }
            }
            return candidates.minByOrNull { it.first }?.second
        }
    }
}

/**
 * 进程级局域网秒推升级控制器：
 * - 统一管理 LanApkPushServer 与按需伴生 LocalOnlyHotspotManager（解决进设置页后车机无现成 5GHz 局域网的痛点）；
 * - 在关闭弹窗、STRMODE 熄火或一键退出时同步关闭 HTTP 服务与伴生热点，保证 0 驻留。
 */
object LanApkPushController {
    private val lock = Any()
    private val sessionGeneration = AtomicLong(0L)
    private var server: LanApkPushServer? = null
    private var tempHotspot: WirelessHotspotManager? = null

    fun start(
        context: Context,
        onApkPendingConfirmation: (LanApkPushServer.PendingLanApk) -> Unit,
    ): Result<LanApkPushServer.ActiveSessionInfo> = runCatching {
        stop()
        val myGen = sessionGeneration.incrementAndGet()
        val appContext = context.applicationContext
        val storageDir = File(appContext.cacheDir, "lan_updates").apply {
            mkdirs()
            // 仅在开启新一轮推送前清理上次遗留的旧 APK，绝不在安装途中删除
            listFiles()?.forEach { child -> runCatching { child.delete() } }
        }

        var lanIp = LanApkPushServer.findPreferredLanIpv4()
        var startedHotspot: WirelessHotspotManager? = null
        var hotspotInfo: WirelessHotspotInfo? = null
        if (lanIp == null) {
            // 无现成局域网时优先走 System5GhzSoftApManager（5GHz 频段 + 完整 DHCP），失败再回退 LocalOnlyHotspotManager
            var sysError: Throwable? = null
            val sys5g = runCatching { System5GhzSoftApManager(appContext) }.getOrNull()
            if (sys5g != null) {
                try {
                    val info = sys5g.start(10_000L)
                    if (sessionGeneration.get() != myGen) {
                        runCatching { sys5g.close() }
                        throw IllegalStateException("推送通道启动已被取消或进入熄火休眠")
                    }
                    startedHotspot = sys5g
                    hotspotInfo = info
                    lanIp = (info.hostAddress as? Inet4Address)?.hostAddress
                        ?: LanApkPushServer.findPreferredLanIpv4()
                } catch (err: Throwable) {
                    runCatching { sys5g.close() }
                    if (err is IllegalStateException && err.message?.contains("取消") == true) throw err
                    sysError = err
                }
            }

            if (lanIp == null && startedHotspot == null) {
                val fallbackManager = LocalOnlyHotspotManager(appContext)
                try {
                    val info = fallbackManager.start(10_000L)
                    if (sessionGeneration.get() != myGen) {
                        runCatching { fallbackManager.close() }
                        throw IllegalStateException("推送通道启动已被取消或进入熄火休眠")
                    }
                    startedHotspot = fallbackManager
                    hotspotInfo = info
                    lanIp = (info.hostAddress as? Inet4Address)?.hostAddress
                        ?: LanApkPushServer.findPreferredLanIpv4()
                } catch (err: Throwable) {
                    runCatching { fallbackManager.close() }
                    if (err is IllegalStateException && err.message?.contains("取消") == true) throw err
                    val detail = listOfNotNull(
                        sysError?.message?.let { "5GHzSoftAP=${LogSanitizer.sanitize(it)}" },
                        "LocalOnly=${LogSanitizer.sanitize(err.message)}",
                    ).joinToString("; ")
                    throw IllegalStateException(
                        "当前未连接 Wi-Fi 且无法拉起临时 5GHz 热点，请先开启车机 Wi-Fi 或热点（$detail）",
                    )
                }
            }
        }
        val boundIp = lanIp ?: run {
            runCatching { startedHotspot?.close() }
            throw IllegalStateException("未检测到可用局域网 IPv4 地址")
        }

        val httpServer = LanApkPushServer(
            storageDir = storageDir,
            expectedPackageName = appContext.packageName,
            boundHost = boundIp,
            requestedPort = 0,
            apkInspector = LanApkPushServer.defaultAndroidInspector(appContext),
            onApkPendingConfirmation = onApkPendingConfirmation,
        )
        try {
            httpServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        } catch (err: Throwable) {
            runCatching { httpServer.stop() }
            runCatching { startedHotspot?.close() }
            throw err
        }

        val accepted = synchronized(lock) {
            if (sessionGeneration.get() != myGen) {
                false
            } else {
                server = httpServer
                tempHotspot = startedHotspot
                true
            }
        }
        if (!accepted) {
            runCatching { httpServer.stop() }
            runCatching { startedHotspot?.close() }
            throw IllegalStateException("推送通道启动已被取消或进入熄火休眠")
        }
        LanApkPushServer.ActiveSessionInfo(
            url = httpServer.pushPageUrl(),
            host = boundIp,
            port = httpServer.listeningPort,
            temporaryHotspotSsid = hotspotInfo?.ssid,
            temporaryHotspotPassphrase = hotspotInfo?.passphrase,
        )
    }

    fun rejectPendingApk() {
        synchronized(lock) { server }?.rejectPendingApk()
    }

    /** 必须在后台 IO 线程调用：避免拷贝最高 200MB APK 与 fsync 阻塞主线程触发 ANR。 */
    fun confirmAndInstall(
        context: Context,
        onAsyncResult: (ok: Boolean, message: String) -> Unit,
    ): LanApkInstaller.InstallOutcome {
        val pending = synchronized(lock) { server }?.markConfirmedAndConsumeToken()
            ?: return LanApkInstaller.InstallOutcome.Failed("没有待确认的安装包")
        // 确认安装后立即关闭监听与伴生热点，但保留 APK 文件供安装器读取
        stop()
        return LanApkInstaller.installConfirmedApk(context, pending.file, onAsyncResult)
    }

    fun stop() {
        sessionGeneration.incrementAndGet()
        val oldServer: LanApkPushServer?
        val oldHotspot: WirelessHotspotManager?
        synchronized(lock) {
            oldServer = server
            oldHotspot = tempHotspot
            server = null
            tempHotspot = null
        }
        runCatching { oldServer?.stop() }
        runCatching { oldHotspot?.close() }
    }
}
