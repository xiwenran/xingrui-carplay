package com.shilapi.xcertplay.media

import androidx.media3.container.NalUnitUtil
import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingState
import com.shilapi.xcertplay.iap2.message.Iap2PlaybackStatus
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class H264SpsLowLatencyPatcherTest {

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun patchesSpsWithoutVuiToZeroReorderFramesAndPreservesDimensions() {
        // 标准 H.264 Constrained Baseline 1920x1080 SPS（frame_cropping_flag=1, vui_parameters_present_flag=0）
        // 67 42 C0 28 DA 01 E0 08 9F 96 10 00 00 03 00 10 00 00 03 03 C0 F1 83 19 60 -> 取极简无 VUI 1280x720 SPS:
        // 0x67, 0x42, 0xC0, 0x1F, 0xDA, 0x01, 0x40, 0x16, 0xEC, 0x04, 0x40 (vui=0)
        val rawSpsNoVui = byteArrayOf(
            0x67, 0x42, 0xC0.toByte(), 0x1F,
            0xF4.toByte(), 0x02, 0x80.toByte(), 0x2D,
            0xC8.toByte(),
        )
        val before = NalUnitUtil.parseSpsNalUnit(rawSpsNoVui, 0, rawSpsNoVui.size)
        assertEquals(1280, before.width)
        assertEquals(720, before.height)

        val patched = H264SpsLowLatencyPatcher.patchZeroReorderFrames(rawSpsNoVui)
        assertFalse(patched.contentEquals(rawSpsNoVui))

        val after = NalUnitUtil.parseSpsNalUnit(patched, 0, patched.size)
        assertEquals(1280, after.width)
        assertEquals(720, after.height)
        assertEquals(0, after.maxNumReorderFrames)

        // 幂等性：已声明 max_num_reorder_frames == 0 时二次调用原样返回
        val idempotent = H264SpsLowLatencyPatcher.patchZeroReorderFrames(patched)
        assertSame(patched, idempotent)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test
    fun patchesHighProfileSpsWithBt709ColorVuiPreservingColorMetadata() {
        // 构造带 High Profile (100) + frame_cropping (1920x1080) + VUI video_signal_type (BT.709, Limited) 但无 bitstream_restriction 的 SPS:
        // 67 64 00 28 AC D9 40 78 02 27 E5 C0 5A 81 01 01 A0 00 00 03 00 20 00 00 07 81 E3 06 32 C0
        val spsWithColorVui = byteArrayOf(
            0x67, 0x64, 0x00, 0x28,
            0xAC.toByte(), 0xD9.toByte(), 0x40, 0x78,
            0x02, 0x27, 0xE5.toByte(), 0xC0.toByte(),
            0x5A, 0x80.toByte(), 0x80.toByte(), 0x80.toByte(),
            0xA0.toByte(), 0x00, 0x00, 0x03,
            0x00, 0x20, 0x00, 0x00,
            0x07, 0x81.toByte(), 0xE3.toByte(), 0x06,
            0x32, 0xC0.toByte(),
        )
        val before = NalUnitUtil.parseSpsNalUnit(spsWithColorVui, 0, spsWithColorVui.size)
        val patched = H264SpsLowLatencyPatcher.patchZeroReorderFrames(spsWithColorVui)
        val after = NalUnitUtil.parseSpsNalUnit(patched, 0, patched.size)

        assertEquals(before.width, after.width)
        assertEquals(before.height, after.height)
        assertEquals(before.colorSpace, after.colorSpace)
        assertEquals(before.colorRange, after.colorRange)
        assertEquals(before.colorTransfer, after.colorTransfer)
        assertEquals(0, after.maxNumReorderFrames)
    }

    @Test
    fun malformedOrNonSpsNalFallsBackUnchanged() {
        val ppsNal = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        assertSame(ppsNal, H264SpsLowLatencyPatcher.patchZeroReorderFrames(ppsNal))

        val truncatedSps = byteArrayOf(0x67, 0x64)
        assertArrayEquals(truncatedSps, H264SpsLowLatencyPatcher.patchZeroReorderFrames(truncatedSps))
    }

    @Test
    fun carPlayMediaSessionBridgeClearsCachedArtworkWhenTrackChangesWithSameTransferId() {
        val owner = Any()
        CarPlayMediaSessionBridge.attachForTest(owner)
        try {
            val trackA = Iap2NowPlayingState(
                title = "Track A",
                artist = "Artist A",
                album = "Album A",
                status = Iap2PlaybackStatus.PLAYING,
                artworkFileTransferId = 128,
            )
            CarPlayMediaSessionBridge.publish(owner, trackA)
            CarPlayMediaSessionBridge.publishArtwork(owner, 128, byteArrayOf(1, 2, 3))
            assertTrue(CarPlayMediaSessionBridge.hasArtwork(owner, 128))

            // iOS 切歌复用相同 artworkFileTransferId=128 时，必须立即失效旧封面并接受新封面
            val trackB = Iap2NowPlayingState(
                title = "Track B",
                artist = "Artist B",
                album = "Album B",
                status = Iap2PlaybackStatus.PLAYING,
                artworkFileTransferId = 128,
            )
            CarPlayMediaSessionBridge.publish(owner, trackB)
            assertFalse(CarPlayMediaSessionBridge.hasArtwork(owner, 128))
            assertNull(CarPlayMediaSessionBridge.currentSnapshotForTest().artwork)

            CarPlayMediaSessionBridge.publishArtwork(owner, 128, byteArrayOf(4, 5, 6))
            assertTrue(CarPlayMediaSessionBridge.hasArtwork(owner, 128))
            assertArrayEquals(
                byteArrayOf(4, 5, 6),
                CarPlayMediaSessionBridge.currentSnapshotForTest().artwork?.data,
            )
        } finally {
            CarPlayMediaSessionBridge.resetForTest(owner)
        }
    }
}
