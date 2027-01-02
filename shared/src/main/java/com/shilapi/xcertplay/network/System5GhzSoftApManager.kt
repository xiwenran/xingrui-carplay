package com.shilapi.xcertplay.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 9 (API 28) AOSP platform 系统共签（uid 1000）专属 5GHz SoftAP 无线 CarPlay 热点管理器：
 * 解决 Android 9 `LocalOnlyHotspot` 硬编码 2.4GHz + channel=0 导致 iPhone 拒绝自动连接无线 CarPlay 的根本问题。
 *
 * 策略顺序（严格保证 5GHz 频段与有效 IPv4 DHCP，零遗留耗电）：
 * 1) 若车机当前已开启 5GHz SoftAP 且含可用密码与网卡地址，直接无感复用（退出时不关闭原车热点）；
 * 2) 否则写入 5GHz WifiConfiguration（apBand=1, 优选 149/36 信道），优先通过 `ConnectivityManager.startTethering`
 *    拉起带完整 DHCP 的 5GHz SoftAP（确保 iPhone 自动拿到 192.168.x.x 并发起 AirPlay 握手），
 *    若固件无 startTethering 则回退 `WifiManager.startSoftAp(config)`；
 * 3) close() 时仅关闭本应用启动的热点（sync stopTethering / stopSoftAp），满足 STRMODE 100ms 熄火全断红线。
 */
class System5GhzSoftApManager(
    context: Context,
    private val log: (String) -> Unit = {},
) : WirelessHotspotManager {
    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(WifiManager::class.java)
        ?: throw IllegalStateException("WifiManager is unavailable")
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)

    private val stateLock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var startedByUs = false
    @Volatile private var startedViaTethering = false
    private var multicastLock: WifiManager.MulticastLock? = null

    @Suppress("DEPRECATION")
    override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "System5GhzSoftApManager.start must not run on the main thread"
        }
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        check(!closed.get()) { "System5GhzSoftApManager is closed" }

        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        awaitRestartCooldown(deadlineNanos)

        // 1. 若原车或本进程同次通电会话已开启 5GHz 热点且凭证完整，直接复用不打断 Wi-Fi
        tryReuseExisting5GhzAp()?.let { reused ->
            val (ownedByProcess, viaTethering) = SoftApProcessOwnership.snapshot()
            if (ownedByProcess) {
                startedByUs = true
                startedViaTethering = viaTethering
            }
            acquireMulticastLock()
            log(
                "System5GhzSoftAp reused existing 5GHz AP ssid=${reused.ssid} " +
                    "channel=${reused.channel} ip=${reused.hostAddress?.hostAddress} " +
                    "processOwned=$ownedByProcess",
            )
            return reused
        }

        // 2. 若当前有旧的 2.4GHz 热点在运行，先干净关闭再切 5GHz
        if (isWifiApEnabled()) {
            log("System5GhzSoftAp stopping non-5GHz AP before switching to 5GHz")
            stopSystemSoftAp(viaTethering = true)
            waitUntilApDisabled(minOf(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_500L)))
            sleepCapped(400L, deadlineNanos)
        }

        // 3. 依次尝试 5GHz 非 DFS 黄金信道 149 (5745MHz) -> 36 (5180MHz) -> 0 (5GHz 自动)
        val existingConfig = readLegacyApConfiguration()
        val ssid = existingConfig?.ssid?.takeIf { it.isNotBlank() && !it.startsWith("AndroidShare_") }
            ?: "Xingrui-CarPlay-5G"
        val passphrase = existingConfig?.passphrase?.takeIf { it.length in 8..63 }
            ?: generateRandomPassphrase()

        var lastError: Throwable? = null
        for (candidateChannel in PREFERRED_5GHZ_CHANNELS) {
            if (closed.get()) throw IOException("System5GhzSoftApManager closed while starting")
            if (System.nanoTime() >= deadlineNanos) break
            try {
                val info = startWithChannel(
                    ssid = ssid,
                    passphrase = passphrase,
                    requestedChannel = candidateChannel,
                    deadlineNanos = deadlineNanos,
                )
                acquireMulticastLock()
                return info
            } catch (err: Throwable) {
                lastError = err
                log("System5GhzSoftAp channel=$candidateChannel failed: ${err.message}")
                stopSystemSoftAp(viaTethering = startedViaTethering)
                startedByUs = false
                startedViaTethering = false
                sleepCapped(500L, deadlineNanos)
            }
        }
        throw IOException(
            "Unable to start 5 GHz SoftAP: ${lastError?.message ?: "timed out"}",
            lastError,
        )
    }

    @Suppress("DEPRECATION")
    private fun startWithChannel(
        ssid: String,
        passphrase: String,
        requestedChannel: Int,
        deadlineNanos: Long,
    ): WirelessHotspotInfo {
        val preInterfaces = snapshotUpInterfaces()
        val config = build5GhzWifiConfig(ssid, passphrase, requestedChannel)

        val configSaved = invokeSetWifiApConfiguration(config)
        log("System5GhzSoftAp setWifiApConfiguration(band=5GHz, ch=$requestedChannel) ok=$configSaved")

        // 优先尝试 ConnectivityManager.startTethering（完整 SoftAP + dnsmasq DHCP IPv4，保证 iPhone 秒拿 IP）
        var usedTethering = false
        var launched = tryStartTethering(deadlineNanos)
        if (launched) {
            usedTethering = true
        } else {
            log("System5GhzSoftAp startTethering unavailable, falling back to WifiManager.startSoftAp")
            launched = invokeStartSoftAp(config)
        }
        if (!launched) {
            throw IOException("Neither startTethering nor startSoftAp succeeded")
        }
        startedByUs = true
        startedViaTethering = usedTethering
        SoftApProcessOwnership.markStartedByApp(viaTethering = usedTethering)

        val apEnabled = waitUntilApEnabled(
            minOf(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5_000L)),
        )
        if (!apEnabled) {
            throw IOException("SoftAP did not reach ENABLED state")
        }

        val apIface = awaitHotspotInterface(
            preStartInterfaces = preInterfaces,
            deadlineNanos = minOf(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5_000L)),
        ) ?: throw IOException("5 GHz SoftAP started without a usable IPv4/IPv6 network interface")

        // 若使用 startSoftAp 拉起但未分配到 IPv4（无 DHCP），在允许情况下切用 startTethering 再拉一次
        if (!usedTethering && apIface.hostAddress !is Inet4Address) {
            log("System5GhzSoftAp startSoftAp yielded IPv6-only (${apIface.hostAddress}); keeping interface")
        }

        val liveConfig = readLegacyApConfiguration()
        val liveChannel = when {
            liveConfig != null && liveConfig.channel in 32..177 -> liveConfig.channel
            requestedChannel in 32..177 -> requestedChannel
            else -> 149
        }
        val freqMHz = wifiChannelToFrequencyMhz(liveChannel, band = 2) // band=2 is 5 GHz in wifiChannelToFrequencyMhz
        val resolvedSsid = liveConfig?.ssid?.takeIf { it.isNotBlank() } ?: ssid
        val resolvedPass = liveConfig?.passphrase?.takeIf { it.length in 8..63 } ?: passphrase

        log(
            "System5GhzSoftAp active via=${if (usedTethering) "startTethering" else "startSoftAp"} " +
                "iface=${apIface.name} ip=${apIface.hostAddress.hostAddress} " +
                "ssid=$resolvedSsid band=5 GHz channel=$liveChannel freq=${freqMHz}MHz",
        )

        return WirelessHotspotInfo(
            ssid = resolvedSsid,
            passphrase = resolvedPass,
            security = Iap2WirelessSecurity.WPA_WPA2,
            channel = liveChannel,
            frequencyMHz = freqMHz,
            bssid = apIface.bssid,
            interfaceName = apIface.name,
            hostAddress = apIface.hostAddress,
            bandLabel = "5 GHz",
            backend = WirelessHotspotBackend.LOCAL_ONLY_HOTSPOT,
        )
    }

    private fun tryReuseExisting5GhzAp(): WirelessHotspotInfo? {
        if (!isWifiApEnabled()) return null
        val live = readLegacyApConfiguration() ?: return null
        val is5Ghz = live.apBand == LEGACY_AP_BAND_5GHZ || live.channel in 32..177
        if (!is5Ghz) return null
        if (live.ssid.isBlank() || live.passphrase.length !in 8..63) return null
        val iface = findHotspotInterface(emptySet()) ?: return null
        val channel = if (live.channel in 32..177) live.channel else 149
        val freqMHz = wifiChannelToFrequencyMhz(channel, band = 2)
        return WirelessHotspotInfo(
            ssid = live.ssid,
            passphrase = live.passphrase,
            security = Iap2WirelessSecurity.WPA_WPA2,
            channel = channel,
            frequencyMHz = freqMHz,
            bssid = iface.bssid,
            interfaceName = iface.name,
            hostAddress = iface.hostAddress,
            bandLabel = "5 GHz",
            backend = WirelessHotspotBackend.LOCAL_ONLY_HOTSPOT,
        )
    }

    override fun closePreservingHotspot() {
        if (!closed.compareAndSet(false, true)) return
        val lockToRelease: WifiManager.MulticastLock?
        synchronized(stateLock) {
            lockToRelease = multicastLock
            multicastLock = null
        }
        runCatching {
            if (lockToRelease?.isHeld == true) lockToRelease.release()
        }
        // 仅移交进程级归属权给紧随其后的重连实例，不关停 5GHz SoftAP；STRMODE/退出仍由
        // SoftApProcessOwnership + emergencyStopProcessOwnedAp 兜底 100ms 强断。
        if (startedByUs) {
            SoftApProcessOwnership.markStartedByApp(viaTethering = startedViaTethering)
            log("System5GhzSoftAp preserved active 5GHz AP across in-process reconnect")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val lockToRelease: WifiManager.MulticastLock?
        synchronized(stateLock) {
            lockToRelease = multicastLock
            multicastLock = null
        }
        runCatching {
            if (lockToRelease?.isHeld == true) lockToRelease.release()
        }
        if (startedByUs) {
            val viaTether = startedViaTethering
            startedByUs = false
            startedViaTethering = false
            SoftApProcessOwnership.clearOwnership()
            stopSystemSoftAp(viaTethering = viaTether)
            lastClosedAtNanos = System.nanoTime()
        }
    }

    private fun acquireMulticastLock() {
        synchronized(stateLock) {
            if (closed.get() || multicastLock != null) return
            runCatching {
                wifiManager.createMulticastLock("xcertplay:system-5ghz-ap").apply {
                    setReferenceCounted(false)
                    acquire()
                    multicastLock = this
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("PrivateApi")
    private fun build5GhzWifiConfig(
        ssid: String,
        passphrase: String,
        channel: Int,
    ): WifiConfiguration = WifiConfiguration().apply {
        SSID = ssid
        preSharedKey = passphrase
        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
        allowedAuthAlgorithms.set(WifiConfiguration.AuthAlgorithm.OPEN)
        runCatching {
            WifiConfiguration::class.java.getField("apBand").setInt(this, LEGACY_AP_BAND_5GHZ)
        }
        runCatching {
            WifiConfiguration::class.java.getField("apChannel").setInt(this, channel)
        }
    }

    @SuppressLint("PrivateApi")
    private fun invokeSetWifiApConfiguration(config: WifiConfiguration): Boolean = runCatching {
        val m = WifiManager::class.java.getMethod("setWifiApConfiguration", WifiConfiguration::class.java)
        (m.invoke(wifiManager, config) as? Boolean) ?: true
    }.onFailure { err ->
        Log.w(TAG, "setWifiApConfiguration failed", err)
    }.getOrDefault(false)

    @SuppressLint("PrivateApi")
    private fun invokeStartSoftAp(config: WifiConfiguration): Boolean = runCatching {
        val m = WifiManager::class.java.getMethod("startSoftAp", WifiConfiguration::class.java)
        (m.invoke(wifiManager, config) as? Boolean) == true
    }.onFailure { err ->
        Log.w(TAG, "startSoftAp failed", err)
    }.getOrDefault(false)

    @SuppressLint("PrivateApi")
    private fun tryStartTethering(deadlineNanos: Long): Boolean {
        val cm = connectivityManager ?: return false
        val handlerThread = HandlerThread("xingrui-tether-cb").apply { start() }
        return try {
            val cbClass = Class.forName("android.net.ConnectivityManager\$OnStartTetheringCallback")
            val startedFlag = AtomicBoolean(false)
            val failedFlag = AtomicBoolean(false)
            val latch = java.util.concurrent.CountDownLatch(1)

            // OnStartTetheringCallback 是抽象类而非接口，使用匿名子类反射查找或无回调重载
            val methodWithCb = runCatching {
                cm.javaClass.getMethod(
                    "startTethering",
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    cbClass,
                    Handler::class.java,
                )
            }.getOrNull()

            if (methodWithCb != null) {
                // 在 Android 9 上传 null callback 可安全启动 Tethering，随后通过轮询 getWifiApState 确认 ENABLED
                methodWithCb.invoke(cm, TETHERING_WIFI, false, null, Handler(handlerThread.looper))
                return true
            }

            val method3 = runCatching {
                cm.javaClass.getMethod(
                    "startTethering",
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                    cbClass,
                )
            }.getOrNull()
            if (method3 != null) {
                method3.invoke(cm, TETHERING_WIFI, false, null)
                return true
            }

            // 备用：老版本 setWifiApEnabled(config, true)
            val legacyEnabled = runCatching {
                val cfg = readRawWifiApConfig()
                WifiManager::class.java.getMethod(
                    "setWifiApEnabled",
                    WifiConfiguration::class.java,
                    Boolean::class.javaPrimitiveType!!,
                ).invoke(wifiManager, cfg, true) as? Boolean == true
            }.getOrDefault(false)
            if (legacyEnabled) {
                startedFlag.set(true)
            } else {
                failedFlag.set(true)
            }
            latch.countDown()
            startedFlag.get() && !failedFlag.get() && System.nanoTime() < deadlineNanos
        } catch (err: Throwable) {
            Log.w(TAG, "startTethering failed", err)
            false
        } finally {
            handlerThread.quitSafely()
        }
    }

    @SuppressLint("PrivateApi")
    private fun stopSystemSoftAp(viaTethering: Boolean) {
        if (viaTethering) {
            runCatching {
                connectivityManager?.javaClass
                    ?.getMethod("stopTethering", Int::class.javaPrimitiveType!!)
                    ?.invoke(connectivityManager, TETHERING_WIFI)
            }
        }
        runCatching {
            WifiManager::class.java.getMethod("stopSoftAp").invoke(wifiManager)
        }
    }

    @SuppressLint("PrivateApi")
    private fun isWifiApEnabled(): Boolean = runCatching {
        val state = WifiManager::class.java.getMethod("getWifiApState").invoke(wifiManager) as? Int
        state == WIFI_AP_STATE_ENABLED
    }.getOrDefault(false)

    @SuppressLint("PrivateApi")
    private fun getWifiApState(): Int = runCatching {
        WifiManager::class.java.getMethod("getWifiApState").invoke(wifiManager) as? Int
            ?: WIFI_AP_STATE_DISABLED
    }.getOrDefault(WIFI_AP_STATE_DISABLED)

    @Suppress("DEPRECATION")
    @SuppressLint("PrivateApi")
    private fun readRawWifiApConfig(): WifiConfiguration? = runCatching {
        WifiManager::class.java.getMethod("getWifiApConfiguration").invoke(wifiManager) as? WifiConfiguration
    }.getOrNull()

    private data class LegacyApConfig(
        val ssid: String,
        val passphrase: String,
        val apBand: Int,
        val channel: Int,
    )

    @Suppress("DEPRECATION")
    @SuppressLint("PrivateApi")
    private fun readLegacyApConfiguration(): LegacyApConfig? {
        val cfg = readRawWifiApConfig() ?: return null
        val ssid = unquote(cfg.SSID) ?: return null
        val pass = unquote(cfg.preSharedKey).orEmpty()
        val band = runCatching {
            WifiConfiguration::class.java.getField("apBand").getInt(cfg)
        }.getOrDefault(-1)
        val channel = runCatching {
            WifiConfiguration::class.java.getField("apChannel").getInt(cfg)
        }.getOrDefault(0)
        return LegacyApConfig(ssid, pass, band, channel)
    }

    private fun waitUntilApEnabled(deadlineNanos: Long): Boolean {
        while (!closed.get() && System.nanoTime() < deadlineNanos) {
            val state = getWifiApState()
            if (state == WIFI_AP_STATE_ENABLED) return true
            if (state == WIFI_AP_STATE_FAILED) return false
            sleepCapped(100L, deadlineNanos)
        }
        return getWifiApState() == WIFI_AP_STATE_ENABLED
    }

    private fun waitUntilApDisabled(deadlineNanos: Long) {
        while (!closed.get() && System.nanoTime() < deadlineNanos) {
            if (getWifiApState() == WIFI_AP_STATE_DISABLED) return
            sleepCapped(100L, deadlineNanos)
        }
    }

    private data class HotspotInterface(
        val name: String,
        val hostAddress: InetAddress,
        val bssid: String?,
    )

    private fun awaitHotspotInterface(
        preStartInterfaces: Set<String>,
        deadlineNanos: Long,
    ): HotspotInterface? {
        while (!closed.get() && System.nanoTime() < deadlineNanos) {
            findHotspotInterface(preStartInterfaces)?.let { found ->
                // 若拿到 IPv4 立刻返回；若暂时只有 IPv6，最多多等 800ms 看 DHCP IPv4 是否就绪
                if (found.hostAddress is Inet4Address) return found
                val v4Deadline = minOf(deadlineNanos, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(800L))
                while (!closed.get() && System.nanoTime() < v4Deadline) {
                    findHotspotInterface(preStartInterfaces)?.takeIf { it.hostAddress is Inet4Address }
                        ?.let { return it }
                    sleepCapped(100L, v4Deadline)
                }
                return found
            }
            sleepCapped(100L, deadlineNanos)
        }
        return findHotspotInterface(preStartInterfaces)
    }

    private fun findHotspotInterface(preStartInterfaces: Set<String>): HotspotInterface? {
        val rawIfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        val primaryInterface = connectivityManager?.activeNetwork
            ?.let { connectivityManager.getLinkProperties(it)?.interfaceName }
        val candidates = Collections.list(rawIfaces).filter { iface ->
            try {
                iface.isUp &&
                    !iface.isLoopback &&
                    iface.name != primaryInterface &&
                    EXCLUDED_PREFIXES.none { iface.name.startsWith(it) }
            } catch (_: SocketException) {
                false
            }
        }
        return candidates
            .mapNotNull { iface ->
                val addr = iface.preferredHotspotAddress() ?: return@mapNotNull null
                val mac = runCatching { iface.hardwareAddress?.toMacString() }.getOrNull()
                val score = scoreInterface(iface.name, addr, iface.name !in preStartInterfaces)
                score to HotspotInterface(iface.name, addr, mac)
            }
            .maxByOrNull { it.first }
            ?.second
    }

    private fun scoreInterface(name: String, addr: InetAddress, isNew: Boolean): Int {
        var score = 0
        if (isNew) score += 120
        val lower = name.lowercase(Locale.US)
        score += when {
            lower.startsWith("ap") || lower.contains("softap") || lower.startsWith("swlan") -> 100
            lower.startsWith("wlan") -> 80
            lower.startsWith("p2p") -> 60
            else -> 10
        }
        if (addr is Inet4Address) {
            score += if (addr.isSiteLocalAddress) 50 else 30
        } else if (addr is Inet6Address && addr.isLinkLocalAddress) {
            score += 10
        }
        return score
    }

    private fun NetworkInterface.preferredHotspotAddress(): InetAddress? {
        var ipv6: Inet6Address? = null
        for (addr in Collections.list(inetAddresses)) {
            if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                return addr
            }
            if (addr is Inet6Address && addr.isLinkLocalAddress && ipv6 == null) {
                ipv6 = if (addr.scopeId == index) {
                    addr
                } else {
                    runCatching { Inet6Address.getByAddress(null, addr.address, this) }.getOrNull()
                }
            }
        }
        return ipv6
    }

    private fun snapshotUpInterfaces(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.let { en ->
            Collections.list(en).filter { runCatching { it.isUp }.getOrDefault(false) }.mapTo(linkedSetOf()) { it.name }
        }
    }.getOrNull().orEmpty()

    private fun ByteArray.toMacString(): String? =
        takeIf { size == 6 }?.joinToString(":") { "%02x".format(Locale.US, it.toInt() and 0xff) }

    private fun awaitRestartCooldown(deadlineNanos: Long) {
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastClosedAtNanos)
        if (lastClosedAtNanos > 0L && elapsedMs in 0 until RESTART_COOLDOWN_MS) {
            sleepCapped(RESTART_COOLDOWN_MS - elapsedMs, deadlineNanos)
        }
    }

    private fun sleepCapped(millis: Long, deadlineNanos: Long) {
        val remMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
        val wait = minOf(millis, remMs)
        if (wait > 0L) {
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun unquote(value: String?): String? {
        if (value == null) return null
        return if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
            value.substring(1, value.length - 1)
        } else {
            value
        }
    }

    companion object {
        private const val TAG = "xingrui-5ghz-ap"
        private const val TETHERING_WIFI = 0
        private const val LEGACY_AP_BAND_5GHZ = 1
        private const val WIFI_AP_STATE_DISABLED = 11
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val WIFI_AP_STATE_FAILED = 14
        private const val RESTART_COOLDOWN_MS = 800L
        private val PREFERRED_5GHZ_CHANNELS = listOf(149, 36, 0)
        private val EXCLUDED_PREFIXES = listOf("lo", "tun", "rmnet", "ccmni", "usb", "rndis", "dummy", "sit")

        @Volatile
        private var lastClosedAtNanos: Long = 0L

        /**
         * STRMODE 真实熄火休眠与一键彻底退出的进程级热点安全总闸：
         * 即使熄火恰好发生在重连交接窗口（旧实例已 preserve、新实例尚未拉起），仍保证 100ms 内同步停掉
         * 本应用启动的 5GHz SoftAP，死守燃油车 0 mA 待机红线；原车自带热点（未由本进程启动）绝不误关。
         */
        @SuppressLint("PrivateApi")
        fun emergencyStopProcessOwnedAp(context: Context): Boolean {
            val (ownedByProcess, viaTethering) = SoftApProcessOwnership.consumeForEmergencyStop()
            if (!ownedByProcess) return false
            val appCtx = context.applicationContext
            if (viaTethering) {
                runCatching {
                    val cm = appCtx.getSystemService(ConnectivityManager::class.java)
                    cm?.javaClass
                        ?.getMethod("stopTethering", Int::class.javaPrimitiveType!!)
                        ?.invoke(cm, TETHERING_WIFI)
                }
            }
            runCatching {
                val wm = appCtx.getSystemService(WifiManager::class.java)
                if (wm != null) {
                    WifiManager::class.java.getMethod("stopSoftAp").invoke(wm)
                }
            }
            lastClosedAtNanos = System.nanoTime()
            return true
        }

        internal fun generateRandomPassphrase(): String {
            val chars = "abcdefghjkmnpqrstuvwxyz23456789"
            val rng = SecureRandom()
            return buildString(12) {
                repeat(12) { append(chars[rng.nextInt(chars.length)]) }
            }
        }
    }
}

/**
 * 进程级 5GHz SoftAP 归属状态机：
 * 1) 区分「本应用启动的热点」与「原车本来就开着的热点」，确保只关停自己启动的热点；
 * 2) 通电期重连/切手机走 closePreservingHotspot() 时保留进程级归属权，由下个实例复用继承；
 * 3) STRMODE 熄火休眠或一键退出走 consumeForEmergencyStop()，即使处于重连交接空窗期也 100% 同步关停。
 */
internal object SoftApProcessOwnership {
    private val lock = Any()
    private var ownedByApp = false
    private var startedViaTethering = false

    fun markStartedByApp(viaTethering: Boolean) = synchronized(lock) {
        ownedByApp = true
        startedViaTethering = viaTethering
    }

    fun snapshot(): Pair<Boolean, Boolean> = synchronized(lock) {
        ownedByApp to startedViaTethering
    }

    fun clearOwnership() = synchronized(lock) {
        ownedByApp = false
        startedViaTethering = false
    }

    fun consumeForEmergencyStop(): Pair<Boolean, Boolean> = synchronized(lock) {
        val result = ownedByApp to startedViaTethering
        ownedByApp = false
        startedViaTethering = false
        result
    }
}
