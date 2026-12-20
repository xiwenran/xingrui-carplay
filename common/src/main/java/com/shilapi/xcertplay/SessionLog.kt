package com.shilapi.xcertplay

import com.shilapi.xcertplay.airplay.VideoCodec
import java.io.Closeable
import java.io.File

/**
 * 进程级 512 KB 内存环形日志汇流器（零日常刷盘）：
 * 日常日志完全驻留内存，仅在用户主动导出诊断时通过 exportToFileAtomic() 原子落盘。
 */
internal class SessionLog : Closeable {
    private val lock = Any()
    @Volatile private var activeLog: SessionLogFile? = null
    @Volatile var videoFramesEnabled = false

    fun start(file: File?, header: String, onError: (String) -> Unit = {}) {
        synchronized(lock) {
            if (activeLog != null) return
            val next = SessionLogFile(file = file, onError = onError)
            activeLog = next
            next.reset(header)
        }
    }

    fun start(header: String, onError: (String) -> Unit = {}) {
        start(file = null, header = header, onError = onError)
    }

    fun append(line: String) {
        synchronized(lock) { activeLog?.append(line) }
    }

    fun appendTimestamped(message: String, timestampMillis: Long) {
        synchronized(lock) { activeLog?.appendTimestamped(message, timestampMillis) }
    }

    fun appendVideoPacket(
        type: Int,
        codec: VideoCodec,
        sequence: Long,
        header: ByteArray,
        wire: ByteArray,
        plain: ByteArray?,
    ) = appendVideoPacket(type, codec, sequence, header, wire, wire.size, plain, plain?.size ?: 0)

    fun appendVideoPacket(
        type: Int,
        codec: VideoCodec,
        sequence: Long,
        header: ByteArray,
        wire: ByteArray,
        wireLength: Int,
        plain: ByteArray?,
        plainLength: Int,
    ) {
        if (!videoFramesEnabled) return
        activeLog?.appendVideoPacket(
            type,
            codec.name,
            sequence,
            header,
            wire,
            wireLength,
            plain,
            plainLength,
        )
    }

    fun readRecentText(limit: Int = 80): String =
        synchronized(lock) { activeLog?.readRecentText(limit).orEmpty() }

    fun recentLines(limit: Int = 80): List<String> =
        synchronized(lock) { activeLog?.recentLines(limit).orEmpty() }

    fun snapshotText(): String =
        synchronized(lock) { activeLog?.snapshotText().orEmpty() }

    fun bufferedBytes(): Int =
        synchronized(lock) { activeLog?.totalBufferedBytes ?: 0 }

    fun exportToFileAtomic(target: File): File? =
        synchronized(lock) { activeLog?.exportToFileAtomic(target) }

    override fun close() {
        synchronized(lock) {
            activeLog?.close()
            activeLog = null
        }
    }
}
