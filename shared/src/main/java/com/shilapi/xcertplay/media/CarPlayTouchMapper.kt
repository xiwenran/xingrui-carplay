package com.shilapi.xcertplay.media

import android.view.MotionEvent
import com.shilapi.xcertplay.airplay.AirPlayContact

/** Converts Android MotionEvents into normalized CarPlay touch contacts. */
object CarPlayTouchMapper {
    private const val MAX_CONTACTS = 2

    fun contentRect(viewWidth: Int, viewHeight: Int, streamWidth: Int, streamHeight: Int): DoubleArray {
        require(viewWidth > 0 && viewHeight > 0 && streamWidth > 0 && streamHeight > 0)
        val scale = minOf(viewWidth.toDouble() / streamWidth, viewHeight.toDouble() / streamHeight)
        val width = streamWidth * scale
        val height = streamHeight * scale
        return doubleArrayOf((viewWidth - width) / 2, (viewHeight - height) / 2, width, height)
    }

    fun contacts(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        streamWidth: Int = viewWidth,
        streamHeight: Int = viewHeight,
    ): List<AirPlayContact> {
        val width = viewWidth.coerceAtLeast(1)
        val height = viewHeight.coerceAtLeast(1)
        return contacts(event, contentRect(width, height, streamWidth.coerceAtLeast(1), streamHeight.coerceAtLeast(1)))
    }

    /** Uses the video transform content rectangle to avoid touch offsets from rounding. */
    fun contacts(event: MotionEvent, rect: DoubleArray): List<AirPlayContact> {
        require(rect.size == 4 && rect[2] > 0 && rect[3] > 0)
        val action = event.actionMasked
        val liftedIndex = if (action == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val allUp = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        val count = minOf(MAX_CONTACTS, event.pointerCount)
        if (action == MotionEvent.ACTION_DOWN &&
            (event.x < rect[0] || event.x > rect[0] + rect[2] || event.y < rect[1] || event.y > rect[1] + rect[3])
        ) return emptyList()
        val contacts = ArrayList<AirPlayContact>(count)
        for (index in 0 until count) {
            contacts.add(
                AirPlayContact(
                    id = event.getPointerId(index),
                    x = ((event.getX(index) - rect[0]) / rect[2]).coerceIn(0.0, 1.0),
                    y = ((event.getY(index) - rect[1]) / rect[3]).coerceIn(0.0, 1.0),
                    down = !allUp && index != liftedIndex,
                ),
            )
        }
        return contacts
    }

    /**
     * 提取单次 MotionEvent 的触控帧序列：
     * - 当 [unbufferedRealtime] 为 true（宿主已开启 `requestUnbufferedDispatch` 零缓冲直通）时，
     *   系统已在电容屏每次硬件中断即时回调，单次 `ACTION_MOVE` 仅发当前最新 1 帧坐标，
     *   避免 `< 0.1ms` 同毫秒连发两包导致无时间戳的 AirPlay HID 被 iOS 按收包墙钟误判为百倍突增手速而顿挫；
     * - 当 [unbufferedRealtime] 为 false（普通 16.6ms VSync 合批模式）且 `ACTION_MOVE` 携带历史采样点时，
     *   附带紧邻的最后 1 个历史采样点 + 当前采样点以保留脱手速度向量。
     */
    fun contactBatches(
        event: MotionEvent,
        viewWidth: Int,
        viewHeight: Int,
        streamWidth: Int = viewWidth,
        streamHeight: Int = viewHeight,
        unbufferedRealtime: Boolean = false,
    ): List<List<AirPlayContact>> {
        val width = viewWidth.coerceAtLeast(1)
        val height = viewHeight.coerceAtLeast(1)
        return contactBatches(
            event = event,
            rect = contentRect(width, height, streamWidth.coerceAtLeast(1), streamHeight.coerceAtLeast(1)),
            unbufferedRealtime = unbufferedRealtime,
        )
    }

    fun contactBatches(
        event: MotionEvent,
        rect: DoubleArray,
        unbufferedRealtime: Boolean = false,
    ): List<List<AirPlayContact>> {
        require(rect.size == 4 && rect[2] > 0 && rect[3] > 0)
        if (!unbufferedRealtime && event.actionMasked == MotionEvent.ACTION_MOVE && event.historySize > 0) {
            val count = minOf(MAX_CONTACTS, event.pointerCount)
            val histIdx = event.historySize - 1
            val trailingHistory = ArrayList<AirPlayContact>(count)
            for (index in 0 until count) {
                trailingHistory.add(
                    AirPlayContact(
                        id = event.getPointerId(index),
                        x = ((event.getHistoricalX(index, histIdx) - rect[0]) / rect[2]).coerceIn(0.0, 1.0),
                        y = ((event.getHistoricalY(index, histIdx) - rect[1]) / rect[3]).coerceIn(0.0, 1.0),
                        down = true,
                    ),
                )
            }
            val current = contacts(event, rect)
            return if (current.isEmpty()) listOf(trailingHistory) else listOf(trailingHistory, current)
        }
        val current = contacts(event, rect)
        return if (current.isEmpty()) emptyList() else listOf(current)
    }
}
