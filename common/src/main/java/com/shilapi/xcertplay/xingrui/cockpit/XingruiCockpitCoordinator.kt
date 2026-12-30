package com.shilapi.xcertplay.xingrui.cockpit

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Surface
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.iap2.message.Iap2MediaRemoteCommand
import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingState
import com.shilapi.xcertplay.iap2.message.Iap2PlaybackStatus
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.media.AudioDspHook
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.xingrui.audio.BoomDspConfig
import com.shilapi.xcertplay.xingrui.audio.BoomDspEngine
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.audio.CarAudioCoordinator
import com.shilapi.xcertplay.xingrui.audio.FlymeMediaCenterBridge
import com.shilapi.xcertplay.xingrui.audio.VoiceAlertPlayer
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.VehicleGear
import com.shilapi.xcertplay.xingrui.climate.XingruiClimateController
import com.shilapi.xcertplay.xingrui.cluster.ClusterArtworkProvider
import com.shilapi.xcertplay.xingrui.cluster.ClusterMapPresentationController
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.cluster.ParkingGuideExporter
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import com.shilapi.xcertplay.xingrui.core.VehiclePowerManager
import com.shilapi.xcertplay.xingrui.probe.SignalBurstRecorder
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrLanStreamServer
import com.shilapi.xcertplay.xingrui.dvr.DvrStorageResolver
import com.shilapi.xcertplay.xingrui.dvr.SharedBdstarEvsPipeline
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.trip.ActiveVehicleGuard
import com.shilapi.xcertplay.xingrui.trip.NightOwlTripEngine
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.vhal.VhalEventBus
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import com.shilapi.xcertplay.xingrui.vision.BdstarAvmBridge
import com.shilapi.xcertplay.xingrui.vision.CornerRadarEvaluator
import com.shilapi.xcertplay.xingrui.vision.RadarDistanceSnapshot
import com.shilapi.xcertplay.xingrui.vision.SteeringSignal
import com.shilapi.xcertplay.xingrui.vision.TurnBlindSpotController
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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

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
 * 挂 P 档驻车（熄火推门前窗口）单次行程油耗与车位留证轻胶囊快照（仅单次行驶 >= 2.0 km 时弹出 5 秒）。
 */
data class ParkTripSummaryToast(
    val distanceKm: Double,
    val durationMinutes: Int,
    val fuelUsedLiters: Double,
    val litersPer100Km: Double?,
    val hasParkingSnapshot: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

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
    val clusterMapEnabled: Boolean = true,
    val isClusterProjectionOpen: Boolean = false,
    val turnBlindSpotEnabled: Boolean = true,
    val turnBlindSpotState: TurnBlindSpotController.TurnBlindSpotState =
        TurnBlindSpotController.TurnBlindSpotState(),
    val isAvnOffPaused: Boolean = false,
    val isStrSleeping: Boolean = false,
    val isParkedSafeForVideo: Boolean = false,
    val usbDvrAutoRecordEnabled: Boolean = true,
    val usbDvrRecordingActive: Boolean = false,
    val dvrEmergencyFeedback: String? = null,
    val parkSummaryEnabled: Boolean = true,
    val parkSummaryToast: ParkTripSummaryToast? = null,
)

/**
 * 星瑞 CarPlay v0.2.0 进程级座舱总装配协调器：
 * 将原生 ARM64 NEON Boom DSP、双通道舒适车控、夜猫子真实油耗日报、主动护车灵动岛、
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
    private const val KEY_BOOM_BAND_OFFSETS = "boom_band_offsets"
    private const val KEY_REVERSE_DUCK = "reverse_duck_enabled"
    private const val KEY_CALL_FAN_REDUCE = "call_fan_reduce_enabled"
    private const val KEY_CLUSTER_MAP_ENABLED = "cluster_map_enabled"
    private const val KEY_TURN_BLIND_SPOT_ENABLED = "turn_blind_spot_enabled"
    private const val KEY_USB_DVR_AUTO_RECORD = "usb_dvr_auto_record_enabled"
    private const val KEY_PARK_SUMMARY_ENABLED = "park_summary_enabled"
    internal const val MIN_PARK_TOAST_DISTANCE_KM = 2.0

    // VHAL 属性常量（严格对齐 Android VehiclePropertyIds 与 SignalRegistry 实车真源）
    private const val VHAL_VEHICLE_SPEED = 0x11600207
    private const val VHAL_VEHICLE_SPEED_VENDOR = 0x2140A258
    private const val VHAL_PERF_ODOMETER = 0x11600204
    private const val VHAL_PERF_STEERING_ANGLE = 0x11600209
    private const val VHAL_ENGINE_RPM = 0x11600305
    private const val VHAL_ENGINE_RPM_VENDOR = 0x2140A609
    private const val VHAL_ENGINE_OIL_TEMP = 0x11600304
    private const val VHAL_FUEL_LEVEL = 0x11600307
    private const val VHAL_FUEL_DOOR_OPEN = 0x11200308
    private const val VHAL_CURRENT_GEAR = 0x11400401
    private const val VHAL_TURN_SIGNAL_STD = 0x11400408
    private const val VHAL_TURN_LAMP_LEFT_VENDOR = 0x2140209C
    private const val VHAL_TURN_LAMP_RIGHT_VENDOR = 0x2140209D
    private const val VHAL_AVM_DISPLAY_SWITCH_VENDOR = 0x2140A654
    private const val VHAL_AVM_SHOW_MODE_CALLBACK_ONLY = 0x2140A668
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
    private val bgWorkerQueue = LinkedBlockingQueue<Runnable>()
    private val bgWorkerExecutor = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        bgWorkerQueue,
    ) { runnable ->
        Thread(runnable, "xingrui-cockpit-bg-worker").apply {
            priority = Thread.MIN_PRIORITY + 1
            isDaemon = true
        }
    }.apply {
        allowCoreThreadTimeOut(true)
    }
    private val clusterKeepAliveQueued = AtomicBoolean(false)
    private val dvrRefreshQueued = AtomicBoolean(false)

    private fun submitCockpitBgTask(task: Runnable) {
        if (strSleeping) return
        runCatching { bgWorkerExecutor.execute(task) }
    }

    private var appContext: Context? = null
    private var initialized = false
    @Volatile private var strSleeping = false
    @Volatile private var avnOffPaused = false
    @Volatile private var clusterMapPrefEnabled = true
    @Volatile private var turnBlindSpotPrefEnabled = true
    @Volatile private var usbDvrAutoRecordPref = true
    @Volatile private var parkSummaryPrefEnabled = true
    @Volatile private var speedSignalObservedFlag = false
    @Volatile private var gearSignalObservedFlag = false

    private var boomEngine: BoomDspEngine? = null
    private var flymeMediaBridge: FlymeMediaCenterBridge? = null
    @Volatile private var activeMediaCommandSink: ((Iap2MediaRemoteCommand) -> Boolean)? = null
    private var voiceAlertPlayer: VoiceAlertPlayer? = null
    private var climateController: XingruiClimateController? = null
    private var audioCoordinator: CarAudioCoordinator? = null
    private var tripEngine: NightOwlTripEngine? = null
    private var vehicleGuard: ActiveVehicleGuard? = null
    private var incidentLocker: AutoIncidentLocker? = null
    private var dvrServer: DvrLanStreamServer? = null
    private var parkingRecorder = ParkingGuideExporter.IndoorParkingTrailRecorder()
    private var parkingServer: ParkingGuideExporter.ParkingGuideServer? = null
    private var clusterBridge: DimClusterBridge? = null
    private var clusterMapController: ClusterMapPresentationController? = null
    @Volatile private var cachedAdaptCarFuncObj: Any? = null
    private var turnBlindSpotController: TurnBlindSpotController? = null
    private val avmSessionController = BdstarAvmBridge.SessionCoordinator()

    private val blindSpotHoldTickRunnable = object : Runnable {
        override fun run() {
            if (strSleeping) return
            val ctrl = synchronized(lock) { turnBlindSpotController } ?: return
            val st = ctrl.tick()
            synchronized(lock) {
                if (_uiState.value.turnBlindSpotState != st) {
                    _uiState.value = _uiState.value.copy(turnBlindSpotState = st)
                }
            }
            if (st.isHoldingAfterLampOff || st.suppressionReason == TurnBlindSpotController.SuppressionReason.REVERSE_GEAR_HOLD) {
                mainHandler.postDelayed(this, 250L)
            }
        }
    }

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
    @Volatile private var lastUsbAutoProbeElapsedMs: Long = 0L
    private var usbStorageMountReceiver: BroadcastReceiver? = null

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
    private val hardBrakeDetector = AutoIncidentLocker.HardBrakeWindowDetector()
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

    /** E02 实车 0x11600209 上报 st=3：一旦捕获到任何 >=0.5° 的真实方向盘转动即解锁 st=3 持续跟踪，静默死桩则保持静态标尺不误导。 */
    @Volatile
    private var steeringVendorSt3LiveConfirmed: Boolean = false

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
                    runCatching { climate.start() }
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
            clusterMapPrefEnabled = prefs.getBoolean(KEY_CLUSTER_MAP_ENABLED, true)
            // 自研转向盲区小窗默认关闭，转向补盲与 360 统一交给原车零冲突处理，后台仅保留四路 U 盘静默记录与避让状态机
            turnBlindSpotPrefEnabled = false
            usbDvrAutoRecordPref = prefs.getBoolean(KEY_USB_DVR_AUTO_RECORD, true)
            parkSummaryPrefEnabled = prefs.getBoolean(KEY_PARK_SUMMARY_ENABLED, true)
            avnOffPaused = false
            val audioCoord = CarAudioCoordinator(
                volumeBackend = volBackend,
                hvacFanBackend = fanBackend,
                scheduleDelayed = { delayMs, task -> mainHandler.postDelayed(task, delayMs) },
            ).apply {
                reverseDuckEnabled = prefs.getBoolean(KEY_REVERSE_DUCK, true)
                callFanReduceEnabled = prefs.getBoolean(KEY_CALL_FAN_REDUCE, true)
            }
            audioCoordinator = audioCoord

            val mediaBridge = FlymeMediaCenterBridge(
                context = ctx,
                commandSink = { cmd -> dispatchRemoteMediaCommand(cmd) },
                launchIntentProvider = { buildHostLaunchPendingIntent(ctx) },
            ).also {
                it.bindReturnHook()
                runCatching { it.start() }
            }
            flymeMediaBridge = mediaBridge

            val blindSpot = TurnBlindSpotController().apply {
                setEnabled(turnBlindSpotPrefEnabled)
            }
            turnBlindSpotController = blindSpot
            SharedBdstarEvsPipeline.updateAttachPolicy(
                mayAttach = blindSpot.state.value.mayAttachEvsStream,
                isAvnOff = avnOffPaused,
            )

            val tripStorage = File(ctx.filesDir, "xingrui_trip").apply { mkdirs() }
            val trip = NightOwlTripEngine(storageDir = tripStorage)
            tripEngine = trip
            val powerOnRes = runCatching { trip.onPowerOn(System.currentTimeMillis()) }.getOrNull()

            val guard = ActiveVehicleGuard(
                onUnclosedLeakAlert = {
                    alertPlayer.play(VoiceAlertPlayer.AlertType.DOOR_OR_WINDOW_OPEN)
                },
            )
            vehicleGuard = guard

            // 异步探测记录仪全卷目录并初始化自动锁存（彻底移出主线程同步锁，避免冷启动卡 FAT32 U 盘 I/O）
            registerUsbStorageMountReceiverLocked(ctx)
            refreshDvrStorageAsync(ctx)

            val dim = DimClusterBridge(ctx).also { it.bindReturnHook() }
            clusterBridge = dim
            val clusterCtrl = ClusterMapPresentationController(ctx, dim).also { it.bindReturnHook() }
            clusterMapController = clusterCtrl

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
            avnOffPaused = true
            val mayAttach = turnBlindSpotController?.state?.value?.mayAttachEvsStream ?: true
            SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = mayAttach, isAvnOff = true)
            runCatching { SignalBurstRecorder.cancelActiveCapture() }
            runCatching { avmSessionController.releaseHandleSynchronously() }
            synchronized(lock) { refreshUiSnapshotLocked() }
        }

        override fun onExitPoweredBackground(reason: String) {
            avnOffPaused = false
            val mayAttach = turnBlindSpotController?.state?.value?.mayAttachEvsStream ?: true
            SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = mayAttach, isAvnOff = false)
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
            val wokenBlindSpot: TurnBlindSpotController.TurnBlindSpotState?
            synchronized(lock) {
                strSleeping = false
                avnOffPaused = false
                _uiState.value = _uiState.value.copy(parkSummaryToast = null)
                wokenBlindSpot = turnBlindSpotController?.let { ctrl ->
                    ctrl.onExitStrWake()
                    ctrl.setEnabled(turnBlindSpotPrefEnabled)
                }
                val mayAttach = wokenBlindSpot?.mayAttachEvsStream ?: true
                SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = mayAttach, isAvnOff = false)
                val settled = runCatching { tripEngine?.onPowerOn(System.currentTimeMillis())?.settledDailyReport }.getOrNull()
                runCatching { flymeMediaBridge?.start() }
                startVhalTelemetrySubscriptionsAsync(ctx)
                startAdaptTelemetryListenersAsync(ctx)
                startLightSensorListenerLocked(ctx)
                Thread(
                    {
                        runCatching { climateController?.start() }
                    },
                    "xingrui-climate-reconnect",
                ).apply {
                    isDaemon = true
                    start()
                }
                refreshTripAndMaintenanceSummariesLocked(settledOnBoot = settled)
                refreshUiSnapshotLocked()
            }
            submitCockpitBgTask {
                if (strSleeping) return@submitCockpitBgTask
                refreshDvrStorageSync(ctx)
                if (!strSleeping) {
                    SharedBdstarEvsPipeline.onExitStrWake()
                    synchronized(lock) {
                        if (!strSleeping) refreshUiSnapshotLocked()
                    }
                }
            }
        }
    }

    /** 前台轻量步进（仅在 Activity RESUMED 期调用，退后台/熄火 0 唤醒）。 */
    fun tickForeground() {
        val (climate, blindSpot, clusterCtrl) = synchronized(lock) {
            if (strSleeping) Triple(null, null, null)
            else Triple(climateController, turnBlindSpotController, clusterMapController)
        }
        runCatching { climate?.tick() }
        if (!strSleeping && clusterCtrl != null && clusterKeepAliveQueued.compareAndSet(false, true)) {
            submitCockpitBgTask {
                clusterKeepAliveQueued.set(false)
                if (!strSleeping) {
                    runCatching { clusterCtrl.reassertProjectionIfActive() }
                }
            }
        }
        val st = runCatching { blindSpot?.tick() }.getOrNull()
        if (st != null) {
            SharedBdstarEvsPipeline.updateAttachPolicy(
                mayAttach = st.mayAttachEvsStream,
                isAvnOff = avnOffPaused,
            )
            synchronized(lock) {
                if (_uiState.value.turnBlindSpotState != st) {
                    _uiState.value = _uiState.value.copy(turnBlindSpotState = st)
                }
            }
        }
        // 冷启动慢速 FAT32 U 盘延迟挂载双保险：若自动录像开启但尚未挂载到 U 盘，每 12s 前台低频异步补探一次
        val ctx = appContext
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!strSleeping &&
            ctx != null &&
            usbDvrAutoRecordPref &&
            !SharedBdstarEvsPipeline.isRecordingActive &&
            nowElapsed - lastUsbAutoProbeElapsedMs >= USB_LATE_MOUNT_PROBE_INTERVAL_MS
        ) {
            lastUsbAutoProbeElapsedMs = nowElapsed
            refreshDvrStorageAsync(ctx)
        }
    }

    /**
     * STRMODE 熄火断电 <=100ms 幂等安全收口：
     * 雾灯/后视镜加热复位、老家内循环落锁、音量与空调风量 urgentReset 还原、媒体中心注销、
     * 仪表飞屏归还、360 共享流与原车 360 成对复位、行程原子落盘、局域网服务全关。
     */
    fun performStrSleepShutdown() {
        synchronized(lock) {
            if (strSleeping) return
            strSleeping = true
            avnOffPaused = true
            bgWorkerQueue.clear()
            clusterKeepAliveQueued.set(false)
            dvrRefreshQueued.set(false)
            mainHandler.removeCallbacks(endTelephonyCallRunnable)
            mainHandler.removeCallbacks(endMediaAudioRunnable)
            mainHandler.removeCallbacks(publishMediaPlayingRunnable)
            mainHandler.removeCallbacks(blindSpotHoldTickRunnable)
            mainHandler.removeCallbacks(clearDvrEmergencyFeedbackRunnable)
            dvrEmergencyFeedbackBanner = null
            latestNowPlayingSnapshot = null
            latestClusterArtworkTransferId = -1
            latestClusterArtworkUri = null
            ClusterArtworkProvider.clearActiveState()
            telephonyStreamActive = false
            mediaAudioActive = false
            if (_uiState.value.isMediaAudioPlaying) {
                _uiState.value = _uiState.value.copy(isMediaAudioPlaying = false)
            }
            runCatching { SignalBurstRecorder.cancelActiveCapture() }
            runCatching { SharedBdstarEvsPipeline.onStrSleepShutdown() }
            runCatching { turnBlindSpotController?.onStrSleepShutdown() }
            runCatching {
                BdstarAvmBridge.onStrSleepShutdown(
                    context = appContext,
                    actuator = climateController?.internalActuator,
                    sessionCoordinator = avmSessionController,
                )
            }
            runCatching { flymeMediaBridge?.closeForStrSleepOrReturn() }
            runCatching { clusterMapController?.closeForStrSleepOrReturn() }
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
            unregisterUsbStorageMountReceiverLocked()
            AudioDspHook.register(null)
            activeMediaCommandSink = null
            runCatching { flymeMediaBridge?.close() }
            runCatching { clusterMapController?.close() }
            runCatching { climateController?.close() }
            runCatching { audioCoordinator?.close() }
            runCatching { incidentLocker?.close() }
            runCatching { clusterBridge?.close() }
            runCatching { voiceAlertPlayer?.close() }
            runCatching { boomEngine?.close() }
            flymeMediaBridge = null
            clusterMapController = null
            turnBlindSpotController = null
            boomEngine = null
            voiceAlertPlayer = null
            climateController = null
            audioCoordinator = null
            incidentLocker = null
            clusterBridge = null
            initialized = false
            strSleeping = false
            avnOffPaused = false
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
            val nextEnabled = if (preset == BoomPreset.FLAT_BYPASS) false else true
            val next = BoomDspConfig.forPreset(preset, enabled = nextEnabled)
            engine.updateConfig(next)
            appContext?.let { saveBoomConfig(it, next) }
            refreshUiSnapshotLocked()
        }
    }

    fun setBoomBandOffset(bandIndex: Int, offsetDb: Float) {
        synchronized(lock) {
            val engine = boomEngine ?: return
            if (!engine.currentConfig.enabled) {
                engine.updateConfig(engine.currentConfig.copy(enabled = true))
            }
            engine.setCustomBandOffset(bandIndex, offsetDb)
            appContext?.let { saveBoomConfig(it, engine.currentConfig) }
            refreshUiSnapshotLocked()
        }
    }

    fun resetBoomBandOffsets() {
        synchronized(lock) {
            val engine = boomEngine ?: return
            val cur = engine.currentConfig
            val next = cur.copy(customBandOffsetsDb = FloatArray(BoomDspConfig.EQ_BAND_COUNT))
            engine.updateConfig(next)
            appContext?.let { saveBoomConfig(it, next) }
            refreshUiSnapshotLocked()
        }
    }

    fun setClusterMapEnabled(enabled: Boolean) {
        val ctrl: ClusterMapPresentationController?
        synchronized(lock) {
            clusterMapPrefEnabled = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_CLUSTER_MAP_ENABLED, enabled)?.apply()
            ctrl = clusterMapController
            refreshUiSnapshotLocked()
        }
        runCatching { ctrl?.setAutoOpenOnNavigation(enabled) }
        if (!enabled) {
            runCatching { ctrl?.dismissProjectionKeepSessionBinding() }
        }
        synchronized(lock) { refreshUiSnapshotLocked() }
    }

    fun setTurnBlindSpotEnabled(enabled: Boolean) {
        synchronized(lock) {
            turnBlindSpotPrefEnabled = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_TURN_BLIND_SPOT_ENABLED, enabled)?.apply()
            turnBlindSpotController?.setEnabled(enabled)
            refreshUiSnapshotLocked()
        }
    }

    fun setUsbDvrAutoRecordEnabled(enabled: Boolean) {
        val ctx: Context?
        synchronized(lock) {
            usbDvrAutoRecordPref = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_USB_DVR_AUTO_RECORD, enabled)?.apply()
            ctx = appContext
            refreshUiSnapshotLocked()
        }
        if (ctx != null) {
            refreshDvrStorageAsync(ctx)
        } else {
            SharedBdstarEvsPipeline.configureUsbAutoRecording(null, enabled)
        }
    }

    fun setParkSummaryEnabled(enabled: Boolean) {
        synchronized(lock) {
            parkSummaryPrefEnabled = enabled
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()?.putBoolean(KEY_PARK_SUMMARY_ENABLED, enabled)?.apply()
            if (!enabled) {
                _uiState.value = _uiState.value.copy(parkSummaryToast = null)
            }
            refreshUiSnapshotLocked()
        }
    }

    fun dismissParkSummaryToast() {
        synchronized(lock) {
            if (_uiState.value.parkSummaryToast != null) {
                _uiState.value = _uiState.value.copy(parkSummaryToast = null)
            }
        }
    }

    /** 三指左滑飞屏 / 三指右滑收回飞屏：立即打开或归还正前方 10.2 寸全液晶仪表导航地图。 */
    fun triggerManualClusterFlyScreen(
        hostClassName: String,
        flyToCluster: Boolean,
        onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ): Boolean {
        val ctrl = synchronized(lock) {
            if (strSleeping) return false
            if (flyToCluster && !clusterMapPrefEnabled) {
                clusterMapPrefEnabled = true
                appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    ?.edit()?.putBoolean(KEY_CLUSTER_MAP_ENABLED, true)?.apply()
                refreshUiSnapshotLocked()
            }
            clusterMapController
        } ?: return false
        val ok = if (flyToCluster) {
            runCatching {
                // 不硬覆盖 hasActiveNavigation：若当前正在导航则直接以真实导航模式飞屏，未导航则以手动巡航态飞屏
                ctrl.openProjection(
                    hostClassName = hostClassName,
                    hasActiveNavigation = null,
                    manualPinned = null,
                    onSurfaceChanged = onSurfaceChanged,
                )
                true
            }.getOrDefault(false)
        } else {
            runCatching {
                ctrl.dismissProjectionKeepSessionBinding(manualDismiss = true)
                true
            }.getOrDefault(false)
        }
        synchronized(lock) { refreshUiSnapshotLocked() }
        return ok
    }

    // ==================== Flyme 媒体中心语音切歌 & 10.2 寸仪表双屏协调 ====================

    fun bindActiveCarPlayMediaSink(sink: ((Iap2MediaRemoteCommand) -> Boolean)?) {
        activeMediaCommandSink = sink
    }

    private fun dispatchRemoteMediaCommand(command: Iap2MediaRemoteCommand): Boolean {
        val sink = activeMediaCommandSink ?: return false
        return runCatching { sink(command) }.getOrDefault(false)
    }

    /** 供物理按键或方控广播在非 MediaCenter 通路下做 350ms 去重切歌/播控转发。 */
    fun dispatchPhysicalMediaKeyCommand(
        command: Iap2MediaRemoteCommand,
        onlyWhenFlymeSilent: Boolean = false,
    ): Boolean {
        val bridge = synchronized(lock) { flymeMediaBridge }
        if (onlyWhenFlymeSilent && bridge?.flymeDispatchesMediaKeys == true) {
            return false
        }
        if (command == Iap2MediaRemoteCommand.NEXT || command == Iap2MediaRemoteCommand.PREVIOUS) {
            if (bridge != null && !bridge.claimTrackChange()) {
                return true
            }
        }
        return dispatchRemoteMediaCommand(command)
    }

    @Volatile private var latestNowPlayingSnapshot: Iap2NowPlayingState? = null
    @Volatile private var latestClusterArtworkTransferId: Int = -1
    @Volatile private var latestClusterArtworkUri: Uri? = null

    private val DIM_ARTWORK_CONSUMER_PACKAGES = listOf(
        "se.cevt.dimsupportservice",
        "ecarx.xsf.mediacenter",
        "com.ecarx.systemui",
        "com.android.systemui",
    )

    /** 连上无线 CarPlay 会话时主动宣告媒体中心在线音源焦点，自动压停原车后台乱播的蓝牙音乐/伴听（保留蓝牙电话 HFP）。 */
    fun onCarPlayWirelessSessionActive() {
        val bridge = synchronized(lock) { if (strSleeping) null else flymeMediaBridge }
        runCatching { bridge?.requestPlaybackFocusIfNeeded() }
    }

    fun onCarPlayNowPlayingUpdated(state: Iap2NowPlayingState?) {
        latestNowPlayingSnapshot = state
        val (mediaBridge, clusterCtrl) = synchronized(lock) {
            if (strSleeping) null to null else flymeMediaBridge to clusterMapController
        }
        val matchedArt = latestClusterArtworkUri?.takeIf {
            state != null && (state.artworkFileTransferId == null || state.artworkFileTransferId == latestClusterArtworkTransferId)
        }
        runCatching { mediaBridge?.updateNowPlaying(state = state, artworkUri = matchedArt) }
        if (clusterCtrl != null) {
            if (state == null) {
                runCatching { synchronized(lock) { clusterBridge }?.clearMediaPlayback() }
            } else {
                publishClusterMediaWithCurrentArtwork(clusterCtrl, state)
            }
        }
    }

    /**
     * 对标 DiPlay-ECARX 专辑封面投仪表：接收 iAP2 Session-12 专辑封面字节，
     * 原子写入应用 cacheDir 单文件缓存并通过 FileProvider 授权给亿咖通仪表服务，令 10.2" 仪表音乐卡同步展示高清封面。
     */
    fun onCarPlayArtworkUpdated(fileTransferId: Int, imageBytes: ByteArray) {
        if (strSleeping || imageBytes.isEmpty() || imageBytes.size > MAX_CLUSTER_ARTWORK_BYTES) return
        val ctx = appContext ?: return
        Thread(
            {
                if (strSleeping) return@Thread
                val uri = runCatching {
                    val published = ClusterArtworkProvider.publishArtwork(ctx, fileTransferId, imageBytes)
                        ?: return@runCatching null
                    for (pkg in DIM_ARTWORK_CONSUMER_PACKAGES) {
                        runCatching {
                            ctx.grantUriPermission(pkg, published, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    published
                }.getOrNull() ?: return@Thread

                latestClusterArtworkTransferId = fileTransferId
                latestClusterArtworkUri = uri
                val state = latestNowPlayingSnapshot
                val (mediaBridge, clusterCtrl) = synchronized(lock) {
                    if (strSleeping) null to null else flymeMediaBridge to clusterMapController
                }
                if (state != null &&
                    (state.artworkFileTransferId == null || state.artworkFileTransferId == fileTransferId)
                ) {
                    runCatching { mediaBridge?.updateNowPlaying(state = state, artworkUri = uri) }
                    if (clusterCtrl != null) {
                        publishClusterMediaWithCurrentArtwork(clusterCtrl, state)
                    }
                }
            },
            "xingrui-cluster-artwork",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun publishClusterMediaWithCurrentArtwork(
        clusterCtrl: ClusterMapPresentationController,
        state: Iap2NowPlayingState,
    ) {
        val title = state.title?.takeIf { it.isNotBlank() }
            ?: state.appName?.takeIf { it.isNotBlank() }
            ?: ""
        if (title.isEmpty() && state.artist.isNullOrBlank()) return
        val playing = state.status == Iap2PlaybackStatus.PLAYING ||
            state.status == Iap2PlaybackStatus.SEEKING_FORWARD ||
            state.status == Iap2PlaybackStatus.SEEKING_BACKWARD
        val matchedArtwork = latestClusterArtworkUri?.takeIf {
            state.artworkFileTransferId == null || state.artworkFileTransferId == latestClusterArtworkTransferId
        }
        val queueIndex = (state.queueIndex ?: -1L).toInt()
        val durationMs = (state.durationMillis ?: 0L).coerceAtLeast(0L)
        val artworkTransferId = state.artworkFileTransferId ?: -1
        val artworkHash = matchedArtwork?.toString()?.hashCode() ?: 0
        val artist = state.artist.orEmpty()
        val album = state.album.orEmpty()
        val mediaUuid = "carplay:${title.hashCode()}:${artist.hashCode()}:${album.hashCode()}:" +
            "$durationMs:$queueIndex:$artworkTransferId:$artworkHash"
        runCatching {
            clusterCtrl.publishMediaMetadata(
                DimClusterBridge.ClusterDimMediaInfo(
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    isPlaying = playing,
                    queueIndex = queueIndex,
                    artworkUri = matchedArtwork,
                    uuid = mediaUuid,
                ),
            )
        }
    }

    private const val MAX_CLUSTER_ARTWORK_BYTES = 4 * 1024 * 1024
    private const val USB_LATE_MOUNT_PROBE_INTERVAL_MS = 12_000L

    private fun registerUsbStorageMountReceiverLocked(context: Context) {
        if (usbStorageMountReceiver != null) return
        val appCtx = context.applicationContext
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val br = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (strSleeping) return
                when (intent?.action) {
                    Intent.ACTION_MEDIA_MOUNTED,
                    Intent.ACTION_MEDIA_UNMOUNTED,
                    Intent.ACTION_MEDIA_EJECT,
                    Intent.ACTION_MEDIA_BAD_REMOVAL,
                    -> {
                        lastUsbAutoProbeElapsedMs = SystemClock.elapsedRealtime()
                        refreshDvrStorageAsync(appCtx)
                    }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(appCtx, br, filter, ContextCompat.RECEIVER_EXPORTED)
            usbStorageMountReceiver = br
        }
    }

    private fun unregisterUsbStorageMountReceiverLocked() {
        val br = usbStorageMountReceiver ?: return
        usbStorageMountReceiver = null
        val ctx = appContext ?: return
        runCatching { ctx.unregisterReceiver(br) }
    }

    fun resolveClusterAirPlayDisplayConfig(): AirPlayDisplayConfig? {
        val (enabled, ctrl, bridge) = synchronized(lock) {
            Triple(clusterMapPrefEnabled, clusterMapController, clusterBridge)
        }
        if (!enabled || ctrl == null) return null
        ctrl.buildAirPlayClusterConfig()?.let { return it }
        // 若真车 DimInteraction 在线而 "DashboardMapDisplay" 需在点亮后动态挂出，按星瑞 10.2" 仪表标准 1920x720@30fps 预协商副屏流
        if (bridge?.isAvailable == true) {
            return ClusterMapPresentationController.ClusterDisplayMetrics(
                displayId = -1,
                name = "DashboardMapDisplay",
                widthPx = 1920,
                heightPx = 720,
            ).toAirPlayDisplayConfig()
        }
        return null
    }

    /**
     * CarPlay 连接就绪后仅登记宿主 Surface 回调，平时保持原车默认仪表；
     * 待用户点击「开始导航」触发 iAP2 0x5201 active=true 时自动飞屏点亮，结束导航自动退回原车仪表。
     */
    fun bindClusterSessionForAutoNavigation(
        hostClassName: String,
        hostUiContext: Context? = null,
        onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ) {
        val (ctrl, enabled) = synchronized(lock) {
            if (strSleeping) null to false else clusterMapController to clusterMapPrefEnabled
        }
        if (ctrl == null) return
        runCatching {
            if (hostUiContext != null) {
                ctrl.updateHostUiContext(hostUiContext)
            }
            ctrl.bindHostSessionForAutoNavigation(
                hostClassName = hostClassName,
                autoFlyEnabled = enabled,
                onSurfaceChanged = onSurfaceChanged,
            )
        }
        synchronized(lock) { refreshUiSnapshotLocked() }
    }

    fun updateClusterHostUiContext(hostUiContext: Context?) {
        val ctrl = synchronized(lock) { clusterMapController } ?: return
        runCatching { ctrl.updateHostUiContext(hostUiContext) }
    }

    fun closeClusterProjection() {
        val ctrl = synchronized(lock) { clusterMapController } ?: return
        runCatching { ctrl.closeForStrSleepOrReturn() }
        synchronized(lock) { refreshUiSnapshotLocked() }
    }

    fun onRouteGuidanceFrame(frame: Iap2Frame) {
        val ctrl = synchronized(lock) {
            if (strSleeping) null else clusterMapController
        } ?: return
        runCatching { ctrl.onRouteGuidanceFrame(frame) }
        synchronized(lock) { refreshUiSnapshotLocked() }
    }

    /** 三指下拉呼出快捷车控前在后台线程只读重同步一次原车真实空调与座椅状态，绝不发任何写指令。 */
    fun refreshVehicleHvacStateQuietly() {
        val carFunc = cachedAdaptCarFuncObj ?: return
        if (strSleeping) return
        runCatching {
            bgWorkerExecutor.execute {
                if (!strSleeping) {
                    runCatching { syncInitialAdaptCarFunctions(carFunc) }
                }
            }
        }
    }

    /** 导出正前方仪表飞屏桥的实车诊断快照（供 U 盘探针核验 DimInteraction 连接与方法签名）。 */
    fun formatClusterDiagnosticSnapshot(): String {
        val (ctrl, bridge) = synchronized(lock) { clusterMapController to clusterBridge }
        return when {
            ctrl != null -> runCatching { ctrl.formatDiagnosticSnapshot() }
                .getOrElse { "ClusterMapCtrl diag_error=${it.message}" }
            bridge != null -> runCatching { bridge.formatDiagnosticSnapshot() }
                .getOrElse { "DimClusterBridge diag_error=${it.message}" }
            else -> "ClusterMapCtrl=<uninitialized> DimClusterBridge=<uninitialized>"
        }
    }

    private fun buildHostLaunchPendingIntent(context: Context): PendingIntent? = runCatching {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent().setPackage(context.packageName)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        PendingIntent.getActivity(
            context,
            0,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }.getOrNull()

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
            flymeMediaBridge?.inCall = inCall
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

    // ==================== 360 零冲突切换与官方安全闸全屏唤起 ====================

    fun closeOemFullscreen360IfOpenedByApp(context: Context): Boolean {
        val actuator = synchronized(lock) { climateController?.internalActuator }
        return BdstarAvmBridge.closeOemFullscreen360IfOpenedByApp(
            context = context,
            actuator = actuator,
            urgentReset = true,
        )
    }

    fun requestOemFullscreen360(context: Context): BdstarAvmBridge.OemFullscreen360Result {
        val (actuator, speedKmh, speedKnown) = synchronized(lock) {
            val known = speedSignalObservedFlag || _uiState.value.isEmulatorDemo
            Triple(climateController?.internalActuator, latestSpeedKmh, known)
        }
        // 车速尚未确认时严禁传入 actuator 写 VHAL 0x2140A654，但允许零总线写风险的 EAS AvmAPI / 原厂 Activity 通道照常唤起
        return BdstarAvmBridge.requestOemFullscreen360(
            context = context,
            actuator = if (speedKnown) actuator else null,
            currentSpeedKmh = if (speedKnown) speedKmh else 0f,
            sessionCoordinator = avmSessionController,
        )
    }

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
            val usbRoots = com.shilapi.xcertplay.xingrui.VehicleProbeExporter.detectReadableUsbDirs(appCtx)
            val server = DvrLanStreamServer(
                dvrRootDir = root,
                boundHost = boundIp,
                requestedPort = 0,
                emptyDiagnosticHint = resolved.emptyPageHint,
                extraVideoRoots = usbRoots,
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

    // ==================== 夜猫子真实油耗标定 ====================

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
                        VHAL_VEHICLE_SPEED_VENDOR,
                        VHAL_ENGINE_RPM,
                        VHAL_ENGINE_RPM_VENDOR,
                        VHAL_PERF_STEERING_ANGLE,
                    )
                    val watched = listOf(
                        VHAL_VEHICLE_SPEED,
                        VHAL_VEHICLE_SPEED_VENDOR,
                        VHAL_PERF_ODOMETER,
                        VHAL_PERF_STEERING_ANGLE,
                        VHAL_ENGINE_RPM,
                        VHAL_ENGINE_RPM_VENDOR,
                        LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR,
                        LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR,
                        VHAL_ENGINE_OIL_TEMP,
                        VHAL_FUEL_LEVEL,
                        VHAL_FUEL_DOOR_OPEN,
                        VHAL_CURRENT_GEAR,
                        VHAL_TURN_SIGNAL_STD,
                        VHAL_TURN_LAMP_LEFT_VENDOR,
                        VHAL_TURN_LAMP_RIGHT_VENDOR,
                        VHAL_AVM_DISPLAY_SWITCH_VENDOR,
                        VHAL_AVM_SHOW_MODE_CALLBACK_ONLY,
                        XingruiVehicleActuator.VHAL_HVAC_POWER_ON,
                        XingruiVehicleActuator.VHAL_HVAC_FAN_SPEED,
                        XingruiVehicleActuator.VHAL_HVAC_TEMP_SET,
                        XingruiVehicleActuator.VHAL_HVAC_AC_ON,
                        XingruiVehicleActuator.VHAL_HVAC_FAN_DIRECTION,
                        XingruiVehicleActuator.VHAL_HVAC_RECIRC,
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
                // 主动首读核心车况初值（含驻车 0 km/h 初值；严禁把仅回调属性 0x2140A668 放入 initialKeys 静态直读！）
                if (backend.isConnected && !strSleeping) {
                    val initialKeys = listOf(
                        PropertyKey(VHAL_VEHICLE_SPEED, 0),
                        PropertyKey(VHAL_VEHICLE_SPEED_VENDOR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, 0),
                        PropertyKey(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 0),
                        PropertyKey(VHAL_ENGINE_RPM_VENDOR, 0),
                        PropertyKey(VHAL_TURN_LAMP_LEFT_VENDOR, 0),
                        PropertyKey(VHAL_TURN_LAMP_RIGHT_VENDOR, 0),
                        PropertyKey(VHAL_AVM_DISPLAY_SWITCH_VENDOR, 0),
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
                        PropertyKey(XingruiVehicleActuator.VHAL_HVAC_POWER_ON, XingruiVehicleActuator.VHAL_AREA_HVAC_ALL),
                        PropertyKey(XingruiVehicleActuator.VHAL_HVAC_FAN_SPEED, XingruiVehicleActuator.VHAL_AREA_HVAC_ALL),
                        PropertyKey(XingruiVehicleActuator.VHAL_HVAC_TEMP_SET, XingruiVehicleActuator.VHAL_AREA_TEMP_DRIVER),
                        PropertyKey(XingruiVehicleActuator.VHAL_HVAC_TEMP_SET, XingruiVehicleActuator.VHAL_AREA_TEMP_PASSENGER),
                        PropertyKey(XingruiVehicleActuator.VHAL_HVAC_AC_ON, XingruiVehicleActuator.VHAL_AREA_HVAC_ALL),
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
                        cachedAdaptCarFuncObj = carFuncObj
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
                                    "onCustomizeFunctionValueChanged" -> {
                                        val funcId = (args?.getOrNull(0) as? Number)?.toInt()
                                        val zone = (args?.getOrNull(1) as? Number)?.toInt() ?: 0
                                        val value = (args?.getOrNull(2) as? Number)?.toFloat()
                                        if (funcId != null && value != null) {
                                            handleAdaptCustomizeFloatChanged(funcId, zone, value)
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
                                    XingruiVehicleActuator.ADAPT_DRIVE_MODE_SELECT,
                                    XingruiVehicleActuator.ADAPT_HVAC_POWER,
                                    XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED,
                                    XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET,
                                    XingruiVehicleActuator.ADAPT_HVAC_AC,
                                    XingruiVehicleActuator.ADAPT_HVAC_FAN_DIRECTION,
                                    XingruiVehicleActuator.ADAPT_HVAC_RECIRC,
                                    XingruiVehicleActuator.ADAPT_SEAT_VENTILATION,
                                    XingruiVehicleActuator.ADAPT_SEAT_HEATING,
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

        // 首读原车 Flyme 底栏空调开关、风量、双区温度与座椅通风状态，保证启动即与原车底栏 1:1 一致
        (readZone(XingruiVehicleActuator.ADAPT_HVAC_POWER, XingruiVehicleActuator.ADAPT_AREA_HVAC_FRONT)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_POWER, XingruiVehicleActuator.ADAPT_AREA_HVAC_ALL)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_POWER, 0))?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_HVAC_POWER, 0, it)
        }
        (readZone(XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED, XingruiVehicleActuator.ADAPT_AREA_HVAC_FRONT)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED, 1)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED, 0))?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED, 0, it)
        }
        (readZone(XingruiVehicleActuator.ADAPT_HVAC_AC, XingruiVehicleActuator.ADAPT_AREA_HVAC_ALL)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_AC, XingruiVehicleActuator.ADAPT_AREA_HVAC_FRONT)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_AC, 0))?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_HVAC_AC, 0, it)
        }
        (readZone(XingruiVehicleActuator.ADAPT_DRIVE_MODE_SELECT, 0)
            ?: readZone(XingruiVehicleActuator.ADAPT_DRIVE_MODE_SELECT, 1))?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_DRIVE_MODE_SELECT, 0, it)
        }
        (readZone(XingruiVehicleActuator.ADAPT_HVAC_RECIRC, XingruiVehicleActuator.ADAPT_AREA_HVAC_ALL)
            ?: readZone(XingruiVehicleActuator.ADAPT_HVAC_RECIRC, 0))?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_HVAC_RECIRC, 0, it)
        }
        readZone(XingruiVehicleActuator.ADAPT_SEAT_VENTILATION, XingruiVehicleActuator.ADAPT_AREA_SEAT_DRIVER)?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_SEAT_VENTILATION, XingruiVehicleActuator.ADAPT_AREA_SEAT_DRIVER, it)
        }
        readZone(XingruiVehicleActuator.ADAPT_SEAT_VENTILATION, XingruiVehicleActuator.ADAPT_AREA_SEAT_PASSENGER)?.let {
            handleAdaptFunctionChanged(XingruiVehicleActuator.ADAPT_SEAT_VENTILATION, XingruiVehicleActuator.ADAPT_AREA_SEAT_PASSENGER, it)
        }
        val getFloat = carFuncObj.javaClass.methods.firstOrNull {
            it.name == "getCustomizeFunctionValue" && it.parameterCount == 2
        }
        if (getFloat != null) {
            fun readFloatZone(fid: Int, zone: Int): Float? =
                runCatching { (getFloat.invoke(carFuncObj, fid, zone) as? Number)?.toFloat() }
                    .getOrNull()
                    ?.takeIf { it.isFinite() && it in 15.0f..33.0f }
            readFloatZone(XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET, XingruiVehicleActuator.ADAPT_AREA_TEMP_DRIVER)?.let {
                handleAdaptCustomizeFloatChanged(XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET, XingruiVehicleActuator.ADAPT_AREA_TEMP_DRIVER, it)
            }
            readFloatZone(XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET, XingruiVehicleActuator.ADAPT_AREA_TEMP_PASSENGER)?.let {
                handleAdaptCustomizeFloatChanged(XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET, XingruiVehicleActuator.ADAPT_AREA_TEMP_PASSENGER, it)
            }
        }
    }

    private fun handleAdaptCustomizeFloatChanged(funcId: Int, zone: Int, value: Float) {
        if (!value.isFinite()) return
        if (funcId == XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET && value in 15.0f..33.0f) {
            when (zone) {
                XingruiVehicleActuator.ADAPT_AREA_TEMP_PASSENGER ->
                    climateController?.applyVehicleHvacFeedback(passengerTempC = value)
                XingruiVehicleActuator.ADAPT_AREA_TEMP_SYNC ->
                    climateController?.applyVehicleHvacFeedback(driverTempC = value, passengerTempC = value)
                else ->
                    climateController?.applyVehicleHvacFeedback(driverTempC = value)
            }
        }
    }

    private fun handleAdaptFunctionChanged(funcId: Int, zone: Int, value: Int) {
        if (value == Int.MIN_VALUE) return
        when (funcId) {
            XingruiVehicleActuator.ADAPT_DRIVE_MODE_SELECT -> {
                val calib = climateController?.let {
                    XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT
                } ?: XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT
                calib.modeForRawValue(value)?.let { observedMode ->
                    climateController?.syncObservedDriveMode(observedMode)
                }
            }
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
            XingruiVehicleActuator.ADAPT_HVAC_POWER -> {
                if (value == 0 || value == 1) {
                    climateController?.applyVehicleHvacFeedback(hvacPowerOn = value == 1)
                }
            }
            XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED -> {
                if (value in 0..XingruiVehicleActuator.FAN_SPEED_MAX) {
                    climateController?.applyVehicleHvacFeedback(fanSpeed = value)
                }
            }
            XingruiVehicleActuator.ADAPT_HVAC_AC -> {
                if (value != 255) {
                    climateController?.applyVehicleHvacFeedback(acEnabled = value > 0)
                }
            }
            XingruiVehicleActuator.ADAPT_HVAC_FAN_DIRECTION -> {
                climateController?.applyVehicleHvacFeedback(fanDirectionCode = value)
            }
            XingruiVehicleActuator.ADAPT_HVAC_RECIRC -> {
                climateController?.applyVehicleHvacFeedback(recircCode = value)
            }
            XingruiVehicleActuator.ADAPT_SEAT_VENTILATION -> {
                if (value in 0..XingruiVehicleActuator.SEAT_LEVEL_MAX) {
                    if (zone == XingruiVehicleActuator.ADAPT_AREA_SEAT_PASSENGER) {
                        climateController?.applyVehicleHvacFeedback(passengerVent = value)
                    } else {
                        climateController?.applyVehicleHvacFeedback(driverVent = value)
                    }
                }
            }
            XingruiVehicleActuator.ADAPT_SEAT_HEATING -> {
                if (value in 0..XingruiVehicleActuator.SEAT_LEVEL_MAX) {
                    if (zone == XingruiVehicleActuator.ADAPT_AREA_SEAT_PASSENGER) {
                        climateController?.applyVehicleHvacFeedback(passengerHeat = value)
                    } else {
                        climateController?.applyVehicleHvacFeedback(driverHeat = value)
                    }
                }
            }
        }
    }

    private fun publishTurnBlindSpotState(st: TurnBlindSpotController.TurnBlindSpotState?) {
        if (st == null) return
        SharedBdstarEvsPipeline.updateAttachPolicy(
            mayAttach = st.mayAttachEvsStream,
            isAvnOff = avnOffPaused,
        )
        var changed = false
        synchronized(lock) {
            if (_uiState.value.turnBlindSpotState != st) {
                _uiState.value = _uiState.value.copy(turnBlindSpotState = st)
                changed = true
            }
        }
        if (changed && (st.isHoldingAfterLampOff || st.suppressionReason == TurnBlindSpotController.SuppressionReason.REVERSE_GEAR_HOLD)) {
            mainHandler.removeCallbacks(blindSpotHoldTickRunnable)
            mainHandler.postDelayed(blindSpotHoldTickRunnable, 250L)
        }
    }

    private fun onVhalSampleReceived(sample: RawPropertySample) {
        val propId = sample.key.propertyId
        val isHvacOrTurnCallback = propId == VHAL_TURN_LAMP_LEFT_VENDOR ||
            propId == VHAL_TURN_LAMP_RIGHT_VENDOR ||
            propId == VHAL_TURN_SIGNAL_STD ||
            propId == VHAL_VEHICLE_SPEED_VENDOR ||
            propId == VHAL_AVM_DISPLAY_SWITCH_VENDOR ||
            propId == VHAL_AVM_SHOW_MODE_CALLBACK_ONLY ||
            propId == XingruiVehicleActuator.VHAL_HVAC_POWER_ON ||
            propId == XingruiVehicleActuator.VHAL_HVAC_FAN_SPEED ||
            propId == XingruiVehicleActuator.VHAL_HVAC_TEMP_SET ||
            propId == XingruiVehicleActuator.VHAL_HVAC_AC_ON ||
            propId == XingruiVehicleActuator.VHAL_HVAC_FAN_DIRECTION ||
            propId == XingruiVehicleActuator.VHAL_HVAC_RECIRC
        val isSteeringSt3Candidate = propId == VHAL_PERF_STEERING_ANGLE && sample.status == 3 && run {
            val degVal = (sample.value as? Number)?.toFloat()
            if (degVal != null && degVal.isFinite() && kotlin.math.abs(degVal) in 0.5f..540f) {
                steeringVendorSt3LiveConfirmed = true
            }
            steeringVendorSt3LiveConfirmed
        }
        // 严格按属性状态白名单放行（允许 0x21408006/0x2140A460..463/0x2140A379/0x2140A609 及已确认活跃的 0x11600209 st=3，拦截假桩）
        if (!LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(propId, sample.status) &&
            !(isHvacOrTurnCallback && sample.status == 0) &&
            !isSteeringSt3Candidate
        ) {
            return
        }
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
                if (mapped != null) {
                    climateController?.syncObservedDriveMode(mapped)
                }
            }
            VHAL_VEHICLE_SPEED -> {
                val rawFloat = (raw as? Number)?.toFloat() ?: return
                val speedMps = rawFloat.coerceAtLeast(0f)
                val speedKmh = speedMps * 3.6f
                val decelG = hardBrakeDetector.onSpeedSample(nowMs, speedMps)
                val wasObserved = speedSignalObservedFlag
                val wasParkedThreshold = latestSpeedKmh <= 0.5f
                latestSpeedKmh = speedKmh
                speedSignalObservedFlag = true
                val nowParkedThreshold = speedKmh <= 0.5f

                climateController?.onVehicleSpeedChanged(speedKmh)
                audioCoordinator?.onVehicleStateChanged(gear = latestGearCode, speedMps = speedMps)
                publishTurnBlindSpotState(turnBlindSpotController?.onStandardSpeedKmh(speedKmh))
                updateRadarDistances(latestRadarSnapshot.copy(speedKmh = speedKmh))
                // 仅在首次观测到车速或跨越 0.5 km/h 驻车视频安全阈值时刷新 Compose UI，杜绝 CAN 高频帧冲刷主线程
                if (!wasObserved || wasParkedThreshold != nowParkedThreshold) {
                    synchronized(lock) { refreshUiSnapshotLocked() }
                }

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
                if (decelG >= AutoIncidentLocker.HARD_BRAKE_THRESHOLD_G || latestAbsActive || latestTcsActive) {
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
                gearSignalObservedFlag = true
                val gear = VehicleGear.fromRawCode(gearCode)
                climateController?.onGearChanged(gear)
                audioCoordinator?.onVehicleStateChanged(gear = gearCode, speedMps = latestSpeedKmh / 3.6f)
                publishTurnBlindSpotState(turnBlindSpotController?.onGearChanged(gearCode))

                var triggerParkSnapshot = false
                synchronized(lock) {
                    _uiState.value = _uiState.value.copy(isInReverseGear = (gear == VehicleGear.REVERSE))
                    if (gear == VehicleGear.PARK && prevGear != VehicleGear.PARK.rawCode) {
                        hardBrakeDetector.reset()
                        val rec = tripEngine?.onParkOrStrSleep(nowMs)
                        refreshTripAndMaintenanceSummariesLocked(
                            settledOnBoot = null,
                            justFinishedTrip = rec,
                        )
                        if (parkSummaryPrefEnabled && rec != null && rec.distanceKm >= MIN_PARK_TOAST_DISTANCE_KM) {
                            val card = tripEngine?.buildRingCard(rec)
                            if (card != null) {
                                _uiState.value = _uiState.value.copy(
                                    parkSummaryToast = ParkTripSummaryToast(
                                        distanceKm = card.distanceKm,
                                        durationMinutes = card.totalMinutes,
                                        fuelUsedLiters = card.fuelUsedLiters,
                                        litersPer100Km = card.litersPer100Km,
                                        hasParkingSnapshot = false,
                                        createdAtMs = nowMs,
                                    ),
                                )
                            }
                        }
                        evaluateGuardAndPublishLocked(nowMs)
                        triggerParkSnapshot = parkSummaryPrefEnabled && !strSleeping
                    } else if (gear == VehicleGear.DRIVE && prevGear == VehicleGear.PARK.rawCode) {
                        parkingRecorder.reset()
                        if (_uiState.value.parkSummaryToast != null) {
                            _uiState.value = _uiState.value.copy(parkSummaryToast = null)
                        }
                    }
                    refreshUiSnapshotLocked()
                }
                if (triggerParkSnapshot) {
                    val ctx = appContext
                    val targetDir = cachedDvrResolution?.preferredRoot
                    SharedBdstarEvsPipeline.captureSingleParkingQuadJpeg(targetBaseDvrDir = targetDir) { savedFile ->
                        if (savedFile != null) {
                            synchronized(lock) {
                                val curToast = _uiState.value.parkSummaryToast
                                if (curToast != null) {
                                    _uiState.value = _uiState.value.copy(
                                        parkSummaryToast = curToast.copy(hasParkingSnapshot = true),
                                    )
                                }
                            }
                            if (ctx != null) {
                                refreshDvrStorageAsync(ctx)
                            }
                        }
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
                val stdRpm = (raw as? Number)?.toInt()
                if (stdRpm != null && stdRpm > 0) {
                    latestEngineRpm = stdRpm
                }
            }
            VHAL_ENGINE_RPM_VENDOR -> {
                val decodedRpm = LiveVehicleSignalsSnapshot.decodeEngineRpm(raw)?.roundToInt()
                if (decodedRpm != null && decodedRpm > 0) {
                    latestEngineRpm = decodedRpm
                    // 仅当油温处于冷车区间 (< 52°C) 或当前存在冷车高转提示时才评估护车弹窗，消除怠速 800 RPM 抖动唤醒主线程
                    val oilC = latestOilTempC
                    val hasColdAlert = _uiState.value.activeAlert?.kind == ActiveVehicleGuard.AlertKind.COLD_OIL_HIGH_RPM
                    if ((oilC != null && oilC < 52f && decodedRpm >= 2_300) || hasColdAlert) {
                        synchronized(lock) { evaluateGuardAndPublishLocked(nowMs) }
                    }
                }
            }
            VHAL_VEHICLE_SPEED_VENDOR -> {
                val rawSpd = (raw as? Number)?.toInt() ?: return
                var shouldRefreshUi = false
                TurnBlindSpotController.decodeGeelyVendorSpeedKmh(rawSpd)?.let { decodedKmh ->
                    val wasObserved = speedSignalObservedFlag
                    val wasParkedThreshold = latestSpeedKmh <= 0.5f
                    latestSpeedKmh = decodedKmh
                    speedSignalObservedFlag = true
                    val nowParkedThreshold = decodedKmh <= 0.5f
                    shouldRefreshUi = !wasObserved || wasParkedThreshold != nowParkedThreshold
                }
                publishTurnBlindSpotState(turnBlindSpotController?.onVendorSpeedCallback(rawSpd))
                if (shouldRefreshUi) {
                    synchronized(lock) { refreshUiSnapshotLocked() }
                }
            }
            VHAL_TURN_LAMP_LEFT_VENDOR -> {
                val lamp = (raw as? Number)?.toInt() ?: return
                publishTurnBlindSpotState(turnBlindSpotController?.onVendorLampLeft(lamp))
            }
            VHAL_TURN_LAMP_RIGHT_VENDOR -> {
                val lamp = (raw as? Number)?.toInt() ?: return
                publishTurnBlindSpotState(turnBlindSpotController?.onVendorLampRight(lamp))
            }
            VHAL_TURN_SIGNAL_STD -> {
                val stdTurn = (raw as? Number)?.toInt() ?: return
                publishTurnBlindSpotState(turnBlindSpotController?.onStandardTurnSignal(stdTurn))
            }
            VHAL_AVM_DISPLAY_SWITCH_VENDOR -> {
                val sw = (raw as? Number)?.toInt() ?: return
                publishTurnBlindSpotState(turnBlindSpotController?.onAvmDisplaySwitchChanged(sw))
            }
            VHAL_AVM_SHOW_MODE_CALLBACK_ONLY -> {
                val mode = (raw as? Number)?.toInt() ?: return
                publishTurnBlindSpotState(turnBlindSpotController?.onAvmShowModeCallback(mode))
            }
            XingruiVehicleActuator.VHAL_HVAC_POWER_ON -> {
                val powerOn = (raw as? Boolean) ?: ((raw as? Number)?.toInt()?.let { it > 0 }) ?: return
                climateController?.applyVehicleHvacFeedback(hvacPowerOn = powerOn)
            }
            XingruiVehicleActuator.VHAL_HVAC_FAN_SPEED -> {
                val fan = (raw as? Number)?.toInt() ?: return
                if (fan in 0..XingruiVehicleActuator.FAN_SPEED_MAX) {
                    climateController?.applyVehicleHvacFeedback(fanSpeed = fan)
                }
            }
            XingruiVehicleActuator.VHAL_HVAC_TEMP_SET -> {
                val temp = (raw as? Number)?.toFloat() ?: return
                if (temp.isFinite() && temp in 15.0f..33.0f) {
                    if (sample.key.areaId == XingruiVehicleActuator.VHAL_AREA_TEMP_PASSENGER) {
                        climateController?.applyVehicleHvacFeedback(passengerTempC = temp)
                    } else {
                        climateController?.applyVehicleHvacFeedback(driverTempC = temp)
                    }
                }
            }
            XingruiVehicleActuator.VHAL_HVAC_AC_ON -> {
                val ac = (raw as? Boolean) ?: ((raw as? Number)?.toInt()?.let { it > 0 }) ?: return
                climateController?.applyVehicleHvacFeedback(acEnabled = ac)
            }
            XingruiVehicleActuator.VHAL_HVAC_FAN_DIRECTION -> {
                val dir = (raw as? Number)?.toInt() ?: return
                climateController?.applyVehicleHvacFeedback(fanDirectionCode = dir)
            }
            XingruiVehicleActuator.VHAL_HVAC_RECIRC -> {
                val recircOn = (raw as? Boolean) ?: ((raw as? Number)?.toInt()?.let { it > 0 }) ?: return
                val code = if (recircOn) {
                    XingruiVehicleActuator.RecirculationMode.INNER.e02Code
                } else {
                    XingruiVehicleActuator.RecirculationMode.OUTER.e02Code
                }
                climateController?.applyVehicleHvacFeedback(recircCode = code)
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
                    val pending = locker.onDynamicsSample(sample)
                    if (pending != null) {
                        val reasonLabel = pending.reasons.firstOrNull()?.label ?: "紧急事件"
                        publishDvrEmergencyFeedback("检测到$reasonLabel · 正在锁定前后四向录像至 U 盘防覆盖区")
                    }
                },
                "xingrui-dvr-incident-check",
            ).apply {
                isDaemon = true
                start()
            }
        } else {
            val pending = locker.onDynamicsSample(sample)
            if (pending != null) {
                val reasonLabel = pending.reasons.firstOrNull()?.label ?: "紧急事件"
                publishDvrEmergencyFeedback("检测到$reasonLabel · 正在锁定前后四向录像")
            }
        }
    }

    @Volatile private var dvrEmergencyFeedbackBanner: String? = null
    private val clearDvrEmergencyFeedbackRunnable = Runnable {
        synchronized(lock) {
            dvrEmergencyFeedbackBanner = null
            refreshUiSnapshotLocked()
        }
    }

    private fun publishDvrEmergencyFeedback(message: String, durationMs: Long = 4_800L) {
        if (strSleeping) return
        synchronized(lock) {
            dvrEmergencyFeedbackBanner = message
            refreshUiSnapshotLocked()
        }
        mainHandler.removeCallbacks(clearDvrEmergencyFeedbackRunnable)
        mainHandler.postDelayed(clearDvrEmergencyFeedbackRunnable, durationMs)
    }

    /** 一键手动紧急锁存当前四向 U 盘录像分段（快捷车控与设置页通用，立即反馈并落盘至 XingruiLockedEvents/）。 */
    fun triggerManualEmergencyDvrLock(): String {
        if (strSleeping) return "车机休眠中"
        val ctx = appContext
        val extDir = SharedBdstarEvsPipeline.currentExternalDvrDir
            ?: ctx?.let { runCatching { SharedBdstarEvsPipeline.resolveWritableExternalUsbDvrDir(it) }.getOrNull() }
        if (extDir == null || !extDir.exists()) {
            val msg = "未检测到车载 U 盘，插入 U 盘后自动录制并支持一键紧急锁存"
            publishDvrEmergencyFeedback(msg)
            return msg
        }
        synchronized(lock) {
            ensureIncidentLockerForRootLocked(extDir)
        }
        val locker = synchronized(lock) { incidentLocker }
        if (locker == null) {
            val msg = "记录仪锁存器初始化中，请稍候重试"
            publishDvrEmergencyFeedback(msg)
            return msg
        }
        Thread(
            {
                indexRecentDvrSegmentsQuietly(extDir, locker)
                val pending = locker.triggerManualIncident(System.currentTimeMillis())
                val msg = if (pending != null) {
                    if (SharedBdstarEvsPipeline.isRecordingActive) {
                        "已登记紧急锁存（含前30秒+后15秒四路画面），当前分段封口后自动存入防覆盖区"
                    } else {
                        "正在将最近四路录像片段锁定至 U 盘「紧急锁定」防覆盖区…"
                    }
                } else {
                    "当前暂无可锁存录像分段，正在后台持续录制四路画面"
                }
                publishDvrEmergencyFeedback(msg)
            },
            "xingrui-dvr-manual-lock",
        ).apply {
            isDaemon = true
            start()
        }
        return "已触发四路录像紧急锁存"
    }

    /** 当 AirPlay 111 仪表副屏视频流首帧就绪时通知仪表桥重申投屏状态（对齐亿咖通 DASHBOARD_FIRST_DRAW）。 */
    fun onClusterStreamFirstFrameReady() {
        val ctrl = synchronized(lock) {
            if (strSleeping) null else clusterMapController
        }
        runCatching { ctrl?.onAltScreenStreamReady() }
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
        // 已按 v0.3.1 决策移除非导航态向仪表推送油量/水温/电压数字文字（原车仪表自带，仅保留导航飞屏与 TBT）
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
        }
    }

    // ==================== 辅助持久化与目录探测 ====================

    private fun refreshTripAndMaintenanceSummariesLocked(
        settledOnBoot: NightOwlTripEngine.NightOwlDailyReport?,
        justFinishedTrip: NightOwlTripEngine.SingleTripRecord? = null,
    ) {
        val engine = tripEngine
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
            clusterMapEnabled = clusterMapPrefEnabled,
            isClusterProjectionOpen = clusterMapController?.isProjectionRequestedOrOpen == true,
            turnBlindSpotEnabled = turnBlindSpotPrefEnabled,
            turnBlindSpotState = turnBlindSpotController?.state?.value ?: cur.turnBlindSpotState,
            isAvnOffPaused = avnOffPaused,
            isStrSleeping = strSleeping,
            isParkedSafeForVideo = if (isDemo) {
                !emulatorMockReverseActive
            } else {
                gearSignalObservedFlag &&
                    latestGearCode == VehicleGear.PARK.rawCode &&
                    speedSignalObservedFlag &&
                    latestSpeedKmh <= 0.5f
            },
            usbDvrAutoRecordEnabled = usbDvrAutoRecordPref,
            usbDvrRecordingActive = SharedBdstarEvsPipeline.isRecordingActive,
            dvrEmergencyFeedback = dvrEmergencyFeedbackBanner,
            parkSummaryEnabled = parkSummaryPrefEnabled,
        )
    }

    private fun ensureIncidentLockerForRootLocked(dvrRoot: File) {
        val current = incidentLocker
        if (current != null && current.sourceDir == dvrRoot) return
        runCatching { current?.close() }
        incidentLocker = AutoIncidentLocker(
            sourceDir = dvrRoot,
            onEventLocked = { result ->
                val count = runCatching {
                    File(dvrRoot, AutoIncidentLocker.LOCKED_DIR_NAME)
                        .listFiles()?.count { !it.name.startsWith(".") && (it.isFile || it.isDirectory) } ?: 0
                }.getOrDefault(cachedLockedIncidentCount + 1)
                cachedLockedIncidentCount = count
                if (result.errorMessage == null && result.copiedFiles.isNotEmpty()) {
                    val reasonLabel = result.reasons.firstOrNull()?.label ?: "紧急事件"
                    publishDvrEmergencyFeedback(
                        "已锁存四路录像（$reasonLabel · ${result.copiedFiles.size}段）→ 设置「记录仪与视频 → 紧急锁定」可回放",
                    )
                }
                synchronized(lock) { refreshUiSnapshotLocked() }
            },
        )
    }

    private fun refreshDvrStorageAsync(context: Context) {
        if (strSleeping) return
        if (!dvrRefreshQueued.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        submitCockpitBgTask {
            dvrRefreshQueued.set(false)
            if (!strSleeping) {
                refreshDvrStorageSync(appCtx)
            }
        }
    }

    private fun refreshDvrStorageSync(appCtx: Context) {
        if (strSleeping) return
        val resolved = runCatching { DvrStorageResolver.resolveAsyncSafe(appCtx) }.getOrNull()
        val extUsbDvrDir = runCatching {
            SharedBdstarEvsPipeline.resolveWritableExternalUsbDvrDir(appCtx)
        }.getOrNull()
        if (strSleeping) return
        if (extUsbDvrDir != null) {
            synchronized(lock) {
                if (!strSleeping) ensureIncidentLockerForRootLocked(extUsbDvrDir)
            }
        }
        SharedBdstarEvsPipeline.configureUsbAutoRecording(
            externalDvrDir = extUsbDvrDir,
            enabled = usbDvrAutoRecordPref,
            onSegmentFinalized = { sealedFile ->
                val activeLocker = synchronized(lock) { incidentLocker }
                runCatching { activeLocker?.onSegmentSealed(sealedFile, System.currentTimeMillis()) }
                refreshDvrStorageAsync(appCtx)
            },
        )
        if (resolved == null) return
        cachedDvrResolution = resolved
        cachedLockedIncidentCount = resolved.lockedIncidentCount
        val locker: AutoIncidentLocker?
        synchronized(lock) {
            if (strSleeping) return
            ensureIncidentLockerForRootLocked(resolved.preferredRoot)
            locker = incidentLocker
            refreshUiSnapshotLocked()
        }
        if (locker != null && resolved.videoCount > 0) {
            indexRecentDvrSegmentsQuietly(resolved.preferredRoot, locker)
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
        val offsetsRaw = prefs.getString(KEY_BOOM_BAND_OFFSETS, null)
        val offsets = FloatArray(BoomDspConfig.EQ_BAND_COUNT)
        if (!offsetsRaw.isNullOrBlank()) {
            val parts = offsetsRaw.split(',')
            for (i in 0 until minOf(parts.size, BoomDspConfig.EQ_BAND_COUNT)) {
                offsets[i] = parts[i].toFloatOrNull() ?: 0f
            }
        }
        return BoomDspConfig(
            enabled = prefs.getBoolean(KEY_BOOM_ENABLED, true),
            preset = preset,
            gainLinear = prefs.getFloat(KEY_BOOM_GAIN, preset.defaultGainLinear),
            stereoWidth = prefs.getFloat(KEY_BOOM_WIDTH, preset.defaultStereoWidth),
            bassBoostDb = prefs.getFloat(KEY_BOOM_BASS, preset.defaultBassBoostDb),
            customBandOffsetsDb = offsets,
        ).clamped()
    }

    internal fun saveBoomConfig(context: Context, cfg: BoomDspConfig) {
        val offsetsStr = cfg.customBandOffsetsDb.joinToString(",") {
            String.format(Locale.US, "%.2f", it)
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_BOOM_ENABLED, cfg.enabled)
            .putString(KEY_BOOM_PRESET, cfg.preset.name)
            .putFloat(KEY_BOOM_GAIN, cfg.gainLinear)
            .putFloat(KEY_BOOM_WIDTH, cfg.stereoWidth)
            .putFloat(KEY_BOOM_BASS, cfg.bassBoostDb)
            .putString(KEY_BOOM_BAND_OFFSETS, offsetsStr)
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

    fun injectEmulatorTurnBlindSpotDemo(side: TurnBlindSpotController.BlindSpotSide) {
        val ctrl = synchronized(lock) { turnBlindSpotController } ?: return
        ctrl.onGearChanged(VehicleGear.DRIVE.rawCode)
        ctrl.onStandardSpeedKmh(16f)
        val st = when (side) {
            TurnBlindSpotController.BlindSpotSide.LEFT -> {
                ctrl.onVendorLampRight(2)
                ctrl.onVendorLampLeft(1)
            }
            TurnBlindSpotController.BlindSpotSide.RIGHT -> {
                ctrl.onVendorLampLeft(2)
                ctrl.onVendorLampRight(1)
            }
            TurnBlindSpotController.BlindSpotSide.NONE -> {
                ctrl.onVendorLampLeft(2)
                ctrl.onVendorLampRight(2)
                // 演示关闭时直接复位保持窗口以便立即截图切换
                ctrl.onGearChanged(VehicleGear.PARK.rawCode)
                ctrl.onGearChanged(VehicleGear.DRIVE.rawCode)
            }
        }
        publishTurnBlindSpotState(st)
    }
}
