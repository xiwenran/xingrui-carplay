package com.shilapi.xcertplay.xingrui

import android.view.Surface
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import com.shilapi.xcertplay.vehicle.profile.PropertyCatalog
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import com.shilapi.xcertplay.xingrui.climate.AirflowMaskLogic
import com.shilapi.xcertplay.xingrui.climate.AUTO_DISMISS_IDLE_MS
import com.shilapi.xcertplay.xingrui.climate.ClimatePreferences
import com.shilapi.xcertplay.xingrui.climate.InMemoryClimatePreferencesStore
import com.shilapi.xcertplay.xingrui.climate.XingruiClimateController
import com.shilapi.xcertplay.xingrui.cluster.ClusterMapPresentationController
import com.shilapi.xcertplay.xingrui.cluster.ClusterRouteGuidanceParser
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.dvr.DvrClipRepository
import com.shilapi.xcertplay.xingrui.probe.DriveModeCaptureSession
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator.FanDirection
import com.shilapi.xcertplay.xingrui.vision.FisheyeUndistortShader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.nio.file.Files
import kotlin.math.hypot

class V031CockpitAndVisionTest {

    @Test
    fun airflowDragAndTapProducesValidBitmaskUnionsAndContiguousPills() {
        // 1) 从吹窗(0)滑到吹面(1) -> 同时打开吹窗(4) + 吹面(1) = 5 (FACE_WINDSHIELD)
        val winToFace = AirflowMaskLogic.directionForDragRange(0, 1)
        assertEquals(5, winToFace.e02Code)
        assertEquals(FanDirection.FACE_WINDSHIELD, winToFace)
        assertEquals(listOf(0..1), AirflowMaskLogic.contiguousActiveSpans(winToFace))

        // 2) 从吹窗(0)一路滑到吹脚(2) -> 全部打开 4|1|2 = 7 (ALL)
        val winToFoot = AirflowMaskLogic.directionForDragRange(0, 2)
        assertEquals(7, winToFoot.e02Code)
        assertEquals(FanDirection.ALL, winToFoot)
        assertEquals(listOf(0..2), AirflowMaskLogic.contiguousActiveSpans(winToFoot))

        // 3) 从吹面(1)滑到吹脚(2) -> 吹面(1) + 吹脚(2) = 3 (FACE_FOOT)
        val faceToFoot = AirflowMaskLogic.directionForDragRange(1, 2)
        assertEquals(3, faceToFoot.e02Code)
        assertEquals(FanDirection.FACE_FOOT, faceToFoot)
        assertEquals(listOf(1..2), AirflowMaskLogic.contiguousActiveSpans(faceToFoot))

        // 4) 单点切换：在全开(7)下点掉中间「吹面(1)」-> 变为「窗+脚(6)」，渲染左右两颗独立胶囊 [0..0, 2..2]
        val winAndFoot = AirflowMaskLogic.directionForSingleTap(FanDirection.ALL, tappedSlot = 1)
        assertEquals(6, winAndFoot.e02Code)
        assertEquals(FanDirection.FOOT_WINDSHIELD, winAndFoot)
        assertEquals(listOf(0..0, 2..2), AirflowMaskLogic.contiguousActiveSpans(winAndFoot))

        // 5) 保护：仅剩唯一开启项时再次点按自身不会灭成非法 0 掩码
        val stillFace = AirflowMaskLogic.directionForSingleTap(FanDirection.FACE, tappedSlot = 1)
        assertEquals(FanDirection.FACE, stillFace)
    }

    @Test
    fun clusterAirPlayConfigPreDeclares1920x720WhenDimAvailableBeforeDisplayMounted() {
        val fakeDimAvailable = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn) = true
            override fun pushDigitalStatusCard(telemetry: DimClusterBridge.ClusterDigitalTelemetry, formattedLine: String) = true
            override fun pushWaitingNavigationPlaceholder() = true
            override fun pushTbtState(state: DimClusterBridge.ClusterTbtState, incrementalAllowed: Boolean) = true
            override fun setPresentationToDimSwitch(appType: Int, packageName: String, className: String, enabled: Boolean) = true
            override fun notifyTurnByTurnStopped() = true
            override fun pushMediaPlayback(media: DimClusterBridge.ClusterDimMediaInfo) = true
            override fun clearMediaPlayback() = true
            override fun restoreOriginalCluster() = true
            override fun close() = Unit
        }
        // 复现实车冷启动：仅 id=0 主屏与 id=1 ActivityViewVirtualDisplay，尚未挂出 DashboardMapDisplay
        val coldBootBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
            override fun listCandidates() = listOf(
                ClusterMapPresentationController.DisplayCandidate(0, "内置屏幕", 1920, 1080),
                ClusterMapPresentationController.DisplayCandidate(1, "ActivityViewVirtualDisplay", 1812, 984),
            )
            override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
        }
        val noopFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
            override fun create(displayId: Int, onSurfaceChanged: (Surface?, Int, Int) -> Unit) = null
        }

        val ctrl = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = DimClusterBridge(fakeDimAvailable),
            displayBackend = coldBootBackend,
            presentationFactory = noopFactory,
        )

        val preDeclared = ctrl.buildAirPlayClusterConfig()
        assertNotNull(preDeclared)
        assertEquals(1920, preDeclared!!.widthPixels)
        assertEquals(720, preDeclared.heightPixels)
        assertEquals(30, preDeclared.fps)

        // 用户在设置中关闭仪表飞屏时，不再预声明副屏流
        ctrl.setAutoOpenOnNavigation(false)
        assertNull(ctrl.buildAirPlayClusterConfig())
    }

    @Test
    fun routeGuidanceParserDecodesOfficialIap2SpecParameterIdsAndSkipsStartMarker() {
        val parser = ClusterRouteGuidanceParser()
        // index 0 为 iOS 起点占位 (maneuverType = 11)，index 1 为真实右转 (maneuverType = 2 -> 103)
        val mStart = Iap2Messages.buildRaw(0x5202) {
            u16(1, 0)
            u8(3, 11)
            string(4, "当前位置")
        }
        val mTurn = Iap2Messages.buildRaw(0x5202) {
            u16(1, 1)
            u8(3, 2) // Right Turn -> 103
            string(4, "星瑞大道") // official ID 4 = AfterManeuverRoadName
        }
        val update = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1) // RouteGuidanceState = 1 (active)
            string(3, "迎宾高架")
            u32(5, 720L) // official ID 5 = ETA seconds
            u32(7, 9400L) // official ID 7 = DistanceRemaining
            u32(10, 180L) // official ID 10 = DistanceRemainingToNextManeuver
            bytes(13, byteArrayOf(0x00, 0x00, 0x00, 0x01)) // official ID 13 = CurrentManeuverList [0, 1]
        }

        parser.onFrame(mStart)
        parser.onFrame(mTurn)
        val tbt = parser.onFrame(update)
        assertNotNull(tbt)
        assertTrue(tbt!!.active)
        assertEquals(103, tbt.turnId)
        assertEquals("星瑞大道", tbt.nextGuidancePointName)
        assertEquals(180L, tbt.distanceToNextGuidancePointM)
        assertEquals(9400L, tbt.distanceToDestinationM)
        assertEquals(720L, tbt.etaSeconds)
    }

    @Test
    fun fisheyeUndistortPreservesQuadrantCentersCompressesEdgesAndNeverBleedsAcrossQuadrants() {
        // 四个象限各自的几何中心必须保持不动点
        val centers = listOf(
            0.25f to 0.25f,
            0.75f to 0.25f,
            0.25f to 0.75f,
            0.75f to 0.75f,
        )
        for ((cu, cv) in centers) {
            val (mu, mv) = FisheyeUndistortShader.undistortQuadrantUvJvm(cu, cv)
            assertEquals(cu, mu, 1e-4f)
            assertEquals(cv, mv, 1e-4f)
        }

        // 左下象限 [0..0.5, 0..0.5] 内径向单调性且边缘不越界到右/上象限
        val midDist = run {
            val (u, v) = FisheyeUndistortShader.undistortQuadrantUvJvm(0.37f, 0.37f)
            hypot(u - 0.25f, v - 0.25f)
        }
        val edgeMapped = FisheyeUndistortShader.undistortQuadrantUvJvm(0.499f, 0.499f)
        val edgeDist = hypot(edgeMapped.first - 0.25f, edgeMapped.second - 0.25f)
        assertTrue("Radial mapping must increase monotonically toward edge", edgeDist > midDist)
        assertTrue("Must stay strictly inside quadrant [0..0.5]", edgeMapped.first in 0.001f..0.499f)
        assertTrue("Must stay strictly inside quadrant [0..0.5]", edgeMapped.second in 0.001f..0.499f)
        // zoomCrop 裁除鱼眼四角机械黑框：映射后采样半径小于原始极限角点半径
        val rawCornerDist = hypot(0.499f - 0.25f, 0.499f - 0.25f)
        assertTrue("Undistort + zoomCrop must crop outer fisheye dark vignette", edgeDist < rawCornerDist)
    }

    @Test
    fun dvrClipRepositoryScansFastWithoutMediaMetadataRetrieverAndCountsParkingSnapshots() {
        DvrClipRepository.clearCacheForTest()
        val tempRoot = Files.createTempDirectory("xingrui_dvr_fast_test").toFile()
        try {
            val loop1 = tempRoot.resolve("dvr_20261223_180100.mp4").apply { writeBytes(ByteArray(2048)) }
            val snapDir = tempRoot.resolve(DvrClipRepository.PARKING_SNAPSHOTS_DIR_NAME).apply { mkdirs() }
            val snap1 = snapDir.resolve("park_20261223_180500.jpg").apply { writeBytes(ByteArray(4096)) }

            val firstScan = DvrClipRepository.scanDirectoriesFast(
                dvrRoot = tempRoot,
                usbRoots = emptyList(),
                isEmulatorDemo = false,
            )
            assertEquals(1, firstScan.clips.size)
            assertFalse(firstScan.clips.single().durationMeasured)
            assertEquals(1, firstScan.parkingSnapshotCount)
            assertEquals(snap1.name, firstScan.latestParkingSnapshotFile?.name)

            // 模拟 MediaPlayer.onPrepared 零 I/O 回写真实片长 43s
            DvrClipRepository.recordMeasuredDurationMs(loop1, 43_200)
            val secondScan = DvrClipRepository.scanDirectoriesFast(
                dvrRoot = tempRoot,
                usbRoots = emptyList(),
                isEmulatorDemo = false,
            )
            assertTrue(secondScan.clips.single().durationMeasured)
            assertEquals(43, secondScan.clips.single().durationSec)
        } finally {
            tempRoot.deleteRecursively()
            DvrClipRepository.clearCacheForTest()
        }
    }

    @Test
    fun ios27TokensAreNeutralWithoutColdBlueCastAndDrawerAutoDismissIs4Seconds() {
        assertEquals(4_000L, AUTO_DISMISS_IDLE_MS)
        // 验证日间玻璃底色为 Apple 纯净中性银白（既不偏冷冰蓝 B - R > 0.025f，也绝不偏暖米黄 R > B）
        val light = XingruiDesignTokens.forMode(darkMode = false)
        assertTrue(
            "iOS 27 light popover glass must not have cold blue cast",
            (light.popoverBg.blue - light.popoverBg.red) <= 0.025f,
        )
        assertTrue(
            "iOS 27 light popover glass must not have warm yellow cast",
            light.popoverBg.blue >= light.popoverBg.red,
        )
        assertTrue("Light popover must prevent map text bleed on Android 9", light.popoverBg.alpha >= 0.96f)
        val dark = XingruiDesignTokens.forMode(darkMode = true)
        assertTrue(
            "iOS 27 dark popover glass must be neutral charcoal without cold blue cast",
            (dark.popoverBg.blue - dark.popoverBg.red) <= 0.03f,
        )
        assertTrue("Dark popover must prevent map text bleed on Android 9", dark.popoverBg.alpha >= 0.96f)
    }

    @Test
    fun setPreferredDriveModePersistsPreferenceWithoutLaunchingOemFallbackWhenUncalibrated() {
        var fallbackLaunchedCount = 0
        val dummyTransport = object : XingruiVehicleActuator.VehicleActuatorTransport {
            override fun writeAdaptInt(functionId: Int, area: Int, value: Int) =
                XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
            override fun writeAdaptFloat(functionId: Int, area: Int, value: Float) =
                XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
            override fun writeAdaptBoolean(functionId: Int, area: Int, value: Boolean) =
                XingruiVehicleActuator.WriteAttempt(false, "AdaptAPI")
            override fun writeVhalInt(propertyId: Int, area: Int, value: Int) =
                XingruiVehicleActuator.WriteAttempt(false, "VHAL")
            override fun writeVhalFloat(propertyId: Int, area: Int, value: Float) =
                XingruiVehicleActuator.WriteAttempt(false, "VHAL")
            override fun writeVhalBoolean(propertyId: Int, area: Int, value: Boolean) =
                XingruiVehicleActuator.WriteAttempt(false, "VHAL")
            override fun launchCarDriveModeSettingsFallback(): Boolean {
                fallbackLaunchedCount++
                return true
            }
            override fun close() = Unit
        }
        val store = InMemoryClimatePreferencesStore(ClimatePreferences())
        val controller = XingruiClimateController(
            actuator = XingruiVehicleActuator(dummyTransport),
            prefsStore = store,
        )

        controller.setPreferredDriveMode(XingruiVehicleActuator.DriveMode.SMART)
        assertEquals(XingruiVehicleActuator.DriveMode.SMART, controller.state.value.preferredDriveMode)
        assertEquals(XingruiVehicleActuator.DriveMode.SMART, store.load().preferredDriveMode)
        assertEquals("Saving startup preference must never hijack screen with OEM settings", 0, fallbackLaunchedCount)
    }

    @Test
    fun driveModeStepCaptureSupportsArbitraryBaselineOrderOverwriteAndAdaptApiDualDiff() {
        val session = DriveModeCaptureSession()
        val catalog = PropertyCatalog(
            listOf(
                PropertyDescriptor(
                    propertyId = 0x21409988,
                    type = "INT32",
                    access = 3,
                    changeMode = 1,
                    areas = listOf(0),
                    names = listOf("VENDOR_DRIVE_MODE"),
                    minimumRateHz = 0f,
                    maximumRateHz = 0f,
                ),
            ),
        )
        var vhalVal = 30
        val backend = object : VehiclePropertyBackend {
            override val isConnected = true
            override val availabilityReason: String? = null
            override fun connect() = true
            override fun discoverProperties() = catalog
            override fun readRaw(key: PropertyKey) = RawPropertySample(key, vhalVal, 3, 1_000L, 1_000L)
            override fun close() = Unit
        }
        val adaptKey = PropertyKey(570490880, DriveModeCaptureSession.ADAPT_PSEUDO_AREA_MASK or 0)

        // 1) 车主当前处于「运动」，先点击「运动」作 ① 号基准（带初始误值 99，随后重按覆盖为真实 30）
        vhalVal = 99
        session.captureFromBackend("运动", backend, catalog)
        vhalVal = 30
        session.captureFromBackend(
            label = "运动",
            backend = backend,
            catalog = catalog,
            extraSamples = mapOf(adaptKey to DriveModeCaptureSession.ExtraSample("int=3", 3, listOf("IDriveMode.DM_FUNC_DRIVE_MODE"))),
        )
        assertEquals(listOf("运动"), session.snapshotLabels())

        // 2) 车主按自己实际顺序切到「经济」->「智能」->「舒适」（完全不按 UI 排列顺序）
        vhalVal = 10
        session.captureFromBackend(
            label = "经济",
            backend = backend,
            catalog = catalog,
            extraSamples = mapOf(adaptKey to DriveModeCaptureSession.ExtraSample("int=1", 3, listOf("IDriveMode.DM_FUNC_DRIVE_MODE"))),
        )
        vhalVal = 40
        session.captureFromBackend(
            label = "智能",
            backend = backend,
            catalog = catalog,
            extraSamples = mapOf(adaptKey to DriveModeCaptureSession.ExtraSample("int=4", 3, listOf("IDriveMode.DM_FUNC_DRIVE_MODE"))),
        )
        vhalVal = 20
        session.captureFromBackend(
            label = "舒适",
            backend = backend,
            catalog = catalog,
            extraSamples = mapOf(adaptKey to DriveModeCaptureSession.ExtraSample("int=2", 3, listOf("IDriveMode.DM_FUNC_DRIVE_MODE"))),
        )

        assertEquals(4, session.snapshotCount())
        assertEquals(listOf("运动", "经济", "智能", "舒适"), session.snapshotLabels())

        val diffs = session.computeDiffs()
        assertEquals(2, diffs.size)
        assertTrue(diffs.all { it.isDriveModeCandidate && it.distinctCount == 4 })
        val report = session.formatReport()
        assertTrue(report.contains("1:运动=30 -> 2:经济=10 -> 3:智能=40 -> 4:舒适=20"))
        assertTrue(report.contains("IDriveMode.DM_FUNC_DRIVE_MODE"))
    }
}
