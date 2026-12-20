package com.shilapi.xcertplay

import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * E02 车机防闪存磨损 512 KB 纯内存环形日志缓冲区（彻底替代旧 30 MB 持续刷盘日志）：
 * - 日常运行 0 磁盘 I/O、0 刷盘线程、0 eMMC 擦写；
 * - 固定保留头段（首连握手上下文）与滚动尾段，所有记录经过 LogSanitizer 统一脱敏且保证 UTF-8 安全截断；
 * - 仅在用户手动导出诊断或 P 档结账显式调用 exportToFileAtomic(target) 时，以同目录 .tmp + fsync + 原子 rename 落盘。
 */
internal class SessionLogFile(
    val file: File? = null,
    private val maxBytes: Int = MAX_BYTES,
    private val headLimitBytes: Int = (maxBytes / 8).coerceAtLeast(512),
    private val onError: (String) -> Unit = {},
) : Closeable {
    init {
        require(maxBytes >= 2048) { "maxBytes must be >= 2048" }
        require(headLimitBytes in 1..(maxBytes - RETENTION_MARKER_RESERVE - TRUNCATION_MARKER_RESERVE - 128))
    }

    private val lock = ReentrantLock()
    private val headRecords = ArrayList<ByteArray>()
    private val tailRecords = ArrayDeque<ByteArray>()
    private var headBytes = 0
    private var tailBytes = 0
    private var headFrozen = false
    private var retentionMarker = ByteArray(0)
    private var removedBytes = 0L
    private var removedRecords = 0L
    private var rotations = 0L
    private var closed = false
    private val droppedVideoPackets = AtomicLong(0)
    private val formatter = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    val totalBufferedBytes: Int
        get() = lock.withLock { headBytes + retentionMarker.size + tailBytes }

    fun reset(header: String) {
        lock.withLock {
            check(!closed) { "SessionLogFile is closed" }
            headRecords.clear()
            tailRecords.clear()
            headBytes = 0
            tailBytes = 0
            headFrozen = false
            retentionMarker = ByteArray(0)
            removedBytes = 0
            removedRecords = 0
            rotations = 0
            droppedVideoPackets.set(0)
            appendRecordLocked(header)
        }
    }

    fun append(line: String) {
        lock.withLock {
            if (closed) {
                onError("Log append rejected after close")
                return
            }
            flushVideoLossLocked()
            appendRecordLocked(line)
        }
    }

    fun appendTimestamped(message: String, timestampMillis: Long) {
        val ts = formatter.get()!!.format(Date(timestampMillis))
        append("$ts  $message")
    }

    fun appendVideoPacket(
        type: Int,
        codec: String,
        sequence: Long,
        header: ByteArray,
        wire: ByteArray,
        plain: ByteArray?,
    ) = appendVideoPacket(type, codec, sequence, header, wire, wire.size, plain, plain?.size ?: 0)

    fun appendVideoPacket(
        type: Int,
        codec: String,
        sequence: Long,
        header: ByteArray,
        wire: ByteArray,
        wireLength: Int,
        plain: ByteArray?,
        plainLength: Int,
    ) {
        if (!lock.tryLock()) {
            droppedVideoPackets.incrementAndGet()
            return
        }
        try {
            if (closed) return
            require(wireLength in 0..wire.size)
            require(plainLength in 0..(plain?.size ?: 0))
            val payload = plain?.takeUnless { it === wire }
            val payloadLength = if (payload == null) 0 else plainLength
            val rawSize = header.size.toLong() + wireLength + payloadLength
            val recordBudget = maxBytes - headLimitBytes - RETENTION_MARKER_RESERVE - TRUNCATION_MARKER_RESERVE - 1024
            // Hex 编码体积翻倍，在 512 KB 内存预算下严格防止单帧挤爆缓冲区。
            if (rawSize * 2 > recordBudget || rawSize > MAX_VIDEO_PACKET_BYTES) {
                droppedVideoPackets.incrementAndGet()
                return
            }
            flushVideoLossLocked()
            val ts = formatter.get()!!.format(Date(System.currentTimeMillis()))
            val text = buildString {
                append(ts)
                append("  TRACE MEDIA VIDEO type=").append(type)
                append(" codec=").append(codec)
                append(" sequence=").append(sequence)
                append(" opcode=").append(header.getOrNull(4)?.toInt()?.and(0xff))
                append(" headerBytes=").append(header.size)
                append(" wireBytes=").append(wireLength)
                append(" plainBytes=").append(payloadLength)
                append("\n  headerHex=").append(hex(header, header.size))
                append("\n  wireHex=").append(hex(wire, wireLength))
                if (payload != null) {
                    append("\n  plainHex=").append(hex(payload, payloadLength))
                }
            }
            appendRecordLocked(text)
        } finally {
            lock.unlock()
        }
    }

    /** 以脱敏纯文本形式快照当前内存环形日志（供设置页查看或拼入探针报告）。 */
    fun snapshotText(): String = LogSanitizer.sanitize(String(snapshotRawBytes(), StandardCharsets.UTF_8))

    /** 读取最近 [limit] 行并统一脱敏（供 UI 或诊断读取，避免热路径 append 执行正则）。 */
    fun readRecentText(limit: Int = 80): String {
        if (limit <= 0) return ""
        val raw = String(snapshotRawBytes(), StandardCharsets.UTF_8)
        if (raw.isEmpty()) return ""
        val tail = raw.trimEnd('\n').split('\n').takeLast(limit).joinToString("\n")
        return LogSanitizer.sanitize(tail)
    }

    /** 取最近 [limit] 行内存日志（供设置页弹窗零磁盘 I/O 瞬时展示）。 */
    fun recentLines(limit: Int = 80): List<String> {
        val text = readRecentText(limit)
        if (text.isEmpty()) return emptyList()
        return text.split('\n')
    }

    /** 仅在显式诊断导出时执行：统一脱敏后以同目录 .tmp + fsync + 原子 renameTo 落盘。 */
    fun exportToFileAtomic(target: File): File {
        val payload = snapshotText().toByteArray(StandardCharsets.UTF_8)
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val temp = File.createTempFile("${target.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            if (target.exists()) {
                target.delete()
            }
            check(temp.renameTo(target)) { "Atomic rename failed for ${target.name}" }
            return target
        } catch (err: Throwable) {
            temp.delete()
            throw err
        }
    }

    private fun snapshotRawBytes(): ByteArray = lock.withLock {
        val total = headBytes + retentionMarker.size + tailBytes
        val out = ByteArrayOutputStream(total.coerceAtLeast(64))
        headRecords.forEach { out.write(it) }
        if (retentionMarker.isNotEmpty()) {
            out.write(retentionMarker)
        }
        tailRecords.forEach { out.write(it) }
        out.toByteArray()
    }

    private fun flushVideoLossLocked() {
        val dropped = droppedVideoPackets.getAndSet(0)
        if (dropped > 0) {
            appendRecordLocked("LOG VIDEO LOSS droppedPackets=$dropped reason=ring-capacity")
        }
    }

    private fun appendRecordLocked(rawLine: String) {
        // 热路径写内存不执行 LogSanitizer 5 道正则，统一延后至 readRecentText / snapshotText / 导出落盘阶段脱敏。
        val maxRecordBytes = maxBytes - headBytes - RETENTION_MARKER_RESERVE - TRUNCATION_MARKER_RESERVE - 1
        var bytes = rawLine.toByteArray(StandardCharsets.UTF_8)
        var truncationMarker = ByteArray(0)
        if (bytes.size > maxRecordBytes) {
            val originalSize = bytes.size
            var start = (bytes.size - maxRecordBytes).coerceAtLeast(0)
            while (start < bytes.size && (bytes[start].toInt() and 0xc0) == 0x80) {
                start++
            }
            bytes = bytes.copyOfRange(start, bytes.size)
            truncationMarker = (
                "LOG TRUNCATED originalRecordBytes=$originalSize keptSuffixBytes=${bytes.size}\n"
            ).toByteArray(StandardCharsets.UTF_8)
        }
        val record = ByteArray(truncationMarker.size + bytes.size + 1)
        System.arraycopy(truncationMarker, 0, record, 0, truncationMarker.size)
        System.arraycopy(bytes, 0, record, truncationMarker.size, bytes.size)
        record[record.lastIndex] = '\n'.code.toByte()

        val currentTotal = headBytes + retentionMarker.size + tailBytes
        if (currentTotal + record.size > maxBytes) {
            compactTailLocked(record.size)
        }
        if (!headFrozen && headBytes + record.size <= headLimitBytes) {
            headRecords.add(record)
            headBytes += record.size
        } else {
            headFrozen = true
            tailRecords.addLast(record)
            tailBytes += record.size
        }
    }

    private fun compactTailLocked(incomingRecordSize: Int) {
        val currentTotal = headBytes + retentionMarker.size + tailBytes
        val targetDrop = maxOf(
            maxBytes / 6,
            currentTotal + incomingRecordSize + RETENTION_MARKER_RESERVE - maxBytes,
        )
        var droppedNowBytes = 0L
        var droppedNowRecords = 0L
        while (tailRecords.isNotEmpty() && droppedNowBytes < targetDrop) {
            val evicted = tailRecords.removeFirst()
            tailBytes -= evicted.size
            droppedNowBytes += evicted.size
            droppedNowRecords++
        }
        removedBytes += droppedNowBytes
        removedRecords += droppedNowRecords
        rotations++
        retentionMarker = (
            "LOG RETENTION maxBytes=$maxBytes headLimitBytes=$headLimitBytes " +
                "headBytes=$headBytes rotations=$rotations " +
                "removedRecords=$removedRecords removedBytes=$removedBytes\n"
        ).toByteArray(StandardCharsets.UTF_8)
        // 若单次回收后仍略超限（如 retentionMarker 初次生成），继续弹旧尾段确保严格 <= maxBytes。
        while (tailRecords.isNotEmpty() &&
            headBytes + retentionMarker.size + tailBytes + incomingRecordSize > maxBytes
        ) {
            val evicted = tailRecords.removeFirst()
            tailBytes -= evicted.size
            removedBytes += evicted.size
            removedRecords++
        }
    }

    private fun hex(bytes: ByteArray, length: Int): String {
        val digits = "0123456789abcdef"
        val output = CharArray(length * 2)
        for (i in 0 until length) {
            val value = bytes[i].toInt() and 0xff
            output[i * 2] = digits[value ushr 4]
            output[i * 2 + 1] = digits[value and 15]
        }
        return String(output)
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            flushVideoLossLocked()
            closed = true
        }
    }

    companion object {
        const val MAX_BYTES = 512 * 1024
        private const val MAX_VIDEO_PACKET_BYTES = 64 * 1024L
        private const val RETENTION_MARKER_RESERVE = 512
        private const val TRUNCATION_MARKER_RESERVE = 128
    }
}
