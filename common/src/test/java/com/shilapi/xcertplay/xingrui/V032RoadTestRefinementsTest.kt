package com.shilapi.xcertplay.xingrui

import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.media.CarPlayTouchStabilizer
import com.shilapi.xcertplay.xingrui.climate.ClimatePreferences
import com.shilapi.xcertplay.xingrui.climate.InMemoryClimatePreferencesStore
import com.shilapi.xcertplay.xingrui.climate.VehicleGear
import com.shilapi.xcertplay.xingrui.climate.XingruiClimateController
import com.shilapi.xcertplay.xingrui.vhal.SignalRegistry
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import com.shilapi.xcertplay.xingrui.vision.AckermannTrajectoryCalculator
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import com.shilapi.xcertplay.xingrui.vision.FisheyeUndistortShader
import com.shilapi.xcertplay.xingrui.vision.SteeringSignal
import com.shilapi.xcertplay.xingrui.vision.TrajectoryMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V032RoadTestRefinementsTest {

    private class RecordingTransport : XingruiVehicleActuator.VehicleActuatorTransport {
        val adaptIntWrites = mutableListOf<Triple<Int, Int, Int>>()
        val vhalIntWrites = mutableListOf<Triple<Int, Int, Int>>()
        val vhalBoolWrites = mutableListOf<Triple<Int, Int, Boolean>>()
        var engineRpmRaw: Int? = 3228 // 默认怠速 ~807 RPM
        var failArea0DriveMode = false

        override fun writeAdaptInt(functionId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            if (failArea0DriveMode && functionId == 570491136 && area == 0) {
                return XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI", "area0 rejected")
            }
            adaptIntWrites += Triple(functionId, area, value)
            return XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI", "ok")
        }

        override fun writeAdaptFloat(functionId: Int, area: Int, value: Float) =
            XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI", "ok")

        override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean) =
            XingruiVehicleActuator.WriteAttempt(true, "AdaptAPI", "ok")

        override fun writeVhalInt(propertyId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            vhalIntWrites += Triple(propertyId, area, value)
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL", "ok")
        }

        override fun writeVhalFloat(propertyId: Int, area: Int, value: Float) =
            XingruiVehicleActuator.WriteAttempt(true, "VHAL", "ok")

        override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
            vhalBoolWrites += Triple(propertyId, area, value)
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL", "ok")
        }

        override fun readVhalIntWithStatus(propertyId: Int, area: Int): Pair<Int?, Int?>? {
            if (propertyId == XingruiVehicleActuator.VHAL_ENGINE_RPM_VENDOR) {
                return engineRpmRaw?.let { it to 3 } // 实车 Vendor VHAL st 恒为 3
            }
            return null
        }

        override fun launchCarDriveModeSettingsFallback(): Boolean = false
        override fun close() = Unit
    }

    @Test
    fun verifiedE02AdaptDriveModeWritesOfficial570491136NeverTouches0x2140A595AndWaitsForEngineRpm() {
        val spec = SignalRegistry.byKey("drive_mode_select_e02")
        assertNotNull(spec)
        assertEquals(570491136, spec!!.adaptApiId)

        var now = 10_000L
        val transport = RecordingTransport()
        val store = InMemoryClimatePreferencesStore(
            ClimatePreferences(
                preferredDriveMode = XingruiVehicleActuator.DriveMode.SPORT,
                autoRestoreDriveModeOnIgnition = true,
                driveModeCalibration = XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT,
            ),
        )
        val actuator = XingruiVehicleActuator(
            transport = transport,
            nowMillis = { now },
            initialDriveModeCalibration = XingruiVehicleActuator.DriveModeCalibration.VERIFIED_E02_ADAPT,
        )
        val climate = XingruiClimateController(
            actuator = actuator,
            prefsStore = store,
            nowMillis = { now },
        )

        // 1) 刚通 ACC 电未启动发动机（0 RPM）：静默推迟，不消耗点火周期名额，且严禁写 0x2140A595
        transport.engineRpmRaw = 0
        val accRes = climate.onVehicleIgnitionOn()
        assertTrue(accRes is XingruiVehicleActuator.ActuatorResult.Failed)
        assertTrue(transport.adaptIntWrites.isEmpty())
        assertTrue(transport.vhalIntWrites.none { it.first == 0x2140A595 })

        // 2) 踩刹车启动发动机（怠速 3228 -> 807 RPM，即使 st=3 也能正常触发点火单次恢复至运动 570491139）
        transport.engineRpmRaw = 3228
        val ignRes = climate.onVehicleIgnitionOn()
        assertTrue(ignRes is XingruiVehicleActuator.ActuatorResult.Applied)
        assertEquals(listOf(Triple(570491136, 0, 570491139)), transport.adaptIntWrites)
        assertEquals(XingruiVehicleActuator.DriveMode.SPORT, climate.state.value.driveMode)
        assertTrue("Must never write unverified VHAL 0x2140A595", transport.vhalIntWrites.none { it.first == 0x2140A595 })

        // 3) 同一电源周期重复收到 RPM 回调不会二次重复刷写
        now += 2_000L
        assertEquals(null, climate.onVehicleIgnitionOn())
        assertEquals(1, transport.adaptIntWrites.size)

        // 4) 手动切换全部 4 档官方枚举（含 area=0 失败时回退 area=1）+ >=1000ms 防抖
        now += 1_500L
        transport.failArea0DriveMode = true
        assertTrue(climate.selectDriveMode(XingruiVehicleActuator.DriveMode.ECO).isApplied)
        assertEquals(Triple(570491136, 1, 570491137), transport.adaptIntWrites.last())

        now += 500L
        assertTrue(climate.selectDriveMode(XingruiVehicleActuator.DriveMode.SMART) is XingruiVehicleActuator.ActuatorResult.Throttled)

        now += 600L
        transport.failArea0DriveMode = false
        assertTrue(climate.selectDriveMode(XingruiVehicleActuator.DriveMode.SMART).isApplied)
        assertEquals(Triple(570491136, 0, 570491201), transport.adaptIntWrites.last())
    }

    @Test
    fun manualOuterRecirculationOnOemBarLocksOverrideAndNeverAutoReEnablesInnerRecirc() {
        var now = 50_000L
        val transport = RecordingTransport()
        val climate = XingruiClimateController(
            actuator = XingruiVehicleActuator(transport, nowMillis = { now }),
            prefsStore = InMemoryClimatePreferencesStore(ClimatePreferences(autoRecircStrategyEnabled = true)),
            nowMillis = { now },
        )

        // 1) 挂 D 档低速 12 km/h 跟车 -> 首次自动切内循环 (code=2)
        climate.onGearChanged(VehicleGear.DRIVE)
        climate.onVehicleSpeedChanged(12f)
        assertEquals(XingruiVehicleActuator.RecirculationMode.INNER, climate.state.value.recirculationMode)
        val writesBeforeManual = transport.adaptIntWrites.count { it.first == 269764096 }

        // 2) 2 秒后（超过 1.5s 本地乐观防抖窗），车主在原车底栏手动关闭内循环（回传 OUTER code=3）
        now += 2_000L
        val synced = climate.applyVehicleHvacFeedback(
            recircCode = XingruiVehicleActuator.RecirculationMode.OUTER.e02Code,
        )
        assertTrue(synced)
        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, climate.state.value.recirculationMode)

        // 3) 随后持续收到低速 8 km/h、5 km/h 甚至临时挂 P 档再挂回 D 档起步：绝不自动把内循环抢开！
        now += 1_000L
        climate.onVehicleSpeedChanged(8f)
        now += 1_000L
        climate.onGearChanged(VehicleGear.PARK)
        now += 1_000L
        climate.onGearChanged(VehicleGear.DRIVE)
        now += 1_000L
        climate.onVehicleSpeedChanged(5f)

        assertEquals(XingruiVehicleActuator.RecirculationMode.OUTER, climate.state.value.recirculationMode)
        assertEquals(
            "Manual turn-off of inner recirculation must never be overridden by auto traffic logic",
            writesBeforeManual,
            transport.adaptIntWrites.count { it.first == 269764096 },
        )
    }

    @Test
    fun zeroHoldDefaultTouchStabilizerDispatchesSingleFingerSwipeWithZeroLatency() {
        assertEquals(0L, CarPlayTouchStabilizer.DEFAULT_MULTI_FINGER_HOLD_MS)
        val stabilizer = CarPlayTouchStabilizer(tapSlopPx = 5f)
        val cDown = AirPlayContact(id = 0, down = true, x = 0.80, y = 0.50)
        val cMove1 = AirPlayContact(id = 0, down = true, x = 0.76, y = 0.50)
        val cMove2 = AirPlayContact(id = 0, down = true, x = 0.70, y = 0.50)

        // 1) 单指按下第 0ms 立即 Emit，零暂扣等待
        val downDecision = stabilizer.process(0, 1, 1536f, 540f, 1_000L, listOf(listOf(cDown)))
        assertTrue(downDecision is CarPlayTouchStabilizer.DispatchDecision.Emit)
        assertEquals(listOf(listOf(cDown)), (downDecision as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)

        // 2) 手指横滑超过 5px 立即线性逐帧发出，无双帧突发堆积
        val moveDecision1 = stabilizer.process(2, 1, 1460f, 540f, 1_016L, listOf(listOf(cMove1)))
        assertEquals(listOf(listOf(cMove1)), (moveDecision1 as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)

        val moveDecision2 = stabilizer.process(2, 1, 1344f, 540f, 1_032L, listOf(listOf(cMove2)))
        assertEquals(listOf(listOf(cMove2)), (moveDecision2 as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)

        // 3) 若中途第 2、3 指落下凑齐三指，立即补发一帧空触点抬起取消，干净交由宿主处理三指手势
        val p1 = AirPlayContact(id = 1, down = true, x = 0.65, y = 0.50)
        val p2 = AirPlayContact(id = 2, down = true, x = 0.60, y = 0.50)
        val threeFingerDecision = stabilizer.process(5, 3, 1344f, 540f, 1_045L, listOf(listOf(cMove2, p1, p2)))
        assertTrue(threeFingerDecision is CarPlayTouchStabilizer.DispatchDecision.Emit)
        assertEquals(listOf(emptyList<AirPlayContact>()), (threeFingerDecision as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)
    }

    @Test
    fun bevSurroundHitTestAndGroundProjectionIsolateAllFourQuadrants() {
        // 1) 左侧 2D 俯视鸟瞰面板点击车头/车尾/左车身/右车身精准命中对应主视角
        assertEquals(EvsCameraViewMode.BEV_FRONT, FisheyeUndistortShader.hitTestBevSector(0.50f, 0.12f))
        assertEquals(EvsCameraViewMode.BEV_REAR, FisheyeUndistortShader.hitTestBevSector(0.50f, 0.88f))
        assertEquals(EvsCameraViewMode.BEV_LEFT, FisheyeUndistortShader.hitTestBevSector(0.10f, 0.50f))
        assertEquals(EvsCameraViewMode.BEV_RIGHT, FisheyeUndistortShader.hitTestBevSector(0.90f, 0.50f))

        // 2) 四路地面逆透视反投影严格限制在各自 0.5x0.5 象限内部，零跨象限串画，且地面越远采样越靠象限上方
        val nearFront = FisheyeUndistortShader.projectBevGroundToCamUvJvm(tx = 0f, ty = 0.05f, qx = 0.0f, qy = 0.0f)
        val farFront = FisheyeUndistortShader.projectBevGroundToCamUvJvm(tx = 0f, ty = 0.95f, qx = 0.0f, qy = 0.0f)
        assertTrue(nearFront.first in 0.004f..0.496f && nearFront.second in 0.004f..0.496f)
        assertTrue(farFront.first in 0.004f..0.496f && farFront.second in 0.004f..0.496f)
        assertTrue("Farther ground ahead must sample higher up (smaller v) in front camera", farFront.second < nearFront.second)

        val rightSide = FisheyeUndistortShader.projectBevGroundToCamUvJvm(tx = -0.8f, ty = 0.5f, qx = 0.5f, qy = 0.5f)
        assertTrue(rightSide.first in 0.504f..0.996f && rightSide.second in 0.504f..0.996f)

        // 3) 侧视大圆平行直边校准 (Plumb-Line Rectification)：
        // 在水平门槛线 y=0.885 处精确追踪实车弯曲车门弧线（中间下沉、两端上翘），将其在屏幕坐标上拉直为平行水平直线
        val sillLeft = FisheyeUndistortShader.projectPaniniRectifiedCamUvJvm(0.08f, 0.885f, 0.5f, 0.5f, isSideCam = true)
        val sillCenter = FisheyeUndistortShader.projectPaniniRectifiedCamUvJvm(0.50f, 0.885f, 0.5f, 0.5f, isSideCam = true)
        val sillRight = FisheyeUndistortShader.projectPaniniRectifiedCamUvJvm(0.92f, 0.885f, 0.5f, 0.5f, isSideCam = true)

        assertTrue(sillLeft.first in 0.504f..0.996f && sillRight.first in 0.504f..0.996f)
        assertTrue("Horizontal ray must map monotonically across side camera", sillLeft.first < sillCenter.first && sillCenter.first < sillRight.first)
        assertTrue(
            "Horizontal output line y=0.885 must trace upward-curving fisheye car sill at both ends to render body edge straight",
            sillCenter.second > sillLeft.second + 0.04f && sillCenter.second > sillRight.second + 0.04f,
        )
    }

    @Test
    fun liveAvmForwardAndReverseTrajectoryGuidesCurveWithSteeringAndHoldSteadyBetweenHeartbeats() {
        val now = 20_000L
        // 1) 方向盘打左 +210° 扶稳 1.8 秒（介于 300ms 与 VhalDeadbandFilter 1500ms 心跳之间）：Live AVM 2500ms 窗口保持动态弯线不闪烁
        val leftGeo = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = +210f, timestampMs = now - 1_800L),
            nowMs = now,
            maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
        )
        assertEquals(TrajectoryMode.DYNAMIC_ACKERMANN, leftGeo.mode)

        val straightGeo = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = 0f, timestampMs = now),
            nowMs = now,
            maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
        )

        // 前视透视主画面：左打方向盘前进，远端轨迹较直行显著向左弯曲，且远端走廊中心位于画布中线左侧
        val straightFarL = AckermannTrajectoryCalculator.projectToLiveAvmPane(straightGeo.innerLeft.last(), 996f, 810f, isForward = true)
        val frontNearL = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftGeo.innerLeft.first(), 996f, 810f, isForward = true)
        val frontFarL = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftGeo.innerLeft.last(), 996f, 810f, isForward = true)
        val frontFarR = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftGeo.innerRight.last(), 996f, 810f, isForward = true)
        assertTrue(frontFarL.x < straightFarL.x && (frontFarL.x + frontFarR.x) * 0.5f < 996f * 0.5f && frontFarL.y < frontNearL.y)

        // 左栏 2D 俯视鸟瞰：前视从车头向上延伸 (far.y < near.y)，后视从车尾向下延伸 (far.y > near.y)
        val bevFrontNear = AckermannTrajectoryCalculator.projectToBevTopDownPane(leftGeo.innerLeft.first(), 576f, 810f, isForward = true)
        val bevFrontFar = AckermannTrajectoryCalculator.projectToBevTopDownPane(leftGeo.innerLeft.last(), 576f, 810f, isForward = true)
        val bevRearNear = AckermannTrajectoryCalculator.projectToBevTopDownPane(leftGeo.innerLeft.first(), 576f, 810f, isForward = false)
        val bevRearFar = AckermannTrajectoryCalculator.projectToBevTopDownPane(leftGeo.innerLeft.last(), 576f, 810f, isForward = false)
        assertTrue(bevFrontFar.y < bevFrontNear.y && bevFrontFar.x < bevFrontNear.x)
        assertTrue(bevRearFar.y > bevRearNear.y && bevRearFar.x < bevRearNear.x)

        // 2) 未收到实时转角（timestamp=0）或超时 >2500ms：诚实退化为静态笔直距离引导线，不绘制假弯线
        val staticGeo = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = 0f, timestampMs = 0L),
            nowMs = now,
            maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
        )
        assertEquals(TrajectoryMode.STATIC_FAILSAFE_CORRIDOR, staticGeo.mode)
    }
}
