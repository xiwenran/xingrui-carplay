package com.shilapi.xcertplay.xingrui.climate

import android.content.Context
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator

interface ClimatePreferencesStore {
    fun load(): ClimatePreferences
    fun save(prefs: ClimatePreferences)
}

/** 内存存储实现（供纯 JVM 单测与无状态预览使用）。 */
class InMemoryClimatePreferencesStore(
    initial: ClimatePreferences = ClimatePreferences(),
) : ClimatePreferencesStore {
    @Volatile
    private var cached: ClimatePreferences = initial.normalized()

    override fun load(): ClimatePreferences = cached

    override fun save(prefs: ClimatePreferences) {
        cached = prefs.normalized()
    }
}

/** 车机端 SharedPreferences 轻量持久化（独立文件名，不触碰上游或 XingruiPreset）。 */
class SharedPreferencesClimateStore(context: Context) : ClimatePreferencesStore {
    private val sharedPrefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): ClimatePreferences {
        val preferredModeName = sharedPrefs.getString(
            KEY_PREFERRED_DRIVE_MODE,
            XingruiVehicleActuator.DriveMode.COMFORT.name,
        )
        val preferredMode = XingruiVehicleActuator.DriveMode.entries.firstOrNull {
            it.name == preferredModeName
        } ?: XingruiVehicleActuator.DriveMode.COMFORT

        val e02Migrated = sharedPrefs.getBoolean(KEY_CALIB_E02_ADAPT_V032_MIGRATED, false)
        val calib = if (!e02Migrated) {
            val verified = XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT
            sharedPrefs.edit()
                .putInt(KEY_CALIB_ECO, verified.ecoValue)
                .putInt(KEY_CALIB_COMFORT, verified.comfortValue)
                .putInt(KEY_CALIB_SPORT, verified.sportValue)
                .putInt(KEY_CALIB_SMART, verified.smartValue)
                .putBoolean(KEY_CALIB_VERIFIED, true)
                .putBoolean(KEY_CALIB_USE_ADAPT, true)
                .putBoolean(KEY_CALIB_E02_ADAPT_V032_MIGRATED, true)
                .apply()
            verified
        } else {
            runCatching {
                val eco = sharedPrefs.getInt(KEY_CALIB_ECO, XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT.ecoValue)
                val comfort = sharedPrefs.getInt(KEY_CALIB_COMFORT, XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT.comfortValue)
                val sport = sharedPrefs.getInt(KEY_CALIB_SPORT, XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT.sportValue)
                val smart = sharedPrefs.getInt(KEY_CALIB_SMART, XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT.smartValue)
                val isOfficialAdaptSet = setOf(eco, comfort, sport, smart) ==
                    XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT.allowedValues
                XingruiVehicleActuator.DriveModeCalibration(
                    ecoValue = eco,
                    comfortValue = comfort,
                    sportValue = sport,
                    smartValue = smart,
                    verifiedOnVehicle = sharedPrefs.getBoolean(KEY_CALIB_VERIFIED, isOfficialAdaptSet),
                    useAdaptDriveModeSelect = sharedPrefs.getBoolean(KEY_CALIB_USE_ADAPT, isOfficialAdaptSet),
                )
            }.getOrDefault(XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT)
        }

        if (sharedPrefs.getBoolean(KEY_AUTO_RESTORE_DRIVE_MODE, false)) {
            sharedPrefs.edit().putBoolean(KEY_AUTO_RESTORE_DRIVE_MODE, false).apply()
        }
        val seatLinkMigrated = sharedPrefs.getBoolean(KEY_SEAT_LINK_TEMP_V035_MIGRATED, false)
        val seatPresetLinkTemp = if (!seatLinkMigrated) {
            sharedPrefs.edit()
                .putBoolean(KEY_SEAT_PRESET_LINK_TEMP, false)
                .putBoolean(KEY_SEAT_LINK_TEMP_V035_MIGRATED, true)
                .apply()
            false
        } else {
            sharedPrefs.getBoolean(KEY_SEAT_PRESET_LINK_TEMP, false)
        }

        return ClimatePreferences(
            preferredDriveMode = preferredMode,
            autoRestoreDriveModeOnIgnition = false,
            driveModeCalibration = calib,
            autoSeatComfortOnStart = sharedPrefs.getBoolean(KEY_AUTO_SEAT_COMFORT_START, true),
            autoPassengerSeatOffWhenEmpty = sharedPrefs.getBoolean(KEY_AUTO_PASSENGER_SEAT_EMPTY_OFF, true),
            autoMirrorHeatOnHeavyRain = sharedPrefs.getBoolean(KEY_AUTO_MIRROR_HEAT_RAIN, true),
            autoCloseWindowsOnRain = sharedPrefs.getBoolean(KEY_AUTO_CLOSE_WINDOWS_RAIN, true),
            autoRecircStrategyEnabled = sharedPrefs.getBoolean(KEY_AUTO_RECIRC_STRATEGY, true),
            hometownOdorLockRecircInPark = sharedPrefs.getBoolean(KEY_HOMETOWN_ODOR_LOCK_RECIRC, false),
            nightEyeShieldEnabled = sharedPrefs.getBoolean(KEY_NIGHT_EYE_SHIELD_ENABLED, false),
            nightEyeShieldDimPercent = sharedPrefs.getInt(
                KEY_NIGHT_EYE_SHIELD_DIM_PERCENT,
                ClimatePreferences.DEFAULT_NIGHT_SHIELD_DIM_PERCENT,
            ),
            autoBrightnessEnabled = sharedPrefs.getBoolean(KEY_AUTO_BRIGHTNESS_ENABLED, true),
            screenBrightnessPercent = sharedPrefs.getInt(
                KEY_SCREEN_BRIGHTNESS_PERCENT,
                ClimatePreferences.DEFAULT_SCREEN_BRIGHTNESS_PERCENT,
            ),
            defaultSeatVentLevel = sharedPrefs.getInt(
                KEY_DEFAULT_SEAT_VENT_LEVEL,
                ClimatePreferences.DEFAULT_SEAT_VENT_LEVEL,
            ),
            defaultSeatVentTempC = sharedPrefs.getFloat(
                KEY_DEFAULT_SEAT_VENT_TEMP_C,
                ClimatePreferences.DEFAULT_SEAT_VENT_TEMP_C,
            ),
            defaultSeatHeatLevel = sharedPrefs.getInt(
                KEY_DEFAULT_SEAT_HEAT_LEVEL,
                ClimatePreferences.DEFAULT_SEAT_HEAT_LEVEL,
            ),
            defaultSeatHeatTempC = sharedPrefs.getFloat(
                KEY_DEFAULT_SEAT_HEAT_TEMP_C,
                ClimatePreferences.DEFAULT_SEAT_HEAT_TEMP_C,
            ),
            seatPresetLinkTempEnabled = seatPresetLinkTemp,
        ).normalized()
    }

    override fun save(prefs: ClimatePreferences) {
        val norm = prefs.normalized()
        sharedPrefs.edit()
            .putString(KEY_PREFERRED_DRIVE_MODE, norm.preferredDriveMode.name)
            .putBoolean(KEY_AUTO_RESTORE_DRIVE_MODE, false)
            .putInt(KEY_CALIB_ECO, norm.driveModeCalibration.ecoValue)
            .putInt(KEY_CALIB_COMFORT, norm.driveModeCalibration.comfortValue)
            .putInt(KEY_CALIB_SPORT, norm.driveModeCalibration.sportValue)
            .putInt(KEY_CALIB_SMART, norm.driveModeCalibration.smartValue)
            .putBoolean(KEY_CALIB_VERIFIED, norm.driveModeCalibration.verifiedOnVehicle)
            .putBoolean(KEY_CALIB_USE_ADAPT, norm.driveModeCalibration.useAdaptDriveModeSelect)
            .putBoolean(KEY_CALIB_E02_ADAPT_V032_MIGRATED, true)
            .putBoolean(KEY_DRIVE_MODE_DEFAULT_OFF_V033_MIGRATED, true)
            .putBoolean(KEY_SEAT_LINK_TEMP_V035_MIGRATED, true)
            .putBoolean(KEY_AUTO_SEAT_COMFORT_START, norm.autoSeatComfortOnStart)
            .putBoolean(KEY_AUTO_PASSENGER_SEAT_EMPTY_OFF, norm.autoPassengerSeatOffWhenEmpty)
            .putBoolean(KEY_AUTO_MIRROR_HEAT_RAIN, norm.autoMirrorHeatOnHeavyRain)
            .putBoolean(KEY_AUTO_CLOSE_WINDOWS_RAIN, norm.autoCloseWindowsOnRain)
            .putBoolean(KEY_AUTO_RECIRC_STRATEGY, norm.autoRecircStrategyEnabled)
            .putBoolean(KEY_HOMETOWN_ODOR_LOCK_RECIRC, norm.hometownOdorLockRecircInPark)
            .putBoolean(KEY_NIGHT_EYE_SHIELD_ENABLED, norm.nightEyeShieldEnabled)
            .putInt(KEY_NIGHT_EYE_SHIELD_DIM_PERCENT, norm.nightEyeShieldDimPercent)
            .putBoolean(KEY_AUTO_BRIGHTNESS_ENABLED, norm.autoBrightnessEnabled)
            .putInt(KEY_SCREEN_BRIGHTNESS_PERCENT, norm.screenBrightnessPercent)
            .putInt(KEY_DEFAULT_SEAT_VENT_LEVEL, norm.defaultSeatVentLevel)
            .putFloat(KEY_DEFAULT_SEAT_VENT_TEMP_C, norm.defaultSeatVentTempC)
            .putInt(KEY_DEFAULT_SEAT_HEAT_LEVEL, norm.defaultSeatHeatLevel)
            .putFloat(KEY_DEFAULT_SEAT_HEAT_TEMP_C, norm.defaultSeatHeatTempC)
            .putBoolean(KEY_SEAT_PRESET_LINK_TEMP, norm.seatPresetLinkTempEnabled)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "xingrui_climate_cockpit_prefs"
        private const val KEY_PREFERRED_DRIVE_MODE = "preferred_drive_mode"
        private const val KEY_AUTO_RESTORE_DRIVE_MODE = "auto_restore_drive_mode"
        private const val KEY_CALIB_ECO = "drive_mode_calib_eco"
        private const val KEY_CALIB_COMFORT = "drive_mode_calib_comfort"
        private const val KEY_CALIB_SPORT = "drive_mode_calib_sport"
        private const val KEY_CALIB_SMART = "drive_mode_calib_smart"
        private const val KEY_CALIB_VERIFIED = "drive_mode_calib_verified"
        private const val KEY_CALIB_USE_ADAPT = "drive_mode_calib_use_adapt"
        private const val KEY_CALIB_E02_ADAPT_V032_MIGRATED = "drive_mode_calib_e02_v032_migrated"
        private const val KEY_DRIVE_MODE_DEFAULT_OFF_V033_MIGRATED = "drive_mode_default_off_v033_migrated"
        private const val KEY_SEAT_LINK_TEMP_V035_MIGRATED = "seat_link_temp_v035_migrated"
        private const val KEY_AUTO_SEAT_COMFORT_START = "auto_seat_comfort_start"
        private const val KEY_AUTO_PASSENGER_SEAT_EMPTY_OFF = "auto_passenger_seat_empty_off"
        private const val KEY_AUTO_MIRROR_HEAT_RAIN = "auto_mirror_heat_rain"
        private const val KEY_AUTO_CLOSE_WINDOWS_RAIN = "auto_close_windows_rain"
        private const val KEY_AUTO_RECIRC_STRATEGY = "auto_recirc_strategy"
        private const val KEY_HOMETOWN_ODOR_LOCK_RECIRC = "hometown_odor_lock_recirc"
        private const val KEY_NIGHT_EYE_SHIELD_ENABLED = "night_eye_shield_enabled"
        private const val KEY_NIGHT_EYE_SHIELD_DIM_PERCENT = "night_eye_shield_dim_percent"
        private const val KEY_AUTO_BRIGHTNESS_ENABLED = "auto_brightness_enabled"
        private const val KEY_SCREEN_BRIGHTNESS_PERCENT = "screen_brightness_percent"
        private const val KEY_DEFAULT_SEAT_VENT_LEVEL = "default_seat_vent_level"
        private const val KEY_DEFAULT_SEAT_VENT_TEMP_C = "default_seat_vent_temp_c"
        private const val KEY_DEFAULT_SEAT_HEAT_LEVEL = "default_seat_heat_level"
        private const val KEY_DEFAULT_SEAT_HEAT_TEMP_C = "default_seat_heat_temp_c"
        private const val KEY_SEAT_PRESET_LINK_TEMP = "seat_preset_link_temp"
    }
}
