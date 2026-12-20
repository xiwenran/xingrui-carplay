package com.shilapi.xcertplay.xingrui.climate

import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import org.junit.Assert.*
import org.junit.Test

class XingruiClimateControllerTest {
    private data class WriteOp(
        val channel: String,
        val id: Int,
        val area: Int,
        val value: Any,
    )

    private class RecordingTransport : XingruiVehicleActuator.VehicleActuatorTransport {
        val ops = mutableListOf<WriteOp>()
        var failVhalIds = mutableSetOf<Int>()
        var fallbackCount = 0

        override fun writeAdaptInt(functionId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            ops.add(WriteOp("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeAdaptFloat(functionId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
            ops.add(WriteOp("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
            ops.add(WriteOp("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeVhalInt(propertyId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            if (propertyId in failVhalIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "denied")
            }
            ops.add(WriteOp("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun writeVhalFloat(propertyId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
            ops.add(WriteOp("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
            ops.add(WriteOp("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun launchCarDriveModeSettingsFallback(): Boolean {
            fallbackCount++
            return true
        }

        override fun close() = Unit
    }

    @Test
    fun ignitionRestoresPreferredDriveModeOncePerCycleAndResetsAfterStrSleep() {
        var now = 10_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val store = InMemoryClimatePreferencesStore(
            ClimatePreferences(
                preferredDriveMode = XingruiVehicleActuator.DriveMode.SMART,
                autoRestoreDriveModeOnIgnition = true,
            ),
        )
        val controller = XingruiClimateController(actuator, store, nowMillis = { now })

        // 点火报告当前为舒适 -> 单次自动切回智能
        val first = controller.onVehicleIgnitionOn(XingruiVehicleActuator.DriveMode.COMFORT)
        assertNotNull(first)
        assertTrue(first!!.isApplied)
        assertEquals(XingruiVehicleActuator.DriveMode.SMART, controller.state.value.driveMode)
        assertEquals(1, transport.ops.count { it.id == 0x2140A595 })

        // 同一周期重复收到点火信号绝不重复刷写
        now += 2_000L
        assertNull(controller.onVehicleIgnitionOn(XingruiVehicleActuator.DriveMode.COMFORT))
        assertEquals(1, transport.ops.count { it.id == 0x2140A595 })

        // STRMODE 熄火后下次点火重新自动恢复
        controller.onStrSleepShutdown()
        now += 2_000L
        val second = controller.onVehicleIgnitionOn(XingruiVehicleActuator.DriveMode.ECO)
        assertNotNull(second)
        assertTrue(second!!.isApplied)
        assertEquals(2, transport.ops.count { it.id == 0x2140A595 })
    }

    @Test
    fun startAutoSeatComfortTriggersOnHotAndColdCabinStepsDownAfter15MinAndRespectsPassengerOccupancy() {
        var now = 10_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val controller = XingruiClimateController(actuator, InMemoryClimatePreferencesStore(), nowMillis = { now })

        // 副驾重力感应 759237888=2(有人) + 夏天舱温 33.5°C -> 主副驾同开通风 2 档
        controller.onPassengerOccupancyRawSignal(759237888, 2)
        controller.onCabinTempUpdated(33.5f)
        assertEquals(2, controller.state.value.driverSeatVentLevel)
        assertEquals(2, controller.state.value.passengerSeatVentLevel)

        // 副驾下车（759237888=1 无人）-> 自动关闭副驾通风省电，主驾保持 2 档
        now += 1_000L
        controller.onPassengerOccupancyRawSignal(759237888, 1)
        assertEquals(2, controller.state.value.driverSeatVentLevel)
        assertEquals(0, controller.state.value.passengerSeatVentLevel)

        // 副驾重新落座（兼容 356518832=2110210 有人）-> 恢复副驾通风 2 档
        now += 1_000L
        controller.onPassengerOccupancyRawSignal(356518832, 2110210)
        assertEquals(2, controller.state.value.passengerSeatVentLevel)

        // 推进 15 分钟 -> 主副驾同步平滑降回 1 档
        now += 15L * 60_000L
        controller.tick()
        assertEquals(1, controller.state.value.driverSeatVentLevel)
        assertEquals(1, controller.state.value.passengerSeatVentLevel)

        // 熄火后冬天冷车舱温 4.0°C 且副驾无人 -> 仅主驾开加热 2 档，副驾保持 0
        controller.onStrSleepShutdown()
        now += 1_000L
        controller.onPassengerOccupancyRawSignal(759237888, 1)
        controller.onCabinTempUpdated(4.0f)
        assertEquals(2, controller.state.value.driverSeatHeatLevel)
        assertEquals(0, controller.state.value.passengerSeatHeatLevel)

        now += 15L * 60_000L
        controller.tick()
        assertEquals(1, controller.state.value.driverSeatHeatLevel)
    }

    @Test
    fun silentDefogWarmGlassColdTransitionAndRainFogEscortResetOnStrShutdown() {
        var now = 20_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val controller = XingruiClimateController(actuator, InMemoryClimatePreferencesStore(), nowMillis = { now })

        // 1) 静音速除雾：24.0℃ + A/C开(0x15200505) + 外循环 + 吹窗4 + 2档风
        controller.activateSilentFastDefog()
        val s1 = controller.state.value
        assertEquals(24.0f, s1.driverTempC, 0.01f)
        assertTrue(s1.acEnabled)
        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, s1.recirculationMode)
        assertEquals(XingruiVehicleActuator.FanDirection.WINDSHIELD, s1.fanDirection)
        assertEquals(2, s1.fanSpeed)
        assertEquals(DefogPreset.SILENT_FAST_DEFOG, s1.activeDefogPreset)
        assertTrue(transport.ops.any { it.id == 0x15200505 && it.value == true })

        // 2) 冷车暖风护玻璃（机油 28℃ < 45℃）：先开 60s A/C 除湿，满 60s 后平滑切 25.0℃ 关 A/C
        now += 1_000L
        controller.onEngineOilTempUpdated(28.0f)
        controller.activateWarmGlassDefog()
        assertEquals(WarmDefogPhase.COLD_AC_PRE_DEHUMIDIFY, controller.state.value.warmDefogPhase)
        assertTrue(controller.state.value.acEnabled)
        assertEquals(24.0f, controller.state.value.driverTempC, 0.01f)

        now += 30_000L
        controller.tick()
        assertEquals(WarmDefogPhase.COLD_AC_PRE_DEHUMIDIFY, controller.state.value.warmDefogPhase)
        assertEquals(30, controller.state.value.warmDefogPreDehumidifyRemainingSec)

        now += 30_000L
        controller.tick()
        val sWarm = controller.state.value
        assertEquals(WarmDefogPhase.WARM_AIR_ACTIVE, sWarm.warmDefogPhase)
        assertEquals(25.0f, sWarm.driverTempC, 0.01f)
        assertFalse(sWarm.acEnabled)
        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, sWarm.recirculationMode)
        assertEquals(XingruiVehicleActuator.FanDirection.WINDSHIELD, sWarm.fanDirection)
        assertEquals(2, sWarm.fanSpeed)

        // 3) 雨雾护航：同步开前后雾灯 0x11400E12 + 静音速除雾；50ms 后 STRMODE 熄火强制复位关雾灯
        now += 1_000L
        controller.toggleRainFogEscort(true)
        assertTrue(controller.state.value.fogLightsEnabled)
        assertEquals(DefogPreset.RAIN_FOG_ESCORT, controller.state.value.activeDefogPreset)
        assertTrue(transport.ops.any { it.id == 0x11400E12 && it.value == 1 })

        now += 50L
        controller.onStrSleepShutdown()
        assertFalse(controller.state.value.fogLightsEnabled)
        assertEquals(WriteOp("VHAL", 0x11400E12, 0, 0), transport.ops.last { it.id == 0x11400E12 })
    }

    @Test
    fun rainSensorTriggersSingleWindowCloseAndTenMinMirrorHeatCountdown() {
        var now = 30_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val controller = XingruiClimateController(actuator, InMemoryClimatePreferencesStore(), nowMillis = { now })

        // 留缝 15% + 天窗起翘
        controller.applyMicroVentilation15Percent()
        controller.setSunroofTilted(true)
        assertEquals(15, controller.state.value.windowFlPercent)
        assertTrue(controller.state.value.sunroofTilted)

        // 小雨 (1052160=1)：单次发 0% 自动关严四窗与天窗，不触发后视镜烘干
        now += 500L
        controller.onRainLevelChanged(1)
        assertEquals(0, controller.state.value.windowFlPercent)
        assertEquals(0, controller.state.value.sunroofPercent)
        assertFalse(controller.state.value.sunroofTilted)
        assertFalse(controller.state.value.mirrorHeatEnabled)
        val closeWindowWritesAfterFirstRain = transport.ops.count { it.id == 322964416 && it.area == 1360 && it.value == 0 }
        assertEquals(1, closeWindowWritesAfterFirstRain)

        // 中雨 (1052160=2)：自动开启外后视镜电加热 10 分钟倒计时，且同一场雨不重复发关窗指令
        now += 500L
        controller.onRainLevelChanged(2)
        assertTrue(controller.state.value.mirrorHeatEnabled)
        assertEquals(600, controller.state.value.mirrorHeatRemainingSec)
        assertEquals(1, transport.ops.count { it.id == 322964416 && it.area == 1360 && it.value == 0 })

        // 推进 10 分钟 -> 自动关闭外后视镜电加热
        now += 10L * 60_000L
        controller.tick()
        assertFalse(controller.state.value.mirrorHeatEnabled)
        assertEquals(0, controller.state.value.mirrorHeatRemainingSec)
        assertEquals(WriteOp("AdaptAPI", 320865556, 2, false), transport.ops.last { it.id == 320865556 })
    }

    @Test
    fun recirculationStrategyHandlesTrafficJamCruiseOxygenRefreshWithAndWithoutAcAndHometownParkLock() {
        var now = 40_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val controller = XingruiClimateController(actuator, InMemoryClimatePreferencesStore(), nowMillis = { now })

        // 1) 挂 P 档默认切外循环防霉
        controller.onGearChanged(VehicleGear.PARK)
        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, controller.state.value.recirculationMode)

        // 2) 挂 D 档低速堵车 (<20 km/h) 自动切内循环
        now += 1_000L
        controller.onGearChanged(VehicleGear.DRIVE)
        controller.onVehicleSpeedChanged(12.0f)
        assertEquals(XingruiVehicleActuator.RecirculationMode.INNER, controller.state.value.recirculationMode)

        // 3) 未开 A/C 畅通巡航满 40 分钟 -> 自动切 2 分钟外循环换氧，到点回内循环
        now += 1_000L
        controller.onVehicleSpeedChanged(80.0f)
        controller.tick() // 初始化游标
        now += 40L * 60_000L
        controller.tick()
        assertTrue(controller.state.value.oxygenRefreshActive)
        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, controller.state.value.recirculationMode)

        now += 60_000L
        controller.tick()
        assertTrue("无 A/C 满 60s 仍在 2 分钟换氧窗口内", controller.state.value.oxygenRefreshActive)

        now += 60_000L
        controller.tick()
        assertFalse(controller.state.value.oxygenRefreshActive)
        assertEquals(XingruiVehicleActuator.RecirculationMode.INNER, controller.state.value.recirculationMode)

        // 4) 开 A/C 畅通巡航满 40 分钟 -> 换氧缩短至 60 秒保凉度
        now += 1_000L
        controller.setAcEnabled(true)
        now += 40L * 60_000L
        controller.tick()
        assertTrue(controller.state.value.oxygenRefreshActive)
        now += 60_000L
        controller.tick()
        assertFalse(controller.state.value.oxygenRefreshActive)
        assertEquals(XingruiVehicleActuator.RecirculationMode.INNER, controller.state.value.recirculationMode)

        // 5) 开启「老家异味驻车锁死内循环」-> 挂 P 档强制锁死内循环，不切外循环
        now += 1_000L
        controller.setHometownOdorLockRecircInPark(true)
        controller.onGearChanged(VehicleGear.PARK)
        assertEquals(XingruiVehicleActuator.RecirculationMode.INNER, controller.state.value.recirculationMode)
    }

    @Test
    fun windowsSunroofSunshadeChildLockMirrorFoldCallQuietAndNightEyeShieldWorkAsExpected() {
        var now = 50_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val controller = XingruiClimateController(actuator, InMemoryClimatePreferencesStore(), nowMillis = { now })

        // 四窗、遮阳帘、天窗全开/全关、儿童窗锁、外后视镜折叠
        assertTrue(controller.setWindowPosition(XingruiVehicleActuator.WindowZone.FRONT_LEFT, 45).isApplied)
        assertEquals(45, controller.state.value.windowFlPercent)
        assertTrue(controller.setSunshadePosition(70).isApplied)
        assertEquals(70, controller.state.value.sunshadePercent)
        assertTrue(controller.openSunroofFull().isApplied)
        assertEquals(100, controller.state.value.sunroofPercent)
        now += 400L
        assertTrue(controller.closeSunroofFull().isApplied)
        assertEquals(0, controller.state.value.sunroofPercent)
        assertTrue(controller.setRearChildWindowLock(true).isApplied)
        assertTrue(controller.state.value.rearChildWindowLocked)
        assertEquals(WriteOp("VHAL", 0x13200BC4, 0x540, true), transport.ops.last { it.id == 0x13200BC4 })
        assertTrue(controller.setMirrorFolded(true).isApplied)
        assertTrue(controller.state.value.mirrorFolded)
        assertEquals(WriteOp("AdaptAPI", 287312709, 0, true), transport.ops.last { it.id == 287312709 })

        // 通话自动降风噪成对复位
        now += 400L
        controller.setFanSpeed(6)
        now += 400L
        controller.onCallStateChanged(true)
        assertEquals(2, controller.state.value.fanSpeed)
        now += 50L
        controller.onCallStateChanged(false)
        assertEquals(6, controller.state.value.fanSpeed)

        // 深夜护眼蒙层 15%~65% 硬限幅与透传透明度计算
        controller.setNightEyeShieldEnabled(true)
        controller.setNightEyeShieldDimPercent(5)
        assertEquals(15, controller.state.value.nightEyeShieldDimPercent)
        assertEquals(0.15f, resolveNightEyeShieldAlpha(true, 5), 0.001f)

        controller.setNightEyeShieldDimPercent(95)
        assertEquals(65, controller.state.value.nightEyeShieldDimPercent)
        assertEquals(0.65f, resolveNightEyeShieldAlpha(true, 95), 0.001f)

        assertEquals(0f, resolveNightEyeShieldAlpha(false, 50), 0.001f)
    }

    @Test
    fun heavyRainMirrorHeatAutoTurnsOffAfter10MinWithoutInfiniteReopenLoop() {
        var now = 50_000L
        val transport = RecordingTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        val store = InMemoryClimatePreferencesStore(
            ClimatePreferences(autoMirrorHeatOnHeavyRain = true),
        )
        val controller = XingruiClimateController(actuator, store, nowMillis = { now })

        // 进入中大雨 (level=2) -> 单次自动开启外后视镜烘干
        controller.onRainLevelChanged(2)
        assertTrue(controller.state.value.mirrorHeatEnabled)

        // 10 分钟到期自动关闭
        now += XingruiClimateController.MIRROR_HEAT_AUTO_OFF_MS + 1_000L
        controller.tick()
        assertFalse(controller.state.value.mirrorHeatEnabled)

        // 雨量持续维持在中大雨 (level=2 / level=3)，绝不能死循环重新开启加热！
        now += 2_000L
        controller.onRainLevelChanged(2)
        assertFalse("同一场大雨 10 分钟烘干结束后不得死循环重开", controller.state.value.mirrorHeatEnabled)
        controller.onRainLevelChanged(3)
        assertFalse(controller.state.value.mirrorHeatEnabled)

        // 雨停归零后再遇下一场大雨，正常再次开启
        now += 2_000L
        controller.onRainLevelChanged(0)
        now += 2_000L
        controller.onRainLevelChanged(2)
        assertTrue(controller.state.value.mirrorHeatEnabled)
    }
}
