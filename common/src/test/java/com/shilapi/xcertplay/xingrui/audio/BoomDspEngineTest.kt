package com.shilapi.xcertplay.xingrui.audio

import com.shilapi.xcertplay.media.AudioDspHook
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class BoomDspEngineTest {
    @After
    fun tearDown() {
        AudioDspHook.register(null)
    }

    @Test
    fun autoAttachesAndDetachesAudioDspHookAndBypassesTelephonyStreams() {
        val engine = BoomDspEngine(
            initialSampleRate = 48_000,
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.FLAT_BYPASS,
                gainLinear = 2.0f,
                stereoWidth = 1.0f,
                bassBoostDb = 0.0f,
            ),
            autoAttachHook = true,
            forceKotlinFallback = true,
        )
        assertNotNull(AudioDspHook.current())

        // 1. 媒体立体声流走 AudioDspHook 原地处理并放大 2.0x
        val mediaPcm = generateStereoSinePcm16(
            frames = 1024,
            freqHz = 1000.0,
            ampL = 0.20,
            ampR = 0.20,
        )
        val originalMediaRms = channelRms(mediaPcm, left = true)
        AudioDspHook.processInPlace(mediaPcm, 0, mediaPcm.size, 48_000, 2, "media")
        val boostedMediaRms = channelRms(mediaPcm, left = true)
        assertEquals(2.0, boostedMediaRms / originalMediaRms, 0.03)

        // 2. 通话流 telephony 保持原声直通，不做 Boom 增益
        val phonePcm = generateStereoSinePcm16(
            frames = 512,
            freqHz = 1000.0,
            ampL = 0.20,
            ampR = 0.20,
        )
        val phoneCopy = phonePcm.copyOf()
        AudioDspHook.processInPlace(phonePcm, 0, phonePcm.size, 48_000, 2, "telephony")
        assertArrayEquals(phoneCopy, phonePcm)

        // 3. close() 自动摘除 AudioDspHook
        engine.close()
        assertNull(AudioDspHook.current())
    }

    @Test
    fun flatBypassAndDisabledAreBitExactPassThrough() {
        BoomDspEngine(
            initialConfig = BoomDspConfig.forPreset(BoomPreset.FLAT_BYPASS, enabled = true),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            val pcm = generateStereoSinePcm16(frames = 512, freqHz = 440.0, ampL = 0.45, ampR = 0.25)
            val before = pcm.copyOf()
            val processed = engine.processPcm16StereoInPlace(pcm)
            assertEquals(512, processed)
            assertArrayEquals(before, pcm)

            engine.updateConfig(BoomDspConfig.forPreset(BoomPreset.XINGRUI_BOOM, enabled = false))
            engine.processPcm16StereoInPlace(pcm)
            assertArrayEquals(before, pcm)
        }
    }

    @Test
    fun loudnessGainClampsAndSoftClipperPreventsOverflowUnderExtremeDrive() {
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.DEEP_BASS,
                gainLinear = 9.9f, // 超出上限应钳位到 2.5x
                stereoWidth = 3.0f, // 超出上限应钳位到 1.8x
                bassBoostDb = 20.0f, // 超出上限应钳位到 9.0dB
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            assertEquals(BoomDspConfig.MAX_GAIN_LINEAR, engine.currentConfig.gainLinear, 1e-5f)
            assertEquals(BoomDspConfig.MAX_STEREO_WIDTH, engine.currentConfig.stereoWidth, 1e-5f)
            assertEquals(BoomDspConfig.MAX_BASS_BOOST_DB, engine.currentConfig.bassBoostDb, 1e-5f)

            // 满幅输入叠加 2.5x 增益 + DEEP_BASS，软削波限幅器必须平滑压制在 [-32767, 32767] 内无溢出翻转
            val hotPcm = generateStereoSinePcm16(frames = 4096, freqHz = 65.0, ampL = 0.98, ampR = 0.98)
            engine.processPcm16StereoInPlace(hotPcm)

            var maxPeak = 0
            for (i in 0 until hotPcm.size step 2) {
                val sample = readS16LE(hotPcm, i)
                assertTrue("Sample must not wrap or exceed +-32767, got $sample", sample in -32767..32767)
                if (abs(sample) > maxPeak) maxPeak = abs(sample)
            }
            assertTrue("Expected soft-clipped strong peak > 27000, got $maxPeak", maxPeak > 27_000)

            // 验证软削波数学函数在阈值内严格线性、在阈值外严格单调且小于 1.0
            assertEquals(0.50f, KotlinBoomDspKernel.softClip(0.50f), 1e-6f)
            assertEquals(-0.85f, KotlinBoomDspKernel.softClip(-0.85f), 1e-6f)
            val c1 = KotlinBoomDspKernel.softClip(1.2f)
            val c2 = KotlinBoomDspKernel.softClip(2.5f)
            val c3 = KotlinBoomDspKernel.softClip(8.0f)
            assertTrue(c1 in 0.85f..1.0f)
            assertTrue(c2 > c1 && c2 <= 1.0f)
            assertTrue(c3 >= c2 && c3 <= 1.0f)
            assertEquals(-c2, KotlinBoomDspKernel.softClip(-2.5f), 1e-6f)
        }
    }

    @Test
    fun midSideStereoWideningExpandsSideChannelWhilePreservingMonoCenter() {
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.FLAT_BYPASS,
                gainLinear = 1.0f,
                stereoWidth = 1.6f,
                bassBoostDb = 0.0f,
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            // 1. 纯单声道居中信号 L == R，展宽后左右声道仍严格居中且幅度不变
            val mono = generateStereoSinePcm16(frames = 512, freqHz = 1000.0, ampL = 0.30, ampR = 0.30)
            val monoBefore = mono.copyOf()
            engine.processPcm16StereoInPlace(mono)
            assertArrayEquals(monoBefore, mono)

            // 2. 反相立体声侧信号 L = +x, R = -x，展宽 1.6x 后幅度精确放大 1.6 倍
            val sideOnly = generateStereoSinePcm16(frames = 1024, freqHz = 1000.0, ampL = 0.20, ampR = -0.20)
            val sideBeforeRms = channelRms(sideOnly, left = true)
            engine.processPcm16StereoInPlace(sideOnly)
            val sideAfterRms = channelRms(sideOnly, left = true)
            assertEquals(1.6, sideAfterRms / sideBeforeRms, 0.02)
        }
    }

    @Test
    fun dynamic65HzSubBassBoostsLowEndWithoutAffectingHighFrequency() {
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.FLAT_BYPASS,
                gainLinear = 1.0f,
                stereoWidth = 1.0f,
                bassBoostDb = 6.0f,
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            // 65Hz 正弦波经过动态低音补偿应明显提升（避开瞬态取后半段稳态 RMS）
            val low65 = generateStereoSinePcm16(frames = 8192, freqHz = 65.0, ampL = 0.12, ampR = 0.12)
            val lowBefore = channelRms(low65, left = true, startFrame = 4096)
            engine.processPcm16StereoInPlace(low65)
            val lowAfter = channelRms(low65, left = true, startFrame = 4096)
            assertTrue("Expected 65Hz gain > 1.35x, got ${lowAfter / lowBefore}", lowAfter / lowBefore > 1.35)

            // 4kHz 高频不受 65Hz 动态低音下潜影响
            engine.resetFilterState()
            val high4k = generateStereoSinePcm16(frames = 4096, freqHz = 4000.0, ampL = 0.15, ampR = 0.15)
            val highBefore = channelRms(high4k, left = true, startFrame = 1024)
            engine.processPcm16StereoInPlace(high4k)
            val highAfter = channelRms(high4k, left = true, startFrame = 1024)
            assertEquals(1.0, highAfter / highBefore, 0.03)
        }
    }

    @Test
    fun tenBandBiquadPresetsShapeFrequencyResponseAndSupportCustomBandOffsets() {
        // 1. VOCAL_PODCAST: 削减 64Hz (-2dB)，提升 2kHz (+3.5dB)
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.VOCAL_PODCAST,
                gainLinear = 1.0f,
                stereoWidth = 1.0f,
                bassBoostDb = 0.0f,
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            val low = generateStereoSinePcm16(frames = 8192, freqHz = 64.0, ampL = 0.20, ampR = 0.20)
            val lowBefore = channelRms(low, left = true, startFrame = 4096)
            engine.processPcm16StereoInPlace(low)
            val lowAfter = channelRms(low, left = true, startFrame = 4096)
            assertTrue("VOCAL_PODCAST should attenuate 64Hz, ratio=${lowAfter / lowBefore}", lowAfter / lowBefore < 0.90)

            engine.resetFilterState()
            val vocal = generateStereoSinePcm16(frames = 4096, freqHz = 2000.0, ampL = 0.15, ampR = 0.15)
            val vocalBefore = channelRms(vocal, left = true, startFrame = 1024)
            engine.processPcm16StereoInPlace(vocal)
            val vocalAfter = channelRms(vocal, left = true, startFrame = 1024)
            assertTrue("VOCAL_PODCAST should boost 2kHz, ratio=${vocalAfter / vocalBefore}", vocalAfter / vocalBefore > 1.35)
        }

        // 2. XINGRUI_BOOM + 单段自定义 1kHz 增益 (+6dB)
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.FLAT_BYPASS,
                gainLinear = 1.0f,
                stereoWidth = 1.0f,
                bassBoostDb = 0.0f,
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            engine.setCustomBandOffset(bandIndex = 5, gainDb = 6.0f) // 1000Hz +6dB (~2.0x)
            val mid1k = generateStereoSinePcm16(frames = 4096, freqHz = 1000.0, ampL = 0.15, ampR = 0.15)
            val before = channelRms(mid1k, left = true, startFrame = 1024)
            engine.processPcm16StereoInPlace(mid1k)
            val after = channelRms(mid1k, left = true, startFrame = 1024)
            assertEquals(2.0, after / before, 0.10)
        }
    }

    @Test
    fun processesSubSliceInPlaceWithoutCorruptingSurroundingSentinelBytes() {
        BoomDspEngine(
            initialConfig = BoomDspConfig(
                enabled = true,
                preset = BoomPreset.FLAT_BYPASS,
                gainLinear = 1.5f,
                stereoWidth = 1.0f,
                bassBoostDb = 0.0f,
            ),
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            val payload = generateStereoSinePcm16(frames = 64, freqHz = 1000.0, ampL = 0.25, ampR = 0.25)
            val offset = 13 // 故意用非对齐奇数 offset 验证安全边界
            val padded = ByteArray(offset + payload.size + 11) { 0x5A.toByte() }
            System.arraycopy(payload, 0, padded, offset, payload.size)

            val frames = engine.processPcm16StereoInPlace(padded, offset = offset, byteCount = payload.size)
            assertEquals(64, frames)
            for (i in 0 until offset) {
                assertEquals("Prefix sentinel modified at $i", 0x5A.toByte(), padded[i])
            }
            for (i in offset + payload.size until padded.size) {
                assertEquals("Suffix sentinel modified at $i", 0x5A.toByte(), padded[i])
            }
            assertFalse(padded.copyOfRange(offset, offset + payload.size).contentEquals(payload))
        }
    }

    private fun generateStereoSinePcm16(
        frames: Int,
        freqHz: Double,
        ampL: Double,
        ampR: Double,
        sampleRate: Int = 48_000,
    ): ByteArray {
        val out = ByteArray(frames * 4)
        for (i in 0 until frames) {
            val phase = 2.0 * PI * freqHz * i / sampleRate
            val sL = (sin(phase) * ampL * 32767.0).roundToInt().coerceIn(-32767, 32767)
            val sR = (sin(phase) * ampR * 32767.0).roundToInt().coerceIn(-32767, 32767)
            val p = i * 4
            out[p] = (sL and 0xFF).toByte()
            out[p + 1] = ((sL ushr 8) and 0xFF).toByte()
            out[p + 2] = (sR and 0xFF).toByte()
            out[p + 3] = ((sR ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun readS16LE(bytes: ByteArray, byteIndex: Int): Int =
        ((bytes[byteIndex].toInt() and 0xFF) or (bytes[byteIndex + 1].toInt() shl 8)).toShort().toInt()

    private fun channelRms(bytes: ByteArray, left: Boolean, startFrame: Int = 0): Double {
        val totalFrames = bytes.size / 4
        var sumSq = 0.0
        var count = 0
        for (f in startFrame until totalFrames) {
            val pos = f * 4 + if (left) 0 else 2
            val s = readS16LE(bytes, pos) / 32768.0
            sumSq += s * s
            count++
        }
        return if (count == 0) 0.0 else sqrt(sumSq / count)
    }

    @Test
    fun multiStreamConcurrentProcessingAndNanConfigRemainSafe() {
        val nanConfig = BoomDspConfig(
            enabled = true,
            preset = BoomPreset.XINGRUI_BOOM,
            gainLinear = Float.NaN,
            stereoWidth = Float.POSITIVE_INFINITY,
            bassBoostDb = Float.NaN,
            customBandOffsetsDb = FloatArray(BoomDspConfig.EQ_BAND_COUNT) { Float.NaN },
        ).clamped()

        assertTrue(nanConfig.gainLinear.isFinite())
        assertTrue(nanConfig.stereoWidth.isFinite())
        assertTrue(nanConfig.bassBoostDb.isFinite())
        assertTrue(nanConfig.customBandOffsetsDb.all { it.isFinite() })

        BoomDspEngine(
            initialSampleRate = 48_000,
            initialConfig = nanConfig,
            autoAttachHook = false,
            forceKotlinFallback = true,
        ).use { engine ->
            val mediaBuf = generateStereoSinePcm16(256, 440.0, 0.3, 0.3, 48_000)
            val navBuf = generateStereoSinePcm16(256, 880.0, 0.3, 0.3, 24_000)

            val f1 = engine.processPcm16StereoInPlace(mediaBuf, sampleRate = 48_000, streamType = "media")
            val f2 = engine.processPcm16StereoInPlace(navBuf, sampleRate = 24_000, streamType = "navigation")
            assertEquals(256, f1)
            assertEquals(256, f2)
            assertTrue(channelRms(mediaBuf, left = true) > 0.05)
            assertTrue(channelRms(navBuf, left = true) > 0.05)
        }
    }

    @Test
    fun fineTuneTwelvePresetsAndLegacyAliasesMatchExactSpecification() {
        assertEquals(12, BoomPreset.entries.size)
        assertEquals((0..11).toList(), BoomPreset.entries.map { it.nativeId })

        assertEquals(BoomPreset.MOVIE, BoomPreset.XINGRUI_BOOM)
        assertEquals(BoomPreset.VOCAL_CLARITY, BoomPreset.VOCAL_PODCAST)
        assertEquals(BoomPreset.BASS_BOOST, BoomPreset.DEEP_BASS)
        assertEquals(1.22f, BoomPreset.MOVIE.defaultStereoWidth, 1e-5f)

        val expected = mapOf(
            BoomPreset.FLAT_BYPASS to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            BoomPreset.LOUDNESS to floatArrayOf(5f, 4f, 2f, 0f, -2f, -2f, 0f, 2f, 4f, 5f),
            BoomPreset.MOVIE to floatArrayOf(4f, 4f, 3f, -1f, -1f, 1f, 3f, 3f, 2f, 1f),
            BoomPreset.LATE_NIGHT to floatArrayOf(-6f, -4f, -2f, 0f, 0f, 1f, 2f, 2f, 1f, 0f),
            BoomPreset.POP to floatArrayOf(3f, 3f, 2f, 0f, -1f, 1f, 2f, 3f, 3f, 4f),
            BoomPreset.BASS_BOOST to floatArrayOf(6f, 6f, 5f, -1f, 0f, 0f, 0f, 0f, 0f, 0f),
            BoomPreset.ROCK to floatArrayOf(4f, 3f, 2f, 0f, -1f, 0f, 2f, 3f, 2f, 1f),
            BoomPreset.ELECTRONIC to floatArrayOf(7f, 6f, 4f, 0f, -2f, -2f, 1f, 3f, 4f, 3f),
            BoomPreset.RNB to floatArrayOf(4f, 4f, 3f, 1f, -1f, 0f, 2f, 3f, 3f, 2f),
            BoomPreset.ACOUSTIC to floatArrayOf(0f, 1f, 2f, 2f, 1f, 0f, 1f, 2f, 2f, 1f),
            BoomPreset.VOCAL_CLARITY to floatArrayOf(-4f, -2f, -1f, -3f, 0f, 2f, 4f, 4f, 1f, 0f),
            BoomPreset.PODCAST to floatArrayOf(-6f, -4f, -2f, -1f, 0f, 2f, 4f, 3f, 1f, 0f),
        )
        expected.forEach { (preset, gains) ->
            assertArrayEquals("Mismatch for ${preset.name}", gains, preset.copyBandGainsDb(), 1e-5f)
        }
    }
}
