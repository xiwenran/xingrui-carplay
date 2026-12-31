package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.pow

internal const val MICROPHONE_CAPTURE_RATE_HZ = 16_000

internal data class OpenedMicrophoneSession(
    val recorder: AudioRecord,
    val audioSource: Int,
    val effectsHandle: Closeable,
)

/**
 * 车机麦克风采集与原车「你好吉利」语音和平共处策略（纯 JVM 可测）：
 * - 仅真实通话（telephony）才启用 VOICE_COMMUNICATION + 硬件 AEC/NS + MODE_IN_COMMUNICATION，
 *   并在被短暂中断时允许最多 2 次自愈重试；
 * - 非通话流（default / compatibility / speechRecognition / 电平测试）一律保持 MODE_NORMAL 与普通 MIC，
 *   不挂载抢占通话 DSP 的硬件 AEC/NS；一旦被原车「你好吉利」抢麦，立即礼让释放，绝不 150ms 后反抢。
 */
internal object MicrophoneCapturePolicy {
    const val TELEPHONY_MAX_REBUILD_ATTEMPTS = 2
    const val NON_TELEPHONY_MAX_REBUILD_ATTEMPTS = 0

    fun isTelephony(audioType: String): Boolean =
        audioType.equals("telephony", ignoreCase = true)

    fun requiresCommunicationMode(audioType: String): Boolean =
        isTelephony(audioType)

    fun shouldAttachHardwareAec(audioType: String): Boolean =
        isTelephony(audioType)

    fun candidateAudioSources(audioType: String): IntArray =
        if (isTelephony(audioType)) {
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            )
        } else {
            intArrayOf(MediaRecorder.AudioSource.MIC)
        }

    fun maxRebuildAttemptsOnInterrupt(audioType: String): Int =
        if (isTelephony(audioType)) {
            TELEPHONY_MAX_REBUILD_ATTEMPTS
        } else {
            NON_TELEPHONY_MAX_REBUILD_ATTEMPTS
        }
}

/**
 * 按音频流类型打开车机麦克风链路：
 * 1) 真实通话（telephony）优先请求 VOICE_COMMUNICATION 并挂载系统硬件 AcousticEchoCanceler 与 NoiseSuppressor，
 *    消除车内喇叭外放灌入顶棚麦导致的通话回音；
 * 2) 非通话流（default / compatibility / speechRecognition / 电平测试）走普通 MIC 且不挂硬件 AEC/NS，
 *    避免在 Android 9 亿咖通 E02 上锁死通话 DSP 导致原车「你好吉利」语音唤醒失效。
 */
internal fun openMicrophoneSession(
    audioType: String,
    sampleRate: Int,
    requestedBufferBytes: Int,
): OpenedMicrophoneSession {
    val minBuffer = AudioRecord.getMinBufferSize(
        sampleRate,
        AndroidAudioFormat.CHANNEL_IN_MONO,
        AndroidAudioFormat.ENCODING_PCM_16BIT,
    )
    check(minBuffer > 0) { "microphone unavailable at $sampleRate Hz" }
    val bufferBytes = maxOf(minBuffer * 2, requestedBufferBytes)
    val sources = MicrophoneCapturePolicy.candidateAudioSources(audioType)
    var chosenRecorder: AudioRecord? = null
    var chosenSource = MediaRecorder.AudioSource.MIC
    for (src in sources) {
        val candidate = runCatching {
            AudioRecord.Builder()
                .setAudioSource(src)
                .setAudioFormat(
                    AndroidAudioFormat.Builder()
                        .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AndroidAudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufferBytes)
                .build()
        }.getOrNull() ?: continue
        if (candidate.state == AudioRecord.STATE_INITIALIZED) {
            chosenRecorder = candidate
            chosenSource = src
            break
        } else {
            runCatching { candidate.release() }
        }
    }
    val recorder = chosenRecorder ?: error("microphone recorder failed to initialize")
    val attachAec = MicrophoneCapturePolicy.shouldAttachHardwareAec(audioType)
    val sessionId = recorder.audioSessionId
    val aec = if (attachAec) {
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            } else {
                null
            }
        }.getOrNull()
    } else {
        null
    }
    val ns = if (attachAec) {
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            } else {
                null
            }
        }.getOrNull()
    } else {
        null
    }
    Log.i(
        "xcertplay-mic",
        "opened microphone audioType=$audioType source=$chosenSource rate=${sampleRate}Hz " +
            "aec=${aec?.enabled == true} ns=${ns?.enabled == true}",
    )
    val effects = Closeable {
        runCatching { aec?.release() }
        runCatching { ns?.release() }
    }
    return OpenedMicrophoneSession(recorder = recorder, audioSource = chosenSource, effectsHandle = effects)
}

object MicrophoneGain {
    const val MIN_PERCENT = 50
    const val MAX_PERCENT = 1000
    const val DEFAULT_PERCENT = 100

    /** Slider positions are spaced evenly in decibels: 1 dB per step, -6 dB (0.5x) to +20 dB (10x). */
    const val MIN_DB = -6
    const val MAX_DB = 20
    const val STEP_DB = 1
    const val STEP_COUNT = (MAX_DB - MIN_DB) / STEP_DB + 1

    fun sanitize(percent: Int): Int =
        percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun percentForStep(step: Int): Int {
        val db = MIN_DB + step.coerceIn(0, STEP_COUNT - 1) * STEP_DB
        return sanitize(Math.round(DEFAULT_PERCENT * 10.0.pow(db / 20.0)).toInt())
    }

    fun stepForPercent(percent: Int): Int {
        val db = 20.0 * log10(sanitize(percent).toDouble() / DEFAULT_PERCENT)
        return Math.round((db - MIN_DB) / STEP_DB).toInt().coerceIn(0, STEP_COUNT - 1)
    }

    internal fun applyPcm16InPlace(buffer: ByteArray, count: Int, percent: Int): Int {
        require(count in 0..buffer.size)
        val gain = sanitize(percent)
        var peak = 0
        var offset = 0
        while (offset + 1 < count) {
            val sample = (
                (buffer[offset].toInt() and 0xff) or
                    (buffer[offset + 1].toInt() shl 8)
                ).toShort().toInt()
            val amplified =
                (sample * gain / 100).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buffer[offset] = amplified.toByte()
            buffer[offset + 1] = (amplified ushr 8).toByte()
            peak = maxOf(peak, kotlin.math.abs(amplified))
            offset += 2
        }
        return peak
    }

    internal fun peakPercent(peak: Int): Int =
        (peak.coerceIn(0, 32_768) * 100 / 32_768).coerceIn(0, 100)
}

/** Keeps communication mode active until every telephony microphone recorder has closed. */
internal class AudioModeLeaseManager(
    private val readMode: () -> Int,
    private val writeMode: (Int) -> Unit,
    private val communicationMode: Int,
    private val normalMode: Int = AudioManager.MODE_NORMAL,
) {
    private var users = 0
    private var previousMode = normalMode
    private var changedMode = false

    @Synchronized
    fun acquire(): Closeable {
        if (users == 0) {
            previousMode = readMode()
            changedMode = previousMode != communicationMode
            if (changedMode) writeMode(communicationMode)
            check(readMode() == communicationMode) {
                "Android communication audio mode was not enabled"
            }
        }
        users++
        val closed = AtomicBoolean(false)
        return Closeable {
            if (closed.compareAndSet(false, true)) release()
        }
    }

    @Synchronized
    fun forceResetToNormalIfIdle(): Boolean {
        if (users > 0) return false
        if (readMode() == communicationMode) {
            writeMode(normalMode)
            return true
        }
        return false
    }

    @Synchronized
    private fun release() {
        check(users > 0)
        users--
        if (users == 0 && readMode() == communicationMode) {
            val targetMode = if (changedMode && previousMode != communicationMode) {
                previousMode
            } else {
                normalMode
            }
            writeMode(targetMode)
        }
    }
}

internal object MicrophoneAudioMode {
    private var leases: AudioModeLeaseManager? = null

    @Synchronized
    private fun managerFor(context: Context): AudioModeLeaseManager =
        leases ?: run {
            val audioManager =
                context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            AudioModeLeaseManager(
                readMode = { audioManager.mode },
                writeMode = { audioManager.mode = it },
                communicationMode = AudioManager.MODE_IN_COMMUNICATION,
                normalMode = AudioManager.MODE_NORMAL,
            ).also { leases = it }
        }

    @Synchronized
    fun acquire(context: Context): Closeable = managerFor(context).acquire()

    @Synchronized
    fun forceResetToNormalIfIdle(context: Context): Boolean =
        runCatching { managerFor(context).forceResetToNormalIfIdle() }.getOrDefault(false)
}

/** Records the same stream used by CarPlay and reports the amplified peak every ~100 ms. */
class MicrophoneLevelMonitor(
    context: Context,
    private val gainPercent: () -> Int,
    private val onPeakPercent: (Int) -> Unit,
    private val onStopped: (Throwable?) -> Unit,
) : Closeable {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    @Volatile private var recorder: AudioRecord? = null
    private var thread: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            thread = Thread(::capture, "microphone-level-test").apply {
                isDaemon = true
                start()
            }
            true
        } catch (error: Exception) {
            running.set(false)
            onStopped(error)
            false
        }
    }

    private fun capture() {
        var failure: Throwable? = null
        var openedSession: OpenedMicrophoneSession? = null
        var activeRecorder: AudioRecord? = null
        try {
            val frameBytes =
                MICROPHONE_CAPTURE_RATE_HZ * BYTES_PER_SAMPLE * REPORT_MILLIS / 1000
            openedSession = openMicrophoneSession(
                audioType = "default",
                sampleRate = MICROPHONE_CAPTURE_RATE_HZ,
                requestedBufferBytes = frameBytes * 2,
            )
            activeRecorder = openedSession.recorder
            recorder = activeRecorder
            if (!running.get()) return
            activeRecorder.startRecording()
            val buffer = ByteArray(frameBytes)
            while (running.get()) {
                val count =
                    activeRecorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                if (count < 0) error("microphone level read failed code=$count")
                if (count == 0) continue
                val peak =
                    MicrophoneGain.applyPcm16InPlace(buffer, count, gainPercent())
                onPeakPercent(MicrophoneGain.peakPercent(peak))
            }
        } catch (error: Exception) {
            if (running.get()) failure = error
        } finally {
            running.set(false)
            recorder = null
            try {
                activeRecorder?.stop()
            } catch (_: Exception) {
                // The recorder may already have been stopped by close().
            }
            try {
                openedSession?.effectsHandle?.close()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                activeRecorder?.release()
            } catch (_: Exception) {
                // Best effort.
            }
            onStopped(failure)
        }
    }

    override fun close() {
        running.set(false)
        try {
            recorder?.stop()
        } catch (_: Exception) {
            // Best effort; the worker releases the recorder.
        }
        thread?.let { worker ->
            try {
                worker.join(CLOSE_JOIN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (worker.isAlive) worker.interrupt()
        }
    }

    private companion object {
        const val BYTES_PER_SAMPLE = 2
        const val REPORT_MILLIS = 100
        const val CLOSE_JOIN_MILLIS = 500L
    }
}

internal fun expandMonoPcm(input: ByteArray, channels: Int): ByteArray {
    require(channels > 0 && input.size % 2 == 0)
    if (channels == 1) return input
    return ByteArray(input.size * channels).also { output ->
        for (sample in 0 until input.size / 2) {
            for (channel in 0 until channels) {
                val outputOffset = (sample * channels + channel) * 2
                output[outputOffset] = input[sample * 2]
                output[outputOffset + 1] = input[sample * 2 + 1]
            }
        }
    }
}

/** Streaming mono PCM16 resampler used between fixed Android capture and negotiated output. */
internal class PcmMonoResampler(
    private val inputRate: Int,
    private val outputRate: Int,
) {
    private var inputSamples = 0L
    private var nextOutputPosition = 0L
    private var previousSample = 0
    private var pendingLowByte = -1

    init {
        require(inputRate > 0 && outputRate > 0)
    }

    fun convert(input: ByteArray, offset: Int, count: Int): ByteArray {
        require(offset >= 0 && count >= 0 && offset + count <= input.size)
        val output = ByteArrayOutputStream((count.toLong() * outputRate / inputRate + 4).toInt())
        var cursor = offset
        val end = offset + count
        if (pendingLowByte >= 0 && cursor < end) {
            writeSample(pendingLowByte or (input[cursor].toInt() shl 8), output)
            pendingLowByte = -1
            cursor++
        }
        while (cursor + 1 < end) {
            val sample =
                (input[cursor].toInt() and 0xff) or (input[cursor + 1].toInt() shl 8)
            writeSample(sample, output)
            cursor += 2
        }
        if (cursor < end) pendingLowByte = input[cursor].toInt() and 0xff
        return output.toByteArray()
    }

    private fun writeSample(rawSample: Int, output: ByteArrayOutputStream) {
        val sample = rawSample.toShort().toInt()
        val currentPosition = inputSamples * outputRate
        while (nextOutputPosition <= currentPosition) {
            val leftIndex = nextOutputPosition / outputRate
            val fraction = nextOutputPosition % outputRate
            val value = if (leftIndex == inputSamples || inputSamples == 0L) {
                sample
            } else {
                (
                    previousSample.toLong() * (outputRate - fraction) +
                        sample.toLong() * fraction
                ).div(outputRate).toInt()
            }
            output.write(value and 0xff)
            output.write((value ushr 8) and 0xff)
            nextOutputPosition += inputRate
        }
        previousSample = sample
        inputSamples++
    }
}
