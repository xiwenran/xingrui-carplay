package com.shilapi.xcertplay.xingrui.update

/**
 * 苹果相机一键免密连车机 5GHz Wi-Fi 二维码矩阵助手：
 * 1) 严格按 ZXing / Apple Camera 标准生成 WIFI:T:WPA;S:<escapedSsid>;P:<escapedPass>;; 载荷；
 * 2) 完整转义反斜杠、分号、逗号、冒号与双引号，防止特殊字符导致 SSID/密码截断或字段注入；
 * 3) 支持一次生成「免密连 Wi-Fi 码 + 局域网推送链接码」双码组合，复用到零依赖 QrCodeMatrix。
 */
object WifiQrHelper {
    enum class SecurityType(val protocolValue: String) {
        WPA("WPA"),
        WEP("WEP"),
        NONE("nopass"),
    }

    data class DualQrPair(
        val wifiPayload: String,
        val wifiMatrix: QrCodeMatrix.Matrix,
        val pushUrl: String,
        val pushMatrix: QrCodeMatrix.Matrix,
    )

    /**
     * 按 Wi-Fi QR 规范转义字段中的特殊分隔符：\ ; , : "
     */
    fun escapeField(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length + 8)
        for (ch in raw) {
            when (ch) {
                '\\', ';', ',', ':', '"' -> {
                    sb.append('\\')
                    sb.append(ch)
                }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildWifiPayload(
        ssid: String,
        password: String,
        security: SecurityType = SecurityType.WPA,
        hidden: Boolean = false,
    ): String {
        require(ssid.isNotEmpty()) { "Wi-Fi SSID 不能为空" }
        if (security != SecurityType.NONE) {
            require(password.isNotEmpty()) { "加密 Wi-Fi 密码不能为空" }
        }
        val escapedSsid = escapeField(ssid)
        val sb = StringBuilder(64)
        sb.append("WIFI:T:").append(security.protocolValue)
        sb.append(";S:").append(escapedSsid)
        if (security != SecurityType.NONE) {
            sb.append(";P:").append(escapeField(password))
        }
        if (hidden) {
            sb.append(";H:true")
        }
        sb.append(";;")
        return sb.toString()
    }

    fun encodeWifiQrMatrix(
        ssid: String,
        password: String,
        security: SecurityType = SecurityType.WPA,
        hidden: Boolean = false,
    ): QrCodeMatrix.Matrix {
        val payload = buildWifiPayload(
            ssid = ssid,
            password = password,
            security = security,
            hidden = hidden,
        )
        return QrCodeMatrix.encode(payload)
    }

    fun buildDualQrPair(
        ssid: String,
        password: String,
        pushUrl: String,
        security: SecurityType = SecurityType.WPA,
        hidden: Boolean = false,
    ): DualQrPair {
        require(pushUrl.isNotBlank()) { "推送链接不能为空" }
        val wifiPayload = buildWifiPayload(
            ssid = ssid,
            password = password,
            security = security,
            hidden = hidden,
        )
        val wifiMatrix = QrCodeMatrix.encode(wifiPayload)
        val pushMatrix = QrCodeMatrix.encode(pushUrl.trim())
        return DualQrPair(
            wifiPayload = wifiPayload,
            wifiMatrix = wifiMatrix,
            pushUrl = pushUrl.trim(),
            pushMatrix = pushMatrix,
        )
    }
}
