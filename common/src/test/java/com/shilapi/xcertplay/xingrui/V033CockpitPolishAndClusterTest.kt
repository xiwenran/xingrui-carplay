package com.shilapi.xcertplay.xingrui

import android.view.Surface
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.media.CarPlayTouchStabilizer
import com.shilapi.xcertplay.media.applyStereoAlignedFadeIn
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimatePreferences
import com.shilapi.xcertplay.xingrui.cluster.ClusterMapPresentationController
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.core.FlymeSystemBarController
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.SharedBdstarEvsPipeline
import com.shilapi.xcertplay.xingrui.update.LanApkInstaller
import com.shilapi.xcertplay.xingrui.vision.BdstarAvmBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.nio.file.Files

class V033CockpitPolishAndClusterTest {

    @Test
    fun driveModeDefaultsToKeepOriginalWithoutAutoIgnitionOverride() {
        val prefs = ClimatePreferences()
        val state = ClimateCockpitState()
        assertFalse(prefs.autoRestoreDriveModeOnIgnition)
        assertFalse(state.autoRestoreDriveModeOnIgnition)
    }

    @Test
    fun flymeBottomBarGeometryPreventsHalfCutCarPlayHomeIconAndAllowsTrueFullscreenWhenCollapsed() {
        // 1) 系统已成功收起底栏（usableHeight == realHeight == 1080）：0 留白真满屏
        assertEquals(
            0,
            FlymeSystemBarController.computeEffectiveBottomPadding(
                hideBottomBar = true,
                isDesktopEmulator = false,
                insetBottomPx = 0,
                viewHeightPx = 1080,
                displayRealHeightPx = 1080,
                displayUsableHeightPx = 1080,
            ),
        )

        // 2) 固件锁住底栏未收起（real=1080, usable=968），且 LAYOUT_HIDE_NAVIGATION 将容器撑到 1080：
        //    必须补回 112px 重叠高度，防止 CarPlay 左下角 Home 键被原车黑底栏盖住半截
        assertEquals(
            112,
            FlymeSystemBarController.computeEffectiveBottomPadding(
                hideBottomBar = true,
                isDesktopEmulator = false,
                insetBottomPx = 112,
                viewHeightPx = 1080,
                displayRealHeightPx = 1080,
                displayUsableHeightPx = 968,
            ),
        )

        // 3) 若容器本身已被 WMS 裁剪为 968，无需重复叠加 bottomPad
        assertEquals(
            0,
            FlymeSystemBarController.computeEffectiveBottomPadding(
                hideBottomBar = true,
                isDesktopEmulator = false,
                insetBottomPx = 112,
                viewHeightPx = 968,
                displayRealHeightPx = 1080,
                displayUsableHeightPx = 968,
            ),
        )

        // 4) 任何顶底栏组合一律不下发 StatusBarManager.disable 全局屏蔽位（尤其严禁 DISABLE_SEARCH 屏蔽「你好吉利」）
        for (hideTop in listOf(false, true)) {
            for (hideBottom in listOf(false, true)) {
                val mask = FlymeSystemBarController.resolveStatusBarDisableMask(hideTop, hideBottom)
                assertEquals(FlymeSystemBarController.STATUS_BAR_DISABLE_NONE, mask)
                assertEquals(0, mask and FlymeSystemBarController.STATUS_BAR_DISABLE_SEARCH)
            }
        }
    }

    @Test
    fun touchStabilizerPreservesTwoPointVelocityAndPreFreezesSecondFingerBeforeThreeFingerFly() {
        val stabilizer = CarPlayTouchStabilizer(
            tapSlopPx = 1.0f,
            tapSlopWindowMs = 32L,
            multiFingerHoldWindowMs = 0L,
            secondFingerPreFreezeMs = 45L,
        )

        // 1) 单指滑动携带历史采样点 + 当前点：两帧完整保留以提供真实滑页初速度
        val cDown = AirPlayContact(id = 0, x = 0.70, y = 0.50, down = true)
        val cHist = AirPlayContact(id = 0, x = 0.62, y = 0.50, down = true)
        val cCurr = AirPlayContact(id = 0, x = 0.54, y = 0.50, down = true)

        val dDown = stabilizer.process(
            actionMasked = CarPlayTouchStabilizer.ACTION_DOWN,
            pointerCount = 1,
            primaryRawX = 1344f,
            primaryRawY = 540f,
            eventTimeMs = 1_000L,
            mappedBatches = listOf(listOf(cDown)),
        )
        assertTrue(dDown is CarPlayTouchStabilizer.DispatchDecision.Emit)

        val dMove = stabilizer.process(
            actionMasked = CarPlayTouchStabilizer.ACTION_MOVE,
            pointerCount = 1,
            primaryRawX = 1036f,
            primaryRawY = 540f,
            eventTimeMs = 1_016L,
            mappedBatches = listOf(listOf(cHist), listOf(cCurr)),
        )
        assertTrue(dMove is CarPlayTouchStabilizer.DispatchDecision.Emit)
        assertEquals(
            listOf(listOf(cHist), listOf(cCurr)),
            (dMove as CarPlayTouchStabilizer.DispatchDecision.Emit).batches,
        )
        stabilizer.reset()

        // 2) 三指飞屏落指过程：首指 0ms 发出 -> 18ms 后第 2 指落下进入 45ms 预冻（不发给高德防误缩放）-> 30ms 第 3 指落下干净抬起首指
        val p1 = AirPlayContact(id = 0, x = 0.60, y = 0.50, down = true)
        val p2 = AirPlayContact(id = 1, x = 0.65, y = 0.52, down = true)
        assertTrue(
            stabilizer.process(0, 1, 1152f, 540f, 2_000L, listOf(listOf(p1)))
                is CarPlayTouchStabilizer.DispatchDecision.Emit,
        )
        val secondDown = stabilizer.process(
            actionMasked = CarPlayTouchStabilizer.ACTION_POINTER_DOWN,
            pointerCount = 2,
            primaryRawX = 1152f,
            primaryRawY = 540f,
            eventTimeMs = 2_018L,
            mappedBatches = listOf(listOf(p1, p2)),
        )
        assertTrue(secondDown is CarPlayTouchStabilizer.DispatchDecision.Held)

        val thirdDown = stabilizer.process(
            actionMasked = CarPlayTouchStabilizer.ACTION_POINTER_DOWN,
            pointerCount = 3,
            primaryRawX = 1152f,
            primaryRawY = 540f,
            eventTimeMs = 2_030L,
            mappedBatches = emptyList(),
        )
        assertTrue(thirdDown is CarPlayTouchStabilizer.DispatchDecision.Emit)
        assertEquals(
            listOf(emptyList<AirPlayContact>()),
            (thirdDown as CarPlayTouchStabilizer.DispatchDecision.Emit).batches,
        )
    }

    @Test
    fun selectDashboardDisplayMatchesEcarxHdmiClusterAndReassertsOnFirstStreamFrame() {
        val candidates = listOf(
            ClusterMapPresentationController.DisplayCandidate(0, "内置屏幕", 1920, 1080, isPresentationDisplay = false),
            ClusterMapPresentationController.DisplayCandidate(2, "ActivityViewVirtualDisplay#0", 1352, 500, isPresentationDisplay = false),
            ClusterMapPresentationController.DisplayCandidate(1, "HDMI屏幕", 1920, 720, isPresentationDisplay = true),
        )
        val picked = ClusterMapPresentationController.selectDashboardDisplay(candidates)
        assertNotNull(picked)
        assertEquals(1, picked!!.displayId)
        assertEquals(1920, picked.widthPx)
        assertEquals(720, picked.heightPx)

        var reassertedDisplayId = -1
        val fakeDim = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean = true
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean = true
            override fun pushWaitingNavigationPlaceholder(): Boolean = true
            override fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ): Boolean = true
            override fun reassertActiveDimPresentation(
                displayId: Int,
                appType: Int,
                packageName: String,
                className: String,
            ): Boolean {
                reassertedDisplayId = displayId
                return true
            }
            override fun restoreOriginalCluster(): Boolean = true
            override fun close() = Unit
        }
        val ctrl = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = DimClusterBridge(fakeDim),
            displayBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
                override fun listCandidates() = candidates
                override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
            },
            presentationFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
                override fun create(
                    displayId: Int,
                    onSurfaceChanged: (Surface?, Int, Int) -> Unit,
                ) = object : ClusterMapPresentationController.PresentationHandle {
                    override val displayId: Int = displayId
                    override fun show() = Unit
                    override fun dismiss() = Unit
                }
            },
        )

        ctrl.openProjection("com.shilapi.xcertplay.CarPlayHostActivity", hasActiveNavigation = true) { _, _, _ -> }
        ctrl.onAltScreenStreamReady()
        assertEquals(1, reassertedDisplayId)
    }

    @Test
    fun manualEmergencyDvrLockCopiesSealedQuadClipIntoProtectedDirectory() {
        val tempRoot = Files.createTempDirectory("xingrui_dvr_manual_test").toFile()
        try {
            val clip = File(tempRoot, "quad_20261228_001500.mp4").apply {
                writeBytes(ByteArray(4096) { (it and 0xFF).toByte() })
            }
            var lockedResult: AutoIncidentLocker.LockedIncidentResult? = null
            val locker = AutoIncidentLocker(
                sourceDir = tempRoot,
                onEventLocked = { res -> lockedResult = res },
            )
            locker.use {
                it.registerOrUpdateSegment(
                    AutoIncidentLocker.SegmentEntry(
                        file = clip,
                        startEpochMs = 10_000L,
                        endEpochMs = 70_000L,
                        sealed = true,
                    ),
                )
                val inc = it.triggerManualIncident(timestampMs = 68_000L)
                assertNotNull(inc)
                assertTrue(it.awaitIdle(3_000L))
            }
            assertNotNull(lockedResult)
            assertEquals(1, lockedResult!!.copiedFiles.size)
            assertTrue(lockedResult!!.copiedFiles.first().exists())
            assertTrue(
                lockedResult!!.ReasonsContainsManual(),
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private fun AutoIncidentLocker.LockedIncidentResult.ReasonsContainsManual(): Boolean =
        AutoIncidentLocker.TriggerReason.MANUAL_EMERGENCY in reasons

    @Test
    fun mainScreen60fpsPriorityYieldsDvrEncoderAndDefersMuxerFlushDuringSwipe() {
        // 滑动优先期内：录像间隔从 66ms 退让至 140ms，且 60.5s 分段顺延封尾不刷慢速 USB fsync
        assertEquals(140L, SharedBdstarEvsPipeline.resolveEffectiveRecordIntervalMs(nowElapsedMs = 5_000L, yieldUntilElapsedMs = 5_500L))
        assertFalse(
            SharedBdstarEvsPipeline.shouldFinalizeSegmentNow(
                segmentElapsedMs = 60_500L,
                nowElapsedMs = 5_000L,
                yieldUntilElapsedMs = 5_500L,
            ),
        )
        // 滑动惯性结束后：立即恢复 66ms 并执行延迟的分段封尾
        assertEquals(66L, SharedBdstarEvsPipeline.resolveEffectiveRecordIntervalMs(nowElapsedMs = 5_600L, yieldUntilElapsedMs = 5_500L))
        assertTrue(
            SharedBdstarEvsPipeline.shouldFinalizeSegmentNow(
                segmentElapsedMs = 60_500L,
                nowElapsedMs = 5_600L,
                yieldUntilElapsedMs = 5_500L,
            ),
        )
    }

    @Test
    fun stereoAlignedMicroFadeInScalesLeftAndRightChannelsIdenticallyAcrossPackets() {
        // 2 帧立体声（每帧 L=10000, R=-10000），总淡入 4 帧，分两个包送入
        fun stereoPacketOf(l: Short, r: Short, frames: Int): ByteArray {
            val out = ByteArray(frames * 4)
            for (i in 0 until frames) {
                val base = i * 4
                out[base] = (l.toInt() and 0xff).toByte()
                out[base + 1] = ((l.toInt() ushr 8) and 0xff).toByte()
                out[base + 2] = (r.toInt() and 0xff).toByte()
                out[base + 3] = ((r.toInt() ushr 8) and 0xff).toByte()
            }
            return out
        }
        fun readShortLe(b: ByteArray, offset: Int): Int =
            ((b[offset].toInt() and 0xff) or (b[offset + 1].toInt() shl 8)).toShort().toInt()

        val pkt1 = stereoPacketOf(10_000, -10_000, frames = 2)
        val done1 = applyStereoAlignedFadeIn(pkt1, offset = 0, length = pkt1.size, channels = 2, startFrame = 0, totalFadeFrames = 4)
        assertEquals(2, done1)
        // Frame 0 -> 1/4 = 2500 / -2500; Frame 1 -> 2/4 = 5000 / -5000（左右声道严格对称，零相位爆音）
        assertEquals(2_500, readShortLe(pkt1, 0))
        assertEquals(-2_500, readShortLe(pkt1, 2))
        assertEquals(5_000, readShortLe(pkt1, 4))
        assertEquals(-5_000, readShortLe(pkt1, 6))

        val pkt2 = stereoPacketOf(10_000, -10_000, frames = 2)
        val done2 = applyStereoAlignedFadeIn(pkt2, offset = 0, length = pkt2.size, channels = 2, startFrame = done1, totalFadeFrames = 4)
        assertEquals(4, done2)
        assertEquals(7_500, readShortLe(pkt2, 0))
        assertEquals(-7_500, readShortLe(pkt2, 2))
        assertEquals(10_000, readShortLe(pkt2, 4))
        assertEquals(-10_000, readShortLe(pkt2, 6))
    }

    @Test
    fun oem360LaunchFallsBackToOemActivityWhenVhalSpeedUnknownOrAbove15KmhButSuppressesCooldownSpam() {
        BdstarAvmBridge.resetOem360TriggerStateForTest()
        var now = 1_000L
        val unreachableEasGateway = object : BdstarAvmBridge.OemAvmGateway {
            override fun callEasOpenAvm(): Boolean = false
            override fun callEasCloseAvm(): Boolean = false
            override fun launchParkingActivity(): Boolean = false
        }

        // 1) 刚点火驻车尚未收到车速回调（actuator 传 null 禁盲写 0x2140A654）：必须允许回退拉起原车 360 Activity
        val unverifiedSpeedRes = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 0f,
            actuator = null,
            gateway = unreachableEasGateway,
            nowMillis = { now },
        )
        assertFalse(unverifiedSpeedRes.triggered)
        assertFalse(BdstarAvmBridge.isOem360CooldownThrottled(unverifiedSpeedRes))
        assertTrue(BdstarAvmBridge.shouldFallbackToOem360Activity(unverifiedSpeedRes))

        // 2) 500ms 内重复连点：处于防抖冷却期，既不触发也不重复拉起 Activity
        now += 120L
        val cooldownRes = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 0f,
            actuator = null,
            gateway = unreachableEasGateway,
            nowMillis = { now },
        )
        assertTrue(BdstarAvmBridge.isOem360CooldownThrottled(cooldownRes))
        assertFalse(BdstarAvmBridge.shouldFallbackToOem360Activity(cooldownRes))

        // 3) 15–30 km/h 低速转弯/窄路会车且 EAS 未命中：底层拒写 VHAL BLOCKED，但上层必须放行拉起原车 360 Activity
        now += 600L
        val midSpeedRes = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 22.0f,
            actuator = null,
            gateway = unreachableEasGateway,
            nowMillis = { now },
        )
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.BLOCKED, midSpeedRes.channel)
        assertTrue(BdstarAvmBridge.shouldFallbackToOem360Activity(midSpeedRes))

        // 4) >= 30 km/h 行驶按 360：同样交由原车 360 Activity 执行官方限速提示，不在本端吞掉
        now += 600L
        val highSpeedRes = BdstarAvmBridge.requestOemFullscreen360(
            currentSpeedKmh = 35.0f,
            actuator = null,
            gateway = unreachableEasGateway,
            nowMillis = { now },
        )
        assertEquals(BdstarAvmBridge.Oem360TriggerChannel.BLOCKED, highSpeedRes.channel)
        assertTrue(BdstarAvmBridge.shouldFallbackToOem360Activity(highSpeedRes))
    }

    @Test
    fun privilegedSystemInstallBypassesUnknownSourcesGateOnFlymeAuto() {
        // 1) Flyme Auto Android 9 (API 28) uid 1000 / INSTALL_PACKAGES 系统共签应用：
        //    即便 canRequestPackageInstalls 返回 false，也必须放行在线更新与扫码升级，不触发隐藏的系统未知来源开关页
        assertFalse(
            LanApkInstaller.needsUnknownSourcesPermission(
                sdkInt = 28,
                hasPrivilegedGrant = true,
                canRequestPackageInstalls = false,
            ),
        )

        // 2) 非系统特权普通手机包在 Android 8+ 未授未知来源权限时，仍需提示去开启开关
        assertTrue(
            LanApkInstaller.needsUnknownSourcesPermission(
                sdkInt = 28,
                hasPrivilegedGrant = false,
                canRequestPackageInstalls = false,
            ),
        )

        // 3) 非特权但已授权，或低于 Android 8 (API 25)：均无需拦截
        assertFalse(
            LanApkInstaller.needsUnknownSourcesPermission(
                sdkInt = 28,
                hasPrivilegedGrant = false,
                canRequestPackageInstalls = true,
            ),
        )
        assertFalse(
            LanApkInstaller.needsUnknownSourcesPermission(
                sdkInt = 25,
                hasPrivilegedGrant = false,
                canRequestPackageInstalls = false,
            ),
        )
    }
}
