package com.shilapi.xcertplay.xingrui.cluster

import android.view.Surface
import com.shilapi.xcertplay.iap2.message.Iap2Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

class ClusterMapPresentationControllerTest {

    @Test
    fun selectDashboardDisplayExcludesMainAndActivityViewVirtualDisplayAndMatchesDashboardMapDisplay() {
        val onlyPseudo = listOf(
            ClusterMapPresentationController.DisplayCandidate(0, "Built-in Screen", 1920, 1080),
            ClusterMapPresentationController.DisplayCandidate(2, "ActivityViewVirtualDisplay", 1352, 500),
            ClusterMapPresentationController.DisplayCandidate(3, "ActivityViewVirtualDisplay#1", 892, 500),
        )
        assertNull(ClusterMapPresentationController.selectDashboardDisplay(onlyPseudo))

        val withRealDashboard = onlyPseudo + ClusterMapPresentationController.DisplayCandidate(
            displayId = 5,
            name = "DashboardMapDisplay",
            widthPx = 1920,
            heightPx = 720,
        )
        val picked = ClusterMapPresentationController.selectDashboardDisplay(withRealDashboard)
        assertNotNull(picked)
        assertEquals(5, picked!!.displayId)
        assertEquals("DashboardMapDisplay", picked.name)
        assertEquals(1920, picked.widthPx)
        assertEquals(720, picked.heightPx)
    }

    @Test
    fun clusterTurnMapperCoversCompleteEcarxTurnIdTable102To130() {
        assertEquals(109, ClusterTurnMapper.toVehicleTurnId(0))
        assertEquals(109, ClusterTurnMapper.toVehicleTurnId(3))
        assertEquals(109, ClusterTurnMapper.toVehicleTurnId(11))
        assertEquals(102, ClusterTurnMapper.toVehicleTurnId(1))
        assertEquals(102, ClusterTurnMapper.toVehicleTurnId(20))
        assertEquals(103, ClusterTurnMapper.toVehicleTurnId(2))
        assertEquals(103, ClusterTurnMapper.toVehicleTurnId(21))
        assertEquals(108, ClusterTurnMapper.toVehicleTurnId(4))
        assertEquals(108, ClusterTurnMapper.toVehicleTurnId(18))
        assertEquals(120, ClusterTurnMapper.toVehicleTurnId(5))
        assertEquals(111, ClusterTurnMapper.toVehicleTurnId(6))
        assertEquals(112, ClusterTurnMapper.toVehicleTurnId(7))
        assertEquals(115, ClusterTurnMapper.toVehicleTurnId(10))
        assertEquals(104, ClusterTurnMapper.toVehicleTurnId(13))
        assertEquals(105, ClusterTurnMapper.toVehicleTurnId(14))
        assertEquals(106, ClusterTurnMapper.toVehicleTurnId(47))
        assertEquals(107, ClusterTurnMapper.toVehicleTurnId(48))
        // 环岛 1..10 出口 -> 121..130，11..19 夹断 130
        assertEquals(121, ClusterTurnMapper.toVehicleTurnId(28))
        assertEquals(130, ClusterTurnMapper.toVehicleTurnId(37))
        assertEquals(130, ClusterTurnMapper.toVehicleTurnId(42))
        assertEquals(-1, ClusterTurnMapper.toVehicleTurnId(null))
        assertEquals(-1, ClusterTurnMapper.toVehicleTurnId(99))
    }

    @Test
    fun routeGuidanceParserDecodesIap25201And5202IntoClusterTbtState() {
        val parser = ClusterRouteGuidanceParser()
        val f5202 = Iap2Messages.buildRaw(0x5202) {
            u16(1, 0) // index = 0
            bytes(3, byteArrayOf(1)) // maneuverType = 1 (Left Turn -> 102)
            string(6, "世纪大道")
        }
        val f5201 = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1) // route-state = active
            string(3, "深南大道")
            u32(6, 540L) // eta seconds
            u32(7, 6800L) // total remaining meters
            u32(9, 250L) // distance to next turn meters
            bytes(11, byteArrayOf(0x00, 0x00)) // maneuverOrder = [0]
        }

        parser.onFrame(f5202)
        val state = parser.onFrame(f5201)
        assertNotNull(state)
        assertTrue(state!!.active)
        assertEquals(102, state.turnId)
        assertEquals("世纪大道", state.nextGuidancePointName)
        assertEquals(250L, state.distanceToNextGuidancePointM)
        assertEquals(6800L, state.distanceToDestinationM)
        assertEquals(540L, state.etaSeconds)
    }

    @Test
    fun openProjectionActivatesPlaceholderTbtDimSwitchPresentationAndRestoresCleanlyOnStrSleep() {
        val events = mutableListOf<String>()
        val fakeDimAdapter = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean = true
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean = true

            override fun pushWaitingNavigationPlaceholder(): Boolean {
                events.add("tbt:waiting-placeholder")
                return true
            }

            override fun pushTbtState(state: DimClusterBridge.ClusterTbtState, incrementalAllowed: Boolean): Boolean {
                events.add("tbt:state:turn=${state.turnId}:inc=$incrementalAllowed")
                return true
            }

            override fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ): Boolean {
                events.add("dimSwitch:$appType:$enabled")
                return true
            }

            override fun notifyTurnByTurnStopped(): Boolean {
                events.add("tbt:stopped")
                return true
            }

            override fun pushMediaPlayback(media: DimClusterBridge.ClusterDimMediaInfo): Boolean {
                events.add("media:${media.title}:${media.lyricSentence}")
                return true
            }

            override fun clearMediaPlayback(): Boolean {
                events.add("media:clear")
                return true
            }

            override fun restoreOriginalCluster(): Boolean {
                events.add("restore")
                return true
            }

            override fun close() = Unit
        }

        val dimBridge = DimClusterBridge(adapter = fakeDimAdapter, minPushIntervalMs = 500L, clockMs = { 10_000L })
        val displayBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
            override fun listCandidates() = listOf(
                ClusterMapPresentationController.DisplayCandidate(0, "Built-in Screen", 1920, 1080),
                ClusterMapPresentationController.DisplayCandidate(2, "ActivityViewVirtualDisplay", 1352, 500),
                ClusterMapPresentationController.DisplayCandidate(4, "DashboardMapDisplay", 1920, 720),
            )

            override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
        }

        var showCount = 0
        var dismissCount = 0
        val presentationFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
            override fun create(
                displayId: Int,
                onSurfaceChanged: (Surface?, Int, Int) -> Unit,
            ): ClusterMapPresentationController.PresentationHandle =
                object : ClusterMapPresentationController.PresentationHandle {
                    override val displayId: Int = displayId
                    override fun show() {
                        showCount++
                        events.add("presentation:show:$displayId")
                    }

                    override fun dismiss() {
                        dismissCount++
                        events.add("presentation:dismiss:$displayId")
                    }
                }
        }

        val controller = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = dimBridge,
            displayBackend = displayBackend,
            presentationFactory = presentationFactory,
        )

        val clusterCfg = controller.buildAirPlayClusterConfig()
        assertNotNull(clusterCfg)
        assertEquals(1920, clusterCfg!!.widthPixels)
        assertEquals(720, clusterCfg.heightPixels)
        assertEquals(30, clusterCfg.fps)
        assertEquals("maps:/car/instrumentcluster/map", clusterCfg.initialUrl)

        var surfaceCallbackCleared = false
        val metrics = controller.openProjection(
            hostClassName = "com.shilapi.xcertplay.CarPlayHostActivity",
            hasActiveNavigation = false,
            onSurfaceChanged = { surface, _, _ ->
                if (surface == null) surfaceCallbackCleared = true
            },
        )
        assertNotNull(metrics)
        assertTrue(controller.isProjectionOpen)
        assertEquals(1, showCount)

        // 同步媒体歌名/单句歌词
        assertEquals(
            DimClusterBridge.PushStatus.PUSHED,
            controller.publishMediaMetadata(
                DimClusterBridge.ClusterDimMediaInfo(
                    title = "夜曲",
                    artist = "周杰伦",
                    isPlaying = true,
                    lyricSentence = "一群嗜血的蚂蚁",
                ),
            ),
        )

        // STRMODE / 一键退出：100% 无损归还原车
        controller.closeForStrSleepOrReturn()
        assertFalse(controller.isProjectionOpen)
        assertEquals(1, dismissCount)
        assertTrue(surfaceCallbackCleared)
        assertEquals(
            listOf(
                "tbt:waiting-placeholder",
                "dimSwitch:0:true",
                "presentation:show:4",
                "media:夜曲:一群嗜血的蚂蚁",
                "presentation:dismiss:4",
                "tbt:stopped",
                "dimSwitch:0:false",
                "media:clear",
            ),
            events,
        )
    }

    @Test
    fun autoFlyScreenStaysOnOemClusterUntilNavigationStartsAndRestoresWhenNavigationEnds() {
        val events = mutableListOf<String>()
        var nowMs = 1_000L
        val fakeDimAdapter = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean = true
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean = true
            override fun pushWaitingNavigationPlaceholder(): Boolean {
                events.add("placeholder")
                return true
            }
            override fun pushTbtState(state: DimClusterBridge.ClusterTbtState, incrementalAllowed: Boolean): Boolean {
                events.add("tbt:${state.active}:${state.turnId}")
                return true
            }
            override fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ): Boolean {
                events.add("dim:$appType:$enabled")
                return true
            }
            override fun notifyTurnByTurnStopped(): Boolean {
                events.add("tbt:stopped")
                return true
            }
            override fun restoreOriginalCluster(): Boolean = true
            override fun close() = Unit
        }
        val dimBridge = DimClusterBridge(adapter = fakeDimAdapter, minPushIntervalMs = 0L, clockMs = { nowMs++ })
        val displayBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
            override fun listCandidates() = listOf(
                ClusterMapPresentationController.DisplayCandidate(4, "DashboardMapDisplay", 1920, 720),
            )
            override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
        }
        val presentationFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
            override fun create(
                displayId: Int,
                onSurfaceChanged: (Surface?, Int, Int) -> Unit,
            ): ClusterMapPresentationController.PresentationHandle =
                object : ClusterMapPresentationController.PresentationHandle {
                    override val displayId: Int = displayId
                    override fun show() { events.add("show:$displayId") }
                    override fun dismiss() { events.add("dismiss:$displayId") }
                }
        }
        val controller = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = dimBridge,
            displayBackend = displayBackend,
            presentationFactory = presentationFactory,
        )

        // 1) 连上 CarPlay 预绑定会话：绝不点亮飞屏，100% 保持原车默认仪表
        controller.bindHostSessionForAutoNavigation(
            hostClassName = "com.shilapi.xcertplay.CarPlayHostActivity",
            autoFlyEnabled = true,
            onSurfaceChanged = { _, _, _ -> },
        )
        assertFalse(controller.isProjectionOpen)
        assertTrue(events.isEmpty())

        // 2) 高德点击「开始导航」(0x5201 route-state=1) -> 自动点亮正前方仪表飞屏
        val navStart = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1)
            string(3, "世纪大道")
            u32(6, 300L)
            u32(7, 4200L)
            u32(9, 180L)
        }
        controller.onRouteGuidanceFrame(navStart)
        assertTrue(controller.isProjectionOpen)

        // 3) 高德点击「结束导航」(0x5201 route-state=0) -> 自动关闭飞屏退回原车默认仪表
        val navStop = Iap2Messages.buildRaw(0x5201) {
            u8(1, 0)
        }
        controller.onRouteGuidanceFrame(navStop)
        assertFalse(controller.isProjectionOpen)

        // 4) 同一行程再次点「开始导航」-> 仍能自动再次飞屏到正前方小屏
        controller.onRouteGuidanceFrame(navStart)
        assertTrue(controller.isProjectionOpen)
    }

    @Test
    fun autoFlyScreenOpensOnSessionBindWhenPhoneWasAlreadyNavigatingDuringIap2Handshake() {
        var nowMs = 2_000L
        val fakeDimAdapter = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean = true
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean = true
            override fun pushWaitingNavigationPlaceholder(): Boolean = true
            override fun pushTbtState(state: DimClusterBridge.ClusterTbtState, incrementalAllowed: Boolean): Boolean = true
            override fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ): Boolean = true
            override fun notifyTurnByTurnStopped(): Boolean = true
            override fun restoreOriginalCluster(): Boolean = true
            override fun close() = Unit
        }
        val controller = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = DimClusterBridge(adapter = fakeDimAdapter, minPushIntervalMs = 0L, clockMs = { nowMs++ }),
            displayBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
                override fun listCandidates() = listOf(
                    ClusterMapPresentationController.DisplayCandidate(4, "DashboardMapDisplay", 1920, 720),
                )
                override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
            },
            presentationFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
                override fun create(
                    displayId: Int,
                    onSurfaceChanged: (Surface?, Int, Int) -> Unit,
                ): ClusterMapPresentationController.PresentationHandle =
                    object : ClusterMapPresentationController.PresentationHandle {
                        override val displayId: Int = displayId
                        override fun show() = Unit
                        override fun dismiss() = Unit
                    }
            },
        )

        // 上车前手机高德已处于导航中：iAP2 0x5201 早于 AirPlay 主画面绑定到达
        val navStart = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1)
            string(3, "迎宾大道")
            u32(6, 500L)
        }
        controller.onRouteGuidanceFrame(navStart)
        assertFalse(controller.isProjectionOpen)

        // AirPlay 画面就绪预绑定会话瞬间，立即补点亮仪表飞屏
        controller.bindHostSessionForAutoNavigation(
            hostClassName = "com.shilapi.xcertplay.CarPlayHostActivity",
            autoFlyEnabled = true,
            onSurfaceChanged = { _, _, _ -> },
        )
        assertTrue(controller.isProjectionOpen)
    }

    @Test
    fun manualThreeFingerDismissMidNavDoesNotReopenOnTickAndManualLeftSwipeStillAutoClosesOnNavEnd() {
        var nowMs = 3_000L
        val fakeDimAdapter = object : DimClusterBridge.DimReflectionAdapter {
            override val isAvailable: Boolean = true
            override fun pushNavigationInfo(turn: DimClusterBridge.ClusterNavTurn): Boolean = true
            override fun pushDigitalStatusCard(
                telemetry: DimClusterBridge.ClusterDigitalTelemetry,
                formattedLine: String,
            ): Boolean = true
            override fun pushWaitingNavigationPlaceholder(): Boolean = true
            override fun pushTbtState(state: DimClusterBridge.ClusterTbtState, incrementalAllowed: Boolean): Boolean = true
            override fun setPresentationToDimSwitch(
                appType: Int,
                packageName: String,
                className: String,
                enabled: Boolean,
            ): Boolean = true
            override fun notifyTurnByTurnStopped(): Boolean = true
            override fun restoreOriginalCluster(): Boolean = true
            override fun close() = Unit
        }
        val controller = ClusterMapPresentationController(
            packageName = "com.xili.xingrui.carplay",
            dimBridge = DimClusterBridge(adapter = fakeDimAdapter, minPushIntervalMs = 0L, clockMs = { nowMs++ }),
            displayBackend = object : ClusterMapPresentationController.ClusterDisplayBackend {
                override fun listCandidates() = listOf(
                    ClusterMapPresentationController.DisplayCandidate(4, "DashboardMapDisplay", 1920, 720),
                )
                override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable = Closeable {}
            },
            presentationFactory = object : ClusterMapPresentationController.ClusterPresentationFactory {
                override fun create(
                    displayId: Int,
                    onSurfaceChanged: (Surface?, Int, Int) -> Unit,
                ): ClusterMapPresentationController.PresentationHandle =
                    object : ClusterMapPresentationController.PresentationHandle {
                        override val displayId: Int = displayId
                        override fun show() = Unit
                        override fun dismiss() = Unit
                    }
            },
        )
        controller.bindHostSessionForAutoNavigation(
            hostClassName = "com.shilapi.xcertplay.CarPlayHostActivity",
            autoFlyEnabled = true,
            onSurfaceChanged = { _, _, _ -> },
        )

        val navActiveTick1 = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1)
            string(3, "西湖大道")
            u32(6, 300L)
        }
        val navActiveTick2 = Iap2Messages.buildRaw(0x5201) {
            u8(1, 1)
            string(3, "西湖大道")
            u32(6, 260L)
        }
        val navInactive = Iap2Messages.buildRaw(0x5201) {
            u8(1, 0)
        }

        // 1) 开始导航自动飞屏
        controller.onRouteGuidanceFrame(navActiveTick1)
        assertTrue(controller.isProjectionOpen)

        // 2) 导航途中车主三指右滑收屏 -> 后续距离刷新帧 (active=1) 绝不能违背车主意愿再次强弹抢屏
        controller.dismissProjectionKeepSessionBinding(manualDismiss = true)
        assertFalse(controller.isProjectionOpen)
        controller.onRouteGuidanceFrame(navActiveTick2)
        assertFalse(controller.isProjectionOpen)

        // 3) 导航结束后复位，下一次重新点「开始导航」仍正常自动飞屏
        controller.onRouteGuidanceFrame(navInactive)
        assertFalse(controller.isProjectionOpen)

        // 4) 未导航时车主先三指左滑打开巡航地图 -> 空闲 active=0 帧不误关；随后开始导航并在到达时结束导航 -> 自动退回原车仪表
        controller.openProjection(
            hostClassName = "com.shilapi.xcertplay.CarPlayHostActivity",
            hasActiveNavigation = null,
            manualPinned = null,
            onSurfaceChanged = { _, _, _ -> },
        )
        assertTrue(controller.isProjectionOpen)
        controller.onRouteGuidanceFrame(navInactive)
        assertTrue(controller.isProjectionOpen) // 未曾开始导航，空闲帧不误关手动飞屏

        controller.onRouteGuidanceFrame(navActiveTick1) // 开始导航接管会话
        assertTrue(controller.isProjectionOpen)
        controller.onRouteGuidanceFrame(navInactive) // 结束导航下降沿 -> 自动退回原车仪表
        assertFalse(controller.isProjectionOpen)
    }
}
