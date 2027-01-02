package com.shilapi.xcertplay.xingrui

import com.shilapi.xcertplay.orchestration.CarPlayStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V038FastConnectAndStageTest {
    @Test
    fun wirelessAutoConnectStagesAnimateAndHideInterruptiveButton() {
        val channelStage = resolveAutoConnectUiModel(
            status = CarPlayStatus.StartingHotspot,
            mfiReady = true,
            reconnectExhausted = false,
            wireless = true,
            targetPhoneName = "iPhoneAir",
        )
        assertEquals(AutoConnectStage.PREPARING_CHANNEL, channelStage.stage)
        assertEquals(0, channelStage.activeStepIndex)
        assertTrue(channelStage.animatePulse)
        assertFalse(channelStage.showPrimaryAction)

        val btStage = resolveAutoConnectUiModel(
            status = CarPlayStatus.ConnectingBluetooth,
            mfiReady = true,
            reconnectExhausted = false,
            wireless = true,
            targetPhoneName = "iPhoneAir",
        )
        assertEquals(AutoConnectStage.CONNECTING_PHONE, btStage.stage)
        assertEquals(1, btStage.activeStepIndex)
        assertTrue(btStage.title.contains("iPhoneAir"))
        assertTrue(btStage.animatePulse)
        assertFalse(btStage.showPrimaryAction)

        val streamStage = resolveAutoConnectUiModel(
            status = CarPlayStatus.RunningWireless,
            mfiReady = true,
            reconnectExhausted = false,
            wireless = true,
            targetPhoneName = "iPhoneAir",
        )
        assertEquals(AutoConnectStage.ESTABLISHING_STREAM, streamStage.stage)
        assertEquals(2, streamStage.activeStepIndex)
        assertTrue(streamStage.title.contains("iPhoneAir"))
        assertTrue(streamStage.animatePulse)
        assertFalse(streamStage.showPrimaryAction)
    }

    @Test
    fun missingMfiStopsPulseAndShowsImportButton() {
        val model = resolveAutoConnectUiModel(
            status = null,
            mfiReady = false,
            reconnectExhausted = false,
            wireless = true,
            targetPhoneName = "iPhoneAir",
        )
        assertEquals(AutoConnectStage.MISSING_MFI, model.stage)
        assertEquals(-1, model.activeStepIndex)
        assertFalse(model.animatePulse)
        assertTrue(model.showPrimaryAction)
        assertEquals("导入连接证书", model.primaryActionLabel)
    }

    @Test
    fun exhaustedReconnectStopsPulseAndShowsManualRetryButton() {
        val model = resolveAutoConnectUiModel(
            status = CarPlayStatus.Failed("蓝牙超时"),
            mfiReady = true,
            reconnectExhausted = true,
            wireless = true,
            targetPhoneName = "iPhoneAir",
            fallbackStatusText = "未在车内检测到 iPhoneAir",
        )
        assertEquals(AutoConnectStage.FAILED_RETRY, model.stage)
        assertEquals(-1, model.activeStepIndex)
        assertFalse(model.animatePulse)
        assertTrue(model.showPrimaryAction)
        assertEquals("重试连接", model.primaryActionLabel)
        assertEquals("未在车内检测到 iPhoneAir", model.subtitle)
    }

    @Test
    fun failedBeforeExhaustionKeepsAutoReconnectAnimationRunning() {
        val model = resolveAutoConnectUiModel(
            status = CarPlayStatus.Failed("RFCOMM 波动"),
            mfiReady = true,
            reconnectExhausted = false,
            wireless = true,
            targetPhoneName = "iPhoneAir",
        )
        assertEquals(AutoConnectStage.CONNECTING_PHONE, model.stage)
        assertTrue(model.animatePulse)
        assertFalse(model.showPrimaryAction)
    }
}
