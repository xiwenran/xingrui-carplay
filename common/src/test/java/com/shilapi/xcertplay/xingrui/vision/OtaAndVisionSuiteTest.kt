package com.shilapi.xcertplay.xingrui.vision

import com.shilapi.xcertplay.xingrui.AppUpdater
import com.shilapi.xcertplay.xingrui.update.SelfUpdateRestartReceiver
import com.shilapi.xcertplay.xingrui.update.WifiQrHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.hypot
import kotlin.math.tan

class OtaAndVisionSuiteTest {

    // ==================== 1. 国内高速加速镜像回退 + SHA-256 拦截 + SSRF 防护 ====================

    @Test
    fun appUpdaterDirectTimeoutFallsBackToOrderedMirrorAllowlist() {
        val officialApi = "https://api.github.com/repos/xiwenran/xingrui-carplay/releases/latest"
        val candidates = AppUpdater.buildCandidateUrls(officialApi, forBinaryDownload = false)

        assertEquals(3, candidates.size)
        assertEquals(officialApi, candidates[0].url)
        assertFalse(candidates[0].isMirror)
        assertEquals(3_500, candidates[0].connectTimeoutMs)
        assertEquals(3_500, candidates[0].readTimeoutMs)

        assertEquals("https://ghfast.top/$officialApi", candidates[1].url)
        assertTrue(candidates[1].isMirror)
        assertEquals("https://mirror.ghproxy.com/$officialApi", candidates[2].url)
        assertTrue(candidates[2].isMirror)

        val attempts = mutableListOf<String>()
        val body = AppUpdater.fetchTextWithMirrorFallback(
            officialUrl = officialApi,
            accept = "application/vnd.github+json",
        ) { candidate ->
            attempts.add(candidate.url)
            if (attempts.size < 3) {
                throw SocketTimeoutException("connect timed out after 3500ms")
            }
            "{\"tag_name\":\"v0.2.0\"}"
        }

        assertEquals("{\"tag_name\":\"v0.2.0\"}", body)
        assertEquals(
            listOf(
                officialApi,
                "https://ghfast.top/$officialApi",
                "https://mirror.ghproxy.com/$officialApi",
            ),
            attempts,
        )
    }

    @Test
    fun appUpdaterMirrorAndRedirectChainStrictlyBlockSsrfAndUntrustedTargets() {
        val officialApk = "https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"
        val mirror1 = "https://ghfast.top/$officialApk"
        val mirror2 = "https://mirror.ghproxy.com/$officialApk"
        val cdnTarget = "https://objects.githubusercontent.com/github-production-release-asset/999"

        // 官方白名单仍拒绝镜像，镜像白名单仅放行受控镜像+本仓库路径
        assertTrue(AppUpdater.isAllowedUpdateUrl(officialApk))
        assertFalse(AppUpdater.isAllowedUpdateUrl(mirror1))
        assertTrue(AppUpdater.isAllowedMirrorUrl(mirror1))
        assertTrue(AppUpdater.isAllowedMirrorUrl(mirror2))

        // 禁止任意镜像与跨仓代理、非 443、明文 HTTP、内嵌凭据、路径穿越
        assertFalse(AppUpdater.isAllowedMirrorUrl("https://gh-proxy.com/$officialApk"))
        assertFalse(AppUpdater.isAllowedMirrorUrl("https://ghfast.top/https://github.com/evil/repo/releases/download/v1/a.apk"))
        assertFalse(AppUpdater.isAllowedMirrorUrl("https://ghfast.top:8443/$officialApk"))
        assertFalse(AppUpdater.isAllowedMirrorUrl("http://ghfast.top/$officialApk"))
        val credMirrorUrl = "https://" + "usr:pwd" + "@" + "ghfast.top/$officialApk"
        assertFalse(AppUpdater.isAllowedMirrorUrl(credMirrorUrl))
        assertFalse(AppUpdater.isAllowedMirrorUrl("https://ghfast.top/https://github.com/xiwenran/xingrui-carplay/../evil/a.apk"))
        assertFalse(AppUpdater.isAllowedMirrorUrl("https://ghfast.top/https://github.com/xiwenran/xingrui-carplay/%2e%2e/evil/a.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://github.com/xiwenran/xingrui-carplay/%2E%2E/evil/releases/download/v1/a.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://github.com/xiwenran/xingrui-carplay/releases%2f..%2fevil/a.apk"))

        val publicResolver: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByName("140.82.121.4")) }
        val privateResolver: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByName("10.0.0.8")) }
        val loopbackResolver: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByName("127.0.0.1")) }
        val ulaResolver: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByName("fc00::1")) }

        // 合法两跳：受控镜像 -> 官方 CDN（均解析为公网 IP）
        var hopCount = 0
        val finalUrl = AppUpdater.resolveValidatedRedirectChain(
            initialUrl = mirror1,
            allowMirrors = true,
            resolver = publicResolver,
        ) {
            hopCount++
            if (hopCount == 1) {
                AppUpdater.RedirectHopOutcome(statusCode = 302, location = cdnTarget)
            } else {
                AppUpdater.RedirectHopOutcome(statusCode = 200)
            }
        }
        assertEquals(cdnTarget, finalUrl)

        // 重定向到非白名单域名必须拦截
        assertThrowsSecurity {
            AppUpdater.resolveValidatedRedirectChain(
                initialUrl = mirror1,
                allowMirrors = true,
                resolver = publicResolver,
            ) {
                AppUpdater.RedirectHopOutcome(statusCode = 302, location = "https://evil.example.com/pwn.apk")
            }
        }

        // 重定向到明文 HTTP 必须拦截
        assertThrowsSecurity {
            AppUpdater.resolveValidatedRedirectChain(
                initialUrl = officialApk,
                allowMirrors = false,
                resolver = publicResolver,
            ) {
                AppUpdater.RedirectHopOutcome(
                    statusCode = 302,
                    location = "http://objects.githubusercontent.com/github-production-release-asset/1",
                )
            }
        }

        // DNS 解析到内网/回环/ULA IP（DNS 重绑定 SSRF）必须拦截
        listOf(privateResolver, loopbackResolver, ulaResolver).forEach { badResolver ->
            assertThrowsSecurity {
                AppUpdater.resolveValidatedRedirectChain(
                    initialUrl = mirror1,
                    allowMirrors = true,
                    resolver = badResolver,
                ) {
                    AppUpdater.RedirectHopOutcome(statusCode = 200)
                }
            }
        }
    }

    @Test
    fun appUpdaterSha256MismatchAndPackageMismatchDeleteTempFileImmediately() {
        val dir = Files.createTempDirectory("ota-verify-test").toFile()
        try {
            val officialApk = "https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/xingrui.apk"
            val payload = ByteArray(128 * 1024) { (it and 0x7F).toByte() }
            val goodSha = sha256Hex(payload)
            val badSha = "f".repeat(64)

            val tempFile = File(dir, "xingrui.apk.part")
            val finalFile = File(dir, "xingrui.apk")

            // 1) SHA-256 失配：必须抛 SecurityException 且立即销毁 tempFile
            assertThrowsSecurity {
                AppUpdater.downloadAndVerifyApkWithFallback(
                    officialUrl = officialApk,
                    expectedSha256 = goodSha,
                    expectedPackageName = "com.xili.xingrui.carplay",
                    tempFile = tempFile,
                    finalFile = finalFile,
                    downloader = { _, target ->
                        target.writeBytes(payload)
                        badSha
                    },
                    packageNameInspector = { "com.xili.xingrui.carplay" },
                )
            }
            assertFalse("SHA-256 失配后临时文件必须被立即销毁", tempFile.exists())
            assertFalse("SHA-256 失配后不得生成最终文件", finalFile.exists())

            // 2) 包名失配：必须抛 SecurityException 且立即销毁 tempFile
            assertThrowsSecurity {
                AppUpdater.downloadAndVerifyApkWithFallback(
                    officialUrl = officialApk,
                    expectedSha256 = goodSha,
                    expectedPackageName = "com.xili.xingrui.carplay",
                    tempFile = tempFile,
                    finalFile = finalFile,
                    downloader = { _, target ->
                        target.writeBytes(payload)
                        goodSha
                    },
                    packageNameInspector = { "com.evil.spoofed" },
                )
            }
            assertFalse("包名失配后临时文件必须被立即销毁", tempFile.exists())
            assertFalse(finalFile.exists())

            // 3) 官方直连超时 -> 镜像 1 成功且 SHA-256 与包名全匹配 -> 原子落盘 finalFile
            var tries = 0
            val used = AppUpdater.downloadAndVerifyApkWithFallback(
                officialUrl = officialApk,
                expectedSha256 = goodSha,
                expectedPackageName = "com.xili.xingrui.carplay",
                tempFile = tempFile,
                finalFile = finalFile,
                downloader = { _, target ->
                    tries++
                    if (tries == 1) {
                        throw SocketTimeoutException("direct 4G timeout")
                    }
                    target.writeBytes(payload)
                    goodSha
                },
                packageNameInspector = { "com.xili.xingrui.carplay" },
            )
            assertTrue(used.isMirror)
            assertTrue(used.url.startsWith("https://ghfast.top/"))
            assertFalse(tempFile.exists())
            assertTrue(finalFile.isFile)
            assertEquals(payload.size.toLong(), finalFile.length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun selfUpdatePendingRelaunchFlagRespectsThreeMinuteTtl() {
        val markedAt = 1_000_000L
        assertTrue(SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(markedAt, markedAt))
        assertTrue(SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(markedAt, markedAt + 3_000L))
        assertTrue(
            SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(
                markedAt,
                markedAt + SelfUpdateRestartReceiver.PENDING_RELAUNCH_TTL_MS,
            ),
        )
        assertFalse(
            SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(
                markedAt,
                markedAt + SelfUpdateRestartReceiver.PENDING_RELAUNCH_TTL_MS + 1L,
            ),
        )
        assertFalse(SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(0L, markedAt))
        assertFalse(SelfUpdateRestartReceiver.isPendingAutoRelaunchValid(markedAt, markedAt - 1L))
    }

    // ==================== 2. 苹果相机免密连 Wi-Fi 双码转义与矩阵 ====================

    @Test
    fun wifiQrHelperEscapesSpecialCharactersAndBuildsStandardDualQrPair() {
        val rawSsid = """Xingrui;5G:Car\A,"Test""""
        val rawPass = """P@ss;word:\1,2"3"""
        val payload = WifiQrHelper.buildWifiPayload(rawSsid, rawPass)

        assertEquals(
            """WIFI:T:WPA;S:Xingrui\;5G\:Car\\A\,\"Test\";P:P@ss\;word\:\\1\,2\"3;;""",
            payload,
        )
        assertEquals(
            "WIFI:T:WPA;S:Xingrui5G;P:12345678;H:true;;",
            WifiQrHelper.buildWifiPayload("Xingrui5G", "12345678", hidden = true),
        )
        assertEquals(
            "WIFI:T:nopass;S:OpenCar;;",
            WifiQrHelper.buildWifiPayload("OpenCar", "", security = WifiQrHelper.SecurityType.NONE),
        )

        val pair = WifiQrHelper.buildDualQrPair(
            ssid = "Xingrui-5GHz",
            password = "a;b:c\\d",
            pushUrl = "http://192.168.43.1:18790/push/0123456789abcdef0123456789abcdef",
        )
        assertTrue(pair.wifiMatrix.size >= 21)
        assertTrue(pair.pushMatrix.size >= 21)
        assertTrue("Wi-Fi QR timing (8,6) dark", pair.wifiMatrix.get(8, 6))
        assertTrue("Push QR timing (6,8) dark", pair.pushMatrix.get(6, 8))
    }

    // ==================== 3. 橙色四角三级冗余雷达 + 低速大转角动态补偿 ====================

    @Test
    fun cornerRadarEnforcesBaselineMarginsAndDynamicLowSpeedSteeringBoost() {
        // 基准阈值：橙色四角 130/95/55cm vs 中间雷达 105/75/40cm
        val baseSnapshot = RadarDistanceSnapshot(
            frontLeftCm = 130,
            frontCenterCm = 106,
            frontRightCm = 95,
            rearLeftCm = 55,
            rearCenterCm = 40,
            rearRightCm = 131,
            speedKmh = 5f,
            steeringAngleDeg = 10f,
        )
        val baseEval = CornerRadarEvaluator.evaluate(baseSnapshot)

        assertEquals(RadarAlertLevel.YELLOW_BREATH, baseEval.zones[RadarZone.FRONT_LEFT]?.level)
        assertEquals(RadarAlertLevel.NONE, baseEval.zones[RadarZone.FRONT_CENTER]?.level)
        assertEquals(RadarAlertLevel.ORANGE_POPUP, baseEval.zones[RadarZone.FRONT_RIGHT]?.level)
        assertTrue(baseEval.zones[RadarZone.FRONT_RIGHT]?.shouldPopupWheelCard == true)
        assertEquals(RadarAlertLevel.RED_PULSE, baseEval.zones[RadarZone.REAR_LEFT]?.level)
        assertTrue(baseEval.zones[RadarZone.REAR_LEFT]?.shouldPlayBeep == true)
        assertEquals(RadarAlertLevel.RED_PULSE, baseEval.zones[RadarZone.REAR_CENTER]?.level)
        assertFalse("中间雷达不触发角轮特写弹窗", baseEval.zones[RadarZone.REAR_CENTER]?.shouldPopupWheelCard == true)
        assertEquals(RadarAlertLevel.NONE, baseEval.zones[RadarZone.REAR_RIGHT]?.level)
        assertEquals(RadarZone.REAR_LEFT, baseEval.popupCorner)

        // 低速 (<15km/h) 且左打大方向 (+150° > 120°)：右前外摆角 + 左后内轮差角阈值上浮 +15cm -> 145/110/70cm
        val leftTurnBoosted = CornerRadarEvaluator.evaluate(
            RadarDistanceSnapshot(
                frontLeftCm = 140, // 未补偿角：140 > 130 -> NONE
                frontRightCm = 110, // 前外摆角补偿后：110 <= 110 -> ORANGE_POPUP
                rearLeftCm = 70, // 后内轮差角补偿后：70 <= 70 -> RED_PULSE
                rearRightCm = 140, // 未补偿角：140 > 130 -> NONE
                speedKmh = 10f,
                steeringAngleDeg = 150f,
            ),
        )
        assertEquals(RadarAlertLevel.NONE, leftTurnBoosted.zones[RadarZone.FRONT_LEFT]?.level)
        assertEquals(RadarAlertLevel.ORANGE_POPUP, leftTurnBoosted.zones[RadarZone.FRONT_RIGHT]?.level)
        assertTrue(leftTurnBoosted.zones[RadarZone.FRONT_RIGHT]?.thresholds?.dynamicBoostApplied == true)
        assertEquals(145, leftTurnBoosted.zones[RadarZone.FRONT_RIGHT]?.thresholds?.yellowCm)
        assertEquals(RadarAlertLevel.RED_PULSE, leftTurnBoosted.zones[RadarZone.REAR_LEFT]?.level)
        assertEquals(70, leftTurnBoosted.zones[RadarZone.REAR_LEFT]?.thresholds?.redCm)
        assertEquals(RadarAlertLevel.NONE, leftTurnBoosted.zones[RadarZone.REAR_RIGHT]?.level)

        // 对称验证：右打大方向 (-150°) 补偿左前角与右后角
        val rightBoosted = CornerRadarEvaluator.dynamicBoostedCorners(speedKmh = 8f, steeringAngleDeg = -150f)
        assertEquals(setOf(RadarZone.FRONT_LEFT, RadarZone.REAR_RIGHT), rightBoosted)

        // 车速 >= 15km/h 或转角 <= 120° 不触发动态补偿
        assertTrue(CornerRadarEvaluator.dynamicBoostedCorners(speedKmh = 15f, steeringAngleDeg = 180f).isEmpty())
        assertTrue(CornerRadarEvaluator.dynamicBoostedCorners(speedKmh = 5f, steeringAngleDeg = 120f).isEmpty())
    }

    // ==================== 4. 星瑞 2800mm 阿克曼三层冗余轨迹线与熔断 ====================

    @Test
    fun ackermannTrajectoryComputesThreeLayerRedundancyAndFailsafesOnStaleOrOutOfRangeSignal() {
        val now = 10_000L

        // 1) 正常动态阿克曼（300ms 边界内，左打 240°）
        val dynamicGeo = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = 240f, timestampMs = now - 300L),
            nowMs = now,
        )
        assertEquals(TrajectoryMode.DYNAMIC_ACKERMANN, dynamicGeo.mode)
        assertNull(dynamicGeo.failsafeReason)
        assertEquals(1869f, dynamicGeo.innerWidthMm, 0.01f)
        assertEquals(2169f, dynamicGeo.outerWidthMm, 0.01f)

        val expectedRadius = (2.800 / tan(Math.toRadians(240.0 / AckermannTrajectoryCalculator.STEERING_RATIO))).toFloat()
        assertNotNull(dynamicGeo.turningRadiusMeters)
        assertEquals(expectedRadius, dynamicGeo.turningRadiusMeters!!, 0.01f)

        // 验证任意轨迹点外侧相对内侧精确外扩 15cm (0.15m)
        for (i in dynamicGeo.innerLeft.indices) {
            val leftGap = hypot(
                (dynamicGeo.outerLeft[i].xMeters - dynamicGeo.innerLeft[i].xMeters).toDouble(),
                (dynamicGeo.outerLeft[i].yMeters - dynamicGeo.innerLeft[i].yMeters).toDouble(),
            )
            val rightGap = hypot(
                (dynamicGeo.outerRight[i].xMeters - dynamicGeo.innerRight[i].xMeters).toDouble(),
                (dynamicGeo.outerRight[i].yMeters - dynamicGeo.innerRight[i].yMeters).toDouble(),
            )
            assertEquals(0.15, leftGap, 0.005)
            assertEquals(0.15, rightGap, 0.005)
        }

        // 验证红50/橙100/绿200cm 距离线均含 +15cm 制动缓冲 -> 65/115/215cm
        val markerMap = dynamicGeo.distanceMarkers.associateBy { it.band }
        assertEquals(65, markerMap[DistanceBand.RED_STOP]?.band?.bufferedCm)
        assertEquals(115, markerMap[DistanceBand.ORANGE_BRAKE]?.band?.bufferedCm)
        assertEquals(215, markerMap[DistanceBand.GREEN_SAFE]?.band?.bufferedCm)

        // 2) 转角时间戳超时 (>300ms) -> 立即熔断回静态最宽安全走廊框
        val staleGeo = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = 240f, timestampMs = now - 301L),
            nowMs = now,
        )
        assertEquals(TrajectoryMode.STATIC_FAILSAFE_CORRIDOR, staleGeo.mode)
        assertNull(staleGeo.turningRadiusMeters)
        assertNotNull(staleGeo.failsafeReason)
        // 静态走廊左右边线恒定为 ±1.0845m（2169mm 宽直线）
        staleGeo.outerLeft.forEach { assertEquals(-1.0845f, it.xMeters, 0.001f) }
        staleGeo.outerRight.forEach { assertEquals(1.0845f, it.xMeters, 0.001f) }

        // 3) 超 ±540° 或 NaN -> 立即熔断
        val overRangePos = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = 540.1f, timestampMs = now),
            nowMs = now,
        )
        val overRangeNeg = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = -541f, timestampMs = now),
            nowMs = now,
        )
        val nanSignal = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = Float.NaN, timestampMs = now),
            nowMs = now,
        )
        assertEquals(TrajectoryMode.STATIC_FAILSAFE_CORRIDOR, overRangePos.mode)
        assertEquals(TrajectoryMode.STATIC_FAILSAFE_CORRIDOR, overRangeNeg.mode)
        assertEquals(TrajectoryMode.STATIC_FAILSAFE_CORRIDOR, nanSignal.mode)

        // ±540° 边界值允许正常计算
        val maxValid = AckermannTrajectoryCalculator.compute(
            signal = SteeringSignal(angleDeg = -540f, timestampMs = now),
            nowMs = now,
        )
        assertEquals(TrajectoryMode.DYNAMIC_ACKERMANN, maxValid.mode)
    }

    // ==================== 5. bdstar 360 共享流桥、雨夜着色器与零冲突切原厂 ====================

    @Test
    fun bdstarAvmBridgeReleasesHandleBeforeLaunchingOemAndProvidesRainNightShader() {
        val trace = mutableListOf<String>()
        val coordinator = BdstarAvmBridge.SessionCoordinator(
            serviceProber = { serviceName ->
                BdstarAvmBridge.ServiceProbeResult(
                    serviceName = serviceName,
                    serviceFound = true,
                    binderAlive = true,
                    interfaceDescriptor = "com.bdstar.render.IEngine",
                    diagnosticMessage = "在线",
                )
            },
        )

        val attach = coordinator.probeAndAttach(oesTextureId = 7) { texId ->
            trace.add("attach:$texId")
            object : BdstarAvmBridge.ManagedSurfaceHandle {
                override val oesTextureId: Int = texId
                override fun releaseSync() {
                    trace.add("release_handle:$texId")
                }
            }
        }
        assertTrue(attach.attached)
        assertEquals(BdstarAvmBridge.BridgeState.ATTACHED, coordinator.state)

        // 点击「切原厂 360」：必须先同步释放本地句柄，再拉起 cn.carlinx.avm / OneOSAvmApp
        val switchOutcome = coordinator.switchToOemAvm360 { candidates ->
            assertTrue(candidates.contains("cn.carlinx.avm"))
            assertEquals(BdstarAvmBridge.BridgeState.HANDED_OFF_TO_OEM, coordinator.state)
            trace.add("launch_oem:${candidates.first()}")
            candidates.first()
        }
        assertTrue(switchOutcome.releasedFirst)
        assertTrue(switchOutcome.oemLaunched)
        assertEquals("cn.carlinx.avm", switchOutcome.launchedTarget)
        assertEquals(
            listOf("attach:7", "release_handle:7", "launch_oem:cn.carlinx.avm"),
            trace,
        )

        // 被系统/原厂相机抢占时立即释放句柄且标记 preempted
        val reAttach = coordinator.probeAndAttach(oesTextureId = 8) { texId ->
            object : BdstarAvmBridge.ManagedSurfaceHandle {
                override val oesTextureId: Int = texId
                override fun releaseSync() {
                    trace.add("preempt_release:$texId")
                }
            }
        }
        assertTrue(reAttach.attached)
        coordinator.onExternalCameraPreempted()
        assertTrue(coordinator.isPreempted)
        assertEquals(BdstarAvmBridge.BridgeState.HANDED_OFF_TO_OEM, coordinator.state)
        assertEquals("preempt_release:8", trace.last())

        // 服务不可达时安全降级不抛异常
        val offlineCoordinator = BdstarAvmBridge.SessionCoordinator(
            serviceProber = { name ->
                BdstarAvmBridge.ServiceProbeResult(
                    serviceName = name,
                    serviceFound = false,
                    binderAlive = false,
                    interfaceDescriptor = null,
                    diagnosticMessage = "未注册",
                )
            },
        )
        val offlineAttach = offlineCoordinator.probeAndAttach(oesTextureId = 9) {
            fail("服务不可达时不得创建纹理句柄")
            throw AssertionError()
        }
        assertFalse(offlineAttach.attached)
        assertEquals(BdstarAvmBridge.BridgeState.IDLE, offlineCoordinator.state)

        // 核验雨夜防眩光 + 暗部伽马提亮 GLSL 着色器常量完整
        val shader = BdstarAvmBridge.FRAGMENT_SHADER_RAIN_NIGHT_OES
        assertTrue(shader.contains("#extension GL_OES_EGL_image_external : require"))
        assertTrue(shader.contains("samplerExternalOES"))
        assertTrue(shader.contains("uHighlightRollOff"))
        assertTrue(shader.contains("uShadowGamma"))
        assertTrue(shader.contains("uRainNightStrength"))
    }

    @Test
    fun appUpdaterExtractSha256FromBodyBindsToTargetApkName() {
        val autoSha = "a".repeat(64)
        val mobileSha = "b".repeat(64)
        val body = """
            Release v0.2.0
            $mobileSha  XingruiCarPlay-v0.2.0-mobile.apk
            $autoSha  XingruiCarPlay-v0.2.0-automotive.apk
        """.trimIndent()

        assertEquals(
            autoSha,
            AppUpdater.extractSha256FromBody(body, "XingruiCarPlay-v0.2.0-automotive.apk"),
        )
        assertEquals(
            mobileSha,
            AppUpdater.extractSha256FromBody(body, "XingruiCarPlay-v0.2.0-mobile.apk"),
        )
        // 若请求一个未在多 APK 列表中出现的包名，必须拒绝误绑其它包的 SHA-256
        assertNull(
            AppUpdater.extractSha256FromBody(body, "XingruiCarPlay-v0.2.0-other.apk"),
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun assertThrowsSecurity(block: () -> Unit) {
        try {
            block()
            fail("预期应抛出 SecurityException")
        } catch (_: SecurityException) {
            // expected
        }
    }
}
