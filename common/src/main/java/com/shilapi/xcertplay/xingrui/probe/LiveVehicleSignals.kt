package com.shilapi.xcertplay.xingrui.probe

import android.content.Context
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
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

    fun estimatedRangeKm(avgLitersPer100Km: Float = 6.9f): Int? =
        fuelRemainingLiters?.takeIf { it > 0f }?.let { liters ->
            ((liters / avgLitersPer100Km.coerceAtLeast(3.5f)) * 100f).toInt().coerceIn(0, 999)
        }

    fun fuelPercent(tankCapacityLiters: Float = 50f): Int? =
        fuelRemainingLiters?.takeIf { it >= 0f }?.let { liters ->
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
        const val PROP_DRIVE_MODE_CANDIDATE = 0x2140A595
        const val PROP_BATTERY_12V_RAW = 0x21408006
        const val PROP_TIRE_PRESSURE = 0x17600309
        const val PROP_TIRE_TEMP_FL = 0x2140A460
        const val PROP_TIRE_TEMP_FR = 0x2140A461
        const val PROP_TIRE_TEMP_RL = 0x2140A462
        const val PROP_TIRE_TEMP_RR = 0x2140A463
        const val PROP_ENGINE_OIL_TEMP = 0x11600304
        const val PROP_OUTSIDE_TEMP = 0x11600703
        const val PROP_FUEL_LEVEL = 0x11600307

        const val AREA_TIRE_FL = 0x1
        const val AREA_TIRE_FR = 0x2
        const val AREA_TIRE_RL = 0x4
        const val AREA_TIRE_RR = 0x8

        val WATCHED_PROPERTIES: List<Int> = listOf(
            PROP_DRIVE_MODE_CANDIDATE,
            PROP_BATTERY_12V_RAW,
            PROP_TIRE_PRESSURE,
            PROP_TIRE_TEMP_FL,
            PROP_TIRE_TEMP_FR,
            PROP_TIRE_TEMP_RL,
            PROP_TIRE_TEMP_RR,
            PROP_ENGINE_OIL_TEMP,
            PROP_OUTSIDE_TEMP,
            PROP_FUEL_LEVEL,
        )

        fun decodeBattery12vVolts(raw: Any?): Double? = (raw as? Number)?.toDouble()?.div(10.0)

        fun decodeTireTempCelsius(raw: Any?): Int? = (raw as? Number)?.toInt()?.minus(40)

        fun applySample(
            current: LiveVehicleSignalsSnapshot,
            sample: RawPropertySample,
        ): LiveVehicleSignalsSnapshot {
            // 未点火 ACC 态离线脏缓存 (status != 0) 不作为实时有效读数展示
            if (sample.status != 0) return current
            val value = sample.value ?: return current
            return when (sample.key.propertyId) {
                PROP_DRIVE_MODE_CANDIDATE ->
                    (value as? Number)?.toInt()?.let { current.copy(driveModeRaw = it) } ?: current
                PROP_BATTERY_12V_RAW ->
                    decodeBattery12vVolts(value)?.let { current.copy(batteryVoltageV = it) } ?: current
                PROP_ENGINE_OIL_TEMP ->
                    (value as? Number)?.toFloat()?.let { current.copy(oilTempC = it) } ?: current
                PROP_TIRE_PRESSURE -> {
                    val kpa = (value as? Number)?.toFloat() ?: return current
                    when (sample.key.areaId) {
                        AREA_TIRE_FL -> current.copy(tirePressureFlKpa = kpa)
                        AREA_TIRE_FR -> current.copy(tirePressureFrKpa = kpa)
                        AREA_TIRE_RL -> current.copy(tirePressureRlKpa = kpa)
                        AREA_TIRE_RR -> current.copy(tirePressureRrKpa = kpa)
                        else -> current
                    }
                }
                PROP_TIRE_TEMP_FL ->
                    decodeTireTempCelsius(value)?.let { current.copy(tireTempFlC = it) } ?: current
                PROP_TIRE_TEMP_FR ->
                    decodeTireTempCelsius(value)?.let { current.copy(tireTempFrC = it) } ?: current
                PROP_TIRE_TEMP_RL ->
                    decodeTireTempCelsius(value)?.let { current.copy(tireTempRlC = it) } ?: current
                PROP_TIRE_TEMP_RR ->
                    decodeTireTempCelsius(value)?.let { current.copy(tireTempRrC = it) } ?: current
                PROP_OUTSIDE_TEMP ->
                    (value as? Number)?.toFloat()?.takeIf { it in -45f..75f }
                        ?.let { current.copy(outsideTempC = it) } ?: current
                PROP_FUEL_LEVEL -> {
                    val rawFuel = (value as? Number)?.toFloat() ?: return current
                    val liters = if (rawFuel > 200f) rawFuel / 1000f else rawFuel
                    if (liters in 0f..80f) current.copy(fuelRemainingLiters = liters) else current
                }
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
                    val mode = if (propId == LiveVehicleSignalsSnapshot.PROP_ENGINE_OIL_TEMP) {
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
            PropertyKey(LiveVehicleSignalsSnapshot.PROP_FUEL_LEVEL, 0),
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
