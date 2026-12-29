package com.shilapi.xcertplay.xingrui.probe

import android.content.Context
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import com.shilapi.xcertplay.xingrui.vhal.VhalEventBus
import java.io.Closeable
import java.util.Locale

/**
 * 25 款星瑞已破案 VHAL 实时只读车况对账卡模型与采样器：
 * - 驾驶模式候选：0x2140A595 (INT32, area 0x0)
 * - 12V 蓄电池电压：0x21408006 (INT32, area 0x0 -> raw / 10.0 V)
 * - 四轮胎压：0x17600309 (FLOAT32, areas 0x1=左前, 0x2=右前, 0x4=左后, 0x8=右后, kPa)
 * - 四轮胎温：0x2140A460..0x2140A463 (INT32, area 0x0 -> raw - 40 ℃)
 * - 机油温度：0x11600304 (FLOAT32, area 0x0, ℃)
 *
 * 严格遵循零轮询与 0 耗电红线：仅在设置页打开期间通过 VhalEventBus 回调订阅，退出即 close()。
 */
data class LiveVehicleSignalsSnapshot(
    val connected: Boolean = false,
    val statusNote: String = "待连接车身信号",
    val driveModeRaw: Int? = null,
    val batteryVoltageV: Double? = null,
    val oilTempC: Float? = null,
    val tirePressureFlKpa: Float? = null,
    val tirePressureFrKpa: Float? = null,
    val tirePressureRlKpa: Float? = null,
    val tirePressureRrKpa: Float? = null,
    val tireTempFlC: Int? = null,
    val tireTempFrC: Int? = null,
    val tireTempRlC: Int? = null,
    val tireTempRrC: Int? = null,
    val outsideTempC: Float? = null,
    val fuelRemainingLiters: Float? = null,
    val fuelPercentExact: Int? = null,
    val oilTempFromVendor: Boolean = false,
    val engineRpm: Float? = null,
) {
    fun formatDriveMode(): String = driveModeRaw?.let { "$it (0x${it.toUInt().toString(16)})" } ?: "—"

    fun formatDriveModeUi(): String = when (driveModeRaw) {
        1 -> "经济"
        2 -> "舒适"
        3 -> "运动"
        4 -> "智能"
        null -> "未启动"
        else -> "模式 $driveModeRaw"
    }

    fun formatBatteryVoltage(): String =
        batteryVoltageV?.let { String.format(Locale.US, "%.1f V", it) } ?: "—"

    fun formatOilTemp(): String =
        oilTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "—"

    fun formatOilTempUi(): String =
        oilTempC?.let { String.format(Locale.US, "%.0f °C", it) } ?: "—"

    fun formatOutsideTempUi(): String =
        outsideTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "—"

    fun formatEngineRpm(): String =
        engineRpm?.let { "${it.toInt()} RPM" } ?: "—"

    fun estimatedRangeKm(avgLitersPer100Km: Float = 6.9f): Int? =
        fuelRemainingLiters?.takeIf { it > 0f }?.let { liters ->
            ((liters / avgLitersPer100Km.coerceAtLeast(3.5f)) * 100f).toInt().coerceIn(0, 999)
        }

    fun fuelPercent(tankCapacityLiters: Float = 50f): Int? =
        fuelPercentExact ?: fuelRemainingLiters?.takeIf { it >= 0f }?.let { liters ->
            ((liters / tankCapacityLiters.coerceAtLeast(10f)) * 100f).toInt().coerceIn(0, 100)
        }

    fun formatTireWheel(label: String, pressureKpa: Float?, tempC: Int?): String {
        val p = pressureKpa?.let {
            String.format(Locale.US, "%.0f kPa (%.2f bar)", it, it / 100f)
        } ?: "—"
        val t = tempC?.let { "$it °C" } ?: "—"
        return "$label：$p · $t"
    }

    fun formatTireWheelUi(label: String, pressureKpa: Float?, tempC: Int?): String {
        val p = pressureKpa?.let {
            String.format(Locale.US, "%.2f bar", it / 100f)
        } ?: "—"
        val t = tempC?.let { "$it °C" } ?: "—"
        return "$label  $p · $t"
    }

    companion object {
        val PROP_DRIVE_MODE_CANDIDATE: Int get() = ObfuscatedVault.propDriveModeVendor
        val PROP_BATTERY_12V_RAW: Int get() = ObfuscatedVault.propBattery12vVendor
        const val PROP_TIRE_PRESSURE = 0x17600309
        val PROP_TIRE_TEMP_FL: Int get() = ObfuscatedVault.propTireTempFl
        val PROP_TIRE_TEMP_FR: Int get() = ObfuscatedVault.propTireTempFr
        val PROP_TIRE_TEMP_RL: Int get() = ObfuscatedVault.propTireTempRl
        val PROP_TIRE_TEMP_RR: Int get() = ObfuscatedVault.propTireTempRr
        const val PROP_ENGINE_OIL_TEMP = 0x11600304 // AOSP Toy Vehicle 恒定 101.0(st=3) 假桩，仅在 st==0 时接受
        val PROP_COOLANT_OIL_TEMP_VENDOR: Int get() = ObfuscatedVault.propCoolantTempVendor
        const val PROP_OUTSIDE_TEMP = 0x11600703 // 5 份实车探针恒定 25.0(st=3) 假桩，严禁放行 st=3
        const val PROP_FUEL_LEVEL = 0x11600307 // 实车恒定 15000.0(st=3) 假桩，严禁放行 st=3
        val PROP_FUEL_PERCENT_VENDOR: Int get() = ObfuscatedVault.propFuelPercentVendor
        const val PROP_ENGINE_RPM_VENDOR = 0x2140A609 // 实车热车怠速 3230..3256 (st=3) -> raw / 4.0f RPM
        const val PROP_AVM_DISPLAY_SWITCH_VENDOR = 0x2140A654 // 实车原车 360 开关 (3=开, 4=关, st=3)
        const val PROP_AVM_SHOW_MODE_VENDOR = 0x2140A668 // 实车原车 360 显示回调 (1=开, 0/3=关, st=0/3)
        const val PROP_VEHICLE_SPEED_VENDOR = 0x2140A258 // 吉利 Vendor 车速回调 (st=0/3)
        const val PROP_TURN_SIGNAL_STD = 0x11400408 // 实车标准转向灯 (0=关, 2=左, 1=右, 3=双闪, st=3)

        const val XINGRUI_TANK_CAPACITY_LITERS = 50.0f

        const val AREA_TIRE_FL = 0x1
        const val AREA_TIRE_FR = 0x2
        const val AREA_TIRE_RL = 0x4
        const val AREA_TIRE_RR = 0x8

        // 吉利 E02 VHAL 对已实锤鲜活厂商属性恒定标记 CarPropertyValue.STATUS_ERROR (3)，须按白名单+哨兵过滤放行
        private const val VHAL_STATUS_AVAILABLE = 0
        private const val VHAL_STATUS_ECARX_VENDOR_LIVE = 3

        val WATCHED_PROPERTIES: List<Int> = listOf(
            PROP_DRIVE_MODE_CANDIDATE,
            PROP_BATTERY_12V_RAW,
            PROP_TIRE_PRESSURE,
            PROP_TIRE_TEMP_FL,
            PROP_TIRE_TEMP_FR,
            PROP_TIRE_TEMP_RL,
            PROP_TIRE_TEMP_RR,
            PROP_COOLANT_OIL_TEMP_VENDOR,
            PROP_ENGINE_OIL_TEMP,
            PROP_OUTSIDE_TEMP,
            PROP_FUEL_PERCENT_VENDOR,
            PROP_FUEL_LEVEL,
            PROP_ENGINE_RPM_VENDOR,
        )

        /** 解码 12V 蓄电池电压（0x21408006: raw/10.0V），过滤 CAN 0/255 哨兵与非物理量程（仅放行 8.5V..16.5V）。 */
        fun decodeBattery12vVolts(raw: Any?): Double? {
            val rawInt = (raw as? Number)?.toInt() ?: return null
            if (rawInt !in 85..165) return null
            return rawInt / 10.0
        }

        /** 解码四轮胎温（0x2140A460..463: raw - 40°C），严格过滤 raw=0(-40°C) 与 raw=255 CAN 未就绪哨兵，防止误报同轴温差。 */
        fun decodeTireTempCelsius(raw: Any?): Int? {
            val rawInt = (raw as? Number)?.toInt() ?: return null
            if (rawInt !in 15..170) return null
            return rawInt - 40
        }

        /** 解码星瑞厂商真实发动机水温/油温（0x2140A379: raw - 40°C），过滤 raw=0/255 哨兵（仅放行 -25°C..155°C）。 */
        fun decodeVendorEngineTempCelsius(raw: Any?): Float? {
            val rawInt = (raw as? Number)?.toInt() ?: return null
            if (rawInt !in 15..195) return null
            return (rawInt - 40).toFloat()
        }

        /** 解码星瑞厂商真实发动机转速（0x2140A609: raw / 4.0f RPM），过滤 0 / 65535 哨兵与超物理量程值（放行 1..40000 -> 0.25..10000 RPM）。 */
        fun decodeEngineRpm(raw: Any?): Float? {
            val rawInt = (raw as? Number)?.toInt() ?: return null
            if (rawInt <= 0 || rawInt == 65535 || rawInt > 40_000) return null
            return rawInt / 4.0f
        }

        /** 判定给定 VHAL 属性的 status 是否可接受（彻底封堵 0x11600703/0x11600307/0x11600304 的 st=3 假桩值）。 */
        fun isAcceptedPropertyStatus(propertyId: Int, status: Int): Boolean {
            if (status == VHAL_STATUS_AVAILABLE) return true
            if (status == VHAL_STATUS_ECARX_VENDOR_LIVE) {
                return propertyId == PROP_BATTERY_12V_RAW ||
                    propertyId == PROP_TIRE_TEMP_FL ||
                    propertyId == PROP_TIRE_TEMP_FR ||
                    propertyId == PROP_TIRE_TEMP_RL ||
                    propertyId == PROP_TIRE_TEMP_RR ||
                    propertyId == PROP_COOLANT_OIL_TEMP_VENDOR ||
                    propertyId == PROP_ENGINE_RPM_VENDOR ||
                    propertyId == PROP_AVM_DISPLAY_SWITCH_VENDOR ||
                    propertyId == PROP_AVM_SHOW_MODE_VENDOR ||
                    propertyId == PROP_VEHICLE_SPEED_VENDOR ||
                    propertyId == PROP_TURN_SIGNAL_STD
            }
            return false
        }

        fun applySample(
            current: LiveVehicleSignalsSnapshot,
            sample: RawPropertySample,
        ): LiveVehicleSignalsSnapshot {
            if (!isAcceptedPropertyStatus(sample.key.propertyId, sample.status)) return current
            val value = sample.value ?: return current
            return when (sample.key.propertyId) {
                PROP_DRIVE_MODE_CANDIDATE ->
                    (value as? Number)?.toInt()?.let {
                        if (it == current.driveModeRaw) current else current.copy(driveModeRaw = it)
                    } ?: current
                PROP_BATTERY_12V_RAW ->
                    decodeBattery12vVolts(value)?.let {
                        if (it == current.batteryVoltageV) current else current.copy(batteryVoltageV = it)
                    } ?: current
                PROP_COOLANT_OIL_TEMP_VENDOR ->
                    decodeVendorEngineTempCelsius(value)?.let {
                        if (it == current.oilTempC && current.oilTempFromVendor) {
                            current
                        } else {
                            current.copy(oilTempC = it, oilTempFromVendor = true)
                        }
                    } ?: current
                PROP_ENGINE_OIL_TEMP -> {
                    // 仅当 st==0 真实可用且尚无 0x2140A379 实车读数时才采用
                    if (current.oilTempFromVendor) return current
                    (value as? Number)?.toFloat()?.takeIf { it in -30f..160f }?.let {
                        if (it == current.oilTempC) current else current.copy(oilTempC = it)
                    } ?: current
                }
                PROP_TIRE_PRESSURE -> {
                    val kpa = (value as? Number)?.toFloat()?.takeIf { it in 50f..450f } ?: return current
                    when (sample.key.areaId) {
                        AREA_TIRE_FL -> if (kpa == current.tirePressureFlKpa) current else current.copy(tirePressureFlKpa = kpa)
                        AREA_TIRE_FR -> if (kpa == current.tirePressureFrKpa) current else current.copy(tirePressureFrKpa = kpa)
                        AREA_TIRE_RL -> if (kpa == current.tirePressureRlKpa) current else current.copy(tirePressureRlKpa = kpa)
                        AREA_TIRE_RR -> if (kpa == current.tirePressureRrKpa) current else current.copy(tirePressureRrKpa = kpa)
                        else -> current
                    }
                }
                PROP_TIRE_TEMP_FL ->
                    decodeTireTempCelsius(value)?.let {
                        if (it == current.tireTempFlC) current else current.copy(tireTempFlC = it)
                    } ?: current
                PROP_TIRE_TEMP_FR ->
                    decodeTireTempCelsius(value)?.let {
                        if (it == current.tireTempFrC) current else current.copy(tireTempFrC = it)
                    } ?: current
                PROP_TIRE_TEMP_RL ->
                    decodeTireTempCelsius(value)?.let {
                        if (it == current.tireTempRlC) current else current.copy(tireTempRlC = it)
                    } ?: current
                PROP_TIRE_TEMP_RR ->
                    decodeTireTempCelsius(value)?.let {
                        if (it == current.tireTempRrC) current else current.copy(tireTempRrC = it)
                    } ?: current
                PROP_OUTSIDE_TEMP ->
                    // 仅 st==0 才放行（st==3 恒定 25.0 假桩已在 isAcceptedPropertyStatus 拦截）
                    (value as? Number)?.toFloat()?.takeIf { it in -45f..75f }?.let {
                        if (it == current.outsideTempC) current else current.copy(outsideTempC = it)
                    } ?: current
                PROP_FUEL_PERCENT_VENDOR -> {
                    val pct = (value as? Number)?.toInt()?.takeIf { it in 0..100 } ?: return current
                    val liters = (pct / 100f) * XINGRUI_TANK_CAPACITY_LITERS
                    if (pct == current.fuelPercentExact && current.fuelRemainingLiters == liters) {
                        current
                    } else {
                        current.copy(fuelPercentExact = pct, fuelRemainingLiters = liters)
                    }
                }
                PROP_FUEL_LEVEL -> {
                    // 仅 st==0 才放行（st==3 恒定 15000.0 假桩已拦截），且不覆盖已有的精确百分比换算值
                    if (current.fuelPercentExact != null) return current
                    val rawFuel = (value as? Number)?.toFloat() ?: return current
                    val liters = if (rawFuel > 200f) rawFuel / 1000f else rawFuel
                    if (liters in 0f..80f && liters != current.fuelRemainingLiters) {
                        current.copy(fuelRemainingLiters = liters)
                    } else {
                        current
                    }
                }
                PROP_ENGINE_RPM_VENDOR ->
                    decodeEngineRpm(value)?.let {
                        if (it == current.engineRpm) current else current.copy(engineRpm = it)
                    } ?: current
                else -> current
            }
        }
    }
}

/**
 * 纯只读实时车况订阅器（由设置页生命周期严格管控：打开设置页启动，离开设置页/STRMODE 立即 close）。
 */
class LiveVehicleSignalsMonitor(
    private val backend: VehiclePropertyBackend,
    private val onUpdate: (LiveVehicleSignalsSnapshot) -> Unit,
) : Closeable {
    constructor(context: Context, onUpdate: (LiveVehicleSignalsSnapshot) -> Unit) :
        this(AndroidCarPropertyBackend(context.applicationContext), onUpdate)

    private val lock = Any()
    private val bus = VhalEventBus(backend)
    private val subscriptions = mutableListOf<Closeable>()
    private var snapshot = LiveVehicleSignalsSnapshot()
    @Volatile private var closed = false

    /** 必须在后台 IO 线程调用：建立 VHAL 连接、读取一次初始只读值并注册 ON_CHANGE 回调。 */
    fun startAndReadInitial() {
        if (closed) return
        val started = runCatching { bus.start() }.getOrDefault(false)
        if (!started) {
            updateSnapshot {
                it.copy(
                    connected = false,
                    statusNote = "非车机环境",
                )
            }
            return
        }
        val deadline = System.currentTimeMillis() + 1_200L
        while (!closed && !backend.isConnected && System.currentTimeMillis() < deadline) {
            runCatching { Thread.sleep(60L) }
        }
        if (closed) return
        if (!backend.isConnected) {
            updateSnapshot {
                it.copy(
                    connected = false,
                    statusNote = "车身连接等待中",
                )
            }
            return
        }

        synchronized(lock) {
            if (closed) return
            if (subscriptions.isEmpty()) {
                LiveVehicleSignalsSnapshot.WATCHED_PROPERTIES.forEach { propId ->
                    val mode = if (propId == LiveVehicleSignalsSnapshot.PROP_ENGINE_OIL_TEMP ||
                        propId == LiveVehicleSignalsSnapshot.PROP_ENGINE_RPM_VENDOR
                    ) {
                        VhalDeadbandFilter.CHANGE_MODE_CONTINUOUS
                    } else {
                        VhalDeadbandFilter.CHANGE_MODE_ONCHANGE
                    }
                    subscriptions += bus.subscribe(propId, mode) { sample ->
                        if (!closed) {
                            updateSnapshot { cur ->
                                LiveVehicleSignalsSnapshot.applySample(
                                    cur.copy(connected = true, statusNote = "实时同步中"),
                                    sample,
                                )
                            }
                        }
                    }
                }
            }
        }
        refreshOnce()
    }

    /** 后台 IO 线程触发一次纯只读全量重读。 */
    fun refreshOnce() {
        if (closed || !backend.isConnected) return
        val keys = listOf(
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_ENGINE_OIL_TEMP, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_FL),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_FR),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_RL),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_RR),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_OUTSIDE_TEMP, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_FUEL_LEVEL, 0),
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_ENGINE_RPM_VENDOR, 0),
        )
        var next = synchronized(lock) { snapshot.copy(connected = true, statusNote = "实时同步中") }
        for (key in keys) {
            if (closed) return
            val sample = runCatching { backend.readRaw(key) }.getOrNull() ?: continue
            next = LiveVehicleSignalsSnapshot.applySample(next, sample)
        }
        synchronized(lock) {
            if (closed) return
            snapshot = next
        }
        onUpdate(next)
    }

    private fun updateSnapshot(transform: (LiveVehicleSignalsSnapshot) -> LiveVehicleSignalsSnapshot) {
        val next = synchronized(lock) {
            if (closed) return
            transform(snapshot).also { snapshot = it }
        }
        onUpdate(next)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            subscriptions.forEach { runCatching { it.close() } }
            subscriptions.clear()
        }
        runCatching { bus.close() }
    }
}
