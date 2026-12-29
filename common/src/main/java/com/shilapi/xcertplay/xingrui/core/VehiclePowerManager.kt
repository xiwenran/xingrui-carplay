package com.shilapi.xcertplay.xingrui.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 25 款吉利星瑞（E02 / IHU623G）两态零耗电电源总闸：
 * - 状态 A（POWERED_BACKGROUND_AVNOFF）：通电期退后台或 AVNOFF 仅关背光，仅冻结 UI/相机渲染，按需保留音频与局域网服务。
 * - 状态 B（STR_SLEEP_SHUTDOWN）：收到 ecarx.intent.action.power.STRMODE（进入休眠）或整车下电，100ms 内全断无线热点、WifiLock、
 *   CarPlayMediaSessionService、音频焦点、VHAL 回调与局域网升级服务，保证熄火待机 0 mA 增量。
 *
 * 生命周期铁律：绑定 applicationContext 进程级注册，绝不在 Activity.onDestroy() 或进入 STRMODE 时注销
 * （因为 STR 是内存挂起而非杀进程，必须持续接收 STR_EXIT 唤醒与下一次熄火 STRMODE），仅在「一键彻底退出」杀进程前注销。
 */
object VehiclePowerManager {
    private const val TAG = "xingrui-power"

    val ACTION_AVNOFF: String get() = ObfuscatedVault.avnoffAction
    val ACTION_AVNON: String get() = ObfuscatedVault.avnonAction
    val ACTION_STRMODE: String get() = ObfuscatedVault.strmodeAction
    const val ACTION_QUICKBOOT_POWEROFF = "android.intent.action.QUICKBOOT_POWEROFF"

    enum class PowerState {
        ACTIVE_FOREGROUND,
        POWERED_BACKGROUND_AVNOFF,
        STR_SLEEP_SHUTDOWN,
    }

    interface Listener {
        /** 通电期关屏/退后台：冻结渲染与预览，保留音频与按需局域网服务。 */
        fun onEnterPoweredBackground(reason: String) {}

        /** 通电期亮屏恢复前台：恢复渲染并请求关键帧。 */
        fun onExitPoweredBackground(reason: String) {}

        /** 真实熄火断电 STR 休眠：必须在 100ms 内同步完成所有耗电句柄释放。 */
        fun onEnterStrSleep(reason: String) {}

        /** STR 休眠唤醒：仅复位电源状态，不强抢前台。 */
        fun onExitStrWake(reason: String) {}
    }

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile
    var currentState: PowerState = PowerState.ACTIVE_FOREGROUND
        private set

    @Volatile
    var lastStrCutoffDurationMs: Long = -1L
        private set

    private var lastStrSleepElapsedMs: Long = -10_000L
    private var registeredContext: Context? = null
    private var receiver: BroadcastReceiver? = null

    fun ensureRegistered(context: Context) {
        synchronized(lock) {
            if (receiver != null) return
            val appContext = context.applicationContext
            val filter = IntentFilter().apply {
                addAction(ACTION_AVNOFF)
                addAction(ACTION_AVNON)
                addAction(ACTION_STRMODE)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SHUTDOWN)
                addAction(ACTION_QUICKBOOT_POWEROFF)
            }
            val br = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val action = intent?.action ?: return
                    val extrasMap = extractExtras(intent)
                    handlePowerBroadcast(action, extrasMap)
                }
            }
            ContextCompat.registerReceiver(
                appContext,
                br,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            receiver = br
            registeredContext = appContext
            runCatching { Log.i(TAG, "VehiclePowerManager registered at process scope") }
        }
    }

    /** 仅在「一键彻底退出归还原车」进程即将终止前调用；日常退后台与 STR 休眠严禁注销。 */
    fun unregisterForProcessExit() {
        synchronized(lock) {
            val ctx = registeredContext
            val br = receiver
            registeredContext = null
            receiver = null
            if (ctx != null && br != null) {
                runCatching { ctx.unregisterReceiver(br) }
            }
            listeners.clear()
        }
    }

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** 供 Activity onStop/onResume 同步前后台态；若 STR 唤醒广播漏接且亮屏回前台超 1.5s，自动兜底解锁 STR。 */
    @JvmOverloads
    fun onHostVisibilityChanged(
        visible: Boolean,
        clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    ) {
        var wakeFromStr = false
        synchronized(lock) {
            if (currentState == PowerState.STR_SLEEP_SHUTDOWN) {
                if (!visible) return
                if ((clockMs() - lastStrSleepElapsedMs) <= STR_WAKE_FALLBACK_GUARD_MS) return
                wakeFromStr = true
            } else {
                val target = if (visible) {
                    PowerState.ACTIVE_FOREGROUND
                } else {
                    PowerState.POWERED_BACKGROUND_AVNOFF
                }
                if (target == currentState) return
                currentState = target
            }
        }
        if (wakeFromStr) {
            transitionToStrWake("activity_visible_post_str")
            return
        }
        if (visible) {
            dispatch { it.onExitPoweredBackground("activity_visible") }
        } else {
            dispatch { it.onEnterPoweredBackground("activity_stopped") }
        }
    }

    /** 纯 JVM 可测入口：统一解析吉利 E02 电源广播并执行状态跃迁。 */
    fun handlePowerBroadcast(
        action: String,
        extras: Map<String, Any?> = emptyMap(),
        clockMs: () -> Long = { SystemClock.elapsedRealtime() },
    ): PowerState {
        return when (action) {
            ACTION_STRMODE -> {
                if (isStrWakeSignal(extras)) {
                    transitionToStrWake("STRMODE_WAKE")
                } else {
                    transitionToStrSleep("STRMODE_SLEEP", clockMs)
                }
            }
            Intent.ACTION_SHUTDOWN, ACTION_QUICKBOOT_POWEROFF -> {
                transitionToStrSleep(action, clockMs)
            }
            ACTION_AVNOFF, Intent.ACTION_SCREEN_OFF -> {
                synchronized(lock) {
                    if (currentState == PowerState.STR_SLEEP_SHUTDOWN) return currentState
                    if (currentState == PowerState.POWERED_BACKGROUND_AVNOFF) return currentState
                    currentState = PowerState.POWERED_BACKGROUND_AVNOFF
                }
                dispatch { it.onEnterPoweredBackground(action) }
                currentState
            }
            ACTION_AVNON, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                val wasStr: Boolean
                synchronized(lock) {
                    wasStr = currentState == PowerState.STR_SLEEP_SHUTDOWN
                    currentState = PowerState.ACTIVE_FOREGROUND
                }
                if (wasStr) {
                    dispatch { it.onExitStrWake(action) }
                } else {
                    dispatch { it.onExitPoweredBackground(action) }
                }
                currentState
            }
            else -> currentState
        }
    }

    private fun transitionToStrSleep(reason: String, clockMs: () -> Long): PowerState {
        val startedAt = clockMs()
        synchronized(lock) {
            currentState = PowerState.STR_SLEEP_SHUTDOWN
            lastStrSleepElapsedMs = startedAt
        }
        dispatch { it.onEnterStrSleep(reason) }
        val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
        lastStrCutoffDurationMs = elapsed
        runCatching { Log.i(TAG, "STR sleep power cutoff finished reason=$reason elapsedMs=$elapsed") }
        return PowerState.STR_SLEEP_SHUTDOWN
    }

    private fun transitionToStrWake(reason: String): PowerState {
        synchronized(lock) {
            if (currentState != PowerState.STR_SLEEP_SHUTDOWN) return currentState
            currentState = PowerState.ACTIVE_FOREGROUND
        }
        dispatch { it.onExitStrWake(reason) }
        return PowerState.ACTIVE_FOREGROUND
    }

    private fun dispatch(action: (Listener) -> Unit) {
        listeners.forEach { listener ->
            runCatching { action(listener) }
                .onFailure { err ->
                    runCatching { Log.e(TAG, "Power listener failed: ${LogSanitizer.sanitize(err.message)}") }
                }
        }
    }

    /**
     * 兼容不同 E02 固件对 STRMODE 的 extra 约定：
     * 明确标记退出休眠（false / 0 / "exit" / "wake" / "off" / "str_exit"）时判为唤醒；
     * 缺省无 extra 或明确进入休眠（true / 1 / "enter" / "sleep" / "on" / "str_enter"）时安全偏保守判为进入休眠。
     */
    internal fun isStrWakeSignal(extras: Map<String, Any?>): Boolean {
        if (extras.isEmpty()) return false
        val candidateKeys = listOf("state", "mode", "strmode", "str_mode", "status", "enter", "value")
        val relevant = extras.entries.filter { (key, _) ->
            val lower = key.lowercase(Locale.US)
            candidateKeys.any { it in lower }
        }.ifEmpty { extras.entries.toList() }

        for ((_, value) in relevant) {
            when (value) {
                is Boolean -> return !value
                is Number -> return value.toInt() == 0
                is String -> {
                    val norm = value.trim().lowercase(Locale.US)
                    if (norm in setOf("0", "false", "off", "exit", "wake", "wakeup", "str_exit", "resume")) {
                        return true
                    }
                    if (norm in setOf("1", "true", "on", "enter", "sleep", "str_enter", "suspend")) {
                        return false
                    }
                }
            }
        }
        return false
    }

    private fun extractExtras(intent: Intent): Map<String, Any?> {
        val bundle = intent.extras ?: return emptyMap()
        val map = LinkedHashMap<String, Any?>()
        @Suppress("DEPRECATION")
        for (key in bundle.keySet()) {
            map[key] = bundle.get(key)
        }
        return map
    }

    private const val STR_WAKE_FALLBACK_GUARD_MS = 1_500L

    /** 仅用于单元测试重置状态。 */
    internal fun resetForTest() {
        synchronized(lock) {
            currentState = PowerState.ACTIVE_FOREGROUND
            lastStrCutoffDurationMs = -1L
            lastStrSleepElapsedMs = -10_000L
            listeners.clear()
        }
    }
}
