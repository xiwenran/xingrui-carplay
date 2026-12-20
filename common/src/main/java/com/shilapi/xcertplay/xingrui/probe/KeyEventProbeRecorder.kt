package com.shilapi.xcertplay.xingrui.probe

import android.view.KeyEvent
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 方向盘/车机物理按键只读环形捕手（最多保留最近 64 条）：
 * 在 CarPlayHostActivity.dispatchKeyEvent 顺路只读记录，不吞原按键分发，
 * 用于在实车直接锁定 * 键、左侧媒体键、电话接听/挂断键、上一曲/下一曲键的真实 keyCode 与 scanCode。
 */
object KeyEventProbeRecorder {
    private const val MAX_EVENTS = 64

    data class CapturedKeyEvent(
        val timestampMillis: Long,
        val action: Int,
        val keyCode: Int,
        val keyCodeName: String,
        val scanCode: Int,
        val repeatCount: Int,
        val source: Int,
        val deviceName: String,
    ) {
        fun formatLine(): String {
            val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMillis))
            val actionLabel = when (action) {
                KeyEvent.ACTION_DOWN -> "DOWN"
                KeyEvent.ACTION_UP -> "UP"
                else -> "ACT_$action"
            }
            return "$ts [$actionLabel] keyCode=$keyCode ($keyCodeName) scanCode=$scanCode " +
                "repeat=$repeatCount source=0x${source.toUInt().toString(16)} dev=$deviceName"
        }
    }

    private val lock = Any()
    private val ring = ArrayDeque<CapturedKeyEvent>(MAX_EVENTS)

    fun record(event: KeyEvent) {
        val deviceName = runCatching { event.device?.name }.getOrNull().orEmpty().ifBlank { "unknown" }
        val keyCodeName = runCatching { KeyEvent.keyCodeToString(event.keyCode) }.getOrNull()
            ?: "KEYCODE_${event.keyCode}"
        recordManual(
            CapturedKeyEvent(
                timestampMillis = System.currentTimeMillis(),
                action = event.action,
                keyCode = event.keyCode,
                keyCodeName = keyCodeName,
                scanCode = event.scanCode,
                repeatCount = event.repeatCount,
                source = event.source,
                deviceName = deviceName,
            ),
        )
    }

    internal fun recordManual(entry: CapturedKeyEvent) {
        synchronized(lock) {
            if (ring.size >= MAX_EVENTS) {
                ring.removeFirst()
            }
            ring.addLast(entry)
        }
    }

    fun snapshot(): List<CapturedKeyEvent> = synchronized(lock) { ring.toList() }

    fun latestSummary(): String {
        val last = synchronized(lock) { ring.lastOrNull() } ?: return "尚未捕获按键（请按方向盘 * 键 / 媒体键）"
        return "${last.keyCodeName} (code=${last.keyCode}, scan=${last.scanCode})"
    }

    fun clear() = synchronized(lock) { ring.clear() }
}
