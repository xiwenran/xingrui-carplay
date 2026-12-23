package com.shilapi.xcertplay.xingrui.vision

import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BdstarEvsAndBlindSpotTest {

    @Before
    fun resetBridgeState() {
        BdstarAvmBridge.resetOem360TriggerStateForTest()
    }

    // ==================== 1. bdstar.render.engine 协议编码、四路 UV 矫正与断流自愈 ====================

    @Test
    fun cStringEncoderProducesExact4ByteAlignedLittleEndianWords() {
        val dvr = BdstarEvsSurfaceClient.encodeCStringBytes("dvr")
        val avm = BdstarEvsSurfaceClient.encodeCStringBytes("avm")
        assertArrayEquals(byteArrayOf(0x64, 0x76, 0x72, 0x00), dvr)
        assertArrayEquals(byteArrayOf(0x61, 0x76, 0x6D, 0x00), avm)

        // 核对小端 uint32：dvr = 0x00727664, avm = 0x006D7661
        assertEquals(0x00727664, toLittleEndianInt(dvr))
        assertEquals(0x006D7661, toLittleEndianInt(avm))

        // 4 字节整倍数长度字符串需补足 NUL 后对齐到 8 字节
        val fourChar = BdstarEvsSurfaceClient.encodeCStringBytes("abcd")
        assertEquals(8, fourChar.size)
        assertArrayEquals(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 'd'.code.toByte(), 0, 0, 0, 0), fourChar)
    }

    @Test
    fun quadUvRectsAndFrontMirrorShaderMatchReSpec() {
        assertEquals(BdstarEvsSurfaceClient.UvRect(0.0f, 0.5f, 0.5f, 1.0f), BdstarEvsSurfaceClient.SOURCE_FRONT)
        assertEquals(BdstarEvsSurfaceClient.UvRect(0.5f, 0.5f, 1.0f, 1.0f), BdstarEvsSurfaceClient.SOURCE_REAR)
        assertEquals(BdstarEvsSurfaceClient.UvRect(0.5f, 0.0f, 0.0f, 0.5f), BdstarEvsSurfaceClient.SOURCE_LEFT)
        assertEquals(BdstarEvsSurfaceClient.UvRect(1.0f, 0.0f, 0.5f, 0.5f), BdstarEvsSurfaceClient.SOURCE_RIGHT)

        val quadTiles = BdstarEvsSurfaceClient.tilesForMode(EvsCameraViewMode.QUAD_ALL)
        assertEquals(4, quadTiles.size)
        assertEquals(
            listOf(EvsCameraViewMode.FRONT, EvsCameraViewMode.REAR, EvsCameraViewMode.LEFT, EvsCameraViewMode.RIGHT),
            quadTiles.map { it.camera },
        )

        val leftOnly = BdstarEvsSurfaceClient.tilesForMode(EvsCameraViewMode.LEFT)
        assertEquals(1, leftOnly.size)
        val (verts, uvs) = BdstarEvsSurfaceClient.buildVertexAndUvQuad(leftOnly.first())
        // 全画布 NDC: BL(-1,-1), BR(1,-1), TL(-1,1), TR(1,1)
        assertArrayEquals(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f), verts, 0.0001f)
        // LEFT UV 水平翻转矫正: left=0.5 > right=0.0
        assertArrayEquals(floatArrayOf(0.5f, 0.0f, 0.0f, 0.0f, 0.5f, 0.5f, 0.0f, 0.5f), uvs, 0.0001f)

        // 核验片元着色器包含 OES 扩展与前视象限水平镜像矫正
        val frag = BdstarEvsSurfaceClient.EVS_FRAGMENT_SHADER
        assertTrue(frag.contains("#extension GL_OES_EGL_image_external : require"))
        assertTrue(frag.contains("coord.x = 0.5 - coord.x"))
        assertTrue(frag.contains("samplerExternalOES"))
    }

    @Test
    fun inputRecoveryTrackerRespectsBackoffStallTimeoutAndAvmPriorityGate() {
        val tracker = BdstarEvsSurfaceClient.InputRecoveryTracker()

        // 初始首帧未到，mayAttach=false（原车 360 占用）时严禁重绑
        assertFalse(tracker.shouldAttemptAttach(nowMs = 1_000L, mayAttach = false))
        assertTrue(tracker.shouldAttemptAttach(nowMs = 1_000L, mayAttach = true))

        // 指数退避：1s -> 2s -> 4s -> 8s -> 12s 封顶
        tracker.markAttachAttempted(1_000L)
        assertEquals(2_000L, tracker.currentRetryDelayMs)
        assertFalse(tracker.shouldAttemptAttach(nowMs = 2_999L, mayAttach = true))
        assertTrue(tracker.shouldAttemptAttach(nowMs = 3_000L, mayAttach = true))

        tracker.markAttachAttempted(3_000L)
        assertEquals(4_000L, tracker.currentRetryDelayMs)
        tracker.markAttachAttempted(7_000L)
        assertEquals(8_000L, tracker.currentRetryDelayMs)
        tracker.markAttachAttempted(15_000L)
        assertEquals(12_000L, tracker.currentRetryDelayMs)

        // 收到单调递增帧时间戳后，流在线且重置退避
        assertTrue(tracker.onFrameTimestamp(nowMs = 16_000L, frameTimestampNs = 100_000L))
        assertEquals(1_000L, tracker.currentRetryDelayMs)
        assertFalse(tracker.isStalled(nowMs = 21_999L))
        // 重复脏时间戳帧被过滤
        assertFalse(tracker.onFrameTimestamp(nowMs = 16_050L, frameTimestampNs = 100_000L))
        // 超过 6000ms 无新帧判定断流
        assertTrue(tracker.isStalled(nowMs = 22_000L))
    }

    // ==================== 2. 低速转向补盲与原车 360 零冲突避让状态机 ====================

    @Test
    fun turnBlindSpotHandlesIdleValue2HazardSuppressionSpeedGateAnd1800msHold() {
        var now = 10_000L
        val ctrl = TurnBlindSpotController(nowMillis = { now })

        // 1) 实车静止值 0x2140209C=2 / 0x2140209D=2 绝不能误触发（严禁用 !=0）
        ctrl.onVendorLampLeft(2)
        ctrl.onVendorLampRight(2)
        assertFalse(ctrl.state.value.visible)
        assertEquals(TurnBlindSpotController.BlindSpotSide.NONE, ctrl.state.value.activeSide)

        // 1.5) 未收到任何车速样本前打灯 -> 必须因 SPEED_UNKNOWN 抑制，严禁假定 0 km/h 盲放行
        val unverifiedSpeed = ctrl.onVendorLampLeft(1)
        assertFalse(unverifiedSpeed.visible)
        assertEquals(TurnBlindSpotController.SuppressionReason.SPEED_UNKNOWN, unverifiedSpeed.suppressionReason)
        ctrl.onVendorLampLeft(2)

        // 2) 低速（吉利 Vendor 0x2140A258: 320 * 0.05625 = 18.0 km/h < 35）打左灯 (==1) -> 弹出左视
        ctrl.onVendorSpeedCallback(320)
        assertEquals(18.0f, ctrl.state.value.currentSpeedKmh, 0.01f)
        val leftOn = ctrl.onVendorLampLeft(1)
        assertTrue(leftOn.visible)
        assertEquals(TurnBlindSpotController.BlindSpotSide.LEFT, leftOn.activeSide)
        assertEquals(EvsCameraViewMode.LEFT, leftOn.recommendedCameraMode)
        assertFalse(leftOn.isHoldingAfterLampOff)

        // 3) 转向灯闪烁灭拍（变为 2）-> 进入 1800ms 防闪烁保持窗口
        now += 300L
        val lampOff = ctrl.onVendorLampLeft(2)
        assertTrue(lampOff.visible)
        assertTrue(lampOff.isHoldingAfterLampOff)
        assertEquals(1_800L, lampOff.holdRemainingMs)

        now += 1_799L
        val stillHolding = ctrl.tick()
        assertTrue(stillHolding.visible)
        assertEquals(1L, stillHolding.holdRemainingMs)

        now += 1L
        val expired = ctrl.tick()
        assertFalse(expired.visible)
        assertEquals(TurnBlindSpotController.BlindSpotSide.NONE, expired.activeSide)

        // 4) 标准 0x11400408 E02 反序兼容（2=左, 1=右, 3=双闪）
        now += 500L
        val stdRight = ctrl.onStandardTurnSignal(1)
        assertTrue(stdRight.visible)
        assertEquals(TurnBlindSpotController.BlindSpotSide.RIGHT, stdRight.activeSide)
        assertEquals(EvsCameraViewMode.RIGHT, stdRight.recommendedCameraMode)

        // 5) 双闪抑制：标准 ==3 立即隐藏，关闭后 1200ms 冷却期内不误弹
        now += 200L
        val hazardStd = ctrl.onStandardTurnSignal(3)
        assertFalse(hazardStd.visible)
        assertEquals(TurnBlindSpotController.SuppressionReason.HAZARD_ACTIVE, hazardStd.suppressionReason)

        now += 200L
        ctrl.onStandardTurnSignal(0)
        assertFalse(ctrl.onVendorLampLeft(1).visible) // 仍在双闪冷却期内

        now += 1_200L
        assertTrue(ctrl.tick().visible) // 冷却期满，单侧左灯正常恢复

        // 6) 左右 Vendor 同时 ==1 双闪抑制
        now += 100L
        val hazardDual = ctrl.onVendorLampRight(1)
        assertFalse(hazardDual.visible)
        assertEquals(TurnBlindSpotController.SuppressionReason.HAZARD_ACTIVE, hazardDual.suppressionReason)

        // 7) 车速门禁：< 35 km/h 触发，>= 35 km/h 抑制
        ctrl.onVendorLampLeft(2)
        ctrl.onVendorLampRight(2)
        now += 1_500L
        ctrl.onVendorSpeedCallback(622) // 622 * 0.05625 = 34.9875 < 35
        assertTrue(ctrl.onVendorLampRight(1).visible)

        ctrl.onVendorSpeedCallback(623) // 623 * 0.05625 = 35.04375 >= 35
        assertFalse(ctrl.state.value.visible)
        assertEquals(TurnBlindSpotController.SuppressionReason.SPEED_TOO_HIGH, ctrl.state.value.suppressionReason)
    }

    @Test
    fun turnBlindSpotYieldsToOemAvmReverse1200msHysteresisAndStrShutdown() {
        var now = 20_000L
        val ctrl = TurnBlindSpotController(nowMillis = { now })
        ctrl.onStandardSpeedKmh(10f)
        assertTrue(ctrl.onVendorLampLeft(1).visible)
        assertTrue(ctrl.state.value.mayAttachEvsStream)

        // 1) 0x2140A654 == 3 原车全屏 360 打开 -> 立即隐藏且暂停重绑
        val oemOpen = ctrl.onAvmDisplaySwitchChanged(3)
        assertFalse(oemOpen.visible)
        assertTrue(oemOpen.oemAvmConflictActive)
        assertFalse(oemOpen.mayAttachEvsStream)
        assertEquals(TurnBlindSpotController.SuppressionReason.OEM_AVM_ACTIVE, oemOpen.suppressionReason)

        // 关闭 0x2140A654 == 4 恢复空闲
        val oemClosed = ctrl.onAvmDisplaySwitchChanged(4)
        assertTrue(oemClosed.visible)
        assertTrue(oemClosed.mayAttachEvsStream)

        // 2) 回调 0x2140A668 == 1 原车 360 显示中 -> 立即隐藏且暂停重绑；回调 3 恢复空闲
        assertFalse(ctrl.onAvmShowModeCallback(1).visible)
        assertFalse(ctrl.state.value.mayAttachEvsStream)
        assertTrue(ctrl.onAvmShowModeCallback(3).visible)
        assertTrue(ctrl.state.value.mayAttachEvsStream)

        // 3) 挂 R 档 -> 立即避让；退 R 档后维持 1200ms 迟滞
        ctrl.onGearChanged(TurnBlindSpotController.GEAR_REVERSE)
        assertFalse(ctrl.state.value.visible)
        assertFalse(ctrl.state.value.mayAttachEvsStream)
        assertEquals(TurnBlindSpotController.SuppressionReason.REVERSE_GEAR_HOLD, ctrl.state.value.suppressionReason)

        now += 500L
        ctrl.onGearChanged(TurnBlindSpotController.GEAR_DRIVE)
        assertFalse("退 R 档刚过 0ms 应在 1200ms 迟滞保护期", ctrl.state.value.mayAttachEvsStream)
        now += 1_199L
        assertFalse("退 R 档 1199ms 仍在迟滞保护期", ctrl.tick().mayAttachEvsStream)
        now += 1L
        val afterHysteresis = ctrl.tick()
        assertTrue("退 R 档满 1200ms 恢复允许重绑", afterHysteresis.mayAttachEvsStream)
        assertTrue(afterHysteresis.visible)

        // 4) STRMODE 熄火断电 -> 立即隐藏并禁止重绑
        val shut = ctrl.onStrSleepShutdown()
        assertFalse(shut.visible)
        assertFalse(shut.mayAttachEvsStream)
        assertEquals(TurnBlindSpotController.SuppressionReason.STR_SHUTDOWN, shut.suppressionReason)
    }

    // ==================== 3. 官方安全闸全屏 360 唤起（<30km/h、>=500ms 防抖、EAS 优先 + <15km/h VHAL 白名单 + 成对复位） ====================

    private class FakeTransport : XingruiVehicleActuator.VehicleActuatorTransport {
        val vhalWrites = mutableListOf<Triple<Int, Int, Int>>()
        override fun writeAdaptInt(functionId: Int, area: Int, value: Int) =
            XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
        override fun writeAdaptFloat(functionId: Int, area: Int, value: Float) =
            XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
        override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean) =
            XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
        override fun writeVhalInt(propertyId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
            vhalWrites += Triple(propertyId, area, value)
            return XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        }
        override fun writeVhalFloat(propertyId: Int, area: Int, value: Float) =
            XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean) =
            XingruiVehicleActuator.WriteAttempt(true, "VHAL")
        override fun launchCarDriveModeSettingsFallback(): Boolean = true
        override fun close() = Unit
    }

    @Test
    fun requestOemFullscreen360EnforcesSpeedGatesCooldownEasPriorityAndPairedReset() {
        var now = 5_000L
        val transport = FakeTransport()
        val actuator = XingruiVehicleActuator(transport, nowMillis = { now })

        var easOpenAvailable = true
        var easOpenCalls = 0
        var easCloseCalls = 0
        val gateway = object : BdstarAvmBridge.OemAvmGateway {
            override fun callEasOpenAvm(): Boolean {
                easOpenCalls++
                return easOpenAvailable
            }
            override fun callEasCloseAvm(): Boolean {
                easCloseCalls++
                return easOpenAvailable
            }
            override fun launchParkingActivity(): Boolean = false
        }

        // 1) >= 30 km/h 强制拦截
        val highSpeed = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 30.0f,
            actuator = actuator,
            gateway = gateway,
            nowMillis = { now },
        )
        assertFalse(highSpeed.triggered)
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.BLOCKED, highSpeed.channel)
        assertEquals(0, easOpenCalls)
        assertTrue(transport.vhalWrites.isEmpty())

        // 2) < 30 km/h 优先走 EAS AvmAPI.openAvm
        val viaEas = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 22.0f,
            actuator = actuator,
            gateway = gateway,
            nowMillis = { now },
        )
        assertTrue(viaEas.triggered)
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.EAS_AVM_API, viaEas.channel)
        assertTrue(BdstarAvmBridge.isOem360OpenedByApp)
        assertTrue(transport.vhalWrites.isEmpty())

        // 3) < 500ms 防抖拦截
        now += 499L
        val throttled = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 10.0f,
            actuator = actuator,
            gateway = gateway,
            nowMillis = { now },
        )
        assertFalse(throttled.triggered)
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.BLOCKED, throttled.channel)

        // 成对退出调用 EAS closeAvm
        assertTrue(BdstarAvmBridge.closeOemFullscreen360IfOpenedByApp(actuator, gateway))
        assertEquals(1, easCloseCalls)
        assertFalse(BdstarAvmBridge.isOem360OpenedByApp)
        // 未开启时再次调用复位不得误发关闭
        assertFalse(BdstarAvmBridge.closeOemFullscreen360IfOpenedByApp(actuator, gateway))
        assertEquals(1, easCloseCalls)

        // 4) EAS 不可达且 15..30 km/h：禁止兜底写 0x2140A654=3
        now += 600L
        easOpenAvailable = false
        val blockedMidSpeed = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 15.0f,
            actuator = actuator,
            gateway = gateway,
            nowMillis = { now },
        )
        assertFalse(blockedMidSpeed.triggered)
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.BLOCKED, blockedMidSpeed.channel)
        assertTrue(transport.vhalWrites.isEmpty())

        // 5) EAS 不可达且 < 15 km/h：经白名单写 0x2140A654 = 3，随后 STRMODE 50ms 内成对写 4 复位
        now += 600L
        val viaVhal = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 8.0f,
            actuator = actuator,
            gateway = gateway,
            nowMillis = { now },
        )
        assertTrue(viaVhal.triggered)
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.VHAL_LOW_SPEED_FALLBACK, viaVhal.channel)
        assertEquals(Triple(0x2140A654, 0, 3), transport.vhalWrites.last())

        now += 50L
        assertTrue(BdstarAvmBridge.closeOemFullscreen360IfOpenedByApp(actuator, gateway, urgentReset = true))
        assertEquals(Triple(0x2140A654, 0, 4), transport.vhalWrites.last())
        assertFalse(BdstarAvmBridge.isOem360OpenedByApp)
    }

    @Test
    fun decodeGeelyVendorSpeedFiltersOutOfRangeValues() {
        assertNull(TurnBlindSpotController.decodeGeelyVendorSpeedKmh(-1))
        assertEquals(0.0f, TurnBlindSpotController.decodeGeelyVendorSpeedKmh(0) ?: -1f, 0.001f)
        assertEquals(18.0f, TurnBlindSpotController.decodeGeelyVendorSpeedKmh(320) ?: -1f, 0.001f)
        assertNull(TurnBlindSpotController.decodeGeelyVendorSpeedKmh(5000)) // 281.25 > 260
    }

    private fun toLittleEndianInt(bytes: ByteArray): Int =
        (bytes[0].toInt() and 0xFF) or
            ((bytes[1].toInt() and 0xFF) shl 8) or
            ((bytes[2].toInt() and 0xFF) shl 16) or
            ((bytes[3].toInt() and 0xFF) shl 24)
}
