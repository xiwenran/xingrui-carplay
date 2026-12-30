package com.shilapi.xcertplay.xingrui.dvr

import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.trip.TripAtomicJsonStore
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * 免手按危险瞬间自动锁存记录仪引擎（适配车载 FAT32/exFAT U 盘与 Android FUSE）：
 * 1) 自动监测急刹（>0.55g）、ABS_ACTIVE、TRACTION_CONTROL_ACTIVE、急转向闪避；
 * 2) 精准框定事件前 30 秒 + 后 15 秒录像分段，等待分段封口（sealed）后再由低优后台 IO 线程执行
 *    零转码原始字节流式拷贝（Stream Copy，0 CPU 编码开销，不依赖 FAT32/FUSE 不支持的硬链接）；
 * 3) 写入独立防覆盖目录 XingruiLockedEvents/，双端 canonicalPath 校验 + 纯媒体后缀白名单 + 临时文件 fsync 原子落盘；
 * 4) 支持 STRMODE 100ms 内优雅 close()，绝不阻塞主线程或后台常驻耗电。
 */
class AutoIncidentLocker(
    internal val sourceDir: File,
    private val lockedRootDir: File = File(sourceDir, LOCKED_DIR_NAME),
    private val preWindowMs: Long = DEFAULT_PRE_WINDOW_MS,
    private val postWindowMs: Long = DEFAULT_POST_WINDOW_MS,
    private val triggerCooldownMs: Long = DEFAULT_TRIGGER_COOLDOWN_MS,
    private val onEventLocked: (LockedIncidentResult) -> Unit = {},
) : Closeable {
    enum class TriggerReason(val code: String, val label: String) {
        HARD_BRAKE("HARD_BRAKE", "急刹 (≥0.65g)"),
        ABS_ACTIVE("ABS_ACTIVE", "ABS 防抱死介入"),
        TRACTION_CONTROL_ACTIVE("TCS_ACTIVE", "TCS 防滑介入"),
        SHARP_STEER("SHARP_STEER", "急转向闪避"),
        MANUAL_EMERGENCY("MANUAL_LOCK", "手动紧急锁存"),
    }

    /**
     * 车规级 5 重急刹滑动窗口评估器（根治 CAN 短周期量化阶跃导致的“轻踩刹车即误录”）：
     * 1) 必须在 `500ms..1000ms` 滑动窗口内计算持续平均减速度（彻底滤除 20ms~100ms 单帧毛刺）；
     * 2) 减速前窗口峰值初速必须 `>= 25 km/h`（过滤红灯慢刹、堵车蠕行、倒车入库轻点刹车）；
     * 3) 窗口内真实降速幅度必须 `>= 15 km/h`（过滤轻刹减速 3~10 km/h）；
     * 4) 窗口持续平均减速度 `>= 0.65g`（约 1 秒内骤降 >= 23 km/h）才返回有效急刹减速度，否则返回 0f。
     */
    class HardBrakeWindowDetector(
        private val minWindowMs: Long = HARD_BRAKE_MIN_WINDOW_MS,
        private val maxWindowMs: Long = HARD_BRAKE_MAX_WINDOW_MS,
        private val minInitialSpeedKmh: Float = HARD_BRAKE_MIN_INITIAL_SPEED_KMH,
        private val minSpeedDropKmh: Float = HARD_BRAKE_MIN_DROP_KMH,
        private val minSustainedDecelG: Float = HARD_BRAKE_THRESHOLD_G,
    ) {
        private data class SpeedPoint(val timestampMs: Long, val speedMps: Float)

        private val samples = ArrayDeque<SpeedPoint>(32)

        @Synchronized
        fun reset() {
            samples.clear()
        }

        /** 喂入单帧车速样本（m/s），命中全部 4 项门槛时返回窗口持续减速度（g），否则返回 0f。 */
        @Synchronized
        fun onSpeedSample(timestampMs: Long, speedMps: Float): Float {
            if (!speedMps.isFinite() || speedMps < 0f) return 0f
            val prev = samples.lastOrNull()
            if (prev != null && timestampMs < prev.timestampMs) {
                samples.clear()
            }
            if (prev != null && timestampMs == prev.timestampMs) {
                samples.removeLast()
            }
            samples.addLast(SpeedPoint(timestampMs, speedMps))
            val retentionCutoff = timestampMs - (maxWindowMs + 250L)
            while (samples.size > 1 && samples.first().timestampMs < retentionCutoff) {
                samples.removeFirst()
            }
            while (samples.size > 48) {
                samples.removeFirst()
            }

            var bestDecelG = 0f
            for (pt in samples) {
                val dtMs = timestampMs - pt.timestampMs
                if (dtMs !in minWindowMs..maxWindowMs) continue
                val initialKmh = pt.speedMps * 3.6f
                if (initialKmh < minInitialSpeedKmh) continue
                val dropMps = pt.speedMps - speedMps
                val dropKmh = dropMps * 3.6f
                if (dropKmh < minSpeedDropKmh) continue
                val decelG = dropMps / (dtMs / 1000f) / 9.80665f
                if (decelG >= minSustainedDecelG && decelG > bestDecelG) {
                    bestDecelG = decelG
                }
            }
            return bestDecelG
        }
    }

    data class DrivingDynamicsSample(
        val timestampMs: Long,
        /** 纵向减速度（正值表示刹车减速，单位 g，>0.55g 触发）。 */
        val decelerationG: Float = 0f,
        val absActive: Boolean = false,
        val tractionControlActive: Boolean = false,
        /** 方向盘角速度（度/秒），绝对值 >=240°/s 判定为急转向闪避。 */
        val steeringRateDegPerSec: Float = 0f,
        /** 横向加速度（单位 g），绝对值 >0.45g 判定为急转向闪避。 */
        val lateralG: Float = 0f,
    )

    data class SegmentEntry(
        val file: File,
        val startEpochMs: Long,
        val endEpochMs: Long,
        val sealed: Boolean,
    )

    data class PendingIncident(
        val eventId: String,
        val eventEpochMs: Long,
        val reasons: Set<TriggerReason>,
        val windowStartMs: Long,
        val windowEndMs: Long,
    )

    data class LockedIncidentResult(
        val eventId: String,
        val eventEpochMs: Long,
        val reasons: Set<TriggerReason>,
        val outputDir: File,
        val copiedFiles: List<File>,
        val totalBytesCopied: Long,
        val errorMessage: String? = null,
    )

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val eventSeq = AtomicInteger(0)
    private val segments = LinkedHashMap<String, SegmentEntry>()
    private val pendingIncidents = mutableListOf<PendingIncident>()
    private val completedResults = CopyOnWriteArrayList<LockedIncidentResult>()
    private var lastTriggerMs: Long = Long.MIN_VALUE
    private var lastCopiedSourceKeys: Set<String> = emptySet()
    private var lastCopiedEventEpochMs: Long = Long.MIN_VALUE

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "xingrui-dvr-locker-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /** 登记或更新一段原厂/自研记录仪视频分段（未封口 sealed=false 时不会提前拷贝半截坏文件）。 */
    fun registerOrUpdateSegment(entry: SegmentEntry): List<Future<LockedIncidentResult>> {
        if (closed.get()) return emptyList()
        val key = runCatching { entry.file.canonicalPath }.getOrDefault(entry.file.absolutePath)
        synchronized(lock) {
            segments[key] = entry
            pruneOldSegmentsLocked(entry.endEpochMs)
        }
        return if (entry.sealed) {
            dispatchReadyPendingIncidents()
        } else {
            emptyList()
        }
    }

    /** 分段封口通知快捷入口：将指定文件标记为 sealed=true 并立即检查可锁存的待处理事件。 */
    fun onSegmentSealed(file: File, endEpochMs: Long): List<Future<LockedIncidentResult>> {
        if (closed.get()) return emptyList()
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        synchronized(lock) {
            val prev = segments[key]
            if (prev != null) {
                segments[key] = prev.copy(endEpochMs = maxOf(prev.endEpochMs, endEpochMs), sealed = true)
            } else {
                segments[key] = SegmentEntry(
                    file = file,
                    startEpochMs = (endEpochMs - DEFAULT_FALLBACK_SEGMENT_MS).coerceAtLeast(0L),
                    endEpochMs = endEpochMs,
                    sealed = true,
                )
            }
        }
        return dispatchReadyPendingIncidents()
    }

    /**
     * 评估行车动力学样本：命中急刹(>0.55g)/ABS/TCS/急转向时登记前30s+后15s锁存窗口；
     * 若所需后15s分段均已封口则立即派发后台流式拷贝，否则等待后续 onSegmentSealed 触发。
     */
    fun onDynamicsSample(sample: DrivingDynamicsSample): PendingIncident? {
        if (closed.get()) return null
        val reasons = evaluateTriggerReasons(sample)
        if (reasons.isEmpty()) return null

        val incident: PendingIncident = synchronized(lock) {
            if (lastTriggerMs != Long.MIN_VALUE && (sample.timestampMs - lastTriggerMs) < triggerCooldownMs) {
                // 冷却期内合并新原因到最近一条待处理事件
                val latest = pendingIncidents.lastOrNull()
                if (latest != null) {
                    val merged = latest.copy(
                        reasons = latest.reasons + reasons,
                        windowEndMs = maxOf(latest.windowEndMs, sample.timestampMs + postWindowMs),
                    )
                    pendingIncidents[pendingIncidents.lastIndex] = merged
                    return merged
                }
                return null
            }
            lastTriggerMs = sample.timestampMs
            val id = buildEventId(sample.timestampMs, eventSeq.incrementAndGet())
            PendingIncident(
                eventId = id,
                eventEpochMs = sample.timestampMs,
                reasons = reasons,
                windowStartMs = (sample.timestampMs - preWindowMs).coerceAtLeast(0L),
                windowEndMs = sample.timestampMs + postWindowMs,
            ).also { pendingIncidents.add(it) }
        }

        dispatchReadyPendingIncidents()
        return incident
    }

    /**
     * 车主主动点击「紧急锁存」一键锁定四向录像：
     * - 若当前已有正在持续录制的分段，登记前 30s + 后 15s 锁存窗口，同时若磁盘已有最近一段已封口切片则立即保底拷贝；
     * - 若当前无新录制分段、仅有已封口分段，则立即将最近一段已封口四路录像零转码锁存至 XingruiLockedEvents/。
     */
    fun triggerManualIncident(timestampMs: Long = System.currentTimeMillis()): PendingIncident? {
        if (closed.get()) return null
        val immediateTasks = mutableListOf<Pair<PendingIncident, List<SegmentEntry>>>()
        val queuedOrImmediate: PendingIncident = synchronized(lock) {
            val id = buildEventId(timestampMs, eventSeq.incrementAndGet())
            val preStart = (timestampMs - preWindowMs).coerceAtLeast(0L)
            val sealedRecent = segments.values
                .filter { it.sealed }
                .sortedByDescending { it.endEpochMs }
            val overlappingSealed = sealedRecent
                .filter { it.endEpochMs >= preStart }
                .sortedBy { it.startEpochMs }
            val hasUnsealedActive = segments.values.any { !it.sealed }
            if (!hasUnsealedActive && (overlappingSealed.isNotEmpty() || sealedRecent.isNotEmpty())) {
                val targetSegs = overlappingSealed.ifEmpty { listOf(sealedRecent.first()) }
                val inc = PendingIncident(
                    eventId = id,
                    eventEpochMs = timestampMs,
                    reasons = setOf(TriggerReason.MANUAL_EMERGENCY),
                    windowStartMs = targetSegs.first().startEpochMs,
                    windowEndMs = targetSegs.last().endEpochMs,
                )
                immediateTasks.add(inc to targetSegs)
                inc
            } else {
                PendingIncident(
                    eventId = id,
                    eventEpochMs = timestampMs,
                    reasons = setOf(TriggerReason.MANUAL_EMERGENCY),
                    windowStartMs = preStart,
                    windowEndMs = timestampMs + postWindowMs,
                ).also { pendingIncidents.add(it) }
            }
        }
        immediateTasks.forEach { (inc, segs) ->
            ioExecutor.submit<LockedIncidentResult> {
                copyIncidentSegmentsZeroTranscode(inc, segs)
            }
        }
        dispatchReadyPendingIncidents()
        return queuedOrImmediate
    }

    /** 主动检查并派发所有后 15s 分段已封口的待锁存事件。 */
    fun dispatchReadyPendingIncidents(): List<Future<LockedIncidentResult>> {
        if (closed.get()) return emptyList()
        val tasksToRun = mutableListOf<Pair<PendingIncident, List<SegmentEntry>>>()
        synchronized(lock) {
            val iter = pendingIncidents.iterator()
            while (iter.hasNext()) {
                val pending = iter.next()
                val overlapping = segments.values
                    .filter { seg -> seg.endEpochMs >= pending.windowStartMs && seg.startEpochMs <= pending.windowEndMs }
                    .sortedBy { it.startEpochMs }
                if (overlapping.isEmpty()) continue
                val allOverlappingSealed = overlapping.all { it.sealed }
                val coversPostWindow = overlapping.any { it.sealed && it.endEpochMs >= pending.windowEndMs }
                if (allOverlappingSealed && coversPostWindow) {
                    iter.remove()
                    val srcKeys = overlapping.mapTo(LinkedHashSet()) { seg ->
                        runCatching { seg.file.canonicalPath }.getOrDefault(seg.file.absolutePath)
                    }
                    val isManual = TriggerReason.MANUAL_EMERGENCY in pending.reasons
                    val isDuplicateAutoWindow = !isManual &&
                        srcKeys.isNotEmpty() &&
                        srcKeys == lastCopiedSourceKeys &&
                        lastCopiedEventEpochMs != Long.MIN_VALUE &&
                        (pending.eventEpochMs - lastCopiedEventEpochMs) in 0L..DUPLICATE_SEGMENT_DEDUP_MS
                    if (!isDuplicateAutoWindow) {
                        lastCopiedSourceKeys = srcKeys
                        lastCopiedEventEpochMs = pending.eventEpochMs
                        tasksToRun.add(pending to overlapping)
                    }
                }
            }
        }
        return tasksToRun.map { (incident, segs) ->
            ioExecutor.submit<LockedIncidentResult> {
                copyIncidentSegmentsZeroTranscode(incident, segs)
            }
        }
    }

    fun pendingCount(): Int = synchronized(lock) { pendingIncidents.size }

    fun completedResults(): List<LockedIncidentResult> = completedResults.toList()

    /** 等待后台当前已入队拷贝全部结束（供测试或关机前有限等待）。 */
    fun awaitIdle(timeoutMs: Long = 5_000L): Boolean {
        if (closed.get()) return true
        return runCatching {
            ioExecutor.submit { }.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        }.getOrDefault(false)
    }

    private fun copyIncidentSegmentsZeroTranscode(
        incident: PendingIncident,
        segs: List<SegmentEntry>,
    ): LockedIncidentResult {
        val canonicalSrcRoot = sourceDir.canonicalFile
        val srcPrefix = ensureDirSuffix(canonicalSrcRoot.path)

        if (!lockedRootDir.exists()) {
            lockedRootDir.mkdirs()
        }
        val canonicalLockedRoot = lockedRootDir.canonicalFile
        val lockedPrefix = ensureDirSuffix(canonicalLockedRoot.path)
        val eventDir = File(canonicalLockedRoot, incident.eventId)
        val copiedFiles = mutableListOf<File>()
        var totalBytes = 0L

        try {
            check(eventDir.canonicalPath.startsWith(lockedPrefix)) { "锁存事件目录越界" }
            if (!eventDir.exists()) {
                check(eventDir.mkdirs() || eventDir.exists()) { "无法创建锁存目录" }
            }
            val eventDirPrefix = ensureDirSuffix(eventDir.canonicalPath)

            val buffer = ByteArray(STREAM_COPY_BUFFER_BYTES)
            for (seg in segs) {
                if (closed.get()) break
                val srcFile = seg.file
                if (!srcFile.exists() || !srcFile.isFile) continue
                if (srcFile.name.startsWith(".")) continue
                val extLower = srcFile.extension.lowercase(Locale.US)
                if (extLower !in ALLOWED_COPY_EXTENSIONS) continue

                val srcCanonical = srcFile.canonicalFile
                if (!srcCanonical.path.startsWith(srcPrefix)) continue
                if (hasHiddenSegmentRelativeTo(canonicalSrcRoot, srcCanonical)) continue

                val safeFileName = sanitizeFileName(srcFile.name)
                val destFile = File(eventDir, safeFileName)
                check(destFile.canonicalPath.startsWith(eventDirPrefix)) { "锁存目标文件路径越界" }

                val tempPart = File(eventDir, "$safeFileName.${System.nanoTime()}.part")
                check(tempPart.canonicalPath.startsWith(eventDirPrefix)) { "锁存临时路径越界" }

                try {
                    var bytesWritten = 0L
                    FileInputStream(srcCanonical).use { fis ->
                        FileOutputStream(tempPart).use { fos ->
                            while (true) {
                                val read = fis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                                bytesWritten += read
                            }
                            fos.flush()
                            fos.fd.sync()
                        }
                    }
                    val moved = runCatching {
                        Files.move(
                            tempPart.toPath(),
                            destFile.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                        true
                    }.getOrElse {
                        if (destFile.exists()) destFile.delete()
                        tempPart.renameTo(destFile)
                    }
                    check(moved) { "原子落盘锁存分段失败" }
                    copiedFiles.add(destFile)
                    totalBytes += bytesWritten
                } catch (copyErr: Throwable) {
                    runCatching { tempPart.delete() }
                    throw copyErr
                }
            }

            // 写入轻量事件归档元数据（只读参考，DvrLanStreamServer 媒体白名单绝不会将其作为可执行资源暴露）
            val meta = mapOf(
                "eventId" to incident.eventId,
                "eventEpochMs" to incident.eventEpochMs,
                "windowStartMs" to incident.windowStartMs,
                "windowEndMs" to incident.windowEndMs,
                "reasons" to incident.reasons.map { it.code }.sorted(),
                "files" to copiedFiles.map { it.name },
                "totalBytes" to totalBytes,
            )
            TripAtomicJsonStore.writeAtomicJson(
                baseDir = eventDir,
                fileName = "event_meta.json",
                jsonText = TripAtomicJsonStore.encode(meta),
            )

            val result = LockedIncidentResult(
                eventId = incident.eventId,
                eventEpochMs = incident.eventEpochMs,
                reasons = incident.reasons,
                outputDir = eventDir,
                copiedFiles = copiedFiles,
                totalBytesCopied = totalBytes,
            )
            completedResults.add(result)
            runCatching { onEventLocked(result) }
            return result
        } catch (err: Throwable) {
            val failed = LockedIncidentResult(
                eventId = incident.eventId,
                eventEpochMs = incident.eventEpochMs,
                reasons = incident.reasons,
                outputDir = eventDir,
                copiedFiles = copiedFiles,
                totalBytesCopied = totalBytes,
                errorMessage = LogSanitizer.sanitize(err.message ?: err.javaClass.simpleName),
            )
            completedResults.add(failed)
            runCatching { onEventLocked(failed) }
            return failed
        }
    }

    private fun pruneOldSegmentsLocked(latestEpochMs: Long) {
        val cutoff = latestEpochMs - MAX_SEGMENT_RETENTION_MS
        val iter = segments.entries.iterator()
        while (iter.hasNext()) {
            val seg = iter.next().value
            if (seg.sealed && seg.endEpochMs < cutoff) {
                iter.remove()
            }
        }
    }

    private fun buildEventId(epochMs: Long, seq: Int): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
        return "EVT_${fmt.format(Date(epochMs))}_${String.format(Locale.US, "%03d", seq % 1000)}"
    }

    private fun sanitizeFileName(raw: String): String {
        val clean = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.')
        return clean.ifBlank { "segment_${System.nanoTime()}.mp4" }
    }

    private fun hasHiddenSegmentRelativeTo(root: File, target: File): Boolean {
        var cur: File? = target
        while (cur != null && cur != root) {
            if (cur.name.startsWith(".")) return true
            cur = cur.parentFile
        }
        return false
    }

    private fun ensureDirSuffix(path: String): String =
        if (path.endsWith(File.separator)) path else "$path${File.separator}"

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ioExecutor.shutdownNow()
    }

    companion object {
        const val LOCKED_DIR_NAME = "XingruiLockedEvents"
        const val HARD_BRAKE_THRESHOLD_G = 0.65f
        const val HARD_BRAKE_MIN_WINDOW_MS = 500L
        const val HARD_BRAKE_MAX_WINDOW_MS = 1_000L
        const val HARD_BRAKE_MIN_INITIAL_SPEED_KMH = 25.0f
        const val HARD_BRAKE_MIN_DROP_KMH = 15.0f
        const val SHARP_STEER_RATE_DEG_PER_SEC = 240.0f
        const val SHARP_STEER_LATERAL_G = 0.45f
        const val DEFAULT_PRE_WINDOW_MS = 30_000L
        const val DEFAULT_POST_WINDOW_MS = 15_000L
        const val DEFAULT_TRIGGER_COOLDOWN_MS = 45_000L
        const val DUPLICATE_SEGMENT_DEDUP_MS = 90_000L
        private const val DEFAULT_FALLBACK_SEGMENT_MS = 60_000L
        private const val MAX_SEGMENT_RETENTION_MS = 15L * 60L * 1000L
        private const val STREAM_COPY_BUFFER_BYTES = 64 * 1024
        val ALLOWED_COPY_EXTENSIONS = setOf("mp4", "ts")

        fun evaluateTriggerReasons(sample: DrivingDynamicsSample): Set<TriggerReason> {
            val reasons = LinkedHashSet<TriggerReason>()
            if (sample.decelerationG >= HARD_BRAKE_THRESHOLD_G) {
                reasons += TriggerReason.HARD_BRAKE
            }
            if (sample.absActive) {
                reasons += TriggerReason.ABS_ACTIVE
            }
            if (sample.tractionControlActive) {
                reasons += TriggerReason.TRACTION_CONTROL_ACTIVE
            }
            if (abs(sample.steeringRateDegPerSec) >= SHARP_STEER_RATE_DEG_PER_SEC ||
                abs(sample.lateralG) > SHARP_STEER_LATERAL_G
            ) {
                reasons += TriggerReason.SHARP_STEER
            }
            return reasons
        }
    }
}
