package com.shilapi.xcertplay.xingrui.cockpit

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.shilapi.xcertplay.media.AudioDspHook
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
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
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import com.shilapi.xcertplay.xingrui.core.VehiclePowerManager
import com.shilapi.xcertplay.xingrui.probe.SignalBurstRecorder
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrLanStreamServer
import com.shilapi.xcertplay.xingrui.dvr.DvrStorageResolver
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.trip.ActiveVehicleGuard
import com.shilapi.xcertplay.xingrui.trip.MaintenanceLedger
import com.shilapi.xcertplay.xingrui.trip.NightOwlTripEngine
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.vhal.VhalEventBus
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import com.shilapi.xcertplay.xingrui.vision.BdstarAvmBridge
import com.shilapi.xcertplay.xingrui.vision.CornerRadarEvaluator
import com.shilapi.xcertplay.xingrui.vision.RadarDistanceSnapshot
import com.shilapi.xcertplay.xingrui.vision.SteeringSignal
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File
import java.lang.reflect.Proxy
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
    val hasActiveRadarAlert: Boolean = false,
    val isInReverseGear: Boolean = false,
    val latestTripRingSummary: String = "暂无行程记录",
    val latestDailyReportSummary: String = "待生成",
    val fuelCalibrationSummary: String = "默认 1.00",
    val maintenanceSummary: String = "剩余 10,000 km",
    val currentOdometerKm: Double = 0.0,
    val dvrGalleryUrl: String? = null,
    val dvrRootSummary: String = "待开启 60fps 局域网秒看通道",
    val lockedIncidentCount: Int = 0,
    val parkingGuideUrl: String? = null,
    val parkingGuideStatus: String = "挂 P 档或点击一键生成地库四向留证离线寻车码",
    val active5GhzWifiSsid: String? = null,
    val active5GhzWifiPassphrase: String? = null,
    val liveSignals: LiveVehicleSignalsSnapshot = LiveVehicleSignalsSnapshot(),
    val isEmulatorDemo: Boolean = false,
    val isMediaAudioPlaying: Boolean = false,
    val isNightEnvironment: Boolean = false,
    val ambientLux: Float? = null,
    val doorSignalObserved: Boolean = false,
    val anyDoorOrTrunkOpen: Boolean = false,
    val latestTripAvgFuelL100: Float? = null,
    val todayAvgFuelL100: Float? = null,
    val longTermAvgFuelL100: Float? = null,
    val recentSegmentFuelBarsL100: List<Float> = emptyList(),
)

/**
 * 星瑞 CarPlay v0.2.0 进程级座舱总装配协调器：
 * 将原生 ARM64 NEON Boom DSP、双通道舒适车控、夜猫子真实油耗日报与保养账本、主动护车灵动岛、
 * 60fps 记录仪局域网秒看与自动锁存、地库四向留证离线寻车、液晶仪表桥、360 零冲突切换与四角雷达
 * 统一挂载至两态零耗电电源总闸（VehiclePowerManager）与一键归还原车协调器（CarReturnCoordinator）。
 */
object XingruiCockpitCoordinator {
    private const val PREFS_NAME = "xingrui_cockpit_v02_prefs"

    private const val KEY_BOOM_ENABLED = "boom_enabled"
    private const val KEY_BOOM_PRESET = "boom_preset"
    private const val KEY_BOOM_GAIN = "boom_gain"
    private const val KEY_BOOM_WIDTH = "boom_width"
    private const val KEY_BOOM_BASS = "boom_bass"
    private const val KEY_REVERSE_DUCK = "reverse_duck_enabled"
    private const val KEY_CALL_FAN_REDUCE = "call_fan_reduce_enabled"

    // VHAL 属性常量（严格对齐 Android VehiclePropertyIds 与 SignalRegistry 实车真源）
    private const val VHAL_VEHICLE_SPEED = 0x11600207
    private const val VHAL_PERF_ODOMETER = 0x11600204
    private const val VHAL_PERF_STEERING_ANGLE = 0x11600209
    private const val VHAL_ENGINE_RPM = 0x11600305
    private const val VHAL_ENGINE_OIL_TEMP = 0x11600304
    private const val VHAL_FUEL_LEVEL = 0x11600307
    private const val VHAL_FUEL_DOOR_OPEN = 0x11200308
    private const val VHAL_CURRENT_GEAR = 0x11400401
    private const val VHAL_ABS_ACTIVE = 0x1120040A
    private const val VHAL_TRACTION_ACTIVE = 0x1120040B
    private const val VHAL_OUTSIDE_TEMP = 0x11600703
    private const val VHAL_WINDSHIELD_WIPERS_STATE = 0x11400E07
    private const val VHAL_DOOR_POS = 0x16400B00
    private const val VHAL_WINDOW_POS = 0x13400BC0

    // E02 AdaptAPI Sensor & Function IDs
    private const val ADAPT_SENSOR_CABIN_TEMP = 1051648
    private const val ADAPT_SENSOR_RAIN = 1052160
    private const val ADAPT_FUNC_WINDOW_POS = 322964416
    private const val ADAPT_FUNC_DOOR_STATE = 588267520
    private const val ADAPT_FUNC_DIPPED_BEAM = 554832896 // 0x21121400 近光灯 (003355 SUPPORTED)
    internal const val ADAPT_FUNC_FRONT_WIPER = 553713920 // e02-database-catalog #30 前雨刮器挡位
    internal const val ADAPT_WIPER_OFF = 0
    internal const val ADAPT_WIPER_AUTO = 553713921 // 自动(AUTO)待机：严禁误判为下雨关窗
    internal const val ADAPT_WIPER_LOW = 553713922
    internal const val ADAPT_WIPER_HIGH = 553713923
    internal const val ADAPT_WIPER_FAST = 553713924

    // Android VHAL WINDSHIELD_WIPERS_STATE (0x11400E07) 标准主动连续刮刷白名单（排除 0=OFF 与 1=MIST 点动喷水）
    internal const val VHAL_WIPER_LOW_OR_INTERMITTENT = 2
    internal const val VHAL_WIPER_HIGH = 3
    internal const val VHAL_WIPER_FAST = 4

    internal val DEMO_SEGMENT_FUEL_BARS = listOf(7.6f, 7.1f, 6.9f, 7.4f, 6.5f, 6.8f, 6.4f)

    private val lock = Any()
    private val mainHandler: Handler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Handler(Looper.getMainLooper())
    }

    private var appContext: Context? = null
    private var initialized = false
    @Volatile private var strSleeping = false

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
    private var adaptTelemetryCloseable: Closeable? = null
    private var lightSensorCloseable: Closeable? = null
    @Volatile private var dippedBeamOn: Boolean? = null
    @Volatile private var latestAmbientLux: Float? = null
    @Volatile private var dayNightEvaluated: Boolean = false
    private val liveSignalsLock = Any()
    @Volatile private var liveSignalsAccum = LiveVehicleSignalsSnapshot()
    @Volatile private var doorSignalObservedFlag: Boolean = false
    @Volatile private var latestSettledTripAvgL100: Float? = null
    @Volatile private var cachedDvrResolution: DvrStorageResolver.Resolution? = null
    @Volatile private var cachedLockedIncidentCount: Int = 0

    // 通话流无轮询自动超时检测（收到 CarPlay telephony 帧时激活，停止 2.5s 自动恢复空调原风量）
    @Volatile private var telephonyStreamActive = false
    private val endTelephonyCallRunnable = Runnable {
        if (telephonyStreamActive) {
            telephonyStreamActive = false
            notifyCallActiveChanged(false)
        }
    }

    // 媒体流零分配播放态跟踪（供频谱组件仅在真实放歌时按低帧率运行，静止/暂停期 0 动画帧、0 GPU 唤醒）
    @Volatile private var mediaAudioActive = false
    @Volatile private var lastMediaKeepAliveScheduledMs = 0L
    private val endMediaAudioRunnable = Runnable {
        if (mediaAudioActive) {
            mediaAudioActive = false
            synchronized(lock) {
                if (_uiState.value.isMediaAudioPlaying) {
                    _uiState.value = _uiState.value.copy(isMediaAudioPlaying = false)
                }
            }
        }
    }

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
    @Volatile private var driverDoorOpen: Boolean = false
    @Volatile private var passengerDoorOpen: Boolean = false
    @Volatile private var rearLeftDoorOpen: Boolean = false
    @Volatile private var rearRightDoorOpen: Boolean = false
    @Volatile private var trunkOpen: Boolean = false

    @Volatile
    var latestRadarSnapshot: RadarDistanceSnapshot = RadarDistanceSnapshot()
        private set

    @Volatile
    var latestSteeringSignal: SteeringSignal = SteeringSignal(angleDeg = 0f, timestampMs = 0L)
        private set

    private val steeringComposeState = androidx.compose.runtime.mutableStateOf(
        SteeringSignal(angleDeg = 0f, timestampMs = 0L),
    )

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
            strSleeping = false
            appContext = ctx

            val savedBoom = loadBoomConfig(ctx)
            val dsp = BoomDspEngine(initialConfig = savedBoom, autoAttachHook = false)
            boomEngine = dsp
            installCompositeAudioHook(dsp)

            val alertPlayer = VoiceAlertPlayer.create(ctx)
            voiceAlertPlayer = alertPlayer
            Thread({ runCatching { alertPlayer.preloadAll() } }, "xingrui-alert-preload").apply {
                isDaemon = true
                start()
            }

            val climate = XingruiClimateController(ctx)
            climateController = climate
            Thread(
                {
                    val connected = runCatching { climate.start() }.getOrDefault(false)
                    if (connected && !strSleeping) {
                        runCatching { climate.onVehicleIgnitionOn() }
                    }
                },
                "xingrui-climate-connect",
            ).apply {
                isDaemon = true
                start()
            }

            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val volBackend = am?.let { CarAudioCoordinator.AndroidAudioManagerVolumeBackend(it) }
            val fanBackend = object : CarAudioCoordinator.HvacFanControlBackend {
                override fun getFanSpeed(): Int = climate.state.value.fanSpeed
                override fun setFanSpeed(level: Int): Boolean =
                    climate.setFanSpeed(level, urgentReset = false).isApplied
                override fun setFanSpeed(level: Int, urgentReset: Boolean): Boolean =
                    climate.setFanSpeed(level, urgentReset = urgentReset).isApplied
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

            // 异步探测记录仪全卷目录并初始化自动锁存（彻底移出主线程同步锁，避免冷启动卡 FAT32 U 盘 I/O）
            refreshDvrStorageAsync(ctx)

            val dim = DimClusterBridge(ctx).also { it.bindReturnHook() }
            clusterBridge = dim

            VehiclePowerManager.ensureRegistered(ctx)
            VehiclePowerManager.addListener(powerListener)
            CarReturnCoordinator.registerHook("xingrui-cockpit-v02", order = 15) {
                releaseAllForRestoreExit()
            }

            startVhalTelemetrySubscriptionsAsync(ctx)
            startAdaptTelemetryListenersAsync(ctx)
            startLightSensorListenerLocked(ctx)

            refreshActive5GhzCredentialsLocked(ctx)
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = powerOnRes?.settledDailyReport)
            refreshUiSnapshotLocked()
        }
    }

    /**
     * 在 AudioDspHook 入口无分配拦截 "telephony" 流以自动触发通话降风噪，并将其余立体声交给 BoomDspEngine。
     */
    private fun installCompositeAudioHook(dsp: BoomDspEngine) {
        AudioDspHook.register { data, offset, byteCount, sampleRate, channels, audioType ->
            if (audioType.equals("telephony", ignoreCase = true)) {
                if (!telephonyStreamActive) {
                    telephonyStreamActive = true
                    notifyCallActiveChanged(true)
                }
                mainHandler.removeCallbacks(endTelephonyCallRunnable)
                mainHandler.postDelayed(endTelephonyCallRunnable, 2_500L)
                return@register
            }
            if (BoomDspEngine.shouldProcessStream(audioType, channels)) {
                if (byteCount > 0 && !strSleeping) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (!mediaAudioActive || now - lastMediaKeepAliveScheduledMs >= 400L) {
                        lastMediaKeepAliveScheduledMs = now
                        val becameActive = !mediaAudioActive
                        mediaAudioActive = true
                        mainHandler.removeCallbacks(endMediaAudioRunnable)
                        mainHandler.postDelayed(endMediaAudioRunnable, 1_500L)
                        if (becameActive) {
                            mainHandler.post(publishMediaPlayingRunnable)
                        }
                    }
                }
                dsp.processPcm16StereoInPlace(data, offset, byteCount, sampleRate, audioType)
            }
        }
    }

    private val publishMediaPlayingRunnable = Runnable {
        synchronized(lock) {
            if (mediaAudioActive && !_uiState.value.isMediaAudioPlaying) {
                _uiState.value = _uiState.value.copy(isMediaAudioPlaying = true)
            }
        }
    }

    private val powerListener = object : VehiclePowerManager.Listener {
        override fun onEnterPoweredBackground(reason: String) {
            runCatching { SignalBurstRecorder.cancelActiveCapture() }
            runCatching { avmSessionController.releaseHandleSynchronously() }
        }

        override fun onExitPoweredBackground(reason: String) {
            val ctx = appContext ?: return
            synchronized(lock) {
                refreshActive5GhzCredentialsLocked(ctx)
                refreshUiSnapshotLocked()
            }
            refreshDvrStorageAsync(ctx)
        }

        override fun onEnterStrSleep(reason: String) {
            performStrSleepShutdown()
        }

        override fun onExitStrWake(reason: String) {
            val ctx = appContext ?: return
            synchronized(lock) {
                strSleeping = false
                val settled = runCatching { tripEngine?.onPowerOn(System.currentTimeMillis())?.settledDailyReport }.getOrNull()
                startVhalTelemetrySubscriptionsAsync(ctx)
                startAdaptTelemetryListenersAsync(ctx)
                startLightSensorListenerLocked(ctx)
                Thread(
                    {
                        val ok = runCatching { climateController?.start() == true }.getOrDefault(false)
                        if (ok && !strSleeping) {
                            runCatching { climateController?.onVehicleIgnitionOn() }
                        }
                    },
                    "xingrui-climate-reconnect",
                ).apply {
                    isDaemon = true
                    start()
                }
                refreshTripAndMaintenanceSummariesLocked(settledOnBoot = settled)
                refreshUiSnapshotLocked()
            }
        }
    }

    /** 前台轻量步进（仅在 Activity RESUMED 期每 2 秒调用一次，退后台/熄火 0 唤醒）。 */
    fun tickForeground() {
        val climate = synchronized(lock) {
            if (strSleeping) null else climateController
        } ?: return
        runCatching { climate.tick() }
    }

    /**
     * STRMODE 熄火断电 <=100ms 幂等安全收口：
     * 雾灯/后视镜加热复位、老家内循环落锁、音量与空调风量 urgentReset 还原、行程原子落盘、局域网服务全关。
     */
    fun performStrSleepShutdown() {
        synchronized(lock) {
            if (strSleeping) return
            strSleeping = true
            mainHandler.removeCallbacks(endTelephonyCallRunnable)
            mainHandler.removeCallbacks(endMediaAudioRunnable)
            mainHandler.removeCallbacks(publishMediaPlayingRunnable)
            telephonyStreamActive = false
            mediaAudioActive = false
            if (_uiState.value.isMediaAudioPlaying) {
                _uiState.value = _uiState.value.copy(isMediaAudioPlaying = false)
            }
            runCatching { SignalBurstRecorder.cancelActiveCapture() }
            runCatching { avmSessionController.releaseHandleSynchronously() }
            runCatching { stopDvrLanServerLocked() }
            runCatching { stopParkingGuideServerLocked() }
            runCatching { audioCoordinator?.restoreAllSnapshotsForShutdown() }
            runCatching { climateController?.onStrSleepShutdown() }
            runCatching { tripEngine?.onParkOrStrSleep(System.currentTimeMillis()) }
            runCatching { clusterBridge?.releaseAndRestoreOriginalCluster() }
            stopVhalTelemetrySubscriptionsLocked()
            stopAdaptTelemetryListenersLocked()
            stopLightSensorListenerLocked()
            refreshTripAndMaintenanceSummariesLocked(settledOnBoot = null)
            refreshUiSnapshotLocked()
        }
    }

    private fun releaseAllForRestoreExit() {
        synchronized(lock) {
            performStrSleepShutdown()
            AudioDspHook.register(null)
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
            strSleeping = false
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

    /** 唯一权威通话降风噪入口（严格受 audioCoordinator.callFanReduceEnabled 开关控制，不走双路径）。 */
    fun notifyCallActiveChanged(inCall: Boolean) {
        synchronized(lock) {
            runCatching { audioCoordinator?.onCallStateChanged(inCall) }
        }
    }

    fun pushClusterNavigationTurn(turn: DimClusterBridge.ClusterNavTurn) {
        runCatching { clusterBridge?.pushNavigationTurn(turn) }
    }

    fun dismissActiveAlert() {
        synchronized(lock) {
            if (_uiState.value.activeAlert?.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW) {
                vehicleGuard?.suppressCurrentLeakAlert()
            }
            _uiState.value = _uiState.value.copy(activeAlert = null)
        }
    }

    fun closeAllWindowsFromAlert() {
        synchronized(lock) {
            vehicleGuard?.suppressCurrentLeakAlert()
            runCatching { climateController?.closeAllWindows() }
            _uiState.value = _uiState.value.copy(activeAlert = null)
        }
    }

    // ==================== 360 零冲突切换 ====================

    fun switchToOriginalCar360(context: Context): BdstarAvmBridge.SwitchToOemOutcome =
        avmSessionController.switchToOemAvm360(context)

    // ==================== 60fps 记录仪局域网秒看服务 ====================

    fun startOrGetDvrLanServer(context: Context): Result<String> = runCatching {
        val appCtx = context.applicationContext
        val resolved = DvrStorageResolver.resolveAsyncSafe(appCtx)
        cachedDvrResolution = resolved
        cachedLockedIncidentCount = resolved.lockedIncidentCount
        val root = resolved.preferredRoot
        var lockerToIndex: AutoIncidentLocker? = null
        val url = synchronized(lock) {
            dvrServer?.let { existing ->
                runCatching { existing.stop() }
                dvrServer = null
            }
            val boundIp = LanApkPushServer.findPreferredLanIpv4()
                ?: throw IllegalStateException("未检测到车机 Wi-Fi / 5GHz 热点局域网 IPv4，请先开启无线 CarPlay 或热点")
            ensureIncidentLockerForRootLocked(root)
            lockerToIndex = incidentLocker
            val server = DvrLanStreamServer(
                dvrRootDir = root,
                boundHost = boundIp,
                requestedPort = 0,
                emptyDiagnosticHint = resolved.emptyPageHint,
            )
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            dvrServer = server
            val galleryUrl = server.galleryUrl()
            refreshActive5GhzCredentialsLocked(appCtx)
            _uiState.value = _uiState.value.copy(
                dvrGalleryUrl = galleryUrl,
                dvrRootSummary = resolved.summaryForUi,
                lockedIncidentCount = resolved.lockedIncidentCount,
            )
            galleryUrl
        }
        // 严格置于全局 lock 之外执行分段索引遍历，杜绝慢速 FAT32 U 盘阻塞 VHAL 回调与 STRMODE <=100ms 断电红线
        val locker = lockerToIndex
        if (!strSleeping && locker != null && resolved.videoCount > 0) {
            indexRecentDvrSegmentsQuietly(root, locker)
        }
        url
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
            val dvrDir = cachedDvrResolution?.preferredRoot
                ?: DvrStorageResolver.resolveAsyncSafe(context.applicationContext).also {
                    cachedDvrResolution = it
                    cachedLockedIncidentCount = it.lockedIncidentCount
                }.preferredRoot
            val photos = captureLatestDvrSnapshotsAsFourWay(dvrDir)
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

    // ==================== VHAL & AdaptAPI 只读事件订阅与实时分发 ====================

    private fun startVhalTelemetrySubscriptionsAsync(context: Context) {
        synchronized(lock) {
            if (vhalBus != null) return
        }
        Thread(
            {
                val appCtx = context.applicationContext
                val backend = runCatching { AndroidCarPropertyBackend(appCtx) }.getOrNull() ?: return@Thread
                val bus = runCatching { VhalEventBus(backend) }.getOrNull() ?: run {
                    runCatching { backend.close() }
                    return@Thread
                }
                val started = runCatching { bus.start() }.getOrDefault(false)
                if (!started) {
                    runCatching { bus.close() }
                    return@Thread
                }
                // 等待 CarService Binder 异步握手完成（上限 1.2s），随后同时完成事件订阅与首帧主动拉取
                val deadline = System.currentTimeMillis() + 1_200L
                while (!strSleeping && !backend.isConnected && System.currentTimeMillis() < deadline) {
                    runCatching { Thread.sleep(50L) }
                }
                synchronized(lock) {
                    if (!initialized || strSleeping || VehiclePowerManager.currentState == VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN) {
                        runCatching { bus.close() }
                        return@Thread
                    }
                    vhalBus = bus
                    // 仅对真实高频运动信号启用 CONTINUOUS（移除假桩 0x11600304 避免无效唤醒）
                    val continuousProps = setOf(
                        VHAL_VEHICLE_SPEED,
                        VHAL_ENGINE_RPM,
                        VHAL_PERF_STEERING_ANGLE,
                    )
                    val watched = listOf(
                        VHAL_VEHICLE_SPEED,
                        VHAL_PERF_ODOMETER,
                        VHAL_PERF_STEERING_ANGLE,
                        VHAL_ENGINE_RPM,
                        LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR,
                        LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR,
                        VHAL_ENGINE_OIL_TEMP,
                        VHAL_FUEL_LEVEL,
                        VHAL_FUEL_DOOR_OPEN,
                        VHAL_CURRENT_GEAR,
                        VHAL_ABS_ACTIVE,
                        VHAL_TRACTION_ACTIVE,
                        VHAL_OUTSIDE_TEMP,
                        VHAL_WINDSHIELD_WIPERS_STATE,
                        VHAL_DOOR_POS,
                        VHAL_WINDOW_POS,
                        LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE,
                        LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW,
                        LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE,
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
                // 主动首读核心车况初值（解决 ONCHANGE 属性上车未再次跳变时小组件一直显示 — 的问题）
                if (backend.isConnected && !strSleeping) {
                    val initialKeys = listOf(
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_FL),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_FR),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_RL),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_RR),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE, 0),
                        PropertyKey(VHAL_CURRENT_GEAR, 0),
                        PropertyKey(VHAL_PERF_ODOMETER, 0),
                    )
                    for (key in initialKeys) {
                        if (strSleeping) break
                        val snap = runCatching { backend.readRaw(key) }.getOrNull() ?: continue
                        onVhalSampleReceived(snap)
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

    /**
     * 反射订阅亿咖通 E02 AdaptAPI ISensor（舱温 1051648、光学雨量 1052160）与
     * ICarFunction（副驾重力 759237888/356518832、四窗开度 322964416、四门状态 588267520）：
     * 零轮询，非车机环境自动静默跳过。
     */
    private fun startAdaptTelemetryListenersAsync(context: Context) {
        synchronized(lock) {
            if (adaptTelemetryCloseable != null) return
        }
        Thread(
            {
                runCatching {
                    val appCtx = context.applicationContext
                    val carCls = runCatching { Class.forName(ObfuscatedVault.ecarxCarClass) }.getOrNull()
                    val car = carCls?.getMethod("create", Context::class.java)?.invoke(null, appCtx)
                    if (car != null) {
                        val connectedLatch = java.util.concurrent.CountDownLatch(1)
                        runCatching {
                            val watcherIface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
                            val watcherProxy = Proxy.newProxyInstance(
                                watcherIface.classLoader,
                                arrayOf(watcherIface),
                            ) { inst, method, args ->
                                when (method.name) {
                                    "equals" -> inst === args?.firstOrNull()
                                    "hashCode" -> System.identityHashCode(inst)
                                    "toString" -> "XingruiCockpitAdaptConnectWatcher"
                                    "onConnected" -> {
                                        connectedLatch.countDown()
                                        Unit
                                    }
                                    else -> Unit
                                }
                            }
                            car.javaClass.getMethod("registerConnectWatcher", watcherIface)
                                .invoke(car, watcherProxy)
                        }
                        runCatching { car.javaClass.getMethod("connect").invoke(car) }
                        runCatching { connectedLatch.await(1_500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    }

                    val sensorObj = runCatching {
                        car?.javaClass?.methods?.firstOrNull {
                            it.name == "getSensorManager" && it.parameterCount == 0
                        }?.invoke(car)
                    }.getOrNull() ?: runCatching {
                        val csCls = Class.forName(ObfuscatedVault.ecarxCarSensorClass)
                        csCls.getMethod("create", Context::class.java).invoke(null, appCtx)
                    }.getOrNull()

                    val carFuncObj = runCatching {
                        car?.javaClass?.methods?.firstOrNull {
                            (it.name == "getICarFunction" || it.name == "getCarFunction") && it.parameterCount == 0
                        }?.invoke(car)
                    }.getOrNull()

                    val cleanups = mutableListOf<() -> Unit>()
                    if (car != null) {
                        cleanups += {
                            runCatching { car.javaClass.getMethod("disconnect").invoke(car) }
                        }
                    }

                    // 1) ISensor 初始读取 + 回调注册（舱温 1051648 & 雨量 1052160）
                    if (sensorObj != null) {
                        readAdaptSensorFloat(sensorObj, ADAPT_SENSOR_CABIN_TEMP)?.let { tempC ->
                            if (tempC in -30f..75f) climateController?.onCabinTempUpdated(tempC)
                        }
                        readAdaptSensorInt(sensorObj, ADAPT_SENSOR_RAIN)?.let { rain ->
                            climateController?.onRainLevelChanged(rain)
                        }
                        val listenerCls = runCatching {
                            Class.forName(ObfuscatedVault.ecarxSensorListenerClass)
                        }.getOrNull()
                        if (listenerCls != null) {
                            val proxy = Proxy.newProxyInstance(listenerCls.classLoader, arrayOf(listenerCls)) { inst, method, args ->
                                when (method.name) {
                                    "equals" -> inst === args?.firstOrNull()
                                    "hashCode" -> System.identityHashCode(inst)
                                    "toString" -> "XingruiAdaptSensorListener"
                                    "onSensorValueChanged" -> {
                                        val sensorId = (args?.getOrNull(0) as? Number)?.toInt()
                                        val v = (args?.getOrNull(1) as? Number)?.toFloat()
                                        if (sensorId == ADAPT_SENSOR_CABIN_TEMP && v != null && v in -30f..75f) {
                                            climateController?.onCabinTempUpdated(v)
                                        } else if (sensorId == ADAPT_SENSOR_RAIN && v != null) {
                                            climateController?.onRainLevelChanged(v.toInt())
                                        }
                                        Unit
                                    }
                                    "onSensorEventChanged" -> {
                                        val sensorId = (args?.getOrNull(0) as? Number)?.toInt()
                                        val v = (args?.getOrNull(1) as? Number)?.toInt()
                                        if (sensorId == ADAPT_SENSOR_RAIN && v != null) {
                                            climateController?.onRainLevelChanged(v)
                                        }
                                        Unit
                                    }
                                    else -> Unit
                                }
                            }
                            val regMethod = sensorObj.javaClass.methods.firstOrNull {
                                it.name == "registerListener" && it.parameterCount == 2
                            }
                            if (regMethod != null) {
                                runCatching { regMethod.invoke(sensorObj, proxy, ADAPT_SENSOR_CABIN_TEMP) }
                                runCatching { regMethod.invoke(sensorObj, proxy, ADAPT_SENSOR_RAIN) }
                                cleanups += {
                                    sensorObj.javaClass.methods.firstOrNull {
                                        it.name == "unregisterListener" && it.parameterCount == 1
                                    }?.let { unreg -> runCatching { unreg.invoke(sensorObj, proxy) } }
                                }
                            }
                        }
                    }

                    // 2) ICarFunction 初始读取 + 回调注册（副驾重力、四窗开度、四门开闭）
                    if (carFuncObj != null) {
                        syncInitialAdaptCarFunctions(carFuncObj)
                        val watcherCls = runCatching {
                            Class.forName(ObfuscatedVault.ecarxFuncWatcherClass)
                        }.getOrNull()
                        if (watcherCls != null) {
                            val watcher = Proxy.newProxyInstance(watcherCls.classLoader, arrayOf(watcherCls)) { inst, method, args ->
                                when (method.name) {
                                    "equals" -> inst === args?.firstOrNull()
                                    "hashCode" -> System.identityHashCode(inst)
                                    "toString" -> "XingruiAdaptFuncWatcher"
                                    "onFunctionValueChanged" -> {
                                        val funcId = (args?.getOrNull(0) as? Number)?.toInt()
                                        val zone = (args?.getOrNull(1) as? Number)?.toInt() ?: 0
                                        val value = (args?.getOrNull(2) as? Number)?.toInt()
                                        if (funcId != null && value != null) {
                                            handleAdaptFunctionChanged(funcId, zone, value)
                                        }
                                        Unit
                                    }
                                    else -> Unit
                                }
                            }
                            val reg = carFuncObj.javaClass.methods.firstOrNull {
                                it.name == "registerFunctionValueWatcher" && it.parameterCount == 2
                            }
                            if (reg != null) {
                                val ids = intArrayOf(
                                    XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PASSENGER,
                                    XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PRIMARY,
                                    ADAPT_FUNC_WINDOW_POS,
                                    ADAPT_FUNC_DOOR_STATE,
                                    ADAPT_FUNC_DIPPED_BEAM,
                                    ADAPT_FUNC_FRONT_WIPER,
                                )
                                ids.forEach { fid ->
                                    runCatching {
                                        if (reg.parameterTypes[0] == Int::class.javaPrimitiveType) {
                                            reg.invoke(carFuncObj, fid, watcher)
                                        } else {
                                            reg.invoke(carFuncObj, watcher, fid)
                                        }
                                    }
                                }
                                cleanups += {
                                    carFuncObj.javaClass.methods.firstOrNull {
                                        it.name == "unregisterFunctionValueWatcher" && it.parameterCount == 1
                                    }?.let { unreg -> runCatching { unreg.invoke(carFuncObj, watcher) } }
                                }
                            }
                        }
                    }

                    synchronized(lock) {
                        if (!initialized || strSleeping) {
                            cleanups.forEach { runCatching { it() } }
                        } else {
                            adaptTelemetryCloseable = Closeable { cleanups.forEach { runCatching { it() } } }
                        }
                    }
                }
            },
            "xingrui-cockpit-adapt",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun stopAdaptTelemetryListenersLocked() {
        val old = adaptTelemetryCloseable
        adaptTelemetryCloseable = null
        runCatching { old?.close() }
    }

    private fun startLightSensorListenerLocked(context: Context) {
        if (lightSensorCloseable != null) return
        runCatching {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    val lux = event?.values?.firstOrNull() ?: return
                    if (!shouldAcceptAmbientLuxUpdate(latestAmbientLux, lux)) return
                    latestAmbientLux = lux
                    synchronized(lock) { evaluateDayNightAndBrightnessLocked() }
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            if (sm.registerListener(listener, light, SensorManager.SENSOR_DELAY_NORMAL)) {
                lightSensorCloseable = Closeable { runCatching { sm.unregisterListener(listener) } }
            }
        }
        evaluateDayNightAndBrightnessLocked()
    }

    private fun stopLightSensorListenerLocked() {
        val old = lightSensorCloseable
        lightSensorCloseable = null
        runCatching { old?.close() }
    }

    private fun evaluateDayNightAndBrightnessLocked() {
        val beam = dippedBeamOn
        val lux = latestAmbientLux
        val curNight = _uiState.value.isNightEnvironment
        // 三级日夜融合：1) 近光灯 554832896 主判据；2) TYPE_LIGHT 迟滞 (<25 lux 夜 / >110 lux 昼)；3) 本地时钟 18:30..06:30 兜底
        val resolvedNight = when {
            beam == true -> true
            lux != null -> when {
                lux < 25f -> true
                lux > 110f -> false
                else -> curNight
            }
            beam == false -> false
            else -> {
                val cal = java.util.Calendar.getInstance()
                val mins = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
                mins >= (18 * 60 + 30) || mins < (6 * 60 + 30)
            }
        }
        val suggestedBrightness = when {
            lux != null -> when {
                lux < 15f -> 28
                lux < 80f -> 45
                lux < 400f -> 68
                lux < 1500f -> 82
                else -> 94
            }
            resolvedNight -> 36
            else -> 80
        }
        dayNightEvaluated = true
        climateController?.onAmbientNightEnvironmentChanged(resolvedNight, suggestedBrightness)
        _uiState.value = _uiState.value.copy(
            isNightEnvironment = resolvedNight,
            ambientLux = lux,
        )
    }

    /**
     * 供 AppearanceMode.SYSTEM（「自动切换」）解析当前是否应使用深色外观：
     * 车机 Flyme Auto 的 Android Configuration.uiMode 常驻深色，若用 systemUiNight || isNightEnvironment 会导致白天永不切浅色；
     * 因此一旦完成三级环境日夜融合评估，直接以 isNightEnvironment 为唯一日夜真源。
     */
    fun resolveAutomaticNightMode(systemUiNight: Boolean): Boolean =
        if (dayNightEvaluated) _uiState.value.isNightEnvironment else systemUiNight

    internal fun shouldAcceptAmbientLuxUpdate(prevLux: Float?, newLux: Float): Boolean {
        if (newLux.isNaN() || newLux < 0f) return false
        if (prevLux == null) return true
        val crossedBoundary =
            (prevLux >= 15f && newLux < 15f) || (prevLux < 15f && newLux >= 15f) ||
                (prevLux >= 25f && newLux < 25f) || (prevLux < 25f && newLux >= 25f) ||
                (prevLux >= 80f && newLux < 80f) || (prevLux < 80f && newLux >= 80f) ||
                (prevLux <= 110f && newLux > 110f) || (prevLux > 110f && newLux <= 110f) ||
                (prevLux >= 400f && newLux < 400f) || (prevLux < 400f && newLux >= 400f) ||
                (prevLux >= 1500f && newLux < 1500f) || (prevLux < 1500f && newLux >= 1500f)
        if (crossedBoundary) return true
        val minDelta = maxOf(2.5f, prevLux * 0.12f)
        return kotlin.math.abs(newLux - prevLux) >= minDelta
    }

    /**
     * E02 前雨刮器挡位（553713920）严格白名单映射：
     * 0=关, 553713921=AUTO 待机（晴天拨杆常驻此挡，严禁触发关窗/加热！）, 553713922=低速, 553713923=高速, 553713924=快速。
     */
    internal fun mapAdaptFrontWiperToRainLevel(rawValue: Int): Int = when (rawValue) {
        ADAPT_WIPER_LOW -> 1
        ADAPT_WIPER_HIGH, ADAPT_WIPER_FAST -> 2
        else -> 0
    }

    /**
     * 标准 VHAL WINDSHIELD_WIPERS_STATE (0x11400E07) 严格白名单映射：
     * 排除 0=OFF、1=MIST（点动单次喷水擦窗）以及任何未知高位枚举。
     */
    internal fun mapVhalWiperStateToRainLevel(rawValue: Int): Int = when (rawValue) {
        VHAL_WIPER_LOW_OR_INTERMITTENT -> 1
        VHAL_WIPER_HIGH, VHAL_WIPER_FAST -> 2
        else -> 0
    }

    private fun readAdaptSensorFloat(sensorObj: Any, sensorId: Int): Float? = runCatching {
        val m = sensorObj.javaClass.methods.firstOrNull {
            it.name == "getSensorLatestValue" && it.parameterCount == 1
        } ?: return@runCatching null
        (m.invoke(sensorObj, sensorId) as? Number)?.toFloat()
    }.getOrNull()

    private fun readAdaptSensorInt(sensorObj: Any, sensorId: Int): Int? = runCatching {
        val m = sensorObj.javaClass.methods.firstOrNull {
            (it.name == "getSensorEvent" || it.name == "getSensorLatestValue") && it.parameterCount == 1
        } ?: return@runCatching null
        (m.invoke(sensorObj, sensorId) as? Number)?.toInt()
    }.getOrNull()

    private fun syncInitialAdaptCarFunctions(carFuncObj: Any) {
        val getInt = carFuncObj.javaClass.methods.firstOrNull {
            it.name == "getFunctionValue" && it.parameterCount == 2
        } ?: return
        fun readZone(fid: Int, zone: Int): Int? =
            runCatching { (getInt.invoke(carFuncObj, fid, zone) as? Number)?.toInt() }
                .getOrNull()
                ?.takeIf { it != Int.MIN_VALUE && it != 255 && it >= 0 }

        readZone(XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PASSENGER, 4)?.let {
            climateController?.onPassengerOccupancyRawSignal(XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PASSENGER, it)
        }
        climateController?.syncObservedWindowState(
            fl = readZone(ADAPT_FUNC_WINDOW_POS, 16),
            fr = readZone(ADAPT_FUNC_WINDOW_POS, 64),
            rl = readZone(ADAPT_FUNC_WINDOW_POS, 256),
            rr = readZone(ADAPT_FUNC_WINDOW_POS, 1024),
            sunroof = readZone(ADAPT_FUNC_WINDOW_POS, 65536),
            sunshade = readZone(ADAPT_FUNC_WINDOW_POS, 131072),
        )
        listOf(1, 4, 16, 64).forEach { z ->
            readZone(ADAPT_FUNC_DOOR_STATE, z)?.let { handleAdaptFunctionChanged(ADAPT_FUNC_DOOR_STATE, z, it) }
        }
        readZone(ADAPT_FUNC_DIPPED_BEAM, 0)?.let { handleAdaptFunctionChanged(ADAPT_FUNC_DIPPED_BEAM, 0, it) }
        readZone(ADAPT_FUNC_FRONT_WIPER, 0)?.let { handleAdaptFunctionChanged(ADAPT_FUNC_FRONT_WIPER, 0, it) }
    }

    private fun handleAdaptFunctionChanged(funcId: Int, zone: Int, value: Int) {
        if (value == Int.MIN_VALUE) return
        when (funcId) {
            XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PASSENGER -> {
                climateController?.onPassengerOccupancyRawSignal(funcId, value)
            }
            XingruiClimateController.ADAPT_SEAT_OCCUPANCY_PRIMARY -> {
                if (zone == 4) {
                    climateController?.onPassengerOccupancyRawSignal(funcId, value)
                }
            }
            ADAPT_FUNC_WINDOW_POS -> {
                when (zone) {
                    16 -> climateController?.syncObservedWindowState(fl = value)
                    64 -> climateController?.syncObservedWindowState(fr = value)
                    256 -> climateController?.syncObservedWindowState(rl = value)
                    1024 -> climateController?.syncObservedWindowState(rr = value)
                    65536 -> climateController?.syncObservedWindowState(sunroof = value)
                    131072 -> climateController?.syncObservedWindowState(sunshade = value)
                }
                synchronized(lock) { evaluateGuardAndPublishLocked(System.currentTimeMillis()) }
            }
            ADAPT_FUNC_DOOR_STATE -> {
                // E02 588267520: 1=开, 2=关
                doorSignalObservedFlag = true
                val isOpen = (value == 1)
                when (zone) {
                    1 -> driverDoorOpen = isOpen
                    4 -> passengerDoorOpen = isOpen
                    16 -> rearLeftDoorOpen = isOpen
                    64 -> rearRightDoorOpen = isOpen
                }
                synchronized(lock) {
                    evaluateGuardAndPublishLocked(System.currentTimeMillis())
                    refreshUiSnapshotLocked()
                }
            }
            ADAPT_FUNC_DIPPED_BEAM -> {
                // 003355 实车验证 SUPPORTED 近光灯信号：点亮(>0 且 != 255)即进入夜间/隧道态
                val beamActive = (value > 0 && value != 255)
                dippedBeamOn = beamActive
                synchronized(lock) { evaluateDayNightAndBrightnessLocked() }
            }
            ADAPT_FUNC_FRONT_WIPER -> {
                // 仅显式匹配 553713922(低速) 与 553713923/553713924(高速/快速)，严格排除 553713921(AUTO待机)
                climateController?.onRainLevelChanged(mapAdaptFrontWiperToRainLevel(value))
            }
        }
    }

    private fun onVhalSampleReceived(sample: RawPropertySample) {
        val propId = sample.key.propertyId
        // 严格按属性状态白名单放行（允许 0x21408006/0x2140A460..463/0x2140A379 的吉利 st=3，拦截 0x11600703/0x11600307/0x11600304 假桩）
        if (!LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(propId, sample.status)) return
        val raw = sample.value ?: return
        val nowMs = System.currentTimeMillis()
        val liveSignalsChanged = synchronized(liveSignalsLock) {
            val prevSignals = liveSignalsAccum
            val baseSignals = if (prevSignals.connected) {
                prevSignals
            } else {
                prevSignals.copy(connected = true, statusNote = "实时同步中")
            }
            val nextSignals = LiveVehicleSignalsSnapshot.applySample(baseSignals, sample)
            val changed = (nextSignals !== baseSignals) || !prevSignals.connected
            if (changed) {
                liveSignalsAccum = nextSignals
            }
            changed
        }

        when (propId) {
            VHAL_OUTSIDE_TEMP -> {
                // 仅当 st==0 真实可用时才可到达此处
                val outsideC = (raw as? Number)?.toFloat() ?: return
                if (outsideC in -45f..75f) {
                    climateController?.onOutsideTempUpdated(outsideC)
                }
            }
            VHAL_WINDSHIELD_WIPERS_STATE -> {
                val wiperRaw = (raw as? Number)?.toInt() ?: 0
                climateController?.onRainLevelChanged(mapVhalWiperStateToRainLevel(wiperRaw))
            }
            LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR -> {
                val pct = (raw as? Number)?.toInt()?.takeIf { it in 0..100 } ?: return
                latestFuelLiters = (pct / 100.0) * LiveVehicleSignalsSnapshot.XINGRUI_TANK_CAPACITY_LITERS.toDouble()
                pushClusterTelemetryQuietly()
            }
            LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR -> {
                val oil = LiveVehicleSignalsSnapshot.decodeVendorEngineTempCelsius(raw) ?: return
                latestOilTempC = oil
                climateController?.onEngineOilTempUpdated(oil)
                pushClusterTelemetryQuietly()
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE -> {
                val rawMode = (raw as? Number)?.toInt() ?: return
                val mapped = XingruiVehicleActuator.DriveModeCalibration.DEFAULT.modeForRawValue(rawMode)
                climateController?.onVehicleIgnitionOn(mapped)
            }
            VHAL_VEHICLE_SPEED -> {
                val rawFloat = (raw as? Number)?.toFloat() ?: return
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
                updateRadarDistances(latestRadarSnapshot.copy(speedKmh = speedKmh))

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
                    triggerIncidentDynamicsWithSegmentRefresh(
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

                synchronized(lock) {
                    _uiState.value = _uiState.value.copy(isInReverseGear = (gear == VehicleGear.REVERSE))
                    if (gear == VehicleGear.PARK && prevGear != VehicleGear.PARK.rawCode) {
                        val rec = tripEngine?.onParkOrStrSleep(nowMs)
                        refreshTripAndMaintenanceSummariesLocked(
                            settledOnBoot = null,
                            justFinishedTrip = rec,
                        )
                        evaluateGuardAndPublishLocked(nowMs, settledTripForBanner = rec)
                    } else if (gear == VehicleGear.DRIVE && prevGear == VehicleGear.PARK.rawCode) {
                        parkingRecorder.reset()
                    }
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
                latestFuelLiters = if (rawFuel > 200.0) rawFuel / 1000.0 else rawFuel
                pushClusterTelemetryQuietly()
            }
            VHAL_FUEL_DOOR_OPEN -> {
                latestFuelDoorOpen = (raw as? Boolean) ?: ((raw as? Number)?.toInt() == 1)
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            VHAL_DOOR_POS -> {
                val pos = (raw as? Number)?.toInt() ?: return
                doorSignalObservedFlag = true
                val open = pos > 0
                when (sample.key.areaId) {
                    0x1 -> driverDoorOpen = open
                    0x4 -> passengerDoorOpen = open
                    0x10 -> rearLeftDoorOpen = open
                    0x40 -> rearRightDoorOpen = open
                    0x10000000 -> trunkOpen = open
                }
                synchronized(lock) {
                    evaluateGuardAndPublishLocked(nowMs)
                    refreshUiSnapshotLocked()
                }
            }
            VHAL_WINDOW_POS -> {
                val pct = (raw as? Number)?.toInt()?.coerceIn(0, 100) ?: return
                when (sample.key.areaId) {
                    0x10 -> climateController?.syncObservedWindowState(fl = pct)
                    0x40 -> climateController?.syncObservedWindowState(fr = pct)
                    0x100 -> climateController?.syncObservedWindowState(rl = pct)
                    0x400 -> climateController?.syncObservedWindowState(rr = pct)
                }
                synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
            }
            VHAL_PERF_STEERING_ANGLE -> {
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
                val sig = SteeringSignal(angleDeg = deg, timestampMs = nowMs)
                latestSteeringSignal = sig
                steeringComposeState.value = sig
                updateRadarDistances(latestRadarSnapshot.copy(steeringAngleDeg = deg))
                if (kotlin.math.abs(rate) >= 240f) {
                    triggerIncidentDynamicsWithSegmentRefresh(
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
                    triggerIncidentDynamicsWithSegmentRefresh(
                        AutoIncidentLocker.DrivingDynamicsSample(timestampMs = nowMs, absActive = true),
                    )
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            VHAL_TRACTION_ACTIVE -> {
                latestTcsActive = (raw as? Boolean) ?: ((raw as? Number)?.toInt() == 1)
                if (latestTcsActive) {
                    triggerIncidentDynamicsWithSegmentRefresh(
                        AutoIncidentLocker.DrivingDynamicsSample(timestampMs = nowMs, tractionControlActive = true),
                    )
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW -> {
                val validRaw = (raw as? Number)?.toInt()?.takeIf { it in 85..165 }
                if (validRaw != null) {
                    latestBatteryRaw = validRaw
                    pushClusterTelemetryQuietly()
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL -> {
                val decoded = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                if (decoded != null) {
                    latestTireFlC = decoded
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR -> {
                val decoded = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                if (decoded != null) {
                    latestTireFrC = decoded
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL -> {
                val decoded = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                if (decoded != null) {
                    latestTireRlC = decoded
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
            LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR -> {
                val decoded = LiveVehicleSignalsSnapshot.decodeTireTempCelsius(raw)
                if (decoded != null) {
                    latestTireRrC = decoded
                    synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                }
            }
        }
        if (liveSignalsChanged) {
            synchronized(lock) { refreshUiSnapshotLocked() }
        }
    }

    private fun triggerIncidentDynamicsWithSegmentRefresh(sample: AutoIncidentLocker.DrivingDynamicsSample) {
        val locker = incidentLocker ?: return
        val ctx = appContext
        val cachedRoot = cachedDvrResolution?.preferredRoot
        if (ctx != null) {
            Thread(
                {
                    val root = cachedRoot ?: DvrStorageResolver.resolveAsyncSafe(ctx).also {
                        cachedDvrResolution = it
                        cachedLockedIncidentCount = it.lockedIncidentCount
                    }.preferredRoot
                    indexRecentDvrSegmentsQuietly(root, locker)
                    locker.onDynamicsSample(sample)
                },
                "xingrui-dvr-incident-check",
            ).apply {
                isDaemon = true
                start()
            }
        } else {
            locker.onDynamicsSample(sample)
        }
    }

    private fun indexRecentDvrSegmentsQuietly(dvrRoot: File, locker: AutoIncidentLocker) {
        runCatching {
            if (!dvrRoot.exists() || !dvrRoot.isDirectory) return
            val lockedPrefix = AutoIncidentLocker.LOCKED_DIR_NAME.lowercase(Locale.US)
            val mediaFiles = dvrRoot.walkTopDown()
                .maxDepth(3)
                .filter { f ->
                    val ext = f.extension.lowercase(Locale.US)
                    f.isFile && !f.name.startsWith(".") &&
                        (ext == "mp4" || ext == "ts") &&
                        !f.path.lowercase(Locale.US).contains(lockedPrefix)
                }
                .sortedByDescending { it.lastModified() }
                .take(12)
                .toList()
            val now = System.currentTimeMillis()
            mediaFiles.forEach { file ->
                val endMs = file.lastModified().takeIf { it > 0L } ?: now
                val sealed = (now - endMs) >= 1_500L
                locker.registerOrUpdateSegment(
                    AutoIncidentLocker.SegmentEntry(
                        file = file,
                        startEpochMs = (endMs - 60_000L).coerceAtLeast(0L),
                        endEpochMs = endMs,
                        sealed = sealed,
                    ),
                )
            }
        }
    }

    fun updateRadarDistances(snapshot: RadarDistanceSnapshot) {
        latestRadarSnapshot = snapshot
        val eval = CornerRadarEvaluator.evaluate(snapshot)
        if (_uiState.value.hasActiveRadarAlert != eval.anyActiveAlert) {
            synchronized(lock) {
                _uiState.value = _uiState.value.copy(hasActiveRadarAlert = eval.anyActiveAlert)
            }
        }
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

    private fun evaluateGuardAndPublishLocked(
        nowMs: Long,
        settledTripForBanner: NightOwlTripEngine.SingleTripRecord? = null,
    ) {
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
                driverDoorOpen = driverDoorOpen,
                passengerDoorOpen = passengerDoorOpen,
                rearLeftDoorOpen = rearLeftDoorOpen,
                rearRightDoorOpen = rearRightDoorOpen,
                trunkOpen = trunkOpen,
                windowFlOpenPct = cState?.windowFlPercent ?: 0,
                windowFrOpenPct = cState?.windowFrPercent ?: 0,
                windowRlOpenPct = cState?.windowRlPercent ?: 0,
                windowRrOpenPct = cState?.windowRrPercent ?: 0,
                sunroofOpenPct = cState?.sunroofPercent ?: 0,
            ),
        )
        val top = alerts.firstOrNull()
        if (top != null) {
            when (top.kind) {
                ActiveVehicleGuard.AlertKind.TIRE_OVERHEAT ->
                    voiceAlertPlayer?.play(VoiceAlertPlayer.AlertType.TIRE_OVERHEAT)
                ActiveVehicleGuard.AlertKind.COLD_OIL_HIGH_RPM ->
                    if (top.severity != ActiveVehicleGuard.AlertSeverity.INFO) {
                        voiceAlertPlayer?.play(VoiceAlertPlayer.AlertType.COLD_OIL_PROTECT)
                    }
                else -> Unit
            }
            _uiState.value = _uiState.value.copy(activeAlert = top)
        } else {
            if (_uiState.value.activeAlert?.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW) {
                _uiState.value = _uiState.value.copy(activeAlert = null)
            }
            if (settledTripForBanner != null && settledTripForBanner.distanceKm >= 0.2) {
                val engine = tripEngine
                if (engine != null) {
                    val card = engine.buildRingCard(settledTripForBanner)
                    val l100 = card.litersPer100Km?.let { String.format(Locale.US, "%.1f L/100km", it) } ?: card.subtitle
                    _uiState.value = _uiState.value.copy(
                        activeAlert = ActiveVehicleGuard.GuardAlert(
                            kind = ActiveVehicleGuard.AlertKind.COLD_OIL_HIGH_RPM,
                            severity = ActiveVehicleGuard.AlertSeverity.INFO,
                            title = String.format(Locale.US, "本次行程 %.1f km · %d 分钟", card.distanceKm, card.totalMinutes),
                            detail = String.format(Locale.US, "真实耗油 %.2f L（%s）", card.fuelUsedLiters, l100),
                            timestampMs = nowMs,
                        ),
                    )
                }
            }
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
            card.litersPer100Km?.toFloat()?.let { latestSettledTripAvgL100 = it }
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

        val recentReports = engine?.recentDailyReports().orEmpty()
        val latestReport = settledOnBoot ?: recentReports.firstOrNull()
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

        val realReportBars = recentReports
            .mapNotNull { it.avgLitersPer100Km?.toFloat() }
            .filter { it in 2.0f..30.0f }
            .take(7)
            .reversed()
            .toMutableList()
        latestSettledTripAvgL100?.takeIf { it in 2.0f..30.0f }?.let { tripAvg ->
            if (realReportBars.isEmpty() || kotlin.math.abs(realReportBars.last() - tripAvg) >= 0.05f) {
                if (realReportBars.size >= 7) realReportBars.removeAt(0)
                realReportBars += tripAvg
            }
        }
        val isDemo = com.shilapi.xcertplay.xingrui.debug.XingruiEmulatorDetector.isRunningOnDesktopEmulator() &&
            !liveSignalsAccum.connected
        val resolvedBars = if (realReportBars.isNotEmpty()) {
            realReportBars.toList()
        } else if (isDemo) {
            DEMO_SEGMENT_FUEL_BARS
        } else {
            emptyList()
        }

        _uiState.value = _uiState.value.copy(
            latestTripRingSummary = ringText,
            latestDailyReportSummary = dailyText,
            fuelCalibrationSummary = calText,
            maintenanceSummary = maintText,
            currentOdometerKm = odo,
            latestTripAvgFuelL100 = latestSettledTripAvgL100,
            todayAvgFuelL100 = latestReport?.avgLitersPer100Km?.toFloat(),
            longTermAvgFuelL100 = cal?.longTermLitersPer100Km?.toFloat(),
            recentSegmentFuelBarsL100 = resolvedBars,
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
        val dvrRes = cachedDvrResolution
        val isDemo = com.shilapi.xcertplay.xingrui.debug.XingruiEmulatorDetector.isRunningOnDesktopEmulator() &&
            !liveSignalsAccum.connected
        val anyDoorOpen = driverDoorOpen || passengerDoorOpen || rearLeftDoorOpen || rearRightDoorOpen || trunkOpen
        val effectiveBars = if (cur.recentSegmentFuelBarsL100.isEmpty() && isDemo) {
            DEMO_SEGMENT_FUEL_BARS
        } else if (!isDemo && cur.recentSegmentFuelBarsL100 == DEMO_SEGMENT_FUEL_BARS) {
            emptyList()
        } else {
            cur.recentSegmentFuelBarsL100
        }

        _uiState.value = cur.copy(
            boomConfig = dsp?.currentConfig ?: cur.boomConfig,
            boomNativeLoaded = dsp?.isUsingNative ?: false,
            boomNeonAccelerated = dsp?.isNeonAccelerated ?: false,
            reverseDuckEnabled = audioCoordinator?.reverseDuckEnabled ?: cur.reverseDuckEnabled,
            callFanReduceEnabled = audioCoordinator?.callFanReduceEnabled ?: cur.callFanReduceEnabled,
            dvrGalleryUrl = dvrServer?.takeIf { it.isAlive }?.galleryUrl(),
            dvrRootSummary = dvrRes?.summaryForUi ?: cur.dvrRootSummary,
            parkingGuideUrl = parkingServer?.takeIf { it.isAlive }?.guideUrl(),
            lockedIncidentCount = cachedLockedIncidentCount,
            liveSignals = liveSignalsAccum,
            isEmulatorDemo = isDemo,
            isMediaAudioPlaying = mediaAudioActive,
            doorSignalObserved = doorSignalObservedFlag,
            anyDoorOrTrunkOpen = anyDoorOpen,
            recentSegmentFuelBarsL100 = effectiveBars,
        )
    }

    private fun ensureIncidentLockerForRootLocked(dvrRoot: File) {
        val current = incidentLocker
        if (current != null && current.sourceDir == dvrRoot) return
        runCatching { current?.close() }
        incidentLocker = AutoIncidentLocker(
            sourceDir = dvrRoot,
            onEventLocked = {
                val count = runCatching {
                    File(dvrRoot, AutoIncidentLocker.LOCKED_DIR_NAME)
                        .listFiles()?.count { !it.name.startsWith(".") && (it.isFile || it.isDirectory) } ?: 0
                }.getOrDefault(cachedLockedIncidentCount + 1)
                cachedLockedIncidentCount = count
                synchronized(lock) { refreshUiSnapshotLocked() }
            },
        )
    }

    private fun refreshDvrStorageAsync(context: Context) {
        val appCtx = context.applicationContext
        Thread(
            {
                if (strSleeping) return@Thread
                val resolved = runCatching { DvrStorageResolver.resolveAsyncSafe(appCtx) }.getOrNull() ?: return@Thread
                cachedDvrResolution = resolved
                cachedLockedIncidentCount = resolved.lockedIncidentCount
                val locker: AutoIncidentLocker?
                synchronized(lock) {
                    if (strSleeping) return@Thread
                    ensureIncidentLockerForRootLocked(resolved.preferredRoot)
                    locker = incidentLocker
                    refreshUiSnapshotLocked()
                }
                if (locker != null && resolved.videoCount > 0) {
                    indexRecentDvrSegmentsQuietly(resolved.preferredRoot, locker)
                }
            },
            "xingrui-dvr-async-resolve",
        ).apply {
            isDaemon = true
            start()
        }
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
            rightJpeg = jpgs.getOrNull(3),
            leftJpeg = jpgs.getOrNull(2),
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

    // ==================== 桌面模拟器虚拟车机联调注入入口（真车绝不调用） ====================

    @Volatile
    private var emulatorMockReverseActive: Boolean = false

    fun currentSteeringSignal(): SteeringSignal {
        val observed = steeringComposeState.value
        return if (emulatorMockReverseActive) {
            SteeringSignal(
                angleDeg = observed.angleDeg,
                timestampMs = System.currentTimeMillis(),
            )
        } else {
            observed
        }
    }

    fun injectEmulatorReverseState(inReverse: Boolean, steeringAngleDeg: Float = 0f) {
        emulatorMockReverseActive = inReverse
        val now = System.currentTimeMillis()
        latestSteeringDeg = steeringAngleDeg
        val sig = SteeringSignal(
            angleDeg = steeringAngleDeg,
            timestampMs = now,
        )
        latestSteeringSignal = sig
        steeringComposeState.value = sig
        val gear = if (inReverse) VehicleGear.REVERSE else VehicleGear.DRIVE
        latestGearCode = gear.rawCode
        synchronized(lock) {
            _uiState.value = _uiState.value.copy(isInReverseGear = inReverse)
        }
    }

    fun injectEmulatorRadarDemo(stage: Int) {
        // stage: 0=清除, 1=黄橙预警(62cm), 2=红色高频危急(26cm)
        val snap = when (stage) {
            1 -> RadarDistanceSnapshot(
                frontLeftCm = 62,
                rearRightCm = 74,
                speedKmh = 12f,
            )
            2 -> RadarDistanceSnapshot(
                frontLeftCm = 26,
                frontRightCm = 42,
                rearRightCm = 31,
                speedKmh = 8f,
            )
            else -> RadarDistanceSnapshot(speedKmh = 0f)
        }
        updateRadarDistances(snap)
    }

    fun injectEmulatorAlertDemo(alert: ActiveVehicleGuard.GuardAlert?) {
        synchronized(lock) {
            _uiState.value = _uiState.value.copy(activeAlert = alert)
        }
    }
}
