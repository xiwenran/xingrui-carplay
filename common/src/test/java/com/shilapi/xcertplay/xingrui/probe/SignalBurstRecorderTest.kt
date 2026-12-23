package com.shilapi.xcertplay.xingrui.probe

import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalBurstRecorderTest {
    @Test
    fun capturesTransientPulseChangesAcrossMultipleFrames() {
        val prev = linkedMapOf(
            "0x2140A360[a=0]" to "0(st=0)",
            "0x2140A595[a=0]" to "1(st=0)",
        )
        val timeline = mutableListOf<SignalBurstRecorder.TimelineChange>()

        // 第 1 帧：模拟点按 360 按钮脉冲跳变为 1
        SignalBurstRecorder.diffStateMap(
            offsetMs = 1_200L,
            channel = "VHAL",
            previous = prev,
            current = mapOf(
                "0x2140A360[a=0]" to "1(st=0)",
                "0x2140A595[a=0]" to "1(st=0)",
            ),
            out = timeline,
        )
        // 第 2 帧：2 秒后恢复为 0，同时驾驶模式切为 2
        SignalBurstRecorder.diffStateMap(
            offsetMs = 3_200L,
            channel = "VHAL",
            previous = prev,
            current = mapOf(
                "0x2140A360[a=0]" to "0(st=0)",
                "0x2140A595[a=0]" to "2(st=0)",
            ),
            out = timeline,
        )

        assertEquals(3, timeline.size)
        assertEquals("0x2140A360[a=0]", timeline[0].key)
        assertEquals("0(st=0)", timeline[0].oldVal)
        assertEquals("1(st=0)", timeline[0].newVal)
        assertEquals("0x2140A360[a=0]", timeline[1].key)
        assertEquals("1(st=0)", timeline[1].oldVal)
        assertEquals("0(st=0)", timeline[1].newVal)
        assertEquals("0x2140A595[a=0]", timeline[2].key)
        assertEquals("1(st=0)", timeline[2].oldVal)
        assertEquals("2(st=0)", timeline[2].newVal)
    }

    @Test
    fun filtersLogcatToAvmDriveModeAndSystemEventsWithCap() {
        val raw = sequenceOf(
            "12-21 23:40:01.001 D/NoiseTag: unrelated audio buffer tick",
            "12-21 23:40:01.420 I/ActivityManager: START u0 {act=ecarx.intent.action.OPEN_AVM cmp=com.geely.avm/.MainActivity}",
            "12-21 23:40:02.100 I/mtkfastavm: switch 360 view mode=2",
            "12-21 23:40:03.250 D/EcarxCarService: setDriveMode value=3",
            "12-21 23:40:04.000 D/Other: boring message",
        )
        val filtered = SignalBurstRecorder.filterLogcatLines(raw, maxLines = 2)
        assertEquals(2, filtered.size)
        assertTrue(filtered[0].contains("OPEN_AVM"))
        assertTrue(filtered[1].contains("mtkfastavm"))

        val expanded = SignalBurstRecorder.filterLogcatLines(
            sequenceOf(
                "12-22 21:44:01.001 D/VehicleModules: onPropertyChange 557885032 -> 1",
                "12-22 21:44:01.100 D/CarPropertyManager: setIntProperty 0x2140A654=3",
                "12-22 21:44:01.200 D/property.service: dispatch event",
                "12-22 21:44:01.300 D/DM_FUNC: DM_FUNC_STEERING_WHEEL_FEEL_SYNC_DRIVEMODE=1",
                "12-22 21:44:01.400 I/AutoKeyServer: custom key triggered",
                "12-22 21:44:01.500 I/KeyServer: handle seek next",
                "12-22 21:44:01.600 D/MediaSession: active state=3",
                "12-22 21:44:01.700 D/IrrelevantTag: drop me",
            ),
            maxLines = 20,
        )
        assertEquals(7, expanded.size)
    }

    @Test
    fun prioritizesVendorPropertiesBeforeStandardAndDropsNoise() {
        fun desc(id: Int, access: Int) = PropertyDescriptor(
            propertyId = id,
            names = listOf("P_${Integer.toHexString(id)}"),
            type = "INT32",
            areas = listOf(0),
            access = access,
            changeMode = 1,
            minimumRateHz = null,
            maximumRateHz = null,
        )
        val props = listOf(
            desc(0x11600207, access = 1), // 车速噪声，应剔除
            desc(0x11400400, access = 1), // 标准 int
            desc(0x2140A595, access = 2), // 仅写不可读，应剔除
            desc(0x2140A360, access = 1), // 厂商私有，应排首位
            desc(0x11600100, access = 1), // 标准 float，非厂商且非 int/bool，应剔除
            desc(0x2140A596, access = 3), // 厂商私有读写，应排次位
        )
        val ordered = SignalBurstRecorder.prioritizeVhalDescriptors(props)
        assertEquals(listOf(0x2140A360, 0x2140A596, 0x11400400), ordered.map { it.propertyId })
    }
}
