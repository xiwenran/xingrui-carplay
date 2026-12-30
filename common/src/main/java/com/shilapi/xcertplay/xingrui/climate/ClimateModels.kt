package com.shilapi.xcertplay.xingrui.climate

import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator

/**
 * 车辆挡位（对齐 E02 289408001 与 VHAL 0x11400401：1=N, 2=R, 4=P, 8=D）。
 */
enum class VehicleGear(val rawCode: Int, val label: String) {
    UNKNOWN(0, "未知"),
    NEUTRAL(1, "N"),
    REVERSE(2, "R"),
    PARK(4, "P"),
    DRIVE(8, "D"),
    ;

    companion object {
        fun fromRawCode(code: Int): VehicleGear =
            entries.firstOrNull { it.rawCode == code } ?: UNKNOWN
    }
}

/** 当前激活的除雾/雨雾场景预设。 */
enum class DefogPreset(val label: String) {
    NONE("未开启"),
    SILENT_FAST_DEFOG("静音速除雾"),
    WARM_GLASS_DEFOG("暖风护玻璃"),
    RAIN_FOG_ESCORT("雨雾护航"),
}

/** 「暖风护玻璃」冷车分阶段除湿状态。 */
enum class WarmDefogPhase(val label: String) {
    IDLE("待机"),
    COLD_AC_PRE_DEHUMIDIFY("冷车 60s A/C 先除湿"),
    WARM_AIR_ACTIVE("25°C 暖风护玻璃"),
}

/** 抽屉分组标签页（面向 14.6" 1920x1080 宽屏盲操零深滚动）。 */
enum class ClimateDrawerTab(val title: String) {
    HVAC_SEAT("空调与座椅"),
    DEFOG_WEATHER("除雾与雨雾"),
    WINDOWS_SHIELD("门窗与护眼"),
}

/** 持久化舒适车控用户偏好（可在设置或抽屉内即时调整）。 */
data class ClimatePreferences(
    val preferredDriveMode: XingruiVehicleActuator.DriveMode = XingruiVehicleActuator.DriveMode.COMFORT,
    val autoRestoreDriveModeOnIgnition: Boolean = false,
    val driveModeCalibration: XingruiVehicleActuator.DriveModeCalibration =
        XingruiVehicleActuator.DriveModeCalibration.DEFAULT,
    val autoSeatComfortOnStart: Boolean = true,
    val autoPassengerSeatOffWhenEmpty: Boolean = true,
    val autoMirrorHeatOnHeavyRain: Boolean = true,
    val autoCloseWindowsOnRain: Boolean = true,
    val autoRecircStrategyEnabled: Boolean = true,
    val hometownOdorLockRecircInPark: Boolean = false,
    val nightEyeShieldEnabled: Boolean = false,
    val nightEyeShieldDimPercent: Int = DEFAULT_NIGHT_SHIELD_DIM_PERCENT,
    val autoBrightnessEnabled: Boolean = true,
    val screenBrightnessPercent: Int = DEFAULT_SCREEN_BRIGHTNESS_PERCENT,
    val defaultSeatVentLevel: Int = DEFAULT_SEAT_VENT_LEVEL,
    val defaultSeatVentTempC: Float = DEFAULT_SEAT_VENT_TEMP_C,
    val defaultSeatHeatLevel: Int = DEFAULT_SEAT_HEAT_LEVEL,
    val defaultSeatHeatTempC: Float = DEFAULT_SEAT_HEAT_TEMP_C,
    val seatPresetLinkTempEnabled: Boolean = false,
) {
    fun normalized(): ClimatePreferences = copy(
        nightEyeShieldDimPercent = nightEyeShieldDimPercent.coerceIn(
            MIN_NIGHT_SHIELD_DIM_PERCENT,
            MAX_NIGHT_SHIELD_DIM_PERCENT,
        ),
        screenBrightnessPercent = screenBrightnessPercent.coerceIn(
            MIN_SCREEN_BRIGHTNESS_PERCENT,
            MAX_SCREEN_BRIGHTNESS_PERCENT,
        ),
        defaultSeatVentLevel = defaultSeatVentLevel.coerceIn(1, 3),
        defaultSeatVentTempC = (((defaultSeatVentTempC * 2f).toInt() / 2f)).coerceIn(16.0f, 32.0f),
        defaultSeatHeatLevel = defaultSeatHeatLevel.coerceIn(1, 3),
        defaultSeatHeatTempC = (((defaultSeatHeatTempC * 2f).toInt() / 2f)).coerceIn(16.0f, 32.0f),
    )

    companion object {
        const val MIN_NIGHT_SHIELD_DIM_PERCENT = 15
        const val MAX_NIGHT_SHIELD_DIM_PERCENT = 65
        const val DEFAULT_NIGHT_SHIELD_DIM_PERCENT = 35
        const val MIN_SCREEN_BRIGHTNESS_PERCENT = 10
        const val MAX_SCREEN_BRIGHTNESS_PERCENT = 100
        const val DEFAULT_SCREEN_BRIGHTNESS_PERCENT = 75
        const val DEFAULT_SEAT_VENT_LEVEL = 2
        const val DEFAULT_SEAT_VENT_TEMP_C = 23.0f
        const val DEFAULT_SEAT_HEAT_LEVEL = 2
        const val DEFAULT_SEAT_HEAT_TEMP_C = 26.0f
    }
}

/** 车控抽屉与微胶囊实时状态快照（全不可变 data class，避免 Compose 误重组）。 */
data class ClimateCockpitState(
    // 驾驶模式
    val driveMode: XingruiVehicleActuator.DriveMode = XingruiVehicleActuator.DriveMode.COMFORT,
    val preferredDriveMode: XingruiVehicleActuator.DriveMode = XingruiVehicleActuator.DriveMode.COMFORT,
    val autoRestoreDriveModeOnIgnition: Boolean = false,
    // 双区空调（默认未知/关闭，仅在读取原车真实开机态或用户显式操作后置 true，避免误开空调）
    val hvacPowerOn: Boolean = false,
    val acEnabled: Boolean = false,
    val dualZoneSync: Boolean = true,
    val driverTempC: Float = 24.0f,
    val passengerTempC: Float = 24.0f,
    val fanSpeed: Int = 0,
    val fanDirection: XingruiVehicleActuator.FanDirection = XingruiVehicleActuator.FanDirection.FACE,
    val recirculationMode: XingruiVehicleActuator.RecirculationMode =
        XingruiVehicleActuator.RecirculationMode.INNER,
    // 座椅冷暖与重力感应（含一键默认档位与联动温度预设）
    val driverSeatVentLevel: Int = 0,
    val driverSeatHeatLevel: Int = 0,
    val passengerSeatVentLevel: Int = 0,
    val passengerSeatHeatLevel: Int = 0,
    val passengerOccupied: Boolean? = null,
    val defaultSeatVentLevel: Int = ClimatePreferences.DEFAULT_SEAT_VENT_LEVEL,
    val defaultSeatVentTempC: Float = ClimatePreferences.DEFAULT_SEAT_VENT_TEMP_C,
    val defaultSeatHeatLevel: Int = ClimatePreferences.DEFAULT_SEAT_HEAT_LEVEL,
    val defaultSeatHeatTempC: Float = ClimatePreferences.DEFAULT_SEAT_HEAT_TEMP_C,
    val seatPresetLinkTempEnabled: Boolean = false,
    val cabinTempC: Float? = null,
    val outsideTempC: Float? = null,
    val engineOilTempC: Float? = null,
    // 双静音除雾、雨雾护航与后视镜烘干
    val activeDefogPreset: DefogPreset = DefogPreset.NONE,
    val warmDefogPhase: WarmDefogPhase = WarmDefogPhase.IDLE,
    val warmDefogPreDehumidifyRemainingSec: Int = 0,
    val fogLightsEnabled: Boolean = false,
    val mirrorHeatEnabled: Boolean = false,
    val mirrorHeatRemainingSec: Int = 0,
    val rainLevel: Int = 0,
    // 行驶与内外循环策略
    val vehicleSpeedKmh: Float = 0f,
    val currentGear: VehicleGear = VehicleGear.PARK,
    val oxygenRefreshActive: Boolean = false,
    val hometownOdorLockRecircInPark: Boolean = false,
    val autoMirrorHeatOnHeavyRain: Boolean = true,
    val autoCloseWindowsOnRain: Boolean = true,
    val autoSeatComfortOnStart: Boolean = true,
    val autoPassengerSeatOffWhenEmpty: Boolean = true,
    val autoRecircStrategyEnabled: Boolean = true,
    // 四窗、天窗、遮阳帘、儿童锁与后视镜折叠
    val windowSignalObserved: Boolean = false,
    val windowFlPercent: Int = 0,
    val windowFrPercent: Int = 0,
    val windowRlPercent: Int = 0,
    val windowRrPercent: Int = 0,
    val sunroofPercent: Int = 0,
    val sunroofTilted: Boolean = false,
    val sunshadePercent: Int = 0,
    val rearChildWindowLocked: Boolean = false,
    val mirrorFolded: Boolean = false,
    // 自动亮度、深浅环境感知与深夜极暗柔光蒙层
    val autoBrightnessEnabled: Boolean = true,
    val screenBrightnessPercent: Int = ClimatePreferences.DEFAULT_SCREEN_BRIGHTNESS_PERCENT,
    val isNightEnvironment: Boolean = false,
    val nightEyeShieldEnabled: Boolean = false,
    val nightEyeShieldDimPercent: Int = ClimatePreferences.DEFAULT_NIGHT_SHIELD_DIM_PERCENT,
    // 最近一次执行反馈提示
    val lastStatusBanner: String? = null,
) {
    /** 供边缘微胶囊展示的精简摘要，例如 "24.0° · 风2 · 舒适" 或 "空调已关 · 舒适"。 */
    fun formatCapsuleSummary(): String =
        if (!hvacPowerOn || fanSpeed <= 0) {
            "空调已关 · ${driveMode.label}"
        } else {
            "${XingruiVehicleActuator.formatTemp(driverTempC).removeSuffix("C")} · 风$fanSpeed · ${driveMode.label}"
        }

    fun hasWindshieldVent(): Boolean = (fanDirection.e02Code and 4) != 0
    fun hasFaceVent(): Boolean = (fanDirection.e02Code and 1) != 0
    fun hasFootVent(): Boolean = (fanDirection.e02Code and 2) != 0

    fun allWindowsAndRoofClosed(): Boolean =
        windowFlPercent == 0 &&
            windowFrPercent == 0 &&
            windowRlPercent == 0 &&
            windowRrPercent == 0 &&
            sunroofPercent == 0 &&
            !sunroofTilted
}

/** 抽屉 UI 回调集合（解耦 Compose 视图与 Controller，方便预览与宿主装配）。 */
data class ClimateDrawerActions(
    val onSelectDriveMode: (XingruiVehicleActuator.DriveMode) -> Unit = {},
    val onToggleAutoRestoreDriveMode: (Boolean) -> Unit = {},
    val onSetPreferredDriveMode: (XingruiVehicleActuator.DriveMode) -> Unit = {},
    val onSetDriverTemp: (Float) -> Unit = {},
    val onSetPassengerTemp: (Float) -> Unit = {},
    val onToggleDualZoneSync: (Boolean) -> Unit = {},
    val onSetFanSpeed: (Int) -> Unit = {},
    val onSetFanDirection: (XingruiVehicleActuator.FanDirection) -> Unit = {},
    val onToggleFanDirectionBit: (Int) -> Unit = {},
    val onToggleFrontDefog: () -> Unit = {},
    val onToggleAc: (Boolean) -> Unit = {},
    val onSetRecirculation: (XingruiVehicleActuator.RecirculationMode) -> Unit = {},
    val onToggleHometownOdorLock: (Boolean) -> Unit = {},
    val onSetDriverSeatVent: (Int) -> Unit = {},
    val onSetDriverSeatHeat: (Int) -> Unit = {},
    val onSetPassengerSeatVent: (Int) -> Unit = {},
    val onSetPassengerSeatHeat: (Int) -> Unit = {},
    val onActivateSilentFastDefog: () -> Unit = {},
    val onActivateWarmGlassDefog: () -> Unit = {},
    val onToggleRainFogEscort: (Boolean) -> Unit = {},
    val onToggleMirrorHeat: (Boolean) -> Unit = {},
    val onToggleAutoMirrorHeatOnRain: (Boolean) -> Unit = {},
    val onToggleAutoCloseWindowsOnRain: (Boolean) -> Unit = {},
    val onSetWindowPosition: (XingruiVehicleActuator.WindowZone, Int) -> Unit = { _, _ -> },
    val onApplyMicroVentilation15: () -> Unit = {},
    val onCloseAllWindows: () -> Unit = {},
    val onTiltSunroof: (Boolean) -> Unit = {},
    val onOpenSunroofFull: () -> Unit = {},
    val onCloseSunroofFull: () -> Unit = {},
    val onSetSunroofPercent: (Int) -> Unit = {},
    val onSetSunshadePercent: (Int) -> Unit = {},
    val onToggleChildWindowLock: (Boolean) -> Unit = {},
    val onToggleMirrorFold: (Boolean) -> Unit = {},
    val onToggleNightEyeShield: (Boolean) -> Unit = {},
    val onSetNightEyeShieldDimPercent: (Int) -> Unit = {},
    val onToggleAutoBrightness: (Boolean) -> Unit = {},
    val onSetScreenBrightnessPercent: (Int) -> Unit = {},
    val onToggleAutoSeatComfort: (Boolean) -> Unit = {},
    val onToggleAutoRecircStrategy: (Boolean) -> Unit = {},
    val onQuickToggleSeatVentPreset: () -> Unit = {},
    val onQuickToggleSeatHeatPreset: () -> Unit = {},
    val onSetSeatPresetLinkTempEnabled: (Boolean) -> Unit = {},
    val onSetDefaultSeatVentPreset: (level: Int, tempC: Float) -> Unit = { _, _ -> },
    val onSetDefaultSeatHeatPreset: (level: Int, tempC: Float) -> Unit = { _, _ -> },
)
