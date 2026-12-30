package com.shilapi.xcertplay.xingrui.probe

import android.content.Context
import android.util.Base64
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.trip.TripAtomicJsonStore
import fi.iki.elonen.NanoHTTPD
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/**
 * 免 U 盘实车诊断日志直传 GitHub 与手机扫码快传服务（严格遵循本地工具安全五标尺）：
 * 1) 车机直传 GitHub：仅允许官方 `https://api.github.com:443` 白名单、禁用重定向、DNS 校验公网 IP 防 SSRF，
 *    上传正文强制先经 LogSanitizer.sanitize() 脱敏；
 * 2) 密钥隔离：严禁在源码/APK 中硬编码任何 Token；可选 Fine-Grained PAT 仅存 App 私有 MODE_PRIVATE 配置，
 *    绝不向 UI、日志或 HTTP 接口回显明文，支持一键清除；
 * 3) 手机扫码局域网通道：单次 128-bit 随机 Token（仅驻内存恒定时间比对）+ Host 绑定 IP 白名单防 DNS 重绑定 +
 *    全动态字段 HTML 实体转义 + 严格 CSP（仅放行 'self' 与 https://api.github.com）；
 * 4) 零耗电红线：仅用户主动点开时启动，退出设置/切后台超时/STRMODE <=100ms 立即 stop() 释放端口。
 */
object GitHubProbeUploader {
    const val DEFAULT_REPO = "xiwenran/xingrui-carplay"
    const val DEFAULT_BRANCH = "feat/v0.2-foundation-ci"
    const val DEFAULT_PROBES_DIR = "docs/probes"
    private const val ALLOWED_API_HOST = "api.github.com"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 18_000
    private const val MAX_UPLOAD_BYTES = 1_500_000

    private const val PREFS_NAME = "xingrui_github_probe_cfg"
    private const val KEY_PAT = "pat"
    private const val KEY_BRANCH = "branch"

    data class UploadResult(
        val ok: Boolean,
        val htmlUrl: String? = null,
        val message: String,
    )

    fun saveToken(context: Context, rawToken: String?, branch: String? = null) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleaned = rawToken?.trim().orEmpty()
        val edit = prefs.edit()
        if (cleaned.isEmpty()) {
            edit.remove(KEY_PAT)
        } else {
            edit.putString(KEY_PAT, cleaned)
        }
        val cleanBranch = branch?.trim().orEmpty()
        if (cleanBranch.isNotEmpty() && isValidBranchName(cleanBranch)) {
            edit.putString(KEY_BRANCH, cleanBranch)
        }
        edit.apply()
    }

    fun clearToken(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PAT)
            .apply()
    }

    fun hasSavedToken(context: Context): Boolean =
        !loadTokenInternal(context).isNullOrBlank()

    fun loadBranch(context: Context): String {
        val saved = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BRANCH, null)
            ?.trim()
            .orEmpty()
        return if (saved.isNotEmpty() && isValidBranchName(saved)) saved else DEFAULT_BRANCH
    }

    /** 仅返回脱敏尾号提示，绝不暴露明文 Token。 */
    fun maskedTokenHint(context: Context): String {
        val tok = loadTokenInternal(context) ?: return "未绑定（扫码可在手机一键传 GitHub）"
        val suffix = tok.takeLast(4)
        return "已绑定本机直传 (****$suffix)"
    }

    private fun loadTokenInternal(context: Context): String? =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PAT, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /** 纯 JVM 可测：严格校验 GitHub Contents API 官方 HTTPS:443 白名单。 */
    internal fun validateOfficialApiUrl(rawUrl: String): URI {
        val uri = URI(rawUrl)
        require(uri.scheme.equals("https", ignoreCase = true)) { "仅允许 HTTPS 协议" }
        require(uri.userInfo == null) { "禁止 URL 内嵌凭据" }
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        require(host == ALLOWED_API_HOST) { "仅允许访问官方 $ALLOWED_API_HOST" }
        val port = if (uri.port == -1) 443 else uri.port
        require(port == 443) { "仅允许 443 端口" }
        val path = uri.rawPath.orEmpty()
        require(path.startsWith("/repos/$DEFAULT_REPO/contents/$DEFAULT_PROBES_DIR/")) {
            "仅允许上传至 $DEFAULT_REPO/$DEFAULT_PROBES_DIR/"
        }
        require(".." !in path) { "禁止路径穿越" }
        return uri
    }

    internal fun sanitizeProbeFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
        val ensured = if (base.endsWith(".txt", ignoreCase = true)) base else "$base.txt"
        return ensured.take(80).ifBlank { "xingrui_probe_upload.txt" }
    }

    internal fun isValidBranchName(branch: String): Boolean =
        branch.length in 1..64 &&
            branch.matches(Regex("^[A-Za-z0-9._/-]+$")) &&
            ".." !in branch &&
            !branch.startsWith("/") &&
            !branch.endsWith("/")

    internal fun buildContentsApiUrl(fileName: String): String {
        val safeName = sanitizeProbeFileName(fileName)
        return "https://$ALLOWED_API_HOST/repos/$DEFAULT_REPO/contents/$DEFAULT_PROBES_DIR/$safeName"
    }

    /** 在后台线程调用：将脱敏诊断文本直接 PUT 到 GitHub 仓库 docs/probes/ 目录。 */
    fun uploadProbeToGitHub(
        context: Context,
        fileName: String,
        rawReportText: String,
        overrideToken: String? = null,
        overrideBranch: String? = null,
    ): UploadResult {
        val token = overrideToken?.trim()?.takeIf { it.isNotEmpty() }
            ?: loadTokenInternal(context)
            ?: return UploadResult(
                ok = false,
                message = "车机尚未绑定 GitHub Token，请点「手机扫码传日志」在手机端一键上传或同步 Token",
            )
        val branch = overrideBranch?.trim()?.takeIf { isValidBranchName(it) } ?: loadBranch(context)
        return uploadProbeToGitHubDirect(
            token = token,
            fileName = fileName,
            rawReportText = rawReportText,
            branch = branch,
        )
    }

    internal fun uploadProbeToGitHubDirect(
        token: String,
        fileName: String,
        rawReportText: String,
        branch: String = DEFAULT_BRANCH,
    ): UploadResult {
        val safeName = sanitizeProbeFileName(fileName)
        val sanitized = LogSanitizer.sanitize(rawReportText)
        val payloadBytes = sanitized.toByteArray(Charsets.UTF_8)
        if (payloadBytes.isEmpty()) {
            return UploadResult(ok = false, message = "诊断日志为空，未上传")
        }
        if (payloadBytes.size > MAX_UPLOAD_BYTES) {
            return UploadResult(ok = false, message = "日志超过 1.5MB 安全上限，已拒绝上传")
        }
        if (!isValidBranchName(branch)) {
            return UploadResult(ok = false, message = "目标分支名非法")
        }
        val apiUrl = buildContentsApiUrl(safeName)
        val uri = runCatching { validateOfficialApiUrl(apiUrl) }
            .getOrElse { return UploadResult(ok = false, message = "URL 校验失败: ${LogSanitizer.sanitize(it.message)}") }

        // DNS 校验确保解析结果为真实公网 IP，防内网 SSRF
        val addrs = runCatching { InetAddress.getAllByName(uri.host) }
            .getOrElse { return UploadResult(ok = false, message = "无法连接 GitHub（请检查车机是否联网或改用手机扫码上传）") }
        if (addrs.isEmpty() || addrs.any { isNonPublicAddress(it) }) {
            return UploadResult(ok = false, message = "目标域名解析到非公网地址，已拦截")
        }

        val b64Content = Base64.encodeToString(payloadBytes, Base64.NO_WRAP)
        val bodyJson = TripAtomicJsonStore.encode(
            mapOf(
                "message" to "probe: upload $safeName from car head-unit",
                "content" to b64Content,
                "branch" to branch,
            ),
        )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("User-Agent", "XingruiCarPlay-ProbeUploader")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(bodyJson) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(4096) }.orEmpty()
            if (code in 200..299) {
                val htmlUrl = extractJsonStringField(respText, "html_url")
                UploadResult(
                    ok = true,
                    htmlUrl = htmlUrl,
                    message = "已直传 GitHub：$DEFAULT_PROBES_DIR/$safeName（分支 $branch）",
                )
            } else {
                val apiMsg = extractJsonStringField(respText, "message").orEmpty()
                val hint = when (code) {
                    401, 403 -> "GitHub 鉴权失败（HTTP $code），请检查 Token 是否有本仓库 Contents 写权限"
                    404 -> "目标仓库或分支不存在（HTTP 404，分支 $branch）"
                    422 -> "同名文件已存在或参数冲突（HTTP 422）"
                    else -> "上传失败（HTTP $code）：${LogSanitizer.sanitize(apiMsg)}"
                }
                UploadResult(ok = false, message = hint)
            }
        } catch (err: Throwable) {
            UploadResult(
                ok = false,
                message = "网络异常（可改用手机扫码直传）：${LogSanitizer.sanitize(err.message ?: err.javaClass.simpleName)}",
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    internal fun extractJsonStringField(jsonText: String, key: String): String? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val raw = pattern.find(jsonText)?.groupValues?.getOrNull(1) ?: return null
        return raw.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\/", "/").trim().takeIf { it.isNotEmpty() }
    }

    private fun isNonPublicAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        if (addr is Inet4Address && bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 100 && b1 in 64..127) return true // CGNAT 100.64.0.0/10
            if (b0 == 0 || b0 >= 224) return true
        } else if (addr is Inet6Address && bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            if ((b0 and 0xFE) == 0xFC) return true // Unique Local fc00::/7
        }
        return false
    }
}

/**
 * 免 U 盘手机扫码收日志 + 手机直传 GitHub 局域网微服务：
 * - 单次 128-bit 随机 Token（仅驻内存，恒定时间比对）+ Host 白名单防 DNS 重绑定；
 * - 手机扫码可：1) 一键下载完整 .txt；2) 用手机 5G 网络直接上传 GitHub docs/probes/；
 *   3) 可选同步 Fine-Grained PAT 到车机私有存储以启用车机一键直传；4) 零 Token 复制关键摘要跳 GitHub Issue。
 */
class ProbeLanShareServer(
    private val fileName: String,
    rawReportText: String,
    private val boundHost: String,
    private val defaultBranch: String = GitHubProbeUploader.DEFAULT_BRANCH,
    private val onBindCarToken: (token: String, branch: String) -> Unit = { _, _ -> },
    requestedPort: Int = 0,
) : NanoHTTPD(boundHost, requestedPort) {

    private val sanitizedReport: String = LogSanitizer.sanitize(rawReportText)
    private val safeFileName: String = GitHubProbeUploader.sanitizeProbeFileName(fileName)
    private val sessionToken: String = generateSecureTokenHex(16)
    private val tokenBytes: ByteArray = sessionToken.toByteArray(Charsets.US_ASCII)

    fun shareUrl(): String = "http://$boundHost:$listeningPort/probe/$sessionToken"

    internal fun currentTokenForTest(): String = sessionToken

    override fun serve(session: IHTTPSession): Response {
        val expectedHost = "$boundHost:$listeningPort"
        val hostHeader = session.headers["host"]?.trim()?.lowercase(Locale.US)
        if (hostHeader != expectedHost.lowercase(Locale.US)) {
            return plainText(Response.Status.FORBIDDEN, "Forbidden host")
        }

        val rawUri = session.uri.orEmpty()
        val prefix = "/probe/"
        if (!rawUri.startsWith(prefix)) {
            return plainText(Response.Status.NOT_FOUND, "Not Found")
        }
        val after = rawUri.substring(prefix.length)
        val slash = after.indexOf('/')
        val candidateToken = if (slash < 0) after else after.substring(0, slash)
        if (!constantTimeEquals(candidateToken)) {
            return plainText(Response.Status.FORBIDDEN, "Invalid token")
        }
        val subPath = if (slash < 0) "" else after.substring(slash)

        return when {
            (subPath.isEmpty() || subPath == "/") && session.method == Method.GET -> servePageHtml()
            subPath == "/raw" && session.method == Method.GET -> serveRawProbeText()
            subPath == "/bind-token" && session.method == Method.POST -> handleBindToken(session)
            else -> plainText(Response.Status.METHOD_NOT_ALLOWED, "Not supported")
        }
    }

    private fun handleBindToken(session: IHTTPSession): Response {
        val headerToken = session.headers["x-xingrui-token"]?.trim().orEmpty()
        if (!constantTimeEquals(headerToken)) {
            return plainText(Response.Status.FORBIDDEN, "Invalid header token")
        }
        val files = HashMap<String, String>()
        runCatching { session.parseBody(files) }
        val rawBody = files["postData"].orEmpty()
        if (rawBody.length > 4096) {
            return plainText(Response.Status.BAD_REQUEST, "Payload too large")
        }
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return plainText(Response.Status.BAD_REQUEST, "Invalid JSON")
        }
        val pat = GitHubProbeUploader.extractJsonStringField(trimmed, "token").orEmpty()
        val branch = GitHubProbeUploader.extractJsonStringField(trimmed, "branch").orEmpty().ifBlank { defaultBranch }
        if (branch.isNotEmpty() && !GitHubProbeUploader.isValidBranchName(branch)) {
            return plainText(Response.Status.BAD_REQUEST, "Invalid branch")
        }
        onBindCarToken(pat, branch)
        val msg = if (pat.isEmpty()) "已清除车机保存的 GitHub Token" else "已安全保存至车机私有存储，下次车机联网可一键直传"
        val json = TripAtomicJsonStore.encode(mapOf("ok" to true, "message" to msg))
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json).apply {
            applySecurityHeaders(this)
        }
    }

    private fun serveRawProbeText(): Response {
        val resp = newFixedLengthResponse(Response.Status.OK, "text/plain; charset=utf-8", sanitizedReport)
        resp.addHeader("Content-Disposition", "attachment; filename=\"$safeFileName\"")
        resp.addHeader("X-Content-Type-Options", "nosniff")
        resp.addHeader("Cache-Control", "no-store")
        resp.addHeader("Referrer-Policy", "no-referrer")
        resp.addHeader("Content-Security-Policy", "default-src 'none'; sandbox")
        return resp
    }

    private fun servePageHtml(): Response {
        val sizeKb = (sanitizedReport.toByteArray(Charsets.UTF_8).size + 1023) / 1024
        val previewSnippet = extractCompactSummary(sanitizedReport)
        val safeNameHtml = escapeHtml(safeFileName)
        val safeBranchHtml = escapeHtml(defaultBranch)
        val safeRepoHtml = escapeHtml(GitHubProbeUploader.DEFAULT_REPO)
        val safePreviewHtml = escapeHtml(previewSnippet)
        val rawUrl = escapeHtml("/probe/$sessionToken/raw")
        val bindUrl = escapeHtml("/probe/$sessionToken/bind-token")
        val safeTokJs = escapeHtml(sessionToken)

        val html = """
            <!doctype html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
            <title>星瑞诊断日志 · 免U盘直传 GitHub</title>
            <style>
            :root{--bg:#0b0d12;--card:#161b24;--line:rgba(255,255,255,.1);--txt:#f4f7fb;--sub:#8f9bb0;--blue:#0a84ff;--green:#32d74b;--red:#ff5e66;}
            *{box-sizing:border-box;}
            body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:var(--bg);color:var(--txt);margin:0;padding:16px 14px 36px;}
            .wrap{max-width:740px;margin:0 auto;}
            h1{font-size:19px;margin:0 0 6px;}
            .sub{font-size:13px;color:var(--sub);margin:0 0 14px;line-height:1.5;}
            .card{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:14px;margin-bottom:12px;}
            .card h2{font-size:15px;margin:0 0 8px;}
            .row{display:flex;gap:8px;flex-wrap:wrap;align-items:center;}
            .btn{display:inline-block;padding:10px 14px;border-radius:999px;border:none;background:#263042;color:#fff;font-size:13.5px;font-weight:600;text-decoration:none;cursor:pointer;}
            .btn.primary{background:var(--blue);}
            .btn.green{background:#1f7a3e;}
            .btn.danger{background:#522026;color:#ff949a;}
            input{width:100%;padding:10px 12px;border-radius:10px;border:1px solid var(--line);background:#0f131b;color:var(--txt);font-size:13.5px;margin:6px 0 10px;}
            label{font-size:12px;color:var(--sub);display:block;}
            .status{font-size:13px;margin-top:10px;line-height:1.5;word-break:break-all;}
            .ok{color:var(--green);}
            .err{color:var(--red);}
            pre{background:#0e1219;border:1px solid var(--line);border-radius:12px;padding:10px;font-size:11.5px;line-height:1.45;color:#cbd5e1;overflow-x:auto;max-height:36vh;white-space:pre-wrap;word-break:break-all;}
            </style>
            </head>
            <body>
            <div class="wrap">
              <h1>星瑞车机诊断日志 · 免 U 盘快传</h1>
              <p class="sub">文件：<b>$safeNameHtml</b>（约 $sizeKb KB，已完成敏感信息自动脱敏）</p>

              <div class="card">
                <h2>方式一：直接下载 / 零 Token 提 Issue</h2>
                <div class="row">
                  <a class="btn primary" href="$rawUrl">下载完整 .txt 到手机</a>
                  <button class="btn" id="copyIssueBtn">复制关键诊断并跳 GitHub Issue</button>
                </div>
                <div class="status" id="quickStatus"></div>
              </div>

              <div class="card">
                <h2>方式二：手机直传 GitHub 仓库（推荐，免插 U 盘）</h2>
                <p class="sub">填入一次仅限 <code>$safeRepoHtml</code> Contents 写权限的 GitHub Token（只保存在你手机 Safari 本地，不进代码库）：</p>
                <label for="pat">GitHub Fine-Grained Token</label>
                <input id="pat" type="password" autocomplete="off" placeholder="github_pat_..." />
                <label for="branch">上传目标分支</label>
                <input id="branch" type="text" value="$safeBranchHtml" />
                <div class="row">
                  <button class="btn green" id="uploadGhBtn">一键上传到 GitHub docs/probes/</button>
                  <button class="btn" id="syncCarBtn">同步 Token 到车机（启用车机直传）</button>
                  <button class="btn danger" id="clearCarBtn">清除车机 Token</button>
                </div>
                <div class="status" id="ghStatus"></div>
              </div>

              <div class="card">
                <h2>核心诊断摘要预览（含仪表飞屏状态）</h2>
                <pre id="preview">$safePreviewHtml</pre>
              </div>
            </div>
            <script>
            const RAW_URL = '$rawUrl';
            const BIND_URL = '$bindUrl';
            const SESSION_TOKEN = '$safeTokJs';
            const FILE_NAME = '$safeNameHtml';
            const REPO = '$safeRepoHtml';
            const patEl = document.getElementById('pat');
            const branchEl = document.getElementById('branch');
            const ghStatus = document.getElementById('ghStatus');
            const quickStatus = document.getElementById('quickStatus');
            try {
              const savedPat = localStorage.getItem('xingrui_gh_pat');
              const savedBr = localStorage.getItem('xingrui_gh_branch');
              if (savedPat) patEl.value = savedPat;
              if (savedBr) branchEl.value = savedBr;
            } catch (e) {}

            function utf8ToBase64(str) {
              const bytes = new TextEncoder().encode(str);
              let bin = '';
              const chunk = 0x8000;
              for (let i = 0; i < bytes.length; i += chunk) {
                bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
              }
              return btoa(bin);
            }

            document.getElementById('copyIssueBtn').addEventListener('click', async () => {
              const txt = document.getElementById('preview').textContent || '';
              try { await navigator.clipboard.writeText(txt); } catch (e) {}
              quickStatus.className = 'status ok';
              quickStatus.textContent = '已复制关键诊断摘要，正在打开 GitHub 新建 Issue 页面…';
              const title = encodeURIComponent('实车诊断日志 ' + FILE_NAME);
              window.open('https://github.com/' + REPO + '/issues/new?title=' + title, '_blank');
            });

            document.getElementById('uploadGhBtn').addEventListener('click', async () => {
              const pat = (patEl.value || '').trim();
              const branch = (branchEl.value || '').trim() || '$safeBranchHtml';
              if (!pat) {
                ghStatus.className = 'status err';
                ghStatus.textContent = '请先填入 GitHub Fine-Grained Token';
                return;
              }
              try {
                localStorage.setItem('xingrui_gh_pat', pat);
                localStorage.setItem('xingrui_gh_branch', branch);
              } catch (e) {}
              ghStatus.className = 'status';
              ghStatus.textContent = '正在拉取完整日志并上传至 GitHub…';
              try {
                const rawResp = await fetch(RAW_URL);
                if (!rawResp.ok) throw new Error('拉取本地日志失败 HTTP ' + rawResp.status);
                const fullText = await rawResp.text();
                const apiUrl = 'https://api.github.com/repos/' + REPO + '/contents/docs/probes/' + encodeURIComponent(FILE_NAME);
                const putResp = await fetch(apiUrl, {
                  method: 'PUT',
                  headers: {
                    'Accept': 'application/vnd.github+json',
                    'Authorization': 'Bearer ' + pat,
                    'X-GitHub-Api-Version': '2022-11-28',
                    'Content-Type': 'application/json'
                  },
                  body: JSON.stringify({
                    message: 'probe: upload ' + FILE_NAME + ' via phone',
                    content: utf8ToBase64(fullText),
                    branch: branch
                  })
                });
                const data = await putResp.json().catch(() => ({}));
                if (putResp.ok) {
                  ghStatus.className = 'status ok';
                  ghStatus.textContent = '上传成功！文件已入库：docs/probes/' + FILE_NAME + '（分支 ' + branch + '）';
                } else {
                  ghStatus.className = 'status err';
                  ghStatus.textContent = '上传失败（HTTP ' + putResp.status + '）：' + (data.message || '请检查 Token 权限或分支名');
                }
              } catch (err) {
                ghStatus.className = 'status err';
                ghStatus.textContent = '上传异常（若当前连着车机无网热点，请先切回手机 5G/蜂窝网络再点上传）：' + err.message;
              }
            });

            async function syncToCar(tokenVal) {
              const branch = (branchEl.value || '').trim() || '$safeBranchHtml';
              ghStatus.className = 'status';
              ghStatus.textContent = '正在同步至车机私有存储…';
              try {
                const r = await fetch(BIND_URL, {
                  method: 'POST',
                  headers: {
                    'Content-Type': 'application/json',
                    'X-Xingrui-Token': SESSION_TOKEN
                  },
                  body: JSON.stringify({ token: tokenVal, branch: branch })
                });
                const d = await r.json().catch(() => ({}));
                ghStatus.className = r.ok ? 'status ok' : 'status err';
                ghStatus.textContent = d.message || (r.ok ? '操作成功' : '同步失败 HTTP ' + r.status);
              } catch (e) {
                ghStatus.className = 'status err';
                ghStatus.textContent = '同步失败：' + e.message;
              }
            }

            document.getElementById('syncCarBtn').addEventListener('click', () => {
              const pat = (patEl.value || '').trim();
              if (!pat) {
                ghStatus.className = 'status err';
                ghStatus.textContent = '请先填入 Token 再同步到车机';
                return;
              }
              try { localStorage.setItem('xingrui_gh_pat', pat); } catch (e) {}
              syncToCar(pat);
            });
            document.getElementById('clearCarBtn').addEventListener('click', () => syncToCar(''));
            </script>
            </body>
            </html>
        """.trimIndent()

        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
            applySecurityHeaders(this)
        }
    }

    private fun extractCompactSummary(report: String): String {
        val lines = report.lines()
        val head = lines.take(70)
        val tailIdx = lines.indexOfFirst { it.startsWith("[12.") }
        val tail = if (tailIdx >= 0) lines.drop(tailIdx).take(80) else emptyList()
        return buildString {
            appendLine(head.joinToString("\n"))
            if (tail.isNotEmpty()) {
                appendLine()
                appendLine("...（中间 VHAL 全量表已省略，下载 .txt 或上传 GitHub 包含完整内容）...")
                appendLine()
                append(tail.joinToString("\n"))
            }
        }.trim()
    }

    private fun applySecurityHeaders(resp: Response) {
        resp.addHeader(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self' https://api.github.com",
        )
        resp.addHeader("X-Content-Type-Options", "nosniff")
        resp.addHeader("Cache-Control", "no-store")
        resp.addHeader("Referrer-Policy", "no-referrer")
    }

    private fun plainText(status: Response.IStatus, msg: String): Response =
        newFixedLengthResponse(status, "text/plain; charset=utf-8", LogSanitizer.sanitize(msg)).apply {
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("Content-Security-Policy", "default-src 'none'")
        }

    private fun constantTimeEquals(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        return MessageDigest.isEqual(tokenBytes, candidate.toByteArray(Charsets.US_ASCII))
    }

    private fun generateSecureTokenHex(byteLen: Int): String {
        val bytes = ByteArray(byteLen)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun escapeHtml(raw: String): String = buildString(raw.length) {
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
