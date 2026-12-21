package com.shilapi.xcertplay.xingrui.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

class VoiceAlertPlayerTest {
    private class FakeSoundPoolBackend : VoiceAlertPlayer.SoundPoolBackend {
        private val nextSoundId = AtomicInteger(1)
        private val nextStreamId = AtomicInteger(100)
        val loadedFiles = mutableListOf<File>()
        val playCalls = mutableListOf<Int>()
        var released = false

        override fun loadFromFile(file: File, priority: Int, onReady: (soundId: Int) -> Unit): Int {
            loadedFiles.add(file)
            val id = nextSoundId.getAndIncrement()
            onReady(id)
            return id
        }

        override fun play(soundId: Int, leftVolume: Float, rightVolume: Float, priority: Int): Int {
            playCalls.add(soundId)
            return nextStreamId.getAndIncrement()
        }

        override fun release() {
            released = true
        }
    }

    @Test
    fun synthesizesValid48kHzPcm16MonoWavWithNonZeroAcousticEnergyForAllAlerts() {
        for (type in VoiceAlertPlayer.AlertType.entries) {
            val wav = AlertWaveSynthesizer.synthesizeWav(type)
            assertTrue("WAV too short for $type", wav.size > VoiceAlertPlayer.WAV_HEADER_BYTES + 1000)

            val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(wav, 0, 4))
            assertEquals(wav.size - 8, bb.getInt(4))
            assertEquals("WAVE", String(wav, 8, 4))
            assertEquals("fmt ", String(wav, 12, 4))
            assertEquals(16, bb.getInt(16))
            assertEquals(1.toShort(), bb.getShort(20)) // PCM
            assertEquals(1.toShort(), bb.getShort(22)) // Mono
            assertEquals(VoiceAlertPlayer.SAMPLE_RATE_HZ, bb.getInt(24))
            assertEquals(16.toShort(), bb.getShort(34)) // 16-bit
            assertEquals("data", String(wav, 36, 4))
            val dataBytes = bb.getInt(40)
            assertEquals(wav.size - VoiceAlertPlayer.WAV_HEADER_BYTES, dataBytes)

            var sumSq = 0.0
            var peak = 0
            val sampleCount = dataBytes / 2
            for (i in 0 until sampleCount) {
                val s = bb.getShort(VoiceAlertPlayer.WAV_HEADER_BYTES + i * 2).toInt()
                val a = abs(s)
                if (a > peak) peak = a
                val norm = s / 32768.0
                sumSq += norm * norm
            }
            val rms = sqrt(sumSq / sampleCount)
            assertTrue("Expected audible RMS > 0.05 for $type, got $rms", rms > 0.05)
            assertTrue("Expected safe non-clipping peak <= 32767 for $type, got $peak", peak in 10_000..32_767)
        }
    }

    @Test
    fun preloadsAtomicallyToCacheAndTriggersSub30msWithPerAlertThrottle() {
        val cacheDir = Files.createTempDirectory("xingrui-alert-test").toFile()
        try {
            val backend = FakeSoundPoolBackend()
            val player = VoiceAlertPlayer.createForTest(cacheDir, backend)
            val files = player.preloadAll()

            assertEquals(VoiceAlertPlayer.AlertType.entries.size, files.size)
            assertEquals(VoiceAlertPlayer.AlertType.entries.size, backend.loadedFiles.size)
            files.values.forEach { file ->
                assertTrue(file.isFile)
                assertTrue(file.length() > VoiceAlertPlayer.WAV_HEADER_BYTES)
            }
            // 原子落盘不应残留 .tmp 文件
            val alertDir = File(cacheDir, "xingrui_alerts")
            assertTrue(alertDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

            for (type in VoiceAlertPlayer.AlertType.entries) {
                assertTrue(player.isReady(type))
            }

            // 1. 瞬时发声 < 30ms
            val r1 = player.play(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE, nowMs = 1_000L)
            assertTrue(r1.triggered)
            assertEquals("ok", r1.reason)
            assertTrue("Expected <30ms latency, got ${r1.latencyMs}ms", r1.latencyMs < VoiceAlertPlayer.INSTANT_LATENCY_BUDGET_MS)

            // 2. 同告警在 minIntervalMs (180ms) 内触发应被防抖拦截
            val r2 = player.play(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE, nowMs = 1_100L)
            assertFalse(r2.triggered)
            assertEquals("throttled", r2.reason)

            // 3. 不同告警（胎温过热 / 门窗未关）互不阻塞，瞬时发声
            val r3 = player.play(VoiceAlertPlayer.AlertType.TIRE_OVERHEAT, nowMs = 1_100L)
            assertTrue(r3.triggered)
            assertTrue(r3.latencyMs < VoiceAlertPlayer.INSTANT_LATENCY_BUDGET_MS)

            val r4 = player.play(VoiceAlertPlayer.AlertType.DOOR_OR_WINDOW_OPEN, nowMs = 1_100L)
            assertTrue(r4.triggered)
            assertTrue(r4.latencyMs < VoiceAlertPlayer.INSTANT_LATENCY_BUDGET_MS)

            // 4. 超过 180ms 后雷达红区再次瞬时发声
            val r5 = player.play(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE, nowMs = 1_200L)
            assertTrue(r5.triggered)
            assertEquals(4, backend.playCalls.size)

            // 5. close() 释放 SoundPool 并拦截后续播放
            player.close()
            assertTrue(backend.released)
            assertFalse(player.isReady(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE))
            val afterClose = player.play(VoiceAlertPlayer.AlertType.RADAR_RED_ZONE, nowMs = 5_000L)
            assertFalse(afterClose.triggered)
            assertEquals("released", afterClose.reason)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun earlyCallbackRegistryDeliversReadyEvenWhenLoadCompletesBeforeRegistration() {
        val reg = VoiceAlertPlayer.EarlyCallbackRegistry()
        val delivered = mutableListOf<Int>()

        // 场景 A：后台解码线程在 registerCallback 前已率先回调 status=0
        reg.onLoadComplete(sampleId = 7, status = 0)
        reg.registerCallback(sampleId = 7) { delivered += it }
        assertEquals(listOf(7), delivered)

        // 场景 B：常规先注册后回调
        reg.registerCallback(sampleId = 8) { delivered += it }
        reg.onLoadComplete(sampleId = 8, status = 0)
        assertEquals(listOf(7, 8), delivered)

        // 场景 C：失败 status != 0 不误触发
        reg.onLoadComplete(sampleId = 9, status = -1)
        reg.registerCallback(sampleId = 9) { delivered += it }
        assertEquals(listOf(7, 8), delivered)
    }
}
