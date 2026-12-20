package com.shilapi.xcertplay.xingrui.trip

import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.cluster.ParkingGuideExporter
import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ParkingGuideAndClusterBridgeTest {

    @Test
    fun indoorParkingTrailRecorderReversesLeftTurnToRightTurnOnWalkBack() {
        val recorder = ParkingGuideExporter.IndoorParkingTrailRecorder()
        var ts = 1_000L
        // 1) 直行 20m（朝 +Y）
        repeat(10) {
            recorder.recordSample(timestampMs = ts, speedMps = 2.0, yawRateDegPerSec = 0.0)
            ts += 1_000L
        }
        // 2) 左转 90°（3 秒，30°/s）
        repeat(3) {
            recorder.recordSample(timestampMs = ts, speedMps = 1.5, yawRateDegPerSec = 30.0)
            ts += 1_000L
        }
        // 3) 左转后继续直行 16m（朝 -X）
        repeat(8) {
            recorder.recordSample(timestampMs = ts, speedMps = 2.0, yawRateDegPerSec = 0.0)
            ts += 1_000L
        }

        val pts = recorder.snapshotPoints()
        assertTrue("expected recorded polyline points", pts.size >= 5)
        // 确认四向留证拼图 2x2 布局无重叠且在画布内
        val cells = ParkingGuideExporter.ParkingEvidenceCollageComposer.computeLayoutCells()
        assertEquals(4, cells.size)
        cells.forEach { c ->
            assertTrue(c.left >= 0 && c.right <= ParkingGuideExporter.ParkingEvidenceCollageComposer.COLLAGE_WIDTH)
            assertTrue(c.top >= ParkingGuideExporter.ParkingEvidenceCollageComposer.HEADER_HEIGHT)
            assertTrue(c.bottom <= ParkingGuideExporter.ParkingEvidenceCollageComposer.COLLAGE_HEIGHT)
        }

        // 倒放找车：进库是向左转，从车位原路退回时必须是向右转！
        val walkBack = recorder.buildWalkBackSteps()
        assertTrue("walk-back should contain RIGHT turn after reversing LEFT entry", walkBack.any {
            it.direction == ParkingGuideExporter.TurnDirection.RIGHT
        })
        assertTrue(walkBack.any { it.direction == ParkingGuideExporter.TurnDirection.STRAIGHT && it.distanceMeters >= 10.0 })
    }

    @Test
    fun parkingGuideServerEnforcesStrictCspHtmlJsEscapingAndSelfContainedOfflineDownload() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val xssPayload = "<img src=x onerror=alert(1)></script><script>evil()</script> javascript:alert(9)"
        val bundle = ParkingGuideExporter.ParkingGuideBundle(
            garageLabel = "万象城 B3 地库 $xssPayload",
            bayCode = "C-088\" onclick=\"alert(2)",
            parkedTimeText = "2026-12-20 19:30",
            note = "左侧邻居沪A·88888；危险链接 vbscript:msgbox(1)",
            trailPoints = listOf(
                ParkingGuideExporter.TrailPoint(0.0, 0.0, 0.0, 1_000L),
                ParkingGuideExporter.TrailPoint(0.0, 20.0, 0.0, 5_000L),
                ParkingGuideExporter.TrailPoint(-15.0, 20.0, 90.0, 10_000L),
            ),
            walkBackSteps = listOf(
                ParkingGuideExporter.WalkBackStep(1, ParkingGuideExporter.TurnDirection.STRAIGHT, 15.0, "向前直行 15 米"),
                ParkingGuideExporter.WalkBackStep(2, ParkingGuideExporter.TurnDirection.RIGHT, 0.0, "向右转 </script><script>x()</script>"),
                ParkingGuideExporter.WalkBackStep(3, ParkingGuideExporter.TurnDirection.STRAIGHT, 20.0, "向前直行 20 米"),
            ),
            collageJpegBytes = fakeJpeg,
        )

        val server = ParkingGuideExporter.ParkingGuideServer(
            bundle = bundle,
            boundHost = "127.0.0.1",
            requestedPort = 0,
        )
        try {
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            val port = server.listeningPort
            val token = server.currentTokenForTest()

            // 1) 在线页 /park/{token}：严格 CSP + HTML/JS 转义 + 危险协议阻断
            val (code, hdrs, bytes) = httpGet("http://127.0.0.1:$port/park/$token")
            assertEquals(200, code)
            assertEquals(ParkingGuideExporter.STRICT_CSP, hdrs["content-security-policy"])
            val html = bytes.toString(Charsets.UTF_8)
            assertFalse("must escape raw img onerror tag", html.contains("<img src=x onerror=alert(1)>"))
            assertFalse("must escape closing script injection", html.contains("</script><script>evil()</script>"))
            assertFalse("must escape script breakout in step JSON", html.contains("</script><script>x()</script>"))
            assertFalse("must block javascript: protocol", html.contains("javascript:alert"))
            assertFalse("must block vbscript: protocol", html.contains("vbscript:msgbox"))
            assertFalse("must not rely on ServiceWorker", html.contains("serviceWorker"))
            assertFalse("must not rely on DeviceOrientationEvent compass", html.contains("DeviceOrientationEvent"))
            assertTrue(html.contains("&lt;img src=x onerror=alert(1)&gt;"))
            assertTrue(html.contains("开始找车倒放"))
            assertTrue(html.contains("上一步"))
            assertTrue(html.contains("下一步"))

            // 2) 自包含离线单文件下载 /park/{token}/offline.html：Content-Disposition: attachment + 内嵌 Base64 拼图
            val (offCode, offHdrs, offBytes) = httpGet("http://127.0.0.1:$port/park/$token/offline.html")
            assertEquals(200, offCode)
            assertEquals(ParkingGuideExporter.STRICT_CSP, offHdrs["content-security-policy"])
            assertTrue(offHdrs["content-disposition"].orEmpty().contains("attachment"))
            assertTrue(offHdrs["content-disposition"].orEmpty().contains(".html"))
            val offHtml = offBytes.toString(Charsets.UTF_8)
            assertTrue(offHtml.contains("data:image/jpeg;base64,"))
            assertFalse(offHtml.contains("/park/$token/collage.jpg"))
            assertFalse(offHtml.contains("</script><script>evil()</script>"))

            // 3) 留证拼图下载 /park/{token}/collage.jpg?download=1
            val (imgCode, imgHdrs, imgBytes) = httpGet("http://127.0.0.1:$port/park/$token/collage.jpg?download=1")
            assertEquals(200, imgCode)
            assertEquals("image/jpeg", imgHdrs["content-type"])
            assertTrue(imgHdrs["content-disposition"].orEmpty().contains("attachment"))
            assertArrayEquals(fakeJpeg, imgBytes)

            // 4) 错误 Token 拦 403
            assertEquals(403, httpGet("http://127.0.0.1:$port/park/deadbeef000000000000000000000000").first)
        } finally {
            server.stop()
        }
    }

    @Test
    fun dimClusterBridgePushesNavigationAndDigitalTelemetryWithThrottleAndCleanRestore() {
        val navLog = mutableListOf<DimClusterBridge.ClusterNavTurn>()
        val telemetryLog = mutableListOf<String>()
        var restoreCount = 0
        var closed = false

        val fakeAdapter = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean get() = !closed
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean {
                navLog.add(turn)
                return true
            }
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean {
                telemetryLog.add(formattedLine)
                return true
            }
            override fun restoreOriginalCluster(): Boolean {
                restoreCount++
                return true
            }
            override fun close() {
                closed = true
            }
        }

        var now = 10_000L
        val bridge = DimClusterBridge(adapter = fakeAdapter, minPushIntervalMs = 500L, clockMs = { now })

        // 1) 导航转向推送 + 节流 + 关键转向变更立即放行
        val turnLeft = DimClusterBridge.ClusterNavTurn(
            active = true,
            maneuver = DimClusterBridge.NavManeuver.TURN_LEFT,
            distanceToTurnMeters = 260,
            remainingDistanceMeters = 4500,
            remainingTimeSeconds = 480,
            nextRoadName = "世纪大道\n恶意换行",
        )
        assertEquals(DimClusterBridge.PushStatus.PUSHED, bridge.pushNavigationTurn(turnLeft))
        assertEquals("世纪大道 恶意换行", navLog.last().nextRoadName)

        // 200ms 内同转向微调被节流
        now += 200L
        assertEquals(
            DimClusterBridge.PushStatus.THROTTLED_OR_UNCHANGED,
            bridge.pushNavigationTurn(turnLeft.copy(distanceToTurnMeters = 250)),
        )
        // 转向类型突变（左转 -> 右转）立即放行不节流
        assertEquals(
            DimClusterBridge.PushStatus.PUSHED,
            bridge.pushNavigationTurn(turnLeft.copy(maneuver = DimClusterBridge.NavManeuver.TURN_RIGHT)),
        )

        // 2) 非导航态数字仪表卡（精确油量 / 机油温 / 12V 电压）
        val card1 = DimClusterBridge.ClusterDigitalTelemetry(
            fuelRemainingLiters = 34.5,
            fuelRemainingPercent = 69,
            engineOilTempC = 92.0f,
            battery12vVolts = 14.1,
            driveModeLabel = "运动",
        )
        assertEquals(DimClusterBridge.PushStatus.PUSHED, bridge.pushDigitalTelemetry(card1))
        assertEquals("油量 34.5L (69%) · 油温 92°C · 电瓶 14.1V · 运动", telemetryLog.last())
        // 相同内容自动去重
        now += 1_000L
        assertEquals(DimClusterBridge.PushStatus.THROTTLED_OR_UNCHANGED, bridge.pushDigitalTelemetry(card1))

        // 3) 归还原车仪表与 close() 降级
        assertTrue(bridge.releaseAndRestoreOriginalCluster())
        assertEquals(1, restoreCount)
        bridge.close()
        assertFalse(bridge.isAvailable)
        assertEquals(DimClusterBridge.PushStatus.UNAVAILABLE, bridge.pushDigitalTelemetry(card1.copy(driveModeLabel = "经济")))
    }

    private fun httpGet(url: String): Triple<Int, Map<String, String>, ByteArray> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 3_000
        }
        val code = conn.responseCode
        val stream = if (code >= 400) conn.errorStream else conn.inputStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val headers = LinkedHashMap<String, String>()
        conn.headerFields.forEach { (k, v) ->
            if (k != null && !v.isNullOrEmpty()) {
                headers[k.lowercase()] = v.first()
            }
        }
        conn.disconnect()
        return Triple(code, headers, bytes)
    }
}
