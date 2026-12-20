package com.shilapi.xcertplay.xingrui.cockpit

import android.content.Context
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.xingrui.VehicleProbeExporter
import com.shilapi.xcertplay.xingrui.audio.BoomDspConfig
import com.shilapi.xcertplay.xingrui.audio.BoomDspEngine
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.audio.CarAudioCoordinator
import com.shilapi.xcertplay.xingrui.audio.VoiceAlertPlayer
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.VehicleGear
import com.shilapi.xcertplay.xingrui.climate.XingruiClimateController
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.cluster.ParkingGuideExporter
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.VehiclePowerManager
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrLanStreamServer
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.trip.ActiveVehicleGuard
import com.shilapi.xcertplay.xingrui.trip.MaintenanceLedger
import com.shilapi.xcertplay.xingrui.trip.NightOwlTripEngine
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.vision.BdstarAvmBridge
import com.shilapi.xcertplay.xingrui.vision.CornerRadarEvaluator
import com.shilapi.xcertplay.xingrui.vision.RadarDistanceSnapshot
import com.shilapi.xcertplay.xingrui.vhal.VhalEventBus
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 方向盘物理键 0.8s 长按快捷呼出检测器（纯 JVM 可测）：
 * - 短按（< 800ms 抬起）100% 透传给原车/CarPlay 切歌或接听，不吞键；
 * - 按住达到 >= 800ms 时单次触发 [onLongPressTriggered]（切换打开/收起苹果液态玻璃全屏车控抽屉），
 *   并吞掉后续重复帧与抬起事件，防止误切歌。
 */
class SteeringLongPressDetector(
    private val thresholdMs: Long = DEFAULT_LONG_PRESS_MS,
    private val eligibleKeyCodes: Set<Int> = DEFAULT_ELIGIBLE_KEYS,
    private val onLongPressTriggered: (keyCode: Int) -> Unit,
) {
    private var activeKeyCode: Int = KeyEvent.KEYCODE_UNKNOWN
    private var downTimestampMs: Long = 0L
    private var consumedCurrentPress: Boolean = false

    /**
     * @return true 表示该事件已被长按快捷手势消费（宿主应拦截不再下发）；false 表示透传。
     */
    fun onKeyEvent(action: Int, keyCode: Int, repeatCount: Int, eventTimeMs: Long): Boolean {
        if (keyCode !in eligibleKeyCodes) return false
        return when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeatCount == 0 || activeKeyCode != keyCode) {
                    activeKeyCode = keyCode
                    downTimestampMs = eventTimeMs
                    consumedCurrentPress = false
                    false
                } else {
                    if (!consumedCurrentPress && (eventTimeMs - downTimestampMs) >= thresholdMs) {
                        consumedCurrentPress = true
                        onLongPressTriggered(keyCode)
                    }
                    consumedCurrentPress
                }
            }
            KeyEvent.ACTION_UP -> {
                val wasConsumed = (activeKeyCode == keyCode) && consumedCurrentPress
                if (activeKeyCode == keyCode) {
                    activeKeyCode = KeyEvent.KEYCODE_UNKNOWN
                    downTimestampMs = 0L
                    consumedCurrentPress = false
                }
                wasConsumed
            }
            else -> false
        }
    }

    fun reset() {
        activeKeyCode = KeyEvent.KEYCODE_UNKNOWN
        downTimestampMs = 0L
        consumedCurrentPress = false
    }

    companion object {
        const val DEFAULT_LONG_PRESS_MS = 800L

        // 方向盘常见媒体上下曲、播放暂停及吉利/亿咖通自定义 * 键候选键码
        val DEFAULT_ELIGIBLE_KEYS: Set<Int> = setOf(
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_STAR,
            KeyEvent.KEYCODE_BUTTON_1,
            KeyEvent.KEYCODE_F12,
        )
    }
}

/**
 * 宿主界面一站式响应式快照（供 CarPlayHostActivity 与 XingruiSettingsScreen 订阅）。
 */
data class CockpitUiSnapshot(
    val boomConfig: BoomDspConfig = BoomDspConfig(),
    val boomNativeLoaded: Boolean = false,
    val boomNeonAccelerated: Boolean = false,
    val reverseDuckEnabled: Boolean = true,
    val callFanReduceEnabled: Boolean = true,
    val activeAlert: ActiveVehicleGuard.GuardAlert? = null,
    val latestTripRingSummary: String = "尚未产生驻车结算单次行程",
    val latestDailyReportSummary: String = "跨 24 点 · 停满 2h 自动封账日报待生成",
    val fuelCalibrationSummary: String = "自校准系数 ×1.00（50L 油箱双轨核对）",
    val maintenanceSummary: String = "每 10,000 km / 12 个月机油保养倒数",
    val currentOdometerKm: Double = 0.0,
    val dvrGalleryUrl: String? = null,
    val dvrRootSummary: String = "待开启 60fps 局域网秒看通道",
    val lockedIncidentCount: Int = 0,
    val parkingGuideUrl: String? = null,
    val parkingGuideStatus: String = "挂 P 档或点击一键生成地库四向留证离线寻车码",
    val active5GhzWifiSsid: String? = null,
    val active5GhzWifiPassphrase: String? = null,
)

/**
 * 星瑞 CarPlay v0.2.0 进程级座舱总装配协调器：
 * 将原生 ARM64 NEON Boom DSP、双通道舒适车控、夜猫子真实油耗日报与保养账本、主动护车灵动岛、
 * 60fps 记录仪局域网秒看与自动锁存、地库四向留证离线寻车、液晶仪表桥、360 零冲突切换与四角雷达
 * 统一挂载至两态零耗电电源总闸（VehiclePowerManager）与一键归还原车协调器（CarReturnCoordinator）。
 */
object XingruiCockpitCoordinator {
    private const val TAG = "xingrui-cockpit"
    private const val PREFS_NAME = "xingrui_cockpit_v02_prefs"

    private const val KEY_BOOM_ENABLED = "boom_enabled"
    private const val KEY_BOOM_PRESET = "boom_preset"
    private const val KEY_BOOM_GAIN = "boom_gain"
    private const val KEY_BOOM_WIDTH = "boom_width"
    private const val KEY_BOOM_BASS = "boom_bass"
    private const val KEY_REVERSE_DUCK = "reverse_duck_enabled"
    private const val KEY_CALL_FAN_REDUCE = "call_fan_reduce_enabled"

    // VHAL 属性常量（严格对齐 SignalRegistry 与实车探针）
    private const val VHAL_VEHICLE_SPEED = 0x11600207
    private const val VHAL_PERF_ODOMETER = 0x11600204
    private const val VHAL_ENGINE_RPM = 0x11600305
    private const val VHAL_ENGINE_OIL_TEMP = 0x11600304
    private const val VHAL_FUEL_LEVEL = 0x11600307
    private const val VHAL_FUEL_DOOR_OPEN = 0x11200308
    private const val VHAL_CURRENT_GEAR = 0x11400401
    private const val VHAL_STEERING_ANGLE = 0x11600409
    private const val VHAL_ABS_ACTIVE = 0x1120040A
    private const val VHAL_TRACTION_ACTIVE = 0x1120040B
    private const val VHAL_OUTSIDE_TEMP = 0x11600703

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var initialized = false

    private var boomEngine: BoomDspEngine? = null
    private var voiceAlertPlayer: VoiceAlertPlayer? = null
    private var climateController: XingruiClimateController? = null
    private var audioCoordinator: CarAudioCoordinator? = null
    private var tripEngine: NightOwlTripEngine? = null
    private var maintenanceLedger: MaintenanceLedger? = null
    private var vehicleGuard: ActiveVehicleGuard? = null
    private var incidentLocker: AutoIncidentLocker? = null
    private var dvrServer: DvrLanStreamServer? = null
    private var parkingRecorder = ParkingGuideExporter.IndoorParkingTrailRecorder()
    private var parkingServer: ParkingGuideExporter.ParkingGuideServer? = null
    private var clusterBridge: DimClusterBridge? = null
    private val avmSessionController = BdstarAvmBridge.SessionCoordinator()

    private var vhalBus: VhalEventBus? = null
    private val vhalSubscriptions = mutableListOf<Closeable>()

    // 实时车况缓存（零轮询事件驱动更新）
    @Volatile private var latestSpeedKmh: Float = 0f
    @Volatile private var prevSpeedMpsForDecel: Float = 0f
    @Volatile private var prevSpeedSampleMs: Long = 0L
    @Volatile private var latestGearCode: Int = VehicleGear.PARK.rawCode
    @Volatile private var latestOdometerKm: Double? = null
    @Volatile private var latestFuelLiters: Double? = null
    @Volatile private var latestOilTempC: Float? = null
    @Volatile private var latestEngineRpm: Int? = null
    @Volatile private var latestBatteryRaw: Int? = null
    @Volatile private var latestFuelDoorOpen: Boolean = false
    @Volatile private var latestAbsActive: Boolean = false
    @Volatile private var latestTcsActive: Boolean = false
    @Volatile private var latestSteeringDeg: Float = 0f
    @Volatile private var prevSteeringDeg: Float = 0f
    @Volatile private var prevSteeringMs: Long = 0L
    @Volatile private var latestTireFlC: Int? = null
    @Volatile private var latestTireFrC: Int? = null
    @Volatile private var latestTireRlC: Int? = null
    @Volatile private var latestTireRrC: Int? = null

    @Volatile
    var latestRadarSnapshot: RadarDistanceSnapshot = RadarDistanceSnapshot()
        private set

    private val _uiState = MutableStateFlow(CockpitUiSnapshot())
    val uiState: StateFlow<CockpitUiSnapshot> = _uiState.asStateFlow()

    private val emptyClimateFlow = MutableStateFlow(ClimateCockpitState())
    val climateState: StateFlow<ClimateCockpitState>
        get() = climateController?.state ?: emptyClimateFlow

    fun drawerActions(): ClimateDrawerActions =
        climateController?.asDrawerActions() ?: ClimateDrawerActions()

    fun ensureInitialized(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            if (initialized) return
            initialized = true
            appContext = ctx

            val savedBoom = loadBoomConfig(ctx)
            val dsp = BoomDspEngine(initialConfig = savedBoom, autoAttachHook = true)
            boomEngine = dsp

            val alertPlayer = VoiceAlertPlayer.create(ctx)
            voiceAlertPlayer = alertPlayer
            Thread({ runCatching { alertPlayer.preloadAll() } }, "xingrui-alert-preload").apply {
                isDaemon = true
                start()
            }

            val climate = XingruiClimateController(ctx)
            climateController = climate
            Thread({ runCatching { climate.start() } }, "xingrui-climate-connect").apply {
                isDaemon = true
                start()
            }

            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val volBackend = am?.let { CarAudioCoordinator.AndroidAudioManagerVolumeBackend(it) }
            val fanBackend = object : CarAudioCoordinator.HvacFanControlBackend {
                override fun getFanSpeed(): Int = climate.state.value.fanSpeed
                override fun setFanSpeed(level: Int): Boolean =
                    climate.setFanSpeed(level).isApplied
            }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val audioCoord = CarAudioCoordinator(
                volumeBackend = volBackend,
                hvacFanBackend = fanBackend,
                scheduleDelayed = { delayMs, task -> mainHandler.postDelayed(task, delayMs) },
            ).apply {
                reverseDuckEnabled = prefs.getBoolean(KEY_REVERSE_DUCK, true)
                callFanReduceEnabled = prefs.getBoolean(KEY_CALL_FAN_REDUCE, true)
            }
            audioCoordinator = audioCoord

            val tripStorage = File(ctx.filesDir, "xingrui_trip").apply { mkdirs() }
            val trip = NightOwlTripEngine(storageDir = tripStorage)
            tripEngine = trip
            val powerOnRes = runCatching { trip.onPowerOn(System.currentTimeMillis()) }.getOrNull()

            val ledger = MaintenanceLedger(storageDir = tripStorage)
            maintenanceLedger = ledger

            val guard = ActiveVehicleGuard(
                onUnclosedLeakAlert = {
                    alertPlayer.play(VoiceAlertPlayer.AlertType.DOOR_OR_WINDOW_OPEN)
                },
            )
            vehicleGuard = guard

            val dvrRoot = detectPreferredDvrRoot(ctx)
            val locker = AutoIncidentLocker(
                sourceDir = dvrRoot,
                onEventLocked = {
                    refreshUiSnapshotLocked()
                },
            )
            incidentLocker = locker

            val dim = DimClusterBridge(ctx).also { it.bindReturnHook() }
            clusterBridge = dim

            // 注册电源两态监听与一键彻底退出归还原车钩子
            VehiclePowerManager.ensureRegistered(ctx)
            VehiclePowerManager.addListener(powerListener)
            CarReturnCoordinator.registerHook("xingrui-cockpit-v02", order = 15) {
                releaseAllForRestoreExit()
            }

            // 启动只读事件驱动 VHAL 订阅
            startVhalTelemetrySubscriptionsAsync(ctx)

            refreshActive5GhzCredentialsLocked(ctx)
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = powerOnRes?.settledDailyReport)
            refreshUiSnapshotLocked()
        }
    }

    private val powerListener = object : VehiclePowerManager.Listener {
        override fun onEnterPoweredBackground(reason: String) {
            // 通电期息屏/退后台：立即释放本地 360 预览句柄，但保留 DVR 与寻车局域网 HTTP 供熄火未开门窗口手机秒看
            runCatching { avmSessionController.releaseHandleSynchronously() }
        }

        override fun onExitPoweredBackground(reason: String) {
            val ctx = appContext ?: return
            synchronized(lock) {
                refreshActive5GhzCredentialsLocked(ctx)
                refreshUiSnapshotLocked()
            }
        }

        override fun onEnterStrSleep(reason: String) {
            performStrSleepShutdown()
        }

        override fun onExitStrWake(reason: String) {
            val ctx = appContext ?: return
            synchronized(lock) {
                val settled = runCatching { tripEngine?.onPowerOn(System.currentTimeMillis())?.settledDailyReport }.getOrNull()
                startVhalTelemetrySubscriptionsAsync(ctx)
                Thread({ runCatching { climateController?.start() } }, "xingrui-climate-reconnect").apply {
                    isDaemon = true
                    start()
                }
                refreshTripAndMaintenanceSummariesLocked(settledOnBoot = settled)
                refreshUiSnapshotLocked()
            }
        }
    }

    /** 前台轻量步进（仅在 Activity 处于前台活跃时每 2 秒调用一次，退后台/熄火不运行）。 */
    fun tickForeground() {
        val climate = synchronized(lock) { climateController } ?: return
        runCatching { climate.tick() }
    }

    /** STRMODE 熄火断电 100ms 安全收口：雾灯/后视镜加热复位、老家内循环落锁、音量风量还原、行程原子落盘、局域网服务全关。 */
    fun performStrSleepShutdown() {
        synchronized(lock) {
            runCatching { avmSessionController.releaseHandleSynchronously() }
            runCatching { stopDvrLanServerLocked() }
            runCatching { stopParkingGuideServerLocked() }
            runCatching { audioCoordinator?.restoreAllSnapshotsForShutdown() }
            runCatching { climateController?.onStrSleepShutdown() }
            runCatching { tripEngine?.onParkOrStrSleep(System.currentTimeMillis()) }
            runCatching { clusterBridge?.releaseAndRestoreOriginalCluster() }
            stopVhalTelemetrySubscriptionsLocked()
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = null)
            refreshUiSnapshotLocked()
        }
    }

    private fun releaseAllForRestoreExit() {
        synchronized(lock) {
            performStrSleepShutdown()
            runCatching { climateController?.close() }
            runCatching { audioCoordinator?.close() }
            runCatching { incidentLocker?.close() }
            runCatching { clusterBridge?.close() }
            runCatching { voiceAlertPlayer?.close() }
            runCatching { boomEngine?.close() }
            boomEngine = null
            voiceAlertPlayer = null
            climateController = null
            audioCoordinator = null
            incidentLocker = null
            clusterBridge = null
            initialized = false
        }
    }

    // ==================== Boom 3D 原生音效与智能音频开关 ====================

    fun updateBoomConfig(transform: (BoomDspConfig) -> BoomDspConfig) {
        synchronized(lock) {
            val engine = boomEngine ?: return
            val next = transform(engine.currentConfig).clamped()
            engine.updateConfig(next)
            appContext?.let { saveBoomConfig(it, next) }
            refreshUiSnapshotLocked()
        }
    }

    fun selectBoomPreset(preset: BoomPreset) {
        synchronized(lock) {
            val engine = boomEngine ?: return
            val next = BoomDspConfig.forPreset(preset, enabled = engine.currentConfig.enabled)
            engine.updateConfig(next)
            appContext?.let { saveBoomConfig(it, next) }
            refreshUiSnapshotLocked()
        }
    }

    fun setReverseDuckEnabled(enabled: Boolean) {
        synchronized(lock) {
            audioCoordinator?.reverseDuckEnabled = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_REVERSE_DUCK, enabled)?.apply()
            refreshUiSnapshotLocked()
        }
    }

    fun setCallFanReduceEnabled(enabled: Boolean) {
        synchronized(lock) {
            audioCoordinator?.callFanReduceEnabled = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_CALL_FAN_REDUCE, enabled)?.apply()
            refreshUiSnapshotLocked()
        }
    }

    fun notifyCallActiveChanged(inCall: Boolean) {
        synchronized(lock) {
            runCatching { audioCoordinator?.onCallStateChanged(inCall) }
            runCatching { climateController?.onCallStateChanged(inCall) }
        }
    }

    fun dismissActiveAlert() {
        synchronized(lock) {
            _uiState.value = _uiState.value.copy(activeAlert = null)
        }
    }

    fun closeAllWindowsFromAlert() {
        synchronized(lock) {
            runCatching { climateController?.closeAllWindows() }
            _uiState.value = _uiState.value.copy(activeAlert = null)
        }
    }

    // ==================== 360 零冲突切换 ====================

    fun switchToOriginalCar360(context: Context): BdstarAvmBridge.SwitchToOemOutcome =
        avmSessionController.switchToOemAvm360(context)

    // ==================== 60fps 记录仪局域网秒看服务 ====================

    fun startOrGetDvrLanServer(context: Context): Result<String> = runCatching {
        synchronized(lock) {
            dvrServer?.let { existing ->
                if (existing.isAlive) {
                    val url = existing.galleryUrl()
                    refreshActive5GhzCredentialsLocked(context.applicationContext)
                    _uiState.value = _uiState.value.copy(dvrGalleryUrl = url)
                    return@runCatching url
                }
                runCatching { existing.stop() }
                dvrServer = null
            }
            val boundIp = LanApkPushServer.findPreferredLanIpv4()
                ?: throw IllegalStateException("未检测到车机 Wi-Fi / 5GHz 热点局域网 IPv4，请先开启无线 CarPlay 或热点")
            val root = detectPreferredDvrRoot(context.applicationContext)
            val server = DvrLanStreamServer(
                dvrRootDir = root,
                boundHost = boundIp,
                requestedPort = 0,
            )
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            dvrServer = server
            val url = server.galleryUrl()
            refreshActive5GhzCredentialsLocked(context.applicationContext)
            _uiState.value = _uiState.value.copy(
                dvrGalleryUrl = url,
                dvrRootSummary = "已挂载记录仪目录（${server.listSafeMediaFiles().size} 个媒体分段）",
            )
            url
        }
    }

    fun stopDvrLanServer() {
        synchronized(lock) {
            stopDvrLanServerLocked()
            refreshUiSnapshotLocked()
        }
    }

    private fun stopDvrLanServerLocked() {
        val old = dvrServer
        dvrServer = null
        runCatching { old?.stop() }
    }

    // ==================== 地库四向留证离线寻车服务 ====================

    fun generateAndStartParkingGuide(
        context: Context,
        garageLabel: String = "地下停车场",
        bayCode: String = "最近停入车位",
    ): Result<String> = runCatching {
        synchronized(lock) {
            stopParkingGuideServerLocked()
            val boundIp = LanApkPushServer.findPreferredLanIpv4()
                ?: throw IllegalStateException("未检测到车机 5GHz 热点或局域网 IPv4，请先保持无线 CarPlay 连接")
            val trail = parkingRecorder.snapshotPoints()
            val steps = parkingRecorder.buildWalkBackSteps()
            val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val photos = captureLatestDvrSnapshotsAsFourWay(detectPreferredDvrRoot(context.applicationContext))
            val collageBytes = ParkingGuideExporter.ParkingEvidenceCollageComposer.composeJpeg(
                garageLabel = garageLabel,
                bayCode = bayCode,
                parkedTimeText = timeText,
                trailPoints = trail,
                photos = photos,
            )
            val bundle = ParkingGuideExporter.ParkingGuideBundle(
                garageLabel = garageLabel,
                bayCode = bayCode,
                parkedTimeText = timeText,
                note = "共记录 ${trail.size} 个惯导轨迹点 · ${steps.size} 步倒放指引",
                trailPoints = trail,
                walkBackSteps = steps,
                collageJpegBytes = collageBytes,
            )
            val server = ParkingGuideExporter.ParkingGuideServer(
                bundle = bundle,
                boundHost = boundIp,
                requestedPort = 0,
            )
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            parkingServer = server
            val url = server.guideUrl()
            refreshActive5GhzCredentialsLocked(context.applicationContext)
            _uiState.value = _uiState.value.copy(
                parkingGuideUrl = url,
                parkingGuideStatus = "寻车向导已就绪（${steps.size} 步倒放 + 四向留证拼图）",
            )
            url
        }
    }

    fun stopParkingGuideServer() {
        synchronized(lock) {
            stopParkingGuideServerLocked()
            refreshUiSnapshotLocked()
        }
    }

    private fun stopParkingGuideServerLocked() {
        val old = parkingServer
        parkingServer = null
        runCatching { old?.stop() }
    }

    // ==================== 夜猫子真实油耗标定与保养账本 ====================

    fun calibrateRefuelLiters(addedLiters: Double): Result<String> = runCatching {
        synchronized(lock) {
            val engine = tripEngine ?: throw IllegalStateException("行程引擎未初始化")
            val odo = latestOdometerKm ?: 0.0
            val snap = engine.recordRefuelClickCalibration(
                actualAddedLiters = addedLiters,
                currentOdometerKm = odo,
            )
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = null)
            refreshUiSnapshotLocked()
            String.format(
                Locale.US,
                "已按 %.1fL 跳枪校准：系数 ×%.2f",
                addedLiters,
                snap.calibrationFactor,
            )
        }
    }

    fun recordMaintenanceCompleted(oilSpec: String = "0W-20 全合成机油"): Result<String> = runCatching {
        synchronized(lock) {
            val ledger = maintenanceLedger ?: throw IllegalStateException("保养账本未初始化")
            val odo = latestOdometerKm ?: 0.0
            ledger.recordServiceDone(
                odometerKm = odo,
                timestampMs = System.currentTimeMillis(),
                oilSpec = oilSpec,
                note = "车机内一键登记保养",
            )
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = null)
            refreshUiSnapshotLocked()
            String.format(Locale.US, "已登记 %.0f km 保养完成，开启新 10,000km 倒数", odo)
        }
    }

    // ==================== VHAL 只读事件订阅与实时分发 ====================

    private fun startVhalTelemetrySubscriptionsAsync(context: Context) {
        synchronized(lock) {
            if (vhalBus != null) return
        }
        Thread(
            {
                val bus = runCatching { VhalEventBus(context.applicationContext) }.getOrNull() ?: return@Thread
                val started = runCatching { bus.start() }.getOrDefault(false)
                if (!started) {
                    runCatching { bus.close() }
                    return@Thread
                }
                synchronized(lock) {
                    if (!initialized || VehiclePowerManager.currentState == VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN) {
                        runCatching { bus.close() }
                        return@Thread
                    }
                    vhalBus = bus
                    val continuousProps = setOf(
                        VHAL_VEHICLE_SPEED,
                        VHAL_ENGINE_RPM,
                        VHAL_ENGINE_OIL_TEMP,
                        VHAL_STEERING_ANGLE,
                    )
                    val watched = listOf(
                        VHAL_VEHICLE_SPEED,
                        VHAL_PERF_ODOMETER,
                        VHAL_ENGINE_RPM,
                        VHAL_ENGINE_OIL_TEMP,
                        VHAL_FUEL_LEVEL,
                        VHAL_FUEL_DOOR_OPEN,
                        VHAL_CURRENT_GEAR,
                        VHAL_STEERING_ANGLE,
                        VHAL_ABS_ACTIVE,
                        VHAL_TRACTION_ACTIVE,
                        VHAL_OUTSIDE_TEMP,
                        LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW,
                        LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL,
                        LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR,
                        LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL,
                        LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR,
                    )
                    watched.forEach { propId ->
                        val mode = if (propId in continuousProps) {
                            VhalDeadbandFilter.CHANGE_MODE_CONTINUOUS
                        } else {
                            VhalDeadbandFilter.CHANGE_MODE_ONCHANGE
                        }
                        vhalSubscriptions += bus.subscribe(propId, mode) { sample ->
                            onVhalSampleReceived(sample)
                        }
                    }
                }
            },
            "xingrui-cockpit-vhal",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun stopVhalTelemetrySubscriptionsLocked() {
        vhalSubscriptions.forEach { runCatching { it.close() } }
        vhalSubscriptions.clear()
        val old = vhalBus
        vhalBus = null
        runCatching { old?.close() }
    }

    private fun onVhalSampleReceived(sample: RawPropertySample) {
        val raw = sample.value ?: return
        val nowMs = System.currentTimeMillis()
        when (sample.key.propertyId) {
            VHAL_VEHICLE_SPEED -> {
                val rawFloat = (raw as? Number)?.toFloat() ?: return
                // Android VHAL PERF_VEHICLE_SPEED 标准单位为 m/s
                val speedMps = rawFloat.coerceAtLeast(0f)
                val speedKmh = speedMps * 3.6f
                val prevTs = prevSpeedSampleMs
                val decelG = if (prevTs > 0L && nowMs > prevTs && (nowMs - prevTs) <= 1_500L) {
                    val dtSec = (nowMs - prevTs) / 1000f
                    ((prevSpeedMpsForDecel - speedMps) / dtSec / 9.80665f).coerceAtLeast(0f)
                } else {
                    0f
                }
                prevSpeedMpsForDecel = speedMps
                prevSpeedSampleMs = nowMs
                latestSpeedKmh = speedKmh

                climateController?.onVehicleSpeedChanged(speedKmh)
                audioCoordinator?.onVehicleStateChanged(gear = latestGearCode, speedMps = speedMps)
                latestRadarSnapshot = latestRadarSnapshot.copy(speedKmh = speedKmh)

                if (latestGearCode != VehicleGear.PARK.rawCode) {
                    parkingRecorder.recordSample(
                        timestampMs = nowMs,
                        speedMps = speedMps.toDouble(),
                        steeringAngleDeg = latestSteeringDeg.toDouble(),
                    )
                    tripEngine?.onTelemetrySample(
                        NightOwlTripEngine.TelemetrySample(
                            timestampMs = nowMs,
                            speedKmh = speedKmh,
                            odometerKm = latestOdometerKm,
                            fuelLevelLiters = latestFuelLiters,
                        ),
                    )
                }
                if (decelG > 0.50f || latestAbsActive || latestTcsActive) {
                    incidentLocker?.onDynamicsSample(
                        AutoIncidentLocker.DrivingDynamicsSample(
                            timestampMs = nowMs,
                            decelerationG = decelG,
                            absActive = latestAbsActive,
                            tractionControlActive = latestTcsActive,
                        ),
                    )
                }
            }
            VHAL_CURRENT_GEAR -> {
                val gearCode = (raw as? Number)?.toInt() ?: return
                val prevGear = latestGearCode
                latestGearCode = gearCode
                val gear = VehicleGear.fromRawCode(gearCode)
                climateController?.onGearChanged(gear)
                audioCoordinator?.onVehicleStateChanged(gear = gearCode, speedMps = latestSpeedKmh / 3.6f)

                if (gear == VehicleGear.PARK && prevGear != VehicleGear.PARK.rawCode) {
                    synchronized(lock) {
                        val rec = tripEngine?.onParkOrStrSleep(nowMs)
                        refreshTripAndMaintenanceSummariesLocked(
                            settledOnBoot = null,
                            justFinishedTrip = rec,
                        )
                        evaluateGuardAndPublishLocked(nowMs)
                    }
                } else if (gear == VehicleGear.DRIVE && prevGear == VehicleGear.PARK.rawCode) {
                    parkingRecorder.reset()
                }
            }
            VHAL_PERF_ODOMETER -> {
                val odo = (raw as? Number)?.toDouble() ?: return
                if (odo > 0.0) {
                    latestOdometerKm = odo
                }
            }
            VHAL_ENGINE_RPM -> {
                latestEngineRpm = (raw as? Number)?.toInt()
            }
            VHAL_ENGINE_OIL_TEMP -> {
                val oil = (raw as? Number)?.toFloat() ?: return
                latestOilTempC = oil
                climateController?.onEngineOilTempUpdated(oil)
                pushClusterTelemetryQuietly()
            }
            VHAL_FUEL_LEVEL -> {
                val rawFuel = (raw as? Number)?.toDouble() ?: return
                // VHAL FUEL_LEVEL 标准为 mL，若 > 200 则按 mL 转 L
                latestFuelLiters = if (rawFuel > 200.0) rawFuel / 1000.0 else rawFuel
                pushClusterTelemetryQuietly()
            }
            VHAL_FUEL_DOOR_OPEN -> {
                latestFuelDoorOpen = (raw as? Boolean) ?: ((raw as? Number)?.toInt() == 1)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            VHAL_STEERING_ANGLE -> {
                val deg = (raw as? Number)?.toFloat() ?: return
                val prevTs = prevSteeringMs
                val rate = if (prevTs > 0L && nowMs > prevTs && (nowMs - prevTs) <= 1_000L) {
                    (deg - prevSteeringDeg) / ((nowMs - prevTs) / 1000f)
                } else {
                    0f
                }
                prevSteeringDeg = deg
                prevSteeringMs = nowMs
                latestSteeringDeg = deg
                latestRadarSnapshot = latestRadarSnapshot.copy(steeringAngleDeg = deg)
                if (kotlin.math.abs(rate) >= 240f) {
                    incidentLocker?.onDynamicsSample(
                        AutoIncidentLocker.DrivingDynamicsSample(
                            timestampMs = nowMs,
                            steeringRateDegPerSec = rate,
                        ),
                    )
                }
            }
            VHAL_ABS_ACTIVE -> {
                latestAbsActive = (raw as? Boolean) ?: ((raw as? Number)?.toInt() == 1)
                if (latestAbsActive) {
                    incidentLocker?.onDynamicsSample(
                        AutoIncidentLocker.DrivingDynamicsSample(timestampMs = nowMs, absActive = true),
                    )
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            VHAL_TRACTION_ACTIVE -> {
                latestTcsActive = (raw as? Boolean) ?: ((raw as? Number)?.toInt() == 1)
                if (latestTcsActive) {
                    incidentLocker?.onDynamicsSample(
                        AutoIncidentLocker.DrivingDynamicsSample(timestampMs = nowMs, tractionControlActive = true),
                    )
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW -> {
                latestBatteryRaw = (raw as? Number)?.toInt()
                pushClusterTelemetryQuietly()
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL -> {
                latestTireFlC = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR -> {
                latestTireFrC = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL -> {
                latestTireRlC = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR -> {
                latestTireRrC = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
        }
    }

    fun updateRadarDistances(snapshot: RadarDistanceSnapshot) {
        latestRadarSnapshot = snapshot
        val eval = CornerRadarEvaluator.evaluate(snapshot)
        if (eval.anyRedPulse) {
            voiceAlertPlayer?.play(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE)
        }
    }

    private fun pushClusterTelemetryQuietly() {
        val bridge = clusterBridge ?: return
        val fuelL = latestFuelLiters
        val fuelPct = fuelL?.let { ((it / NightOwlTripEngine.DEFAULT_TANK_CAPACITY_LITERS) * 100.0).toInt().coerceIn(0, 100) }
        val battV = latestBatteryRaw?.let { it / 10.0 }
        val modeLabel = climateController?.state?.value?.driveMode?.label ?: "舒适"
        runCatching {
            bridge.pushDigitalTelemetry(
                DimClusterBridge.ClusterDigitalTelemetry(
                    fuelRemainingLiters = fuelL,
                    fuelRemainingPercent = fuelPct,
                    engineOilTempC = latestOilTempC,
                    battery12vVolts = battV,
                    driveModeLabel = modeLabel,
                ),
            )
        }
    }

    private fun evaluateGuardAndPublishLocked(nowMs: Long) {
        val guard = vehicleGuard ?: return
        val cState = climateController?.state?.value
        val alerts = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = nowMs,
                tireTempFlC = latestTireFlC,
                tireTempFrC = latestTireFrC,
                tireTempRlC = latestTireRlC,
                tireTempRrC = latestTireRrC,
                engineOilTempC = latestOilTempC,
                engineRpm = latestEngineRpm,
                battery12vRaw = latestBatteryRaw,
                fuelDoorOpen = latestFuelDoorOpen,
                absActive = latestAbsActive,
                tractionControlActive = latestTcsActive,
                isGearPark = (latestGearCode == VehicleGear.PARK.rawCode),
                windowFlOpenPct = cState?.windowFlPercent ?: 0,
                windowFrOpenPct = cState?.windowFrPercent ?: 0,
                windowRlOpenPct = cState?.windowRlPercent ?: 0,
                windowRrOpenPct = cState?.windowRrPercent ?: 0,
                sunroofOpenPct = cState?.sunroofPercent ?: 0,
            ),
        )
        val top = alerts.firstOrNull()
        if (top?.kind == ActiveVehicleGuard.AlertKind.TIRE_OVERHEAT) {
            voiceAlertPlayer?.play(VoiceAlertPlayer.AlertType.TIRE_OVERHEAT)
        }
        if (top != null) {
            _uiState.value = _uiState.value.copy(activeAlert = top)
        }
    }

    // ==================== 辅助持久化与目录探测 ====================

    private fun refreshTripAndMaintenanceSummariesLocked(
        settledOnBoot: NightOwlTripEngine.NightOwlDailyReport?,
        justFinishedTrip: NightOwlTripEngine.SingleTripRecord? = null,
    ) {
        val engine = tripEngine
        val ledger = maintenanceLedger
        var ringText = _uiState.value.latestTripRingSummary
        if (justFinishedTrip != null && engine != null) {
            val card = engine.buildRingCard(justFinishedTrip)
            val l100 = card.litersPer100Km?.let { String.format(Locale.US, "%.1f L/100km", it) } ?: "短途怠速计入"
            ringText = String.format(
                Locale.US,
                "单次 %.1f km · %d 分钟（怠速 %d 分）· 耗油 %.2f L（%s）",
                card.distanceKm,
                card.totalMinutes,
                card.idleMinutes,
                card.fuelUsedLiters,
                l100,
            )
        }

        val latestReport = settledOnBoot ?: engine?.recentDailyReports()?.firstOrNull()
        val dailyText = if (latestReport != null) {
            val l100 = latestReport.avgLitersPer100Km?.let { String.format(Locale.US, "%.1f L/100km", it) } ?: "—"
            val nightTag = if (latestReport.crossedMidnight) " [跨 0 点不断篇]" else ""
            String.format(
                Locale.US,
                "%s%s：%d 趟共 %.1f km · 耗油 %.2f L（%s · ¥%.1f）",
                latestReport.drivingDayLabel,
                nightTag,
                latestReport.tripCount,
                latestReport.totalDistanceKm,
                latestReport.totalFuelUsedLiters,
                l100,
                latestReport.totalCostYuan,
            )
        } else {
            val openLabel = engine?.currentOpenDrivingDayLabel()
            if (openLabel != null) "驾驶日 $openLabel 累计中（停满 2h 下次通电自动封账）"
            else "跨 24 点 · 停满 2h 自动封账日报待生成"
        }

        val cal = engine?.currentCalibration()
        val calText = if (cal != null) {
            val lt = cal.longTermLitersPer100Km?.let { String.format(Locale.US, " · 长周期 %.1f L/100km", it) }.orEmpty()
            String.format(Locale.US, "自校准系数 ×%.2f（样本 %d 次%s）", cal.calibrationFactor, cal.calibrationSamplesCount, lt)
        } else {
            _uiState.value.fuelCalibrationSummary
        }

        val odo = latestOdometerKm ?: 0.0
        val maintText = ledger?.evaluate(odo, System.currentTimeMillis())?.summaryText
            ?: _uiState.value.maintenanceSummary

        _uiState.value = _uiState.value.copy(
            latestTripRingSummary = ringText,
            latestDailyReportSummary = dailyText,
            fuelCalibrationSummary = calText,
            maintenanceSummary = maintText,
            currentOdometerKm = odo,
        )
    }

    @Suppress("DEPRECATION")
    private fun refreshActive5GhzCredentialsLocked(context: Context) {
        val wm = context.getSystemService(WifiManager::class.java) ?: return
        val cfg = runCatching {
            val m = wm.javaClass.getMethod("getWifiApConfiguration")
            m.invoke(wm) as? android.net.wifi.WifiConfiguration
        }.getOrNull()
        val ssid = cfg?.SSID?.trim('"')?.takeIf { it.isNotBlank() }
        val pass = cfg?.preSharedKey?.trim('"')
        if (ssid != null) {
            _uiState.value = _uiState.value.copy(
                active5GhzWifiSsid = ssid,
                active5GhzWifiPassphrase = pass,
            )
        }
    }

    private fun refreshUiSnapshotLocked() {
        val dsp = boomEngine
        val cur = _uiState.value
        val lockedCount = runCatching {
            val root = appContext?.let { detectPreferredDvrRoot(it) }
            val dir = root?.let { File(it, AutoIncidentLocker.LOCKED_DIR_NAME) }
            dir?.listFiles()?.count { it.isDirectory || it.isFile } ?: 0
        }.getOrDefault(0)

        _uiState.value = cur.copy(
            boomConfig = dsp?.currentConfig ?: cur.boomConfig,
            boomNativeLoaded = dsp?.isUsingNative ?: false,
            boomNeonAccelerated = dsp?.isNeonAccelerated ?: false,
            reverseDuckEnabled = audioCoordinator?.reverseDuckEnabled ?: cur.reverseDuckEnabled,
            callFanReduceEnabled = audioCoordinator?.callFanReduceEnabled ?: cur.callFanReduceEnabled,
            dvrGalleryUrl = dvrServer?.takeIf { it.isAlive }?.galleryUrl(),
            parkingGuideUrl = parkingServer?.takeIf { it.isAlive }?.guideUrl(),
            lockedIncidentCount = lockedCount,
        )
    }

    private fun detectPreferredDvrRoot(context: Context): File {
        val candidates = mutableListOf<File>()
        VehicleProbeExporter.detectWritableUsbDir(context)?.let { usb ->
            candidates += File(usb, "DCIM")
            candidates += File(usb, "XingruiDVR")
        }
        @Suppress("DEPRECATION")
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        if (extRoot != null) {
            candidates += File(extRoot, "DCIM")
            candidates += File(extRoot, "DVR")
        }
        val existingWithMedia = candidates.firstOrNull { it.exists() && it.isDirectory && it.canRead() }
        if (existingWithMedia != null) return existingWithMedia
        return File(context.filesDir, "xingrui_dvr").apply { mkdirs() }
    }

    private fun captureLatestDvrSnapshotsAsFourWay(dvrRoot: File): ParkingGuideExporter.FourWayEvidencePhotos {
        val jpgs = runCatching {
            dvrRoot.walkTopDown()
                .maxDepth(3)
                .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase(Locale.US) == "jpg" && it.length() in 1_024..4_194_304 }
                .sortedByDescending { it.lastModified() }
                .take(4)
                .mapNotNull { f -> runCatching { f.readBytes() }.getOrNull() }
                .toList()
        }.getOrDefault(emptyList())
        return ParkingGuideExporter.FourWayEvidencePhotos(
            frontJpeg = jpgs.getOrNull(0),
            rearJpeg = jpgs.getOrNull(1),
            leftJpeg = jpgs.getOrNull(2),
            rightJpeg = jpgs.getOrNull(3),
        )
    }

    internal fun loadBoomConfig(context: Context): BoomDspConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val presetName = prefs.getString(KEY_BOOM_PRESET, BoomPreset.XINGRUI_BOOM.name)
        val preset = BoomPreset.entries.firstOrNull { it.name == presetName } ?: BoomPreset.XINGRUI_BOOM
        return BoomDspConfig(
            enabled = prefs.getBoolean(KEY_BOOM_ENABLED, true),
            preset = preset,
            gainLinear = prefs.getFloat(KEY_BOOM_GAIN, preset.defaultGainLinear),
            stereoWidth = prefs.getFloat(KEY_BOOM_WIDTH, preset.defaultStereoWidth),
            bassBoostDb = prefs.getFloat(KEY_BOOM_BASS, preset.defaultBassBoostDb),
        ).clamped()
    }

    internal fun saveBoomConfig(context: Context, cfg: BoomDspConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOOM_ENABLED, cfg.enabled)
            .putString(KEY_BOOM_PRESET, cfg.preset.name)
            .putFloat(KEY_BOOM_GAIN, cfg.gainLinear)
            .putFloat(KEY_BOOM_WIDTH, cfg.stereoWidth)
            .putFloat(KEY_BOOM_BASS, cfg.bassBoostDb)
            .apply()
    }
}
