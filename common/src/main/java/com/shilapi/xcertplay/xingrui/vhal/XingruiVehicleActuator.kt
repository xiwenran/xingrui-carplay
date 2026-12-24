package com.shilapi.xcertplay.xingrui.vhal

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * 25 款吉利星瑞东方曜 1.5TD 昆仑版真车双通道车控执行器（AdaptAPI ICarFunction × VHAL CarPropertyManager）：
 * 1) 严守白名单写闸门：绝不暴露通用写任意属性入口，转向/制动/油门/转向灯/前大灯/ADAS 域 100% 物理隔离只读；
 * 2) 驾驶模式单枚举四档白名单硬锁：VHAL 0x2140A595 仅允许写入已校准的 4 个合法枚举整数，强制 >= 1000ms 防抖，
 *    若网关受限或写入失败自动优雅拉起原车设置页兜底；
 * 3) 全量舒适域操作强制 >= 300ms 按动作键独立防抖（仅熄火 STRMODE 紧急复位关闭雾灯/后视镜加热允许 urgentReset），
 *    并按「E02 官方合法区间 ∩ 实车 CarPropertyConfig 区间」执行动态硬限幅；
 * 4) 温度强制 15.5~28.5℃ 且 0.5℃ 步进量化、风量 1~9、座椅通风 356517139 / 加热 356517131 (0~3 档及 VHAL 0x1540050B)、
 *    车窗/天窗/遮阳帘 322964416 (0~100%)、天窗起翘 0x21030400、雾灯 0x11400E12、儿童窗锁 0x13200BC4、外后视镜折叠 287312709。
 */
class XingruiVehicleActuator(
    private val transport: VehicleActuatorTransport,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    initialDriveModeCalibration: DriveModeCalibration = DriveModeCalibration.DEFAULT,
) : Closeable {
    constructor(context: Context) : this(E02DualChannelTransport(context.applicationContext))

    enum class DriveMode(val label: String) {
        ECO("经济"),
        COMFORT("舒适"),
        SPORT("运动"),
        SMART("智能"),
    }

    enum class FanDirection(val e02Code: Int, val label: String) {
        FACE(1, "吹面"),
        FOOT(2, "吹脚"),
        FACE_FOOT(3, "面+脚"),
        WINDSHIELD(4, "吹窗"),
        FACE_WINDSHIELD(5, "面+窗"),
        FOOT_WINDSHIELD(6, "脚+窗"),
        ALL(7, "全吹"),
        ;

        companion object {
            fun fromE02Code(code: Int): FanDirection =
                entries.firstOrNull { it.e02Code == code } ?: FACE
        }
    }

    enum class RecirculationMode(val e02Code: Int, val vhalInner: Boolean, val label: String) {
        AUTO(0, false, "自动"),
        INNER(2, true, "内循环"),
        OUTER(3, false, "外循环"),
        ;

        companion object {
            fun fromE02Code(code: Int): RecirculationMode =
                entries.firstOrNull { it.e02Code == code } ?: AUTO
        }
    }

    enum class SeatZone(val adaptArea: Int, val vhalArea: Int, val label: String) {
        DRIVER(ADAPT_AREA_SEAT_DRIVER, VHAL_AREA_SEAT_DRIVER, "主驾"),
        PASSENGER(ADAPT_AREA_SEAT_PASSENGER, VHAL_AREA_SEAT_PASSENGER, "副驾"),
        FRONT_SYNC(ADAPT_AREA_SEAT_FRONT_SYNC, VHAL_AREA_SEAT_DRIVER, "前排同步"),
    }

    enum class HvacTempZone(val adaptArea: Int, val vhalArea: Int, val label: String) {
        DRIVER(ADAPT_AREA_TEMP_DRIVER, VHAL_AREA_TEMP_DRIVER, "主驾"),
        PASSENGER(ADAPT_AREA_TEMP_PASSENGER, VHAL_AREA_TEMP_PASSENGER, "副驾"),
        FRONT_SYNC(ADAPT_AREA_TEMP_SYNC, VHAL_AREA_TEMP_DRIVER, "双区同步"),
    }

    enum class WindowZone(val adaptArea: Int, val label: String) {
        FRONT_LEFT(ADAPT_AREA_WINDOW_FL, "主驾窗"),
        FRONT_RIGHT(ADAPT_AREA_WINDOW_FR, "副驾窗"),
        REAR_LEFT(ADAPT_AREA_WINDOW_RL, "左后窗"),
        REAR_RIGHT(ADAPT_AREA_WINDOW_RR, "右后窗"),
        ALL_FOUR(ADAPT_AREA_WINDOW_ALL_FOUR, "全车四窗"),
        SUNROOF(ADAPT_AREA_SUNROOF, "全景天窗"),
        SUNSHADE(ADAPT_AREA_SUNSHADE, "电动遮阳帘"),
    }

    /**
     * 驾驶模式四档白名单校准表：仅允许 4 个互异的官方实车整数枚举值，严禁写入未校准整数。
     * 实车标定安全门禁：`verifiedOnVehicle` 默认为 `false`——在实车完成唯一可写属性与 4 档枚举标定前，
     * 严禁向未确认的 `0x2140A595` 发送 VHAL 写指令！
     */
    data class DriveModeCalibration(
        val ecoValue: Int,
        val comfortValue: Int,
        val sportValue: Int,
        val smartValue: Int,
        val verifiedOnVehicle: Boolean = false,
        val useAdaptDriveModeSelect: Boolean = false,
    ) {
        init {
            val all = setOf(ecoValue, comfortValue, sportValue, smartValue)
            require(all.size == 4) { "驾驶模式 4 档校准枚举必须互不相同: $this" }
        }

        val allowedValues: Set<Int> = setOf(ecoValue, comfortValue, sportValue, smartValue)

        fun rawValueFor(mode: DriveMode): Int = when (mode) {
            DriveMode.ECO -> ecoValue
            DriveMode.COMFORT -> comfortValue
            DriveMode.SPORT -> sportValue
            DriveMode.SMART -> smartValue
        }

        fun modeForRawValue(raw: Int): DriveMode? = when (raw) {
            ecoValue -> DriveMode.ECO
            comfortValue -> DriveMode.COMFORT
            sportValue -> DriveMode.SPORT
            smartValue -> DriveMode.SMART
            else -> null
        }

        companion object {
            val DEFAULT = DriveModeCalibration(
                ecoValue = 1,
                comfortValue = 2,
                sportValue = 3,
                smartValue = 4,
                verifiedOnVehicle = false,
                useAdaptDriveModeSelect = false,
            )

            /**
             * 2026-12-24 实车探针 (185158/185534) 100% 标定确认的亿咖通官方可写驾驶模式通道：
             * IDriveMode.DM_FUNC_DRIVE_MODE_SELECT (570491136 / 0x22010100)，严禁写未确认的 VHAL 0x2140A595。
             */
            val VERIFIED_E02_ADAPT = DriveModeCalibration(
                ecoValue = ADAPT_DRIVE_MODE_ECO,
                comfortValue = ADAPT_DRIVE_MODE_COMFORT,
                sportValue = ADAPT_DRIVE_MODE_SPORT,
                smartValue = ADAPT_DRIVE_MODE_SMART,
                verifiedOnVehicle = true,
                useAdaptDriveModeSelect = true,
            )
        }
    }

    data class Bounds(val min: Float, val max: Float) {
        init {
            require(min <= max) { "invalid bounds: $min..$max" }
        }

        fun intersect(other: Bounds?): Bounds {
            if (other == null) return this
            val lo = maxOf(min, other.min)
            val hi = minOf(max, other.max)
            return if (lo <= hi) Bounds(lo, hi) else this
        }
    }

    data class WriteAttempt(
        val success: Boolean,
        val channelName: String,
        val detail: String = "",
    )

    sealed class ActuatorResult {
        data class Applied(
            val channel: String,
            val clampedValue: Any,
            val detail: String = "",
        ) : ActuatorResult()

        data class Throttled(
            val actionKey: String,
            val remainingMs: Long,
        ) : ActuatorResult()

        data class FallbackLaunched(
            val reason: String,
            val detail: String = "",
        ) : ActuatorResult()

        data class Rejected(
            val reason: String,
        ) : ActuatorResult()

        data class Failed(
            val reason: String,
        ) : ActuatorResult()

        val isApplied: Boolean get() = this is Applied
    }

    interface VehicleActuatorTransport : Closeable {
        fun connect(): Boolean = true
        fun writeAdaptInt(functionId: Int, area: Int, value: Int): WriteAttempt
        fun writeAdaptFloat(functionId: Int, area: Int, value: Float): WriteAttempt
        fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean): WriteAttempt
        fun writeVhalInt(propertyId: Int, area: Int, value: Int): WriteAttempt
        fun writeVhalFloat(propertyId: Int, area: Int, value: Float): WriteAttempt
        fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean): WriteAttempt
        /** 读取 VHAL INT32 当前值与 CarPropertyValue.status (0=AVAILABLE, 3=ERROR/离线)；未知或单元测试默认返回 null。 */
        fun readVhalIntWithStatus(propertyId: Int, area: Int): Pair<Int?, Int?>? = null
        fun queryVhalBounds(propertyId: Int, area: Int): Bounds? = null
        fun launchCarDriveModeSettingsFallback(): Boolean
    }

    private val lock = Any()
    private val lastActionTimeMs = ConcurrentHashMap<String, Long>()
    @Volatile private var driveModeCalibration: DriveModeCalibration = initialDriveModeCalibration
    @Volatile private var closed = false

    fun connect(): Boolean = if (closed) false else transport.connect()

    fun currentDriveModeCalibration(): DriveModeCalibration = driveModeCalibration

    fun updateDriveModeCalibration(calibration: DriveModeCalibration) {
        driveModeCalibration = calibration
    }

    /** 1) 默认驾驶模式四档白名单切换（VHAL 0x2140A595，>=1000ms 防抖；仅手动切换 allowSettingsFallback=true 时拉起原车设置兜底） */
    fun setDriveMode(
        mode: DriveMode,
        allowSettingsFallback: Boolean = true,
    ): ActuatorResult {
        if (closed) return ActuatorResult.Rejected("actuator closed")
        val rawValue = driveModeCalibration.rawValueFor(mode)
        return setDriveModeRawChecked(rawValue, mode.label, allowSettingsFallback)
    }

    /** 内部严格白名单入口：任何不在当前已校准 4 枚举集合内的整数，或未完成实车标定时一律拒写 0x2140A595。 */
    internal fun setDriveModeRawChecked(
        rawValue: Int,
        label: String = "raw=$rawValue",
        allowSettingsFallback: Boolean = true,
    ): ActuatorResult {
        if (closed) return ActuatorResult.Rejected("actuator closed")
        val calib = driveModeCalibration
        if (rawValue !in calib.allowedValues) {
            return ActuatorResult.Rejected(
                "驾驶模式白名单拦截：值 $rawValue 不在已校准 4 档集合 ${calib.allowedValues} 中",
            )
        }

        // 未完成实车 4 档可写枚举标定时，严禁向 0x2140A595 发送任何 VHAL 写指令：
        // - 后台点火自动恢复 (allowSettingsFallback=false)：静默跳过不抢屏；
        // - 用户手动点按 (allowSettingsFallback=true)：直接拉起原车设置兜底。
        if (!calib.verifiedOnVehicle) {
            val unverifiedReason = "驾驶模式 VHAL 属性 0x2140A595 尚未完成实车 4 档标定，已拦截直写"
            if (!allowSettingsFallback) {
                return ActuatorResult.Rejected("drive_mode_unverified_on_vehicle")
            }
            val launched = runCatching { transport.launchCarDriveModeSettingsFallback() }.getOrDefault(false)
            return if (launched) {
                ActuatorResult.FallbackLaunched(
                    reason = unverifiedReason,
                    detail = "已打开原车设置供手动切换「$label」",
                )
            } else {
                ActuatorResult.Rejected(unverifiedReason)
            }
        }

        if (calib.useAdaptDriveModeSelect) {
            // 25 款星瑞实车 Vendor VHAL st 恒为 3，通过真实发动机转速 (0x2140A609: raw/4.0 RPM) 判断是否仅通 ACC 电未点火
            val rpmSample = transport.readVhalIntWithStatus(VHAL_ENGINE_RPM_VENDOR, 0)?.first
            if (rpmSample != null && rpmSample in 0..800) {
                val unignitedMsg = "当前仅通电未启动发动机（转速 0 RPM），启动发动机后将自动切换"
                if (!allowSettingsFallback) {
                    return ActuatorResult.Failed("powertrain_offline_rpm=$rpmSample")
                }
                val launched = runCatching { transport.launchCarDriveModeSettingsFallback() }.getOrDefault(false)
                return if (launched) {
                    ActuatorResult.FallbackLaunched(reason = unignitedMsg, detail = "$unignitedMsg，已打开原车设置")
                } else {
                    ActuatorResult.Failed(unignitedMsg)
                }
            }

            val throttle = checkAndMarkThrottle(
                actionKey = "drive_mode",
                cooldownMs = DRIVE_MODE_COOLDOWN_MS,
                urgentReset = false,
            )
            if (throttle != null) return throttle

            val attemptArea0 = transport.writeAdaptInt(ADAPT_DRIVE_MODE_SELECT, 0, rawValue)
            val finalAttempt = if (attemptArea0.success) {
                attemptArea0
            } else {
                transport.writeAdaptInt(ADAPT_DRIVE_MODE_SELECT, 1, rawValue)
            }
            if (finalAttempt.success) {
                return ActuatorResult.Applied(finalAttempt.channelName, rawValue, "驾驶模式已切换为 $label")
            }
            if (!allowSettingsFallback) {
                return ActuatorResult.Failed("驾驶模式后台恢复未成功: ${finalAttempt.detail}")
            }
            val launched = runCatching { transport.launchCarDriveModeSettingsFallback() }.getOrDefault(false)
            return if (launched) {
                ActuatorResult.FallbackLaunched(
                    reason = finalAttempt.detail.ifBlank { "网关拒绝直写驾驶模式" },
                    detail = "已拉起原车设置供手动切换「$label」",
                )
            } else {
                ActuatorResult.Failed("驾驶模式写入失败且未找到原车设置入口: ${finalAttempt.detail}")
            }
        }

        // 先检查动力域是否在线（未点火 ACC 态 st=3 离线时，不消耗 1s 节流槽且后台自动恢复绝不抢屏弹设置）
        val preRead = transport.readVhalIntWithStatus(VHAL_DRIVE_MODE_PROP, 0)
        val preStatus = preRead?.second
        if (preStatus != null && preStatus != VHAL_STATUS_AVAILABLE) {
            val offlineReason = "当前未点火启动发动机（动力域休眠 st=$preStatus）"
            if (!allowSettingsFallback) {
                return ActuatorResult.Failed("powertrain_offline_st=$preStatus")
            }
            val launched = runCatching { transport.launchCarDriveModeSettingsFallback() }.getOrDefault(false)
            return if (launched) {
                ActuatorResult.FallbackLaunched(
                    reason = offlineReason,
                    detail = "$offlineReason，已打开原车设置",
                )
            } else {
                ActuatorResult.Failed("$offlineReason，请点火启动发动机后再切换驾驶模式")
            }
        }

        val throttle = checkAndMarkThrottle(
            actionKey = "drive_mode",
            cooldownMs = DRIVE_MODE_COOLDOWN_MS,
            urgentReset = false,
        )
        if (throttle != null) return throttle

        // CAN 总线状态回传有 50-300ms 物理传播延迟，严禁在此处 0ms 同步回读误判网关锁死抢屏
        val attempt = transport.writeVhalInt(VHAL_DRIVE_MODE_PROP, 0, rawValue)
        if (attempt.success) {
            return ActuatorResult.Applied(attempt.channelName, rawValue, "驾驶模式已切换为 $label")
        }
        if (!allowSettingsFallback) {
            return ActuatorResult.Failed("驾驶模式后台恢复未成功: ${attempt.detail}")
        }
        val launched = runCatching { transport.launchCarDriveModeSettingsFallback() }.getOrDefault(false)
        return if (launched) {
            ActuatorResult.FallbackLaunched(
                reason = attempt.detail.ifBlank { "网关拒绝直写驾驶模式" },
                detail = "已拉起原车设置供手动切换「$label」",
            )
        } else {
            ActuatorResult.Failed("驾驶模式写入失败且未找到原车设置入口: ${attempt.detail}")
        }
    }

    /** 2) 空调总开关（AdaptAPI 354419984 优先，VHAL 0x15200510 备份） */
    fun setHvacPower(enabled: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("hvac_power", COMFORT_COOLDOWN_MS, urgentReset) {
            writeDualBoolean(
                adaptId = ADAPT_HVAC_POWER,
                adaptArea = ADAPT_AREA_HVAC_FRONT,
                vhalId = VHAL_HVAC_POWER_ON,
                vhalArea = VHAL_AREA_HVAC_ALL,
                value = enabled,
            )
        }

    /** 3) 空调 A/C 开关（VHAL 0x15200505 优先，AdaptAPI 354419976 备份） */
    fun setAcEnabled(enabled: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("hvac_ac", COMFORT_COOLDOWN_MS, urgentReset) {
            val vhal = transport.writeVhalBoolean(VHAL_HVAC_AC_ON, VHAL_AREA_HVAC_ALL, enabled)
            if (vhal.success) {
                ActuatorResult.Applied(vhal.channelName, enabled, vhal.detail)
            } else {
                val adapt = transport.writeAdaptBoolean(ADAPT_HVAC_AC, ADAPT_AREA_HVAC_ALL, enabled)
                if (adapt.success) {
                    ActuatorResult.Applied(adapt.channelName, enabled, adapt.detail)
                } else {
                    ActuatorResult.Failed("A/C 写入失败: vhal=${vhal.detail}; adapt=${adapt.detail}")
                }
            }
        }

    /** 4) 双区空调温度（实车探针证实 area=5 不支持联调，FRONT_SYNC 自动拆写主驾 area=1 + 副驾 area=4；15.5~28.5℃ 0.5℃ 步进硬限幅） */
    fun setHvacTemperature(zone: HvacTempZone, requestedTempC: Float): ActuatorResult =
        guardedWrite("hvac_temp_${zone.name}", COMFORT_COOLDOWN_MS, urgentReset = false) {
            val bounds = TEMP_BOUNDS.intersect(transport.queryVhalBounds(VHAL_HVAC_TEMP_SET, zone.vhalArea))
            val quantized = quantizeTemperature(requestedTempC, bounds)
            if (zone == HvacTempZone.FRONT_SYNC) {
                val drv = writeSingleZoneHvacTemp(HvacTempZone.DRIVER, quantized)
                val pax = writeSingleZoneHvacTemp(HvacTempZone.PASSENGER, quantized)
                if (drv is ActuatorResult.Applied) {
                    ActuatorResult.Applied(
                        drv.channel,
                        quantized,
                        if (pax is ActuatorResult.Applied) {
                            "双区同步 ${formatTemp(quantized)}"
                        } else {
                            "主驾 ${formatTemp(quantized)}"
                        },
                    )
                } else {
                    drv
                }
            } else {
                writeSingleZoneHvacTemp(zone, quantized)
            }
        }

    private fun writeSingleZoneHvacTemp(zone: HvacTempZone, quantized: Float): ActuatorResult {
        val adapt = transport.writeAdaptFloat(ADAPT_HVAC_TEMP_SET, zone.adaptArea, quantized)
        if (adapt.success) {
            return ActuatorResult.Applied(adapt.channelName, quantized, "${zone.label} ${formatTemp(quantized)}")
        }
        val vhal = transport.writeVhalFloat(VHAL_HVAC_TEMP_SET, zone.vhalArea, quantized)
        if (vhal.success) {
            return ActuatorResult.Applied(vhal.channelName, quantized, "${zone.label} ${formatTemp(quantized)}")
        }
        return ActuatorResult.Failed("温度写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
    }

    /** 5) 空调风量（AdaptAPI 356517120 优先 + VHAL 0x15400500 备份，1~9 档硬限幅） */
    fun setFanSpeed(requestedLevel: Int, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("hvac_fan_speed", COMFORT_COOLDOWN_MS, urgentReset) {
            val bounds = FAN_SPEED_BOUNDS.intersect(transport.queryVhalBounds(VHAL_HVAC_FAN_SPEED, VHAL_AREA_HVAC_ALL))
            val clamped = requestedLevel.coerceIn(bounds.min.roundToInt(), bounds.max.roundToInt())
            writeDualInt(
                adaptId = ADAPT_HVAC_FAN_SPEED,
                adaptArea = ADAPT_AREA_HVAC_FRONT,
                vhalId = VHAL_HVAC_FAN_SPEED,
                vhalArea = VHAL_AREA_HVAC_ALL,
                value = clamped,
            )
        }

    /** 5b) 风量 0 档关停空调：优先关闭空调总开关，失败时兜底直写 AdaptAPI 风量 0（实车 184420 证实 356517120 支持 0）。 */
    fun setFanOff(): ActuatorResult {
        val powerRes = setHvacPower(false, urgentReset = true)
        if (powerRes is ActuatorResult.Applied) return powerRes
        return guardedWrite("hvac_fan_off", COMFORT_COOLDOWN_MS, urgentReset = true) {
            val adaptZero = transport.writeAdaptInt(ADAPT_HVAC_FAN_SPEED, ADAPT_AREA_HVAC_FRONT, 0)
            if (adaptZero.success) {
                ActuatorResult.Applied(adaptZero.channelName, 0, "风量归零关闭空调")
            } else {
                powerRes
            }
        }
    }

    /** 6) 空调吹风方向（AdaptAPI 356517121 优先 + VHAL 0x15400501 备份，1~7 合法枚举） */
    fun setFanDirection(direction: FanDirection, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("hvac_fan_dir", COMFORT_COOLDOWN_MS, urgentReset) {
            val clampedCode = direction.e02Code.coerceIn(FAN_DIRECTION_MIN, FAN_DIRECTION_MAX)
            writeDualInt(
                adaptId = ADAPT_HVAC_FAN_DIRECTION,
                adaptArea = ADAPT_AREA_TEMP_DRIVER,
                vhalId = VHAL_HVAC_FAN_DIRECTION,
                vhalArea = VHAL_AREA_HVAC_ALL,
                value = clampedCode,
            )
        }

    /** 7) 空气内外循环（AdaptAPI 269764096 area=117 优先 + VHAL 0x15200508 备份） */
    fun setRecirculation(mode: RecirculationMode, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("hvac_recirc", COMFORT_COOLDOWN_MS, urgentReset) {
            val adapt = transport.writeAdaptInt(ADAPT_HVAC_RECIRC, ADAPT_AREA_HVAC_ALL, mode.e02Code)
            if (adapt.success) {
                ActuatorResult.Applied(adapt.channelName, mode.e02Code, mode.label)
            } else {
                val vhal = transport.writeVhalBoolean(VHAL_HVAC_RECIRC, VHAL_AREA_HVAC_ALL, mode.vhalInner)
                if (vhal.success) {
                    ActuatorResult.Applied(vhal.channelName, mode.vhalInner, mode.label)
                } else {
                    ActuatorResult.Failed("内外循环写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
                }
            }
        }

    /** 8) 主/副驾座椅通风（AdaptAPI 356517139 优先；VHAL 0x1540050B 按实车 -2..0 边界安全限幅备份） */
    fun setSeatVentilation(
        zone: SeatZone,
        requestedLevel: Int,
        urgentReset: Boolean = false,
    ): ActuatorResult = guardedWrite("seat_vent_${zone.name}", COMFORT_COOLDOWN_MS, urgentReset) {
        val clamped = requestedLevel.coerceIn(SEAT_LEVEL_MIN, SEAT_LEVEL_MAX)
        if (zone == SeatZone.FRONT_SYNC) {
            val d = writeSingleZoneSeatVent(SeatZone.DRIVER, clamped)
            writeSingleZoneSeatVent(SeatZone.PASSENGER, clamped)
            return@guardedWrite d
        }
        writeSingleZoneSeatVent(zone, clamped)
    }

    private fun writeSingleZoneSeatVent(zone: SeatZone, clamped: Int): ActuatorResult {
        val adapt = transport.writeAdaptInt(ADAPT_SEAT_VENTILATION, zone.adaptArea, clamped)
        if (adapt.success) {
            return ActuatorResult.Applied(adapt.channelName, clamped, "${zone.label}通风 $clamped 档")
        }
        val minBound = transport.queryVhalBounds(VHAL_SEAT_TEMPERATURE, zone.vhalArea)
            ?.min?.roundToInt()?.coerceAtMost(0) ?: -2
        val vhalVal = (-clamped).coerceAtLeast(minBound)
        val vhal = transport.writeVhalInt(VHAL_SEAT_TEMPERATURE, zone.vhalArea, vhalVal)
        return if (vhal.success) {
            ActuatorResult.Applied(vhal.channelName, vhalVal, "${zone.label}通风 ${-vhalVal} 档(VHAL)")
        } else {
            ActuatorResult.Failed("座椅通风写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
        }
    }

    /** 9) 主/副驾座椅加热（实车探针证实昆仑版 356517131 不支持，由 VHAL 0x1540050B [bounds -2..2, st=0] 承载） */
    fun setSeatHeating(
        zone: SeatZone,
        requestedLevel: Int,
        urgentReset: Boolean = false,
    ): ActuatorResult = guardedWrite("seat_heat_${zone.name}", COMFORT_COOLDOWN_MS, urgentReset) {
        val clamped = requestedLevel.coerceIn(SEAT_LEVEL_MIN, SEAT_LEVEL_MAX)
        if (zone == SeatZone.FRONT_SYNC) {
            val d = writeSingleZoneSeatHeat(SeatZone.DRIVER, clamped)
            writeSingleZoneSeatHeat(SeatZone.PASSENGER, clamped)
            return@guardedWrite d
        }
        writeSingleZoneSeatHeat(zone, clamped)
    }

    private fun writeSingleZoneSeatHeat(zone: SeatZone, clamped: Int): ActuatorResult {
        val adapt = transport.writeAdaptInt(ADAPT_SEAT_HEATING, zone.adaptArea, clamped)
        if (adapt.success) {
            return ActuatorResult.Applied(adapt.channelName, clamped, "${zone.label}加热 $clamped 档")
        }
        val maxBound = transport.queryVhalBounds(VHAL_SEAT_TEMPERATURE, zone.vhalArea)
            ?.max?.roundToInt()?.coerceAtLeast(1) ?: 2
        val vhalVal = if (clamped == 0) 0 else clamped.coerceAtMost(maxBound)
        val vhal = transport.writeVhalInt(VHAL_SEAT_TEMPERATURE, zone.vhalArea, vhalVal)
        return if (vhal.success) {
            ActuatorResult.Applied(vhal.channelName, vhalVal, "${zone.label}加热 $vhalVal 档(VHAL)")
        } else {
            ActuatorResult.Failed("座椅加热写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
        }
    }

    /** 10) 外后视镜电加热 / 后挡除霜（AdaptAPI 320865556 area=2 优先 + VHAL 0x13200504 area=0x2 备份） */
    fun setMirrorAndRearDefrostHeat(enabled: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("mirror_rear_heat", COMFORT_COOLDOWN_MS, urgentReset) {
            writeDualBoolean(
                adaptId = ADAPT_MIRROR_REAR_DEFROST,
                adaptArea = ADAPT_AREA_REAR_DEFROST,
                vhalId = VHAL_HVAC_DEFROSTER,
                vhalArea = VHAL_AREA_REAR_WINDOW,
                value = enabled,
            )
        }

    /** 11) 前后雾灯（雨雾护航，VHAL 0x11400E12，仅允许 0=关 / 1=开；熄火 STRMODE 必达复位） */
    fun setFogLightsEnabled(enabled: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("fog_lights", COMFORT_COOLDOWN_MS, urgentReset) {
            val raw = if (enabled) 1 else 0
            val vhal = transport.writeVhalInt(VHAL_FOG_LIGHTS_STATE, 0, raw)
            if (vhal.success) {
                ActuatorResult.Applied(vhal.channelName, raw, if (enabled) "前后雾灯已开" else "前后雾灯已关")
            } else {
                ActuatorResult.Failed("雾灯写入失败: ${vhal.detail}")
            }
        }

    /** 12) 四窗 / 天窗 / 遮阳帘 0-100% 开度（AdaptAPI 322964416，0..100 硬限幅） */
    fun setWindowOrRoofPosition(
        zone: WindowZone,
        requestedPercent: Int,
        urgentReset: Boolean = false,
    ): ActuatorResult = guardedWrite("window_${zone.name}", COMFORT_COOLDOWN_MS, urgentReset) {
        val clamped = requestedPercent.coerceIn(WINDOW_PERCENT_MIN, WINDOW_PERCENT_MAX)
        val adapt = transport.writeAdaptInt(ADAPT_WINDOW_POSITION, zone.adaptArea, clamped)
        if (adapt.success) {
            ActuatorResult.Applied(adapt.channelName, clamped, "${zone.label} ${clamped}%")
        } else {
            ActuatorResult.Failed("${zone.label}写入失败: ${adapt.detail}")
        }
    }

    /** 13) 全景天窗起翘透气（VHAL 0x21030400，0=关闭起翘 / 1=起翘） */
    fun setSunroofTilt(tilted: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("sunroof_tilt", COMFORT_COOLDOWN_MS, urgentReset) {
            val raw = if (tilted) 1 else 0
            val vhal = transport.writeVhalInt(VHAL_SUNROOF_TILT, 0, raw)
            if (vhal.success) {
                ActuatorResult.Applied(vhal.channelName, raw, if (tilted) "天窗起翘" else "天窗关闭起翘")
            } else {
                ActuatorResult.Failed("天窗起翘写入失败: ${vhal.detail}")
            }
        }

    /** 14) 后排儿童窗锁（VHAL 0x13200BC4，area=0x540） */
    fun setRearChildWindowLock(locked: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("child_window_lock", COMFORT_COOLDOWN_MS, urgentReset) {
            val vhal = transport.writeVhalBoolean(VHAL_WINDOW_CHILD_LOCK, VHAL_AREA_REAR_WINDOWS, locked)
            if (vhal.success) {
                ActuatorResult.Applied(vhal.channelName, locked, if (locked) "后排儿童窗锁已锁定" else "后排儿童窗锁已解除")
            } else {
                ActuatorResult.Failed("儿童窗锁写入失败: ${vhal.detail}")
            }
        }

    /** 15) 电动外后视镜折叠 / 展开（AdaptAPI 287312709，area=0） */
    fun setMirrorFolded(folded: Boolean, urgentReset: Boolean = false): ActuatorResult =
        guardedWrite("mirror_fold", COMFORT_COOLDOWN_MS, urgentReset) {
            val adapt = transport.writeAdaptBoolean(ADAPT_MIRROR_FOLD, 0, folded)
            if (adapt.success) {
                ActuatorResult.Applied(adapt.channelName, folded, if (folded) "外后视镜已折叠" else "外后视镜已展开")
            } else {
                ActuatorResult.Failed("外后视镜折叠写入失败: ${adapt.detail}")
            }
        }

    /**
     * 16) 原车全屏 360 环视单动作受控白名单开关（VHAL 0x2140A654: 3=打开 / 4=关闭）：
     * - 仅允许打开时在车速 `< 15 km/h`（低速挪车兜底态）且满足 `>= 500ms` 防抖时单次写入 `3`；
     * - 关闭复位支持 `urgentReset = true`，确保一键退出与 `STRMODE <= 100ms` 熄火时必达写 `4`。
     */
    fun setOemAvmDisplaySwitch(
        open: Boolean,
        currentSpeedKmh: Float,
        urgentReset: Boolean = false,
    ): ActuatorResult {
        if (closed) return ActuatorResult.Rejected("actuator closed")
        if (open && (!currentSpeedKmh.isFinite() || currentSpeedKmh < 0f || currentSpeedKmh >= AVM_VHAL_FALLBACK_MAX_SPEED_KMH)) {
            return ActuatorResult.Rejected(
                "车速 ${currentSpeedKmh} km/h 超出原车 360 VHAL 兜底安全闸 (<15 km/h)，已拒写 0x2140A654",
            )
        }
        return guardedWrite("oem_avm_switch", AVM_COOLDOWN_MS, urgentReset = !open && urgentReset) {
            val raw = if (open) AVM_SWITCH_OPEN_VALUE else AVM_SWITCH_CLOSE_VALUE
            val vhal = transport.writeVhalInt(VHAL_AVM_DISPLAY_SWITCH, 0, raw)
            if (vhal.success) {
                ActuatorResult.Applied(
                    vhal.channelName,
                    raw,
                    if (open) "已请求开启原车 360 (0x2140A654=3)" else "已关闭复位原车 360 (0x2140A654=4)",
                )
            } else {
                ActuatorResult.Failed("原车 360 开关写入失败: ${vhal.detail}")
            }
        }
    }

    private fun guardedWrite(
        actionKey: String,
        cooldownMs: Long,
        urgentReset: Boolean,
        block: () -> ActuatorResult,
    ): ActuatorResult {
        if (closed) return ActuatorResult.Rejected("actuator closed")
        val throttle = checkAndMarkThrottle(actionKey, cooldownMs, urgentReset)
        if (throttle != null) return throttle
        return block()
    }

    private fun checkAndMarkThrottle(
        actionKey: String,
        cooldownMs: Long,
        urgentReset: Boolean,
    ): ActuatorResult.Throttled? = synchronized(lock) {
        val now = nowMillis()
        val prev = lastActionTimeMs[actionKey]
        if (!urgentReset && prev != null) {
            val elapsed = now - prev
            if (elapsed in 0L until cooldownMs) {
                return ActuatorResult.Throttled(actionKey, cooldownMs - elapsed)
            }
        }
        lastActionTimeMs[actionKey] = now
        null
    }

    private fun writeDualInt(
        adaptId: Int,
        adaptArea: Int,
        vhalId: Int,
        vhalArea: Int,
        value: Int,
    ): ActuatorResult {
        val adapt = transport.writeAdaptInt(adaptId, adaptArea, value)
        if (adapt.success) return ActuatorResult.Applied(adapt.channelName, value, adapt.detail)
        val vhal = transport.writeVhalInt(vhalId, vhalArea, value)
        if (vhal.success) return ActuatorResult.Applied(vhal.channelName, value, vhal.detail)
        return ActuatorResult.Failed("双通道写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
    }

    private fun writeDualBoolean(
        adaptId: Int,
        adaptArea: Int,
        vhalId: Int,
        vhalArea: Int,
        value: Boolean,
    ): ActuatorResult {
        val adapt = transport.writeAdaptBoolean(adaptId, adaptArea, value)
        if (adapt.success) return ActuatorResult.Applied(adapt.channelName, value, adapt.detail)
        val vhal = transport.writeVhalBoolean(vhalId, vhalArea, value)
        if (vhal.success) return ActuatorResult.Applied(vhal.channelName, value, vhal.detail)
        return ActuatorResult.Failed("双通道写入失败: adapt=${adapt.detail}; vhal=${vhal.detail}")
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            lastActionTimeMs.clear()
        }
        runCatching { transport.close() }
    }

    companion object {
        // CarPropertyValue.STATUS_AVAILABLE == 0
        const val VHAL_STATUS_AVAILABLE = 0

        // 防抖冷却硬门槛
        const val COMFORT_COOLDOWN_MS = 300L
        const val DRIVE_MODE_COOLDOWN_MS = 1_000L
        const val AVM_COOLDOWN_MS = 500L
        const val AVM_VHAL_FALLBACK_MAX_SPEED_KMH = 15.0f
        const val VHAL_AVM_DISPLAY_SWITCH = 0x2140A654
        const val AVM_SWITCH_OPEN_VALUE = 3
        const val AVM_SWITCH_CLOSE_VALUE = 4

        // E02 25 款星瑞实车 184420 探针证实 VHAL 0x15600503 合法区间为 16.0..32.0°C
        const val TEMP_MIN_C = 16.0f
        const val TEMP_MAX_C = 32.0f
        const val TEMP_STEP_C = 0.5f
        val TEMP_BOUNDS = Bounds(TEMP_MIN_C, TEMP_MAX_C)

        const val FAN_SPEED_MIN = 1
        const val FAN_SPEED_MAX = 9
        val FAN_SPEED_BOUNDS = Bounds(FAN_SPEED_MIN.toFloat(), FAN_SPEED_MAX.toFloat())

        const val FAN_DIRECTION_MIN = 1
        const val FAN_DIRECTION_MAX = 7

        const val SEAT_LEVEL_MIN = 0
        const val SEAT_LEVEL_MAX = 3

        const val WINDOW_PERCENT_MIN = 0
        const val WINDOW_PERCENT_MAX = 100

        // 校验与 SignalRegistry.kt 保持唯一口径一致的属性 ID
        val VHAL_DRIVE_MODE_PROP: Int =
            SignalRegistry.byKey("drive_mode_candidate")?.vhalPropertyId ?: 0x2140A595
        val VHAL_HVAC_TEMP_SET: Int =
            SignalRegistry.byKey("hvac_temp_set")?.vhalPropertyId ?: 0x15600503
        val VHAL_HVAC_FAN_SPEED: Int =
            SignalRegistry.byKey("hvac_fan_speed")?.vhalPropertyId ?: 0x15400500
        val VHAL_HVAC_FAN_DIRECTION: Int =
            SignalRegistry.byKey("hvac_fan_direction")?.vhalPropertyId ?: 0x15400501
        val VHAL_HVAC_RECIRC: Int =
            SignalRegistry.byKey("hvac_recirc")?.vhalPropertyId ?: 0x15200508
        val VHAL_HVAC_DEFROSTER: Int =
            SignalRegistry.byKey("hvac_defroster_rear_mirror_heat")?.vhalPropertyId ?: 0x13200504
        val VHAL_WINDOW_CHILD_LOCK: Int =
            SignalRegistry.byKey("window_child_lock")?.vhalPropertyId ?: 0x13200BC4

        // 标准 Android Automotive VHAL / E02 扩展写 ID
        const val VHAL_HVAC_AC_ON = 0x15200505
        const val VHAL_HVAC_POWER_ON = 0x15200510
        const val VHAL_SEAT_TEMPERATURE = 0x1540050B
        const val VHAL_FOG_LIGHTS_STATE = 0x11400E12
        const val VHAL_SUNROOF_TILT = 0x21030400

        // E02 AdaptAPI Function 十进制 ID（与 SignalRegistry / e02-database-catalog.md 100% 对齐）
        val ADAPT_DRIVE_MODE_SELECT: Int =
            SignalRegistry.byKey("drive_mode_select_e02")?.adaptApiId ?: 570491136
        const val ADAPT_DRIVE_MODE_ECO = 570491137
        const val ADAPT_DRIVE_MODE_COMFORT = 570491138
        const val ADAPT_DRIVE_MODE_SPORT = 570491139
        const val ADAPT_DRIVE_MODE_SMART = 570491201
        const val VHAL_ENGINE_RPM_VENDOR = 0x2140A609

        const val ADAPT_HVAC_POWER = 354419984
        const val ADAPT_HVAC_AC = 354419976
        val ADAPT_HVAC_TEMP_SET: Int =
            SignalRegistry.byKey("hvac_temp_set")?.adaptApiId ?: 358614275
        val ADAPT_HVAC_FAN_SPEED: Int =
            SignalRegistry.byKey("hvac_fan_speed")?.adaptApiId ?: 356517120
        val ADAPT_HVAC_FAN_DIRECTION: Int =
            SignalRegistry.byKey("hvac_fan_direction")?.adaptApiId ?: 356517121
        val ADAPT_HVAC_RECIRC: Int =
            SignalRegistry.byKey("hvac_recirc")?.adaptApiId ?: 269764096
        val ADAPT_MIRROR_REAR_DEFROST: Int =
            SignalRegistry.byKey("hvac_defroster_rear_mirror_heat")?.adaptApiId ?: 320865556
        val ADAPT_SEAT_VENTILATION: Int =
            SignalRegistry.byKey("seat_ventilation_e02")?.adaptApiId ?: 356517139
        val ADAPT_SEAT_HEATING: Int =
            SignalRegistry.byKey("seat_heating_e02")?.adaptApiId ?: 356517131
        val ADAPT_WINDOW_POSITION: Int =
            SignalRegistry.byKey("window_position_e02")?.adaptApiId ?: 322964416
        val ADAPT_MIRROR_FOLD: Int =
            SignalRegistry.byKey("mirror_fold_e02")?.adaptApiId ?: 287312709

        // 区域常量
        const val ADAPT_AREA_TEMP_DRIVER = 1
        const val ADAPT_AREA_TEMP_PASSENGER = 4
        const val ADAPT_AREA_TEMP_SYNC = 5
        const val ADAPT_AREA_HVAC_FRONT = 5
        const val ADAPT_AREA_HVAC_ALL = 117
        const val ADAPT_AREA_REAR_DEFROST = 2

        const val ADAPT_AREA_SEAT_DRIVER = 1
        const val ADAPT_AREA_SEAT_PASSENGER = 4
        const val ADAPT_AREA_SEAT_FRONT_SYNC = 5

        const val ADAPT_AREA_WINDOW_FL = 16
        const val ADAPT_AREA_WINDOW_FR = 64
        const val ADAPT_AREA_WINDOW_RL = 256
        const val ADAPT_AREA_WINDOW_RR = 1024
        const val ADAPT_AREA_WINDOW_ALL_FOUR = 1360
        const val ADAPT_AREA_SUNROOF = 65536
        const val ADAPT_AREA_SUNSHADE = 131072

        const val VHAL_AREA_TEMP_DRIVER = 0x31
        const val VHAL_AREA_TEMP_PASSENGER = 0x44
        const val VHAL_AREA_HVAC_ALL = 0x75
        const val VHAL_AREA_REAR_WINDOW = 0x2
        const val VHAL_AREA_SEAT_DRIVER = 0x1
        const val VHAL_AREA_SEAT_PASSENGER = 0x4
        const val VHAL_AREA_REAR_WINDOWS = 0x540

        /**
         * 绝对禁止写入的只读安全域 VHAL ID（转向、制动、油门、转向灯、前大灯、挡位、ADAS）。
         */
        val FORBIDDEN_READ_ONLY_VHAL_IDS: Set<Int> = setOf(
            0x11600207, // PERF_VEHICLE_SPEED
            0x11400400, // GEAR_SELECTION
            0x11400401, // CURRENT_GEAR
            0x11400409, // TURN_SIGNAL_STATE
            0x11400E00, // HEADLIGHTS_STATE
            0x11400E01, // HIGH_BEAM_LIGHTS_STATE
            0x11600209, // PERF_STEERING_ANGLE
            0x1120040A, // ABS_ACTIVE
            0x1120040B, // TRACTION_CONTROL_ACTIVE
        )

        /** 温度硬限幅并按 0.5℃ 精确量化。 */
        fun quantizeTemperature(rawTempC: Float, bounds: Bounds = TEMP_BOUNDS): Float {
            val clamped = rawTempC.coerceIn(bounds.min, bounds.max)
            val steps = (clamped / TEMP_STEP_C).roundToInt()
            return (steps * TEMP_STEP_C).coerceIn(bounds.min, bounds.max)
        }

        fun formatTemp(tempC: Float): String = String.format(Locale.US, "%.1f°C", tempC)
    }
}

/**
 * 25 款星瑞 E02 实车反射双通道实现：零编译期 android.car / adaptapi 强依赖，
 * 运行期同时桥接 com.ecarx.xui.adaptapi.car.Car (ICarFunction) 与 android.car.Car (CarPropertyManager)。
 */
class E02DualChannelTransport(context: Context) : XingruiVehicleActuator.VehicleActuatorTransport {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile private var adaptCar: Any? = null
    @Volatile private var adaptFunction: Any? = null
    @Volatile private var androidCar: Any? = null
    @Volatile private var carPropertyManager: Any? = null
    @Volatile private var closed = false

    private val vhalBoundsCache = ConcurrentHashMap<Pair<Int, Int>, XingruiVehicleActuator.Bounds>()

    private val vhalConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            synchronized(lock) {
                if (closed) return
                carPropertyManager = runCatching {
                    androidCar?.javaClass?.getMethod("getCarManager", String::class.java)
                        ?.invoke(androidCar, "property")
                }.getOrNull()
                if (carPropertyManager != null) {
                    refreshVhalBoundsLocked(carPropertyManager!!)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(lock) {
                carPropertyManager = null
            }
        }
    }

    override fun connect(): Boolean {
        val vhalOk = synchronized(lock) {
            if (closed) return false
            connectVhalLocked()
        }
        val adaptOk = connectAdaptApiUnlocked()
        return adaptOk || vhalOk
    }

    /**
     * 严禁在持有 lock 时执行 latch.await(800ms)：避免与 Binder onConnected 线程产生锁互等死锁，
     * 并确保 STRMODE 100ms 熄火 close() 随时可零阻塞夺锁断电。
     */
    private fun connectAdaptApiUnlocked(): Boolean {
        if (adaptFunction != null) return true
        synchronized(lock) {
            if (closed) return false
            if (adaptFunction != null) return true
        }
        return runCatching {
            val carCls = Class.forName(ObfuscatedVault.ecarxCarClass)
            val existingOrNew = synchronized(lock) {
                if (closed) return false
                adaptCar ?: carCls.getMethod("create", Context::class.java).invoke(null, appContext)
                    ?.also { adaptCar = it }
            } ?: return false

            val latch = CountDownLatch(1)
            runCatching {
                val watcherIface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
                val proxy = Proxy.newProxyInstance(
                    watcherIface.classLoader,
                    arrayOf(watcherIface),
                ) { instance, method, args ->
                    when (method.name) {
                        "equals" -> instance === args?.firstOrNull()
                        "hashCode" -> System.identityHashCode(instance)
                        "toString" -> "XingruiActuatorAdaptWatcher"
                        "onConnected" -> {
                            if (!closed) {
                                adaptFunction = invokeFirstNoArg(existingOrNew, listOf("getICarFunction", "getCarFunction"))
                            }
                            latch.countDown()
                            Unit
                        }
                        else -> Unit
                    }
                }
                existingOrNew.javaClass.getMethod("registerConnectWatcher", watcherIface)
                    .invoke(existingOrNew, proxy)
            }
            runCatching { existingOrNew.javaClass.getMethod("connect").invoke(existingOrNew) }
            runCatching { latch.await(800L, TimeUnit.MILLISECONDS) }
            if (!closed && adaptFunction == null) {
                adaptFunction = invokeFirstNoArg(existingOrNew, listOf("getICarFunction", "getCarFunction"))
            }
            !closed && adaptFunction != null
        }.onFailure { err ->
            runCatching { Log.w(TAG, "AdaptAPI connect failed: ${LogSanitizer.sanitize(err.message)}") }
        }.getOrDefault(false)
    }

    private fun connectVhalLocked(): Boolean {
        if (carPropertyManager != null) return true
        if (androidCar != null) return true
        return runCatching {
            val carCls = Class.forName(ObfuscatedVault.androidCarClass)
            val carInst = carCls.getMethod("createCar", Context::class.java, ServiceConnection::class.java)
                .invoke(null, appContext, vhalConnection) ?: return false
            androidCar = carInst
            carCls.getMethod("connect").invoke(carInst)
            true
        }.onFailure { err ->
            runCatching { Log.w(TAG, "VHAL connect failed: ${LogSanitizer.sanitize(err.message)}") }
        }.getOrDefault(false)
    }

    /**
     * 写路径零阻塞获取 ICarFunction：严禁在 UI 或 STRMODE 100ms 熄火写路径上触发 latch.await(800ms)；
     * 连接由后台 connect() 发起，此处仅从内存或已创建的 adaptCar 即时读取。
     */
    private fun ensureAdaptFunction(): Any? {
        adaptFunction?.let { return it }
        synchronized(lock) {
            if (closed) return null
            adaptFunction?.let { return it }
            val carInst = adaptCar ?: return null
            adaptFunction = invokeFirstNoArg(carInst, listOf("getICarFunction", "getCarFunction"))
            return adaptFunction
        }
    }

    /**
     * 实车探针证实：亿咖通 E02 ICarFunction 对未装配的分区整型功能（如 356517131 座椅加热），
     * 调用 getFunctionValue(id, area) 明确返回 Integer.MIN_VALUE (-2147483648)。
     * 仅在 area != 0 的分区整型写操作上执行该检查，严禁在浮点定制接口或 area == 0 全局接口上误调。
     */
    private fun isAdaptIntZoneUnsupported(fn: Any, functionId: Int, area: Int): Boolean {
        if (area == 0) return false
        return runCatching {
            val getInt = fn.javaClass.getMethod(
                "getFunctionValue",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            )
            val current = (getInt.invoke(fn, functionId, area) as? Number)?.toInt()
            current == Int.MIN_VALUE
        }.getOrDefault(false)
    }

    private fun isAdaptFloatZoneUnsupported(fn: Any, functionId: Int, area: Int): Boolean {
        if (area == 0) return false
        return runCatching {
            val getFloat = fn.javaClass.getMethod(
                "getCustomizeFunctionValue",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            )
            val current = (getFloat.invoke(fn, functionId, area) as? Number)?.toFloat()
            current != null && current <= -1.0e8f
        }.getOrDefault(false)
    }

    override fun writeAdaptInt(functionId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
        val fn = ensureAdaptFunction()
            ?: return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "ICarFunction unavailable")
        if (isAdaptIntZoneUnsupported(fn, functionId, area)) {
            return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "unsupported id=$functionId area=$area")
        }
        return runCatching {
            val m3 = runCatching {
                fn.javaClass.getMethod(
                    "setFunctionValue",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            val ok = if (m3 != null) {
                (m3.invoke(fn, functionId, area, value) as? Boolean) ?: true
            } else if (area == 0) {
                val m2 = fn.javaClass.getMethod(
                    "setFunctionValue",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                )
                (m2.invoke(fn, functionId, value) as? Boolean) ?: true
            } else {
                false
            }
            XingruiVehicleActuator.WriteAttempt(ok, "AdaptAPI", "id=$functionId area=$area val=$value")
        }.getOrElse { err ->
            XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", LogSanitizer.sanitize(err.message))
        }
    }

    override fun writeAdaptFloat(functionId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
        val fn = ensureAdaptFunction()
            ?: return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "ICarFunction unavailable")
        if (isAdaptFloatZoneUnsupported(fn, functionId, area)) {
            return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "unsupported float id=$functionId area=$area")
        }
        return runCatching {
            val m3 = runCatching {
                fn.javaClass.getMethod(
                    "setCustomizeFunctionValue",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            val ok = if (m3 != null) {
                (m3.invoke(fn, functionId, area, value) as? Boolean) ?: true
            } else {
                val m2 = fn.javaClass.getMethod(
                    "setCustomizeFunctionValue",
                    Int::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!,
                )
                (m2.invoke(fn, functionId, value) as? Boolean) ?: true
            }
            XingruiVehicleActuator.WriteAttempt(ok, "AdaptAPI", "id=$functionId area=$area float=$value")
        }.getOrElse { err ->
            XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", LogSanitizer.sanitize(err.message))
        }
    }

    override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
        val fn = ensureAdaptFunction()
            ?: return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "ICarFunction unavailable")
        val boolResult = runCatching {
            val mBool = fn.javaClass.getMethod(
                "setFunctionValue",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
            )
            val ok = (mBool.invoke(fn, functionId, area, value) as? Boolean) ?: true
            XingruiVehicleActuator.WriteAttempt(ok, "AdaptAPI", "id=$functionId area=$area bool=$value")
        }.getOrNull()
        if (boolResult != null && boolResult.success) return boolResult
        return writeAdaptInt(functionId, area, if (value) 1 else 0)
    }

    override fun writeVhalInt(propertyId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
        if (propertyId in XingruiVehicleActuator.FORBIDDEN_READ_ONLY_VHAL_IDS) {
            return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "blocked read-only safety domain")
        }
        val mgr = carPropertyManager
            ?: return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "CarPropertyManager unavailable")
        return runCatching {
            val method = runCatching {
                mgr.javaClass.getMethod(
                    "setIntProperty",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            if (method != null) {
                method.invoke(mgr, propertyId, area, value)
            } else {
                mgr.javaClass.getMethod(
                    "setProperty",
                    Class::class.java,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Any::class.java,
                ).invoke(mgr, Int::class.javaObjectType, propertyId, area, value)
            }
            XingruiVehicleActuator.WriteAttempt(
                true,
                "VHAL",
                "prop=0x${propertyId.toUInt().toString(16)} area=0x${area.toUInt().toString(16)} val=$value",
            )
        }.getOrElse { err ->
            XingruiVehicleActuator.WriteAttempt(false, "VHAL", LogSanitizer.sanitize(err.message))
        }
    }

    override fun writeVhalFloat(propertyId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
        if (propertyId in XingruiVehicleActuator.FORBIDDEN_READ_ONLY_VHAL_IDS) {
            return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "blocked read-only safety domain")
        }
        val mgr = carPropertyManager
            ?: return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "CarPropertyManager unavailable")
        return runCatching {
            val method = runCatching {
                mgr.javaClass.getMethod(
                    "setFloatProperty",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Float::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            if (method != null) {
                method.invoke(mgr, propertyId, area, value)
            } else {
                mgr.javaClass.getMethod(
                    "setProperty",
                    Class::class.java,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Any::class.java,
                ).invoke(mgr, Float::class.javaObjectType, propertyId, area, value)
            }
            XingruiVehicleActuator.WriteAttempt(
                true,
                "VHAL",
                "prop=0x${propertyId.toUInt().toString(16)} area=0x${area.toUInt().toString(16)} val=$value",
            )
        }.getOrElse { err ->
            XingruiVehicleActuator.WriteAttempt(false, "VHAL", LogSanitizer.sanitize(err.message))
        }
    }

    override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
        if (propertyId in XingruiVehicleActuator.FORBIDDEN_READ_ONLY_VHAL_IDS) {
            return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "blocked read-only safety domain")
        }
        val mgr = carPropertyManager
            ?: return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "CarPropertyManager unavailable")
        return runCatching {
            val method = runCatching {
                mgr.javaClass.getMethod(
                    "setBooleanProperty",
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Boolean::class.javaPrimitiveType!!,
                )
            }.getOrNull()
            if (method != null) {
                method.invoke(mgr, propertyId, area, value)
            } else {
                mgr.javaClass.getMethod(
                    "setProperty",
                    Class::class.java,
                    Int::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                    Any::class.java,
                ).invoke(mgr, Boolean::class.javaObjectType, propertyId, area, value)
            }
            XingruiVehicleActuator.WriteAttempt(
                true,
                "VHAL",
                "prop=0x${propertyId.toUInt().toString(16)} area=0x${area.toUInt().toString(16)} val=$value",
            )
        }.getOrElse { err ->
            XingruiVehicleActuator.WriteAttempt(false, "VHAL", LogSanitizer.sanitize(err.message))
        }
    }

    override fun readVhalIntWithStatus(propertyId: Int, area: Int): Pair<Int?, Int?>? {
        val mgr = carPropertyManager ?: return null
        return runCatching {
            val propVal = mgr.javaClass.getMethod(
                "getProperty",
                Class::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            ).invoke(mgr, Int::class.javaObjectType, propertyId, area) ?: return null
            val v = (propVal.javaClass.getMethod("getValue").invoke(propVal) as? Number)?.toInt()
            val st = (propVal.javaClass.getMethod("getStatus").invoke(propVal) as? Number)?.toInt()
            v to st
        }.getOrNull()
    }

    override fun queryVhalBounds(propertyId: Int, area: Int): XingruiVehicleActuator.Bounds? =
        vhalBoundsCache[propertyId to area] ?: vhalBoundsCache[propertyId to 0]

    /** 驾驶模式直写受限时，按标准 Intent 优雅拉起原车车辆设置（绝不破坏系统分区）。 */
    @SuppressLint("QueryPermissionsNeeded")
    override fun launchCarDriveModeSettingsFallback(): Boolean {
        val pm = appContext.packageManager
        for (pkg in CAR_SETTINGS_PACKAGES) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { appContext.startActivity(launch); true }.getOrDefault(false)) {
                    return true
                }
            }
        }
        for (action in CAR_SETTINGS_ACTIONS) {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (intent.resolveActivity(pm) != null) {
                if (runCatching { appContext.startActivity(intent); true }.getOrDefault(false)) {
                    return true
                }
            }
        }
        return runCatching {
            val fallback = Intent(Settings.ACTION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(fallback)
            true
        }.getOrDefault(false)
    }

    private fun refreshVhalBoundsLocked(mgr: Any) {
        runCatching {
            val list = mgr.javaClass.getMethod("getPropertyList").invoke(mgr) as? List<*> ?: return
            for (cfg in list) {
                if (cfg == null) continue
                val propId = cfg.javaClass.getMethod("getPropertyId").invoke(cfg) as? Int ?: continue
                val areas = (cfg.javaClass.getMethod("getAreaIds").invoke(cfg) as? IntArray)?.toList()
                    ?.ifEmpty { listOf(0) } ?: listOf(0)
                val minMethod = runCatching {
                    cfg.javaClass.getMethod("getMinValue", Int::class.javaPrimitiveType!!)
                }.getOrNull()
                val maxMethod = runCatching {
                    cfg.javaClass.getMethod("getMaxValue", Int::class.javaPrimitiveType!!)
                }.getOrNull()
                if (minMethod == null || maxMethod == null) continue
                for (area in areas) {
                    val minNum = (runCatching { minMethod.invoke(cfg, area) }.getOrNull() as? Number)?.toFloat()
                    val maxNum = (runCatching { maxMethod.invoke(cfg, area) }.getOrNull() as? Number)?.toFloat()
                    if (minNum != null && maxNum != null && minNum <= maxNum) {
                        vhalBoundsCache[propId to area] = XingruiVehicleActuator.Bounds(minNum, maxNum)
                    }
                }
            }
        }
    }

    private fun invokeFirstNoArg(target: Any, names: List<String>): Any? {
        for (name in names) {
            val v = runCatching { target.javaClass.getMethod(name).invoke(target) }.getOrNull()
            if (v != null) return v
        }
        return null
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            val oldAdapt = adaptCar
            adaptCar = null
            adaptFunction = null
            val oldVhal = androidCar
            androidCar = null
            carPropertyManager = null
            vhalBoundsCache.clear()
            runCatching { oldAdapt?.javaClass?.getMethod("disconnect")?.invoke(oldAdapt) }
            runCatching { oldVhal?.javaClass?.getMethod("disconnect")?.invoke(oldVhal) }
        }
    }

    companion object {
        private const val TAG = "xingrui-e02-transport"

        private val CAR_SETTINGS_PACKAGES = listOf(
            "com.geely.pma.settings",
            "com.flyme.auto.settings",
            "com.geely.carsettings",
            "com.ecarx.carsettings",
            "com.flyme.carsettings",
            "com.android.car.settings",
            "com.geely.vehiclecontrol",
        )

        private val CAR_SETTINGS_ACTIONS = listOf(
            "com.geely.carsettings.ACTION_DRIVE_MODE",
            "ecarx.intent.action.CAR_SETTINGS",
            "android.settings.CAR_SETTINGS",
        )
    }
}
