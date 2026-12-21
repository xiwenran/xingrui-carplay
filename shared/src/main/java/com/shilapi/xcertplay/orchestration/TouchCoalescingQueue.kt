package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayContact

/**
 * CarPlay 触摸防粘滞保序合帧队列：
 * - 严格保持 FIFO 手势顺序（UP1 -> DOWN2 -> MOVE2 永不跨手势乱序）；
 * - 队尾同属连续滑动 MOVE 时直接覆盖为最新坐标，彻底消除 120Hz 移动帧队列积压；
 * - drain() 始终在 try/finally 内复位调度标记，并在 session 切换/断连时安全清空，永不死锁。
 */
internal class TouchCoalescingQueue {
    private data class Entry(
        val isPureMove: Boolean,
        val contacts: List<AirPlayContact>,
    )

    private val lock = Any()
    private val queue = ArrayDeque<Entry>()
    private var drainScheduled = false
    private var lastTouchSignature = 0 // 0=无触点或含抬起, 正数=持续按住触点数

    /** 入队触摸帧；返回 true 表示调用方需要向执行器提交一次 drain 任务。 */
    fun enqueue(contacts: List<AirPlayContact>): Boolean = synchronized(lock) {
        val allDown = contacts.isNotEmpty() && contacts.all { it.down }
        val sig = if (allDown) contacts.size else 0
        val isPureMove = allDown && lastTouchSignature == sig
        lastTouchSignature = sig

        if (isPureMove && queue.lastOrNull()?.isPureMove == true) {
            queue.removeLast()
            queue.addLast(Entry(isPureMove = true, contacts = contacts))
        } else {
            queue.addLast(Entry(isPureMove = isPureMove, contacts = contacts))
        }

        if (drainScheduled) {
            false
        } else {
            drainScheduled = true
            true
        }
    }

    /** 依次发送队列中所有触摸帧；任何中断/断连/异常退出均在 finally 内安全复位调度态。 */
    fun drain(
        canContinue: () -> Boolean,
        send: (List<AirPlayContact>) -> Unit,
    ) {
        try {
            while (canContinue()) {
                val next = synchronized(lock) {
                    if (queue.isEmpty()) {
                        drainScheduled = false
                        null
                    } else {
                        queue.removeFirst()
                    }
                } ?: return
                send(next.contacts)
            }
        } finally {
            synchronized(lock) {
                if (!canContinue()) {
                    queue.clear()
                    lastTouchSignature = 0
                }
                drainScheduled = false
            }
        }
    }

    /** 执行器拒绝提交任务时立即复位调度态，避免永久卡死。 */
    fun onScheduleRejected() = synchronized(lock) {
        drainScheduled = false
    }

    /** 会话结束或关闭时清空残留手势并复位签名与调度标记。 */
    fun reset() = synchronized(lock) {
        queue.clear()
        lastTouchSignature = 0
        drainScheduled = false
    }
}
