package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayHid
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.BplistCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchCoalescingQueueTest {
    private fun down(x: Double) = listOf(AirPlayContact(id = 0, x = x, y = 0.5, down = true))
    private fun up(x: Double) = listOf(AirPlayContact(id = 0, x = x, y = 0.5, down = false))

    @Test
    fun coalescesConsecutiveMovesWhilePreservingTwoTrailingSamplesForFlingVelocity() {
        val q = TouchCoalescingQueue()
        assertTrue(q.enqueue(down(0.1)))   // DOWN
        assertFalse(q.enqueue(down(0.2)))  // MOVE 1 (evicted when MOVE 3 arrives)
        assertFalse(q.enqueue(down(0.3)))  // MOVE 2 (kept as velocity anchor)
        assertFalse(q.enqueue(down(0.4)))  // MOVE 3 (kept as latest move)
        assertFalse(q.enqueue(up(0.4)))    // UP

        val sent = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { sent.add(it) })

        assertEquals(4, sent.size)
        assertEquals(0.1, sent[0][0].x, 1e-6)
        assertTrue(sent[0][0].down)
        assertEquals(0.3, sent[1][0].x, 1e-6)
        assertTrue(sent[1][0].down)
        assertEquals(0.4, sent[2][0].x, 1e-6)
        assertTrue(sent[2][0].down)
        assertEquals(0.4, sent[3][0].x, 1e-6)
        assertFalse(sent[3][0].down)
    }

    @Test
    fun preservesStrictOrderAcrossRapidUpThenNewDownAndMove() {
        val q = TouchCoalescingQueue()
        assertTrue(q.enqueue(down(0.1)))  // Gesture 1 DOWN
        assertFalse(q.enqueue(up(0.1)))   // Gesture 1 UP
        assertFalse(q.enqueue(down(0.5))) // Gesture 2 DOWN
        assertFalse(q.enqueue(down(0.6))) // Gesture 2 MOVE 1
        assertFalse(q.enqueue(down(0.7))) // Gesture 2 MOVE 2
        assertFalse(q.enqueue(down(0.8))) // Gesture 2 MOVE 3 (evicts MOVE 1, keeps 0.7 -> 0.8)

        val sent = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { sent.add(it) })

        assertEquals(5, sent.size)
        assertEquals(0.1, sent[0][0].x, 1e-6)
        assertTrue(sent[0][0].down)
        assertEquals(0.1, sent[1][0].x, 1e-6)
        assertFalse(sent[1][0].down)
        assertEquals(0.5, sent[2][0].x, 1e-6)
        assertTrue(sent[2][0].down)
        assertEquals(0.7, sent[3][0].x, 1e-6)
        assertTrue(sent[3][0].down)
        assertEquals(0.8, sent[4][0].x, 1e-6)
        assertTrue(sent[4][0].down)
    }

    @Test
    fun recoversAfterSessionDisconnectDuringDrain() {
        val q = TouchCoalescingQueue()
        assertTrue(q.enqueue(down(0.2)))
        assertFalse(q.enqueue(down(0.3)))

        var alive = false
        val dropped = mutableListOf<List<AirPlayContact>>()
        // 模拟 session 变更导致 canContinue=false 提前退出，必须安全复位 drainScheduled
        q.drain(canContinue = { alive }, send = { dropped.add(it) })
        assertTrue(dropped.isEmpty())

        // 重连新会话后，必须能够重新调度并正常发送，绝不永久死锁
        alive = true
        assertTrue(q.enqueue(down(0.7)))
        assertFalse(q.enqueue(down(0.9)))
        val reconnectedSent = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { alive }, send = { reconnectedSent.add(it) })

        assertEquals(2, reconnectedSent.size)
        assertEquals(0.7, reconnectedSent[0][0].x, 1e-6)
        assertEquals(0.9, reconnectedSent[1][0].x, 1e-6)
    }

    @Test
    fun fastPrecompiledTouchBplistMatchesFullEncoderByteForByteAndKeepsPointerSlotStable() {
        // Finger 1 (pointerId = 1) remains down after finger 0 lifted -> must stay in slot 1 without jumping to slot 0
        val report = AirPlayHid.touchReport(
            listOf(AirPlayContact(id = 1, x = 960.0, y = 540.0, down = true)),
        )
        assertEquals(0, report[0].toInt())
        assertEquals(0, report[1].toInt()) // slot 0 is up
        assertEquals(1, report[6].toInt())
        assertEquals(1, report[7].toInt()) // slot 1 is down

        val expected = BplistCodec.encode(
            linkedMapOf(
                "type" to "hidSendReport",
                "uuid" to AirPlayHid.TOUCH_HID_UID.toString(16),
                "hidReport" to report,
            ),
        )
        val reuse = ByteArray(expected.size)
        // Populate initial template bytes via non-reused call, then verify in-place reuse
        val firstFast = AirPlaySession.encodeTouchCommandBplistFast(report)
        assertArrayEquals(expected, firstFast)

        System.arraycopy(firstFast, 0, reuse, 0, firstFast.size)
        val secondReport = AirPlayHid.touchReport(
            listOf(AirPlayContact(id = 0, x = 320.0, y = 240.0, down = true)),
        )
        val expectedSecond = BplistCodec.encode(
            linkedMapOf(
                "type" to "hidSendReport",
                "uuid" to AirPlayHid.TOUCH_HID_UID.toString(16),
                "hidReport" to secondReport,
            ),
        )
        val reusedFast = AirPlaySession.encodeTouchCommandBplistFast(secondReport, reuse)
        assertTrue(reusedFast === reuse)
        assertArrayEquals(expectedSecond, reusedFast)
    }

    @Test
    fun fullFidelityPassthroughWindowEmitsEverySampleWhenUncongestedAndEvictsOldestWhenBacklogged() {
        val q = TouchCoalescingQueue(maxTrailingMovesBeforeCoalesce = 6)
        assertTrue(q.enqueue(down(0.10)))
        for (i in 1..6) {
            assertFalse(q.enqueue(down(0.10 + i * 0.05)))
        }
        assertFalse(q.enqueue(up(0.40)))
        val firstDrain = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { firstDrain.add(it) })
        assertEquals(8, firstDrain.size)

        assertTrue(q.enqueue(down(0.05)))
        for (i in 1..8) {
            assertFalse(q.enqueue(down(0.10 * i)))
        }
        assertFalse(q.enqueue(up(0.80)))
        val secondDrain = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { secondDrain.add(it) })
        assertEquals(1 + 6 + 1, secondDrain.size)
        assertEquals(0.30, secondDrain[1][0].x, 1e-6)
        assertEquals(0.80, secondDrain[6][0].x, 1e-6)
        assertFalse(secondDrain[7][0].down)
    }
}
