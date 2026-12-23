package com.shilapi.xcertplay.xingrui.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 方向盘/车机物理按键与亿咖通方控广播只读环形捕手（最多保留最近 64 条）：
 * 1) 在 CarPlayHostActivity.dispatchKeyEvent 顺路只读记录，不吞原按键分发；
 * 2) 注册监听亿咖通方控广播（action_steering_wheel_controller_event / ECARX_KEY_SEEK_INC/DEC /
 *    ECARX_KEY_CALL_EVENT / ECARX_KEY_RCALL_EVENT），读取 ECARX_KEY_EVENT_TYPE 与 ECARX_KEY_ACTION_TYPE；
 * 3) 在退出或 STRMODE 时统一注销广播，确保 0 后台泄露。
 */
object KeyEventProbeRecorder {
    private const val MAX_EVENTS = 64

    const val ACTION_STEERING_WHEEL_CONTROLLER_EVENT = "action_steering_wheel_controller_event"
    const val ACTION_ECARX_KEY_SEEK_INC = "ecarx.intent.action.ECARX_KEY_SEEK_INC"
    const val ACTION_ECARX_KEY_SEEK_DEC = "ecarx.intent.action.ECARX_KEY_SEEK_DEC"
    const val ACTION_ECARX_KEY_CALL_EVENT = "ecarx.intent.action.ECARX_KEY_CALL_EVENT"
    const val ACTION_ECARX_KEY_RCALL_EVENT = "ecarx.intent.action.ECARX_KEY_RCALL_EVENT"

    const val EXTRA_ECARX_KEY_EVENT_TYPE = "ecarx.extra.ECARX_KEY_EVENT_TYPE"
    const val EXTRA_ECARX_KEY_ACTION_TYPE = "ecarx.extra.ECARX_KEY_ACTION_TYPE"

    val ECARX_STEERING_ACTIONS: List<String> = listOf(
        ACTION_STEERING_WHEEL_CONTROLLER_EVENT,
        ACTION_ECARX_KEY_SEEK_INC,
        ACTION_ECARX_KEY_SEEK_DEC,
        ACTION_ECARX_KEY_CALL_EVENT,
        ACTION_ECARX_KEY_RCALL_EVENT,
    )

    data class CapturedKeyEvent(
        val timestampMillis: Long,
        val action: Int,
        val keyCode: Int,
        val keyCodeName: String,
        val scanCode: Int,
        val repeatCount: Int,
        val source: Int,
        val deviceName: String,
        val broadcastAction: String? = null,
        val ecarxEventType: String? = null,
        val ecarxActionType: String? = null,
        val extraSummary: String? = null,
    ) {
        fun formatLine(): String {
            val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMillis))
            if (broadcastAction != null) {
                val extrasPart = extraSummary?.takeIf { it.isNotBlank() }?.let { " extras={$it}" } ?: ""
                return "$ts [ECARX_BCAST] action=$broadcastAction " +
                    "eventType=${ecarxEventType ?: "null"} actionType=${ecarxActionType ?: "null"}$extrasPart"
            }
            val actionLabel = when (action) {
                KeyEvent.ACTION_DOWN -> "DOWN"
                KeyEvent.ACTION_UP -> "UP"
                else -> "ACT_$action"
            }
            return "$ts [$actionLabel] keyCode=$keyCode ($keyCodeName) scanCode=$scanCode " +
                "repeat=$repeatCount source=0x${source.toUInt().toString(16)} dev=$deviceName"
        }

        fun shortSummary(): String = if (broadcastAction != null) {
            val shortAct = broadcastAction.substringAfterLast('.')
            "$shortAct (ev=${ecarxEventType ?: "?"}, act=${ecarxActionType ?: "?"})"
        } else {
            "$keyCodeName (code=$keyCode, scan=$scanCode)"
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

    fun recordEcarxBroadcast(
        action: String,
        eventType: Any?,
        actionType: Any?,
        extraSummary: String? = null,
        timestampMillis: Long = System.currentTimeMillis(),
    ) {
        recordManual(
            CapturedKeyEvent(
                timestampMillis = timestampMillis,
                action = -1,
                keyCode = -1,
                keyCodeName = action.substringAfterLast('.'),
                scanCode = -1,
                repeatCount = 0,
                source = 0,
                deviceName = "ecarx-broadcast",
                broadcastAction = action,
                ecarxEventType = eventType?.toString(),
                ecarxActionType = actionType?.toString(),
                extraSummary = extraSummary?.let { LogSanitizer.sanitize(it) },
            ),
        )
    }

    /** 注册亿咖通方控只读广播接收器（需由调用方在 onDestroy / STRMODE 时 unregisterReceiver）。 */
    @Suppress("DEPRECATION")
    fun registerEcarxSteeringReceiver(
        context: Context,
        onBroadcastIntent: (action: String, eventType: Any?, actionType: Any?) -> Unit = { _, _, _ -> },
        onCaptured: (String) -> Unit,
    ): BroadcastReceiver? {
        val filter = IntentFilter().apply {
            ECARX_STEERING_ACTIONS.forEach { addAction(it) }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val act = intent?.action ?: return
                val bundle = intent.extras
                val eventType = bundle?.get(EXTRA_ECARX_KEY_EVENT_TYPE)
                val actionType = bundle?.get(EXTRA_ECARX_KEY_ACTION_TYPE)
                val extrasText = bundle?.keySet()
                    ?.sorted()
                    ?.take(12)
                    ?.joinToString(", ") { k -> "$k=${bundle.get(k)}" }
                    .orEmpty()
                recordEcarxBroadcast(
                    action = act,
                    eventType = eventType,
                    actionType = actionType,
                    extraSummary = extrasText,
                )
                runCatching { onBroadcastIntent(act, eventType, actionType) }
                onCaptured(latestSummary())
            }
        }
        return runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
            receiver
        }.getOrNull()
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
        val last = synchronized(lock) { ring.lastOrNull() }
            ?: return "尚未捕获按键（请按方向盘 * 键 / 媒体键 / 电话键）"
        return last.shortSummary()
    }

    fun clear() = synchronized(lock) { ring.clear() }
}
