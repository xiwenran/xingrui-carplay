package com.shilapi.xcertplay.vehicle

import kotlin.math.abs

/**
 * VHAL 事件回调死区与限频策略（E02 芯片零轮询铁律）：
 * - 离散属性（ON_CHANGE / changeMode == 1）：注册 0 Hz，仅值或状态变化时发射，静止期 0 唤醒；
 * - 连续属性（CONTINUOUS / changeMode == 2）：注册速率硬封顶 ≤ 10 Hz，叠加死区阈值过滤抖动，
 *   并在超过保鲜心跳间隔时放行一次以维持上游 2000ms 新鲜度校验契约。
 */
class VhalDeadbandFilter(
    private val defaultContinuousMaxHz: Float = MAX_CONTINUOUS_RATE_HZ,
) {
    data class Rule(
        val onChange: Boolean,
        val rateHz: Float,
        val deadband: Double = 0.0,
        val heartbeatMillis: Long = 0L,
    )

    private data class LastEmitted(
        val value: Any?,
        val status: Int,
        val emittedAtMillis: Long,
    )

    private val lock = Any()
    private val lastByKey = HashMap<Long, LastEmitted>()

    fun ruleFor(
        propertyId: Int,
        changeMode: Int,
        deviceMaxRateHz: Float? = null,
    ): Rule {
        val isOnChange = changeMode == CHANGE_MODE_ONCHANGE ||
            (changeMode != CHANGE_MODE_CONTINUOUS && propertyId in KNOWN_ONCHANGE_IDS)
        if (isOnChange) {
            return Rule(onChange = true, rateHz = 0f, deadband = 0.0, heartbeatMillis = 0L)
        }
        val desiredHz = when (propertyId) {
            VehicleTelemetrySnapshot.STANDARD_SPEED -> 10f
            VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE -> 1f
            else -> defaultContinuousMaxHz
        }
        val cappedHz = deviceMaxRateHz?.takeIf { it.isFinite() && it > 0f }
            ?.let { minOf(desiredHz, it, MAX_CONTINUOUS_RATE_HZ) }
            ?: minOf(desiredHz, MAX_CONTINUOUS_RATE_HZ)
        val (deadband, heartbeatMs) = when (propertyId) {
            VehicleTelemetrySnapshot.STANDARD_SPEED -> 0.15 to 1_200L
            VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE -> 0.25 to 15_000L
            else -> 0.05 to 1_500L
        }
        return Rule(
            onChange = false,
            rateHz = cappedHz,
            deadband = deadband,
            heartbeatMillis = heartbeatMs,
        )
    }

    fun shouldEmit(
        propertyId: Int,
        areaId: Int,
        value: Any?,
        status: Int,
        nowMillis: Long,
        rule: Rule,
    ): Boolean = synchronized(lock) {
        val key = (propertyId.toLong() shl 32) or (areaId.toLong() and 0xffffffffL)
        val prev = lastByKey[key]
        if (prev == null) {
            lastByKey[key] = LastEmitted(value, status, nowMillis)
            return true
        }
        if (prev.status != status) {
            lastByKey[key] = LastEmitted(value, status, nowMillis)
            return true
        }
        if (rule.onChange) {
            if (!valuesEqual(prev.value, value)) {
                lastByKey[key] = LastEmitted(value, status, nowMillis)
                return true
            }
            return false
        }
        if (rule.heartbeatMillis > 0L && nowMillis - prev.emittedAtMillis >= rule.heartbeatMillis) {
            lastByKey[key] = LastEmitted(value, status, nowMillis)
            return true
        }
        val changedEnough = if (prev.value is Number && value is Number) {
            abs(prev.value.toDouble() - value.toDouble()) >= rule.deadband
        } else {
            !valuesEqual(prev.value, value)
        }
        if (changedEnough) {
            lastByKey[key] = LastEmitted(value, status, nowMillis)
            return true
        }
        return false
    }

    fun clear() = synchronized(lock) { lastByKey.clear() }

    private fun valuesEqual(a: Any?, b: Any?): Boolean = when {
        a === b -> true
        a == null || b == null -> false
        a is IntArray && b is IntArray -> a.contentEquals(b)
        a is FloatArray && b is FloatArray -> a.contentEquals(b)
        a is LongArray && b is LongArray -> a.contentEquals(b)
        a is ByteArray && b is ByteArray -> a.contentEquals(b)
        a is Array<*> && b is Array<*> -> a.contentDeepEquals(b)
        else -> a == b
    }

    companion object {
        const val CHANGE_MODE_STATIC = 0
        const val CHANGE_MODE_ONCHANGE = 1
        const val CHANGE_MODE_CONTINUOUS = 2
        const val MAX_CONTINUOUS_RATE_HZ = 10f

        private val KNOWN_ONCHANGE_IDS = setOf(
            VehicleTelemetrySnapshot.STANDARD_GEAR,
            0x11400401, // CURRENT_GEAR
            0x11200308, // FUEL_DOOR_OPEN
        )
    }
}
