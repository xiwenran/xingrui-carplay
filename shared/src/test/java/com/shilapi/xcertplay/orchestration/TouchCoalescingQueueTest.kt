package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayContact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchCoalescingQueueTest {
    private fun down(x: Double) = listOf(AirPlayContact(id = 0, x = x, y = 0.5, down = true))
    private fun up(x: Double) = listOf(AirPlayContact(id = 0, x = x, y = 0.5, down = false))

    @Test
    fun coalescesConsecutiveMovesWhilePreservingDownAndUp() {
        val q = TouchCoalescingQueue()
        assertTrue(q.enqueue(down(0.1)))   // DOWN
        assertFalse(q.enqueue(down(0.2)))  // MOVE 1
        assertFalse(q.enqueue(down(0.3)))  // MOVE 2 (overwrites MOVE 1)
        assertFalse(q.enqueue(down(0.4)))  // MOVE 3 (overwrites MOVE 2)
        assertFalse(q.enqueue(up(0.4)))    // UP

        val sent = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { sent.add(it) })

        assertEquals(3, sent.size)
        assertEquals(0.1, sent[0][0].x, 1e-6)
        assertTrue(sent[0][0].down)
        assertEquals(0.4, sent[1][0].x, 1e-6)
        assertTrue(sent[1][0].down)
        assertEquals(0.4, sent[2][0].x, 1e-6)
        assertFalse(sent[2][0].down)
    }

    @Test
    fun preservesStrictOrderAcrossRapidUpThenNewDownAndMove() {
        val q = TouchCoalescingQueue()
        assertTrue(q.enqueue(down(0.1)))  // Gesture 1 DOWN
        assertFalse(q.enqueue(up(0.1)))   // Gesture 1 UP
        assertFalse(q.enqueue(down(0.5))) // Gesture 2 DOWN
        assertFalse(q.enqueue(down(0.6))) // Gesture 2 MOVE 1
        assertFalse(q.enqueue(down(0.8))) // Gesture 2 MOVE 2 (coalesces MOVE 1 only)

        val sent = mutableListOf<List<AirPlayContact>>()
        q.drain(canContinue = { true }, send = { sent.add(it) })

        assertEquals(4, sent.size)
        assertEquals(0.1, sent[0][0].x, 1e-6)
        assertTrue(sent[0][0].down)
        assertEquals(0.1, sent[1][0].x, 1e-6)
        assertFalse(sent[1][0].down)
        assertEquals(0.5, sent[2][0].x, 1e-6)
        assertTrue(sent[2][0].down)
        assertEquals(0.8, sent[3][0].x, 1e-6)
        assertTrue(sent[3][0].down)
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
}
