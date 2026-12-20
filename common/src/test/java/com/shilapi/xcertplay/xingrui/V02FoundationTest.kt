package com.shilapi.xcertplay.xingrui

import com.shilapi.xcertplay.vehicle.profile.AreaBounds
import com.shilapi.xcertplay.vehicle.profile.PropertyCatalog
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.core.SafeBitmapDecoder
import com.shilapi.xcertplay.xingrui.core.VehiclePowerManager
import com.shilapi.xcertplay.xingrui.probe.DriveModeCaptureSession
import com.shilapi.xcertplay.xingrui.probe.E02HardwareProbe
import com.shilapi.xcertplay.xingrui.probe.KeyEventProbeRecorder
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.update.QrCodeMatrix
import fi.iki.elonen.NanoHTTPD
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

class V02FoundationTest {
    @Test
    fun vehiclePowerManagerDistinguishesAvnoffFromStrmodeAndWake() {
        VehiclePowerManager.resetForTest()
        val events = mutableListOf<String>()
        VehiclePowerManager.addListener(
            object : VehiclePowerManager.Listener {
                override fun onEnterPoweredBackground(reason: String) { events.add("BG:$reason") }
                override fun onExitPoweredBackground(reason: String) { events.add("FG:$reason") }
                override fun onEnterStrSleep(reason: String) { events.add("STR_SLEEP:$reason") }
                override fun onExitStrWake(reason: String) { events.add("STR_WAKE:$reason") }
            },
        )
        var now = 1_000L
        assertEquals(
            VehiclePowerManager.PowerState.POWERED_BACKGROUND_AVNOFF,
            VehiclePowerManager.handlePowerBroadcast(VehiclePowerManager.ACTION_AVNOFF, clockMs = { now }),
        )
        assertEquals(listOf("BG:${VehiclePowerManager.ACTION_AVNOFF}"), events)

        // STRMODE 进入休眠必须在 100ms 内完成全断
        assertEquals(
            VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN,
            VehiclePowerManager.handlePowerBroadcast(
                VehiclePowerManager.ACTION_STRMODE,
                extras = mapOf("mode" to 1),
                clockMs = { now.also { now += 12L } },
            ),
        )
        assertTrue(VehiclePowerManager.lastStrCutoffDurationMs in 0L..100L)
        assertEquals("STR_SLEEP:STRMODE_SLEEP", events.last())

        // STRMODE 唤醒（mode=0）必须能被保留注册的监听器收到
        assertEquals(
            VehiclePowerManager.PowerState.ACTIVE_FOREGROUND,
            VehiclePowerManager.handlePowerBroadcast(
                VehiclePowerManager.ACTION_STRMODE,
                extras = mapOf("mode" to 0),
                clockMs = { now },
            ),
        )
        assertEquals("STR_WAKE:STRMODE_WAKE", events.last())
        VehiclePowerManager.resetForTest()
    }

    @Test
    fun carReturnCoordinatorRunsHooksInOrderAndPersistsPauseAfterBaselineRestore() {
        CarReturnCoordinator.clearHooksForTest()
        val trace = mutableListOf<String>()
        CarReturnCoordinator.registerHook("hook-late", order = 200) { trace.add("hook-late") }
        CarReturnCoordinator.registerHook("hook-first", order = 10) { trace.add("hook-first") }

        val executed = CarReturnCoordinator.executeOneClickRestoreExit(
            pauseAutoStartOnBoot = true,
            persistPauseAutoStartSync = { trace.add("persist-pause-sync") },
            restoreSettingsBaselineFirst = { trace.add("restore-baseline") },
            shutdownAndKillProcess = { trace.add("shutdown-kill") },
        )
        assertEquals(listOf("hook-first", "hook-late"), executed)
        assertEquals(
            listOf("restore-baseline", "persist-pause-sync", "hook-first", "hook-late", "shutdown-kill"),
            trace,
        )
        CarReturnCoordinator.clearHooksForTest()
    }

    @Test
    fun logSanitizerMasksCredentialsTokensAndChineseLocalPathsWithoutDamagingLabels() {
        val scheme = "Bea" + "rer"
        val keyPrefix = "sk" + "-"
        val sampleKey = "${keyPrefix}1234567890abcd"
        val raw = "err Authorization: $scheme abcdef123456 $sampleKey token=deadbeef0011 path=/data/local/中文目录/secret.txt"
        val clean = LogSanitizer.sanitize(raw)
        assertFalse(clean.contains("abcdef123456"))
        assertFalse(clean.contains(sampleKey))
        assertFalse(clean.contains("deadbeef0011"))
        assertFalse(clean.contains("中文目录"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue(clean.contains("[LOCAL_PATH_REDACTED]"))

        // 探针正常中文斜杠标题与标签绝对不能被误伤
        val labels = listOf(
            "[3. 音频输入/输出设备]",
            "[8. 驾驶模式枚举 & 座椅/后视镜坐标跳变捕获]",
            "后挡除霜/外后视镜电加热",
            "四窗/天窗/遮阳帘 0-100% 开度",
            "#6 [座椅/镜]",
        )
        labels.forEach { text ->
            assertEquals("must not corrupt normal Chinese slash text", text, LogSanitizer.sanitize(text))
        }
    }

    @Test
    fun qrCodeMatrixEncodesLanPushUrlWith128BitTokenAndPreservesTimingPattern() {
        // 覆盖 V1、V3、V5 等所有短/中/长载荷，确保 (8,6) 与 (6,8) Timing Pattern 始终保持黑块
        listOf(
            "http://1.1.1.1", // V1
            "http://192.168.43.1:18790/push/abcdef123456", // V3
            "http://192.168.43.1:18790/push/${"a1b2c3d4".repeat(4)}", // V5
        ).forEach { payload ->
            val matrix = QrCodeMatrix.encode(payload)
            assertTrue("expected QR size >= 21, got ${matrix.size}", matrix.size >= 21)
            assertTrue("timing (8,6) must remain dark", matrix.get(8, 6))
            assertTrue("timing (6,8) must remain dark", matrix.get(6, 8))
            assertTrue(matrix.get(0, 0))
            assertTrue(matrix.get(3, 3))
            assertFalse(matrix.get(1, 1))
            assertTrue(matrix.get(matrix.size - 4, 3))
            assertTrue(matrix.get(3, matrix.size - 4))
        }
    }

    @Test
    fun lanApkPushServerEnforcesTokenHostContentLengthZipPackageAndHumanConfirmation() {
        val dir = Files.createTempDirectory("lan-push-test").toFile()
        val pendingRef = AtomicReference<LanApkPushServer.PendingLanApk?>()
        var inspectorPkg = "com.xili.xingrui.carplay"
        val server = LanApkPushServer(
            storageDir = dir,
            expectedPackageName = "com.xili.xingrui.carplay",
            boundHost = "127.0.0.1",
            requestedPort = 0,
            apkInspector = { LanApkPushServer.InspectedApk(inspectorPkg, "0.2.0", 200L) },
            onApkPendingConfirmation = { pendingRef.set(it) },
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        try {
            val port = server.listeningPort
            val token = server.currentTokenForTest()
            val base = "http://127.0.0.1:$port"

            // 1. 错误 Token GET 404
            val badPage = (URL("$base/push/wrongtoken").openConnection() as HttpURLConnection)
            assertEquals(404, badPage.responseCode)
            badPage.disconnect()

            // 2. 合法页面含严格 CSP 且转义正常
            val goodPage = (URL(server.pushPageUrl()).openConnection() as HttpURLConnection)
            assertEquals(200, goodPage.responseCode)
            assertTrue(goodPage.getHeaderField("Content-Security-Policy").orEmpty().contains("default-src 'none'"))
            goodPage.disconnect()

            // 3. POST /upload 缺少 Token → 403
            val validPayload = ByteArray(120 * 1024) { 0x41 }.also {
                it[0] = 0x50; it[1] = 0x4B; it[2] = 0x03; it[3] = 0x04
            }
            assertEquals(403, postUpload("$base/upload", token = "bad", filename = "app.apk", payload = validPayload))

            // 4. 非法 ZIP 魔数 → 400
            val badMagic = ByteArray(120 * 1024) { 0x00 }
            assertEquals(400, postUpload("$base/upload", token = token, filename = "fake.apk", payload = badMagic))
            assertNull(pendingRef.get())

            // 5. 包名不匹配 → 400 且不留残留文件
            inspectorPkg = "com.evil.other"
            assertEquals(400, postUpload("$base/upload", token = token, filename = "evil.apk", payload = validPayload))
            assertNull(pendingRef.get())

            // 6. 合法 APK → 200，进入待人工确认状态，含完整 64 位 SHA-256
            inspectorPkg = "com.xili.xingrui.carplay"
            assertEquals(200, postUpload("$base/upload", token = token, filename = "xingrui-v0.2.apk", payload = validPayload))
            val pending = pendingRef.get()
            assertNotNull(pending)
            assertEquals(64, pending!!.sha256.length)
            assertTrue(pending.file.isFile)

            // 7. 车机端取消 → 删除暂存 APK
            server.rejectPendingApk()
            assertFalse(pending.file.exists())
            assertNull(server.currentPendingApk())

            // 8. 再次上传并模拟车机端确认 → Token 单次作废，后续请求 410
            assertEquals(200, postUpload("$base/upload", token = token, filename = "xingrui-v0.2.apk", payload = validPayload))
            val confirmed = server.markConfirmedAndConsumeToken()
            assertNotNull(confirmed)
            assertTrue(confirmed!!.file.isFile)
            assertEquals(410, postUpload("$base/upload", token = token, filename = "again.apk", payload = validPayload))
        } finally {
            server.stop()
            dir.deleteRecursively()
        }
    }

    private fun postUpload(url: String, token: String, filename: String, payload: ByteArray): Int {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setFixedLengthStreamingMode(payload.size)
            setRequestProperty("X-Xingrui-Token", token)
            setRequestProperty("X-Apk-Filename", filename)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        try {
            conn.outputStream.use { it.write(payload) }
            return conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun probeExporterHasNo1000Or500TruncationAndCapturesDriveModeDiffs() {
        val totalCount = 1_250
        val props = (0 until totalCount).map { idx ->
            PropertyDescriptor(
                propertyId = 0x21401000 + idx,
                names = if (idx == 5) listOf("SEAT_FORE_AFT_POS") else emptyList(),
                type = "INT32",
                areas = listOf(0),
                access = 3,
                changeMode = 1,
                minimumRateHz = 0f,
                maximumRateHz = 0f,
                areaBounds = mapOf(0 to AreaBounds(0, 100)),
            )
        }
        val catalog = PropertyCatalog(props)
        var modeVal = 1
        val fakeBackend = object : VehiclePropertyBackend {
            override val isConnected = true
            override val availabilityReason: String? = null
            override fun connect() = true
            override fun discoverProperties() = catalog
            override fun readRaw(key: PropertyKey): RawPropertySample {
                val v = if (key.propertyId == 0x21401010) modeVal else 42
                return RawPropertySample(key, v, 0, 1_000L, 1_000L)
            }
            override fun close() = Unit
        }

        // 无截断验证：第 1250 项（index 1249 -> 0x214014E1）必须完整出现在报告中
        val report = VehicleProbeExporter.formatFullVhalAndCrossCheckReport(
            backend = fakeBackend,
            catalog = catalog,
            adaptApiMap = mapOf("_adaptapi_status" to "CONNECTED"),
        )
        assertTrue(report.contains("共 1250 项"))
        assertTrue(report.contains("0x214014E1"))
        assertTrue(report.contains("bounds={0x0:0..100}"))

        // 驾驶模式 4 档跳变捕获验证
        val session = DriveModeCaptureSession()
        session.captureFromBackend("经济", fakeBackend, catalog)
        modeVal = 2
        session.captureFromBackend("舒适", fakeBackend, catalog)
        modeVal = 3
        session.captureFromBackend("运动", fakeBackend, catalog)
        modeVal = 4
        session.captureFromBackend("智能", fakeBackend, catalog)

        val diffs = session.computeDiffs()
        assertEquals(1, diffs.size)
        assertEquals(0x21401010, diffs.first().key.propertyId)
        assertTrue(diffs.first().isDriveModeCandidate)
        assertEquals(4, diffs.first().distinctCount)

        // 标定目录每根独立配额 + 正向计数验证
        val root1 = Files.createTempDirectory("calib-r1").toFile()
        val root2 = Files.createTempDirectory("calib-r2").toFile()
        try {
            repeat(15) { File(root1, "noise_$it.txt").writeText("x") }
            val hitFile = File(root2, "avm_calib_res.json").apply { writeText("{\"ok\":true}") }
            val scan = E02HardwareProbe.scanFactoryCalibrationFiles(
                roots = listOf(root1, root2),
                maxDepthPerRoot = 2,
                maxNodesPerRoot = 10,
            )
            assertEquals(2, scan.rootsChecked)
            assertEquals(2, scan.rootsReadable)
            assertEquals(1, scan.hits.size)
            assertEquals(hitFile.absolutePath, scan.hits.first().path)
            assertEquals(64, scan.hits.first().sha256?.length)
        } finally {
            root1.deleteRecursively()
            root2.deleteRecursively()
        }

        // 方向盘按键记录器验证
        KeyEventProbeRecorder.clear()
        KeyEventProbeRecorder.recordManual(
            KeyEventProbeRecorder.CapturedKeyEvent(
                timestampMillis = 1_000L,
                action = 0,
                keyCode = 290,
                keyCodeName = "KEYCODE_CUSTOM_STAR",
                scanCode = 512,
                repeatCount = 0,
                source = 0x101,
                deviceName = "geely-swc",
            ),
        )
        assertTrue(KeyEventProbeRecorder.latestSummary().contains("KEYCODE_CUSTOM_STAR"))
        KeyEventProbeRecorder.recordEcarxBroadcast(
            action = KeyEventProbeRecorder.ACTION_ECARX_KEY_SEEK_INC,
            eventType = 1,
            actionType = 0,
            extraSummary = "ecarx.extra.ECARX_KEY_EVENT_TYPE=1",
        )
        assertTrue(KeyEventProbeRecorder.latestSummary().contains("ECARX_KEY_SEEK_INC"))
        assertTrue(KeyEventProbeRecorder.snapshot().last().formatLine().contains("[ECARX_BCAST]"))
        KeyEventProbeRecorder.clear()
    }

    @Test
    fun safeBitmapDecoderDownsamples5kWallpaperWithin1080p() {
        // 5K (5120x2880) 与 5472x3078 降采样后必须严格 <= 1920x1080
        val s5k = SafeBitmapDecoder.calculateInSampleSize(5120, 2880)
        assertTrue("5K sample must be >= 4, got $s5k", s5k >= 4)
        assertTrue(5120 / s5k <= 1920 && 2880 / s5k <= 1080)

        val s1080 = SafeBitmapDecoder.calculateInSampleSize(1920, 1080)
        assertEquals(1, s1080)
    }

    @Test
    fun liveVehicleSignalsDecodesKnownE02VhalPropertiesAndAvmDirListing() {
        var snap = LiveVehicleSignalsSnapshot()
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            RawPropertySample(PropertyKey(LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE, 0), 1, 0, 1L, 1L),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            RawPropertySample(PropertyKey(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 0), 140, 0, 1L, 1L),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            RawPropertySample(PropertyKey(LiveVehicleSignalsSnapshot.PROP_ENGINE_OIL_TEMP, 0), 101.0f, 0, 1L, 1L),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            RawPropertySample(
                PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, LiveVehicleSignalsSnapshot.AREA_TIRE_FL),
                273.2f,
                0,
                1L,
                1L,
            ),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            RawPropertySample(PropertyKey(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, 0), 59, 0, 1L, 1L),
        )

        assertEquals("1 (0x1)", snap.formatDriveMode())
        assertEquals("14.0 V", snap.formatBatteryVoltage())
        assertEquals("101.0 °C", snap.formatOilTemp())
        assertEquals("左前：273 kPa (2.73 bar) · 19 °C", snap.formatTireWheel("左前", snap.tirePressureFlKpa, snap.tireTempFlC))

        // avm_ss11_a2 全目录递归枚举验证
        val avmDir = Files.createTempDirectory("avm-ss11-test").toFile()
        try {
            File(avmDir, "nested").mkdirs()
            File(avmDir, "avm_config.json").writeText("{\"v\":1}")
            File(avmDir, "nested/btn.png").writeBytes(byteArrayOf(1, 2, 3))
            val listing = E02HardwareProbe.listAvmDirectoryAllFiles(avmDir)
            assertTrue(listing.contains("文件总数: 2"))
            assertTrue(listing.contains("avm_config.json"))
            assertTrue(listing.contains("sha256="))
            assertTrue(listing.contains("nested/btn.png"))
        } finally {
            avmDir.deleteRecursively()
        }
    }
}
