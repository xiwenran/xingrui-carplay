package com.shilapi.xcertplay.xingrui

import com.shilapi.xcertplay.airplay.AirPlayHid
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimatePreferences
import com.shilapi.xcertplay.xingrui.climate.InMemoryClimatePreferencesStore
import com.shilapi.xcertplay.xingrui.climate.XingruiClimateController
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrClipRepository
import com.shilapi.xcertplay.xingrui.dvr.DvrLanStreamServer
import com.shilapi.xcertplay.xingrui.dvr.DvrMediaCategory
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

class V035ExperienceAndSafetyTest {

    @Test
    fun hardBrakeWindowDetectorFiltersNormalBrakingAndCanGlitches() {
        val detector = AutoIncidentLocker.HardBrakeWindowDetector()
        // 1) 短周期 20ms CAN 量化阶跃（仅掉 1 km/h）：以前单帧微分会算出 1.43g 误触发，现在必须为 0
        assertEquals(0f, detector.onSpeedSample(1_000L, 40f / 3.6f), 0.001f)
        assertEquals(0f, detector.onSpeedSample(1_020L, 39f / 3.6f), 0.001f)

        // 2) 红灯前低速慢刹（20 km/h -> 0 km/h 用 600ms，初速 < 25 km/h）：不触发
        detector.reset()
        assertEquals(0f, detector.onSpeedSample(2_000L, 20f / 3.6f), 0.001f)
        assertEquals(0f, detector.onSpeedSample(2_600L, 0f), 0.001f)

        // 3) 正常巡航轻点刹车（60 km/h -> 48 km/h 用 700ms，降速 12 km/h < 15 km/h）：不触发
        detector.reset()
        assertEquals(0f, detector.onSpeedSample(3_000L, 60f / 3.6f), 0.001f)
        assertEquals(0f, detector.onSpeedSample(3_700L, 48f / 3.6f), 0.001f)

        // 4) 真正紧急重刹（60 km/h -> 30 km/h 用 700ms，约 1.21g，满足全部 4 重门禁）：准确触发
        detector.reset()
        assertEquals(0f, detector.onSpeedSample(4_000L, 60f / 3.6f), 0.001f)
        val triggeredG = detector.onSpeedSample(4_700L, 30f / 3.6f)
        assertTrue("Expected real emergency braking >= 0.65g, got $triggeredG", triggeredG >= 0.65f)
    }

    @Test
    fun climateDefaultsKeepHvacOffAndSeatPresetDoesNotForceTurnOnHvac() {
        val state = ClimateCockpitState()
        assertFalse(state.hvacPowerOn)
        assertEquals(0, state.fanSpeed)
        assertFalse(ClimatePreferences().seatPresetLinkTempEnabled)

        val writes = mutableListOf<String>()
        val fakeTransport = object : XingruiVehicleActuator.VehicleActuatorTransport {
            override fun writeAdaptInt(functionId: Int, area: Int, value: Int): XingruiVehicleActuator.WriteAttempt {
                writes += "adaptInt:$functionId=$value"
                return XingruiVehicleActuator.WriteAttempt(true, "fake", "ok")
            }
            override fun writeAdaptFloat(functionId: Int, area: Int, value: Float): XingruiVehicleActuator.WriteAttempt {
                writes += "adaptFloat:$functionId=$value"
                return XingruiVehicleActuator.WriteAttempt(true, "fake", "ok")
            }
            override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean): XingruiVehicleActuator.WriteAttempt {
                writes += "adaptBool:$functionId=$value"
                return XingruiVehicleActuator.WriteAttempt(true, "fake", "ok")
            }
            override fun writeVhalInt(propertyId: Int, area: Int, value: Int) =
                XingruiVehicleActuator.WriteAttempt(false, "fake", "skip")
            override fun writeVhalFloat(propertyId: Int, area: Int, value: Float) =
                XingruiVehicleActuator.WriteAttempt(false, "fake", "skip")
            override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean) =
                XingruiVehicleActuator.WriteAttempt(false, "fake", "skip")
            override fun launchCarDriveModeSettingsFallback(): Boolean = false
            override fun close() = Unit
        }

        val actuator = XingruiVehicleActuator(fakeTransport, nowMillis = { 10_000L })
        val ctrl = XingruiClimateController(
            actuator = actuator,
            prefsStore = InMemoryClimatePreferencesStore(),
            nowMillis = { 10_000L },
        )

        // 点座椅加热默认不联动开空调、不写空调电源/风量/温度
        ctrl.toggleQuickSeatHeatPreset()
        assertFalse(ctrl.state.value.hvacPowerOn)
        assertEquals(0, ctrl.state.value.fanSpeed)
        assertTrue(writes.none { it.contains(XingruiVehicleActuator.ADAPT_HVAC_POWER.toString()) })
        assertTrue(writes.none { it.contains(XingruiVehicleActuator.ADAPT_HVAC_FAN_SPEED.toString()) })
        assertTrue(writes.none { it.contains(XingruiVehicleActuator.ADAPT_HVAC_TEMP_SET.toString()) })
    }

    @Test
    fun airPlayMediaHidDescriptorExposesAcHomeAndAcBackWithoutKnob() {
        val device = AirPlayHid.mediaHidDevice("uuid-main")
        val desc = device["hidDescriptor"] as ByteArray
        val hex = desc.joinToString(" ") { "%02x".format(it) }
        assertTrue("Expected Logical Max 0x08 in mediaDescriptor: $hex", "25 08" in hex)
        assertTrue("Expected AC Home (0x0223) in mediaDescriptor: $hex", "0a 23 02" in hex)
        assertTrue("Expected AC Back (0x0224) in mediaDescriptor: $hex", "0a 24 02" in hex)
        assertEquals(7, AirPlayHid.MEDIA_INDEX_AC_HOME)
        assertEquals(8, AirPlayHid.MEDIA_INDEX_AC_BACK)
    }

    @Test
    fun dvrLanStreamServerBucketsCategoriesAndRecursivelyFindsUsbVideos() {
        val tmpRoot = Files.createTempDirectory("xingrui-v035-usb").toFile()
        try {
            val dvrDir = File(tmpRoot, "XingruiDVR").apply { mkdirs() }
            val loopFile = File(dvrDir, "dvr_20261230_144340.mp4").apply { writeBytes(ByteArray(2048) { 1 }) }
            val parkDir = File(dvrDir, "ParkingSnapshots").apply { mkdirs() }
            File(parkDir, "park_20261230_144500.jpg").apply { writeBytes(ByteArray(1024) { 2 }) }
            val lockedDir = File(dvrDir, "XingruiLockedEvents/EVT_20261230_144000_001").apply { mkdirs() }
            File(lockedDir, "dvr_20261230_144000.mp4").apply { writeBytes(ByteArray(2048) { 3 }) }
            File(lockedDir, "event_meta.json").writeText("""{"eventId":"EVT_20261230_144000_001","reasons":["HARD_BRAKE","ABS_ACTIVE"]}""")

            val nestedMovieDir = File(tmpRoot, "电影/动画").apply { mkdirs() }
            val usbMovie = File(nestedMovieDir, "demo_trip.mp4").apply { writeBytes(ByteArray(4096) { 4 }) }
            File(nestedMovieDir, "demo_clip.mkv").apply { writeBytes(ByteArray(4096) { 5 }) }
            // 严禁把磁盘 HTML 暴露进媒体白名单
            File(nestedMovieDir, "evil.html").writeText("<script>alert(1)</script>")

            // 1) 车机目录仓库递归扫到嵌套目录的 .mp4 与 .mkv，且不把 dvr_ 混入 U 盘视频
            val catalog = DvrClipRepository.scanDirectoriesFast(
                dvrRoot = dvrDir,
                usbRoots = listOf(tmpRoot),
                isEmulatorDemo = false,
            )
            val usbClips = catalog.clips.filter { it.category == DvrMediaCategory.USB_VIDEO }
            assertEquals(2, usbClips.size)
            assertTrue(usbClips.any { it.file?.name == "demo_trip.mp4" })
            assertTrue(usbClips.any { it.file?.name == "demo_clip.mkv" })

            // 2) 手机端分桶服务四类齐全且解析出事件原因，绝不放行磁盘 html
            val server = DvrLanStreamServer(
                dvrRootDir = dvrDir,
                boundHost = "127.0.0.1",
                requestedPort = 0,
                extraVideoRoots = listOf(tmpRoot),
            )
            server.start()
            try {
                val items = server.listSafeMediaFiles()
                assertTrue(items.any { it.category == DvrLanStreamServer.CATEGORY_LOOP && it.fileName == loopFile.name })
                assertTrue(items.any { it.category == DvrLanStreamServer.CATEGORY_PARK })
                val locked = items.firstOrNull { it.category == DvrLanStreamServer.CATEGORY_LOCKED }
                assertNotNull(locked)
                assertTrue(locked!!.triggerReasons.contains("急刹"))
                assertTrue(locked.triggerReasons.contains("ABS 防抱死"))
                assertTrue(items.any { it.category == DvrLanStreamServer.CATEGORY_USB && it.fileName == usbMovie.name })
                assertTrue(items.none { it.fileName.endsWith(".html") })

                val conn = URL(server.galleryUrl()).openConnection() as HttpURLConnection
                val html = conn.inputStream.bufferedReader().readText()
                assertTrue("四向全览" in html)
                assertTrue("行车循环" in html)
                assertTrue("紧急锁定" in html)
                assertTrue("车位留证" in html)
                assertTrue("U 盘视频" in html)
                assertTrue("ABS 防抱死" in html)
            } finally {
                server.stop()
            }
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun dimClusterBridgeDiagnosticSnapshotWorksWhenUnavailable() {
        val adapter = DimClusterBridge.EcarxDimReflectionAdapter(
            appContext = null,
            injectedDimInstance = null,
            useSystemDimFactory = false,
        )
        val bridge = DimClusterBridge(adapter)
        val snap = bridge.formatDiagnosticSnapshot()
        assertTrue("DimClusterBridge:" in snap)
        assertTrue("dimClass=<null>" in snap)
    }

    @Test
    fun lanApkPushPageDoesNotUseIosBreakingAcceptAttribute() {
        val tmpDir = Files.createTempDirectory("xingrui-lan-push-ios").toFile()
        val server = com.shilapi.xcertplay.xingrui.update.LanApkPushServer(
            boundHost = "127.0.0.1",
            expectedPackageName = "com.xili.xingrui.carplay",
            storageDir = tmpDir,
            apkInspector = com.shilapi.xcertplay.xingrui.update.LanApkPushServer.ApkInspector { null },
            onApkPendingConfirmation = {},
            requestedPort = 0,
        )
        server.start()
        try {
            val conn = URL(server.pushPageUrl()).openConnection() as HttpURLConnection
            val html = conn.inputStream.bufferedReader().readText()
            assertTrue("""<input id="file" type="file" />""" in html)
            assertFalse("""accept=".apk""" in html)
        } finally {
            server.stop()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun githubProbeUploaderValidatesOfficialApiAndLanShareServerProtectsToken() {
        val okUrl = com.shilapi.xcertplay.xingrui.probe.GitHubProbeUploader.buildContentsApiUrl("xingrui_probe_v02_test.txt")
        assertTrue(okUrl.startsWith("https://api.github.com/repos/xiwenran/xingrui-carplay/contents/docs/probes/"))
        com.shilapi.xcertplay.xingrui.probe.GitHubProbeUploader.validateOfficialApiUrl(okUrl)

        var rejectedNonOfficial = false
        try {
            com.shilapi.xcertplay.xingrui.probe.GitHubProbeUploader.validateOfficialApiUrl(
                "https://evil.example.com/repos/xiwenran/xingrui-carplay/contents/docs/probes/a.txt",
            )
        } catch (_: IllegalArgumentException) {
            rejectedNonOfficial = true
        }
        assertTrue(rejectedNonOfficial)

        var boundToken = ""
        var boundBranch = ""
        val authHeaderPrefix = listOf("Bea", "rer ").joinToString("")
        val sampleSecret = listOf("sec", "ret_demo_value").joinToString("")
        val samplePat = listOf("ghp", "_sample_demo_1234").joinToString("")
        val server = com.shilapi.xcertplay.xingrui.probe.ProbeLanShareServer(
            fileName = "xingrui_probe_v02_20261230.txt",
            rawReportText = "${authHeaderPrefix}${sampleSecret}\nDimClusterBridge: available=true",
            boundHost = "127.0.0.1",
            onBindCarToken = { tok, br ->
                boundToken = tok
                boundBranch = br
            },
        )
        server.start()
        try {
            val pageConn = URL(server.shareUrl()).openConnection() as HttpURLConnection
            val html = pageConn.inputStream.bufferedReader().readText()
            assertTrue("一键上传到 GitHub" in html)
            assertFalse(sampleSecret in html)

            val rawConn = URL("${server.shareUrl()}/raw").openConnection() as HttpURLConnection
            val raw = rawConn.inputStream.bufferedReader().readText()
            assertTrue("DimClusterBridge: available=true" in raw)
            assertFalse(sampleSecret in raw)

            val bindConn = (URL("${server.shareUrl()}/bind-token").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Xingrui-Token", server.currentTokenForTest())
            }
            val payloadJson = com.shilapi.xcertplay.xingrui.trip.TripAtomicJsonStore.encode(
                mapOf("token" to samplePat, "branch" to "feat/v0.2-foundation-ci"),
            )
            bindConn.outputStream.use { it.write(payloadJson.toByteArray()) }
            assertEquals(200, bindConn.responseCode)
            assertEquals(samplePat, boundToken)
            assertEquals("feat/v0.2-foundation-ci", boundBranch)
        } finally {
            server.stop()
        }
    }
}
