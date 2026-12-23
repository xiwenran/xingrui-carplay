package com.shilapi.xcertplay.xingrui.climate

import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import org.junit.Assert.*
import org.junit.Test

class XingruiVehicleActuatorTest {
    private data class RecordedWrite(
        val channel: String,
        val id: Int,
        val area: Int,
        val value: Any,
    )

    private class FakeTransport : XingruiVehicleActuator.VehicleActuatorTransport {
        val writes = mutableListOf<RecordedWrite>()
        var failAdaptIds = mutableSetOf<Int>()
        var failVhalIds = mutableSetOf<Int>()
        var vhalBounds = mutableMapOf<Pair<Int, Int>, XingruiVehicleActuator.Bounds>()
        var vhalIntStatusMap = mutableMapOf<Pair<Int, Int>, Pair<Int?, Int?>>()
        var fallbackLaunchCount = 0
        var fallbackLaunchResult = true

        override fun writeAdaptInt(functionId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            if (functionId in failAdaptIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "simulated failure")
            }
            writes.add(RecordedWrite("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeAdaptFloat(functionId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
            if (functionId in failAdaptIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "simulated failure")
            }
            writes.add(RecordedWrite("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
            if (functionId in failAdaptIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "simulated failure")
            }
            writes.add(RecordedWrite("AdaptAPI", functionId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI")
        }

        override fun writeVhalInt(propertyId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            if (propertyId in failVhalIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "gateway denied")
            }
            writes.add(RecordedWrite("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun writeVhalFloat(propertyId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
            if (propertyId in failVhalIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "gateway denied")
            }
            writes.add(RecordedWrite("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
            if (propertyId in failVhalIds) {
                return XingruiVehicleActuator.WriteAttempt(false, "VHAL", "gateway denied")
            }
            writes.add(RecordedWrite("VHAL", propertyId, area, value))
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }

        override fun readVhalIntWithStatus(propertyId: Int, area: Int): Pair<Int?, Int?>? =
            vhalIntStatusMap[propertyId to area]

        override fun queryVhalBounds(propertyId: Int, area: Int): XingruiVehicleActuator.Bounds? =
            vhalBounds[propertyId to area]

        override fun launchCarDriveModeSettingsFallback(): Boolean {
            fallbackLaunchCount++
            return fallbackLaunchResult
        }

        override fun close() = Unit
    }

    @Test
    fun driveModeEnforcesFourValueWhitelistCooldownAndFallbackOnWriteFailure() {
        var now = 10_000L
        val transport = FakeTransport()
        val calib = XingruiVehicleActuator.DriveModeCalibration(
            ecoValue = 11,
            comfortValue = 22,
            sportValue = 33,
            smartValue = 44,
            verifiedOnVehicle = true,
        )
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now }, initialDriveModeCalibration = calib)

        // 1) 未在白名单内的任意整数必须被硬拦截，0 写入
        val rejected = actuator.setDriveModeRawChecked(99)
        assertTrue(rejected is XingruiVehicleActuator.ActuatorResult.Rejected)
        assertTrue(transport.writes.isEmpty())

        // 2) 白名单枚举正常写入 VHAL 0x2140A595
        val ok = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.SPORT)
        assertTrue(ok is XingruiVehicleActuator.ActuatorResult.Applied)
        assertEquals(
            RecordedWrite("VHAL", 0x2140A595, 0, 33),
            transport.writes.last(),
        )

        // 3) < 1000ms 内重复切换必须被防抖节流
        now += 999L
        val throttled = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.ECO)
        assertTrue(throttled is XingruiVehicleActuator.ActuatorResult.Throttled)
        assertEquals(1, transport.writes.size)

        // 4) >= 1000ms 后且网关拒写时，自动优雅拉起原车设置页兜底
        now += 1L
        transport.failVhalIds.add(0x2140A595)
        val fallback = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.ECO)
        assertTrue(fallback is XingruiVehicleActuator.ActuatorResult.FallbackLaunched)
        assertEquals(1, transport.fallbackLaunchCount)
    }

    @Test
    fun hvacTemperatureAndFanAndSeatsAndWindowsEnforceHardBoundsAndStepQuantization() {
        var now = 20_000L
        val transport = FakeTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })

        // 温度低于 16.0℃ -> 夹紧 16.0℃；0.5℃ 步进量化
        val lowRes = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.DRIVER, 12.0f)
        assertTrue(lowRes is XingruiVehicleActuator.ActuatorResult.Applied)
        assertEquals(16.0f, (lowRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("AdaptAPI", 358614275, 1, 16.0f), transport.writes.last())

        now += 350L
        val stepRes = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.DRIVER, 23.3f)
        assertEquals(23.5f, (stepRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)

        now += 350L
        val highRes = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.PASSENGER, 34.0f)
        assertEquals(32.0f, (highRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("AdaptAPI", 358614275, 4, 32.0f), transport.writes.last())

        // 与实车 CarPropertyConfig 区间求交集（例如车机限定 17.0..28.0）
        now += 350L
        transport.vhalBounds[0x15600503 to 0x31] = XingruiVehicleActuator.Bounds(17.0f, 28.0f)
        val intersectRes = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.DRIVER, 16.0f)
        assertEquals(17.0f, (intersectRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)

        // 风量 0 档关停空调：先关空调总电源，若电源通道不可用则兜底写 AdaptAPI 风量 0
        now += 350L
        val fanOffRes = actuator.setFanOff()
        assertTrue(fanOffRes is XingruiVehicleActuator.ActuatorResult.Applied)
        now += 350L

        // 风量 1..9 硬限幅
        val fanLow = actuator.setFanSpeed(0)
        assertEquals(1, (fanLow as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        now += 350L
        val fanHigh = actuator.setFanSpeed(15)
        assertEquals(9, (fanHigh as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)

        // 座椅通风 0..3（AdaptAPI 356517139 优先，失败自动回退 VHAL 0x1540050B 负值）
        val ventAdapt = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, 5)
        assertEquals(3, (ventAdapt as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("AdaptAPI", 356517139, 1, 3), transport.writes.last())

        now += 350L
        transport.failAdaptIds.add(356517139)
        val ventVhal = actuator.setSeatVentilation(XingruiVehicleActuator.SeatZone.DRIVER, 2)
        assertEquals(-2, (ventVhal as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("VHAL", 0x1540050B, 0x1, -2), transport.writes.last())

        // 座椅加热 0..3（25款昆仑版实车探针证实 356517131 不支持，由 VHAL 0x1540050B [默认实车安全上限 2 档] 承载）
        transport.failAdaptIds.add(356517131)
        val heatVhal = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.PASSENGER, 4)
        assertEquals(2, (heatVhal as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("VHAL", 0x1540050B, 0x4, 2), transport.writes.last())

        // 若车型 CarPropertyConfig 明确声明 0x1540050B 支持 -3..3，则可写满 3 档
        now += 350L
        transport.vhalBounds[0x1540050B to 0x1] = XingruiVehicleActuator.Bounds(-3f, 3f)
        val heat3 = actuator.setSeatHeating(XingruiVehicleActuator.SeatZone.DRIVER, 3)
        assertEquals(3, (heat3 as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("VHAL", 0x1540050B, 0x1, 3), transport.writes.last())

        // 车窗/天窗/遮阳帘 0..100% 硬限幅
        val winRes = actuator.setWindowOrRoofPosition(XingruiVehicleActuator.WindowZone.SUNROOF, 140)
        assertEquals(100, (winRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("AdaptAPI", 322964416, 65536, 100), transport.writes.last())

        val shadeRes = actuator.setWindowOrRoofPosition(XingruiVehicleActuator.WindowZone.SUNSHADE, -20)
        assertEquals(0, (shadeRes as XingruiVehicleActuator.ActuatorResult.Applied).clampedValue)
        assertEquals(RecordedWrite("AdaptAPI", 322964416, 131072, 0), transport.writes.last())
    }

    @Test
    fun comfortThrottleIsolatesPerActionKeyAndAllowsUrgentResetOnShutdown() {
        var now = 5_000L
        val transport = FakeTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })

        // 同动作 299ms 内必须防抖
        assertTrue(actuator.setFanSpeed(2).isApplied)
        now += 299L
        val throttled = actuator.setFanSpeed(3)
        assertTrue(throttled is XingruiVehicleActuator.ActuatorResult.Throttled)

        // 不同动作（温度 / 吹风方向 / 雾灯）互不阻塞
        assertTrue(actuator.setFanDirection(XingruiVehicleActuator.FanDirection.WINDSHIELD).isApplied)
        assertTrue(actuator.setFogLightsEnabled(true).isApplied)

        // 刚开雾灯 50ms 遇到 STRMODE 熄火强制复位：urgentReset 必须绕过冷却保证必达关闭
        now += 50L
        val reset = actuator.setFogLightsEnabled(false, urgentReset = true)
        assertTrue(reset.isApplied)
        assertEquals(RecordedWrite("VHAL", 0x11400E12, 0, 0), transport.writes.last())

        // 满 300ms 后常规风量放行
        now += 1L
        assertTrue(actuator.setFanSpeed(4).isApplied)

        // 关闭执行器后一切写入一律拒写
        actuator.close()
        assertTrue(actuator.setFanSpeed(5) is XingruiVehicleActuator.ActuatorResult.Rejected)
    }

    @Test
    fun acDualChannelPrefersVhal0x15200505AndFallsBackToAdaptApi() {
        var now = 1_000L
        val transport = FakeTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })

        assertTrue(actuator.setAcEnabled(true).isApplied)
        assertEquals(RecordedWrite("VHAL", 0x15200505, 0x75, true), transport.writes.last())

        now += 350L
        transport.failVhalIds.add(0x15200505)
        assertTrue(actuator.setAcEnabled(false).isApplied)
        assertEquals(RecordedWrite("AdaptAPI", 354419976, 117, false), transport.writes.last())
    }

    @Test
    fun unverifiedDefaultDriveModeStrictlyBlocksVhal0x2140A595Write() {
        var now = 40_000L
        val transport = FakeTransport()
        // 默认 DriveModeCalibration.DEFAULT 的 verifiedOnVehicle == false
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })
        assertFalse(actuator.currentDriveModeCalibration().verifiedOnVehicle)

        // 1) 后台自动恢复 (allowSettingsFallback=false)：静默拦截，0 写入、0 弹设置
        val bgRes = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.SPORT, allowSettingsFallback = false)
        assertTrue(bgRes is XingruiVehicleActuator.ActuatorResult.Rejected)
        assertTrue(transport.writes.none { it.id == 0x2140A595 })
        assertEquals(0, transport.fallbackLaunchCount)

        // 2) 手动点按 (allowSettingsFallback=true)：严禁写 0x2140A595，直接拉起原车设置兜底
        val manualRes = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.SPORT, allowSettingsFallback = true)
        assertTrue(manualRes is XingruiVehicleActuator.ActuatorResult.FallbackLaunched)
        assertTrue(transport.writes.none { it.id == 0x2140A595 })
        assertEquals(1, transport.fallbackLaunchCount)
    }

    @Test
    fun driveModeDetectsUnignitedSt3OfflineAndFrontSyncSplitsToDriverAndPassenger() {
        var now = 30_000L
        val transport = FakeTransport()
        val verifiedCalib = XingruiVehicleActuator.DriveModeCalibration.DEFAULT.copy(verifiedOnVehicle = true)
        val actuator = XingruiVehicleActuator(
            transport,
            nowMillis = { now },
            initialDriveModeCalibration = verifiedCalib,
        )

        // 1) 实车未点火 ACC 通电时 0x2140A595 报 st=3 (STATUS_ERROR)：
        //    a) 后台自动点火恢复 (allowSettingsFallback=false) 绝不抢屏弹设置，且不占 1s 节流槽；
        transport.vhalIntStatusMap[0x2140A595 to 0] = 1 to 3
        val bgOfflineRes = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.SPORT, allowSettingsFallback = false)
        assertTrue(bgOfflineRes is XingruiVehicleActuator.ActuatorResult.Failed)
        assertEquals(0, transport.fallbackLaunchCount)

        //    b) 用户手动点击切换 (allowSettingsFallback=true) 不得假报成功，立即拉起原车设置兜底
        val offlineRes = actuator.setDriveMode(XingruiVehicleActuator.DriveMode.SPORT, allowSettingsFallback = true)
        assertTrue(offlineRes is XingruiVehicleActuator.ActuatorResult.FallbackLaunched)
        assertEquals(1, transport.fallbackLaunchCount)
        assertTrue(transport.writes.none { it.id == 0x2140A595 })

        // 2) 双区空调 FRONT_SYNC 自动拆写主驾 area=1 与副驾 area=4，规避实车 area=5 不支持
        val syncTemp = actuator.setHvacTemperature(XingruiVehicleActuator.HvacTempZone.FRONT_SYNC, 24.0f)
        assertTrue(syncTemp.isApplied)
        val tempAreas = transport.writes.filter { it.id == 358614275 }.map { it.area }
        assertEquals(listOf(1, 4), tempAreas)
    }
}
