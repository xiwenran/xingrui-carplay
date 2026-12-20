package com.shilapi.xcertplay.xingrui.cockpit

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingruiCockpitCoordinatorTest {

    @Test
    fun `short steering press under 800ms passes through without triggering drawer`() {
        val triggered = mutableListOf<Int>()
        val detector = SteeringLongPressDetector(
            thresholdMs = 800L,
            onLongPressTriggered = { triggered += it },
        )

        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, repeatCount = 0, eventTimeMs = 1_000L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, repeatCount = 1, eventTimeMs = 1_500L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, repeatCount = 0, eventTimeMs = 1_650L))
        assertTrue(triggered.isEmpty())
    }

    @Test
    fun `holding steering key 800ms triggers drawer exactly once and consumes release`() {
        val triggered = mutableListOf<Int>()
        val detector = SteeringLongPressDetector(
            thresholdMs = 800L,
            onLongPressTriggered = { triggered += it },
        )

        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_STAR, repeatCount = 0, eventTimeMs = 2_000L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_STAR, repeatCount = 2, eventTimeMs = 2_600L))
        // 满 800ms 触发一次并开始消费
        assertTrue(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_STAR, repeatCount = 4, eventTimeMs = 2_820L))
        // 后续长按重复帧消费但不重复触发
        assertTrue(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_STAR, repeatCount = 6, eventTimeMs = 3_100L))
        // 抬起事件被消费，防误切歌
        assertTrue(detector.onKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_STAR, repeatCount = 0, eventTimeMs = 3_200L))

        assertEquals(listOf(KeyEvent.KEYCODE_STAR), triggered)

        // 下一轮短按恢复正常透传
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_STAR, repeatCount = 0, eventTimeMs = 4_000L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_STAR, repeatCount = 0, eventTimeMs = 4_150L))
        assertEquals(1, triggered.size)
    }

    @Test
    fun `ineligible key codes are always ignored`() {
        var count = 0
        val detector = SteeringLongPressDetector(onLongPressTriggered = { count++ })

        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, repeatCount = 0, eventTimeMs = 100L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP, repeatCount = 10, eventTimeMs = 2_000L))
        assertFalse(detector.onKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP, repeatCount = 0, eventTimeMs = 2_100L))
        assertEquals(0, count)
    }
}
