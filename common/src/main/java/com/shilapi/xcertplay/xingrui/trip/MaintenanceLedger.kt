package com.shilapi.xcertplay.xingrui.trip

import java.io.File
import java.util.Locale

/**
 * 25 款吉利星瑞 1.5TD 机油保养倒数账本（每 10,000 km 或 12 个月 / 365 天先到为准）：
 * - 基于真实总里程与时间自动倒数，临近 <=1,000 km 或 <=30 天温馨提醒，逾期高亮警示；
 * - 全部状态经同目录临时文件 fsync + rename 原子落盘（<4KB JSON）。
 */
class MaintenanceLedger(
    private val storageDir: File,
    private val intervalKm: Double = DEFAULT_INTERVAL_KM,
    private val intervalDays: Int = DEFAULT_INTERVAL_DAYS,
    private val warnRemainingKm: Double = DEFAULT_WARN_REMAINING_KM,
    private val warnRemainingDays: Int = DEFAULT_WARN_REMAINING_DAYS,
) {
    enum class Urgency {
        NORMAL,
        DUE_SOON,
        OVERDUE,
    }

    data class ServiceRecord(
        val odometerKm: Double,
        val timestampMs: Long,
        val oilSpec: String,
        val note: String,
    )

    data class MaintenanceStatus(
        val lastServiceOdometerKm: Double,
        val lastServiceTimestampMs: Long,
        val currentOdometerKm: Double,
        val nextDueOdometerKm: Double,
        val nextDueTimestampMs: Long,
        val remainingKm: Double,
        val remainingDays: Int,
        val kmUsedFraction: Float,
        val daysUsedFraction: Float,
        val urgency: Urgency,
        val summaryText: String,
    )

    private val lock = Any()
    private var lastService: ServiceRecord? = null
    private val history = ArrayDeque<ServiceRecord>()

    init {
        loadLocked()
    }

    /** 记录首次交付基准或一次机油保养完成，并原子落盘。 */
    fun recordServiceDone(
        odometerKm: Double,
        timestampMs: Long,
        oilSpec: String = DEFAULT_OIL_SPEC,
        note: String = "",
    ): ServiceRecord {
        require(odometerKm >= 0.0) { "保养总里程不能为负" }
        synchronized(lock) {
            val cleanSpec = oilSpec.trim().take(48).ifEmpty { DEFAULT_OIL_SPEC }
            val cleanNote = note.trim().take(80)
            val rec = ServiceRecord(
                odometerKm = odometerKm,
                timestampMs = timestampMs,
                oilSpec = cleanSpec,
                note = cleanNote,
            )
            lastService = rec
            history.addFirst(rec)
            while (history.size > MAX_HISTORY_ITEMS) {
                history.removeLast()
            }
            persistLocked()
            return rec
        }
    }

    /** 按当前真实总里程与时间评估保养倒数；若尚未初始化则自动以当前里程建立 0km 新车基准。 */
    fun evaluate(currentOdometerKm: Double, nowEpochMs: Long): MaintenanceStatus = synchronized(lock) {
        val base = lastService ?: ServiceRecord(
            odometerKm = 0.0,
            timestampMs = nowEpochMs,
            oilSpec = DEFAULT_OIL_SPEC,
            note = "初始默认周期",
        )
        val dueOdo = base.odometerKm + intervalKm
        val dueTs = base.timestampMs + intervalDays.toLong() * MS_PER_DAY
        val remKm = dueOdo - currentOdometerKm
        val remDays = ((dueTs - nowEpochMs) / MS_PER_DAY).toInt()

        val kmUsed = ((currentOdometerKm - base.odometerKm) / intervalKm).toFloat().coerceIn(0f, 1f)
        val daysUsed = ((nowEpochMs - base.timestampMs).toDouble() / (intervalDays.toLong() * MS_PER_DAY))
            .toFloat()
            .coerceIn(0f, 1f)

        val urgency = when {
            remKm <= 0.0 || remDays <= 0 -> Urgency.OVERDUE
            remKm <= warnRemainingKm || remDays <= warnRemainingDays -> Urgency.DUE_SOON
            else -> Urgency.NORMAL
        }

        val summary = when (urgency) {
            Urgency.OVERDUE -> {
                if (remKm <= 0.0) {
                    String.format(Locale.US, "已超保养里程 %.0f km，请尽快更换机油", -remKm)
                } else {
                    "已超保养周期 ${-remDays} 天，请尽快预约保养"
                }
            }
            Urgency.DUE_SOON -> String.format(
                Locale.US,
                "临近保养：剩余 %.0f km 或 %d 天（10,000km/12个月）",
                remKm.coerceAtLeast(0.0),
                remDays.coerceAtLeast(0),
            )
            Urgency.NORMAL -> String.format(
                Locale.US,
                "距下次保养 %.0f km · %d 天",
                remKm,
                remDays,
            )
        }

        MaintenanceStatus(
            lastServiceOdometerKm = base.odometerKm,
            lastServiceTimestampMs = base.timestampMs,
            currentOdometerKm = currentOdometerKm,
            nextDueOdometerKm = dueOdo,
            nextDueTimestampMs = dueTs,
            remainingKm = remKm,
            remainingDays = remDays,
            kmUsedFraction = kmUsed,
            daysUsedFraction = daysUsed,
            urgency = urgency,
            summaryText = summary,
        )
    }

    fun recentHistory(): List<ServiceRecord> = synchronized(lock) { history.toList() }

    fun ledgerFile(): File = File(storageDir, LEDGER_FILE_NAME)

    private fun persistLocked() {
        val payload = LinkedHashMap<String, Any?>().apply {
            put("v", 1)
            put("ikm", intervalKm)
            put("id", intervalDays)
            put(
                "last",
                lastService?.let { s ->
                    mapOf("km" to s.odometerKm, "ts" to s.timestampMs, "oil" to s.oilSpec, "n" to s.note)
                },
            )
            put(
                "hist",
                history.map { s ->
                    mapOf("km" to s.odometerKm, "ts" to s.timestampMs, "oil" to s.oilSpec, "n" to s.note)
                },
            )
        }
        TripAtomicJsonStore.writeAtomicJson(
            baseDir = storageDir,
            fileName = LEDGER_FILE_NAME,
            jsonText = TripAtomicJsonStore.encode(payload),
            maxBytes = TripAtomicJsonStore.MAX_SNAPSHOT_BYTES,
        )
    }

    private fun loadLocked() {
        val raw = TripAtomicJsonStore.readJsonIfPresent(storageDir, LEDGER_FILE_NAME) ?: return
        val root = runCatching { TripAtomicJsonStore.parseObject(raw) }.getOrNull() ?: return
        @Suppress("UNCHECKED_CAST")
        val lastMap = root["last"] as? Map<String, Any?>
        if (lastMap != null) {
            val km = (lastMap["km"] as? Number)?.toDouble()
            val ts = (lastMap["ts"] as? Number)?.toLong()
            if (km != null && ts != null) {
                lastService = ServiceRecord(
                    odometerKm = km,
                    timestampMs = ts,
                    oilSpec = (lastMap["oil"] as? String) ?: DEFAULT_OIL_SPEC,
                    note = (lastMap["n"] as? String) ?: "",
                )
            }
        }
        history.clear()
        (root["hist"] as? List<*>)?.forEach { item ->
            @Suppress("UNCHECKED_CAST")
            val m = item as? Map<String, Any?> ?: return@forEach
            val km = (m["km"] as? Number)?.toDouble() ?: return@forEach
            val ts = (m["ts"] as? Number)?.toLong() ?: return@forEach
            history.addLast(
                ServiceRecord(
                    odometerKm = km,
                    timestampMs = ts,
                    oilSpec = (m["oil"] as? String) ?: DEFAULT_OIL_SPEC,
                    note = (m["n"] as? String) ?: "",
                ),
            )
        }
    }

    companion object {
        const val LEDGER_FILE_NAME = "maintenance_ledger.json"
        const val DEFAULT_INTERVAL_KM = 10_000.0
        const val DEFAULT_INTERVAL_DAYS = 365
        const val DEFAULT_WARN_REMAINING_KM = 1_000.0
        const val DEFAULT_WARN_REMAINING_DAYS = 30
        const val DEFAULT_OIL_SPEC = "0W-20 全合成机油 (1.5TD)"
        const val MAX_HISTORY_ITEMS = 8
        private const val MS_PER_DAY = 24L * 60L * 60L * 1000L
    }
}
