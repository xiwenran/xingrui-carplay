package com.shilapi.xcertplay.xingrui.cluster

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * 25 款吉利星瑞 10.2 寸正前方全液晶仪表零侵入飞屏控制器：
 * - 显式排除中控主屏 (displayId == 0) 与中控桌面内嵌伪屏 (ActivityViewVirtualDisplay)；
 * - 仅匹配名称为 "DashboardMapDisplay"（或含 dashboard/cluster/instrument）的真实仪表屏，
 *   并在点亮后通过 Display.getRealSize() 动态获取真实物理宽高配置 AirPlay 副屏 (SCREEN_TYPE_ALT=111, 30fps)；
 * - 零破坏点亮链路（禁用 Pine Hook / system_server 注入 / pm disable）：
 *   1) DimClusterBridge 推送非零 TBT（无导航时推 "等待导航" 占位卡激活 notifyNavigationStatus(2)）；
 *   2) setPresentationToDimSwitch(..., true) 点亮仪表屏；
 *   3) 标准 android.app.Presentation (FLAG_NOT_TOUCHABLE) 全屏 SurfaceView 直出硬件零拷贝 Surface；
 *   4) IMediaInteraction 同步歌名/歌手/单句歌词；
 * - STRMODE <=100ms 或一键退出时同步执行 dismiss() + notifyTurnByTurnStopped() + setPresentationToDimSwitch(..., false)，
 *   100% 无损归还原车仪表。
 */
class ClusterMapPresentationController(
    private val packageName: String,
    private val dimBridge: DimClusterBridge,
    private val displayBackend: ClusterDisplayBackend,
    private val presentationFactory: ClusterPresentationFactory,
) : Closeable {
    constructor(
        context: Context,
        dimBridge: DimClusterBridge = DimClusterBridge(context.applicationContext),
    ) : this(
        packageName = context.applicationContext.packageName,
        dimBridge = dimBridge,
        displayBackend = AndroidClusterDisplayBackend(context.applicationContext),
        presentationFactory = AndroidClusterPresentationFactory(context.applicationContext),
    )

    /** 绑定或清理当前前台宿主 Activity 弱引用，避免在 FLAG_PRESENTATION=false 副屏上因无 Activity Token 抛 BadTokenException。 */
    fun updateHostUiContext(hostContext: Context?) {
        (presentationFactory as? AndroidClusterPresentationFactory)?.updateHostUiContext(hostContext)
    }

    data class DisplayCandidate(
        val displayId: Int,
        val name: String,
        val widthPx: Int,
        val heightPx: Int,
        val isPresentationDisplay: Boolean = false,
    )

    data class ClusterDisplayMetrics(
        val displayId: Int,
        val name: String,
        val widthPx: Int,
        val heightPx: Int,
        val fps: Int = CLUSTER_FPS,
    ) {
        fun toAirPlayDisplayConfig(): AirPlayDisplayConfig = AirPlayDisplayConfig(
            widthPixels = widthPx.coerceAtLeast(MIN_DIMENSION_PX),
            heightPixels = heightPx.coerceAtLeast(MIN_DIMENSION_PX),
            fps = fps.coerceAtMost(CLUSTER_FPS),
            primaryInputDevice = 0,
            initialUrl = AirPlayInfoPlist.DEFAULT_CLUSTER_INITIAL_URL,
        )
    }

    interface ClusterDisplayBackend {
        fun listCandidates(): List<DisplayCandidate>
        fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable?
    }

    interface PresentationHandle {
        val displayId: Int
        fun show()
        fun dismiss()
    }

    interface ClusterPresentationFactory {
        fun create(
            displayId: Int,
            onSurfaceChanged: (Surface?, Int, Int) -> Unit,
        ): PresentationHandle?
    }

    private val lock = Any()
    private val routeParser = ClusterRouteGuidanceParser()
    private val asyncRetryHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()
    private var activePresentation: PresentationHandle? = null
    private var displayListenerHandle: Closeable? = null
    private var surfaceCallback: ((Surface?, Int, Int) -> Unit)? = null
    private var currentHostClassName: String = ""
    private var activeMetrics: ClusterDisplayMetrics? = null
    private var projectionRequested = false
    private var manualPinnedOpen = false
    private var autoOpenOnNavigation = true
    private var hasRealGuidance = false
    private var userDismissedDuringCurrentNav = false

    private val stagedWarmupRunnable = object : Runnable {
        private var stepIndex = 0

        fun scheduleFresh() {
            val h = asyncRetryHandler ?: return
            h.removeCallbacks(this)
            stepIndex = 0
            h.postDelayed(this, WARMUP_RETRY_DELAYS_MS[0])
        }

        fun cancel() {
            asyncRetryHandler?.removeCallbacks(this)
            stepIndex = 0
        }

        override fun run() {
            val stillRequested: Boolean
            val activeNav: Boolean
            synchronized(lock) {
                stillRequested = projectionRequested
                activeNav = hasRealGuidance
            }
            if (!stillRequested) return
            // 冷启动初期 mPowerOperation 或 DashboardMapDisplay 可能滞后 0.2~2.5s 就绪，阶梯温和补推三要素
            if (!activeNav && !dimBridge.isProjectionConfirmedBySystem()) {
                dimBridge.pushWaitingNavigationPlaceholder()
            }
            tryAttachPendingDisplay()
            reassertProjectionIfActive()
            val attachedAndConfirmed = synchronized(lock) { activePresentation != null } &&
                dimBridge.isProjectionConfirmedBySystem()
            stepIndex++
            if (!attachedAndConfirmed && stepIndex < WARMUP_RETRY_DELAYS_MS.size) {
                asyncRetryHandler?.postDelayed(this, WARMUP_RETRY_DELAYS_MS[stepIndex])
            }
        }
    }

    val isProjectionOpen: Boolean get() = synchronized(lock) { activePresentation != null }
    val isProjectionRequestedOrOpen: Boolean
        get() = synchronized(lock) { activePresentation != null || projectionRequested }
    val currentDisplayMetrics: ClusterDisplayMetrics? get() = synchronized(lock) { activeMetrics }

    /** 导出正前方 10.2" 仪表飞屏状态机 + 实时副屏列表 + DimClusterBridge 诊断快照。 */
    fun formatDiagnosticSnapshot(): String {
        val projOpen: Boolean
        val projReq: Boolean
        val manualPin: Boolean
        val autoOpen: Boolean
        val realNav: Boolean
        val metrics: ClusterDisplayMetrics?
        synchronized(lock) {
            projOpen = activePresentation != null
            projReq = projectionRequested
            manualPin = manualPinnedOpen
            autoOpen = autoOpenOnNavigation
            realNav = hasRealGuidance
            metrics = activeMetrics
        }
        val candidates = runCatching { displayBackend.listCandidates() }.getOrDefault(emptyList())
        val selected = selectDashboardDisplay(candidates)
        return buildString {
            appendLine(
                "ClusterMapCtrl: open=$projOpen requested=$projReq manualPinned=$manualPin " +
                    "autoOnNav=$autoOpen hasGuidance=$realNav activeMetrics=$metrics",
            )
            appendLine(
                "DisplayCandidates(${candidates.size}): " + candidates.joinToString(" | ") {
                    "id=${it.displayId} name=\"${it.name}\" ${it.widthPx}x${it.heightPx} pres=${it.isPresentationDisplay}"
                },
            )
            appendLine("SelectedDashboard=${selected?.let { "id=${it.displayId} name=\"${it.name}\"" } ?: "<none>"}")
            append(dimBridge.formatDiagnosticSnapshot())
        }.trimEnd()
    }

    /**
     * CarPlay 会话连接后仅预绑定宿主 Surface 回调，平时保持原车默认仪表不抢屏；
     * 若上车前手机已在导航途中（iAP2 0x5201 先于 AirPlay 画面绑定到达），绑定瞬间自动补点亮仪表飞屏。
     */
    fun bindHostSessionForAutoNavigation(
        hostClassName: String,
        autoFlyEnabled: Boolean = true,
        onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ) {
        val shouldOpenImmediately: Boolean
        synchronized(lock) {
            currentHostClassName = hostClassName
            surfaceCallback = onSurfaceChanged
            autoOpenOnNavigation = autoFlyEnabled
            shouldOpenImmediately = autoFlyEnabled &&
                hasRealGuidance &&
                !userDismissedDuringCurrentNav &&
                !projectionRequested &&
                hostClassName.isNotBlank()
        }
        if (shouldOpenImmediately) {
            openProjection(
                hostClassName = hostClassName,
                hasActiveNavigation = true,
                manualPinned = false,
                onSurfaceChanged = onSurfaceChanged,
            )
        }
    }

    fun setAutoOpenOnNavigation(enabled: Boolean) {
        val shouldCloseAutoNow: Boolean
        val shouldOpenAutoNow: Boolean
        val hostCls: String
        val cb: ((Surface?, Int, Int) -> Unit)?
        synchronized(lock) {
            autoOpenOnNavigation = enabled
            if (enabled) {
                userDismissedDuringCurrentNav = false
            }
            hostCls = currentHostClassName
            cb = surfaceCallback
            shouldCloseAutoNow = !enabled && projectionRequested && !manualPinnedOpen
            shouldOpenAutoNow = enabled &&
                hasRealGuidance &&
                !projectionRequested &&
                hostCls.isNotBlank() &&
                cb != null
        }
        if (shouldCloseAutoNow) {
            dismissProjectionKeepSessionBinding()
        } else if (shouldOpenAutoNow && cb != null) {
            openProjection(
                hostClassName = hostCls,
                hasActiveNavigation = true,
                manualPinned = false,
                onSurfaceChanged = cb,
            )
        }
    }

    /** 注册到一键彻底退出归还原车协调器（优先于普通桥最先收屏归还）。 */
    fun bindReturnHook(hookId: String = "cluster-map-presentation", order: Int = 10) {
        CarReturnCoordinator.registerHook(id = hookId, order = order) {
            closeForStrSleepOrReturn()
        }
    }

    /** 探测真实仪表屏（显式排除 ActivityViewVirtualDisplay）并按真实物理宽高生成指标。 */
    fun resolveDashboardDisplay(): ClusterDisplayMetrics? {
        val candidate = selectDashboardDisplay(displayBackend.listCandidates()) ?: return null
        return ClusterDisplayMetrics(
            displayId = candidate.displayId,
            name = candidate.name,
            widthPx = candidate.widthPx,
            heightPx = candidate.heightPx,
            fps = CLUSTER_FPS,
        )
    }

    /**
     * 基于当前探测到的仪表真实尺寸构建 AirPlay 副屏配置（SCREEN_TYPE_ALT = 111, 30fps）：
     * - 25 款星瑞实车冷启动未点亮 DimSwitch 前 DisplayManager 尚未挂载 "DashboardMapDisplay"；
     * - 因此当 autoOpenOnNavigation 启用且 dimBridge.isAvailable 为 true 时，固定预声明 1920x720@30fps 副屏，
     *   确保 AirPlay 握手阶段成功协商 altScreen + uiContext，开始导航或三指飞屏时立即可出流。
     */
    fun buildAirPlayClusterConfig(): AirPlayDisplayConfig? {
        resolveDashboardDisplay()?.let { return it.toAirPlayDisplayConfig() }
        val enabled = synchronized(lock) { autoOpenOnNavigation }
        if (!enabled || !dimBridge.isAvailable) return null
        return AirPlayDisplayConfig(
            widthPixels = FALLBACK_CLUSTER_WIDTH_PX,
            heightPixels = FALLBACK_CLUSTER_HEIGHT_PX,
            fps = CLUSTER_FPS,
            primaryInputDevice = 0,
            initialUrl = AirPlayInfoPlist.DEFAULT_CLUSTER_INITIAL_URL,
        )
    }

    /**
     * 打开正前方 10.2 寸液晶仪表飞屏：
     * 1) 推送非零 TBT（无导航时自动推占位卡触发 notifyNavigationStatus(2)）；
     * 2) 调用 setPresentationToDimSwitch(..., true) 点亮仪表屏；
     * 3) 若 "DashboardMapDisplay" 已在线立即挂载 Presentation + SurfaceView；否则监听 Display 热插拔就绪即挂载。
     */
    fun openProjection(
        hostClassName: String,
        hasActiveNavigation: Boolean? = null,
        manualPinned: Boolean? = null,
        onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ): ClusterDisplayMetrics? {
        val candidate: DisplayCandidate?
        val effectiveActiveNav: Boolean
        synchronized(lock) {
            effectiveActiveNav = hasActiveNavigation ?: hasRealGuidance
            projectionRequested = true
            manualPinnedOpen = manualPinned ?: !effectiveActiveNav
            userDismissedDuringCurrentNav = false
            currentHostClassName = hostClassName
            surfaceCallback = onSurfaceChanged
            if (hasActiveNavigation != null) {
                hasRealGuidance = hasActiveNavigation
            }
        }

        if (!effectiveActiveNav) {
            dimBridge.pushWaitingNavigationPlaceholder()
        }
        val appType = if (effectiveActiveNav) DimClusterBridge.APP_TYPE_AMAP else DimClusterBridge.APP_TYPE_DEFAULT
        dimBridge.setPresentationToDimSwitch(appType, packageName, hostClassName, true)

        candidate = selectDashboardDisplay(displayBackend.listCandidates())
        if (candidate != null) {
            val attached = attachPresentation(candidate, onSurfaceChanged)
            if (!dimBridge.isProjectionConfirmedBySystem()) {
                stagedWarmupRunnable.scheduleFresh()
            }
            return attached
        }

        // 若仪表虚拟屏或 mPowerOperation 在 setPresentationToDimSwitch 之后延迟就绪，注册热插拔监听 + 阶梯补推
        synchronized(lock) {
            if (displayListenerHandle == null && projectionRequested) {
                displayListenerHandle = runCatching {
                    displayBackend.registerDisplayListener {
                        tryAttachPendingDisplay()
                    }
                }.getOrNull()
            }
        }
        stagedWarmupRunnable.scheduleFresh()
        return null
    }

    /**
     * 接收 CarPlayController.routeGuidanceListener 转发的 iAP2 0x5201/0x5202/0x5204 帧：
     * - 开始导航上升沿（或当前导航未曾被用户手动三指右滑收起）：自动点亮正前方 10.2 寸仪表飞屏并推送 TBT；
     * - 导航途中若用户曾三指右滑收起（userDismissedDuringCurrentNav == true）：后续持续 active 刷新帧不再强弹抢屏；
     * - 结束导航下降沿（wasNavigating -> !state.active）：无论自动弹出还是中途三指左滑打开，一律自动退回原车默认仪表。
     */
    fun onRouteGuidanceFrame(frame: Iap2Frame): DimClusterBridge.PushStatus? {
        val state = runCatching { routeParser.onFrame(frame) }.getOrNull() ?: return null
        val shouldAutoOpen: Boolean
        val shouldSwitchToAmapMode: Boolean
        val shouldPushTbt: Boolean
        val shouldAutoCloseOnNavEnd: Boolean
        val hostCls: String
        val cb: ((Surface?, Int, Int) -> Unit)?
        synchronized(lock) {
            val wasNavigating = hasRealGuidance
            val navJustStarted = !wasNavigating && state.active
            val navJustEnded = wasNavigating && !state.active
            hasRealGuidance = state.active
            if (navJustStarted || !state.active) {
                userDismissedDuringCurrentNav = false
            }
            if (state.active) {
                // 一旦进入真实导航，接管此前可能通过三指左滑打开的巡航态，确保导航结束时能自动退回原车仪表
                manualPinnedOpen = false
            }
            hostCls = currentHostClassName
            cb = surfaceCallback
            shouldAutoOpen = state.active &&
                autoOpenOnNavigation &&
                !userDismissedDuringCurrentNav &&
                !projectionRequested &&
                hostCls.isNotBlank() &&
                cb != null
            shouldSwitchToAmapMode = navJustStarted && projectionRequested && hostCls.isNotBlank()
            shouldPushTbt = state.active && (projectionRequested || shouldAutoOpen)
            shouldAutoCloseOnNavEnd = navJustEnded && projectionRequested
        }
        return if (state.active) {
            if (shouldSwitchToAmapMode) {
                dimBridge.setPresentationToDimSwitch(
                    DimClusterBridge.APP_TYPE_AMAP,
                    packageName,
                    hostCls,
                    true,
                )
            }
            val status = if (shouldPushTbt) {
                dimBridge.pushTbtState(state)
            } else {
                null
            }
            if (shouldAutoOpen && cb != null) {
                openProjection(
                    hostClassName = hostCls,
                    hasActiveNavigation = true,
                    manualPinned = false,
                    onSurfaceChanged = cb,
                )
            }
            status
        } else {
            if (shouldAutoCloseOnNavEnd) {
                dismissProjectionKeepSessionBinding(manualDismiss = false)
                DimClusterBridge.PushStatus.PUSHED
            } else if (isProjectionOpen) {
                // 未导航时通过三指左滑打开的巡航地图：收到空闲 active=false 帧保持巡航占位不误关
                dimBridge.pushWaitingNavigationPlaceholder()
            } else {
                dimBridge.notifyTurnByTurnStopped()
                DimClusterBridge.PushStatus.PUSHED
            }
        }
    }

    /**
     * 结束导航自动退回或三指右滑手动收屏：关闭仪表 Presentation 并退回原车默认仪表，
     * 保留当前会话的 surfaceCallback 预绑定；若是在导航进行中由用户手动三指右滑收起（manualDismiss=true），
     * 标记本次导航不再被后续距离刷新帧自动重弹，直至下次新发起导航或用户手动三指左滑。
     */
    fun dismissProjectionKeepSessionBinding(manualDismiss: Boolean = false) {
        val presentation: PresentationHandle?
        val listener: Closeable?
        val callback: ((Surface?, Int, Int) -> Unit)?
        val hostCls: String
        synchronized(lock) {
            if (manualDismiss && hasRealGuidance) {
                userDismissedDuringCurrentNav = true
            }
            if (!manualDismiss) {
                hasRealGuidance = false
                userDismissedDuringCurrentNav = false
            }
            projectionRequested = false
            manualPinnedOpen = false
            presentation = activePresentation
            activePresentation = null
            listener = displayListenerHandle
            displayListenerHandle = null
            activeMetrics = null
            callback = surfaceCallback
            hostCls = currentHostClassName.ifBlank { packageName }
        }
        stagedWarmupRunnable.cancel()
        runCatching { listener?.close() }
        if (presentation != null) {
            runCatching { presentation.dismiss() }
            runCatching { callback?.invoke(null, 0, 0) }
        }
        runCatching { dimBridge.notifyTurnByTurnStopped() }
        runCatching {
            dimBridge.setPresentationToDimSwitch(
                DimClusterBridge.APP_TYPE_DEFAULT,
                packageName,
                hostCls,
                false,
            )
        }
    }

    /** 通过 IMediaInteraction 同步歌名、歌手、进度与单句歌词到仪表盘媒体卡片。 */
    fun publishMediaMetadata(media: DimClusterBridge.ClusterDimMediaInfo): DimClusterBridge.PushStatus =
        dimBridge.pushMediaPlayback(media)

    /**
     * 当 AirPlay 111 副屏视频流首帧到达（对齐亿咖通 DASHBOARD_FIRST_DRAW）时立即重申仪表切屏指令，
     * 确保副屏 Surface 已真正出画后再触发仪表中央主区域从车模页切至全屏地图页。
     */
    fun onAltScreenStreamReady() {
        reassertProjectionIfActive()
    }

    /**
     * 前台活跃飞屏期轻量保活重申（仅在宿主 RESUMED 前台 4s 节拍调用，后台/熄火 0 运行）：
     * 对齐 DiPlay-ECARX / coplay-ecarx 实车经验，防止亿咖通仪表服务因瞬态开关超时掉回默认车模视图。
     */
    fun reassertProjectionIfActive(): Boolean {
        val displayId: Int
        val activeNav: Boolean
        val hostCls: String
        synchronized(lock) {
            if (!projectionRequested) return false
            displayId = activeMetrics?.displayId ?: 0
            activeNav = hasRealGuidance
            hostCls = currentHostClassName.ifBlank { packageName }
        }
        if (displayId <= 0) {
            // 若此前等待副屏挂载，顺手复查一次 DisplayManager
            tryAttachPendingDisplay()
        }
        val appType = if (activeNav) DimClusterBridge.APP_TYPE_AMAP else DimClusterBridge.APP_TYPE_DEFAULT
        val resolvedDisplayId = synchronized(lock) { activeMetrics?.displayId ?: displayId }
        return dimBridge.reassertActiveDimPresentation(
            displayId = resolvedDisplayId,
            appType = appType,
            packageName = packageName,
            className = hostCls,
        )
    }

    /**
     * STRMODE 熄火（<=100ms 零耗电红线）或一键退出归还原车仪表：
     * 立即 dismiss() + notifyTurnByTurnStopped() + setPresentationToDimSwitch(..., false) + clearMediaPlayback()，
     * 绝不启动任何后台 12 秒长轮询线程。
     */
    fun closeForStrSleepOrReturn() {
        val presentation: PresentationHandle?
        val listener: Closeable?
        val callback: ((Surface?, Int, Int) -> Unit)?
        val hostCls: String
        synchronized(lock) {
            projectionRequested = false
            manualPinnedOpen = false
            hasRealGuidance = false
            userDismissedDuringCurrentNav = false
            presentation = activePresentation
            activePresentation = null
            listener = displayListenerHandle
            displayListenerHandle = null
            callback = surfaceCallback
            surfaceCallback = null
            activeMetrics = null
            hostCls = currentHostClassName.ifBlank { packageName }
        }

        routeParser.reset()
        stagedWarmupRunnable.cancel()
        runCatching { listener?.close() }
        if (presentation != null) {
            runCatching { presentation.dismiss() }
            runCatching { callback?.invoke(null, 0, 0) }
        }
        runCatching { dimBridge.notifyTurnByTurnStopped() }
        runCatching {
            dimBridge.setPresentationToDimSwitch(
                DimClusterBridge.APP_TYPE_DEFAULT,
                packageName,
                hostCls,
                false,
            )
        }
        runCatching { dimBridge.clearMediaPlayback() }
    }

    override fun close() {
        closeForStrSleepOrReturn()
    }

    private fun tryAttachPendingDisplay() {
        val callback: ((Surface?, Int, Int) -> Unit)?
        synchronized(lock) {
            if (!projectionRequested || activePresentation != null) return
            callback = surfaceCallback
        }
        val candidate = selectDashboardDisplay(displayBackend.listCandidates()) ?: return
        if (callback != null) {
            attachPresentation(candidate, callback)
        }
    }

    private fun attachPresentation(
        candidate: DisplayCandidate,
        onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ): ClusterDisplayMetrics? {
        // 对齐 cp10-oem notifyClusterDisplaySource：副屏 SurfaceView 真正就绪瞬间二次巩固显示源与电源投屏开关
        val wrappedCallback: (Surface?, Int, Int) -> Unit = { surface, w, h ->
            onSurfaceChanged(surface, w, h)
            if (surface != null && surface.isValid) {
                runCatching { reassertProjectionIfActive() }
            }
        }
        val handle = runCatching {
            presentationFactory.create(candidate.displayId, wrappedCallback)
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Create cluster presentation failed: ${LogSanitizer.sanitize(err.message)}") }
        }.getOrNull() ?: return null

        val metrics = ClusterDisplayMetrics(
            displayId = candidate.displayId,
            name = candidate.name,
            widthPx = candidate.widthPx,
            heightPx = candidate.heightPx,
            fps = CLUSTER_FPS,
        )
        val listenerToClose: Closeable?
        synchronized(lock) {
            if (!projectionRequested) {
                runCatching { handle.dismiss() }
                return null
            }
            activePresentation?.let { prev -> runCatching { prev.dismiss() } }
            activePresentation = handle
            activeMetrics = metrics
            listenerToClose = displayListenerHandle
            displayListenerHandle = null
        }
        runCatching { listenerToClose?.close() }
        runCatching { handle.show() }.onFailure { err ->
            runCatching { Log.w(TAG, "Show cluster presentation failed: ${LogSanitizer.sanitize(err.message)}") }
            synchronized(lock) {
                if (activePresentation === handle) {
                    activePresentation = null
                    activeMetrics = null
                }
            }
            return null
        }
        return metrics
    }

    /** Android 真机 DisplayManager 后端（通过 Display.getRealSize 动态获取真实物理宽高）。 */
    private class AndroidClusterDisplayBackend(
        private val appContext: Context,
    ) : ClusterDisplayBackend {
        private val displayManager =
            appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

        override fun listCandidates(): List<DisplayCandidate> {
            val dm = displayManager ?: return emptyList()
            val merged = LinkedHashMap<Int, Display>()
            runCatching { dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) }
                .getOrNull()
                ?.forEach { merged[it.displayId] = it }
            runCatching { dm.displays }
                .getOrNull()
                ?.forEach { merged.putIfAbsent(it.displayId, it) }

            return merged.values.map { display ->
                val size = readRealDisplaySize(display)
                val isPres = (display.flags and Display.FLAG_PRESENTATION) != 0
                DisplayCandidate(
                    displayId = display.displayId,
                    name = display.name.orEmpty(),
                    widthPx = size.first,
                    heightPx = size.second,
                    isPresentationDisplay = isPres,
                )
            }
        }

        override fun registerDisplayListener(onDisplaysChanged: () -> Unit): Closeable? {
            val dm = displayManager ?: return null
            val handler = Handler(Looper.getMainLooper())
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) = onDisplaysChanged()
                override fun onDisplayRemoved(displayId: Int) = Unit
                override fun onDisplayChanged(displayId: Int) = onDisplaysChanged()
            }
            dm.registerDisplayListener(listener, handler)
            return Closeable { runCatching { dm.unregisterDisplayListener(listener) } }
        }

        @Suppress("DEPRECATION")
        private fun readRealDisplaySize(display: Display): Pair<Int, Int> {
            val pt = Point()
            runCatching { display.getRealSize(pt) }
            if (pt.x > 0 && pt.y > 0) {
                return pt.x to pt.y
            }
            val mode = runCatching { display.mode }.getOrNull()
            val w = mode?.physicalWidth?.takeIf { it > 0 } ?: FALLBACK_CLUSTER_WIDTH_PX
            val h = mode?.physicalHeight?.takeIf { it > 0 } ?: FALLBACK_CLUSTER_HEIGHT_PX
            return w to h
        }
    }

    /**
     * 标准 android.app.Presentation + DisplayContext 直挂双通道容错工厂：
     * - 优先绑定存活的前台 Activity Context 执行标准 Presentation.show()；
     * - 针对 003355 探针测出 E02 实车副屏 FLAG_PRESENTATION == false 的特性，若标准 Presentation 因无 Token
     *   抛 BadTokenException / InvalidDisplayException，当场零侵入回退至副屏 DisplayContext WindowManager 直挂全屏 SurfaceView。
     */
    private class AndroidClusterPresentationFactory(
        private val appContext: Context,
    ) : ClusterPresentationFactory {
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var hostUiContextRef: WeakReference<Context>? = null

        fun updateHostUiContext(hostContext: Context?) {
            if (hostContext == null) {
                hostUiContextRef = null
            } else if (hostContext is Activity) {
                hostUiContextRef = WeakReference(hostContext)
            }
        }

        private fun resolveBestOuterContext(): Context {
            val act = hostUiContextRef?.get() as? Activity
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                return act
            }
            return appContext
        }

        override fun create(
            displayId: Int,
            onSurfaceChanged: (Surface?, Int, Int) -> Unit,
        ): PresentationHandle? {
            val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
            val display = dm.getDisplay(displayId) ?: return null
            return object : PresentationHandle {
                override val displayId: Int = displayId
                @Volatile private var dismissed = false
                private var presentation: ClusterMapPresentation? = null
                private var fallbackWm: WindowManager? = null
                private var fallbackView: View? = null

                override fun show() {
                    runOnMain {
                        if (dismissed) return@runOnMain
                        val currentDisplay = dm.getDisplay(displayId) ?: display
                        if (presentation?.isShowing == true || fallbackView != null) return@runOnMain

                        val outerCtx = resolveBestOuterContext()
                        val needOverlayWindowType = outerCtx !is Activity && canUseOverlayWindow(appContext)
                        val shownViaPresentation = runCatching {
                            val instance = ClusterMapPresentation(
                                outerContext = outerCtx,
                                display = currentDisplay,
                                useOverlayWindowType = needOverlayWindowType,
                                onSurfaceChanged = onSurfaceChanged,
                            )
                            instance.show()
                            presentation = instance
                            true
                        }.onFailure { err ->
                            presentation = null
                            runCatching {
                                Log.w(
                                    TAG,
                                    "Standard Presentation.show failed on display=$displayId, trying DisplayContext fallback: " +
                                        LogSanitizer.sanitize(err.message),
                                )
                            }
                        }.getOrDefault(false)

                        if (!shownViaPresentation && !dismissed) {
                            attachFallbackDisplayWindow(currentDisplay, onSurfaceChanged)
                        }
                    }
                }

                private fun attachFallbackDisplayWindow(
                    targetDisplay: Display,
                    surfaceListener: (Surface?, Int, Int) -> Unit,
                ) {
                    if (!canUseOverlayWindow(appContext)) return
                    runCatching {
                        val dispCtx = appContext.createDisplayContext(targetDisplay)
                        val wm = dispCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
                        val root = buildFullscreenClusterSurfaceContainer(dispCtx, surfaceListener)
                        val lp = WindowManager.LayoutParams(
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.MATCH_PARENT,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.OPAQUE,
                        )
                        wm.addView(root, lp)
                        fallbackWm = wm
                        fallbackView = root
                    }.onFailure { err ->
                        runCatching {
                            Log.w(TAG, "DisplayContext cluster window fallback failed: ${LogSanitizer.sanitize(err.message)}")
                        }
                    }
                }

                override fun dismiss() {
                    dismissed = true
                    runOnMain {
                        val instance = presentation
                        presentation = null
                        if (instance != null) {
                            runCatching {
                                if (instance.isShowing) instance.dismiss()
                            }
                        }
                        val view = fallbackView
                        val wm = fallbackWm
                        fallbackView = null
                        fallbackWm = null
                        if (view != null && wm != null) {
                            runCatching { wm.removeViewImmediate(view) }
                                .onFailure { runCatching { wm.removeView(view) } }
                            runCatching { onSurfaceChanged(null, 0, 0) }
                        }
                    }
                }
            }
        }

        private fun canUseOverlayWindow(ctx: Context): Boolean =
            Process.myUid() == Process.SYSTEM_UID ||
                runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

        private fun runOnMain(block: () -> Unit) {
            if (Looper.myLooper() === Looper.getMainLooper()) {
                block()
            } else {
                mainHandler.post(block)
            }
        }
    }

    private class ClusterMapPresentation(
        outerContext: Context,
        display: Display,
        private val useOverlayWindowType: Boolean = false,
        private val onSurfaceChanged: (Surface?, Int, Int) -> Unit,
    ) : Presentation(outerContext, display) {

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.apply {
                if (useOverlayWindowType) {
                    runCatching { setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) }
                }
                setBackgroundDrawable(ColorDrawable(Color.BLACK))
                setFormat(PixelFormat.OPAQUE)
                // 对齐 coplay-ecarx EcarxClusterPresentation：必须同时声明 FLAG_NOT_FOCUSABLE 与 FLAG_NOT_TOUCHABLE，
                // 防止仪表 Presentation 抢夺中控主屏输入焦点或干扰系统栏状态
                addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                )
            }
            setContentView(buildFullscreenClusterSurfaceContainer(context, onSurfaceChanged))
        }
    }

    companion object {
        private const val TAG = "xingrui-cluster-pres"

        private fun buildFullscreenClusterSurfaceContainer(
            ctx: Context,
            onSurfaceChanged: (Surface?, Int, Int) -> Unit,
        ): FrameLayout {
            val root = FrameLayout(ctx).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            val surfaceView = SurfaceView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        val rect = holder.surfaceFrame
                        onSurfaceChanged(holder.surface, rect.width(), rect.height())
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        onSurfaceChanged(holder.surface, width, height)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        onSurfaceChanged(null, 0, 0)
                    }
                })
            }
            root.addView(surfaceView)
            return root
        }

        const val DASHBOARD_DISPLAY_NAME = "DashboardMapDisplay"
        const val EXCLUDED_ACTIVITY_VIEW_PREFIX = "ActivityViewVirtualDisplay"
        const val CLUSTER_FPS = 30
        const val MIN_DIMENSION_PX = 16
        const val FALLBACK_CLUSTER_WIDTH_PX = 1920
        const val FALLBACK_CLUSTER_HEIGHT_PX = 720
        private val WARMUP_RETRY_DELAYS_MS = longArrayOf(200L, 500L, 1_000L, 1_800L, 3_000L)

        /**
         * 纯 JVM 可测真实仪表屏筛选规则（对齐 E02 实车与 DiPlay-ECARX / coplay-ecarx Display 1 HDMI 副屏拓扑）：
         * 1) 显式排除 displayId == 0（中控主屏）；
         * 2) 显式排除 ActivityViewVirtualDisplay*（中控桌面内嵌卡片伪屏）与 Overlay 调试伪屏；
         * 3) 优先精确匹配 "DashboardMapDisplay"；
         * 4) 次选名称含 dashboard / cluster / instrument / hdmi / dim / 仪表 的副屏；
         * 5) 再次选携带 FLAG_PRESENTATION 标志或分辨率符合 1920x720 / 1280x480（宽长比 >= 2.2）的真实物理/虚拟仪表副屏（优先 displayId == 1）。
         */
        fun selectDashboardDisplay(candidates: List<DisplayCandidate>): DisplayCandidate? {
            val filtered = candidates.filter { candidate ->
                candidate.displayId != Display.DEFAULT_DISPLAY &&
                    !candidate.name.startsWith(EXCLUDED_ACTIVITY_VIEW_PREFIX, ignoreCase = true) &&
                    !candidate.name.startsWith("WifiDisplay", ignoreCase = true) &&
                    candidate.widthPx >= MIN_DIMENSION_PX &&
                    candidate.heightPx >= MIN_DIMENSION_PX
            }
            if (filtered.isEmpty()) return null

            filtered.firstOrNull { it.name.equals(DASHBOARD_DISPLAY_NAME, ignoreCase = true) }?.let { return it }

            filtered.firstOrNull { candidate ->
                val lower = candidate.name.lowercase(Locale.US)
                lower.contains("dashboard") ||
                    lower.contains("cluster") ||
                    lower.contains("instrument") ||
                    lower.contains("hdmi") ||
                    lower.contains("dim") ||
                    candidate.name.contains("仪表")
            }?.let { return it }

            val presentationOrClusterAspect = filtered.filter { candidate ->
                val aspect = candidate.widthPx.toFloat() / candidate.heightPx.coerceAtLeast(1).toFloat()
                candidate.isPresentationDisplay ||
                    (candidate.widthPx == FALLBACK_CLUSTER_WIDTH_PX && candidate.heightPx == FALLBACK_CLUSTER_HEIGHT_PX) ||
                    (candidate.widthPx >= 1200 && aspect in 2.15f..3.6f)
            }
            return presentationOrClusterAspect.minByOrNull { if (it.displayId == 1) 0 else it.displayId }
        }
    }
}
