package com.shilapi.xcertplay.vehicle

import org.junit.Assert.*
import org.junit.Test

class VhalDeadbandFilterTest {
    @Test
    fun onChangeRuleUsesZeroHzAndSuppressesDuplicateValues() {
        val filter = VhalDeadbandFilter()
        val rule = filter.ruleFor(VehicleTelemetrySnapshot.STANDARD_GEAR, VhalDeadbandFilter.CHANGE_MODE_ONCHANGE)
        assertTrue(rule.onChange)
        assertEquals(0f, rule.rateHz, 0.001f)

        assertTrue(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_GEAR, 0, 8, 0, 1_000L, rule))
        assertFalse(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_GEAR, 0, 8, 0, 50_000L, rule))
        assertTrue(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_GEAR, 0, 4, 0, 50_100L, rule))
    }

    @Test
    fun continuousRuleCapsAt10HzFiltersJitterAndHonorsHeartbeat() {
        val filter = VhalDeadbandFilter()
        val rule = filter.ruleFor(
            VehicleTelemetrySnapshot.STANDARD_SPEED,
            VhalDeadbandFilter.CHANGE_MODE_CONTINUOUS,
            deviceMaxRateHz = 50f,
        )
        assertFalse(rule.onChange)
        assertTrue(rule.rateHz <= 10f)

        assertTrue(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_SPEED, 0, 10.0f, 0, 1_000L, rule))
        // 小于 0.15 m/s 抖动且未到心跳周期 → 抑制
        assertFalse(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_SPEED, 0, 10.05f, 0, 1_200L, rule))
        // 超过死区阈值 → 放行
        assertTrue(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_SPEED, 0, 10.25f, 0, 1_300L, rule))
        // 超过保鲜心跳 1200ms → 即使同值也放行保鲜
        assertTrue(filter.shouldEmit(VehicleTelemetrySnapshot.STANDARD_SPEED, 0, 10.25f, 0, 2_600L, rule))
    }

    @Test
    fun mixedObd2PropertyValueArrayIsAllowed() {
        val mixedObd2: Array<Any?> = arrayOf(
            intArrayOf(1, 2, 3),
            floatArrayOf(12.6f, 0.0f),
            byteArrayOf(0x01, 0x02),
            "OK",
            null,
        )
        assertTrue(AndroidCarPropertyBackend.isAllowedPropertyValue(mixedObd2))
        assertFalse(AndroidCarPropertyBackend.isAllowedPropertyValue(Any()))
    }
}
