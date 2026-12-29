package com.shilapi.xcertplay.xingrui

import com.shilapi.xcertplay.iap2.message.Iap2NowPlayingState
import com.shilapi.xcertplay.iap2.message.Iap2PlaybackStatus
import com.shilapi.xcertplay.xingrui.audio.FlymeMediaCenterBridge
import com.shilapi.xcertplay.xingrui.cluster.ClusterArtworkProvider
import com.shilapi.xcertplay.xingrui.cluster.DimClusterBridge
import com.shilapi.xcertplay.xingrui.core.VehiclePowerManager
import com.shilapi.xcertplay.xingrui.dvr.DvrClipRepository
import com.shilapi.xcertplay.xingrui.dvr.DvrMediaCategory
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.vision.TurnBlindSpotController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V034SmoothDvrAndClusterTest {

    @Test
    fun vhalStatusWhitelistAcceptsVendorSt3ForAvmExitAndSpeedWhileBlockingFakeStubs() {
        // 实车 0x2140A654 (原车 360 开关退出 val=4, st=3)、0x2140A668、0x2140A258、0x11400408 必须放行 st=3，
        // 杜绝退出原车 360 后因 st=3 被拒导致后台记录仪卡死停录与不自动回弹 CarPlay
        assertTrue(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x2140A654, status = 3))
        assertTrue(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x2140A668, status = 3))
        assertTrue(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x2140A258, status = 3))
        assertTrue(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x11400408, status = 3))

        // 恒定假桩（车外温 0x11600703=25.0、标准油量 0x11600307=15000.0、标准油温 0x11600304=101.0）在 st=3 时依然严格封堵
        assertFalse(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x11600703, status = 3))
        assertFalse(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x11600307, status = 3))
        assertFalse(LiveVehicleSignalsSnapshot.isAcceptedPropertyStatus(0x11600304, status = 3))
    }

    @Test
    fun dvrCatalogLoadsFullThreeHourLoopPoolBeyondOldFortyClipCutoff() {
        val tempRoot = Files.createTempDirectory("xingrui_dvr_catalog_180").toFile()
        try {
            for (i in 1..95) {
                val f = File(tempRoot, String.format("dvr_20261229_%06d.mp4", 100000 + i))
                f.writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x18))
                f.setLastModified(1_700_000_000_000L + i * 60_000L)
            }
            val snap = DvrClipRepository.scanDirectoriesFast(
                dvrRoot = tempRoot,
                usbRoots = emptyList(),
                isEmulatorDemo = false,
            )
            val loopClips = snap.clips.filter { it.category == DvrMediaCategory.LOOP_DVR }
            assertEquals(95, loopClips.size)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun clusterArtworkProviderValidatesStrictImageMagicAndRejectsHtmlOrScripts() {
        val jpegBytes = ByteArray(32).also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
            it[2] = 0xFF.toByte()
        }
        val pngBytes = ByteArray(32).also {
            it[0] = 0x89.toByte()
            it[1] = 0x50
            it[2] = 0x4E
            it[3] = 0x47
        }
        val htmlPayload = "<html><script>alert(1)</script></html>".toByteArray()

        assertEquals("image/jpeg", ClusterArtworkProvider.detectSafeImageMime(jpegBytes))
        assertEquals("image/png", ClusterArtworkProvider.detectSafeImageMime(pngBytes))
        assertNull(ClusterArtworkProvider.detectSafeImageMime(htmlPayload))
        assertNull(ClusterArtworkProvider.detectSafeImageMime(ByteArray(4)))
    }

    @Test
    fun dimClusterReassertStrictlyUsesOwnPackageAndSkipsRedundantSwitchOnceConfirmed() {
        data class SwitchCall(
            val firstArg: Int,
            val packageName: String,
            val className: String,
            val enabled: Boolean,
        )

        val switchCalls = mutableListOf<SwitchCall>()
        val powerReleaseReasons = mutableListOf<Int>()
        val menuModeCalls = mutableListOf<Int>()

        class FakePowerOperation {
            @Suppress("unused")
            fun disableScreenProjection(disable: Boolean, reason: Int) {
                if (!disable) {
                    powerReleaseReasons += reason
                }
            }
        }

        class FakeNaviInteraction {
            @JvmField
            var isScreenProjection: Boolean = false

            @JvmField
            val mPowerOperation: Any = FakePowerOperation()
        }

        class FakeDimMenuInteraction {
            @Suppress("unused")
            fun switchNaviMode(mode: Int) {
                menuModeCalls += mode
            }
        }

        val fakeNavi = FakeNaviInteraction()
        val fakeMenu = FakeDimMenuInteraction()

        class FakeDimInteraction {
            @Suppress("unused")
            fun getNaviInteraction(): Any = fakeNavi

            @Suppress("unused")
            fun getDimMenuInteraction(): Any = fakeMenu

            @Suppress("unused")
            fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ) {
                switchCalls += SwitchCall(appType, packageName, className, enabled)
            }
        }

        val adapter = DimClusterBridge.EcarxDimReflectionAdapter(
            appContext = null,
            injectedDimInstance = FakeDimInteraction(),
            useSystemDimFactory = false,
        )

        val ownPkg = "com.xili.xingrui.carplay"
        val ownCls = "com.shilapi.xcertplay.xingrui.cluster.ClusterMapPresentation"

        // 1) 底层尚未置位 isScreenProjection == true 时，前台 4s 保活重申只能传本应用包名，绝不能传原车高德包名
        assertTrue(
            adapter.reassertActiveDimPresentation(
                displayId = 2,
                appType = DimClusterBridge.APP_TYPE_AMAP,
                packageName = ownPkg,
                className = ownCls,
            ),
        )
        assertTrue(switchCalls.isNotEmpty())
        assertTrue(switchCalls.all { it.packageName == ownPkg && it.className == ownCls && it.enabled })
        assertEquals(
            listOf(DimClusterBridge.APP_TYPE_DEFAULT, DimClusterBridge.APP_TYPE_AMAP, 2),
            switchCalls.map { it.firstArg },
        )
        assertTrue(menuModeCalls.isEmpty())

        // 2) 一旦底层确认投屏已激活 (isScreenProjection == true)，4s 保活不再重复切屏，仅维持电源投屏放行位
        switchCalls.clear()
        menuModeCalls.clear()
        powerReleaseReasons.clear()
        fakeNavi.isScreenProjection = true

        assertTrue(
            adapter.reassertActiveDimPresentation(
                displayId = 2,
                appType = DimClusterBridge.APP_TYPE_AMAP,
                packageName = ownPkg,
                className = ownCls,
            ),
        )
        assertTrue(switchCalls.isEmpty())
        assertTrue(menuModeCalls.isEmpty())
        assertEquals(listOf(DimClusterBridge.POWER_PROJECTION_REASON_NAVI), powerReleaseReasons)

        // 3) 退出恢复原车仪表时仍以本应用包名成对关闭 0 与 1 并切回默认菜单模式 0
        assertTrue(adapter.restoreOriginalCluster())
        assertTrue(switchCalls.all { it.packageName == ownPkg && !it.enabled })
        assertEquals(
            listOf(DimClusterBridge.APP_TYPE_DEFAULT, DimClusterBridge.APP_TYPE_AMAP),
            switchCalls.map { it.firstArg },
        )
        assertEquals(listOf(DimClusterBridge.DIM_NAVI_MODE_DEFAULT), menuModeCalls)
    }

    @Test
    fun artworkUriUnlocksClusterAndMediaCenterUuidAndSupportsTwoMegabyteCoverHash() {
        val textOnlyCluster = DimClusterBridge.ClusterDimMediaInfo(
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
            isPlaying = true,
            queueIndex = 1,
            artworkUri = null,
        )
        val coverUriStr = "content://com.xili.xingrui.carplay.clusterartwork/cover_abc.jpg"
        val withCoverClusterUuid = DimClusterBridge.buildMediaUuid(
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
            queueIndex = 1,
            artworkUriString = coverUriStr,
        )
        assertNotEquals(textOnlyCluster.uuid, withCoverClusterUuid)

        val nowPlaying = Iap2NowPlayingState(
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMillis = 269_000L,
            status = Iap2PlaybackStatus.PLAYING,
            queueIndex = 1L,
            artworkFileTransferId = 128,
        )
        val textOnlyMediaSnap = FlymeMediaCenterBridge.PlaybackSnapshot.fromNowPlaying(
            state = nowPlaying,
            artworkUri = null,
        )
        val withCoverMediaSnap = FlymeMediaCenterBridge.PlaybackSnapshot.fromNowPlayingWithArtworkKey(
            state = nowPlaying,
            artworkUri = null,
            artworkUriKey = coverUriStr,
        )
        assertNotEquals(textOnlyMediaSnap.uuid, withCoverMediaSnap.uuid)

        val twoMbJpeg = ByteArray(2 * 1024 * 1024).also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
            it[2] = 0xFF.toByte()
        }
        assertEquals("image/jpeg", ClusterArtworkProvider.detectSafeImageMime(twoMbJpeg))

        val tempCacheDir = Files.createTempDirectory("xingrui_cluster_artwork_2mb").toFile()
        try {
            val publishedUri = ClusterArtworkProvider.publishArtworkUriString(
                cacheDir = tempCacheDir,
                packageName = "com.xili.xingrui.carplay",
                imageBytes = twoMbJpeg,
            )
            assertNotNull(publishedUri)
            assertTrue(publishedUri!!.startsWith("content://com.xili.xingrui.carplay.clusterartwork/cover_"))
            assertTrue(publishedUri.endsWith(".jpg"))
        } finally {
            ClusterArtworkProvider.clearActiveState()
            tempCacheDir.deleteRecursively()
        }
    }

    @Test
    fun strSleepPostWakeGuardAndBlindSpotAttachmentRecovery() {
        VehiclePowerManager.resetForTest()
        val wakeReasons = mutableListOf<String>()
        val sleepReasons = mutableListOf<String>()
        val listener = object : VehiclePowerManager.Listener {
            override fun onEnterStrSleep(reason: String) {
                sleepReasons += reason
            }

            override fun onExitStrWake(reason: String) {
                wakeReasons += reason
            }
        }
        try {
            var nowMs = 10_000L
            VehiclePowerManager.addListener(listener)
            val sleepState = VehiclePowerManager.handlePowerBroadcast(
                action = VehiclePowerManager.ACTION_STRMODE,
                extras = emptyMap(),
                clockMs = { nowMs },
            )
            assertEquals(VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN, sleepState)
            assertEquals(listOf("STRMODE_SLEEP"), sleepReasons)

            // 休眠后切不可见仍保持 STR_SLEEP_SHUTDOWN；未满 1500ms 保护窗回前台亦不误唤醒
            VehiclePowerManager.onHostVisibilityChanged(false, clockMs = { nowMs + 100L })
            assertEquals(VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN, VehiclePowerManager.currentState)
            VehiclePowerManager.onHostVisibilityChanged(true, clockMs = { nowMs + 1_500L })
            assertEquals(VehiclePowerManager.PowerState.STR_SLEEP_SHUTDOWN, VehiclePowerManager.currentState)
            assertTrue(wakeReasons.isEmpty())

            // 休眠满 1500ms 后再次可见 -> 自动解锁唤醒至 ACTIVE_FOREGROUND 并触发 onExitStrWake
            nowMs += 1_501L
            VehiclePowerManager.onHostVisibilityChanged(true, clockMs = { nowMs })
            assertEquals(VehiclePowerManager.PowerState.ACTIVE_FOREGROUND, VehiclePowerManager.currentState)
            assertEquals(listOf("activity_visible_post_str"), wakeReasons)
        } finally {
            VehiclePowerManager.resetForTest()
        }

        val blindSpotCtrl = TurnBlindSpotController(nowMillis = { 20_000L })
        val afterSleep = blindSpotCtrl.onStrSleepShutdown()
        assertFalse(afterSleep.mayAttachEvsStream)
        val afterWake = blindSpotCtrl.onExitStrWake()
        assertTrue(afterWake.mayAttachEvsStream)
    }
}
