package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayControlFactory
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist
import com.shilapi.xcertplay.iap2.message.Iap2ControlMessages
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.iap2.wire.Iap2ParameterList
import com.shilapi.xcertplay.media.CarPlayTouchStabilizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V031TouchAndRouteGuidanceTest {

    @Test
    fun tapSlopSuppressesMicroJitterAndEmitsCleanDownUpOnQuickTap() {
        val stabilizer = CarPlayTouchStabilizer(
            tapSlopPx = 12f,
            breakHoldSlopPx = 24f,
            tapSlopWindowMs = 120L,
            multiFingerHoldWindowMs = 65L,
        )
        val downContact = AirPlayContact(id = 0, down = true, x = 0.25, y = 0.40)

        // 1) 单指按下进入 65ms 暂扣观察窗
        val d1 = stabilizer.process(
            actionMasked = 0, // ACTION_DOWN
            pointerCount = 1,
            primaryRawX = 480f,
            primaryRawY = 432f,
            eventTimeMs = 1_000L,
            mappedBatches = listOf(listOf(downContact)),
        )
        assertTrue(d1 is CarPlayTouchStabilizer.DispatchDecision.Held)
        assertEquals(65L, (d1 as CarPlayTouchStabilizer.DispatchDecision.Held).scheduleFlushInMs)

        // 2) 15ms 后发生 4px 微小手指颤动（< 12px tapSlop）：被稳像器吸收，不污染按下原点
        val jitterContact = AirPlayContact(id = 0, down = true, x = 0.253, y = 0.402)
        val d2 = stabilizer.process(
            actionMasked = 2, // ACTION_MOVE
            pointerCount = 1,
            primaryRawX = 483f,
            primaryRawY = 434f,
            eventTimeMs = 1_015L,
            mappedBatches = listOf(listOf(jitterContact)),
        )
        assertTrue(d2 is CarPlayTouchStabilizer.DispatchDecision.Held)

        // 3) 40ms 时快速抬手点击 App 图标：立即按序发出原位 DOWN + 原位 UP，0 丢失、0 偏移
        val upJittered = AirPlayContact(id = 0, down = false, x = 0.253, y = 0.402)
        val d3 = stabilizer.process(
            actionMasked = 1, // ACTION_UP
            pointerCount = 1,
            primaryRawX = 483f,
            primaryRawY = 434f,
            eventTimeMs = 1_040L,
            mappedBatches = listOf(listOf(upJittered)),
        )
        assertTrue(d3 is CarPlayTouchStabilizer.DispatchDecision.Emit)
        val emitted = (d3 as CarPlayTouchStabilizer.DispatchDecision.Emit).batches
        assertEquals(2, emitted.size)
        assertTrue(emitted[0].single().down)
        assertEquals(0.25, emitted[0].single().x, 1e-6)
        assertFalse(emitted[1].single().down)
        assertEquals(0.25, emitted[1].single().x, 1e-6)
    }

    @Test
    fun threeFingerLandingWithin65msCapturesCleanlyWithZeroLeakedMapFrames() {
        val stabilizer = CarPlayTouchStabilizer(
            tapSlopPx = 10f,
            multiFingerHoldWindowMs = 65L,
        )
        val p0 = AirPlayContact(id = 0, down = true, x = 0.50, y = 0.50)
        val p1 = AirPlayContact(id = 1, down = true, x = 0.55, y = 0.50)
        val p2 = AirPlayContact(id = 2, down = true, x = 0.60, y = 0.50)

        // 第 1 指落下
        val step1 = stabilizer.process(0, 1, 960f, 540f, 2_000L, listOf(listOf(p0)))
        assertTrue(step1 is CarPlayTouchStabilizer.DispatchDecision.Held)

        // 18ms 后第 2 指落下（仍在 65ms 观察窗内，继续暂扣）
        val step2 = stabilizer.process(5, 2, 960f, 540f, 2_018L, listOf(listOf(p0, p1)))
        assertTrue(step2 is CarPlayTouchStabilizer.DispatchDecision.Held)

        // 36ms 后第 3 指落齐：直接返回 CapturedThreeFinger，前两指包被彻底丢弃，高德地图 0 像素误拖
        val step3 = stabilizer.process(5, 3, 960f, 540f, 2_036L, listOf(listOf(p0, p1, p2)))
        assertEquals(CarPlayTouchStabilizer.DispatchDecision.CapturedThreeFinger, step3)
        assertFalse(stabilizer.isHolding)
        assertTrue(stabilizer.flushPendingHold(2_100L).isEmpty())
    }

    @Test
    fun fastSingleFingerFlickBreaksHoldImmediatelyPreservingTwoPointVelocity() {
        val stabilizer = CarPlayTouchStabilizer(
            tapSlopPx = 10f,
            breakHoldSlopPx = 20f,
            multiFingerHoldWindowMs = 65L,
        )
        val c0 = AirPlayContact(id = 0, down = true, x = 0.70, y = 0.50)
        val c1 = AirPlayContact(id = 0, down = true, x = 0.62, y = 0.50)
        val c2 = AirPlayContact(id = 0, down = true, x = 0.52, y = 0.50)

        assertTrue(stabilizer.process(0, 1, 1344f, 540f, 3_000L, listOf(listOf(c0))) is CarPlayTouchStabilizer.DispatchDecision.Held)

        // 22ms 内横滑 150px（远超 20px breakHoldSlopPx）：立即解除暂扣并按序发出 c0 + c1
        val flick1 = stabilizer.process(2, 1, 1190f, 540f, 3_022L, listOf(listOf(c1)))
        assertTrue(flick1 is CarPlayTouchStabilizer.DispatchDecision.Emit)
        assertEquals(listOf(listOf(c0), listOf(c1)), (flick1 as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)

        // 后续滑动帧直接直通最新帧，供 TouchCoalescingQueue 维护 2 点测速滑页速度
        val flick2 = stabilizer.process(2, 1, 998f, 540f, 3_038L, listOf(listOf(c2)))
        assertEquals(listOf(listOf(c2)), (flick2 as CarPlayTouchStabilizer.DispatchDecision.Emit).batches)
    }

    @Test
    fun routeGuidanceDisplayComponentAdvertisesGroup30And5200ComponentIdAndStripsOn1D03Reject() {
        val enabledCfg = Iap2IdentificationConfig(
            name = "xcertplay",
            modelIdentifier = "IHU623G",
            manufacturer = "Geely",
            serialNumber = "xr01",
            firmwareVersion = "1.0",
            hardwareVersion = "1.0",
            carPlayUsbInterfaceNumber = 3,
            routeGuidanceDisplayEnabled = true,
            routeGuidanceComponentId = 0x0F0E,
            routeGuidanceDisplayName = "DashboardMapDisplay",
        )

        val identFrame = Iap2IdentificationClient.identificationInformation(enabledCfg)
        val topParams = Iap2ParameterList.parse(identFrame.payload).asList()

        // MessagesReceivedFromDevice (id=7) 包含 0x5201, 0x5202 与新增的 0x5204 LaneGuidance
        val receivedIds = u16Values(topParams.single { it.id == 7 }.payload)
        assertTrue(0x5201 in receivedIds)
        assertTrue(0x5202 in receivedIds)
        assertTrue(0x5204 in receivedIds)

        // RouteGuidanceDisplayComponent (group id=30) 编码正确
        val rgGroup = topParams.firstOrNull { it.id == 30 }
        assertNotNull(rgGroup)
        val rgSub = Iap2ParameterList.parse(rgGroup!!.payload).asList()
        assertEquals(0x0F0E, ((rgSub.single { it.id == 0 }.payload[0].toInt() and 0xff) shl 8) or (rgSub.single { it.id == 0 }.payload[1].toInt() and 0xff))
        assertEquals("DashboardMapDisplay\u0000", rgSub.single { it.id == 1 }.payload.decodeToString())

        // 0x5200 StartRouteGuidanceUpdates 携带 componentID=0x0F0E + void(1..3)
        val subsWithRg = Iap2ControlMessages.subscriptions(routeGuidanceComponentId = 0x0F0E)
        val f5200 = subsWithRg.single { it.messageId == 0x5200 }
        val p5200 = Iap2ParameterList.parse(f5200.payload).asList()
        assertEquals(listOf(0, 1, 2, 3), p5200.map { it.id })

        // 默认 null 时保持空 payload，不破坏既有 LIVI 向量
        val subsLegacy = Iap2ControlMessages.subscriptions()
        assertEquals(0, subsLegacy.single { it.messageId == 0x5200 }.payload.size)

        // 真机模拟：首次 0x1D01 遭 iPhone 返回 0x1D03 拒绝参数 30，客户端自动剥离并在下一次 0x1D00 握手成功
        var identAttempts = 0
        val phone = ScriptedIap2Phone(
            linkConfig = Iap2LinkConfig(maxOutgoing = 4),
            initiateSynchronization = true,
            onLinkUp = { send(Iap2Messages.buildRaw(0x1D00) {}) },
            onFrame = { frame ->
                if (frame.messageId == 0x1D01) {
                    identAttempts++
                    val params = Iap2ParameterList.parse(frame.payload).asList()
                    if (identAttempts == 1) {
                        assertNotNull(params.firstOrNull { it.id == 30 })
                        send(Iap2Messages.buildRaw(0x1D03) { void(30) })
                        send(Iap2Messages.buildRaw(0x1D00) {})
                    } else {
                        assertNull(params.firstOrNull { it.id == 30 })
                        send(Iap2Messages.buildRaw(0x1D02) {})
                    }
                }
            },
        ).start()

        val acceptedCfg = Iap2Session.openWireless(phone.accessoryStream, "rg-test") {}.use { session ->
            Iap2IdentificationClient(session).identify(enabledCfg, timeoutMillis = 4_000L)
        }
        phone.join(3_000L)
        assertEquals(2, identAttempts)
        assertFalse(acceptedCfg.routeGuidanceDisplayEnabled)
    }

    @Test
    fun airPlayInfoBeforeSetupBindsAltScreenClusterUrlAndDeclaresStream111() {
        val cfg = AirPlayConfig(
            deviceName = "xcertplay",
            deviceId = "02:00:00:00:00:02",
            btMac = "02:00:00:00:00:01",
            sourceVersion = "950.7.1",
            main = AirPlayDisplayConfig(widthPixels = 1920, heightPixels = 968, fps = 60),
            cluster = AirPlayDisplayConfig(
                widthPixels = 1920,
                heightPixels = 720,
                fps = 30,
                primaryInputDevice = 0,
                initialUrl = AirPlayInfoPlist.DEFAULT_CLUSTER_INITIAL_URL,
            ),
        )
        val sentCommands = mutableListOf<Map<String, Any?>>()
        val session = AirPlayDisplayControlFactory.create(
            config = cfg,
            send = { cmd -> sentCommands += cmd; true },
            log = {},
        )

        val infoResp = session.info(
            mapOf("altScreenURLs" to listOf("maps:/car/instrumentcluster", "maps:/car/instrumentcluster/map")),
        )
        val displays = infoResp["displays"] as? List<*>
        assertNotNull(displays)
        assertEquals(2, displays!!.size)
        val altDisplay = displays[1] as Map<*, *>
        assertEquals(111, altDisplay["type"])
        assertEquals("maps:/car/instrumentcluster/map", altDisplay["initialURL"])

        val accepted = session.negotiate(
            listOf("viewAreas", "altScreen", "uiContext", "iAPChannel"),
            eventPortAvailable = true,
        )
        assertTrue("altScreen" in accepted && "uiContext" in accepted)
        session.screenReady(111)
        session.flush()
        assertTrue(sentCommands.any { it["type"] == "showUI" })
    }

    private fun u16Values(bytes: ByteArray): List<Int> =
        List(bytes.size / 2) { index ->
            ((bytes[index * 2].toInt() and 0xff) shl 8) or (bytes[index * 2 + 1].toInt() and 0xff)
        }
}
