package com.shilapi.xcertplay.xingrui.core

/**
 * 统一脱敏器（对齐安全标尺 ⑤）：
 * 过滤 UI 报错、HTTP 响应、内存环形日志与导出诊断文本中的敏感令牌、密钥、Cookie 与含中文的本机绝对路径。
 */
object LogSanitizer {
    private val BEARER_REGEX = Regex("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]{6,}")
    private val SK_KEY_REGEX = Regex("\\bsk-[A-Za-z0-9_-]{8,}\\b")
    private val TOKEN_HEADER_REGEX = Regex(
        "(?im)^(\\s*(?:X-Xingrui-Token|X-Echo-[A-Za-z0-9-]+-Token|Authorization|Cookie|Set-Cookie)\\s*:\\s*).+$",
    )
    private val QUERY_OR_KV_SECRET_REGEX = Regex(
        "(?i)\\b(token|passphrase|password|secret|sub|subp|apikey|api_key)(\\s*[=:]\\s*)([^\\s&;,'\"\\]]+)",
    )
    private val CJK_ABS_PATH_REGEX = Regex(
        "(^|[\\s=:\"'(\\[])/(?:[^\\s/:;\"'<>|)\\]]+/)+[^\\s/:;\"'<>|)\\]]*[\\u4E00-\\u9FFF][^\\s:;\"'<>|)\\]]*",
    )

    fun sanitize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var text = raw
        text = TOKEN_HEADER_REGEX.replace(text, "$1[REDACTED]")
        text = BEARER_REGEX.replace(text, "$1[REDACTED]")
        text = SK_KEY_REGEX.replace(text, "sk-[REDACTED]")
        text = QUERY_OR_KV_SECRET_REGEX.replace(text, "$1$2[REDACTED]")
        text = CJK_ABS_PATH_REGEX.replace(text, "$1[LOCAL_PATH_REDACTED]")
        return text
    }
}
