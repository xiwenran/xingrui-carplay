package com.shilapi.xcertplay.xingrui.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * <30ms 零外部依赖瞬时座舱警报语音核：
 * - 动态在内存/cache 目录合成 48kHz 16-bit 标准 RIFF WAV（苹果风双音和弦 + 共振峰语音提示轮廓），
 *   与星瑞 CAR_AUDIO_BUS 48kHz 采样率 1:1 对齐避免重采样延迟；
 * - 写入 cache 采用同目录 .tmp + fsync + 原子 rename 且按版本号跳过重复写盘，保护车机 eMMC 闪存；
 * - 预加载常驻 Android SoundPool 内存，触发门窗未关 / 胎温过热 / 雷达红区时零 IO 阻塞瞬时发声（<30ms）。
 */
class VoiceAlertPlayer private constructor(
    private val cacheDir: File,
    private val backend: SoundPoolBackend,
    private val packagedRawProvider: (AlertType) -> ByteArray? = { null },
    private val clockNanos: () -> Long = { System.nanoTime() },
) : Closeable {

    enum class AlertType(
        val fileName: String,
        val minIntervalMs: Long,
        val defaultVolume: Float,
        val priority: Int,
        val rawResId: Int? = null,
    ) {
        DOOR_OR_WINDOW_OPEN(
            fileName = "alert_door_window_v2.wav",
            minIntervalMs = 1_500L,
            defaultVolume = 0.94f,
            priority = 2,
            rawResId = R.raw.voice_alert_door_window,
        ),
        TIRE_OVERHEAT(
            fileName = "alert_tire_overheat_v2.wav",
            minIntervalMs = 2_000L,
            defaultVolume = 1.0f,
            priority = 3,
            rawResId = R.raw.voice_alert_tire_overheat,
        ),
        COLD_OIL_PROTECT(
            fileName = "alert_cold_oil_v2.wav",
            minIntervalMs = 5_000L,
            defaultVolume = 0.90f,
            priority = 2,
            rawResId = R.raw.voice_alert_cold_oil,
        ),
        RADAR_RED_ZONE(
            fileName = "alert_radar_red_v2.wav",
            minIntervalMs = 180L,
            defaultVolume = 0.88f,
            priority = 3,
            rawResId = null,
        ),
    }

    data class PlayResult(
        val triggered: Boolean,
        val streamId: Int,
        val latencyMs: Double,
        val reason: String,
    )

    interface SoundPoolBackend {
        fun loadFromFile(file: File, priority: Int, onReady: (soundId: Int) -> Unit): Int
        fun play(soundId: Int, leftVolume: Float, rightVolume: Float, priority: Int): Int
        fun release()
    }

    private val lock = Any()
    private val soundIds = EnumMap<AlertType, Int>(AlertType::class.java)
    private val loadedSoundIds = ConcurrentHashMap.newKeySet<Int>()
    private val lastPlayedMs = EnumMap<AlertType, Long>(AlertType::class.java)

    @Volatile
    private var preloaded = false

    @Volatile
    private var released = false

    val isPreloaded: Boolean
        get() = preloaded && !released

    fun preloadAll(): Map<AlertType, File> = synchronized(lock) {
        if (released) return emptyMap()
        val alertDir = File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
        val generatedFiles = EnumMap<AlertType, File>(AlertType::class.java)
        for (type in AlertType.entries) {
            val targetFile = File(alertDir, type.fileName)
            if (!targetFile.isFile || targetFile.length() < WAV_HEADER_BYTES + 16) {
                val wavBytes = packagedRawProvider(type)?.takeIf { it.size > WAV_HEADER_BYTES + 16 }
                    ?: AlertWaveSynthesizer.synthesizeWav(type)
                writeFileAtomically(targetFile, wavBytes)
            }
            generatedFiles[type] = targetFile
            if (!soundIds.containsKey(type)) {
                val id = backend.loadFromFile(targetFile, type.priority) { readyId ->
                    loadedSoundIds.add(readyId)
                }
                if (id > 0) {
                    soundIds[type] = id
                }
            }
        }
        preloaded = true
        generatedFiles
    }

    fun isReady(type: AlertType): Boolean {
        if (released) return false
        val id = synchronized(lock) { soundIds[type] } ?: return false
        return loadedSoundIds.contains(id)
    }

    /**
     * 瞬时触发已常驻 SoundPool 内存的座舱警报声，返回实测触发耗时（毫秒）。
     */
    fun play(
        type: AlertType,
        volume: Float = type.defaultVolume,
        nowMs: Long = clockNanos() / 1_000_000L,
    ): PlayResult {
        val startNs = clockNanos()
        if (released) {
            return PlayResult(false, 0, elapsedMs(startNs), "released")
        }
        val soundId: Int
        synchronized(lock) {
            val prevMs = lastPlayedMs[type]
            if (prevMs != null && nowMs - prevMs < type.minIntervalMs) {
                return PlayResult(false, 0, elapsedMs(startNs), "throttled")
            }
            val id = soundIds[type]
            if (id == null || !loadedSoundIds.contains(id)) {
                return PlayResult(false, 0, elapsedMs(startNs), "not_loaded")
            }
            soundId = id
            lastPlayedMs[type] = nowMs
        }
        val clampedVol = volume.coerceIn(0f, 1f)
        val streamId = runCatching {
            backend.play(soundId, clampedVol, clampedVol, type.priority)
        }.getOrDefault(0)
        val latency = elapsedMs(startNs)
        return if (streamId > 0) {
            PlayResult(true, streamId, latency, "ok")
        } else {
            PlayResult(false, 0, latency, "backend_play_failed")
        }
    }

    override fun close() {
        synchronized(lock) {
            if (released) return
            released = true
            preloaded = false
            soundIds.clear()
            loadedSoundIds.clear()
            lastPlayedMs.clear()
        }
        runCatching { backend.release() }
    }

    private fun elapsedMs(startNs: Long): Double =
        ((clockNanos() - startNs).coerceAtLeast(0L)) / 1_000_000.0

    /**
     * SoundPool 异步加载完成回调预注册竞态保护器：
     * 防止 Android SoundPool 在 load() 返回 sampleId 之前于后台解码线程抢先回调 OnLoadCompleteListener 导致回调丢失。
     */
    internal class EarlyCallbackRegistry {
        private val lock = Any()
        private val pendingCallbacks = HashMap<Int, (Int) -> Unit>()
        private val earlyCompletedIds = HashSet<Int>()

        fun onLoadComplete(sampleId: Int, status: Int) {
            if (status == 0) {
                val cb = synchronized(lock) {
                    val registered = pendingCallbacks.remove(sampleId)
                    if (registered == null) {
                        earlyCompletedIds.add(sampleId)
                    }
                    registered
                }
                cb?.invoke(sampleId)
            } else {
                synchronized(lock) {
                    pendingCallbacks.remove(sampleId)
                    earlyCompletedIds.remove(sampleId)
                }
            }
        }

        fun registerCallback(sampleId: Int, onReady: (Int) -> Unit) {
            if (sampleId <= 0) return
            val fireNow = synchronized(lock) {
                if (earlyCompletedIds.remove(sampleId)) {
                    true
                } else {
                    pendingCallbacks[sampleId] = onReady
                    false
                }
            }
            if (fireNow) {
                onReady(sampleId)
            }
        }

        fun clear() {
            synchronized(lock) {
                pendingCallbacks.clear()
                earlyCompletedIds.clear()
            }
        }
    }

    /** Android 真机 SoundPool 后端实现（常驻低延迟 SONIFICATION 通道，带预注册竞态锁保护）。 */
    private class AndroidSoundPoolBackend : SoundPoolBackend {
        private val callbackRegistry = EarlyCallbackRegistry()
        private val soundPool: SoundPool = SoundPool.Builder()
            .setMaxStreams(MAX_STREAMS)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .build()
            .apply {
                setOnLoadCompleteListener { _, sampleId, status ->
                    callbackRegistry.onLoadComplete(sampleId, status)
                    if (status != 0) {
                        runCatching { Log.w(TAG, "SoundPool load failed sampleId=$sampleId status=$status") }
                    }
                }
            }

        override fun loadFromFile(file: File, priority: Int, onReady: (soundId: Int) -> Unit): Int {
            val id = runCatching { soundPool.load(file.absolutePath, priority) }
                .onFailure { err ->
                    runCatching { Log.e(TAG, "SoundPool load error: ${LogSanitizer.sanitize(err.message)}") }
                }
                .getOrDefault(0)
            callbackRegistry.registerCallback(id, onReady)
            return id
        }

        override fun play(soundId: Int, leftVolume: Float, rightVolume: Float, priority: Int): Int =
            soundPool.play(soundId, leftVolume, rightVolume, priority, 0, 1.0f)

        override fun release() {
            callbackRegistry.clear()
            soundPool.release()
        }
    }

    companion object {
        private const val TAG = "xingrui-voice-alert"
        private const val CACHE_SUBDIR = "xingrui_alerts"
        private const val MAX_STREAMS = 4
        const val SAMPLE_RATE_HZ = 48_000
        const val WAV_HEADER_BYTES = 44
        const val INSTANT_LATENCY_BUDGET_MS = 30.0

        fun create(context: Context): VoiceAlertPlayer {
            val appCtx = context.applicationContext
            return VoiceAlertPlayer(
                cacheDir = appCtx.cacheDir,
                backend = AndroidSoundPoolBackend(),
                packagedRawProvider = { type ->
                    val resId = type.rawResId
                    if (resId == null) null
                    else runCatching { appCtx.resources.openRawResource(resId).use { it.readBytes() } }.getOrNull()
                },
            )
        }

        internal fun createForTest(
            cacheDir: File,
            backend: SoundPoolBackend,
            clockNanos: () -> Long = { System.nanoTime() },
        ): VoiceAlertPlayer = VoiceAlertPlayer(cacheDir, backend, { null }, clockNanos)

        internal fun writeFileAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile ?: throw IllegalArgumentException("Missing parent dir")
            if (!parent.exists()) parent.mkdirs()
            val tmp = File(parent, ".${target.name}.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            if (target.exists() && !target.delete()) {
                // Best effort replace on filesystems where renameTo does not overwrite.
            }
            check(tmp.renameTo(target)) { "Atomic rename failed for ${target.name}" }
        }
    }
}

/**
 * 纯内存 48kHz 16-bit WAV 声学合成器：
 * 融合苹果风温暖双音和弦（基频 + 二/三次泛音 + 指数包络防爆破音）与清晰共振峰语音提示段。
 */
object AlertWaveSynthesizer {
    private const val SAMPLE_RATE = VoiceAlertPlayer.SAMPLE_RATE_HZ
    private const val TWO_PI = 2.0 * PI

    fun synthesizeWav(type: VoiceAlertPlayer.AlertType): ByteArray {
        val pcmSamples = synthesizePcm16(type)
        return encodePcm16MonoWav(pcmSamples, SAMPLE_RATE)
    }

    fun synthesizePcm16(type: VoiceAlertPlayer.AlertType): ShortArray = when (type) {
        // 门窗未关：苹果风双音大三度和弦（C5+E5 -> G5）+ 柔和双音节共振峰语音提示段（共 520ms）
        VoiceAlertPlayer.AlertType.DOOR_OR_WINDOW_OPEN -> {
            val totalSamples = (SAMPLE_RATE * 0.52).toInt()
            val buf = DoubleArray(totalSamples)
            addAppleChordTone(buf, startSec = 0.00, durationSec = 0.14, f1 = 523.25, f2 = 659.25, amp = 0.48)
            addAppleChordTone(buf, startSec = 0.13, durationSec = 0.18, f1 = 659.25, f2 = 783.99, amp = 0.50)
            // 清晰双音节语音提示轮廓（模拟「门窗」两拍元音共振峰）
            addFormantVoiceSyllable(buf, startSec = 0.32, durationSec = 0.085, f0Start = 240.0, f0End = 215.0, amp = 0.36)
            addFormantVoiceSyllable(buf, startSec = 0.415, durationSec = 0.09, f0Start = 260.0, f0End = 225.0, amp = 0.38)
            normalizeToPcm16(buf, peakTarget = 0.85)
        }
        // 胎温过热：高辨识度紧急双拍和弦（A5+C#6 连击）+ 警示共振峰语音段（共 560ms）
        VoiceAlertPlayer.AlertType.TIRE_OVERHEAT -> {
            val totalSamples = (SAMPLE_RATE * 0.56).toInt()
            val buf = DoubleArray(totalSamples)
            addAppleChordTone(buf, startSec = 0.00, durationSec = 0.12, f1 = 880.0, f2 = 1108.73, amp = 0.55)
            addAppleChordTone(buf, startSec = 0.14, durationSec = 0.12, f1 = 880.0, f2 = 1108.73, amp = 0.58)
            addAppleChordTone(buf, startSec = 0.28, durationSec = 0.14, f1 = 987.77, f2 = 1318.51, amp = 0.55)
            addFormantVoiceSyllable(buf, startSec = 0.43, durationSec = 0.11, f0Start = 290.0, f0End = 240.0, amp = 0.40)
            normalizeToPcm16(buf, peakTarget = 0.90)
        }
        // 冷车低油温高转护车：柔和双音提醒 + 共振峰语音段（共 480ms）
        VoiceAlertPlayer.AlertType.COLD_OIL_PROTECT -> {
            val totalSamples = (SAMPLE_RATE * 0.48).toInt()
            val buf = DoubleArray(totalSamples)
            addAppleChordTone(buf, startSec = 0.00, durationSec = 0.15, f1 = 440.0, f2 = 554.37, amp = 0.45)
            addAppleChordTone(buf, startSec = 0.14, durationSec = 0.16, f1 = 554.37, f2 = 659.25, amp = 0.46)
            addFormantVoiceSyllable(buf, startSec = 0.31, durationSec = 0.14, f0Start = 235.0, f0End = 210.0, amp = 0.36)
            normalizeToPcm16(buf, peakTarget = 0.82)
        }
        // 雷达红区：超短促 110ms 高频双音警示滴音（极快起音，无拖尾）
        VoiceAlertPlayer.AlertType.RADAR_RED_ZONE -> {
            val totalSamples = (SAMPLE_RATE * 0.11).toInt()
            val buf = DoubleArray(totalSamples)
            addAppleChordTone(buf, startSec = 0.00, durationSec = 0.095, f1 = 1244.51, f2 = 1864.66, amp = 0.62)
            normalizeToPcm16(buf, peakTarget = 0.88)
        }
    }

    private fun addAppleChordTone(
        dst: DoubleArray,
        startSec: Double,
        durationSec: Double,
        f1: Double,
        f2: Double,
        amp: Double,
    ) {
        val startIdx = (startSec * SAMPLE_RATE).toInt().coerceIn(0, dst.size)
        val count = (durationSec * SAMPLE_RATE).toInt().coerceAtMost(dst.size - startIdx)
        if (count <= 0) return
        val attackSamples = (0.006 * SAMPLE_RATE).toInt().coerceAtLeast(1)
        val releaseSamples = (0.025 * SAMPLE_RATE).toInt().coerceAtLeast(1)

        for (i in 0 until count) {
            val t = i.toDouble() / SAMPLE_RATE
            val envAttack = if (i < attackSamples) i.toDouble() / attackSamples else 1.0
            val envDecay = exp(-4.5 * t / durationSec)
            val envRelease = if (i > count - releaseSamples) {
                (count - i).toDouble() / releaseSamples
            } else {
                1.0
            }
            val env = envAttack * envDecay * envRelease
            val tone1 = sin(TWO_PI * f1 * t) + 0.18 * sin(TWO_PI * (2.0 * f1) * t) + 0.06 * sin(TWO_PI * (3.0 * f1) * t)
            val tone2 = sin(TWO_PI * f2 * t) + 0.15 * sin(TWO_PI * (2.0 * f2) * t)
            dst[startIdx + i] += amp * env * (0.55 * tone1 + 0.45 * tone2)
        }
    }

    /** 轻量化共振峰语音提示段（基频轮廓 + F1 700Hz / F2 1450Hz / F3 2650Hz 温和调制）。 */
    private fun addFormantVoiceSyllable(
        dst: DoubleArray,
        startSec: Double,
        durationSec: Double,
        f0Start: Double,
        f0End: Double,
        amp: Double,
    ) {
        val startIdx = (startSec * SAMPLE_RATE).toInt().coerceIn(0, dst.size)
        val count = (durationSec * SAMPLE_RATE).toInt().coerceAtMost(dst.size - startIdx)
        if (count <= 0) return
        var phaseF0 = 0.0
        for (i in 0 until count) {
            val progress = i.toDouble() / count
            val f0 = f0Start + (f0End - f0Start) * progress
            phaseF0 += TWO_PI * f0 / SAMPLE_RATE
            val window = sin(PI * progress)
            val t = i.toDouble() / SAMPLE_RATE
            // 模拟带喉音基频调制的清晰女声元音共振峰簇
            val glottal = 0.5 + 0.5 * sin(phaseF0)
            val formants = 0.50 * sin(TWO_PI * 720.0 * t) +
                0.35 * sin(TWO_PI * 1480.0 * t) +
                0.15 * sin(TWO_PI * 2650.0 * t)
            dst[startIdx + i] += amp * window * glottal * formants
        }
    }

    private fun normalizeToPcm16(samples: DoubleArray, peakTarget: Double): ShortArray {
        var maxAbs = 0.0
        for (v in samples) {
            val a = kotlin.math.abs(v)
            if (a > maxAbs) maxAbs = a
        }
        val scale = if (maxAbs > 1e-6) (peakTarget * 32767.0) / maxAbs else 0.0
        return ShortArray(samples.size) { idx ->
            (samples[idx] * scale).roundToInt().coerceIn(-32767, 32767).toShort()
        }
    }

    fun encodePcm16MonoWav(samples: ShortArray, sampleRate: Int): ByteArray {
        val dataBytes = samples.size * 2
        val totalBytes = VoiceAlertPlayer.WAV_HEADER_BYTES + dataBytes
        val out = ByteArray(totalBytes)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF chunk descriptor
        bb.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        bb.putInt(36 + dataBytes)
        bb.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())

        // fmt sub-chunk (PCM = 1, Mono = 1, 16-bit)
        bb.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        bb.putInt(16)
        bb.putShort(1) // AudioFormat = PCM
        bb.putShort(1) // NumChannels = 1
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2) // ByteRate
        bb.putShort(2) // BlockAlign
        bb.putShort(16) // BitsPerSample

        // data sub-chunk
        bb.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        bb.putInt(dataBytes)
        for (s in samples) {
            bb.putShort(s)
        }
        return out
    }
}
