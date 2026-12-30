package com.shilapi.xcertplay.xingrui.climate

import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.util.Locale

/**
 * 25 款吉利星瑞舒适车控全套业务状态机：
 * 1) 默认驾驶模式四档白名单切换 + 点火单次自动恢复偏爱模式 + 写失败拉起原车设置兜底；
 * 2) 双区空调温度/风量/风向 + 主副驾 3 档通风/加热 + 启动按舱温自动开启(>30°C通风2档/<8°C加热2档，15min降1档)
 *    + 副驾重力感应(356518832/759237888)无人自动关停副驾冷暖；
 * 3) 「静音速除雾」「暖风护玻璃」(冷车机油<45°C先开60s A/C除湿再平滑切暖风)「雨雾护航」(雾灯+静音速除雾，STRMODE熄火强制复位关雾灯)；
 * 4) 中大雨(1052160>=2)自动开外后视镜电加热 10min 倒计时自动关；飘雨(>=1)单次发 0% 自动关严留缝四窗与天窗；
 * 5) 内外循环策略(<20km/h堵车内循环、畅通满40min切2min外循环换氧[开A/C缩至60s]、挂P档默认切外循环防霉 + 老家异味驻车锁死内循环)；
 * 6) 四窗0-100%(含一键15%留缝微通风)、天窗起翘/全开/全关、遮阳帘、后排儿童窗锁、外后视镜折叠；
 * 7) 通话自动降空调风噪成对复位 + 深夜极暗护眼蒙层(15%~65%)。
 */
class XingruiClimateController(
    private val actuator: XingruiVehicleActuator,
    private val prefsStore: ClimatePreferencesStore,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
) : Closeable {
    constructor(context: Context) : this(
        actuator = XingruiVehicleActuator(context.applicationContext),
        prefsStore = SharedPreferencesClimateStore(context.applicationContext),
    )

    private val lock = Any()
    private var prefs: ClimatePreferences = prefsStore.load().normalized()

    private val _state = MutableStateFlow(buildInitialState(prefs))
    val state: StateFlow<ClimateCockpitState> = _state.asStateFlow()

    // 生命周期与定时状态机内部游标（全由单调时钟驱动，零后台常驻 WakeLock）
    private var ignitionDriveModeRestoredThisCycle = false
    private var startAutoSeatAppliedThisCycle = false
    private var driverSeatAutoAppliedKind: AutoSeatKind? = null
    private var passengerSeatAutoAppliedKind: AutoSeatKind? = null
    private var seatStepDownAtMs: Long? = null
    private var passengerSuspendedVentLevel: Int = 0
    private var passengerSuspendedHeatLevel: Int = 0

    private var warmDefogSwitchAtMs: Long? = null
    private var fogLightsOwnedByApp = false

    private var mirrorHeatAutoOffAtMs: Long? = null
    private var mirrorHeatTriggeredThisHeavyRain = false
    private var rainWindowCloseTriggeredThisStorm = false

    // 内外循环换氧计时器（仅在非 P 档畅通且处于内循环时累计）
    private var lastRecircTickAtMs: Long? = null
    private var smoothCruiseInnerAccumMs: Long = 0L
    private var oxygenRefreshEndsAtMs: Long? = null
    private var userOverrodeRecircInCruise = false

    // 通话自动降风噪成对状态快照 & 前挡除雾恢复快照
    private var preCallFanSpeed: Int? = null
    private var savedDirectionBeforeDefog: XingruiVehicleActuator.FanDirection? = null
    private var savedAcBeforeDefog: Boolean? = null

    // 本端主动写操作乐观防抖时间戳（1500ms 内保护对应字段不被旧回读倒灌）
    private val localWriteTimestampsMs = mutableMapOf<HvacFeedbackField, Long>()

    private enum class AutoSeatKind { VENT, HEAT }

    private enum class HvacFeedbackField {
        HVAC_POWER,
        DRIVER_TEMP,
        PASSENGER_TEMP,
        FAN_SPEED,
        FAN_DIRECTION,
        AC,
        RECIRC,
        DRIVER_VENT,
        DRIVER_HEAT,
        PASSENGER_VENT,
        PASSENGER_HEAT,
    }

    init {
        actuator.updateDriveModeCalibration(prefs.driveModeCalibration)
    }

    private fun buildInitialState(p: ClimatePreferences): ClimateCockpitState = ClimateCockpitState(
        driveMode = p.preferredDriveMode,
        preferredDriveMode = p.preferredDriveMode,
        autoRestoreDriveModeOnIgnition = p.autoRestoreDriveModeOnIgnition,
        hometownOdorLockRecircInPark = p.hometownOdorLockRecircInPark,
        autoMirrorHeatOnHeavyRain = p.autoMirrorHeatOnHeavyRain,
        autoCloseWindowsOnRain = p.autoCloseWindowsOnRain,
        autoSeatComfortOnStart = p.autoSeatComfortOnStart,
        autoPassengerSeatOffWhenEmpty = p.autoPassengerSeatOffWhenEmpty,
        autoRecircStrategyEnabled = p.autoRecircStrategyEnabled,
        autoBrightnessEnabled = p.autoBrightnessEnabled,
        screenBrightnessPercent = p.screenBrightnessPercent,
        nightEyeShieldEnabled = p.nightEyeShieldEnabled,
        nightEyeShieldDimPercent = p.nightEyeShieldDimPercent,
        defaultSeatVentLevel = p.defaultSeatVentLevel,
        defaultSeatVentTempC = p.defaultSeatVentTempC,
        defaultSeatHeatLevel = p.defaultSeatHeatLevel,
        defaultSeatHeatTempC = p.defaultSeatHeatTempC,
        seatPresetLinkTempEnabled = p.seatPresetLinkTempEnabled,
    )

    fun start(): Boolean = actuator.connect()

    internal val internalActuator: XingruiVehicleActuator
        get() = actuator

    /** 构造可直接传入 XingruiClimateDrawerSheet 的完整交互回调包。 */
    fun asDrawerActions(): ClimateDrawerActions = ClimateDrawerActions(
        onSelectDriveMode = { selectDriveMode(it) },
        onToggleAutoRestoreDriveMode = { setAutoRestoreDriveModeOnIgnition(it) },
        onSetPreferredDriveMode = { setPreferredDriveMode(it) },
        onSetDriverTemp = { setDriverTemperature(it) },
        onSetPassengerTemp = { setPassengerTemperature(it) },
        onToggleDualZoneSync = { setDualZoneSync(it) },
        onSetFanSpeed = { setFanSpeed(it) },
        onSetFanDirection = { setFanDirection(it) },
        onToggleFanDirectionBit = { toggleFanDirectionBit(it) },
        onToggleFrontDefog = { toggleFrontDefog() },
        onToggleAc = { setAcEnabled(it) },
        onSetRecirculation = { setRecirculationManual(it) },
        onToggleHometownOdorLock = { setHometownOdorLockRecircInPark(it) },
        onSetDriverSeatVent = { setDriverSeatVentilation(it) },
        onSetDriverSeatHeat = { setDriverSeatHeating(it) },
        onSetPassengerSeatVent = { setPassengerSeatVentilation(it) },
        onSetPassengerSeatHeat = { setPassengerSeatHeating(it) },
        onActivateSilentFastDefog = { activateSilentFastDefog() },
        onActivateWarmGlassDefog = { activateWarmGlassDefog() },
        onToggleRainFogEscort = { toggleRainFogEscort(it) },
        onToggleMirrorHeat = { setMirrorHeatManual(it) },
        onToggleAutoMirrorHeatOnRain = { setAutoMirrorHeatOnHeavyRain(it) },
        onToggleAutoCloseWindowsOnRain = { setAutoCloseWindowsOnRain(it) },
        onSetWindowPosition = { zone, pct -> setWindowPosition(zone, pct) },
        onApplyMicroVentilation15 = { applyMicroVentilation15Percent() },
        onCloseAllWindows = { closeAllWindows() },
        onTiltSunroof = { setSunroofTilted(it) },
        onOpenSunroofFull = { openSunroofFull() },
        onCloseSunroofFull = { closeSunroofFull() },
        onSetSunroofPercent = { setSunroofPosition(it) },
        onSetSunshadePercent = { setSunshadePosition(it) },
        onToggleChildWindowLock = { setRearChildWindowLock(it) },
        onToggleMirrorFold = { setMirrorFolded(it) },
        onToggleNightEyeShield = { setNightEyeShieldEnabled(it) },
        onSetNightEyeShieldDimPercent = { setNightEyeShieldDimPercent(it) },
        onToggleAutoBrightness = { setAutoBrightnessEnabled(it) },
        onSetScreenBrightnessPercent = { setScreenBrightnessPercent(it) },
        onToggleAutoSeatComfort = { setAutoSeatComfortOnStart(it) },
        onToggleAutoRecircStrategy = { setAutoRecircStrategyEnabled(it) },
        onQuickToggleSeatVentPreset = { toggleQuickSeatVentPreset() },
        onQuickToggleSeatHeatPreset = { toggleQuickSeatHeatPreset() },
        onSetSeatPresetLinkTempEnabled = { setSeatPresetLinkTempEnabled(it) },
        onSetDefaultSeatVentPreset = { lvl, temp -> setDefaultSeatVentPreset(lvl, temp) },
        onSetDefaultSeatHeatPreset = { lvl, temp -> setDefaultSeatHeatPreset(lvl, temp) },
    )

    // ==================== 1. 驾驶模式四档快切与点火自动恢复 ====================

    fun updateDriveModeCalibration(calibration: XingruiVehicleActuator.DriveModeCalibration) = synchronized(lock) {
        actuator.updateDriveModeCalibration(calibration)
        updatePrefsLocked { it.copy(driveModeCalibration = calibration) }
    }

    fun selectDriveMode(
        mode: XingruiVehicleActuator.DriveMode,
        alsoSaveAsPreferred: Boolean = false,
    ): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        if (alsoSaveAsPreferred) {
            updatePrefsLocked { it.copy(preferredDriveMode = mode) }
        }
        val result = actuator.setDriveMode(mode)
        when (result) {
            is XingruiVehicleActuator.ActuatorResult.Applied -> {
                updateStateLocked {
                    it.copy(
                        driveMode = mode,
                        preferredDriveMode = prefs.preferredDriveMode,
                        lastStatusBanner = "驾驶模式已切至「${mode.label}」",
                    )
                }
            }
            is XingruiVehicleActuator.ActuatorResult.FallbackLaunched -> {
                updateStateLocked {
                    it.copy(
                        preferredDriveMode = prefs.preferredDriveMode,
                        lastStatusBanner = result.detail,
                    )
                }
            }
            is XingruiVehicleActuator.ActuatorResult.Throttled -> {
                updateStateLocked {
                    it.copy(lastStatusBanner = "驾驶模式切换冷却中（${result.remainingMs}ms）")
                }
            }
            else -> {
                updateStateLocked {
                    it.copy(lastStatusBanner = "驾驶模式切换未成功")
                }
            }
        }
        result
    }

    fun setPreferredDriveMode(mode: XingruiVehicleActuator.DriveMode) = synchronized(lock) {
        updatePrefsLocked { it.copy(preferredDriveMode = mode) }
        val banner = if (prefs.driveModeCalibration.verifiedOnVehicle) {
            "已存为启动默认「${mode.label}」"
        } else {
            "已记住「${mode.label}」（待 10s 信号校准后自动切换）"
        }
        updateStateLocked {
            it.copy(
                preferredDriveMode = mode,
                lastStatusBanner = banner,
            )
        }
    }

    fun syncObservedDriveMode(mode: XingruiVehicleActuator.DriveMode) = synchronized(lock) {
        if (_state.value.driveMode != mode) {
            updateStateLocked { it.copy(driveMode = mode) }
        }
    }

    fun setAutoRestoreDriveModeOnIgnition(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoRestoreDriveModeOnIgnition = enabled) }
        updateStateLocked { it.copy(autoRestoreDriveModeOnIgnition = enabled) }
    }

    /**
     * 车辆点火通电事件：每个点火周期最多自动恢复一次偏爱驾驶模式，杜绝循环刷写；
     * 若刚通 ACC 电源发动机尚未启动（st=3 离线或 VHAL 尚未绑定），严禁抢屏拉起原车设置，并保留待真正点火 st=0 时自动重试。
     */
    fun onVehicleIgnitionOn(
        reportedCurrentMode: XingruiVehicleActuator.DriveMode? = null,
    ): XingruiVehicleActuator.ActuatorResult? = synchronized(lock) {
        if (reportedCurrentMode != null) {
            updateStateLocked { it.copy(driveMode = reportedCurrentMode) }
        }
        if (ignitionDriveModeRestoredThisCycle) return@synchronized null
        if (!prefs.autoRestoreDriveModeOnIgnition) {
            ignitionDriveModeRestoredThisCycle = true
            return@synchronized null
        }
        val target = prefs.preferredDriveMode
        if (reportedCurrentMode != null && reportedCurrentMode == target) {
            ignitionDriveModeRestoredThisCycle = true
            return@synchronized null
        }
        // 未完成实车 4 档可写枚举标定时，后台点火恢复严格静默跳过，绝不向 0x2140A595 盲写
        if (!actuator.currentDriveModeCalibration().verifiedOnVehicle) {
            ignitionDriveModeRestoredThisCycle = true
            return@synchronized null
        }
        val res = actuator.setDriveMode(target, allowSettingsFallback = false)
        when (res) {
            is XingruiVehicleActuator.ActuatorResult.Applied -> {
                ignitionDriveModeRestoredThisCycle = true
                updateStateLocked {
                    it.copy(
                        driveMode = target,
                        lastStatusBanner = "点火已自动恢复「${target.label}」模式",
                    )
                }
            }
            is XingruiVehicleActuator.ActuatorResult.Failed -> {
                val transientOffline = res.reason.contains("powertrain_offline") ||
                    res.reason.contains("unavailable", ignoreCase = true)
                if (!transientOffline) {
                    ignitionDriveModeRestoredThisCycle = true
                }
            }
            else -> {
                ignitionDriveModeRestoredThisCycle = true
            }
        }
        res
    }

    // ==================== 2. 双区空调与座椅冷暖、启动按舱温与副驾重力感应 ====================

    fun setDualZoneSync(sync: Boolean) = synchronized(lock) {
        updateStateLocked {
            it.copy(
                dualZoneSync = sync,
                passengerTempC = if (sync) it.driverTempC else it.passengerTempC,
            )
        }
        if (sync) {
            val syncRes = actuator.setHvacTemperature(
                XingruiVehicleActuator.HvacTempZone.FRONT_SYNC,
                _state.value.driverTempC,
            )
            if (syncRes.isApplied) {
                markLocalWriteLocked(HvacFeedbackField.DRIVER_TEMP, HvacFeedbackField.PASSENGER_TEMP)
            }
        }
    }

    fun setDriverTemperature(tempC: Float): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val zone = if (_state.value.dualZoneSync) {
            XingruiVehicleActuator.HvacTempZone.FRONT_SYNC
        } else {
            XingruiVehicleActuator.HvacTempZone.DRIVER
        }
        val res = actuator.setHvacTemperature(zone, tempC)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            if (_state.value.dualZoneSync) {
                markLocalWriteLocked(
                    HvacFeedbackField.HVAC_POWER,
                    HvacFeedbackField.DRIVER_TEMP,
                    HvacFeedbackField.PASSENGER_TEMP,
                )
            } else {
                markLocalWriteLocked(HvacFeedbackField.HVAC_POWER, HvacFeedbackField.DRIVER_TEMP)
            }
            val applied = (res.clampedValue as? Float) ?: XingruiVehicleActuator.quantizeTemperature(tempC)
            updateStateLocked { cur ->
                cur.copy(
                    hvacPowerOn = true,
                    driverTempC = applied,
                    passengerTempC = if (cur.dualZoneSync) applied else cur.passengerTempC,
                    activeDefogPreset = if (cur.activeDefogPreset == DefogPreset.RAIN_FOG_ESCORT) {
                        DefogPreset.RAIN_FOG_ESCORT
                    } else {
                        DefogPreset.NONE
                    },
                    lastStatusBanner = "${zone.label}温度已设 ${XingruiVehicleActuator.formatTemp(applied)}",
                )
            }
        }
        res
    }

    fun setPassengerTemperature(tempC: Float): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.PASSENGER, tempC)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.HVAC_POWER, HvacFeedbackField.PASSENGER_TEMP)
            val applied = (res.clampedValue as? Float) ?: XingruiVehicleActuator.quantizeTemperature(tempC)
            updateStateLocked { cur ->
                cur.copy(
                    hvacPowerOn = true,
                    dualZoneSync = false,
                    passengerTempC = applied,
                    lastStatusBanner = "副驾温度已设 ${XingruiVehicleActuator.formatTemp(applied)}",
                )
            }
        }
        res
    }

    fun setFanSpeed(level: Int, urgentReset: Boolean = false): XingruiVehicleActuator.ActuatorResult =
        synchronized(lock) {
            if (level <= 0) {
                // 0 档直接平滑关闭空调（优先关电源，失败兜底写 AdaptAPI 356517120=0）
                val powerRes = actuator.setFanOff()
                if (powerRes is XingruiVehicleActuator.ActuatorResult.Applied) {
                    markLocalWriteLocked(HvacFeedbackField.HVAC_POWER, HvacFeedbackField.FAN_SPEED)
                    updateStateLocked {
                        it.copy(
                            hvacPowerOn = false,
                            fanSpeed = 0,
                            activeDefogPreset = DefogPreset.NONE,
                            lastStatusBanner = "空调已关闭",
                        )
                    }
                }
                return@synchronized powerRes
            }
            if (!_state.value.hvacPowerOn) {
                actuator.setHvacPower(true, urgentReset = true)
            }
            val res = actuator.setFanSpeed(level, urgentReset = urgentReset)
            if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
                markLocalWriteLocked(HvacFeedbackField.HVAC_POWER, HvacFeedbackField.FAN_SPEED)
                val applied = (res.clampedValue as? Int)
                    ?: level.coerceIn(XingruiVehicleActuator.FAN_SPEED_MIN, XingruiVehicleActuator.FAN_SPEED_MAX)
                updateStateLocked { it.copy(hvacPowerOn = true, fanSpeed = applied) }
            }
            res
        }

    fun setFanDirection(direction: XingruiVehicleActuator.FanDirection): XingruiVehicleActuator.ActuatorResult =
        synchronized(lock) {
            val res = actuator.setFanDirection(direction)
            val emulatorPreview = res is XingruiVehicleActuator.ActuatorResult.Failed &&
                com.shilapi.xcertplay.xingrui.debug.XingruiEmulatorDetector.isRunningOnDesktopEmulator()
            if (res is XingruiVehicleActuator.ActuatorResult.Applied || emulatorPreview) {
                if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
                    markLocalWriteLocked(HvacFeedbackField.HVAC_POWER, HvacFeedbackField.FAN_DIRECTION)
                }
                updateStateLocked {
                    it.copy(
                        hvacPowerOn = true,
                        fanDirection = direction,
                        activeDefogPreset = if (direction == XingruiVehicleActuator.FanDirection.WINDSHIELD) {
                            it.activeDefogPreset
                        } else {
                            DefogPreset.NONE
                        },
                    )
                }
            }
            res
        }

    /** 出风口 3-bit 位掩码真实多选叠加（1=吹面, 2=吹脚, 4=吹窗），全关时保底保留吹面。 */
    fun toggleFanDirectionBit(maskBit: Int): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val bit = maskBit and 0x7
        if (bit == 0) return@synchronized XingruiVehicleActuator.ActuatorResult.Rejected("invalid fan bit")
        val curMask = _state.value.fanDirection.e02Code and 0x7
        val toggled = curMask xor bit
        val effectiveMask = if (toggled in 1..7) toggled else XingruiVehicleActuator.FanDirection.FACE.e02Code
        setFanDirection(XingruiVehicleActuator.FanDirection.fromE02Code(effectiveMask))
    }

    /** 前挡除雾开关：开启时暂存当前出风组合与 A/C 状态，关闭时自动恢复原组合（带 300ms 节流防吞保护）。 */
    fun toggleFrontDefog() = synchronized(lock) {
        val cur = _state.value
        if (cur.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG) {
            val restoreDir = savedDirectionBeforeDefog ?: XingruiVehicleActuator.FanDirection.FACE
            val restoreAc = savedAcBeforeDefog ?: cur.acEnabled
            val dirRes = actuator.setFanDirection(restoreDir)
            if (dirRes is XingruiVehicleActuator.ActuatorResult.Throttled) {
                updateStateLocked { it.copy(lastStatusBanner = "操作过快，请稍候再关闭前挡除雾") }
                return@synchronized
            }
            val acRes = actuator.setAcEnabled(restoreAc)
            val effectiveDir = if (dirRes.isApplied) restoreDir else cur.fanDirection
            val effectiveAc = if (acRes.isApplied) restoreAc else cur.acEnabled
            savedDirectionBeforeDefog = null
            savedAcBeforeDefog = null
            updateStateLocked {
                it.copy(
                    fanDirection = effectiveDir,
                    acEnabled = effectiveAc,
                    activeDefogPreset = DefogPreset.NONE,
                    lastStatusBanner = "已关闭前挡除雾，恢复原出风组合（${effectiveDir.label}）",
                )
            }
        } else {
            val prevSavedDir = savedDirectionBeforeDefog
            val prevSavedAc = savedAcBeforeDefog
            savedDirectionBeforeDefog = cur.fanDirection
            savedAcBeforeDefog = cur.acEnabled
            if (!activateSilentFastDefogInternalLocked()) {
                savedDirectionBeforeDefog = prevSavedDir
                savedAcBeforeDefog = prevSavedAc
            }
        }
    }

    fun setAcEnabled(enabled: Boolean): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setAcEnabled(enabled)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.AC)
            updateStateLocked { it.copy(acEnabled = enabled) }
        }
        res
    }

    fun setDriverSeatVentilation(level: Int): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val clamped = level.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
        if (clamped > 0 && _state.value.driverSeatHeatLevel > 0) {
            actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.DRIVER, 0)
        }
        val res = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, clamped)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.DRIVER_VENT, HvacFeedbackField.DRIVER_HEAT)
            val applied = ((res.clampedValue as? Int)?.let { kotlin.math.abs(it) } ?: clamped)
                .coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            driverSeatAutoAppliedKind = null
            if (passengerSeatAutoAppliedKind == null) seatStepDownAtMs = null
            updateStateLocked {
                it.copy(
                    driverSeatVentLevel = applied,
                    driverSeatHeatLevel = if (applied > 0) 0 else it.driverSeatHeatLevel,
                )
            }
        }
        res
    }

    fun setDriverSeatHeating(level: Int): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val clamped = level.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
        if (clamped > 0 && _state.value.driverSeatVentLevel > 0) {
            actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, 0)
        }
        val res = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.DRIVER, clamped)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.DRIVER_HEAT, HvacFeedbackField.DRIVER_VENT)
            val applied = ((res.clampedValue as? Int)?.let { kotlin.math.abs(it) } ?: clamped)
                .coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            driverSeatAutoAppliedKind = null
            if (passengerSeatAutoAppliedKind == null) seatStepDownAtMs = null
            updateStateLocked {
                it.copy(
                    driverSeatHeatLevel = applied,
                    driverSeatVentLevel = if (applied > 0) 0 else it.driverSeatVentLevel,
                )
            }
        }
        res
    }

    /**
     * 一键「座椅通风」默认档位 + 联动空调温度：
     * - 未开启时：直接开启用户预设默认档位（默认 2 档），若开启温度联动则同步调至预设清凉温度（默认 23.0°C）；
     * - 已开启时：再次点按一键关闭通风。
     */
    fun toggleQuickSeatVentPreset() = synchronized(lock) {
        val cur = _state.value
        if (cur.driverSeatVentLevel > 0) {
            setDriverSeatVentilation(0)
        } else {
            val targetLevel = prefs.defaultSeatVentLevel.coerceIn(1, 3)
            setDriverSeatVentilation(targetLevel)
            if (prefs.seatPresetLinkTempEnabled) {
                if (!_state.value.hvacPowerOn || _state.value.fanSpeed <= 0) {
                    setFanSpeed(2)
                }
                setDriverTemperature(prefs.defaultSeatVentTempC)
            }
        }
    }

    /**
     * 一键「座椅加热」默认档位 + 联动空调温度：
     * - 未开启时：直接开启用户预设默认档位（默认 2 档），若开启温度联动则同步调至预设温暖温度（默认 26.0°C）；
     * - 已开启时：再次点按一键关闭加热。
     */
    fun toggleQuickSeatHeatPreset() = synchronized(lock) {
        val cur = _state.value
        if (cur.driverSeatHeatLevel > 0) {
            setDriverSeatHeating(0)
        } else {
            val targetLevel = prefs.defaultSeatHeatLevel.coerceIn(1, 3)
            setDriverSeatHeating(targetLevel)
            if (prefs.seatPresetLinkTempEnabled) {
                if (!_state.value.hvacPowerOn || _state.value.fanSpeed <= 0) {
                    setFanSpeed(2)
                }
                setDriverTemperature(prefs.defaultSeatHeatTempC)
            }
        }
    }

    fun setSeatPresetLinkTempEnabled(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(seatPresetLinkTempEnabled = enabled) }
        updateStateLocked { it.copy(seatPresetLinkTempEnabled = enabled) }
    }

    fun setDefaultSeatVentPreset(level: Int, tempC: Float) = synchronized(lock) {
        updatePrefsLocked {
            it.copy(
                defaultSeatVentLevel = level.coerceIn(1, 3),
                defaultSeatVentTempC = tempC.coerceIn(16.0f, 32.0f),
            )
        }
        updateStateLocked {
            it.copy(
                defaultSeatVentLevel = prefs.defaultSeatVentLevel,
                defaultSeatVentTempC = prefs.defaultSeatVentTempC,
            )
        }
    }

    fun setDefaultSeatHeatPreset(level: Int, tempC: Float) = synchronized(lock) {
        updatePrefsLocked {
            it.copy(
                defaultSeatHeatLevel = level.coerceIn(1, 3),
                defaultSeatHeatTempC = tempC.coerceIn(16.0f, 32.0f),
            )
        }
        updateStateLocked {
            it.copy(
                defaultSeatHeatLevel = prefs.defaultSeatHeatLevel,
                defaultSeatHeatTempC = prefs.defaultSeatHeatTempC,
            )
        }
    }

    fun setPassengerSeatVentilation(level: Int): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val clamped = level.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
        if (clamped > 0 && _state.value.passengerSeatHeatLevel > 0) {
            actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, 0)
        }
        val res = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, clamped)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.PASSENGER_VENT, HvacFeedbackField.PASSENGER_HEAT)
            val applied = ((res.clampedValue as? Int)?.let { kotlin.math.abs(it) } ?: clamped)
                .coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            passengerSeatAutoAppliedKind = null
            passengerSuspendedVentLevel = 0
            if (driverSeatAutoAppliedKind == null) seatStepDownAtMs = null
            updateStateLocked {
                it.copy(
                    passengerSeatVentLevel = applied,
                    passengerSeatHeatLevel = if (applied > 0) 0 else it.passengerSeatHeatLevel,
                )
            }
        }
        res
    }

    fun setPassengerSeatHeating(level: Int): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val clamped = level.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
        if (clamped > 0 && _state.value.passengerSeatVentLevel > 0) {
            actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, 0)
        }
        val res = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, clamped)
        if (res is XingruiVehicleActuator.ActuatorResult.Applied) {
            markLocalWriteLocked(HvacFeedbackField.PASSENGER_HEAT, HvacFeedbackField.PASSENGER_VENT)
            val applied = ((res.clampedValue as? Int)?.let { kotlin.math.abs(it) } ?: clamped)
                .coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            passengerSeatAutoAppliedKind = null
            passengerSuspendedHeatLevel = 0
            if (driverSeatAutoAppliedKind == null) seatStepDownAtMs = null
            updateStateLocked {
                it.copy(
                    passengerSeatHeatLevel = applied,
                    passengerSeatVentLevel = if (applied > 0) 0 else it.passengerSeatVentLevel,
                )
            }
        }
        res
    }

    fun setAutoSeatComfortOnStart(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoSeatComfortOnStart = enabled) }
        updateStateLocked { it.copy(autoSeatComfortOnStart = enabled) }
    }

    fun setAutoRecircStrategyEnabled(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoRecircStrategyEnabled = enabled) }
        updateStateLocked { it.copy(autoRecircStrategyEnabled = enabled) }
    }

    /**
     * 车外温度回调（VHAL 0x11600703，实车 003355 探针证实实时有效；当实车 sensorMgr=false 缺少舱温 1051648 时自动作为启动座椅舒适温度源）。
     */
    fun onOutsideTempUpdated(outsideTempC: Float) = synchronized(lock) {
        updateStateLocked { it.copy(outsideTempC = outsideTempC) }
        if (_state.value.cabinTempC == null) {
            evaluateAutoSeatByAmbientTempLocked(outsideTempC, sourceLabel = "外温")
        }
    }

    /**
     * 舱内温度回调（AdaptAPI 1051648）：
     * 启动后按舱温自动开启座椅舒适（>30°C 通风 2 档 / <8°C 加热 2 档，15 分钟后自动降为 1 档）。
     */
    fun onCabinTempUpdated(cabinTempC: Float) = synchronized(lock) {
        updateStateLocked { it.copy(cabinTempC = cabinTempC) }
        evaluateAutoSeatByAmbientTempLocked(cabinTempC, sourceLabel = "座舱")
    }

    private fun evaluateAutoSeatByAmbientTempLocked(ambientTempC: Float, sourceLabel: String) {
        if (startAutoSeatAppliedThisCycle || !prefs.autoSeatComfortOnStart) return
        startAutoSeatAppliedThisCycle = true
        val now = nowMillis()
        when {
            ambientTempC > HOT_CABIN_THRESHOLD_C -> {
                val drvRes = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, 2)
                if (drvRes.isApplied) {
                    driverSeatAutoAppliedKind = AutoSeatKind.VENT
                    seatStepDownAtMs = now + SEAT_AUTO_STEP_DOWN_MS
                    var paxVent = _state.value.passengerSeatVentLevel
                    if (_state.value.passengerOccupied == true) {
                        val paxRes = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, 2)
                        if (paxRes.isApplied) {
                            passengerSeatAutoAppliedKind = AutoSeatKind.VENT
                            paxVent = 2
                        }
                    }
                    updateStateLocked {
                        it.copy(
                            driverSeatVentLevel = 2,
                            driverSeatHeatLevel = 0,
                            passengerSeatVentLevel = paxVent,
                            passengerSeatHeatLevel = if (paxVent > 0) 0 else it.passengerSeatHeatLevel,
                            lastStatusBanner = "$sourceLabel ${formatOneDecimal(ambientTempC)}°C，已自动开启座椅通风 2 档（15 分钟后降 1 档）",
                        )
                    }
                }
            }
            ambientTempC < COLD_CABIN_THRESHOLD_C -> {
                val drvRes = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.DRIVER, 2)
                if (drvRes.isApplied) {
                    driverSeatAutoAppliedKind = AutoSeatKind.HEAT
                    seatStepDownAtMs = now + SEAT_AUTO_STEP_DOWN_MS
                    var paxHeat = _state.value.passengerSeatHeatLevel
                    if (_state.value.passengerOccupied == true) {
                        val paxRes = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, 2)
                        if (paxRes.isApplied) {
                            passengerSeatAutoAppliedKind = AutoSeatKind.HEAT
                            paxHeat = 2
                        }
                    }
                    updateStateLocked {
                        it.copy(
                            driverSeatHeatLevel = 2,
                            driverSeatVentLevel = 0,
                            passengerSeatHeatLevel = paxHeat,
                            passengerSeatVentLevel = if (paxHeat > 0) 0 else it.passengerSeatVentLevel,
                            lastStatusBanner = "$sourceLabel ${formatOneDecimal(ambientTempC)}°C，已自动开启座椅加热 2 档（15 分钟后降 1 档）",
                        )
                    }
                }
            }
        }
    }

    /**
     * 副驾重力感应原始信号入口（兼容 E02 759237888 [2=有人,1=无人] 与 356518832 [2110210=有人]）。
     */
    fun onPassengerOccupancyRawSignal(adaptApiId: Int, rawValue: Int) {
        val occupied = decodeSeatOccupancy(adaptApiId, rawValue) ?: return
        onPassengerOccupancyChanged(occupied)
    }

    fun onPassengerOccupancyChanged(occupied: Boolean) = synchronized(lock) {
        val prev = _state.value.passengerOccupied
        updateStateLocked { it.copy(passengerOccupied = occupied) }
        if (!prefs.autoPassengerSeatOffWhenEmpty) return@synchronized

        if (!occupied) {
            val curVent = _state.value.passengerSeatVentLevel
            val curHeat = _state.value.passengerSeatHeatLevel
            if (curVent > 0 || curHeat > 0) {
                passengerSuspendedVentLevel = curVent
                passengerSuspendedHeatLevel = curHeat
                if (curVent > 0) {
                    actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, 0)
                }
                if (curHeat > 0) {
                    actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, 0)
                }
                passengerSeatAutoAppliedKind = null
                updateStateLocked {
                    it.copy(
                        passengerSeatVentLevel = 0,
                        passengerSeatHeatLevel = 0,
                        lastStatusBanner = "副驾无人，已自动关闭副驾座椅冷暖省电",
                    )
                }
            }
        } else if (prev != true) {
            // 副驾落座：优先恢复本趟自动关停前的档位，其次跟随主驾启动舒适策略同步
            val targetVent = when {
                passengerSuspendedVentLevel > 0 -> passengerSuspendedVentLevel
                driverSeatAutoAppliedKind == AutoSeatKind.VENT && _state.value.driverSeatVentLevel > 0 ->
                    _state.value.driverSeatVentLevel
                else -> 0
            }
            val targetHeat = when {
                targetVent == 0 && passengerSuspendedHeatLevel > 0 -> passengerSuspendedHeatLevel
                targetVent == 0 && driverSeatAutoAppliedKind == AutoSeatKind.HEAT && _state.value.driverSeatHeatLevel > 0 ->
                    _state.value.driverSeatHeatLevel
                else -> 0
            }
            passengerSuspendedVentLevel = 0
            passengerSuspendedHeatLevel = 0
            if (targetVent > 0) {
                val res = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, targetVent)
                if (res.isApplied) {
                    passengerSeatAutoAppliedKind = if (driverSeatAutoAppliedKind == AutoSeatKind.VENT) {
                        AutoSeatKind.VENT
                    } else {
                        null
                    }
                    updateStateLocked {
                        it.copy(
                            passengerSeatVentLevel = targetVent,
                            passengerSeatHeatLevel = 0,
                            lastStatusBanner = "副驾落座，已自动开启副驾通风 $targetVent 档",
                        )
                    }
                }
            } else if (targetHeat > 0) {
                val res = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, targetHeat)
                if (res.isApplied) {
                    passengerSeatAutoAppliedKind = if (driverSeatAutoAppliedKind == AutoSeatKind.HEAT) {
                        AutoSeatKind.HEAT
                    } else {
                        null
                    }
                    updateStateLocked {
                        it.copy(
                            passengerSeatHeatLevel = targetHeat,
                            passengerSeatVentLevel = 0,
                            lastStatusBanner = "副驾落座，已自动开启副驾加热 $targetHeat 档",
                        )
                    }
                }
            }
        }
    }

    // ==================== 3. 双静音除雾与雨雾护航 ====================

    /** 更新机油温度（VHAL 0x11600304），用于「暖风护玻璃」冷车 60s 先开 A/C 除湿判断。 */
    fun onEngineOilTempUpdated(oilTempC: Float) = synchronized(lock) {
        updateStateLocked { it.copy(engineOilTempC = oilTempC) }
    }

    /**
     * 「静音速除雾」单键：24.0℃ + A/C 开 (0x15200505) + 外循环 + 吹窗(4) + 2 档柔风。
     */
    fun activateSilentFastDefog() = synchronized(lock) {
        activateSilentFastDefogInternalLocked()
        Unit
    }

    private fun activateSilentFastDefogInternalLocked(): Boolean {
        warmDefogSwitchAtMs = null
        val dirRes = applySilentDefogHardwareLocked()
        if (dirRes is XingruiVehicleActuator.ActuatorResult.Throttled &&
            _state.value.fanDirection != XingruiVehicleActuator.FanDirection.WINDSHIELD
        ) {
            updateStateLocked { it.copy(lastStatusBanner = "出风切换冷却中，请稍候再试") }
            return false
        }
        updateStateLocked {
            it.copy(
                hvacPowerOn = true,
                driverTempC = SILENT_DEFOG_TEMP_C,
                passengerTempC = if (it.dualZoneSync) SILENT_DEFOG_TEMP_C else it.passengerTempC,
                acEnabled = true,
                recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                fanDirection = XingruiVehicleActuator.FanDirection.WINDSHIELD,
                fanSpeed = DEFOG_GENTLE_FAN_SPEED,
                activeDefogPreset = DefogPreset.SILENT_FAST_DEFOG,
                warmDefogPhase = WarmDefogPhase.IDLE,
                warmDefogPreDehumidifyRemainingSec = 0,
                lastStatusBanner = "已开启「静音速除雾」：24.0°C · A/C · 外循环 · 吹窗 2 档",
            )
        }
        return true
    }

    /**
     * 「暖风护玻璃」单键：25.0℃ + 关 A/C + 外循环 + 吹窗(4) + 2 档风；
     * 若冷车机油温度 < 45℃ 先开 60 秒 A/C 除湿防瞬间蒙雾，到点自动平滑切暖风护玻璃。
     */
    fun activateWarmGlassDefog() = synchronized(lock) {
        val oilTemp = _state.value.engineOilTempC
        if (oilTemp != null && oilTemp < COLD_ENGINE_OIL_THRESHOLD_C) {
            applySilentDefogHardwareLocked()
            val now = nowMillis()
            warmDefogSwitchAtMs = now + COLD_WARM_DEFOG_AC_PREHEAT_MS
            updateStateLocked {
                it.copy(
                    hvacPowerOn = true,
                    driverTempC = SILENT_DEFOG_TEMP_C,
                    passengerTempC = if (it.dualZoneSync) SILENT_DEFOG_TEMP_C else it.passengerTempC,
                    acEnabled = true,
                    recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                    fanDirection = XingruiVehicleActuator.FanDirection.WINDSHIELD,
                    fanSpeed = DEFOG_GENTLE_FAN_SPEED,
                    activeDefogPreset = DefogPreset.WARM_GLASS_DEFOG,
                    warmDefogPhase = WarmDefogPhase.COLD_AC_PRE_DEHUMIDIFY,
                    warmDefogPreDehumidifyRemainingSec = (COLD_WARM_DEFOG_AC_PREHEAT_MS / 1_000L).toInt(),
                    lastStatusBanner = "冷车机油 ${formatOneDecimal(oilTemp)}°C：先开 60 秒 A/C 除湿，随后平滑切 25.0°C 暖风护玻璃",
                )
            }
        } else {
            warmDefogSwitchAtMs = null
            applyWarmGlassDefogHardwareLocked()
            updateStateLocked {
                it.copy(
                    hvacPowerOn = true,
                    driverTempC = WARM_DEFOG_TEMP_C,
                    passengerTempC = if (it.dualZoneSync) WARM_DEFOG_TEMP_C else it.passengerTempC,
                    acEnabled = false,
                    recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                    fanDirection = XingruiVehicleActuator.FanDirection.WINDSHIELD,
                    fanSpeed = DEFOG_GENTLE_FAN_SPEED,
                    activeDefogPreset = DefogPreset.WARM_GLASS_DEFOG,
                    warmDefogPhase = WarmDefogPhase.WARM_AIR_ACTIVE,
                    warmDefogPreDehumidifyRemainingSec = 0,
                    lastStatusBanner = "已开启「暖风护玻璃」：25.0°C · 关 A/C · 外循环 · 吹窗 2 档",
                )
            }
        }
    }

    /**
     * 「雨雾护航」：一键同步开启前后雾灯 (0x11400E12) + 静音速除雾；STRMODE 熄火前强制复位关雾灯。
     */
    fun toggleRainFogEscort(enable: Boolean) = synchronized(lock) {
        warmDefogSwitchAtMs = null
        if (enable) {
            val fogRes = actuator.setFogLightsEnabled(true)
            applySilentDefogHardwareLocked()
            if (fogRes.isApplied) {
                fogLightsOwnedByApp = true
            }
            updateStateLocked {
                it.copy(
                    hvacPowerOn = true,
                    driverTempC = SILENT_DEFOG_TEMP_C,
                    passengerTempC = if (it.dualZoneSync) SILENT_DEFOG_TEMP_C else it.passengerTempC,
                    acEnabled = true,
                    recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                    fanDirection = XingruiVehicleActuator.FanDirection.WINDSHIELD,
                    fanSpeed = DEFOG_GENTLE_FAN_SPEED,
                    fogLightsEnabled = fogRes.isApplied || it.fogLightsEnabled,
                    activeDefogPreset = DefogPreset.RAIN_FOG_ESCORT,
                    warmDefogPhase = WarmDefogPhase.IDLE,
                    warmDefogPreDehumidifyRemainingSec = 0,
                    lastStatusBanner = "已开启「雨雾护航」：前后雾灯 + 静音速除雾（熄火将自动复位关雾灯）",
                )
            }
        } else {
            val fogRes = actuator.setFogLightsEnabled(false, urgentReset = true)
            if (fogRes.isApplied) {
                fogLightsOwnedByApp = false
            }
            updateStateLocked {
                it.copy(
                    fogLightsEnabled = false,
                    activeDefogPreset = DefogPreset.NONE,
                    lastStatusBanner = "已关闭「雨雾护航」与前后雾灯",
                )
            }
        }
    }

    private fun applySilentDefogHardwareLocked(): XingruiVehicleActuator.ActuatorResult {
        val zone = if (_state.value.dualZoneSync) {
            XingruiVehicleActuator.HvacTempZone.FRONT_SYNC
        } else {
            XingruiVehicleActuator.HvacTempZone.DRIVER
        }
        val dirRes = actuator.setFanDirection(XingruiVehicleActuator.FanDirection.WINDSHIELD)
        if (dirRes is XingruiVehicleActuator.ActuatorResult.Throttled &&
            _state.value.fanDirection != XingruiVehicleActuator.FanDirection.WINDSHIELD
        ) {
            return dirRes
        }
        actuator.setHvacPower(true)
        actuator.setHvacTemperature(zone, SILENT_DEFOG_TEMP_C)
        actuator.setAcEnabled(true)
        actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.OUTER)
        actuator.setFanSpeed(DEFOG_GENTLE_FAN_SPEED)
        markLocalWriteLocked(
            HvacFeedbackField.HVAC_POWER,
            HvacFeedbackField.DRIVER_TEMP,
            HvacFeedbackField.PASSENGER_TEMP,
            HvacFeedbackField.AC,
            HvacFeedbackField.RECIRC,
            HvacFeedbackField.FAN_DIRECTION,
            HvacFeedbackField.FAN_SPEED,
        )
        return dirRes
    }

    private fun applyWarmGlassDefogHardwareLocked() {
        val zone = if (_state.value.dualZoneSync) {
            XingruiVehicleActuator.HvacTempZone.FRONT_SYNC
        } else {
            XingruiVehicleActuator.HvacTempZone.DRIVER
        }
        actuator.setHvacPower(true)
        actuator.setHvacTemperature(zone, WARM_DEFOG_TEMP_C)
        actuator.setAcEnabled(false)
        actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.OUTER)
        actuator.setFanDirection(XingruiVehicleActuator.FanDirection.WINDSHIELD)
        actuator.setFanSpeed(DEFOG_GENTLE_FAN_SPEED)
        markLocalWriteLocked(
            HvacFeedbackField.HVAC_POWER,
            HvacFeedbackField.DRIVER_TEMP,
            HvacFeedbackField.PASSENGER_TEMP,
            HvacFeedbackField.AC,
            HvacFeedbackField.RECIRC,
            HvacFeedbackField.FAN_DIRECTION,
            HvacFeedbackField.FAN_SPEED,
        )
    }

    // ==================== 4. 雨量双联动：中大雨后视镜烘干 + 飘雨自动关窗 ====================

    fun setAutoMirrorHeatOnHeavyRain(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoMirrorHeatOnHeavyRain = enabled) }
        updateStateLocked { it.copy(autoMirrorHeatOnHeavyRain = enabled) }
    }

    fun setAutoCloseWindowsOnRain(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoCloseWindowsOnRain = enabled) }
        updateStateLocked { it.copy(autoCloseWindowsOnRain = enabled) }
    }

    fun setMirrorHeatManual(enabled: Boolean): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setMirrorAndRearDefrostHeat(enabled)
        if (res.isApplied) {
            val now = nowMillis()
            mirrorHeatAutoOffAtMs = if (enabled) now + MIRROR_HEAT_AUTO_OFF_MS else null
            updateStateLocked {
                it.copy(
                    mirrorHeatEnabled = enabled,
                    mirrorHeatRemainingSec = if (enabled) (MIRROR_HEAT_AUTO_OFF_MS / 1_000L).toInt() else 0,
                    lastStatusBanner = if (enabled) "外后视镜电加热已开（10 分钟后自动关闭）" else "外后视镜电加热已关",
                )
            }
        }
        res
    }

    /**
     * 光学雨量传感器回调（AdaptAPI 1052160：0=无雨, 1=小雨, 2=中雨, 3=大雨）：
     * - rainLevel >= 1：若任一车窗或天窗开度 > 0%（或起翘），本次降雨仅单次发 0% 自动关严（依赖原车 BCM 防夹）；
     * - rainLevel >= 2：自动开启外后视镜电加热 10 分钟倒计时自动关。
     */
    fun onRainLevelChanged(rainLevel: Int) = synchronized(lock) {
        val clamped = rainLevel.coerceIn(0, 3)
        val prevLevel = _state.value.rainLevel
        updateStateLocked { it.copy(rainLevel = clamped) }

        if (clamped == 0) {
            rainWindowCloseTriggeredThisStorm = false
            mirrorHeatTriggeredThisHeavyRain = false
            return@synchronized
        }
        if (clamped < 2) {
            mirrorHeatTriggeredThisHeavyRain = false
        }

        val now = nowMillis()
        // 1) 飘雨自动关严留缝四窗与天窗（单次下发，严禁循环重发）
        if (prefs.autoCloseWindowsOnRain && clamped >= 1 && !rainWindowCloseTriggeredThisStorm) {
            val cur = _state.value
            val anyWindowOpen = cur.windowFlPercent > 0 ||
                cur.windowFrPercent > 0 ||
                cur.windowRlPercent > 0 ||
                cur.windowRrPercent > 0
            val sunroofOpen = cur.sunroofPercent > 0 || cur.sunroofTilted
            if (anyWindowOpen || sunroofOpen) {
                rainWindowCloseTriggeredThisStorm = true
                if (anyWindowOpen) {
                    actuator.setWindowOrRoofPosition(
                        XingruiVehicleActuator.WindowZone.ALL_FOUR,
                        0,
                        urgentReset = true,
                    )
                }
                if (cur.sunroofTilted) {
                    actuator.setSunroofTilt(false, urgentReset = true)
                }
                if (cur.sunroofPercent > 0) {
                    actuator.setWindowOrRoofPosition(
                        XingruiVehicleActuator.WindowZone.SUNROOF,
                        0,
                        urgentReset = true,
                    )
                }
                updateStateLocked {
                    it.copy(
                        windowFlPercent = if (anyWindowOpen) 0 else it.windowFlPercent,
                        windowFrPercent = if (anyWindowOpen) 0 else it.windowFrPercent,
                        windowRlPercent = if (anyWindowOpen) 0 else it.windowRlPercent,
                        windowRrPercent = if (anyWindowOpen) 0 else it.windowRrPercent,
                        sunroofPercent = if (sunroofOpen) 0 else it.sunroofPercent,
                        sunroofTilted = if (sunroofOpen) false else it.sunroofTilted,
                        lastStatusBanner = "感应飘雨，已单次自动关严留缝车窗与天窗",
                    )
                }
            }
        }

        // 2) 中大雨单场雨仅自动触发一次外后视镜电加热 10 分钟倒计时（10 分钟到点或手动关闭后不死循环重开）
        if (prefs.autoMirrorHeatOnHeavyRain && clamped >= 2 && !mirrorHeatTriggeredThisHeavyRain) {
            mirrorHeatTriggeredThisHeavyRain = true
            if (!_state.value.mirrorHeatEnabled) {
                val res = actuator.setMirrorAndRearDefrostHeat(true)
                if (res.isApplied) {
                    mirrorHeatAutoOffAtMs = now + MIRROR_HEAT_AUTO_OFF_MS
                    updateStateLocked {
                        it.copy(
                            mirrorHeatEnabled = true,
                            mirrorHeatRemainingSec = (MIRROR_HEAT_AUTO_OFF_MS / 1_000L).toInt(),
                            lastStatusBanner = "检测到中大雨，已自动开启外后视镜烘干（10 分钟倒计时）",
                        )
                    }
                }
            }
        }
    }

    // ==================== 5. 内外循环策略与老家异味驻车内循环锁 ====================

    fun setRecirculationManual(mode: XingruiVehicleActuator.RecirculationMode): XingruiVehicleActuator.ActuatorResult =
        synchronized(lock) {
            val res = actuator.setRecirculation(mode)
            if (res.isApplied) {
                markLocalWriteLocked(HvacFeedbackField.RECIRC)
                // 车主手动切回内循环或自动循环时解除外循环锁定；手动关闭内循环（切外循环）则整趟行程锁定豁免不自动抢回
            userOverrodeRecircInCruise = (mode == XingruiVehicleActuator.RecirculationMode.OUTER)
                oxygenRefreshEndsAtMs = null
                smoothCruiseInnerAccumMs = 0L
                updateStateLocked {
                    it.copy(
                        recirculationMode = mode,
                        oxygenRefreshActive = false,
                        lastStatusBanner = "空气循环已切换为「${mode.label}」",
                    )
                }
            }
            res
        }

    /** 「老家异味驻车锁死内循环」开关。若当前已在 P 档则立即落锁内循环。 */
    fun setHometownOdorLockRecircInPark(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(hometownOdorLockRecircInPark = enabled) }
        updateStateLocked { it.copy(hometownOdorLockRecircInPark = enabled) }
        if (_state.value.currentGear == VehicleGear.PARK) {
            applyParkRecircPolicyLocked()
        }
    }

    fun onGearChanged(gear: VehicleGear) = synchronized(lock) {
        val prev = _state.value.currentGear
        updateStateLocked { it.copy(currentGear = gear) }
        if (gear == VehicleGear.PARK) {
            smoothCruiseInnerAccumMs = 0L
            oxygenRefreshEndsAtMs = null
            if (!userOverrodeRecircInCruise || prefs.hometownOdorLockRecircInPark) {
                applyParkRecircPolicyLocked()
            }
        } else if (prev == VehicleGear.PARK) {
            // 离开 P 档重新开始行驶计时（保留本行程已触发的人工关闭内循环豁免 userOverrodeRecircInCruise，绝不抢开）
            lastRecircTickAtMs = nowMillis()
            smoothCruiseInnerAccumMs = 0L
            oxygenRefreshEndsAtMs = null
        }
    }

    fun onVehicleSpeedChanged(speedKmh: Float) = synchronized(lock) {
        val safeSpeed = speedKmh.coerceAtLeast(0f)
        updateStateLocked { it.copy(vehicleSpeedKmh = safeSpeed) }
        if (!prefs.autoRecircStrategyEnabled) return@synchronized
        val cur = _state.value
        if (cur.currentGear == VehicleGear.PARK) return@synchronized
        if (cur.activeDefogPreset != DefogPreset.NONE) return@synchronized
        // 原车空调本身处于关闭态时，绝不后台写循环寄存器（避免在吉利车机上唤醒关闭的空调）
        if (!cur.hvacPowerOn || cur.fanSpeed <= 0) return@synchronized

        val now = nowMillis()
        // <20 km/h 堵车跟车自动切内循环防尾气
        if (safeSpeed < TRAFFIC_JAM_SPEED_KMH) {
            smoothCruiseInnerAccumMs = 0L
            oxygenRefreshEndsAtMs = null
            lastRecircTickAtMs = now
            if (!userOverrodeRecircInCruise &&
                cur.recirculationMode != XingruiVehicleActuator.RecirculationMode.INNER
            ) {
                val res = actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.INNER)
                if (res.isApplied) {
                    markLocalWriteLocked(HvacFeedbackField.RECIRC)
                    updateStateLocked {
                        it.copy(
                            recirculationMode = XingruiVehicleActuator.RecirculationMode.INNER,
                            oxygenRefreshActive = false,
                            lastStatusBanner = "低速跟车（<20 km/h），已自动切内循环防尾气",
                        )
                    }
                }
            }
        } else {
            if (lastRecircTickAtMs == null) {
                lastRecircTickAtMs = now
            }
        }
    }

    private fun applyParkRecircPolicyLocked() {
        if (!prefs.autoRecircStrategyEnabled && !prefs.hometownOdorLockRecircInPark) return
        val cur = _state.value
        if (!prefs.hometownOdorLockRecircInPark && (!cur.hvacPowerOn || cur.fanSpeed <= 0)) return
        val target = if (prefs.hometownOdorLockRecircInPark) {
            XingruiVehicleActuator.RecirculationMode.INNER
        } else {
            XingruiVehicleActuator.RecirculationMode.OUTER
        }
        val res = actuator.setRecirculation(target, urgentReset = prefs.hometownOdorLockRecircInPark)
        if (res.isApplied) {
            markLocalWriteLocked(HvacFeedbackField.RECIRC)
            updateStateLocked {
                it.copy(
                    recirculationMode = target,
                    oxygenRefreshActive = false,
                    lastStatusBanner = if (prefs.hometownOdorLockRecircInPark) {
                        "已启用「老家异味驻车锁」，挂 P 档锁死内循环"
                    } else {
                        "挂 P 档已切外循环，吹干蒸发箱防发霉"
                    },
                )
            }
        }
    }

    // ==================== 6. 四窗 0-100%、天窗、遮阳帘、儿童锁与外后视镜折叠 ====================

    fun setWindowPosition(
        zone: XingruiVehicleActuator.WindowZone,
        percent: Int,
    ): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val clamped = percent.coerceIn(0, 100)
        val res = actuator.setWindowOrRoofPosition(zone, clamped)
        if (res.isApplied) {
            updateStateLocked { cur ->
                when (zone) {
                    XingruiVehicleActuator.WindowZone.FRONT_LEFT -> cur.copy(windowFlPercent = clamped)
                    XingruiVehicleActuator.WindowZone.FRONT_RIGHT -> cur.copy(windowFrPercent = clamped)
                    XingruiVehicleActuator.WindowZone.REAR_LEFT -> cur.copy(windowRlPercent = clamped)
                    XingruiVehicleActuator.WindowZone.REAR_RIGHT -> cur.copy(windowRrPercent = clamped)
                    XingruiVehicleActuator.WindowZone.ALL_FOUR -> cur.copy(
                        windowSignalObserved = true,
                        windowFlPercent = clamped,
                        windowFrPercent = clamped,
                        windowRlPercent = clamped,
                        windowRrPercent = clamped,
                    )
                    XingruiVehicleActuator.WindowZone.SUNROOF -> cur.copy(
                        sunroofPercent = clamped,
                        sunroofTilted = if (clamped == 0) false else cur.sunroofTilted,
                    )
                    XingruiVehicleActuator.WindowZone.SUNSHADE -> cur.copy(sunshadePercent = clamped)
                }.copy(lastStatusBanner = "${zone.label}已调至 ${clamped}%")
            }
        }
        res
    }

    /** 一键 15% 留缝微通风。 */
    fun applyMicroVentilation15Percent(): XingruiVehicleActuator.ActuatorResult =
        setWindowPosition(XingruiVehicleActuator.WindowZone.ALL_FOUR, MICRO_VENTILATION_PERCENT)

    /** 一键全关四窗。 */
    fun closeAllWindows(): XingruiVehicleActuator.ActuatorResult =
        setWindowPosition(XingruiVehicleActuator.WindowZone.ALL_FOUR, 0)

    fun setSunroofTilted(tilted: Boolean): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setSunroofTilt(tilted)
        if (res.isApplied) {
            updateStateLocked {
                it.copy(
                    sunroofTilted = tilted,
                    sunroofPercent = if (tilted) 0 else it.sunroofPercent,
                    lastStatusBanner = if (tilted) "天窗已起翘透气" else "天窗起翘已关闭",
                )
            }
        }
        res
    }

    fun setSunroofPosition(percent: Int): XingruiVehicleActuator.ActuatorResult =
        setWindowPosition(XingruiVehicleActuator.WindowZone.SUNROOF, percent)

    fun openSunroofFull(): XingruiVehicleActuator.ActuatorResult = setSunroofPosition(100)

    fun closeSunroofFull(): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        if (_state.value.sunroofTilted) {
            actuator.setSunroofTilt(false, urgentReset = true)
        }
        val res = actuator.setWindowOrRoofPosition(XingruiVehicleActuator.WindowZone.SUNROOF, 0)
        if (res.isApplied) {
            updateStateLocked {
                it.copy(
                    sunroofPercent = 0,
                    sunroofTilted = false,
                    lastStatusBanner = "全景天窗已全关",
                )
            }
        }
        res
    }

    fun setSunshadePosition(percent: Int): XingruiVehicleActuator.ActuatorResult =
        setWindowPosition(XingruiVehicleActuator.WindowZone.SUNSHADE, percent)

    fun setRearChildWindowLock(locked: Boolean): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setRearChildWindowLock(locked)
        if (res.isApplied) {
            updateStateLocked {
                it.copy(
                    rearChildWindowLocked = locked,
                    lastStatusBanner = if (locked) "后排儿童窗锁已锁定" else "后排儿童窗锁已解除",
                )
            }
        }
        res
    }

    fun setMirrorFolded(folded: Boolean): XingruiVehicleActuator.ActuatorResult = synchronized(lock) {
        val res = actuator.setMirrorFolded(folded)
        if (res.isApplied) {
            updateStateLocked {
                it.copy(
                    mirrorFolded = folded,
                    lastStatusBanner = if (folded) "外后视镜已折叠" else "外后视镜已展开",
                )
            }
        }
        res
    }

    /**
     * 原车 Flyme 底栏 / 车机 VHAL & AdaptAPI 空调与座椅实时双向同步入口（绝不发回写指令）：
     * - 对本端最近主动写操作的对应字段实施 `1500ms` 乐观防抖保护，避免 CAN 传播延迟导致的 UI 回弹抖动；
     * - 超过 1500ms 防抖窗（或非本端刚修改字段）后，实时把原车底栏关空调（`hvacPowerOn = false` / `fanSpeed = 0`）、
     *   温度、风量、吹风方向、A/C、内外循环、座椅通风/加热变更同步进 `ClimateCockpitState`。
     *
     * @return 若本次反馈引起状态变化返回 `true`，否则返回 `false`
     */
    fun applyVehicleHvacFeedback(
        hvacPowerOn: Boolean? = null,
        driverTempC: Float? = null,
        passengerTempC: Float? = null,
        fanSpeed: Int? = null,
        fanDirectionCode: Int? = null,
        acEnabled: Boolean? = null,
        recircCode: Int? = null,
        driverVent: Int? = null,
        driverHeat: Int? = null,
        passengerVent: Int? = null,
        passengerHeat: Int? = null,
    ): Boolean = synchronized(lock) {
        val now = nowMillis()
        val cur = _state.value
        var next = cur

        val powerProtected = isFieldProtectedLocked(HvacFeedbackField.HVAC_POWER, now)
        val fanProtected = isFieldProtectedLocked(HvacFeedbackField.FAN_SPEED, now)

        // 1) 原车底栏关空调（OFF 或风量归零）及开机/风量同步
        val reportedPowerOff = (hvacPowerOn == false && !powerProtected) || (fanSpeed == 0 && !fanProtected)
        if (reportedPowerOff) {
            warmDefogSwitchAtMs = null
            next = next.copy(
                hvacPowerOn = false,
                fanSpeed = 0,
                activeDefogPreset = DefogPreset.NONE,
                warmDefogPhase = WarmDefogPhase.IDLE,
                warmDefogPreDehumidifyRemainingSec = 0,
            )
        } else {
            if (hvacPowerOn == true && !powerProtected) {
                next = next.copy(hvacPowerOn = true)
            }
            if (fanSpeed != null && fanSpeed > 0 && !fanProtected) {
                val clampedFan = fanSpeed.coerceIn(
                    XingruiVehicleActuator.FAN_SPEED_MIN,
                    XingruiVehicleActuator.FAN_SPEED_MAX,
                )
                next = next.copy(
                    fanSpeed = clampedFan,
                    hvacPowerOn = if (!powerProtected && hvacPowerOn != false) true else next.hvacPowerOn,
                )
            }
        }

        // 2) 主/副驾温度回读同步
        if (driverTempC != null &&
            driverTempC.isFinite() &&
            driverTempC in 15.0f..33.0f &&
            !isFieldProtectedLocked(HvacFeedbackField.DRIVER_TEMP, now)
        ) {
            val q = XingruiVehicleActuator.quantizeTemperature(driverTempC)
            next = next.copy(driverTempC = q)
        }
        if (passengerTempC != null &&
            passengerTempC.isFinite() &&
            passengerTempC in 15.0f..33.0f &&
            !isFieldProtectedLocked(HvacFeedbackField.PASSENGER_TEMP, now)
        ) {
            val q = XingruiVehicleActuator.quantizeTemperature(passengerTempC)
            next = next.copy(passengerTempC = q)
        }
        if (driverTempC != null || passengerTempC != null) {
            if (kotlin.math.abs(next.driverTempC - next.passengerTempC) >= 0.5f) {
                next = next.copy(dualZoneSync = false)
            }
        }

        // 3) 风向、A/C、内外循环回读同步
        if (fanDirectionCode != null &&
            fanDirectionCode in XingruiVehicleActuator.FAN_DIRECTION_MIN..XingruiVehicleActuator.FAN_DIRECTION_MAX &&
            !isFieldProtectedLocked(HvacFeedbackField.FAN_DIRECTION, now)
        ) {
            next = next.copy(fanDirection = XingruiVehicleActuator.FanDirection.fromE02Code(fanDirectionCode))
        }
        if (acEnabled != null && !isFieldProtectedLocked(HvacFeedbackField.AC, now)) {
            next = next.copy(acEnabled = acEnabled)
        }
        if (recircCode != null &&
            (recircCode == 0 || recircCode == 2 || recircCode == 3) &&
            !isFieldProtectedLocked(HvacFeedbackField.RECIRC, now)
        ) {
            val reportedMode = XingruiVehicleActuator.RecirculationMode.fromE02Code(recircCode)
            if (reportedMode != cur.recirculationMode) {
                if (reportedMode == XingruiVehicleActuator.RecirculationMode.OUTER) {
                    // 车主在原车底栏/语音手动关掉了内循环：锁定本行程人工豁免，防止 <20km/h 或换氧结束抢回内循环
                    userOverrodeRecircInCruise = true
                    oxygenRefreshEndsAtMs = null
                    smoothCruiseInnerAccumMs = 0L
                    next = next.copy(recirculationMode = reportedMode, oxygenRefreshActive = false)
                } else {
                    if (reportedMode == XingruiVehicleActuator.RecirculationMode.INNER) {
                        userOverrodeRecircInCruise = false
                    }
                    next = next.copy(recirculationMode = reportedMode)
                }
            }
        }

        // 4) 主/副驾座椅通风与加热回读同步（保持通风/加热互斥）
        if (driverVent != null && !isFieldProtectedLocked(HvacFeedbackField.DRIVER_VENT, now)) {
            val clamped = driverVent.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            next = next.copy(
                driverSeatVentLevel = clamped,
                driverSeatHeatLevel = if (clamped > 0) 0 else next.driverSeatHeatLevel,
            )
        }
        if (driverHeat != null && !isFieldProtectedLocked(HvacFeedbackField.DRIVER_HEAT, now)) {
            val clamped = driverHeat.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            next = next.copy(
                driverSeatHeatLevel = clamped,
                driverSeatVentLevel = if (clamped > 0) 0 else next.driverSeatVentLevel,
            )
        }
        if (passengerVent != null && !isFieldProtectedLocked(HvacFeedbackField.PASSENGER_VENT, now)) {
            val clamped = passengerVent.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            next = next.copy(
                passengerSeatVentLevel = clamped,
                passengerSeatHeatLevel = if (clamped > 0) 0 else next.passengerSeatHeatLevel,
            )
        }
        if (passengerHeat != null && !isFieldProtectedLocked(HvacFeedbackField.PASSENGER_HEAT, now)) {
            val clamped = passengerHeat.coerceIn(XingruiVehicleActuator.SEAT_LEVEL_MIN, XingruiVehicleActuator.SEAT_LEVEL_MAX)
            next = next.copy(
                passengerSeatHeatLevel = clamped,
                passengerSeatVentLevel = if (clamped > 0) 0 else next.passengerSeatVentLevel,
            )
        }

        if (next == cur) {
            false
        } else {
            _state.value = next
            true
        }
    }

    private fun markLocalWriteLocked(vararg fields: HvacFeedbackField) {
        val now = nowMillis()
        for (field in fields) {
            localWriteTimestampsMs[field] = now
        }
    }

    private fun isFieldProtectedLocked(field: HvacFeedbackField, now: Long): Boolean {
        val writtenAt = localWriteTimestampsMs[field] ?: return false
        val elapsed = now - writtenAt
        return elapsed in 0L until LOCAL_WRITE_OPTIMISTIC_GUARD_MS
    }

    /** 供外部传感器（如 322964416 监听回读）同步当前门窗开度，不发送写指令。 */
    fun syncObservedWindowState(
        fl: Int? = null,
        fr: Int? = null,
        rl: Int? = null,
        rr: Int? = null,
        sunroof: Int? = null,
        sunshade: Int? = null,
    ) = synchronized(lock) {
        val anyValid = fl != null || fr != null || rl != null || rr != null || sunroof != null || sunshade != null
        updateStateLocked { cur ->
            cur.copy(
                windowSignalObserved = cur.windowSignalObserved || anyValid,
                windowFlPercent = fl?.coerceIn(0, 100) ?: cur.windowFlPercent,
                windowFrPercent = fr?.coerceIn(0, 100) ?: cur.windowFrPercent,
                windowRlPercent = rl?.coerceIn(0, 100) ?: cur.windowRlPercent,
                windowRrPercent = rr?.coerceIn(0, 100) ?: cur.windowRrPercent,
                sunroofPercent = sunroof?.coerceIn(0, 100) ?: cur.sunroofPercent,
                sunshadePercent = sunshade?.coerceIn(0, 100) ?: cur.sunshadePercent,
            )
        }
    }

    // ==================== 7. 自动亮度、深浅环境感知（近光灯 554832896 + 光照探针）与极暗柔光蒙层 ====================

    fun setAutoBrightnessEnabled(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(autoBrightnessEnabled = enabled) }
        updateStateLocked {
            it.copy(
                autoBrightnessEnabled = enabled,
                lastStatusBanner = if (enabled) "已开启自动亮度与日夜联动" else "已切换手动屏幕亮度",
            )
        }
    }

    fun setScreenBrightnessPercent(percent: Int) = synchronized(lock) {
        val clamped = percent.coerceIn(
            ClimatePreferences.MIN_SCREEN_BRIGHTNESS_PERCENT,
            ClimatePreferences.MAX_SCREEN_BRIGHTNESS_PERCENT,
        )
        updatePrefsLocked { it.copy(screenBrightnessPercent = clamped, autoBrightnessEnabled = false) }
        updateStateLocked {
            it.copy(
                screenBrightnessPercent = clamped,
                autoBrightnessEnabled = false,
            )
        }
    }

    fun onAmbientNightEnvironmentChanged(
        isNight: Boolean,
        suggestedBrightnessPercent: Int? = null,
    ) = synchronized(lock) {
        val nextBright = if (prefs.autoBrightnessEnabled) {
            (suggestedBrightnessPercent ?: if (isNight) 38 else 82).coerceIn(
                ClimatePreferences.MIN_SCREEN_BRIGHTNESS_PERCENT,
                ClimatePreferences.MAX_SCREEN_BRIGHTNESS_PERCENT,
            )
        } else {
            _state.value.screenBrightnessPercent
        }
        updateStateLocked {
            it.copy(
                isNightEnvironment = isNight,
                screenBrightnessPercent = nextBright,
            )
        }
    }

    fun setNightEyeShieldEnabled(enabled: Boolean) = synchronized(lock) {
        updatePrefsLocked { it.copy(nightEyeShieldEnabled = enabled) }
        updateStateLocked {
            it.copy(
                nightEyeShieldEnabled = enabled,
                lastStatusBanner = if (enabled) {
                    "深夜极暗护眼蒙层已开（压暗 ${it.nightEyeShieldDimPercent}%）"
                } else {
                    "深夜极暗护眼蒙层已关"
                },
            )
        }
    }

    fun setNightEyeShieldDimPercent(percent: Int) = synchronized(lock) {
        val clamped = percent.coerceIn(
            ClimatePreferences.MIN_NIGHT_SHIELD_DIM_PERCENT,
            ClimatePreferences.MAX_NIGHT_SHIELD_DIM_PERCENT,
        )
        updatePrefsLocked { it.copy(nightEyeShieldDimPercent = clamped) }
        updateStateLocked { it.copy(nightEyeShieldDimPercent = clamped) }
    }

    // ==================== 8. 通话自动降空调风噪（成对状态复位） ====================

    fun onCallStateChanged(inCall: Boolean) = synchronized(lock) {
        if (inCall) {
            val currentFan = _state.value.fanSpeed
            if (preCallFanSpeed == null && currentFan >= CALL_QUIET_TRIGGER_FAN_SPEED) {
                val res = actuator.setFanSpeed(CALL_QUIET_TARGET_FAN_SPEED)
                if (res.isApplied) {
                    preCallFanSpeed = currentFan
                    updateStateLocked {
                        it.copy(
                            fanSpeed = CALL_QUIET_TARGET_FAN_SPEED,
                            lastStatusBanner = "通话中已自动降风量至 $CALL_QUIET_TARGET_FAN_SPEED 档降噪",
                        )
                    }
                }
            }
        } else {
            val restoreFan = preCallFanSpeed ?: return@synchronized
            preCallFanSpeed = null
            val res = actuator.setFanSpeed(restoreFan, urgentReset = true)
            if (res.isApplied) {
                updateStateLocked {
                    it.copy(
                        fanSpeed = restoreFan,
                        lastStatusBanner = "通话结束，风量已恢复至 $restoreFan 档",
                    )
                }
            }
        }
    }

    // ==================== 9. 确定性时间步进与 STRMODE 熄火强制复位 ====================

    /**
     * 推进所有限时状态机（15 分钟座椅降档 / 60 秒冷车暖风切换 / 10 分钟后视镜烘干 / 40 分钟巡航换氧）。
     * 由宿主前台协程每秒或每 5 秒轻调用一次，熄火 STRMODE 自动停止，零 WakeLock。
     */
    fun tick() = synchronized(lock) {
        val now = nowMillis()

        // 1) 座椅启动自动 2 档 -> 15 分钟自动降回 1 档
        seatStepDownAtMs?.let { deadline ->
            if (now >= deadline) {
                seatStepDownAtMs = null
                var newDrvVent = _state.value.driverSeatVentLevel
                var newDrvHeat = _state.value.driverSeatHeatLevel
                var newPaxVent = _state.value.passengerSeatVentLevel
                var newPaxHeat = _state.value.passengerSeatHeatLevel
                var steppedDown = false

                if (driverSeatAutoAppliedKind == AutoSeatKind.VENT && newDrvVent >= 2) {
                    if (actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, 1).isApplied) {
                        newDrvVent = 1
                        steppedDown = true
                    }
                } else if (driverSeatAutoAppliedKind == AutoSeatKind.HEAT && newDrvHeat >= 2) {
                    if (actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.DRIVER, 1).isApplied) {
                        newDrvHeat = 1
                        steppedDown = true
                    }
                }
                if (passengerSeatAutoAppliedKind == AutoSeatKind.VENT && newPaxVent >= 2) {
                    if (actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.PASSENGER, 1).isApplied) {
                        newPaxVent = 1
                        steppedDown = true
                    }
                } else if (passengerSeatAutoAppliedKind == AutoSeatKind.HEAT && newPaxHeat >= 2) {
                    if (actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, 1).isApplied) {
                        newPaxHeat = 1
                        steppedDown = true
                    }
                }
                driverSeatAutoAppliedKind = null
                passengerSeatAutoAppliedKind = null
                if (steppedDown) {
                    updateStateLocked {
                        it.copy(
                            driverSeatVentLevel = newDrvVent,
                            driverSeatHeatLevel = newDrvHeat,
                            passengerSeatVentLevel = newPaxVent,
                            passengerSeatHeatLevel = newPaxHeat,
                            lastStatusBanner = "座椅自动舒适已运行 15 分钟，已平滑降至 1 档",
                        )
                    }
                }
            }
        }

        // 2) 「暖风护玻璃」冷车 60s A/C 除湿 -> 平滑切 25.0°C 关 A/C 暖风
        warmDefogSwitchAtMs?.let { switchAt ->
            if (now >= switchAt) {
                warmDefogSwitchAtMs = null
                applyWarmGlassDefogHardwareLocked()
                updateStateLocked {
                    it.copy(
                        driverTempC = WARM_DEFOG_TEMP_C,
                        passengerTempC = if (it.dualZoneSync) WARM_DEFOG_TEMP_C else it.passengerTempC,
                        acEnabled = false,
                        recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                        fanDirection = XingruiVehicleActuator.FanDirection.WINDSHIELD,
                        fanSpeed = DEFOG_GENTLE_FAN_SPEED,
                        warmDefogPhase = WarmDefogPhase.WARM_AIR_ACTIVE,
                        warmDefogPreDehumidifyRemainingSec = 0,
                        lastStatusBanner = "60 秒除湿完成，已平滑切入 25.0°C 暖风护玻璃",
                    )
                }
            } else {
                val remSec = ((switchAt - now + 999L) / 1_000L).toInt().coerceAtLeast(1)
                if (_state.value.warmDefogPreDehumidifyRemainingSec != remSec) {
                    updateStateLocked { it.copy(warmDefogPreDehumidifyRemainingSec = remSec) }
                }
            }
        }

        // 3) 中大雨外后视镜电加热 10 分钟倒计时自动关闭
        mirrorHeatAutoOffAtMs?.let { offAt ->
            if (now >= offAt) {
                mirrorHeatAutoOffAtMs = null
                val res = actuator.setMirrorAndRearDefrostHeat(false, urgentReset = true)
                if (res.isApplied) {
                    updateStateLocked {
                        it.copy(
                            mirrorHeatEnabled = false,
                            mirrorHeatRemainingSec = 0,
                            lastStatusBanner = "外后视镜烘干 10 分钟结束，已自动关闭",
                        )
                    }
                }
            } else {
                val remSec = ((offAt - now + 999L) / 1_000L).toInt().coerceAtLeast(1)
                if (_state.value.mirrorHeatRemainingSec != remSec) {
                    updateStateLocked { it.copy(mirrorHeatRemainingSec = remSec) }
                }
            }
        }

        // 4) 畅通巡航满 40 分钟自动切外循环换氧（未开 A/C 为 2 分钟，开 A/C 缩至 60 秒）
        tickCruiseOxygenRefreshLocked(now)
    }

    private fun tickCruiseOxygenRefreshLocked(now: Long) {
        val cur = _state.value
        val prevTick = lastRecircTickAtMs
        lastRecircTickAtMs = now
        if (!prefs.autoRecircStrategyEnabled) return
        if (cur.currentGear == VehicleGear.PARK || cur.activeDefogPreset != DefogPreset.NONE) {
            return
        }

        // 若正在换氧，检查是否到期恢复内循环
        oxygenRefreshEndsAtMs?.let { endAt ->
            if (now >= endAt) {
                oxygenRefreshEndsAtMs = null
                smoothCruiseInnerAccumMs = 0L
                if (!userOverrodeRecircInCruise) {
                    val res = actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.INNER)
                    if (res.isApplied) {
                        markLocalWriteLocked(HvacFeedbackField.RECIRC)
                        updateStateLocked {
                            it.copy(
                                recirculationMode = XingruiVehicleActuator.RecirculationMode.INNER,
                                oxygenRefreshActive = false,
                                lastStatusBanner = "巡航换氧完成，已切回内循环",
                            )
                        }
                    }
                } else {
                    updateStateLocked { it.copy(oxygenRefreshActive = false) }
                }
            }
            return
        }

        // 畅通巡航（>= 20 km/h）且处于内循环时累计时长
        if (cur.vehicleSpeedKmh >= TRAFFIC_JAM_SPEED_KMH &&
            cur.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER &&
            prevTick != null
        ) {
            val delta = (now - prevTick).coerceAtLeast(0L)
            smoothCruiseInnerAccumMs += delta
            if (smoothCruiseInnerAccumMs >= CRUISE_OXYGEN_INTERVAL_MS) {
                val durationMs = if (cur.acEnabled) {
                    CRUISE_OXYGEN_DURATION_AC_ON_MS
                } else {
                    CRUISE_OXYGEN_DURATION_AC_OFF_MS
                }
                val res = actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.OUTER)
                if (res.isApplied) {
                    markLocalWriteLocked(HvacFeedbackField.RECIRC)
                    smoothCruiseInnerAccumMs = 0L
                    oxygenRefreshEndsAtMs = now + durationMs
                    val labelSec = (durationMs / 1_000L).toInt()
                    updateStateLocked {
                        it.copy(
                            recirculationMode = XingruiVehicleActuator.RecirculationMode.OUTER,
                            oxygenRefreshActive = true,
                            lastStatusBanner = "畅通巡航满 40 分钟，已自动切外循环换氧（${labelSec} 秒）",
                        )
                    }
                }
            }
        }
    }

    /**
     * STRMODE 真实熄火断电前强制安全收口（<= 100ms 同步完成）：
     * - 强制关闭前后雾灯（防忘关馈电）；
     * - 强制关闭外后视镜电加热；
     * - 若开启「老家异味驻车锁」，确认熄火前锁死内循环挡板；
     * - 清空本周期一次性标记与全部定时器。
     */
    fun onStrSleepShutdown() = synchronized(lock) {
        if (_state.value.fogLightsEnabled || fogLightsOwnedByApp) {
            actuator.setFogLightsEnabled(false, urgentReset = true)
            fogLightsOwnedByApp = false
        }
        if (_state.value.mirrorHeatEnabled || mirrorHeatAutoOffAtMs != null) {
            actuator.setMirrorAndRearDefrostHeat(false, urgentReset = true)
        }
        if (prefs.hometownOdorLockRecircInPark) {
            actuator.setRecirculation(XingruiVehicleActuator.RecirculationMode.INNER, urgentReset = true)
        }
        preCallFanSpeed?.let { prevFan ->
            actuator.setFanSpeed(prevFan, urgentReset = true)
            preCallFanSpeed = null
        }

        ignitionDriveModeRestoredThisCycle = false
        startAutoSeatAppliedThisCycle = false
        driverSeatAutoAppliedKind = null
        passengerSeatAutoAppliedKind = null
        seatStepDownAtMs = null
        passengerSuspendedVentLevel = 0
        passengerSuspendedHeatLevel = 0
        warmDefogSwitchAtMs = null
        mirrorHeatAutoOffAtMs = null
        mirrorHeatTriggeredThisHeavyRain = false
        rainWindowCloseTriggeredThisStorm = false
        lastRecircTickAtMs = null
        smoothCruiseInnerAccumMs = 0L
        oxygenRefreshEndsAtMs = null
        userOverrodeRecircInCruise = false
        localWriteTimestampsMs.clear()

        updateStateLocked {
            it.copy(
                fogLightsEnabled = false,
                mirrorHeatEnabled = false,
                mirrorHeatRemainingSec = 0,
                activeDefogPreset = DefogPreset.NONE,
                warmDefogPhase = WarmDefogPhase.IDLE,
                warmDefogPreDehumidifyRemainingSec = 0,
                oxygenRefreshActive = false,
                recirculationMode = if (prefs.hometownOdorLockRecircInPark) {
                    XingruiVehicleActuator.RecirculationMode.INNER
                } else {
                    it.recirculationMode
                },
            )
        }
    }

    override fun close() {
        onStrSleepShutdown()
        actuator.close()
    }

    private fun updatePrefsLocked(transform: (ClimatePreferences) -> ClimatePreferences) {
        prefs = transform(prefs).normalized()
        prefsStore.save(prefs)
    }

    private fun updateStateLocked(transform: (ClimateCockpitState) -> ClimateCockpitState) {
        _state.value = transform(_state.value)
    }

    private fun formatOneDecimal(value: Float): String = String.format(Locale.US, "%.1f", value)

    companion object {
        const val HOT_CABIN_THRESHOLD_C = 30.0f
        const val COLD_CABIN_THRESHOLD_C = 8.0f
        const val SEAT_AUTO_STEP_DOWN_MS = 15L * 60_000L

        const val SILENT_DEFOG_TEMP_C = 24.0f
        const val WARM_DEFOG_TEMP_C = 25.0f
        const val DEFOG_GENTLE_FAN_SPEED = 2
        const val COLD_ENGINE_OIL_THRESHOLD_C = 45.0f
        const val COLD_WARM_DEFOG_AC_PREHEAT_MS = 60_000L

        const val MIRROR_HEAT_AUTO_OFF_MS = 10L * 60_000L
        const val MICRO_VENTILATION_PERCENT = 15

        const val TRAFFIC_JAM_SPEED_KMH = 20.0f
        const val CRUISE_OXYGEN_INTERVAL_MS = 40L * 60_000L
        const val CRUISE_OXYGEN_DURATION_AC_OFF_MS = 2L * 60_000L
        const val CRUISE_OXYGEN_DURATION_AC_ON_MS = 60_000L

        const val CALL_QUIET_TRIGGER_FAN_SPEED = 3
        const val CALL_QUIET_TARGET_FAN_SPEED = 2
        const val LOCAL_WRITE_OPTIMISTIC_GUARD_MS = 1_500L

        const val ADAPT_SEAT_OCCUPANCY_PRIMARY = 356518832
        const val ADAPT_SEAT_OCCUPANCY_PASSENGER = 759237888
        const val OCCUPANCY_PRIMARY_OCCUPIED_VALUE = 2110210
        const val OCCUPANCY_PASSENGER_OCCUPIED_VALUE = 2
        const val OCCUPANCY_PASSENGER_EMPTY_VALUE = 1

        /** 解析 E02 座椅重力感应双 ID 原始值。 */
        fun decodeSeatOccupancy(adaptApiId: Int, rawValue: Int): Boolean? = when (adaptApiId) {
            ADAPT_SEAT_OCCUPANCY_PASSENGER -> when (rawValue) {
                OCCUPANCY_PASSENGER_OCCUPIED_VALUE -> true
                OCCUPANCY_PASSENGER_EMPTY_VALUE, 0 -> false
                else -> null
            }
            ADAPT_SEAT_OCCUPANCY_PRIMARY -> when (rawValue) {
                OCCUPANCY_PRIMARY_OCCUPIED_VALUE -> true
                0, 1 -> false
                else -> null
            }
            else -> null
        }
    }
}
