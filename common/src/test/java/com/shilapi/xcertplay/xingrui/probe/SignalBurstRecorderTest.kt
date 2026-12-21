package com.shilapi.xcertplay.xingrui.probe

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
        assertEquals("0(st=0)", timeline[1].newVal)
        assertEquals("0x2140A595[a=0]", timeline[2].key)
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
    }
}
