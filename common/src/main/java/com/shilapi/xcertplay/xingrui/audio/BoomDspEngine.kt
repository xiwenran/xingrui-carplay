package com.shilapi.xcertplay.xingrui.audio

import com.shilapi.xcertplay.media.AudioDspHook
import java.io.Closeable
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * FineTune 12 组 10 段参量 EQ 音效预设（单位 dB，与 xingrui_dsp.cpp 1:1 同构）。
 * 中心频点：32 / 64 / 125 / 250 / 500 / 1k / 2k / 4k / 8k / 16k Hz。
 */
enum class BoomPreset(
    val nativeId: Int,
    val displayName: String,
    private val presetGainsDb: FloatArray,
    val defaultGainLinear: Float,
    val defaultStereoWidth: Float,
    val defaultBassBoostDb: Float,
) {
    FLAT_BYPASS(
        nativeId = 0,
        displayName = "原车原声",
        presetGainsDb = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    LOUDNESS(
        nativeId = 1,
        displayName = "等响饱满",
        presetGainsDb = floatArrayOf(5f, 4f, 2f, 0f, -2f, -2f, 0f, 2f, 4f, 5f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    MOVIE(
        nativeId = 2,
        displayName = "影院环绕",
        presetGainsDb = floatArrayOf(4f, 4f, 3f, -1f, -1f, 1f, 3f, 3f, 2f, 1f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.22f,
        defaultBassBoostDb = 0.0f,
    ),
    LATE_NIGHT(
        nativeId = 3,
        displayName = "深夜柔音",
        presetGainsDb = floatArrayOf(-6f, -4f, -2f, 0f, 0f, 1f, 2f, 2f, 1f, 0f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    POP(
        nativeId = 4,
        displayName = "流行",
        presetGainsDb = floatArrayOf(3f, 3f, 2f, 0f, -1f, 1f, 2f, 3f, 3f, 4f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    BASS_BOOST(
        nativeId = 5,
        displayName = "重低音",
        presetGainsDb = floatArrayOf(6f, 6f, 5f, -1f, 0f, 0f, 0f, 0f, 0f, 0f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    ROCK(
        nativeId = 6,
        displayName = "摇滚",
        presetGainsDb = floatArrayOf(4f, 3f, 2f, 0f, -1f, 0f, 2f, 3f, 2f, 1f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    ELECTRONIC(
        nativeId = 7,
        displayName = "电子",
        presetGainsDb = floatArrayOf(7f, 6f, 4f, 0f, -2f, -2f, 1f, 3f, 4f, 3f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    RNB(
        nativeId = 8,
        displayName = "嘻哈 R&B",
        presetGainsDb = floatArrayOf(4f, 4f, 3f, 1f, -1f, 0f, 2f, 3f, 3f, 2f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    ACOUSTIC(
        nativeId = 9,
        displayName = "古典原声",
        presetGainsDb = floatArrayOf(0f, 1f, 2f, 2f, 1f, 0f, 1f, 2f, 2f, 1f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    VOCAL_CLARITY(
        nativeId = 10,
        displayName = "清澈人声",
        presetGainsDb = floatArrayOf(-4f, -2f, -1f, -3f, 0f, 2f, 4f, 4f, 1f, 0f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    PODCAST(
        nativeId = 11,
        displayName = "听书播客",
        presetGainsDb = floatArrayOf(-6f, -4f, -2f, -1f, 0f, 2f, 4f, 3f, 1f, 0f),
        defaultGainLinear = 1.0f,
        defaultStereoWidth = 1.0f,
        defaultBassBoostDb = 0.0f,
    ),
    ;

    fun bandGainDb(bandIndex: Int): Float = presetGainsDb[bandIndex]

    fun copyBandGainsDb(): FloatArray = presetGainsDb.copyOf()

    companion object {
        val XINGRUI_BOOM: BoomPreset = MOVIE
        val VOCAL_PODCAST: BoomPreset = VOCAL_CLARITY
        val DEEP_BASS: BoomPreset = BASS_BOOST
    }
}

data class BoomDspConfig(
    val enabled: Boolean = true,
    val preset: BoomPreset = BoomPreset.XINGRUI_BOOM,
    val gainLinear: Float = preset.defaultGainLinear,
    val stereoWidth: Float = preset.defaultStereoWidth,
    val bassBoostDb: Float = preset.defaultBassBoostDb,
    val customBandOffsetsDb: FloatArray = FloatArray(EQ_BAND_COUNT),
) {
    fun clamped(): BoomDspConfig {
        val offsets = FloatArray(EQ_BAND_COUNT) { idx ->
            val raw = if (idx < customBandOffsetsDb.size) customBandOffsetsDb[idx] else 0f
            val safe = if (raw.isFinite()) raw else 0f
            safe.coerceIn(MIN_CUSTOM_BAND_DB, MAX_CUSTOM_BAND_DB)
        }
        val safeGain = if (gainLinear.isFinite()) gainLinear else preset.defaultGainLinear
        val safeWidth = if (stereoWidth.isFinite()) stereoWidth else preset.defaultStereoWidth
        val safeBass = if (bassBoostDb.isFinite()) bassBoostDb else preset.defaultBassBoostDb
        return BoomDspConfig(
            enabled = enabled,
            preset = preset,
            gainLinear = safeGain.coerceIn(MIN_GAIN_LINEAR, MAX_GAIN_LINEAR),
            stereoWidth = safeWidth.coerceIn(MIN_STEREO_WIDTH, MAX_STEREO_WIDTH),
            bassBoostDb = safeBass.coerceIn(MIN_BASS_BOOST_DB, MAX_BASS_BOOST_DB),
            customBandOffsetsDb = offsets,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BoomDspConfig) return false
        return enabled == other.enabled &&
            preset == other.preset &&
            gainLinear == other.gainLinear &&
            stereoWidth == other.stereoWidth &&
            bassBoostDb == other.bassBoostDb &&
            customBandOffsetsDb.contentEquals(other.customBandOffsetsDb)
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + preset.hashCode()
        result = 31 * result + gainLinear.hashCode()
        result = 31 * result + stereoWidth.hashCode()
        result = 31 * result + bassBoostDb.hashCode()
        result = 31 * result + customBandOffsetsDb.contentHashCode()
        return result
    }

    companion object {
        const val EQ_BAND_COUNT = 10
        const val MIN_GAIN_LINEAR = 1.0f
        const val MAX_GAIN_LINEAR = 2.5f
        const val MIN_STEREO_WIDTH = 0.5f
        const val MAX_STEREO_WIDTH = 1.8f
        const val MIN_BASS_BOOST_DB = 0.0f
        const val MAX_BASS_BOOST_DB = 9.0f
        const val MIN_CUSTOM_BAND_DB = -12.0f
        const val MAX_CUSTOM_BAND_DB = 12.0f

        val EQ_CENTER_FREQUENCIES_HZ = floatArrayOf(
            32f, 64f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f,
        )

        fun forPreset(preset: BoomPreset, enabled: Boolean = true): BoomDspConfig = BoomDspConfig(
            enabled = enabled,
            preset = preset,
            gainLinear = preset.defaultGainLinear,
            stereoWidth = preset.defaultStereoWidth,
            bassBoostDb = preset.defaultBassBoostDb,
        )
    }
}

/**
 * JNI 桥接声明（类全名严格对齐 xingrui_dsp.cpp 中的 C 导出符号）。
 */
internal object BoomDspNative {
    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("xingrui_dsp")
            isLoaded = true
        } catch (err: Throwable) {
            isLoaded = false
            loadError = err.message ?: err::class.java.simpleName
        }
    }

    @JvmStatic
    external fun nativeCreate(sampleRate: Int): Long

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeConfigure(
        handle: Long,
        enabled: Boolean,
        presetId: Int,
        gainLinear: Float,
        stereoWidth: Float,
        bassBoostDb: Float,
    )

    @JvmStatic
    external fun nativeSetEqBandGain(handle: Long, bandIndex: Int, gainDb: Float)

    @JvmStatic
    external fun nativeResetState(handle: Long)

    @JvmStatic
    external fun nativeProcessPcm16(
        handle: Long,
        buffer: ByteArray,
        offset: Int,
        byteCount: Int,
    ): Int

    @JvmStatic
    external fun nativeIsNeonCompiled(): Boolean
}

/**
 * 原生 libxingrui_dsp.so 音效引擎包装器（含 1:1 等价纯 Kotlin 0-GC fallback 核）：
 * - 真机优先走 ARM64 NEON / x86_64 C++17 原生机器码核，音频热路径零 JVM GC 分配；
 * - 主机 JVM 单元测试无 .so 时无缝退化到数学等价的 KotlinBoomDspKernel；
 * - 构造后自动挂载到 AudioDspHook，在 AudioRenderer 写入 AudioTrack 前原地处理立体声 PCM。
 */
class BoomDspEngine(
    initialSampleRate: Int = DEFAULT_SAMPLE_RATE,
    initialConfig: BoomDspConfig = BoomDspConfig(),
    autoAttachHook: Boolean = true,
    private val forceKotlinFallback: Boolean = false,
) : Closeable {
    private val lock = Any()

    @Volatile
    private var closed = false

    @Volatile
    private var activeSampleRate: Int = sanitizeSampleRate(initialSampleRate)

    @Volatile
    private var config: BoomDspConfig = initialConfig.clamped()

    /**
     * 按 (audioType, sampleRate) 隔离的多流 DSP 槽位：
     * - 避免媒体流(48kHz)与导航提示流(24k/44.1kHz)并发共享同一组 Biquad 状态导致串音与采样率反复销毁；
     * - 每个槽位用独立 slotLock 保护 nativeHandle 生命周期与 Kotlin fallback 系数，100% 根除 Native UAF。
     */
    private inner class StreamDspSlot(val sampleRate: Int, initialCfg: BoomDspConfig) {
        val slotLock = Any()
        var nativeHandle: Long = if (!forceKotlinFallback && BoomDspNative.isLoaded) {
            createAndConfigureNative(sampleRate, initialCfg)
        } else {
            0L
        }
        val kotlinKernel = KotlinBoomDspKernel(sampleRate).apply { applyConfig(initialCfg) }
        var destroyed = false

        fun process(buffer: ByteArray, offset: Int, byteCount: Int): Int = synchronized(slotLock) {
            if (destroyed) return 0
            val handle = nativeHandle
            return if (!forceKotlinFallback && handle != 0L) {
                BoomDspNative.nativeProcessPcm16(handle, buffer, offset, byteCount)
            } else {
                kotlinKernel.processPcm16Stereo(buffer, offset, byteCount)
            }
        }

        fun applyConfig(cfg: BoomDspConfig) = synchronized(slotLock) {
            if (destroyed) return
            kotlinKernel.applyConfig(cfg)
            val handle = nativeHandle
            if (handle != 0L) {
                BoomDspNative.nativeConfigure(
                    handle,
                    cfg.enabled,
                    cfg.preset.nativeId,
                    cfg.gainLinear,
                    cfg.stereoWidth,
                    cfg.bassBoostDb,
                )
                for (i in 0 until BoomDspConfig.EQ_BAND_COUNT) {
                    BoomDspNative.nativeSetEqBandGain(handle, i, cfg.customBandOffsetsDb[i])
                }
            }
        }

        fun resetState() = synchronized(slotLock) {
            if (destroyed) return
            kotlinKernel.resetState()
            val handle = nativeHandle
            if (handle != 0L) {
                BoomDspNative.nativeResetState(handle)
            }
        }

        fun destroy() = synchronized(slotLock) {
            if (destroyed) return
            destroyed = true
            val handle = nativeHandle
            nativeHandle = 0L
            if (handle != 0L) {
                BoomDspNative.nativeDestroy(handle)
            }
        }
    }

    private val streamSlots = LinkedHashMap<String, StreamDspSlot>(4)

    private val hookProcessor = AudioDspHook.Processor { data, offset, byteCount, sampleRate, channels, audioType ->
        if (closed) return@Processor
        if (!shouldProcessStream(audioType, channels)) return@Processor
        processPcm16StereoInPlace(data, offset, byteCount, sampleRate, audioType)
    }

    val isUsingNative: Boolean
        get() = !forceKotlinFallback && BoomDspNative.isLoaded && !closed

    val isNeonAccelerated: Boolean
        get() = isUsingNative && runCatching { BoomDspNative.nativeIsNeonCompiled() }.getOrDefault(false)

    val currentConfig: BoomDspConfig
        get() = config

    val sampleRate: Int
        get() = activeSampleRate

    init {
        synchronized(lock) {
            getOrCreateSlotLocked("default", activeSampleRate)
        }
        if (autoAttachHook) {
            attachToAudioHook()
        }
    }

    private fun getOrCreateSlotLocked(streamType: String, normalizedRate: Int): StreamDspSlot? {
        if (closed) return null
        val key = "${streamType.lowercase(Locale.US)}@$normalizedRate"
        streamSlots[key]?.let { return it }
        if (streamSlots.size >= MAX_CONCURRENT_STREAM_SLOTS) {
            val eldestKey = streamSlots.keys.firstOrNull()
            if (eldestKey != null) {
                streamSlots.remove(eldestKey)?.destroy()
            }
        }
        return StreamDspSlot(normalizedRate, config).also { streamSlots[key] = it }
    }

    fun attachToAudioHook() {
        if (!closed) {
            AudioDspHook.register(hookProcessor)
        }
    }

    fun detachFromAudioHook() {
        AudioDspHook.unregister(hookProcessor)
    }

    fun updateConfig(newConfig: BoomDspConfig) {
        val clamped = newConfig.clamped()
        val slotsSnapshot: List<StreamDspSlot>
        synchronized(lock) {
            if (closed) return
            config = clamped
            slotsSnapshot = streamSlots.values.toList()
        }
        slotsSnapshot.forEach { it.applyConfig(clamped) }
    }

    fun selectPreset(preset: BoomPreset, enabled: Boolean = config.enabled) {
        updateConfig(BoomDspConfig.forPreset(preset, enabled = enabled))
    }

    fun setCustomBandOffset(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in 0 until BoomDspConfig.EQ_BAND_COUNT) return
        val safeDb = if (gainDb.isFinite()) gainDb else 0f
        val clampedDb = safeDb.coerceIn(BoomDspConfig.MIN_CUSTOM_BAND_DB, BoomDspConfig.MAX_CUSTOM_BAND_DB)
        val updatedCfg: BoomDspConfig
        val slotsSnapshot: List<StreamDspSlot>
        synchronized(lock) {
            if (closed) return
            val nextOffsets = config.customBandOffsetsDb.copyOf()
            nextOffsets[bandIndex] = clampedDb
            config = config.copy(customBandOffsetsDb = nextOffsets)
            updatedCfg = config
            slotsSnapshot = streamSlots.values.toList()
        }
        slotsSnapshot.forEach { it.applyConfig(updatedCfg) }
    }

    fun resetFilterState() {
        val slotsSnapshot = synchronized(lock) {
            if (closed) return
            streamSlots.values.toList()
        }
        slotsSnapshot.forEach { it.resetState() }
    }

    /**
     * 原地零分配处理 16-bit 小端立体声 PCM（4 bytes/frame）。
     * @return 处理的立体声帧数。
     */
    fun processPcm16StereoInPlace(
        buffer: ByteArray,
        offset: Int = 0,
        byteCount: Int = buffer.size - offset,
        sampleRate: Int = activeSampleRate,
        streamType: String = "default",
    ): Int {
        if (closed || byteCount < 4 || offset < 0 || offset > buffer.size || byteCount > buffer.size - offset) {
            return 0
        }
        val normalizedRate = sanitizeSampleRate(sampleRate)
        val slot = synchronized(lock) {
            if (closed) return 0
            activeSampleRate = normalizedRate
            getOrCreateSlotLocked(streamType, normalizedRate)
        } ?: return 0
        return slot.process(buffer, offset, byteCount)
    }

    private fun createAndConfigureNative(sampleRate: Int, cfg: BoomDspConfig): Long {
        val handle = BoomDspNative.nativeCreate(sampleRate)
        if (handle != 0L) {
            BoomDspNative.nativeConfigure(
                handle,
                cfg.enabled,
                cfg.preset.nativeId,
                cfg.gainLinear,
                cfg.stereoWidth,
                cfg.bassBoostDb,
            )
            for (i in 0 until BoomDspConfig.EQ_BAND_COUNT) {
                BoomDspNative.nativeSetEqBandGain(handle, i, cfg.customBandOffsetsDb[i])
            }
        }
        return handle
    }

    override fun close() {
        detachFromAudioHook()
        val toDestroy: List<StreamDspSlot>
        synchronized(lock) {
            if (closed) return
            closed = true
            toDestroy = streamSlots.values.toList()
            streamSlots.clear()
        }
        toDestroy.forEach { it.destroy() }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000
        private const val MIN_SAMPLE_RATE = 8_000
        private const val MAX_SAMPLE_RATE = 192_000
        private const val MAX_CONCURRENT_STREAM_SLOTS = 4

        /** 通话与语音识别流保持原声直通，仅对媒体/导航/通用立体声施加 Boom DSP。 */
        fun shouldProcessStream(audioType: String, channels: Int): Boolean {
            if (channels < 2) return false
            val norm = audioType.lowercase(Locale.US)
            return norm != "telephony" && norm != "speechrecognition"
        }

        private fun sanitizeSampleRate(sr: Int): Int = when {
            sr < MIN_SAMPLE_RATE -> DEFAULT_SAMPLE_RATE
            sr > MAX_SAMPLE_RATE -> MAX_SAMPLE_RATE
            else -> sr
        }
    }
}

/**
 * 与 xingrui_dsp.cpp 数学公式完全对齐的纯 Kotlin 0-GC DSP 核，
 * 供主机 JVM 单测验证及非支持 ABI 无损回退。
 */
internal class KotlinBoomDspKernel(
    private val sampleRate: Int,
) {
    private enum class FilterKind { PEAKING, LOW_SHELF, HIGH_SHELF }

    private class BiquadCoeffs {
        var b0 = 1f
        var b1 = 0f
        var b2 = 0f
        var a1 = 0f
        var a2 = 0f
        var active = false
    }

    private class BiquadState {
        var z1 = 0f
        var z2 = 0f

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun process(x: Float, c: BiquadCoeffs): Float {
            val y = c.b0 * x + z1
            z1 = flushDenormal(c.b1 * x - c.a1 * y + z2)
            z2 = flushDenormal(c.b2 * x - c.a2 * y)
            return y
        }
    }

    private val subBassFilter = designSubBassBandpass(sampleRate.toFloat())
    private val subBassStateL = BiquadState()
    private val subBassStateR = BiquadState()
    private var subBassEnvelope = 0f
    private val envAttack = (1.0 - exp(-1.0 / (sampleRate * 0.008))).toFloat()
    private val envRelease = (1.0 - exp(-1.0 / (sampleRate * 0.120))).toFloat()

    private val eqCoeffs = Array(BoomDspConfig.EQ_BAND_COUNT) { BiquadCoeffs() }
    private val eqStateL = Array(BoomDspConfig.EQ_BAND_COUNT) { BiquadState() }
    private val eqStateR = Array(BoomDspConfig.EQ_BAND_COUNT) { BiquadState() }

    @Volatile private var gainLinear = 1.0f
    @Volatile private var stereoWidth = 1.0f
    @Volatile private var bassBoostLinearMax = 0.0f
    @Volatile private var hasActiveEq = false
    @Volatile private var isPureBypass = true

    fun applyConfig(cfg: BoomDspConfig) {
        val sr = sampleRate.toFloat()
        gainLinear = cfg.gainLinear
        stereoWidth = cfg.stereoWidth
        bassBoostLinearMax = if (cfg.bassBoostDb > 0.01f) {
            (10.0.pow(cfg.bassBoostDb / 20.0) - 1.0).toFloat()
        } else {
            0.0f
        }

        var anyEq = false
        for (i in 0 until BoomDspConfig.EQ_BAND_COUNT) {
            val totalDb = (cfg.preset.bandGainDb(i) + cfg.customBandOffsetsDb[i]).coerceIn(-15f, 15f)
            val kind = when (i) {
                0 -> FilterKind.LOW_SHELF
                BoomDspConfig.EQ_BAND_COUNT - 1 -> FilterKind.HIGH_SHELF
                else -> FilterKind.PEAKING
            }
            val q = if (kind == FilterKind.PEAKING) 1.414f else 1.0f
            designBiquadInto(
                target = eqCoeffs[i],
                kind = kind,
                sampleRate = sr,
                freqHz = BoomDspConfig.EQ_CENTER_FREQUENCIES_HZ[i],
                qOrSlope = q,
                gainDb = totalDb,
            )
            if (eqCoeffs[i].active) anyEq = true
        }
        hasActiveEq = anyEq

        val neutralGain = abs(gainLinear - 1.0f) < 1.0e-4f
        val neutralWidth = abs(stereoWidth - 1.0f) < 1.0e-4f
        val neutralBass = bassBoostLinearMax <= 0.001f
        isPureBypass = !cfg.enabled || (!anyEq && neutralGain && neutralWidth && neutralBass)
    }

    fun resetState() {
        subBassStateL.reset()
        subBassStateR.reset()
        subBassEnvelope = 0f
        for (i in 0 until BoomDspConfig.EQ_BAND_COUNT) {
            eqStateL[i].reset()
            eqStateR[i].reset()
        }
    }

    fun processPcm16Stereo(bytes: ByteArray, offset: Int, byteCount: Int): Int {
        val totalFrames = byteCount / 4
        if (totalFrames <= 0 || isPureBypass) return totalFrames

        val bassMax = bassBoostLinearMax
        val eqActive = hasActiveEq
        val width = stereoWidth
        val gain = gainLinear

        var pos = offset
        repeat(totalFrames) {
            val rawL = ((bytes[pos].toInt() and 0xFF) or (bytes[pos + 1].toInt() shl 8)).toShort().toInt()
            val rawR = ((bytes[pos + 2].toInt() and 0xFF) or (bytes[pos + 3].toInt() shl 8)).toShort().toInt()
            var l = rawL * INV_S16_SCALE
            var r = rawR * INV_S16_SCALE

            // Stage 1: 65Hz dynamic sub-bass enhancement
            if (bassMax > 0.001f) {
                val subL = subBassStateL.process(l, subBassFilter)
                val subR = subBassStateR.process(r, subBassFilter)
                val energy = 0.5f * (abs(subL) + abs(subR))
                val coeff = if (energy > subBassEnvelope) envAttack else envRelease
                subBassEnvelope = flushDenormal(subBassEnvelope + coeff * (energy - subBassEnvelope))
                val dynScale = 1.0f / (1.0f + 2.5f * subBassEnvelope)
                val boost = bassMax * dynScale
                l += subL * boost
                r += subR * boost
            }

            // Stage 2: 10-band Biquad EQ
            if (eqActive) {
                for (band in 0 until BoomDspConfig.EQ_BAND_COUNT) {
                    val c = eqCoeffs[band]
                    if (!c.active) continue
                    l = eqStateL[band].process(l, c)
                    r = eqStateR[band].process(r, c)
                }
            }

            // Stage 3: Mid/Side 3D stereo widening
            val mid = 0.5f * (l + r)
            val side = 0.5f * (l - r) * width

            // Stage 4: Loudness gain + smooth soft-clipping limiter
            val outL = softClip((mid + side) * gain)
            val outR = softClip((mid - side) * gain)

            val s16L = (outL * S16_MAX_FLOAT).coerceIn(-S16_MAX_FLOAT, S16_MAX_FLOAT).roundToInt()
            val s16R = (outR * S16_MAX_FLOAT).coerceIn(-S16_MAX_FLOAT, S16_MAX_FLOAT).roundToInt()

            bytes[pos] = (s16L and 0xFF).toByte()
            bytes[pos + 1] = ((s16L ushr 8) and 0xFF).toByte()
            bytes[pos + 2] = (s16R and 0xFF).toByte()
            bytes[pos + 3] = ((s16R ushr 8) and 0xFF).toByte()
            pos += 4
        }
        return totalFrames
    }

    companion object {
        private const val INV_S16_SCALE = 1.0f / 32768.0f
        private const val S16_MAX_FLOAT = 32767.0f
        private const val LIMITER_THRESHOLD = 0.85f
        private const val LIMITER_HEADROOM = 1.0f - LIMITER_THRESHOLD
        private const val INV_LIMITER_HEADROOM = 1.0f / LIMITER_HEADROOM
        private const val DENORMAL_THRESHOLD = 1.0e-20f

        internal fun flushDenormal(v: Float): Float = if (abs(v) < DENORMAL_THRESHOLD) 0f else v

        internal fun softTanh(u: Float): Float {
            if (u >= 3.0f) return 1.0f
            if (u <= -3.0f) return -1.0f
            val u2 = u * u
            return (u * (27.0f + u2)) / (27.0f + 9.0f * u2)
        }

        internal fun softClip(x: Float): Float {
            val ax = abs(x)
            if (ax <= LIMITER_THRESHOLD) return x
            val excess = (ax - LIMITER_THRESHOLD) * INV_LIMITER_HEADROOM
            val compressed = LIMITER_THRESHOLD + LIMITER_HEADROOM * softTanh(excess)
            return if (x >= 0f) compressed else -compressed
        }

        private fun designSubBassBandpass(sampleRate: Float): BiquadCoeffs {
            val fc = 65.0f.coerceIn(20.0f, sampleRate * 0.45f)
            val q = 0.707f
            val w0 = (2.0 * PI * fc / sampleRate).toFloat()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / (2.0f * q)
            val invA0 = 1.0f / (1.0f + alpha)
            return BiquadCoeffs().apply {
                b0 = alpha * invA0
                b1 = 0f
                b2 = -alpha * invA0
                a1 = (-2.0f * cosW0) * invA0
                a2 = (1.0f - alpha) * invA0
                active = true
            }
        }

        private fun designBiquadInto(
            target: BiquadCoeffs,
            kind: FilterKind,
            sampleRate: Float,
            freqHz: Float,
            qOrSlope: Float,
            gainDb: Float,
        ) {
            if (abs(gainDb) < 0.01f || sampleRate <= 0f) {
                target.b0 = 1f
                target.b1 = 0f
                target.b2 = 0f
                target.a1 = 0f
                target.a2 = 0f
                target.active = false
                return
            }
            val fc = freqHz.coerceIn(10f, sampleRate * 0.49f)
            val w0 = (2.0 * PI * fc / sampleRate).toFloat()
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val a = 10.0.pow(gainDb / 40.0).toFloat()

            val b0: Float
            val b1: Float
            val b2: Float
            val a0: Float
            val a1: Float
            val a2: Float

            when (kind) {
                FilterKind.PEAKING -> {
                    val alpha = sinW0 / (2.0f * qOrSlope)
                    b0 = 1.0f + alpha * a
                    b1 = -2.0f * cosW0
                    b2 = 1.0f - alpha * a
                    a0 = 1.0f + alpha / a
                    a1 = -2.0f * cosW0
                    a2 = 1.0f - alpha / a
                }
                FilterKind.LOW_SHELF -> {
                    val sqrtA = sqrt(a)
                    val alpha = sinW0 * 0.5f * sqrt((a + 1.0f / a) * (1.0f / qOrSlope - 1.0f) + 2.0f)
                    val twoSqrtAAlpha = 2.0f * sqrtA * alpha
                    b0 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha)
                    b1 = 2.0f * a * ((a - 1.0f) - (a + 1.0f) * cosW0)
                    b2 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha
                    a1 = -2.0f * ((a - 1.0f) + (a + 1.0f) * cosW0)
                    a2 = (a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha
                }
                FilterKind.HIGH_SHELF -> {
                    val sqrtA = sqrt(a)
                    val alpha = sinW0 * 0.5f * sqrt((a + 1.0f / a) * (1.0f / qOrSlope - 1.0f) + 2.0f)
                    val twoSqrtAAlpha = 2.0f * sqrtA * alpha
                    b0 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha)
                    b1 = -2.0f * a * ((a - 1.0f) + (a + 1.0f) * cosW0)
                    b2 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha
                    a1 = 2.0f * ((a - 1.0f) - (a + 1.0f) * cosW0)
                    a2 = (a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha
                }
            }

            val invA0 = 1.0f / a0
            target.b0 = b0 * invA0
            target.b1 = b1 * invA0
            target.b2 = b2 * invA0
            target.a1 = a1 * invA0
            target.a2 = a2 * invA0
            target.active = true
        }
    }
}
