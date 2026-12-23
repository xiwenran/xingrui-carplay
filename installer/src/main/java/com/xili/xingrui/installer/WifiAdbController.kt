package com.xili.xingrui.installer

import android.content.Context
import android.net.wifi.WifiManager
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 临时无线调试（WiFi ADB 5555）受控开关：
 * - 默认关闭，绝不写入任何 persist.* 持久属性；
 * - 收到 STRMODE 熄火断电广播时 30ms 内立即关闭端口并停掉 adbd 监听，确保锁车零耗电。
 */
object WifiAdbController {
    const val DEFAULT_PORT = 5555

    data class AdbState(
        val enabled: Boolean,
        val ipAddress: String?,
        val statusText: String,
    )

    fun queryState(context: Context): AdbState {
        val portValue = getSystemProp(InstallerPolicy.TRANSIENT_ADB_PORT_PROP).trim()
        val enabled = portValue == DEFAULT_PORT.toString()
        val ip = resolveLanIpv4(context)
        val text = if (enabled) {
            if (ip != null) "已临时开启 · $ip:$DEFAULT_PORT（熄火自动关闭）"
            else "已临时开启端口 $DEFAULT_PORT（熄火自动关闭）"
        } else {
            "默认已关闭（仅开发推包时临时打开）"
        }
        return AdbState(enabled = enabled, ipAddress = ip, statusText = text)
    }

    fun setEnabled(context: Context, enable: Boolean): AdbState {
        if (enable) {
            runCatching {
                Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1)
            }
            setTransientProp(InstallerPolicy.TRANSIENT_ADB_PORT_PROP, DEFAULT_PORT.toString())
            setTransientProp(InstallerPolicy.CTL_STOP_PROP, "adbd")
            setTransientProp(InstallerPolicy.CTL_START_PROP, "adbd")
        } else {
            disableImmediately(context)
        }
        return queryState(context)
    }

    /** STRMODE 熄火休眠 <30ms 极速成对关断入口（零阻塞、零线程派生，同步复位 ADB_ENABLED=0）。 */
    fun disableImmediately(context: Context? = null) {
        val current = getSystemProp(InstallerPolicy.TRANSIENT_ADB_PORT_PROP).trim()
        if (current.isNotEmpty() && current != "-1" && current != "0") {
            setTransientProp(InstallerPolicy.TRANSIENT_ADB_PORT_PROP, "-1")
            setTransientProp(InstallerPolicy.CTL_STOP_PROP, "adbd")
        }
        if (context != null) {
            runCatching {
                Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0)
            }
        }
    }

    private fun getSystemProp(key: String): String = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        method.invoke(null, key, "") as? String ?: ""
    }.getOrDefault("")

    private fun setTransientProp(key: String, value: String): Boolean {
        if (!InstallerPolicy.isAllowedTransientSystemProp(key)) return false
        return runCatching {
            val cls = Class.forName("android.os.SystemProperties")
            val method = cls.getMethod("set", String::class.java, String::class.java)
            method.invoke(null, key, value)
            true
        }.getOrDefault(false)
    }

    private fun resolveLanIpv4(context: Context): String? {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return String.format(
                    "%d.%d.%d.%d",
                    ipInt and 0xff,
                    (ipInt shr 8) and 0xff,
                    (ipInt shr 16) and 0xff,
                    (ipInt shr 24) and 0xff,
                )
            }
        }
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }
}
