package com.shilapi.xcertplay.xingrui.cluster

import android.content.Context
import android.net.Uri
import android.util.Log
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import java.io.Closeable
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 25 款吉利星瑞 10.2" 液晶仪表亿咖通 DimInteraction 反射推送状态桥（零侵入、零 Pine Hook）：
 * 1) 零编译期强依赖：纯反射探测并调用 com.ecarx.xui.adaptapi.diminteraction.DimInteraction，
 *    非车机环境或系统库不可达时优雅降级为 UNAVAILABLE，绝不抛崩溃异常；
 * 2) 全链路仪表协议：
 *    - ClusterTurnMapper：iAP2 maneuverType -> 亿咖通 VehicleTurnId (102..130) 精确映射；
 *    - ClusterRouteGuidanceParser：解析 iAP2 0x5201 / 0x5202 / 0x5204 导航转向帧；
 *    - 无导航占位卡（status=1, "等待导航" + notifyNavigationStatus(2)）解锁飞屏权限；
 *    - 持续导航态增量标量更新（防闪屏）；
 *    - setPresentationToDimSwitch(..., true/false) + mPowerOperation.disableScreenProjection(false, 2) 零破坏点亮与归还；
 *    - IMediaInteraction.updatePlaybackInfo (SOURCE_TYPE=36) 同步歌名、歌手、进度与单句歌词；
 * 3) 兼容既有 ClusterNavTurn / ClusterDigitalTelemetry 公开 API 与 500ms 节流防抖。
 */
class DimClusterBridge(
    private val adapter: DimReflectionAdapter,
    private val minPushIntervalMs: Long = DEFAULT_MIN_PUSH_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {
    constructor(context: Context) : this(EcarxDimReflectionAdapter(context.applicationContext))

    enum class NavManeuver(val ecarxIconCode: Int, val label: String) {
        NONE(109, "直行"),
        STRAIGHT(109, "沿当前道路直行"),
        TURN_LEFT(102, "左转"),
        TURN_RIGHT(103, "右转"),
        SLIGHT_LEFT(104, "向左前方行驶"),
        SLIGHT_RIGHT(105, "向右前方行驶"),
        UTURN(108, "掉头"),
        ROUNDABOUT(111, "进入环岛"),
        ARRIVED(115, "到达目的地"),
    }

    data class ClusterNavTurn(
        val active: Boolean,
        val maneuver: NavManeuver,
        val distanceToTurnMeters: Int,
        val remainingDistanceMeters: Int,
        val remainingTimeSeconds: Int,
        val nextRoadName: String,
    )

    data class ClusterLaneArrow(
        val laneNumber: Int,
        val backIcon: Int = 0,
        val backIconId: Int = 0,
    )

    data class ClusterTbtState(
        val active: Boolean,
        val status: Int = if (active) STATUS_START else STATUS_UNNAVI,
        val turnId: Int = ClusterTurnMapper.TURN_STRAIGHT,
        val nextGuidancePointName: String = "",
        val distanceToNextGuidancePointM: Long = 0L,
        val distanceToDestinationM: Long = 0L,
        val etaSeconds: Long = 0L,
        val drivingDirection: Int = DIRECTION_NORTH,
        val turnSvg: String = "",
        val lanes: List<ClusterLaneArrow> = emptyList(),
    )

    data class ClusterDimMediaInfo(
        val title: String,
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L,
        val isPlaying: Boolean = false,
        val queueIndex: Int = -1,
        val lyricSentence: String = "",
        val artworkUri: Uri? = null,
        val uuid: String = buildMediaUuid(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            queueIndex = queueIndex,
            artworkUriString = artworkUri?.toString(),
        ),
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

        fun pushWaitingNavigationPlaceholder(): Boolean = false
        fun pushTbtState(state: ClusterTbtState, incrementalAllowed: Boolean): Boolean = false
        fun setPresentationToDimSwitch(
            appType: Int,
            packageName: String,
            className: String,
            enabled: Boolean,
        ): Boolean = false
        fun reassertActiveDimPresentation(
            displayId: Int,
            appType: Int,
            packageName: String,
            className: String,
        ): Boolean = false
        fun notifyTurnByTurnStopped(): Boolean = false
        fun pushMediaPlayback(media: ClusterDimMediaInfo): Boolean = false
        fun clearMediaPlayback(): Boolean = false
        fun isProjectionConfirmedBySystem(): Boolean = false
        fun formatDiagnosticSnapshot(): String = "adapter=custom available=$isAvailable"
    }

    private val lock = Any()
    private var lastNavTurn: ClusterNavTurn? = null
    private var lastNavPushMs: Long = Long.MIN_VALUE
    private var lastTbtState: ClusterTbtState? = null
    private var lastTbtPushMs: Long = Long.MIN_VALUE
    private var lastTelemetryLine: String? = null
    private var lastTelemetryPushMs: Long = Long.MIN_VALUE
    private var lastMediaInfo: ClusterDimMediaInfo? = null
    @Volatile private var released = false

    val isAvailable: Boolean get() = !released && adapter.isAvailable

    /** 读取车机底层 `navi.isScreenProjection` 或 `sys.ecarx.navsyncscreen.status == "1"` 真实投屏激活位。 */
    fun isProjectionConfirmedBySystem(): Boolean =
        !released && runCatching { adapter.isProjectionConfirmedBySystem() }.getOrDefault(false)

    /** 导出 DimInteraction 实车零侵入诊断快照（含底层连接态、方法签名、投影标志位与最近调用回执）。 */
    fun formatDiagnosticSnapshot(): String = synchronized(lock) {
        val adapterInfo = runCatching { adapter.formatDiagnosticSnapshot() }
            .getOrElse { "diag_error=${LogSanitizer.sanitize(it.message)}" }
        buildString {
            appendLine("DimClusterBridge: available=$isAvailable released=$released confirmed=${isProjectionConfirmedBySystem()} lastTbtActive=${lastTbtState?.active == true}")
            append(adapterInfo)
        }.trimEnd()
    }

    /** 注册到「一键彻底退出归还原车」协调器，保证 <=100ms 内归还原车仪表。 */
    fun bindReturnHook(hookId: String = "dim-cluster-bridge", order: Int = 20) {
        CarReturnCoordinator.registerHook(id = hookId, order = order) {
            releaseAndRestoreOriginalCluster()
        }
    }

    /** 无导航直接飞屏时推送最小合法占位卡（status=1, "等待导航" + notifyNavigationStatus(2)）解锁飞屏。 */
    fun pushWaitingNavigationPlaceholder(): PushStatus = synchronized(lock) {
        if (released || !adapter.isAvailable) return PushStatus.UNAVAILABLE
        val ok = runCatching { adapter.pushWaitingNavigationPlaceholder() }.getOrDefault(false)
        if (ok) {
            lastTbtState = waitingPlaceholderState()
            lastTbtPushMs = clockMs()
            PushStatus.PUSHED
        } else {
            PushStatus.FAILED
        }
    }

    /** 推送来自 iAP2 0x5201/0x5202/0x5204 的实时 TBT 状态（持续导航期自动走增量标量防闪屏）。 */
    fun pushTbtState(state: ClusterTbtState): PushStatus {
        val cleaned = state.copy(
            nextGuidancePointName = sanitizeClusterText(state.nextGuidancePointName, maxLen = 40),
            distanceToNextGuidancePointM = state.distanceToNextGuidancePointM.coerceAtLeast(0L),
            distanceToDestinationM = state.distanceToDestinationM.coerceAtLeast(0L),
            etaSeconds = state.etaSeconds.coerceAtLeast(0L),
        )
        synchronized(lock) {
            if (released || !adapter.isAvailable) return PushStatus.UNAVAILABLE
            if (!cleaned.active) {
                val stopped = runCatching { adapter.notifyTurnByTurnStopped() }.getOrDefault(false)
                lastTbtState = null
                return if (stopped) PushStatus.PUSHED else PushStatus.FAILED
            }
            val now = clockMs()
            val prev = lastTbtState
            val criticalChange = prev == null || !prev.active || prev.turnId != cleaned.turnId
            if (!criticalChange && prev == cleaned) return PushStatus.THROTTLED_OR_UNCHANGED
            if (!criticalChange && (now - lastTbtPushMs) < minPushIntervalMs) {
                return PushStatus.THROTTLED_OR_UNCHANGED
            }
            val incrementalAllowed = prev != null && prev.active
            val ok = runCatching { adapter.pushTbtState(cleaned, incrementalAllowed) }.getOrDefault(false)
            return if (ok) {
                lastTbtState = cleaned
                lastTbtPushMs = now
                PushStatus.PUSHED
            } else {
                PushStatus.FAILED
            }
        }
    }

    /** 打开或关闭仪表 Presentation 投屏开关。 */
    fun setPresentationToDimSwitch(
        appType: Int,
        packageName: String,
        className: String,
        enabled: Boolean,
    ): Boolean = synchronized(lock) {
        if (released || !adapter.isAvailable) return false
        runCatching {
            adapter.setPresentationToDimSwitch(appType, packageName, className, enabled)
        }.getOrDefault(false)
    }

    /**
     * 首帧上屏（对齐亿咖通 DASHBOARD_FIRST_DRAW）及前台飞屏活跃期轻量保活重申：
     * 驱动仪表中央主区域从 ADAS 白色小车视图切入全屏地图投屏视图并保持不被仪表服务超时重置。
     */
    fun reassertActiveDimPresentation(
        displayId: Int,
        appType: Int,
        packageName: String,
        className: String,
    ): Boolean = synchronized(lock) {
        if (released || !adapter.isAvailable) return false
        runCatching {
            adapter.reassertActiveDimPresentation(displayId, appType, packageName, className)
        }.getOrDefault(false)
    }

    /** 同步停止仪表 TBT 导航状态。 */
    fun notifyTurnByTurnStopped(): Boolean = synchronized(lock) {
        if (released || !adapter.isAvailable) return false
        lastTbtState = null
        lastNavTurn = null
        runCatching { adapter.notifyTurnByTurnStopped() }.getOrDefault(false)
    }

    /** 通过 IMediaInteraction 推送歌名、歌手、进度与单句歌词（空标题不闪烁清卡）。 */
    fun pushMediaPlayback(media: ClusterDimMediaInfo): PushStatus {
        val cleaned = media.copy(
            title = sanitizeClusterText(media.title, maxLen = 64),
            artist = sanitizeClusterText(media.artist, maxLen = 64),
            album = sanitizeClusterText(media.album, maxLen = 64),
            lyricSentence = sanitizeClusterText(media.lyricSentence, maxLen = 96),
            durationMs = media.durationMs.coerceAtLeast(0L),
        )
        if (cleaned.title.isEmpty() && cleaned.artist.isEmpty()) {
            return PushStatus.THROTTLED_OR_UNCHANGED
        }
        synchronized(lock) {
            if (released || !adapter.isAvailable) return PushStatus.UNAVAILABLE
            if (cleaned == lastMediaInfo) return PushStatus.THROTTLED_OR_UNCHANGED
            val ok = runCatching { adapter.pushMediaPlayback(cleaned) }.getOrDefault(false)
            return if (ok) {
                lastMediaInfo = cleaned
                PushStatus.PUSHED
            } else {
                PushStatus.FAILED
            }
        }
    }

    /** 显式清空仪表媒体卡片（仅断开或熄火归还时调用）。 */
    fun clearMediaPlayback(): Boolean = synchronized(lock) {
        lastMediaInfo = null
        if (released || !adapter.isAvailable) return false
        runCatching { adapter.clearMediaPlayback() }.getOrDefault(false)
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
        lastTbtState = null
        lastTelemetryLine = null
        lastMediaInfo = null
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
     * 亿咖通 DimInteraction 实车零侵入反射适配实现：
     * - 通过 DimInteraction.create(Context) 获取 INaviInteraction、IMediaInteraction 与 IDimMenuInteraction；
     * - 通过标准动态代理实现 INavigationInfo / ILaneInfo / IPlaybackInfo；
     * - 通过 setPresentationToDimSwitch 与 mPowerOperation.disableScreenProjection(false, 2) 零破坏点亮与归还。
     */
    class EcarxDimReflectionAdapter internal constructor(
        private val appContext: Context?,
        injectedDimInstance: Any? = null,
        useSystemDimFactory: Boolean = true,
    ) : DimReflectionAdapter {
        constructor(appContext: Context) : this(
            appContext = appContext,
            injectedDimInstance = null,
            useSystemDimFactory = true,
        )

        private data class PendingDimSwitch(
            val appType: Int,
            val packageName: String,
            val className: String,
            val enabled: Boolean,
        )

        private val adapterLock = Any()
        private val dimInstance: Any?
        @Volatile private var cachedNaviInteraction: Any? = null
        @Volatile private var cachedMediaInteraction: Any? = null
        @Volatile private var cachedDimMenuInteraction: Any? = null
        @Volatile private var pendingTbtOnConnect: ClusterTbtState? = null
        @Volatile private var pendingMediaOnConnect: ClusterDimMediaInfo? = null
        @Volatile private var pendingSwitchOnConnect: PendingDimSwitch? = null
        @Volatile private var adapterClosed: Boolean = false
        private var registeredNaviInstance: Any? = null
        private var registeredNaviCallbackProxy: Any? = null
        private var powerRetryExecutor: ScheduledExecutorService? = null
        private var pendingPowerRetryFuture: ScheduledFuture<*>? = null
        private var powerRetryGeneration: Long = 0L
        private var lastPushedTbt: ClusterTbtState? = null
        private var lastSwitchPackageName: String = appContext?.packageName.orEmpty()
        private var lastSwitchClassName: String =
            appContext?.javaClass?.name ?: "com.shilapi.xcertplay.CarPlayHostActivity"
        private val diagEvents = ArrayDeque<String>(DIAG_EVENT_LIMIT)

        private fun recordDiag(msg: String) {
            val ts = java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(java.util.Date())
            val line = "$ts ${LogSanitizer.sanitize(msg)}"
            synchronized(diagEvents) {
                if (diagEvents.size >= DIAG_EVENT_LIMIT) diagEvents.removeFirst()
                diagEvents.addLast(line)
            }
        }

        override fun formatDiagnosticSnapshot(): String = buildString {
            val dim = dimInstance
            val navi = cachedNaviInteraction ?: dim?.let { invokeNoArg(it, listOf("getNaviInteraction", "getINaviInteraction")) }
            val menu = cachedDimMenuInteraction ?: dim?.let { invokeNoArg(it, listOf("getDimMenuInteraction", "getIDimMenuInteraction")) }
            val media = cachedMediaInteraction ?: dim?.let { invokeNoArg(it, listOf("getMediaInteraction", "getIMediaInteraction")) }
            val vmConnected = dim?.let {
                runCatching {
                    val vm = findField(it.javaClass, "mVehicleManager")?.get(it)
                    vm?.javaClass?.methods?.firstOrNull { m -> m.name == "isConnected" && m.parameterCount == 0 }?.invoke(vm)
                }.getOrNull()
            }
            val isScreenProjField = navi?.let {
                runCatching { findField(it.javaClass, "isScreenProjection")?.get(it) }.getOrNull()
            }
            val hasPowerOp = navi?.let { hasPowerOperationHandle(it) } ?: false
            val sysProp = readSystemProperty(SYS_PROP_NAV_SYNC_SCREEN, "<unset>")
            appendLine("dimClass=${dim?.javaClass?.name ?: "<null>"} vmConnected=$vmConnected")
            appendLine("naviClass=${navi?.javaClass?.name ?: "<null>"} isScreenProjection=$isScreenProjField hasPowerOp=$hasPowerOp sysProp=$sysProp")
            appendLine("menuClass=${menu?.javaClass?.name ?: "<null>"} mediaClass=${media?.javaClass?.name ?: "<null>"}")
            appendLine("lastSwitchPkg=$lastSwitchPackageName pendingSwitch=${pendingSwitchOnConnect != null}")
            fun summarizeMethods(obj: Any?): String {
                if (obj == null) return "<none>"
                val kws = listOf("dim", "switch", "proj", "navi", "display", "screen", "mode", "menu", "tbt", "status")
                return obj.javaClass.methods
                    .filter { m -> kws.any { kw -> m.name.contains(kw, ignoreCase = true) } }
                    .map { m -> "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})" }
                    .distinct()
                    .sorted()
                    .take(24)
                    .joinToString("; ")
                    .ifBlank { "<no_matching_methods>" }
            }
            appendLine("dimMethods=[${summarizeMethods(dim)}]")
            appendLine("naviMethods=[${summarizeMethods(navi)}]")
            appendLine("menuMethods=[${summarizeMethods(menu)}]")
            val events = synchronized(diagEvents) { diagEvents.toList() }
            if (events.isEmpty()) {
                appendLine("recentEvents=(none)")
            } else {
                appendLine("recentEvents(${events.size}):")
                events.forEach { appendLine("  - $it") }
            }
        }.trimEnd()

        init {
            val created = if (!useSystemDimFactory) {
                injectedDimInstance
            } else {
                injectedDimInstance ?: runCatching {
                    val ctx = appContext ?: return@runCatching null
                    val cls = Class.forName(DIM_INTERACTION_CLASS)
                    cls.getMethod("create", Context::class.java).invoke(null, ctx)
                }.onFailure { err ->
                    runCatching { Log.i(TAG, "DimInteraction unavailable: ${LogSanitizer.sanitize(err.message)}") }
                }.getOrNull()
            }
            dimInstance = created
            if (created != null) {
                registerConnectWatcherAndConnect(created)
                refreshInteractionsLocked(created)
            }
        }

        /**
         * 只要车机成功加载 DimInteraction.create(Context) 实例即视为具备仪表桥硬件能力：
         * 解决冷启动第 0ms 底层 Binder 尚未异步连上时 getNaviInteraction() 暂返 null 导致 AirPlay 漏声明 type=111 副屏的顽疾。
         */
        override val isAvailable: Boolean
            get() = dimInstance != null

        private fun resolveNaviInteraction(): Any? {
            cachedNaviInteraction?.let { return it }
            val dim = dimInstance ?: return null
            return synchronized(adapterLock) {
                cachedNaviInteraction ?: run {
                    ensureConnected(dim)
                    refreshInteractionsLocked(dim)
                    cachedNaviInteraction
                }
            }
        }

        private fun resolveMediaInteraction(): Any? {
            cachedMediaInteraction?.let { return it }
            val dim = dimInstance ?: return null
            return synchronized(adapterLock) {
                cachedMediaInteraction ?: run {
                    ensureConnected(dim)
                    refreshInteractionsLocked(dim)
                    cachedMediaInteraction
                }
            }
        }

        private fun resolveDimMenuInteraction(): Any? {
            cachedDimMenuInteraction?.let { return it }
            val dim = dimInstance ?: return null
            return synchronized(adapterLock) {
                cachedDimMenuInteraction ?: run {
                    ensureConnected(dim)
                    refreshInteractionsLocked(dim)
                    cachedDimMenuInteraction
                }
            }
        }

        private fun refreshInteractionsLocked(dim: Any) {
            if (cachedNaviInteraction == null) {
                cachedNaviInteraction = invokeNoArg(dim, listOf("getNaviInteraction", "getINaviInteraction"))
            }
            cachedNaviInteraction?.let { registerNavigationInteractionCallbackIfNeeded(it) }
            if (cachedMediaInteraction == null) {
                cachedMediaInteraction = invokeNoArg(dim, listOf("getMediaInteraction", "getIMediaInteraction"))
            }
            if (cachedDimMenuInteraction == null) {
                cachedDimMenuInteraction = invokeNoArg(dim, listOf("getDimMenuInteraction", "getIDimMenuInteraction"))
            }
        }

        private fun registerConnectWatcherAndConnect(dim: Any) {
            runCatching {
                val watcherIface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
                val proxy = Proxy.newProxyInstance(
                    watcherIface.classLoader,
                    arrayOf(watcherIface),
                ) { inst, method, args ->
                    when (method.name) {
                        "equals" -> inst === args?.firstOrNull()
                        "hashCode" -> System.identityHashCode(inst)
                        "toString" -> "XingruiDimConnectWatcher"
                        "onConnected" -> {
                            recordDiag("watcher onConnected")
                            synchronized(adapterLock) {
                                refreshInteractionsLocked(dim)
                            }
                            replayPendingAfterConnect()
                            Unit
                        }
                        "onDisConnected", "onDisconnected" -> {
                            recordDiag("watcher onDisconnected")
                            synchronized(adapterLock) {
                                cachedNaviInteraction = null
                                cachedMediaInteraction = null
                                cachedDimMenuInteraction = null
                                registeredNaviInstance = null
                                registeredNaviCallbackProxy = null
                            }
                            Unit
                        }
                        else -> Unit
                    }
                }
                val regOnDim = dim.javaClass.methods.firstOrNull {
                    it.name == "registerConnectWatcher" && it.parameterCount == 1
                }
                if (regOnDim != null) {
                    regOnDim.invoke(dim, proxy)
                } else {
                    val vm = findField(dim.javaClass, "mVehicleManager")?.get(dim)
                    vm?.javaClass?.methods?.firstOrNull {
                        it.name == "registerConnectWatcher" && it.parameterCount == 1
                    }?.invoke(vm, proxy)
                }
            }
            ensureConnected(dim)
        }

        private fun registerNavigationInteractionCallbackIfNeeded(navi: Any) {
            if (adapterClosed) return
            val existing = synchronized(adapterLock) {
                if (adapterClosed) return
                if (registeredNaviInstance === navi && registeredNaviCallbackProxy != null) {
                    return
                }
                registeredNaviInstance to registeredNaviCallbackProxy
            }
            if (existing.first != null && existing.second != null && existing.first !== navi) {
                unregisterNavigationInteractionCallback(existing.first!!, existing.second!!)
            }
            val proxy = runCatching {
                val cbIf = Class.forName(NAVI_INTERACTION_CALLBACK_INTERFACE)
                val p = Proxy.newProxyInstance(cbIf.classLoader, arrayOf(cbIf)) { inst, method, args ->
                    when (method.name) {
                        "equals" -> inst === args?.firstOrNull()
                        "hashCode" -> System.identityHashCode(inst)
                        "toString" -> "XingruiNavigationInteractionCallback"
                        else -> defaultReturnValue(method.returnType)
                    }
                }
                val regMethod = runCatching {
                    navi.javaClass.getMethod("registerNavigationInteractionCallback", cbIf)
                }.getOrNull() ?: navi.javaClass.methods.firstOrNull {
                    it.name == "registerNavigationInteractionCallback" && it.parameterCount == 1
                }
                if (regMethod != null) {
                    regMethod.invoke(navi, p)
                    p
                } else {
                    null
                }
            }.getOrNull() ?: return

            synchronized(adapterLock) {
                if (adapterClosed) {
                    unregisterNavigationInteractionCallback(navi, proxy)
                    return
                }
                registeredNaviInstance = navi
                registeredNaviCallbackProxy = proxy
            }
        }

        private fun unregisterNavigationInteractionCallbackIfNeeded() {
            val pair = synchronized(adapterLock) {
                val navi = registeredNaviInstance
                val proxy = registeredNaviCallbackProxy
                registeredNaviInstance = null
                registeredNaviCallbackProxy = null
                if (navi != null && proxy != null) navi to proxy else null
            } ?: return
            unregisterNavigationInteractionCallback(pair.first, pair.second)
        }

        private fun unregisterNavigationInteractionCallback(navi: Any, proxy: Any) {
            runCatching {
                val cbIf = runCatching { Class.forName(NAVI_INTERACTION_CALLBACK_INTERFACE) }.getOrNull()
                val unregMethod = cbIf?.let {
                    runCatching { navi.javaClass.getMethod("unregisterNavigationInteractionCallback", it) }.getOrNull()
                } ?: navi.javaClass.methods.firstOrNull {
                    it.name == "unregisterNavigationInteractionCallback" && it.parameterCount == 1
                }
                unregMethod?.invoke(navi, proxy)
            }
        }

        private fun replayPendingAfterConnect() {
            val tbt = pendingTbtOnConnect
            if (tbt != null && resolveNaviInteraction() != null) {
                pendingTbtOnConnect = null
                pushTbtState(tbt, incrementalAllowed = false)
            }
            val media = pendingMediaOnConnect
            if (media != null && resolveMediaInteraction() != null) {
                pendingMediaOnConnect = null
                pushMediaPlayback(media)
            }
            val sw = pendingSwitchOnConnect
            if (sw != null) {
                pendingSwitchOnConnect = null
                setPresentationToDimSwitch(sw.appType, sw.packageName, sw.className, sw.enabled)
            }
        }

        override fun pushWaitingNavigationPlaceholder(): Boolean =
            pushTbtState(waitingPlaceholderState(), incrementalAllowed = false)

        override fun pushTbtState(state: ClusterTbtState, incrementalAllowed: Boolean): Boolean {
            val navi = resolveNaviInteraction()
            if (navi == null) {
                pendingTbtOnConnect = state
                return false
            }
            pendingTbtOnConnect = null
            return runCatching {
                val prev = lastPushedTbt
                if (incrementalAllowed && prev != null && prev.active) {
                    var updated = false
                    if (prev.distanceToNextGuidancePointM != state.distanceToNextGuidancePointM) {
                        updated = invokeIntMethod(
                            navi,
                            "updateDistanceToNextGuidancePoint",
                            state.distanceToNextGuidancePointM.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        ) || updated
                    }
                    if (prev.distanceToDestinationM != state.distanceToDestinationM) {
                        updated = invokeIntMethod(
                            navi,
                            "updateDistanceToDestination",
                            state.distanceToDestinationM.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        ) || updated
                    }
                    if (prev.etaSeconds != state.etaSeconds) {
                        updated = invokeIntMethod(
                            navi,
                            "updateETA",
                            state.etaSeconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        ) || updated
                    }
                    if (prev.turnId != state.turnId && state.turnId > 0) {
                        updated = invokeIntMethod(navi, "updateTurnByTurnArrow", state.turnId) || updated
                    }
                    if (prev.drivingDirection != state.drivingDirection) {
                        updated = invokeIntMethod(navi, "updateDriveDirection", state.drivingDirection) || updated
                    }
                    if (prev.nextGuidancePointName != state.nextGuidancePointName && state.nextGuidancePointName.isNotEmpty()) {
                        updated = invokeBestMethod(
                            navi,
                            listOf("updateNextGuidancePointName", "updateNextRoadName"),
                            arrayOf(state.nextGuidancePointName),
                        ) || updated
                    }
                    if (updated) {
                        lastPushedTbt = state
                        return@runCatching true
                    }
                }

                invokeIntMethod(navi, "notifyNavigationStatus", STATUS_START)
                val infoProxy = buildNavigationInfoProxy(state) ?: return@runCatching false
                val navInfoIf = Class.forName(NAVI_INFO_INTERFACE)
                val updateMethod = navi.javaClass.getMethod("updateNavigationInfo", navInfoIf)
                updateMethod.invoke(navi, infoProxy)
                lastPushedTbt = state
                true
            }.getOrDefault(false)
        }

        override fun setPresentationToDimSwitch(
            appType: Int,
            packageName: String,
            className: String,
            enabled: Boolean,
        ): Boolean {
            val dim = dimInstance ?: return false
            lastSwitchPackageName = packageName
            lastSwitchClassName = className
            if (!enabled) {
                pendingSwitchOnConnect = null
                cancelPowerHandleRetry()
            }
            ensureConnected(dim)
            val navi = resolveNaviInteraction()
            val targets = listOfNotNull(dim, navi)
            // 对齐 cp10-oem 实车验证时序：非原车高德包名必须先尝试 APP_TYPE_DEFAULT (0) 通过包名一致性校验，
            // 若导航态未立即置位 isScreenProjection 再尝试 APP_TYPE_AMAP (1)；关闭时成对复位 0 与 1。
            val candidateTypes = if (enabled) {
                if (appType == APP_TYPE_AMAP) intArrayOf(APP_TYPE_DEFAULT, APP_TYPE_AMAP)
                else intArrayOf(appType, APP_TYPE_AMAP)
            } else {
                intArrayOf(APP_TYPE_DEFAULT, APP_TYPE_AMAP)
            }
            var anyInvoked = false
            for (candidateAppType in candidateTypes.distinct()) {
                for (target in targets) {
                    if (invokeDimSwitchMethod(target, candidateAppType, packageName, className, enabled)) {
                        anyInvoked = true
                        break
                    }
                }
                if (enabled) {
                    reassertPowerProjectionSource()
                    if (isProjectionConfirmedBySystem()) break
                }
            }
            if (anyInvoked) {
                val powerMissing = enabled && (navi == null || !hasPowerOperationHandle(navi))
                if (powerMissing) {
                    pendingSwitchOnConnect = PendingDimSwitch(appType, packageName, className, true)
                    schedulePowerHandleRetry(appType, packageName, className)
                } else {
                    pendingSwitchOnConnect = null
                    if (enabled) {
                        cancelPowerHandleRetry()
                        reassertPowerProjectionSource()
                    }
                }
                runCatching {
                    Log.i(
                        TAG,
                        "setPresentationToDimSwitch ok appType=$appType pkg=$packageName " +
                            "enabled=$enabled confirmed=${isProjectionConfirmedBySystem()}",
                    )
                }
                recordDiag(
                    "setDimSwitch ok appType=$appType enabled=$enabled confirmed=${isProjectionConfirmedBySystem()} " +
                        "powerMissing=$powerMissing sysProp=${readSystemProperty(SYS_PROP_NAV_SYNC_SCREEN, "<unset>")}",
                )
                return true
            }
            recordDiag("setDimSwitch noMethodOrFailed appType=$appType enabled=$enabled naviNull=${navi == null}")
            if (enabled) {
                pendingSwitchOnConnect = PendingDimSwitch(appType, packageName, className, true)
                if (navi == null || !hasPowerOperationHandle(navi)) {
                    schedulePowerHandleRetry(appType, packageName, className)
                }
            }
            return false
        }

        override fun reassertActiveDimPresentation(
            displayId: Int,
            appType: Int,
            packageName: String,
            className: String,
        ): Boolean {
            val dim = dimInstance ?: return false
            lastSwitchPackageName = packageName
            lastSwitchClassName = className
            ensureConnected(dim)
            val initialNavi = resolveNaviInteraction()
            if (isProjectionConfirmedBySystem()) {
                if (initialNavi == null || !hasPowerOperationHandle(initialNavi)) {
                    pendingSwitchOnConnect = PendingDimSwitch(appType, packageName, className, true)
                    schedulePowerHandleRetry(appType, packageName, className)
                } else {
                    reassertPowerProjectionSource()
                }
                return true
            }
            val targets = listOfNotNull(dim, initialNavi)
            val candidateTypes = if (appType == APP_TYPE_AMAP) {
                intArrayOf(APP_TYPE_DEFAULT, APP_TYPE_AMAP)
            } else {
                intArrayOf(appType, APP_TYPE_AMAP)
            }
            var ok = false
            // 1) 严格仅以本应用自身 packageName 重申 APP_TYPE_DEFAULT (0) 与 APP_TYPE_AMAP (1) 投屏源（一旦确认激活即停）
            for (candidateType in candidateTypes.distinct()) {
                for (target in targets) {
                    if (invokeDimSwitchMethod(target, candidateType, packageName, className, true)) {
                        ok = true
                        break
                    }
                }
                reassertPowerProjectionSource()
                if (isProjectionConfirmedBySystem()) break
            }
            // 1.5) 若仍未确认激活且存在物理副屏 displayId > 1，仅以本应用自身包名兼容按 displayId 重载的固件签名
            if (!isProjectionConfirmedBySystem() && displayId > 1) {
                for (target in targets) {
                    if (invokeDimSwitchMethod(target, displayId, packageName, className, true)) {
                        ok = true
                        break
                    }
                }
                reassertPowerProjectionSource()
            }
            // 2) 电源句柄尚未就绪时启动轻量可取消异步重试，否则直接维持电源投屏放行位
            val latestNavi = resolveNaviInteraction()
            if (latestNavi == null || !hasPowerOperationHandle(latestNavi)) {
                pendingSwitchOnConnect = PendingDimSwitch(appType, packageName, className, true)
                schedulePowerHandleRetry(appType, packageName, className)
            } else {
                reassertPowerProjectionSource()
            }
            return ok
        }

        override fun isProjectionConfirmedBySystem(): Boolean {
            val navi = cachedNaviInteraction
            if (navi != null) {
                val projected = runCatching {
                    findField(navi.javaClass, "isScreenProjection")?.get(navi) as? Boolean
                }.getOrNull()
                if (projected == true) return true
            }
            val sysProp = readSystemProperty(SYS_PROP_NAV_SYNC_SCREEN, "-1")
            return sysProp == "1"
        }

        private fun invokeDimSwitchMethod(
            target: Any,
            firstIntArg: Int,
            packageName: String,
            className: String,
            enabled: Boolean,
        ): Boolean = runCatching {
            val exact = runCatching {
                target.javaClass.getMethod(
                    "setPresentationToDimSwitch",
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                )
            }.getOrNull() ?: target.javaClass.methods.firstOrNull {
                it.name == "setPresentationToDimSwitch" && it.parameterCount == 4
            }
            if (exact != null) {
                exact.invoke(target, firstIntArg, packageName, className, enabled)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        private fun cancelPowerHandleRetry() {
            synchronized(adapterLock) {
                powerRetryGeneration++
                pendingPowerRetryFuture?.cancel(false)
                pendingPowerRetryFuture = null
            }
        }

        private fun schedulePowerHandleRetry(appType: Int, packageName: String, className: String) {
            if (adapterClosed) return
            synchronized(adapterLock) {
                if (adapterClosed) return
                powerRetryGeneration++
                val gen = powerRetryGeneration
                pendingPowerRetryFuture?.cancel(false)
                val exec = powerRetryExecutor ?: Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "xingrui-dim-power-retry").apply { isDaemon = true }
                }.also { powerRetryExecutor = it }
                scheduleNextPowerHandleAttemptLocked(
                    executor = exec,
                    generation = gen,
                    attempt = 1,
                    appType = appType,
                    packageName = packageName,
                    className = className,
                )
            }
        }

        private fun scheduleNextPowerHandleAttemptLocked(
            executor: ScheduledExecutorService,
            generation: Long,
            attempt: Int,
            appType: Int,
            packageName: String,
            className: String,
        ) {
            if (adapterClosed || attempt > POWER_HANDLE_RETRY_MAX_ATTEMPTS) return
            pendingPowerRetryFuture = runCatching {
                executor.schedule(
                    {
                        runPowerHandleRetryAttempt(
                            executor = executor,
                            generation = generation,
                            attempt = attempt,
                            appType = appType,
                            packageName = packageName,
                            className = className,
                        )
                    },
                    POWER_HANDLE_RETRY_INTERVAL_MS,
                    TimeUnit.MILLISECONDS,
                )
            }.getOrNull()
        }

        private fun runPowerHandleRetryAttempt(
            executor: ScheduledExecutorService,
            generation: Long,
            attempt: Int,
            appType: Int,
            packageName: String,
            className: String,
        ) {
            val sw = synchronized(adapterLock) {
                if (adapterClosed || generation != powerRetryGeneration) return
                val pending = pendingSwitchOnConnect
                if (pending == null || !pending.enabled) return
                pending
            }
            val dim = dimInstance ?: return
            val navi = resolveNaviInteraction()
            if (navi != null && hasPowerOperationHandle(navi)) {
                synchronized(adapterLock) {
                    if (adapterClosed || generation != powerRetryGeneration) return
                    pendingSwitchOnConnect = null
                    pendingPowerRetryFuture = null
                }
                reassertPowerProjectionSource()
                for (target in listOfNotNull(dim, navi)) {
                    if (invokeDimSwitchMethod(target, APP_TYPE_AMAP, sw.packageName, sw.className, true)) {
                        break
                    }
                }
                reassertPowerProjectionSource()
                return
            }
            synchronized(adapterLock) {
                if (adapterClosed || generation != powerRetryGeneration) return
                if (attempt >= POWER_HANDLE_RETRY_MAX_ATTEMPTS) {
                    pendingPowerRetryFuture = null
                    return
                }
                scheduleNextPowerHandleAttemptLocked(
                    executor = executor,
                    generation = generation,
                    attempt = attempt + 1,
                    appType = appType,
                    packageName = packageName,
                    className = className,
                )
            }
        }

        override fun notifyTurnByTurnStopped(): Boolean {
            pendingTbtOnConnect = null
            val navi = resolveNaviInteraction() ?: return false
            lastPushedTbt = null
            return runCatching {
                val stopped = invokeNoArgBoolean(navi, "notifyTurnByTurnStopped")
                val statusReset = invokeIntMethod(navi, "notifyNavigationStatus", STATUS_UNNAVI)
                stopped || statusReset
            }.getOrDefault(false)
        }

        override fun pushMediaPlayback(media: ClusterDimMediaInfo): Boolean {
            val mediaApi = resolveMediaInteraction()
            if (mediaApi == null) {
                pendingMediaOnConnect = media
                return false
            }
            pendingMediaOnConnect = null
            return runCatching {
                val playbackIf = Class.forName(MEDIA_PLAYBACK_INFO_INTERFACE)
                val proxy = buildMediaPlaybackProxy(media, playbackIf)
                val method = mediaApi.javaClass.getMethod("updatePlaybackInfo", playbackIf)
                method.invoke(mediaApi, proxy)
                true
            }.getOrDefault(false)
        }

        override fun clearMediaPlayback(): Boolean = pushMediaPlayback(
            ClusterDimMediaInfo(
                title = "",
                artist = "",
                album = "",
                durationMs = 0L,
                isPlaying = false,
                queueIndex = -1,
                lyricSentence = "",
                artworkUri = null,
                uuid = "carplay:idle",
            ),
        )

        override fun pushNavigationInfo(turn: ClusterNavTurn): Boolean {
            if (!turn.active) return notifyTurnByTurnStopped()
            val tbtState = ClusterTbtState(
                active = true,
                status = STATUS_START,
                turnId = turn.maneuver.ecarxIconCode,
                nextGuidancePointName = turn.nextRoadName.ifBlank { "当前道路" },
                distanceToNextGuidancePointM = turn.distanceToTurnMeters.toLong(),
                distanceToDestinationM = turn.remainingDistanceMeters.toLong(),
                etaSeconds = turn.remainingTimeSeconds.toLong(),
                drivingDirection = DIRECTION_NORTH,
            )
            if (pushTbtState(tbtState, incrementalAllowed = true)) return true
            val navi = resolveNaviInteraction() ?: return false
            return runCatching {
                val roadUpdated = invokeBestMethod(
                    navi,
                    listOf("updateNextGuidancePointName", "updateNextRoadName", "updateCurrentRoadName"),
                    arrayOf(turn.nextRoadName),
                )
                roadUpdated
            }.getOrDefault(false)
        }

        override fun pushDigitalStatusCard(
            telemetry: ClusterDigitalTelemetry,
            formattedLine: String,
        ): Boolean {
            val target = resolveDimMenuInteraction() ?: resolveNaviInteraction() ?: return false
            return runCatching {
                invokeBestMethod(
                    target,
                    listOf("updateExtStatusText", "updateDriveModeInfo", "updateCurrentRoadName"),
                    arrayOf(formattedLine),
                )
            }.getOrDefault(false)
        }

        override fun restoreOriginalCluster(): Boolean {
            pendingSwitchOnConnect = null
            pendingMediaOnConnect = null
            cancelPowerHandleRetry()
            var anyOk = false
            if (notifyTurnByTurnStopped()) anyOk = true
            val pkg = appContext?.packageName?.takeIf { it.isNotBlank() } ?: lastSwitchPackageName
            if (pkg.isNotBlank() && setPresentationToDimSwitch(APP_TYPE_DEFAULT, pkg, lastSwitchClassName, false)) {
                anyOk = true
            }
            if (clearMediaPlayback()) anyOk = true
            pendingMediaOnConnect = null
            resolveDimMenuInteraction()?.let { menu ->
                if (invokeBestMethod(menu, listOf("resetDimMenu", "switchNaviMode"), arrayOf(0))) {
                    anyOk = true
                }
            }
            unregisterNavigationInteractionCallbackIfNeeded()
            return anyOk
        }

        override fun close() {
            adapterClosed = true
            pendingSwitchOnConnect = null
            pendingMediaOnConnect = null
            pendingTbtOnConnect = null
            cancelPowerHandleRetry()
            synchronized(adapterLock) {
                powerRetryExecutor?.shutdownNow()
                powerRetryExecutor = null
            }
            unregisterNavigationInteractionCallbackIfNeeded()
            val dim = dimInstance ?: return
            runCatching {
                dim.javaClass.methods.firstOrNull { it.name == "disconnect" && it.parameterCount == 0 }?.invoke(dim)
            }
        }

        private fun ensureConnected(dim: Any) {
            runCatching {
                val vmField = findField(dim.javaClass, "mVehicleManager")
                val vm = vmField?.get(dim)
                val connected = vm?.javaClass?.methods
                    ?.firstOrNull { it.name == "isConnected" && it.parameterCount == 0 }
                    ?.invoke(vm) as? Boolean
                if (connected == false) {
                    dim.javaClass.methods
                        .firstOrNull { it.name == "connect" && it.parameterCount == 0 }
                        ?.invoke(dim)
                }
            }
        }

        private fun hasPowerOperationHandle(navi: Any): Boolean =
            runCatching { findField(navi.javaClass, "mPowerOperation")?.get(navi) != null }.getOrDefault(false)

        private fun readSystemProperty(key: String, defaultValue: String): String = runCatching {
            val sp = Class.forName("android.os.SystemProperties")
            sp.getMethod("get", String::class.java, String::class.java).invoke(null, key, defaultValue) as? String
        }.getOrNull() ?: defaultValue

        private fun reassertPowerProjectionSource() {
            val navi = resolveNaviInteraction() ?: return
            runCatching {
                val powerOp = findField(navi.javaClass, "mPowerOperation")?.get(navi) ?: return
                val method = powerOp.javaClass.getMethod(
                    "disableScreenProjection",
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
                method.invoke(powerOp, false, POWER_PROJECTION_REASON_NAVI)
            }
        }

        private fun buildNavigationInfoProxy(state: ClusterTbtState): Any? = runCatching {
            val navInfoIf = Class.forName(NAVI_INFO_INTERFACE)
            val laneArray = buildLaneProxyArray(state.lanes)
            Proxy.newProxyInstance(navInfoIf.classLoader, arrayOf(navInfoIf)) { _, method, _ ->
                when (method.name) {
                    "getNavigationStatus" -> STATUS_START
                    "getNavigationTurnId" -> state.turnId
                    "getNavigationTurnSVG" -> state.turnSvg
                    "getNextGuidancePointName" -> state.nextGuidancePointName.ifBlank { "当前道路" }
                    "getDistanceToNextGuidancePoint" -> state.distanceToNextGuidancePointM
                    "getDistanceToDestination" -> state.distanceToDestinationM
                    "getETA" -> state.etaSeconds
                    "getDrivingDirection" -> state.drivingDirection
                    "getLaneInfo" -> laneArray
                    "getDayNightMode", "getMuteState" -> 0
                    "getExtensionInfo" -> null
                    else -> defaultReturnValue(method.returnType)
                }
            }
        }.getOrNull()

        private fun buildLaneProxyArray(lanes: List<ClusterLaneArrow>): Any? = runCatching {
            val laneIf = Class.forName(LANE_INFO_INTERFACE)
            val arr = ReflectArray.newInstance(laneIf, lanes.size)
            lanes.forEachIndexed { idx, lane ->
                val proxy = Proxy.newProxyInstance(laneIf.classLoader, arrayOf(laneIf)) { _, method, _ ->
                    when (method.name) {
                        "getLaneNumber" -> lane.laneNumber
                        "getLaneBackIcon" -> lane.backIcon
                        "getLaneBackIconId" -> lane.backIconId
                        else -> defaultReturnValue(method.returnType)
                    }
                }
                ReflectArray.set(arr, idx, proxy)
            }
            arr
        }.getOrNull()

        private fun buildMediaPlaybackProxy(media: ClusterDimMediaInfo, playbackIf: Class<*>): Any =
            Proxy.newProxyInstance(playbackIf.classLoader, arrayOf(playbackIf)) { _, method, _ ->
                when (method.name) {
                    "getUUID" -> media.uuid
                    "getTitle" -> media.title
                    "getArtist" -> media.artist
                    "getAlbum" -> media.album
                    "getDuration" -> media.durationMs
                    "getPlaybackStatus" -> if (media.isPlaying) 1 else 0
                    "getPlayingItemPositionInQueue" -> media.queueIndex
                    "getSourceType" -> DIM_MEDIA_SOURCE_TYPE
                    "getArtwork" -> media.artworkUri
                    "getLyricContent" -> media.lyricSentence
                    "getCurrentLyricSentence" -> media.lyricSentence
                    "getLyric", "getPreviousArtwork", "getNextArtwork", "getMediaPath" -> null
                    "getRadioFrequency", "getRadioStationName" -> ""
                    "getLoopMode", "getRadioMode", "getFavoriteState" -> 0
                    else -> defaultReturnValue(method.returnType)
                }
            }

        private fun defaultReturnValue(type: Class<*>): Any? = when (type) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            String::class.java -> ""
            else -> null
        }

        private fun findField(startClass: Class<*>, fieldName: String): java.lang.reflect.Field? {
            var cur: Class<*>? = startClass
            while (cur != null) {
                runCatching {
                    val f = cur.getDeclaredField(fieldName)
                    f.isAccessible = true
                    return f
                }
                cur = cur.superclass
            }
            return null
        }

        private fun invokeNoArg(target: Any, names: List<String>): Any? {
            for (name in names) {
                val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 } ?: continue
                val res = runCatching { m.invoke(target) }.getOrNull()
                if (res != null) return res
            }
            return null
        }

        private fun invokeNoArgBoolean(target: Any, name: String): Boolean {
            val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 } ?: return false
            return runCatching {
                m.invoke(target)
                true
            }.getOrDefault(false)
        }

        private fun invokeIntMethod(target: Any, name: String, value: Int): Boolean {
            val m = target.javaClass.methods.firstOrNull {
                it.name == name && it.parameterCount == 1 &&
                    (it.parameterTypes[0] == Int::class.javaPrimitiveType || it.parameterTypes[0] == Int::class.javaObjectType)
            } ?: return false
            return runCatching {
                m.invoke(target, value)
                true
            }.getOrDefault(false)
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
        private const val NAVI_INFO_INTERFACE =
            "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$INavigationInfo"
        private const val NAVI_INTERACTION_CALLBACK_INTERFACE =
            "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$INavigationInteractionCallback"
        private const val LANE_INFO_INTERFACE =
            "com.ecarx.xui.adaptapi.diminteraction.INaviInteraction\$ILaneInfo"
        private const val MEDIA_PLAYBACK_INFO_INTERFACE =
            "com.ecarx.xui.adaptapi.diminteraction.IMediaInteraction\$IPlaybackInfo"
        private const val POWER_HANDLE_RETRY_INTERVAL_MS = 250L
        private const val POWER_HANDLE_RETRY_MAX_ATTEMPTS = 10
        private const val DIAG_EVENT_LIMIT = 40

        const val DEFAULT_MIN_PUSH_INTERVAL_MS = 500L
        const val STATUS_UNNAVI = 0
        const val STATUS_SUCCEED = 1
        const val STATUS_START = 2
        const val STATUS_END = 3
        const val DIRECTION_NORTH = 3
        const val APP_TYPE_DEFAULT = 0
        const val APP_TYPE_AMAP = 1
        const val DIM_NAVI_MODE_DEFAULT = 0
        const val DIM_NAVI_MODE_MAP_CARD = 1
        const val DIM_NAVI_MODE_FULL_MAP = 2
        const val DIM_MEDIA_SOURCE_TYPE = 36
        const val POWER_PROJECTION_REASON_NAVI = 2
        const val SYS_PROP_NAV_SYNC_SCREEN = "sys.ecarx.navsyncscreen.status"

        fun waitingPlaceholderState(): ClusterTbtState = ClusterTbtState(
            active = true,
            status = STATUS_SUCCEED,
            turnId = 0,
            nextGuidancePointName = "等待导航",
            distanceToNextGuidancePointM = 0L,
            distanceToDestinationM = 0L,
            etaSeconds = 0L,
            drivingDirection = 0,
        )

        internal fun buildMediaUuid(
            title: String,
            artist: String = "",
            album: String = "",
            durationMs: Long = 0L,
            queueIndex: Int = -1,
            artworkUriString: String? = null,
        ): String =
            "carplay:${title.hashCode()}:${artist.hashCode()}:${album.hashCode()}:$durationMs:$queueIndex:${artworkUriString?.hashCode() ?: 0}"
    }
}

/**
 * Apple iAP2 RouteGuidance maneuverType -> 亿咖通仪表 VehicleTurnId (102..130) 精确映射表
 * （对齐实车字节码逆向详规 re_notes_1_dual_screen_cluster.md §3.2）。
 */
object ClusterTurnMapper {
    const val UNCALIBRATED = -1
    const val TURN_LEFT = 102
    const val TURN_RIGHT = 103
    const val SLIGHT_LEFT = 104
    const val SLIGHT_RIGHT = 105
    const val SHARP_LEFT = 106
    const val SHARP_RIGHT = 107
    const val UTURN = 108
    const val TURN_STRAIGHT = 109
    const val ENTER_ROUNDABOUT = 111
    const val EXIT_ROUNDABOUT = 112
    const val ARRIVED = 115
    const val FOLLOW_OR_MERGE = 120
    const val ROUNDABOUT_EXIT_MIN = 121
    const val ROUNDABOUT_EXIT_MAX = 130

    fun toVehicleTurnId(maneuverType: Int?): Int = when (maneuverType) {
        null -> UNCALIBRATED
        0, 3, 11 -> TURN_STRAIGHT
        1, 20 -> TURN_LEFT
        2, 21 -> TURN_RIGHT
        4, 18, 19, 26 -> UTURN
        5, 8, 9, 51 -> FOLLOW_OR_MERGE
        6 -> ENTER_ROUNDABOUT
        7 -> EXIT_ROUNDABOUT
        10, 12, 24, 25, 27 -> ARRIVED
        13, 22, 49, 52 -> SLIGHT_LEFT
        14, 23, 50, 53 -> SLIGHT_RIGHT
        47 -> SHARP_LEFT
        48 -> SHARP_RIGHT
        in 28..37 -> maneuverType + 93
        in 38..46 -> ROUNDABOUT_EXIT_MAX
        else -> UNCALIBRATED
    }

    fun toNavManeuver(maneuverType: Int?): DimClusterBridge.NavManeuver = when (toVehicleTurnId(maneuverType)) {
        TURN_LEFT, SHARP_LEFT -> DimClusterBridge.NavManeuver.TURN_LEFT
        TURN_RIGHT, SHARP_RIGHT -> DimClusterBridge.NavManeuver.TURN_RIGHT
        SLIGHT_LEFT -> DimClusterBridge.NavManeuver.SLIGHT_LEFT
        SLIGHT_RIGHT -> DimClusterBridge.NavManeuver.SLIGHT_RIGHT
        UTURN -> DimClusterBridge.NavManeuver.UTURN
        ENTER_ROUNDABOUT, EXIT_ROUNDABOUT, in ROUNDABOUT_EXIT_MIN..ROUNDABOUT_EXIT_MAX ->
            DimClusterBridge.NavManeuver.ROUNDABOUT
        ARRIVED -> DimClusterBridge.NavManeuver.ARRIVED
        else -> DimClusterBridge.NavManeuver.STRAIGHT
    }
}

/**
 * 纯 JVM 可测 iAP2 0x5201 / 0x5202 / 0x5204 导航帧状态合并器：
 * 接收来自 CarPlayController.routeGuidanceListener 的原始 Iap2Frame，输出仪表 DimClusterBridge.ClusterTbtState。
 */
class ClusterRouteGuidanceParser {
    private data class ManeuverSlot(
        val maneuverType: Int? = null,
        val nextRoadName: String? = null,
        val instruction: String? = null,
    )

    private var active = false
    private var currentRoadName = ""
    private var distanceToNextM = 0L
    private var distanceRemainingM = 0L
    private var timeRemainingSec = 0L
    private var activeManeuverOrder: List<Int> = emptyList()
    private val maneuvers = LinkedHashMap<Int, ManeuverSlot>()
    private var currentLaneIndex: Int? = null
    private val laneEvents = LinkedHashMap<Int, List<DimClusterBridge.ClusterLaneArrow>>()

    @Synchronized
    fun onFrame(frame: Iap2Frame): DimClusterBridge.ClusterTbtState? {
        return when (frame.messageId) {
            MSG_ROUTE_GUIDANCE_UPDATE -> parseRouteUpdate(frame)
            MSG_ROUTE_GUIDANCE_MANEUVER_UPDATE -> parseManeuverUpdate(frame)
            MSG_ROUTE_GUIDANCE_LANE_UPDATE -> parseLaneUpdate(frame)
            else -> null
        }
    }

    @Synchronized
    fun reset() {
        active = false
        currentRoadName = ""
        distanceToNextM = 0L
        distanceRemainingM = 0L
        timeRemainingSec = 0L
        activeManeuverOrder = emptyList()
        maneuvers.clear()
        currentLaneIndex = null
        laneEvents.clear()
    }

    private fun parseRouteUpdate(frame: Iap2Frame): DimClusterBridge.ClusterTbtState {
        val body = Iap2Messages.reader(frame)
        body.optionalU8(PARAM_ROUTE_STATE)?.let { routeState ->
            active = routeState != 0
            if (!active) {
                maneuvers.clear()
                laneEvents.clear()
                activeManeuverOrder = emptyList()
            }
        }
        body.optionalString(PARAM_CURRENT_ROAD_NAME)?.let { currentRoadName = it }
        body.optionalRaw(PARAM_DISTANCE_REMAINING)?.let { distanceRemainingM = readUnsignedBe(it) }
        (body.optionalRaw(PARAM_TIME_REMAINING_OFFICIAL) ?: body.optionalRaw(PARAM_TIME_REMAINING_LEGACY))
            ?.let { timeRemainingSec = readUnsignedBe(it) }
        (body.optionalRaw(PARAM_DISTANCE_TO_NEXT_OFFICIAL) ?: body.optionalRaw(PARAM_DISTANCE_TO_NEXT_LEGACY))
            ?.let { distanceToNextM = readUnsignedBe(it) }
        (body.optionalRaw(PARAM_MANEUVER_ORDER_OFFICIAL) ?: body.optionalRaw(PARAM_MANEUVER_ORDER_LEGACY))
            ?.let { raw ->
                val order = ArrayList<Int>(raw.size / 2)
                var i = 0
                while (i + 1 < raw.size) {
                    order.add(((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF))
                    i += 2
                }
                activeManeuverOrder = order
            }
        (body.optionalRaw(PARAM_CURRENT_LANE_INDEX_OFFICIAL) ?: body.optionalRaw(PARAM_CURRENT_LANE_INDEX_LEGACY))
            ?.let {
                currentLaneIndex = readUnsignedBe(it).toInt()
            }
        return snapshotLocked()
    }

    private fun parseManeuverUpdate(frame: Iap2Frame): DimClusterBridge.ClusterTbtState {
        val body = Iap2Messages.reader(frame)
        val index = body.optionalU16(PARAM_MANEUVER_INDEX) ?: 0
        val maneuverType = body.optionalRaw(PARAM_MANEUVER_TYPE)?.firstOrNull()?.let { it.toInt() and 0xFF }
        val instruction = body.optionalString(PARAM_MANEUVER_INSTRUCTION)
        val nextRoad = body.optionalString(PARAM_MANEUVER_AFTER_ROAD_OFFICIAL)
            ?: body.optionalString(PARAM_MANEUVER_NEXT_ROAD_LEGACY)
        val prev = maneuvers[index]
        maneuvers[index] = ManeuverSlot(
            maneuverType = maneuverType ?: prev?.maneuverType,
            nextRoadName = nextRoad ?: prev?.nextRoadName,
            instruction = instruction ?: prev?.instruction,
        )
        return snapshotLocked()
    }

    private fun parseLaneUpdate(frame: Iap2Frame): DimClusterBridge.ClusterTbtState {
        val body = Iap2Messages.reader(frame)
        val index = body.optionalU16(PARAM_LANE_INDEX) ?: 0
        val laneGroups = body.all(PARAM_LANE_INFO_GROUP)
        val arrows = laneGroups.mapIndexed { idx, _ ->
            DimClusterBridge.ClusterLaneArrow(laneNumber = idx)
        }
        laneEvents[index] = arrows
        return snapshotLocked()
    }

    private fun snapshotLocked(): DimClusterBridge.ClusterTbtState {
        if (!active) {
            return DimClusterBridge.ClusterTbtState(active = false, status = DimClusterBridge.STATUS_UNNAVI)
        }
        // 当起点标记 (type == 11) 仍在列表首位且后续已有真实转弯项时，优先展示下一真实转弯箭头防错过首路口
        val orderedSlots = activeManeuverOrder.mapNotNull { maneuvers[it] }
        val activeSlot = if (orderedSlots.size >= 2 && orderedSlots[0].maneuverType == 11 && orderedSlots[1].maneuverType != 11) {
            orderedSlots[1]
        } else {
            orderedSlots.firstOrNull() ?: maneuvers.values.firstOrNull()
        }
        val mappedTurnId = ClusterTurnMapper.toVehicleTurnId(activeSlot?.maneuverType).let { id ->
            if (id == ClusterTurnMapper.UNCALIBRATED) ClusterTurnMapper.TURN_STRAIGHT else id
        }
        val roadName = activeSlot?.nextRoadName?.takeIf { it.isNotBlank() }
            ?: activeSlot?.instruction?.takeIf { it.isNotBlank() }
            ?: currentRoadName.ifBlank { "当前道路" }
        val lanes = currentLaneIndex?.let { laneEvents[it] }.orEmpty()
        return DimClusterBridge.ClusterTbtState(
            active = true,
            status = DimClusterBridge.STATUS_START,
            turnId = mappedTurnId,
            nextGuidancePointName = roadName,
            distanceToNextGuidancePointM = distanceToNextM,
            distanceToDestinationM = distanceRemainingM,
            etaSeconds = timeRemainingSec,
            drivingDirection = DimClusterBridge.DIRECTION_NORTH,
            lanes = lanes,
        )
    }

    private fun readUnsignedBe(bytes: ByteArray): Long {
        var acc = 0L
        for (b in bytes) {
            acc = (acc shl 8) or (b.toLong() and 0xFFL)
        }
        return acc
    }

    companion object {
        const val MSG_ROUTE_GUIDANCE_UPDATE = 0x5201
        const val MSG_ROUTE_GUIDANCE_MANEUVER_UPDATE = 0x5202
        const val MSG_ROUTE_GUIDANCE_LANE_UPDATE = 0x5204

        // iAP2 RouteGuidanceUpdate (0x5201) official TLV IDs (with backward-compatible test fallbacks)
        private const val PARAM_ROUTE_STATE = 1
        private const val PARAM_CURRENT_ROAD_NAME = 3
        private const val PARAM_TIME_REMAINING_OFFICIAL = 5
        private const val PARAM_TIME_REMAINING_LEGACY = 6
        private const val PARAM_DISTANCE_REMAINING = 7
        private const val PARAM_DISTANCE_TO_NEXT_OFFICIAL = 10
        private const val PARAM_DISTANCE_TO_NEXT_LEGACY = 9
        private const val PARAM_MANEUVER_ORDER_OFFICIAL = 13
        private const val PARAM_MANEUVER_ORDER_LEGACY = 11
        private const val PARAM_CURRENT_LANE_INDEX_OFFICIAL = 16
        private const val PARAM_CURRENT_LANE_INDEX_LEGACY = 13

        // iAP2 RouteGuidanceManeuverUpdate (0x5202) official TLV IDs
        private const val PARAM_MANEUVER_INDEX = 1
        private const val PARAM_MANEUVER_INSTRUCTION = 2
        private const val PARAM_MANEUVER_TYPE = 3
        private const val PARAM_MANEUVER_AFTER_ROAD_OFFICIAL = 4
        private const val PARAM_MANEUVER_NEXT_ROAD_LEGACY = 6

        // iAP2 LaneGuidanceInfoUpdate (0x5204) standard parameter IDs
        private const val PARAM_LANE_INDEX = 1
        private const val PARAM_LANE_INFO_GROUP = 2
    }
}
