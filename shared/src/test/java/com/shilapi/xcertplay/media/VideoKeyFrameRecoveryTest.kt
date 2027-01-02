package com.shilapi.xcertplay.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoKeyFrameRecoveryTest {
    @Test
    fun immediateSurfaceReattachBypassesTwoSecondCooldown() {
        assertTrue(
            shouldSendVideoKeyFrameRequest(
                needsKeyFrame = true,
                hasSurface = true,
                immediateRequested = true,
                elapsedSinceLastNs = 5_000_000L, // 仅 5ms，远小于 2s 冷却
            ),
        )
    }

    @Test
    fun regularRecoveryStillRespectsThrottleInterval() {
        assertFalse(
            shouldSendVideoKeyFrameRequest(
                needsKeyFrame = true,
                hasSurface = true,
                immediateRequested = false,
                elapsedSinceLastNs = VIDEO_KEY_FRAME_REQUEST_INTERVAL_NS - 1L,
            ),
        )
        assertTrue(
            shouldSendVideoKeyFrameRequest(
                needsKeyFrame = true,
                hasSurface = true,
                immediateRequested = false,
                elapsedSinceLastNs = VIDEO_KEY_FRAME_REQUEST_INTERVAL_NS,
            ),
        )
    }

    @Test
    fun neverRequestsKeyFrameWithoutSurfaceOrNeed() {
        assertFalse(
            shouldSendVideoKeyFrameRequest(
                needsKeyFrame = true,
                hasSurface = false,
                immediateRequested = true,
                elapsedSinceLastNs = VIDEO_KEY_FRAME_REQUEST_INTERVAL_NS * 10,
            ),
        )
        assertFalse(
            shouldSendVideoKeyFrameRequest(
                needsKeyFrame = false,
                hasSurface = true,
                immediateRequested = true,
                elapsedSinceLastNs = VIDEO_KEY_FRAME_REQUEST_INTERVAL_NS * 10,
            ),
        )
    }
}
