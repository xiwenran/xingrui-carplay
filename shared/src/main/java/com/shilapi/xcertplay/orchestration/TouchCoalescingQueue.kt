package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.AirPlayContact

/**
 * CarPlay 触摸防粘滞双点测速合帧队列：
 * - 严格保持 FIFO 手势顺序（UP1 -> DOWN2 -> MOVE2 永不跨手势乱序）；
 * - 队尾同属连续滑动 MOVE 时采用「2 帧滑动测速窗口」：淘汰更早的冗余中间点，但始终保留脱手前最新连续 2 个采样点，
 *   既彻底杜绝长队列积压延迟，又让 iOS SpringBoard 桌面翻页与高德地图甩动精准算出瞬时脱手速度（消除发粘感）；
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
        val sig = if (allDown) computeDownSignature(contacts) else 0
        val isPureMove = allDown && lastTouchSignature == sig
        lastTouchSignature = sig

        if (isPureMove && queue.lastOrNull()?.isPureMove == true) {
            val latestMove = queue.removeLast()
            if (queue.lastOrNull()?.isPureMove == true) {
                // 队尾已有连续 2 个 MOVE：淘汰较旧的倒数第 2 个，保留紧邻的连续 2 点以提供精准瞬时速度向量
                queue.removeLast()
            }
            queue.addLast(latestMove)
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

    private fun computeDownSignature(contacts: List<AirPlayContact>): Int {
        var mask = 0
        for (c in contacts) {
            mask = mask or (1 shl (c.id and 0x17))
        }
        return ((contacts.size and 0x7F) shl 24) or mask or 1
    }
}
