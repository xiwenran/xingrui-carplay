package com.shilapi.xcertplay.xingrui.cluster

import android.content.Context
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import android.util.Log
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.util.Locale

/**
 * 25 款吉利星瑞 10.2" 液晶仪表亿咖通 DimInteraction 反射推送状态桥：
 * 1) 零编译期强依赖：纯反射探测并调用 com.ecarx.xui.adaptapi.diminteraction.DimInteraction，
 *    非车机环境或系统库不可达时优雅降级为 UNAVAILABLE，绝不抛崩溃异常；
 * 2) 双模态状态推送：
 *    - 导航转向推送：向仪表推送下一转向图标/类型、转向距离、总剩余里程/时间与道路名称；
 *    - 非导航态「行车数字仪表卡」：推送数字化剩余油量（精确 L + %）、机油温度（°C）、12V 电瓶实时电压（V）与驾驶模式；
 * 3) 防抖节流（默认 >=500ms）+ 一键彻底归还原车仪表（对接 CarReturnCoordinator 与 STRMODE 休眠释放）。
 */
class DimClusterBridge(
    private val adapter: DimReflectionAdapter,
    private val minPushIntervalMs: Long = DEFAULT_MIN_PUSH_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    constructor(context: Context) : this(EcarxDimReflectionAdapter(context.applicationContext))

    enum class NavManeuver(val ecarxIconCode: Int, val label: String) {
        NONE(0, "直行"),
        STRAIGHT(1, "沿当前道路直行"),
        TURN_LEFT(2, "左转"),
        TURN_RIGHT(3, "右转"),
        SLIGHT_LEFT(4, "向左前方行驶"),
        SLIGHT_RIGHT(5, "向右前方行驶"),
        UTURN(6, "掉头"),
        ROUNDABOUT(7, "进入环岛"),
        ARRIVED(8, "到达目的地"),
    }

    data class ClusterNavTurn(
        val active: Boolean,
        val maneuver: NavManeuver,
        val distanceToTurnMeters: Int,
        val remainingDistanceMeters: Int,
        val remainingTimeSeconds: Int,
        val nextRoadName: String,
    )

    data class ClusterDigitalTelemetry(
        val fuelRemainingLiters: Double?,
        val fuelRemainingPercent: Int?,
        val engineOilTempC: Float?,
        val battery12vVolts: Double?,
        val driveModeLabel: String = "舒适",
    ) {
        fun formatCompactSummary(): String {
            val fuel = when {
                fuelRemainingLiters != null && fuelRemainingPercent != null ->
                    String.format(Locale.US, "油量 %.1fL (%d%%)", fuelRemainingLiters, fuelRemainingPercent.coerceIn(0, 100))
                fuelRemainingLiters != null ->
                    String.format(Locale.US, "油量 %.1fL", fuelRemainingLiters)
                fuelRemainingPercent != null ->
                    "油量 ${fuelRemainingPercent.coerceIn(0, 100)}%"
                else -> "油量 —"
            }
            val oil = engineOilTempC?.let { String.format(Locale.US, "油温 %.0f°C", it) } ?: "油温 —"
            val batt = battery12vVolts?.let { String.format(Locale.US, "电瓶 %.1fV", it) } ?: "电瓶 —"
            return "$fuel · $oil · $batt · ${driveModeLabel.take(8)}"
        }
    }

    enum class PushStatus {
        PUSHED,
        THROTTLED_OR_UNCHANGED,
        UNAVAILABLE,
        FAILED,
    }

    interface DimReflectionAdapter : Closeable {
        val isAvailable: Boolean
        fun pushNavigationInfo(turn: ClusterNavTurn): Boolean
        fun pushDigitalStatusCard(telemetry: ClusterDigitalTelemetry, formattedLine: String): Boolean
        fun restoreOriginalCluster(): Boolean
    }

    private val lock = Any()
    private var lastNavTurn: ClusterNavTurn? = null
    private var lastNavPushMs: Long = Long.MIN_VALUE
    private var lastTelemetryLine: String? = null
    private var lastTelemetryPushMs: Long = Long.MIN_VALUE
    @Volatile private var released = false

    val isAvailable: Boolean get() = !released && adapter.isAvailable

    /** 注册到「一键彻底退出归还原车」协调器，保证 500ms 内归还原车仪表。 */
    fun bindReturnHook(hookId: String = "dim-cluster-bridge", order: Int = 20) {
        CarReturnCoordinator.registerHook(id = hookId, order = order) {
            releaseAndRestoreOriginalCluster()
        }
    }

    /** 推送仪表导航转向信息（带无变化去重与 500ms 节流，转向类型或启停状态变更立即放行）。 */
    fun pushNavigationTurn(turn: ClusterNavTurn): PushStatus {
        val cleaned = turn.copy(
            distanceToTurnMeters = turn.distanceToTurnMeters.coerceAtLeast(0),
            remainingDistanceMeters = turn.remainingDistanceMeters.coerceAtLeast(0),
            remainingTimeSeconds = turn.remainingTimeSeconds.coerceAtLeast(0),
            nextRoadName = sanitizeClusterText(turn.nextRoadName, maxLen = 32),
        )
        synchronized(lock) {
            if (released || !adapter.isAvailable) return PushStatus.UNAVAILABLE
            val now = clockMs()
            val prev = lastNavTurn
            val criticalChange = prev == null || prev.active != cleaned.active || prev.maneuver != cleaned.maneuver
            if (!criticalChange && prev == cleaned) return PushStatus.THROTTLED_OR_UNCHANGED
            if (!criticalChange && (now - lastNavPushMs) < minPushIntervalMs) return PushStatus.THROTTLED_OR_UNCHANGED

            val ok = runCatching { adapter.pushNavigationInfo(cleaned) }.getOrDefault(false)
            return if (ok) {
                lastNavTurn = cleaned
                lastNavPushMs = now
                PushStatus.PUSHED
            } else {
                PushStatus.FAILED
            }
        }
    }

    /** 非导航态推送「数字化精确油量 / 机油温度 / 12V 电瓶电压」行车数字卡。 */
    fun pushDigitalTelemetry(telemetry: ClusterDigitalTelemetry): PushStatus {
        val sanitized = telemetry.copy(
            driveModeLabel = sanitizeClusterText(telemetry.driveModeLabel, maxLen = 10).ifEmpty { "舒适" },
        )
        val formattedLine = sanitized.formatCompactSummary()
        synchronized(lock) {
            if (released || !adapter.isAvailable) return PushStatus.UNAVAILABLE
            val now = clockMs()
            if (formattedLine == lastTelemetryLine) return PushStatus.THROTTLED_OR_UNCHANGED
            if (lastTelemetryPushMs != Long.MIN_VALUE && (now - lastTelemetryPushMs) < minPushIntervalMs) {
                return PushStatus.THROTTLED_OR_UNCHANGED
            }
            val ok = runCatching { adapter.pushDigitalStatusCard(sanitized, formattedLine) }.getOrDefault(false)
            return if (ok) {
                lastTelemetryLine = formattedLine
                lastTelemetryPushMs = now
                PushStatus.PUSHED
            } else {
                PushStatus.FAILED
            }
        }
    }

    /** 释放并 100% 归还原车液晶仪表显示（供退出导航、STRMODE 或一键彻底退出调用）。 */
    fun releaseAndRestoreOriginalCluster(): Boolean = synchronized(lock) {
        val restored = runCatching { adapter.restoreOriginalCluster() }.getOrDefault(false)
        lastNavTurn = null
        lastTelemetryLine = null
        restored
    }

    override fun close() {
        synchronized(lock) {
            if (released) return
            released = true
            runCatching { adapter.restoreOriginalCluster() }
            runCatching { adapter.close() }
        }
    }

    private fun sanitizeClusterText(raw: String, maxLen: Int): String =
        raw.replace(Regex("[\\r\\n\\t\\u0000-\\u001F]"), " ").trim().take(maxLen)

    /**
     * 亿咖通 DimInteraction 实车反射适配实现：
     * 兼容 com.ecarx.xui.adaptapi.diminteraction.DimInteraction.create(Context) 及其
     * getNaviInteraction() / getDimMenuInteraction() 方法族。
     */
    class EcarxDimReflectionAdapter(
        private val appContext: Context,
    ) : DimReflectionAdapter {
        private val dimInstance: Any?
        private val naviInteraction: Any?
        private val dimMenuInteraction: Any?

        init {
            val created = runCatching {
                val cls = Class.forName(DIM_INTERACTION_CLASS)
                cls.getMethod("create", Context::class.java).invoke(null, appContext)
            }.onFailure { err ->
                runCatching { Log.i(TAG, "DimInteraction unavailable: ${LogSanitizer.sanitize(err.message)}") }
            }.getOrNull()
            dimInstance = created
            naviInteraction = created?.let { invokeNoArg(it, listOf("getNaviInteraction", "getINaviInteraction")) }
            dimMenuInteraction = created?.let { invokeNoArg(it, listOf("getDimMenuInteraction", "getIDimMenuInteraction")) }
        }

        override val isAvailable: Boolean
            get() = dimInstance != null && (naviInteraction != null || dimMenuInteraction != null)

        override fun pushNavigationInfo(turn: ClusterNavTurn): Boolean {
            val navi = naviInteraction ?: return false
            return runCatching {
                if (!turn.active) {
                    return@runCatching invokeBestMethod(navi, listOf("updateNavigationStatus", "notifyNavigationStatus"), arrayOf(0))
                }
                val roadUpdated = invokeBestMethod(
                    navi,
                    listOf("updateNextRoadName", "updateCurrentRoadName"),
                    arrayOf(turn.nextRoadName),
                )
                val turnUpdated = invokeBestMethod(
                    navi,
                    listOf("updateTurnByTurnInfo", "updateNavigationInfo"),
                    arrayOf(
                        turn.maneuver.ecarxIconCode,
                        turn.distanceToTurnMeters,
                        turn.remainingDistanceMeters,
                        turn.remainingTimeSeconds,
                        turn.nextRoadName,
                    ),
                )
                roadUpdated || turnUpdated
            }.getOrDefault(false)
        }

        override fun pushDigitalStatusCard(
            telemetry: ClusterDigitalTelemetry,
            formattedLine: String,
        ): Boolean {
            val target = dimMenuInteraction ?: naviInteraction ?: return false
            return runCatching {
                invokeBestMethod(
                    target,
                    listOf("updateExtStatusText", "updateDriveModeInfo", "updateCurrentRoadName"),
                    arrayOf(formattedLine),
                )
            }.getOrDefault(false)
        }

        override fun restoreOriginalCluster(): Boolean {
            var anyOk = false
            naviInteraction?.let { navi ->
                if (invokeBestMethod(navi, listOf("updateNavigationStatus", "notifyNavigationStatus"), arrayOf(0))) {
                    anyOk = true
                }
            }
            dimMenuInteraction?.let { menu ->
                if (invokeBestMethod(menu, listOf("resetDimMenu", "switchNaviMode"), arrayOf(0))) {
                    anyOk = true
                }
            }
            return anyOk
        }

        override fun close() {
            val dim = dimInstance ?: return
            runCatching {
                dim.javaClass.methods.firstOrNull { it.name == "disconnect" && it.parameterCount == 0 }?.invoke(dim)
            }
        }

        private fun invokeNoArg(target: Any, names: List<String>): Any? {
            for (name in names) {
                val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 } ?: continue
                val res = runCatching { m.invoke(target) }.getOrNull()
                if (res != null) return res
            }
            return null
        }

        private fun invokeBestMethod(target: Any, names: List<String>, args: Array<Any>): Boolean {
            for (name in names) {
                val candidates = target.javaClass.methods.filter { it.name == name && it.parameterCount == args.size }
                for (method in candidates) {
                    val invoked = runCatching {
                        method.invoke(target, *args)
                        true
                    }.getOrDefault(false)
                    if (invoked) return true
                }
            }
            return false
        }
    }

    companion object {
        private const val TAG = "xingrui-dim"
        val DIM_INTERACTION_CLASS: String get() = ObfuscatedVault.ecarxDimInteractionClass
        const val DEFAULT_MIN_PUSH_INTERVAL_MS = 500L
    }
}
