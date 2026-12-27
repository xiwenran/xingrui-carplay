package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AirPlayContact
import kotlin.math.hypot

/**
 * 纯 JVM 可测 CarPlay 触控点击稳像与三指落屏暂扣前置处理器：
 * 1) 轻点微颤稳像（Tap Slop 8dp / 120ms）：开启 Android 零缓冲直通后，行车轻点 App 图标极易带入几像素微小手指颤动；
 *    在单指按下后 120ms 内且位移 <= tapSlopPx 时，吞掉冗余微抖 MOVE（锁死在按下原点），抬手时干脆触发点击；
 *    一旦滑出 tapSlopPx 立即平滑放行真实坐标进入下游 TouchCoalescingQueue（完整保留其 2 点测速脱手速度）；
 * 2) 三指手势前置暂扣观察窗（65ms）：针对 IMG_6321.MOV 实测三指左滑飞屏时前两指先落下误拖高德地图的问题，
 *    在首指 ACTION_DOWN 落下后暂扣极短观察窗：
 *    - 若 65ms 内落齐 3 指：直接丢弃暂扣的前两指按下/移动包（高德地图 0 像素误拖），切换至宿主三指手势追踪；
 *    - 若单指快速轻点（65ms 内直接抬手）：立即按序补发 DOWN + UP（点击 0 丢失、0 额外延迟）；
 *    - 若单指明显快速滑动（滑出 breakHoldSlopPx）：立即解除暂扣并按序补发 DOWN + 当前 MOVE；
 *    - 若观察窗到期仍不足 3 指：由外部定时器调用 flushPendingHold() 立即补发暂扣帧。
 */
class CarPlayTouchStabilizer(
    private val tapSlopPx: Float,
    private val breakHoldSlopPx: Float = tapSlopPx * 2.0f,
    private val tapSlopWindowMs: Long = DEFAULT_TAP_SLOP_WINDOW_MS,
    private val multiFingerHoldWindowMs: Long = DEFAULT_MULTI_FINGER_HOLD_MS,
    private val secondFingerPreFreezeMs: Long = DEFAULT_SECOND_FINGER_PRE_FREEZE_MS,
) {
    sealed class DispatchDecision {
        /** 当前帧处于三指观察窗暂扣中或属轻点死区内冗余微抖 MOVE，无需发往 AirPlay，按需设置超时 flush 回调。 */
        data class Held(val scheduleFlushInMs: Long? = null) : DispatchDecision()

        /** 立即按序发往 AirPlay 控制器（可能包含刚解除暂扣补发的按下帧 + 当前帧）。 */
        data class Emit(val batches: List<List<AirPlayContact>>) : DispatchDecision()

        /** 在暂扣窗内已落齐 3 指：已干净丢弃未发出的前两指帧，由宿主接管三指手势。 */
        data object CapturedThreeFinger : DispatchDecision()
    }

    private var anchorRawX = 0f
    private var anchorRawY = 0f
    private var downTimeMs = 0L
    private var downPointerId = -1
    private var tapLocked = false

    private var holdingForMultiFinger = false
    private var freezingSecondFingerOnly = false
    private var holdDeadlineMs = 0L
    private val heldBatches = ArrayList<List<AirPlayContact>>(4)

    val isHolding: Boolean get() = holdingForMultiFinger

    fun reset() {
        tapLocked = false
        downPointerId = -1
        holdingForMultiFinger = false
        freezingSecondFingerOnly = false
        holdDeadlineMs = 0L
        heldBatches.clear()
    }

    /** 观察窗定时器到期时调用：若仍在暂扣（未满 3 指），立即按序冲刷所有暂扣触控帧。 */
    fun flushPendingHold(nowMs: Long): List<List<AirPlayContact>> {
        if (!holdingForMultiFinger) return emptyList()
        if (nowMs < holdDeadlineMs) return emptyList()
        holdingForMultiFinger = false
        freezingSecondFingerOnly = false
        val out = ArrayList(heldBatches)
        heldBatches.clear()
        return out
    }

    /**
     * 处理一次已映射好的触控批次：
     * @param actionMasked MotionEvent.actionMasked 常量（0=DOWN, 1=UP, 2=MOVE, 3=CANCEL, 5=POINTER_DOWN, 6=POINTER_UP）
     * @param pointerCount 当前屏幕上总触点数
     * @param primaryRawX 第 0 触点屏幕像素 X
     * @param primaryRawY 第 0 触点屏幕像素 Y
     * @param eventTimeMs 事件毫秒时间戳
     * @param mappedBatches 归一化后的 CarPlay 触控帧批次
     */
    fun process(
        actionMasked: Int,
        pointerCount: Int,
        primaryRawX: Float,
        primaryRawY: Float,
        eventTimeMs: Long,
        mappedBatches: List<List<AirPlayContact>>,
    ): DispatchDecision {
        // 任意时刻达到 3 指：
        // - 若首指本身尚在 multiFingerHoldWindowMs 暂扣窗内（从未发出过任何触点），则零泄漏直接丢弃；
        // - 若首指已 0ms 直通发出（包括正处于第 2 指 45ms 预冻窗内，高德尚未收到第 2 指误缩放），补发一帧空触点将首指干净抬起复位。
        if (pointerCount >= 3 && (actionMasked == ACTION_POINTER_DOWN || actionMasked == ACTION_MOVE)) {
            val zeroTouchEverSent = holdingForMultiFinger && !freezingSecondFingerOnly
            reset()
            return if (zeroTouchEverSent) {
                DispatchDecision.CapturedThreeFinger
            } else {
                DispatchDecision.Emit(listOf(emptyList()))
            }
        }

        if (actionMasked == ACTION_CANCEL) {
            val hadSent = !holdingForMultiFinger && downPointerId != -1
            reset()
            return if (hadSent) DispatchDecision.Emit(mappedBatches.ifEmpty { listOf(emptyList()) })
            else DispatchDecision.Held(null)
        }

        if (actionMasked == ACTION_DOWN) {
            reset()
            if (mappedBatches.isEmpty()) return DispatchDecision.Held(null)
            val firstContact = mappedBatches.first().firstOrNull()
            anchorRawX = primaryRawX
            anchorRawY = primaryRawY
            downTimeMs = eventTimeMs
            downPointerId = firstContact?.id ?: 0
            tapLocked = true

            if (multiFingerHoldWindowMs > 0L) {
                holdingForMultiFinger = true
                holdDeadlineMs = eventTimeMs + multiFingerHoldWindowMs
                heldBatches.addAll(mappedBatches)
                return DispatchDecision.Held(scheduleFlushInMs = multiFingerHoldWindowMs)
            }
            return DispatchDecision.Emit(mappedBatches)
        }

        // 多指（2 指，尚未到 3 指）按下：
        // 1) 若已在首指暂扣窗内，继续暂扣等第 3 指；
        // 2) 若处于单指 0ms 直通模式，且第 2 指在首指按下后 90ms 内快速落下（典型三指飞屏落指过程），
        //    开启 45ms 双指预冻窗口：暂不把第 2 指发给高德（防止三指飞屏前两指误触发高德双指缩放），45ms 未满 3 指再无损放行双指缩放！
        if (actionMasked == ACTION_POINTER_DOWN && pointerCount == 2) {
            tapLocked = false
            if (holdingForMultiFinger && eventTimeMs < holdDeadlineMs) {
                heldBatches.addAll(mappedBatches)
                return DispatchDecision.Held(scheduleFlushInMs = (holdDeadlineMs - eventTimeMs).coerceAtLeast(1L))
            }
            if (!holdingForMultiFinger &&
                secondFingerPreFreezeMs > 0L &&
                (eventTimeMs - downTimeMs) in 0L..SECOND_FINGER_CHORD_MAX_GAP_MS
            ) {
                holdingForMultiFinger = true
                freezingSecondFingerOnly = true
                holdDeadlineMs = eventTimeMs + secondFingerPreFreezeMs
                heldBatches.addAll(mappedBatches)
                return DispatchDecision.Held(scheduleFlushInMs = secondFingerPreFreezeMs)
            }
            return releaseHoldAndAppend(mappedBatches)
        }

        if (actionMasked == ACTION_MOVE) {
            val dist = hypot(primaryRawX - anchorRawX, primaryRawY - anchorRawY)
            if (tapLocked && pointerCount == 1) {
                if (dist <= tapSlopPx && (eventTimeMs - downTimeMs) <= tapSlopWindowMs) {
                    // 处于轻点微颤死区内：不入队微抖 MOVE，保持纯净按下坐标
                    return DispatchDecision.Held(null)
                }
                tapLocked = false
            }

            if (holdingForMultiFinger) {
                if (pointerCount == 1 && dist > breakHoldSlopPx) {
                    // 单指已明确快速滑开：立即解除暂扣并连同首帧 DOWN 一并发出
                    return releaseHoldAndAppend(collapseMoveBatches(mappedBatches))
                }
                if (eventTimeMs >= holdDeadlineMs) {
                    return releaseHoldAndAppend(collapseMoveBatches(mappedBatches))
                }
                // 暂扣期内仅保留按下帧与最新一帧位置
                val latest = collapseMoveBatches(mappedBatches)
                if (latest.isNotEmpty()) {
                    if (heldBatches.size > 2) {
                        heldBatches.removeAt(heldBatches.lastIndex)
                    }
                    heldBatches.addAll(latest)
                }
                return DispatchDecision.Held(scheduleFlushInMs = (holdDeadlineMs - eventTimeMs).coerceAtLeast(1L))
            }

            // 正常滑动期：完整保留 CarPlayTouchMapper 提取的紧邻历史点 + 当前点（至多连续 2 帧），
            // 让 iOS SpringBoard App 桌面翻页与高德惯性滑动获得 100% 真实瞬时脱手速度（不再砍掉历史测速帧！）
            return DispatchDecision.Emit(preserveVelocityBatches(mappedBatches))
        }

        if (actionMasked == ACTION_UP || actionMasked == ACTION_POINTER_UP) {
            val stabilizedUp = if (actionMasked == ACTION_UP && tapLocked && heldBatches.isNotEmpty()) {
                // 单指轻点在死区内抬起：将 UP 坐标精确锁定在 DOWN 原点，iOS 100% 识别为干脆点击
                val downContact = heldBatches.first().firstOrNull()
                if (downContact != null) {
                    listOf(listOf(downContact.copy(down = false)))
                } else {
                    mappedBatches
                }
            } else if (actionMasked == ACTION_UP && tapLocked && mappedBatches.isNotEmpty()) {
                mappedBatches
            } else {
                mappedBatches
            }
            val out = releaseHoldAndAppend(stabilizedUp)
            if (actionMasked == ACTION_UP) {
                tapLocked = false
                downPointerId = -1
            }
            return out
        }

        return releaseHoldAndAppend(mappedBatches)
    }

    private fun collapseMoveBatches(batches: List<List<AirPlayContact>>): List<List<AirPlayContact>> =
        if (batches.size <= 1) batches else listOf(batches.last())

    private fun preserveVelocityBatches(batches: List<List<AirPlayContact>>): List<List<AirPlayContact>> =
        if (batches.size <= 2) batches else batches.takeLast(2)

    private fun releaseHoldAndAppend(current: List<List<AirPlayContact>>): DispatchDecision {
        if (!holdingForMultiFinger) {
            return if (current.isEmpty()) DispatchDecision.Held(null) else DispatchDecision.Emit(current)
        }
        holdingForMultiFinger = false
        freezingSecondFingerOnly = false
        val combined = ArrayList<List<AirPlayContact>>(heldBatches.size + current.size)
        combined.addAll(heldBatches)
        combined.addAll(current)
        heldBatches.clear()
        return if (combined.isEmpty()) DispatchDecision.Held(null) else DispatchDecision.Emit(combined)
    }

    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6

        const val DEFAULT_TAP_SLOP_WINDOW_MS = 70L
        /**
         * 单指触控默认 0ms 零暂扣直通（消除 CarPlay App 桌面左右翻页起手延迟）；
         * 双指在 90ms 内快速连落时开启 45ms 预冻窗拦截三指飞屏前两指误缩放高德地图。
         */
        const val DEFAULT_MULTI_FINGER_HOLD_MS = 0L
        const val DEFAULT_SECOND_FINGER_PRE_FREEZE_MS = 45L
        const val SECOND_FINGER_CHORD_MAX_GAP_MS = 90L
    }
}
