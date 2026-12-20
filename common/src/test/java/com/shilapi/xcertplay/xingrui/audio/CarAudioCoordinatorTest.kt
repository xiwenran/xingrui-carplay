package com.shilapi.xcertplay.xingrui.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAudioCoordinatorTest {
    private class FakeVolumeBackend(initialVolume: Int, private val maxVol: Int = 39) :
        CarAudioCoordinator.VolumeControlBackend {
        var volume: Int = initialVolume
        val writes = mutableListOf<Int>()

        override fun getMediaVolume(): Int = volume

        override fun setMediaVolume(volume: Int): Boolean {
            this.volume = volume
            writes.add(volume)
            return true
        }

        override fun maxMediaVolume(): Int = maxVol
    }

    private class FakeHvacFanBackend(initialFan: Int) : CarAudioCoordinator.HvacFanControlBackend {
        var fanLevel: Int = initialFan
        val writes = mutableListOf<Int>()

        override fun getFanSpeed(): Int = fanLevel

        override fun setFanSpeed(level: Int): Boolean {
            this.fanLevel = level
            writes.add(level)
            return true
        }
    }

    @Test
    fun resolvesCarAudioBusBindingsByAddressAndFallbackOrderForRealE02ProbeDevices() {
        // 1. 标准 AAOS address 命名精准匹配
        val namedDevices = listOf(
            CarAudioCoordinator.AudioBusDescriptor(17, 2, "", "BUILTIN_SPEAKER"),
            CarAudioCoordinator.AudioBusDescriptor(11, CarAudioCoordinator.AUDIO_DEVICE_TYPE_BUS, "bus1_navigation_out", "IHU623G"),
            CarAudioCoordinator.AudioBusDescriptor(5, CarAudioCoordinator.AUDIO_DEVICE_TYPE_BUS, "bus0_media_out", "IHU623G"),
            CarAudioCoordinator.AudioBusDescriptor(14, CarAudioCoordinator.AUDIO_DEVICE_TYPE_BUS, "bus2_driver_alert", "IHU623G"),
            CarAudioCoordinator.AudioBusDescriptor(20, CarAudioCoordinator.AUDIO_DEVICE_TYPE_BUS, "bus4_call_out", "IHU623G"),
        )
        val namedBindings = CarAudioCoordinator.resolveAudioBusBindings(namedDevices)
        assertEquals(5, namedBindings.mediaBus?.id)
        assertEquals(11, namedBindings.navigationBus?.id)
        assertEquals(14, namedBindings.driverAlertBus?.id)
        assertEquals(20, namedBindings.voiceCallBus?.id)
        assertEquals(4, namedBindings.allBusDevices.size)

        // 2. 实车 IHU623G 探针 5 路空地址 48kHz CAR_AUDIO_BUS (id=2,5,8,11,14) 稳定有序分配
        val probeDevices = listOf(14, 2, 11, 5, 8).map { id ->
            CarAudioCoordinator.AudioBusDescriptor(id, CarAudioCoordinator.AUDIO_DEVICE_TYPE_BUS, "", "IHU623G")
        }
        val probeBindings = CarAudioCoordinator.resolveAudioBusBindings(probeDevices)
        assertEquals(2, probeBindings.mediaBus?.id)
        assertEquals(5, probeBindings.navigationBus?.id)
        assertEquals(8, probeBindings.driverAlertBus?.id)
        assertEquals(11, probeBindings.voiceCallBus?.id)
        assertEquals(listOf(2, 5, 8, 11, 14), probeBindings.allBusDevices.map { it.id })
    }

    @Test
    fun reverseDuckSavesSnapshotAndUnconditionallyRestoresOnExitR() {
        val vol = FakeVolumeBackend(initialVolume = 20)
        var nowMs = 1_000L
        val coordinator = CarAudioCoordinator(volumeBackend = vol, clockMs = { nowMs })

        // 挂 R 档但静止（speed <= 0.1f）不压音
        coordinator.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 0.05f, nowMs = nowMs)
        assertEquals(20, vol.volume)
        assertTrue(vol.writes.isEmpty())

        // 挂 R 档且车速 > 0.1f：单次压低至 8 并保存快照 V_prev = 20
        nowMs += 400L
        coordinator.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 0.45f, nowMs = nowMs)
        assertEquals(8, vol.volume)
        assertEquals(listOf(8), vol.writes)
        assertTrue(coordinator.snapshot().reverseDuckActive)
        assertEquals(20, coordinator.snapshot().reverseSavedVolume)

        // 持续倒车或短暂刹停仍在 R 档，不重复写也不提前恢复
        nowMs += 500L
        coordinator.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 1.2f, nowMs = nowMs)
        nowMs += 500L
        coordinator.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 0.0f, nowMs = nowMs)
        assertEquals(listOf(8), vol.writes)

        // 退出 R 档（切 D 档 = 8）：无条件恢复原音量 V_prev = 20
        nowMs += 400L
        coordinator.onVehicleStateChanged(gear = 8, speedMps = 0.0f, nowMs = nowMs)
        assertEquals(20, vol.volume)
        assertEquals(listOf(8, 20), vol.writes)
        assertFalse(coordinator.snapshot().reverseDuckActive)
        assertNull(coordinator.snapshot().reverseSavedVolume)
    }

    @Test
    fun reverseDuckSkipsWhenOriginalVolumeIsAlreadyAtOrBelow8() {
        val vol = FakeVolumeBackend(initialVolume = 6)
        val coordinator = CarAudioCoordinator(volumeBackend = vol)

        coordinator.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 0.8f, nowMs = 1_000L)
        assertEquals(6, vol.volume)
        assertTrue(vol.writes.isEmpty())
        assertFalse(coordinator.snapshot().reverseDuckActive)

        coordinator.onVehicleStateChanged(gear = 4, speedMps = 0.0f, nowMs = 2_000L)
        assertEquals(6, vol.volume)
        assertTrue(vol.writes.isEmpty())
    }

    @Test
    fun callFanReductionEnforces300msDebounceAndUnconditionallyRestoresFanLevel() {
        val hvac = FakeHvacFanBackend(initialFan = 6)
        var nowMs = 5_000L
        val coordinator = CarAudioCoordinator(hvacFanBackend = hvac, clockMs = { nowMs })

        // 通话激活：F_prev = 6 >= 3 -> 单次降至 2 档
        coordinator.onCallStateChanged(inCall = true, nowMs = nowMs)
        assertEquals(2, hvac.fanLevel)
        assertEquals(listOf(2), hvac.writes)
        assertTrue(coordinator.snapshot().callFanReducedActive)
        assertEquals(6, coordinator.snapshot().callSavedFanLevel)

        // 100ms 内立刻挂断（< 300ms 防抖窗）：先挂起恢复不丢弃
        nowMs += 100L
        coordinator.onCallStateChanged(inCall = false, nowMs = nowMs)
        assertEquals(2, hvac.fanLevel)
        assertEquals(listOf(2), hvac.writes)
        assertEquals(6, coordinator.snapshot().pendingFanRestore)

        // 再过 150ms（累计 250ms < 300ms）：仍受防抖保护
        nowMs += 150L
        assertFalse(coordinator.flushPendingRestores(nowMs))
        assertEquals(2, hvac.fanLevel)

        // 再过 60ms（累计 310ms >= 300ms）：立即无条件恢复 F_prev = 6
        nowMs += 60L
        assertTrue(coordinator.flushPendingRestores(nowMs))
        assertEquals(6, hvac.fanLevel)
        assertEquals(listOf(2, 6), hvac.writes)
        assertNull(coordinator.snapshot().pendingFanRestore)
    }

    @Test
    fun callFanReductionSkipsBelowLevel3AndShutdownRestoresActiveSnapshots() {
        val lowFan = FakeHvacFanBackend(initialFan = 2)
        val coordLow = CarAudioCoordinator(hvacFanBackend = lowFan)
        coordLow.onCallStateChanged(inCall = true, nowMs = 1_000L)
        assertTrue(lowFan.writes.isEmpty())
        coordLow.onCallStateChanged(inCall = false, nowMs = 2_000L)
        assertTrue(lowFan.writes.isEmpty())

        // 熄火/退出前若仍在倒车或通话态，必须无条件归还全部快照
        val vol = FakeVolumeBackend(initialVolume = 24)
        val hvac = FakeHvacFanBackend(initialFan = 7)
        val coord = CarAudioCoordinator(volumeBackend = vol, hvacFanBackend = hvac)
        coord.onVehicleStateChanged(gear = CarAudioCoordinator.GEAR_REVERSE, speedMps = 0.5f, nowMs = 1_000L)
        coord.onCallStateChanged(inCall = true, nowMs = 1_000L)
        assertEquals(8, vol.volume)
        assertEquals(2, hvac.fanLevel)

        coord.restoreAllSnapshotsForShutdown(nowMs = 1_050L)
        assertEquals(24, vol.volume)
        assertEquals(7, hvac.fanLevel)
        assertFalse(coord.snapshot().reverseDuckActive)
        assertFalse(coord.snapshot().callFanReducedActive)
    }
}
