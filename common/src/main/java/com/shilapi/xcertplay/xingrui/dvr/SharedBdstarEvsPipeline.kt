package com.shilapi.xcertplay.xingrui.dvr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import com.shilapi.xcertplay.xingrui.VehicleProbeExporter
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import com.shilapi.xcertplay.xingrui.vision.EvsStreamUiState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全进程唯一单消费者 `bdstar.render.engine` 四路 OES 零拷贝共享管线：
 * 1) `bdstar.render.engine` 的 `"dvr"` 通道仅维护单个绑定消费者，本管线全局只创建 1 个 `SurfaceTexture(1920, 800)`
 *    调用一次 `attachDvrSurface`，在同一个 EGL14 上下文中零 CPU 拷贝同时分发至：
 *    - 实时预览窗口（低速转向盲区浮窗 / 画面预览 Surface，支持单路与四路 UV 裁剪）；
 *    - 外置 U 盘硬件循环录像器（`MediaCodec` `video/avc` 1920×800@15fps `createInputSurface()`）；
 * 2) 车机内置 eMMC 零磨损红线：仅当外置可移动 USB / 存储卡可写卷在线时才启动录像（写入 `<USB>/XingruiDVR/`），
 *    绝不向 `/data` 或 `/sdcard` 内置闪存循环写视频；循环清理严格跳过 `AutoIncidentLocker.LOCKED_DIR_NAME` (`XingruiLockedEvents`)；
 * 3) `STRMODE <= 100ms` 熄火断电红线：`onStrSleepShutdown()` 限时 `<= 35ms` 同步释放输入 `Surface` 与 `MediaCodec` 硬件句柄，
 *    当前未封尾 `.part` 切片不阻塞等待慢速 USB `MediaMuxer.stop()`，下次通电自动清理 `.part` 碎片。
 */
object SharedBdstarEvsPipeline {
    const val USB_DVR_DIR_NAME = "XingruiDVR"
    private const val PART_SUFFIX = ".part"
    private const val SEGMENT_DURATION_MS = 60_000L
    private const val MAX_DEFERRED_SEGMENT_DURATION_MS = 64_000L
    private const val RECORD_FRAME_INTERVAL_MS = 66L // ~15fps 常规巡航
    private const val TOUCH_YIELD_RECORD_FRAME_INTERVAL_MS = 140L // ~7fps 主屏触控翻页优先让路期
    private const val TOUCH_PRIORITY_YIELD_WINDOW_MS = 750L
    private const val RECORD_BITRATE_BPS = 4_000_000
    private const val RECORD_FPS = 15
    private const val MIN_FREE_USB_BYTES = (12L * 1024L * 1024L * 1024L) / 10L // 1.2 GB
    private const val MAX_NORMAL_CLIPS = 360
    private const val MIN_VALID_MP4_BYTES = 4_096L
    private const val STREAM_STALL_REBUILD_MS = 6_000L
    private const val SURFACE_REBUILD_COOLDOWN_MS = 3_000L
    private const val ENCODER_RETRY_BACKOFF_MS = 2_000L

    private val lock = Any()
    private val strSleeping = AtomicBoolean(false)
    @Volatile private var mainScreenYieldUntilElapsedMs: Long = 0L

    @Volatile private var mayAttachToBdstar: Boolean = true
    @Volatile private var avnOffPaused: Boolean = false
    @Volatile private var recordingPreferenceEnabled: Boolean = true
    @Volatile private var externalWritableDvrDir: File? = null
    @Volatile private var onSegmentFinalizedCallback: ((File) -> Unit)? = null

    @Volatile private var previewSurface: Surface? = null
    @Volatile private var previewWidth: Int = 0
    @Volatile private var previewHeight: Int = 0
    @Volatile private var previewMode: EvsCameraViewMode = EvsCameraViewMode.QUAD_ALL
    @Volatile var fisheyeUndistortEnabled: Boolean = true
        private set
    @Volatile private var previewStateListener: ((EvsStreamUiState) -> Unit)? = null
    @Volatile private var latestStreamState: EvsStreamUiState = EvsStreamUiState.PROBING

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var engineSession: EglSharedSession? = null

    val isRecordingActive: Boolean
        get() = engineSession?.isEncoderRunning == true

    val currentExternalDvrDir: File?
        get() = externalWritableDvrDir

    @Volatile private var preferredExternalUsbRootPath: String? = null

    /** 设置优先写入的外置 U 盘根目录（多块车机 USB 盘并存时可按需指定；为空则自动选首块可用外置盘）。 */
    fun setPreferredExternalUsbRootPath(rootPath: String?) {
        preferredExternalUsbRootPath = rootPath?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 列出所有可读写的外置 USB / TF 存储卷（严格排除 /sdcard、/storage/emulated、/data 等车机内置闪存）。 */
    fun listWritableExternalUsbRoots(context: Context): List<File> {
        val candidates = VehicleProbeExporter.detectReadableUsbDirs(context.applicationContext)
        return candidates.filter { usbRoot ->
            val lower = usbRoot.absolutePath.lowercase(Locale.US)
            !lower.contains("/emulated") &&
                !lower.startsWith("/sdcard") &&
                !lower.contains("/data/") &&
                usbRoot.exists() &&
                usbRoot.isDirectory &&
                usbRoot.canWrite()
        }
    }

    /**
     * 仅探测外置可移动且可写的 USB / TF 存储卷，显式排除任何内置 `/sdcard`、`/storage/emulated`、`/data` 路径。
     */
    fun resolveWritableExternalUsbDvrDir(context: Context): File? {
        val writableRoots = listWritableExternalUsbRoots(context)
        val preferred = preferredExternalUsbRootPath
        val ordered = if (preferred != null) {
            writableRoots.sortedBy { if (it.absolutePath == preferred) 0 else 1 }
        } else {
            writableRoots
        }
        for (usbRoot in ordered) {
            val dvrDir = File(usbRoot, USB_DVR_DIR_NAME)
            if ((dvrDir.exists() || runCatching { dvrDir.mkdirs() }.getOrDefault(false)) && dvrDir.canWrite()) {
                return dvrDir
            }
        }
        return null
    }

    /** 配置外置 U 盘自动循环录像目标目录与开关。 */
    fun configureUsbAutoRecording(
        externalDvrDir: File?,
        enabled: Boolean,
        onSegmentFinalized: ((File) -> Unit)? = null,
    ) {
        synchronized(lock) {
            externalWritableDvrDir = externalDvrDir
            recordingPreferenceEnabled = enabled
            if (onSegmentFinalized != null) {
                onSegmentFinalizedCallback = onSegmentFinalized
            }
            syncPipelineRunStateLocked()
        }
    }

    /** 更新原车全屏 360 / R 档避让门禁与背光息屏状态。 */
    fun updateAttachPolicy(mayAttach: Boolean, isAvnOff: Boolean) {
        synchronized(lock) {
            val enteringOemAvm = mayAttachToBdstar && !mayAttach
            mayAttachToBdstar = mayAttach
            avnOffPaused = isAvnOff
            if (enteringOemAvm) {
                // 原车 360 / 倒车刚弹出瞬间主动礼让 2.5s 编码带宽与封尾 IO，消除切屏瞬间卡顿
                notifyMainScreenInteractiveTouch(SystemClock.elapsedRealtime() + 1_800L)
            }
            if (!mayAttach) {
                publishStreamState(EvsStreamUiState.OEM_AVM_ACTIVE)
            } else if (isAvnOff && previewSurface != null) {
                publishStreamState(EvsStreamUiState.PAUSED_AVNOFF)
            }
            syncPipelineRunStateLocked()
        }
    }

    fun setFisheyeUndistort(enabled: Boolean) {
        fisheyeUndistortEnabled = enabled
    }

    /**
     * 主屏 60fps 帧率绝对优先调度入口（无锁 0 开销）：
     * 当车主手指在 CarPlay 桌面滑动或处于脱手惯性滚动期（750ms 窗口）时，
     * 后台 U 盘录像编码器自动降帧让出 E02 硬件编解码器与内存带宽，并顺延 MediaMuxer 分段封尾刷盘，消除桌面翻页微掉帧。
     */
    fun notifyMainScreenInteractiveTouch(nowElapsedMs: Long = SystemClock.elapsedRealtime()) {
        val targetDeadline = nowElapsedMs + TOUCH_PRIORITY_YIELD_WINDOW_MS
        if (targetDeadline > mainScreenYieldUntilElapsedMs) {
            mainScreenYieldUntilElapsedMs = targetDeadline
        }
    }

    internal fun resolveEffectiveRecordIntervalMs(nowElapsedMs: Long, yieldUntilElapsedMs: Long): Long =
        if (nowElapsedMs < yieldUntilElapsedMs) TOUCH_YIELD_RECORD_FRAME_INTERVAL_MS else RECORD_FRAME_INTERVAL_MS

    internal fun shouldFinalizeSegmentNow(
        segmentElapsedMs: Long,
        nowElapsedMs: Long,
        yieldUntilElapsedMs: Long,
    ): Boolean {
        if (segmentElapsedMs < SEGMENT_DURATION_MS) return false
        // 滑动动画期内最多顺延 4s 封尾，避免慢速 U 盘 fsync 在手指划屏瞬间抢占 IO 总线
        if (nowElapsedMs < yieldUntilElapsedMs && segmentElapsedMs < MAX_DEFERRED_SEGMENT_DURATION_MS) {
            return false
        }
        return true
    }

    /**
     * 挂 P 档单次地库四向防剐蹭留证抓拍（100% 复用本单消费者管线，严禁另起 bdstar 消费者）：
     * - 仅在挂 P 档触发单次：在现有 GL 线程建立一次性 1280x534 FBO 渲染去鱼眼四路同屏帧，
     *   单次 glReadPixels (<4ms) 后立即销毁 FBO，移交低优后台线程原子落盘 .jpg 至 `<dvrRoot>/ParkingSnapshots/`；
     * - 文件直入 DvrLanStreamServer 纯 .mp4/.ts/.jpg 只读白名单，手机扫码即可查看与保存原图。
     */
    fun captureSingleParkingQuadJpeg(
        targetBaseDvrDir: File? = externalWritableDvrDir,
        onSaved: (File?) -> Unit = {},
    ) {
        if (strSleeping.get()) {
            onSaved(null)
            return
        }
        val baseDir = targetBaseDvrDir ?: externalWritableDvrDir
        if (baseDir == null || !baseDir.exists() || !baseDir.canWrite()) {
            onSaved(null)
            return
        }
        val (h, session) = synchronized(lock) { workerHandler to engineSession }
        if (h == null || session == null) {
            onSaved(null)
            return
        }
        h.post {
            session.captureQuadSnapshotOnGlThread(baseDir, onSaved)
        }
    }

    /** 挂载或更新唯一预览输出窗口（转向盲区浮窗 / 画面预览组件）。 */
    fun attachOrUpdatePreview(
        surface: Surface?,
        width: Int,
        height: Int,
        viewMode: EvsCameraViewMode,
        stateListener: ((EvsStreamUiState) -> Unit)? = null,
    ) {
        synchronized(lock) {
            previewSurface = surface?.takeIf { it.isValid }
            previewWidth = width
            previewHeight = height
            previewMode = viewMode
            if (stateListener != null) {
                previewStateListener = stateListener
                stateListener(latestStreamState)
            }
            workerHandler?.post {
                engineSession?.onPreviewSurfaceUpdated()
            }
            syncPipelineRunStateLocked()
        }
    }

    fun detachPreview(surface: Surface?) {
        synchronized(lock) {
            if (surface == null || previewSurface === surface) {
                previewSurface = null
                previewWidth = 0
                previewHeight = 0
                workerHandler?.post {
                    engineSession?.onPreviewSurfaceUpdated()
                }
                syncPipelineRunStateLocked()
            }
        }
    }

    /** `STRMODE` 真实熄火断电：保证 **`<= 65ms`** 同步夺取并释放所有 `bdstar` Surface 与硬件 `MediaCodec` 句柄。 */
    fun onStrSleepShutdown() {
        strSleeping.set(true)
        val sessionToStop: EglSharedSession?
        val handlerToStop: Handler?
        val threadToStop: HandlerThread?
        synchronized(lock) {
            previewSurface = null
            sessionToStop = engineSession
            handlerToStop = workerHandler
            threadToStop = workerThread
            engineSession = null
            workerHandler = null
            workerThread = null
        }
        if (sessionToStop != null && handlerToStop != null) {
            val latch = CountDownLatch(1)
            runCatching {
                handlerToStop.removeCallbacksAndMessages(null)
                handlerToStop.post {
                    sessionToStop.fastAbortForStrOnGlThread()
                    latch.countDown()
                }
                latch.await(55L, TimeUnit.MILLISECONDS)
            }
            // 超时双保险：在调用线程原子夺取并同步释放输入 Surface 与硬件 MediaCodec 编码器句柄
            sessionToStop.releaseInputHandlesFallback()
            sessionToStop.releaseEncoderHandlesFallback()
        }
        runCatching { threadToStop?.quitSafely() }
        publishStreamState(EvsStreamUiState.SHUTDOWN)
    }

    /** `STRMODE` 唤醒通电恢复。 */
    fun onExitStrWake() {
        strSleeping.set(false)
        synchronized(lock) {
            latestStreamState = EvsStreamUiState.PROBING
            syncPipelineRunStateLocked()
        }
    }

    private fun shouldRunPipelineLocked(): Boolean {
        if (strSleeping.get()) return false
        val wantPreview = previewSurface != null &&
            previewSurface?.isValid == true &&
            !avnOffPaused &&
            mayAttachToBdstar
        val wantRecord = recordingPreferenceEnabled &&
            externalWritableDvrDir?.let { it.exists() && it.canWrite() } == true
        if (!wantPreview && !wantRecord) return false
        // 对齐《星瑞车伴》bdstar 双并行槽位机制：
        // - 若管线尚未启动且此刻原车 360/倒车激活 (!mayAttachToBdstar)，暂缓冷启动挂载避免争抢；
        // - 若管线已在运行（已建立 "dvr" 共享流），倒车或开原车 360 期间绝不销毁管线切断 U 盘录像（仅停预览并禁发新 Binder 重绑）！
        return mayAttachToBdstar || engineSession != null
    }

    private fun syncPipelineRunStateLocked() {
        val shouldRun = shouldRunPipelineLocked()
        if (shouldRun) {
            if (workerThread == null) {
                val ht = HandlerThread("xingrui-shared-bdstar-egl").apply { start() }
                val h = Handler(ht.looper)
                val session = EglSharedSession(h)
                workerThread = ht
                workerHandler = h
                engineSession = session
                h.post { session.startOnGlThread() }
            } else {
                workerHandler?.post { engineSession?.syncTargetsOnGlThread() }
            }
        } else {
            val oldSession = engineSession
            val oldHandler = workerHandler
            val oldThread = workerThread
            engineSession = null
            workerHandler = null
            workerThread = null
            if (oldSession != null && oldHandler != null) {
                oldHandler.removeCallbacksAndMessages(null)
                oldHandler.post {
                    oldSession.gracefulTeardownOnGlThread()
                    runCatching { oldThread?.quitSafely() }
                }
            }
        }
    }

    private fun publishStreamState(state: EvsStreamUiState) {
        latestStreamState = state
        previewStateListener?.invoke(state)
    }

    private class EglSharedSession(private val glHandler: Handler) {
        private val recovery = BdstarEvsSurfaceClient.InputRecoveryTracker()
        private val handleLock = Any()
        private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
        private val identityMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
        private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private val uvBuffer: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglConfig: EGLConfig? = null
        private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE

        private var programId: Int = 0
        private var oesTexId: Int = 0
        private var aPosLoc: Int = -1
        private var aUvLoc: Int = -1
        private var uTexMatLoc: Int = -1
        private var uTexLoc: Int = -1
        private var uDimLoc: Int = -1
        private var uUndistortLoc: Int = -1
        private var uFlipFrontLoc: Int = -1
        private var uRenderModeLoc: Int = -1

        @Volatile private var inputTexture: SurfaceTexture? = null
        @Volatile private var inputSurface: Surface? = null

        private var boundPreviewNativeSurface: Surface? = null
        private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var lastPreviewMs: Long = 0L

        // 硬件录像状态（由 codecLock 保护跨线程 STRMODE 超时兜底释放）
        private val codecLock = Any()
        @Volatile var isEncoderRunning: Boolean = false
            private set
        private var encoder: MediaCodec? = null
        private var encoderInputSurface: Surface? = null
        private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var muxer: MediaMuxer? = null
        private var muxerTrackIndex: Int = -1
        private var muxerStarted: Boolean = false
        private var activePartFile: File? = null
        private var activeFinalFile: File? = null
        private var segmentStartElapsedMs: Long = 0L
        private var lastRecordFrameMs: Long = 0L
        private var nextEncoderRetryAfterElapsedMs: Long = 0L
        private var lastFrameReceivedElapsedMs: Long = 0L
        private var lastAttachedElapsedMs: Long = 0L
        private var lastSurfaceRebuildElapsedMs: Long = 0L
        private val bufferInfo = MediaCodec.BufferInfo()
        private var closed = false

        private val watchdog = object : Runnable {
            override fun run() {
                if (closed || strSleeping.get()) return
                checkStallAndSelfHealIfNeeded()
                tryAttachInputIfNeeded()
                syncTargetsOnGlThread()
                glHandler.postDelayed(this, if (recovery.isStreaming) 1_000L else 500L)
            }
        }

        fun startOnGlThread() {
            if (closed || strSleeping.get()) return
            // 降为后台线程优先级，确保绝不抢占主屏 60fps CarPlay 视频硬解与触控 URGENT_DISPLAY 核心
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            }
            if (!initEglAndShaders()) {
                publishStreamState(EvsStreamUiState.SERVICE_OFFLINE)
                return
            }
            cleanupStalePartFilesQuietly()
            onPreviewSurfaceUpdated()
            syncTargetsOnGlThread()
            tryAttachInputIfNeeded()
            glHandler.postDelayed(watchdog, 500L)
        }

        fun onPreviewSurfaceUpdated() {
            if (closed || eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val target = previewSurface?.takeIf { it.isValid && !avnOffPaused && mayAttachToBdstar }
            if (target === boundPreviewNativeSurface) return
            destroyPreviewEglSurface()
            if (target != null) {
                val cfg = eglConfig ?: return
                val surf = runCatching {
                    EGL14.eglCreateWindowSurface(eglDisplay, cfg, target, intArrayOf(EGL14.EGL_NONE), 0)
                }.getOrDefault(EGL14.EGL_NO_SURFACE)
                if (surf != EGL14.EGL_NO_SURFACE) {
                    previewEglSurface = surf
                    boundPreviewNativeSurface = target
                }
            }
        }

        fun syncTargetsOnGlThread() {
            if (closed || eglDisplay == EGL14.EGL_NO_DISPLAY) return
            onPreviewSurfaceUpdated()
            val dir = externalWritableDvrDir
            val shouldRecord = !strSleeping.get() &&
                recordingPreferenceEnabled &&
                recovery.isStreaming &&
                dir != null &&
                dir.exists() &&
                dir.canWrite()
            if (shouldRecord && !isEncoderRunning) {
                if (SystemClock.elapsedRealtime() >= nextEncoderRetryAfterElapsedMs) {
                    startNewEncoderSegment(dir!!)
                }
            } else if (!shouldRecord && isEncoderRunning) {
                stopAndFinalizeCurrentSegment(abortFast = false)
            }
        }

        private fun onFrameAvailableOnGlThread() {
            if (closed || strSleeping.get() || eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val st = synchronized(handleLock) { inputTexture } ?: return
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            val frameTsNs: Long
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
                frameTsNs = st.timestamp
            } catch (_: Throwable) {
                return
            }

            val now = SystemClock.elapsedRealtime()
            if (recovery.onFrameTimestamp(now, frameTsNs)) {
                lastFrameReceivedElapsedMs = now
                publishStreamState(EvsStreamUiState.STREAMING)
            }
            if (!recovery.isStreaming) return

            // 1) 零拷贝绘制到预览 Surface（若挂载且未息屏）
            if (previewEglSurface != EGL14.EGL_NO_SURFACE && !avnOffPaused &&
                now - lastPreviewMs >= BdstarEvsSurfaceClient.PREVIEW_FRAME_PERIOD_MS
            ) {
                val w = previewWidth.coerceAtLeast(16)
                val h = previewHeight.coerceAtLeast(16)
                if (EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
                    lastPreviewMs = now
                    drawOesTiles(
                        width = w,
                        height = h,
                        mode = previewMode,
                        matrix = texMatrix,
                        applyUndistort = fisheyeUndistortEnabled,
                    )
                    EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
                }
            }

            // 2) 零拷贝绘制到外置 U 盘硬件 H.264 编码器（常态 ~15fps，主屏滑动或原车 360 活跃期自动退让至 ~7fps 并延后封尾 IO）
            val dir = externalWritableDvrDir
            if (recordingPreferenceEnabled && !strSleeping.get() && dir != null && dir.canWrite()) {
                if (!isEncoderRunning && now >= nextEncoderRetryAfterElapsedMs) {
                    startNewEncoderSegment(dir)
                }
                val yieldDeadline = if (!mayAttachToBdstar) {
                    maxOf(mainScreenYieldUntilElapsedMs, now + 500L)
                } else {
                    mainScreenYieldUntilElapsedMs
                }
                val effectiveInterval = resolveEffectiveRecordIntervalMs(now, yieldDeadline)
                if (isEncoderRunning && encoderEglSurface != EGL14.EGL_NO_SURFACE &&
                    now - lastRecordFrameMs >= effectiveInterval
                ) {
                    if (shouldFinalizeSegmentNow(now - segmentStartElapsedMs, now, yieldDeadline)) {
                        stopAndFinalizeCurrentSegment(abortFast = false)
                        if (now >= nextEncoderRetryAfterElapsedMs) {
                            startNewEncoderSegment(dir)
                        }
                    }
                    if (isEncoderRunning &&
                        EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, eglContext)
                    ) {
                        lastRecordFrameMs = now
                        // 写入外置盘的原始取证录像保留完整 180° 广角不裁剪，回放时由 DvrGlVideoPlayerView GPU 实时去鱼眼
                        drawOesTiles(
                            width = BdstarEvsSurfaceClient.DVR_WIDTH,
                            height = BdstarEvsSurfaceClient.DVR_HEIGHT,
                            mode = EvsCameraViewMode.QUAD_ALL,
                            matrix = texMatrix,
                            applyUndistort = false,
                        )
                        EGLExt.eglPresentationTimeANDROID(
                            eglDisplay,
                            encoderEglSurface,
                            System.nanoTime(),
                        )
                        EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
                        drainEncoderNonBlocking(endOfStream = false)
                    }
                }
            }
        }

        private fun drawOesTiles(
            width: Int,
            height: Int,
            mode: EvsCameraViewMode,
            matrix: FloatArray,
            applyUndistort: Boolean,
        ) {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0.05f, 0.06f, 0.08f, 1.0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(uTexLoc, 0)
            GLES20.glUniformMatrix4fv(uTexMatLoc, 1, false, matrix, 0)
            GLES20.glUniform1f(uDimLoc, 1.0f)
            if (uUndistortLoc >= 0) GLES20.glUniform1f(uUndistortLoc, if (applyUndistort) 1.0f else 0.0f)
            if (uFlipFrontLoc >= 0) GLES20.glUniform1f(uFlipFrontLoc, 1.0f)
            if (uRenderModeLoc >= 0) {
                val renderModeCode = if (mode == EvsCameraViewMode.QUAD_ALL && !applyUndistort) {
                    0.0f
                } else {
                    com.shilapi.xcertplay.xingrui.vision.FisheyeUndistortShader.renderModeUniformFor(mode)
                }
                GLES20.glUniform1f(uRenderModeLoc, renderModeCode)
            }

            val tiles = if (mode == EvsCameraViewMode.LEFT || mode == EvsCameraViewMode.RIGHT) {
                // 单路左/右盲区深度扶正模式由片元着色器内部按全画布 [0..1]x[0..1] 统一采样与去车门铁皮
                listOf(
                    BdstarEvsSurfaceClient.RenderTile(
                        mode,
                        0.0f,
                        0.0f,
                        1.0f,
                        1.0f,
                        BdstarEvsSurfaceClient.UvRect(0.0f, 0.0f, 1.0f, 1.0f),
                    ),
                )
            } else {
                BdstarEvsSurfaceClient.tilesForMode(mode)
            }
            for (tile in tiles) {
                val (verts, uvs) = BdstarEvsSurfaceClient.buildVertexAndUvQuad(tile)
                vertexBuffer.clear()
                vertexBuffer.put(verts).position(0)
                uvBuffer.clear()
                uvBuffer.put(uvs).position(0)
                GLES20.glEnableVertexAttribArray(aPosLoc)
                GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)
                GLES20.glEnableVertexAttribArray(aUvLoc)
                GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuffer)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            GLES20.glDisableVertexAttribArray(aPosLoc)
            GLES20.glDisableVertexAttribArray(aUvLoc)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        }

        fun captureQuadSnapshotOnGlThread(baseDvrDir: File, onSaved: (File?) -> Unit) {
            if (closed || strSleeping.get() || !recovery.isStreaming || eglDisplay == EGL14.EGL_NO_DISPLAY) {
                onSaved(null)
                return
            }
            if (!EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) {
                onSaved(null)
                return
            }
            val snapW = 1280
            val snapH = 534
            val fbo = IntArray(1)
            val tex = IntArray(1)
            var rgbaBuf: ByteBuffer? = null
            try {
                GLES20.glGenFramebuffers(1, fbo, 0)
                GLES20.glGenTextures(1, tex, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, snapW, snapH, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null,
                )
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
                GLES20.glFramebufferTexture2D(
                    GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, tex[0], 0,
                )
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) {
                    drawOesTiles(
                        width = snapW,
                        height = snapH,
                        mode = EvsCameraViewMode.QUAD_ALL,
                        matrix = texMatrix,
                        applyUndistort = true,
                    )
                    val buf = ByteBuffer.allocateDirect(snapW * snapH * 4).order(ByteOrder.nativeOrder())
                    GLES20.glReadPixels(0, 0, snapW, snapH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
                    buf.rewind()
                    rgbaBuf = buf
                }
            } catch (_: Throwable) {
                rgbaBuf = null
            } finally {
                runCatching { GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0) }
                runCatching { GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0) }
                if (fbo[0] != 0) runCatching { GLES20.glDeleteFramebuffers(1, fbo, 0) }
                if (tex[0] != 0) runCatching { GLES20.glDeleteTextures(1, tex, 0) }
            }

            val captured = rgbaBuf
            if (captured == null) {
                onSaved(null)
                return
            }

            Thread(
                {
                    val saved = runCatching {
                        val snapDir = File(baseDvrDir, DvrClipRepository.PARKING_SNAPSHOTS_DIR_NAME)
                        if (!snapDir.exists() && !snapDir.mkdirs()) return@runCatching null
                        val rowBytes = snapW * 4
                        val flipped = ByteBuffer.allocateDirect(snapW * snapH * 4).order(ByteOrder.nativeOrder())
                        val rowTmp = ByteArray(rowBytes)
                        for (y in (snapH - 1) downTo 0) {
                            captured.position(y * rowBytes)
                            captured.get(rowTmp, 0, rowBytes)
                            flipped.put(rowTmp, 0, rowBytes)
                        }
                        flipped.rewind()
                        val bmp = Bitmap.createBitmap(snapW, snapH, Bitmap.Config.ARGB_8888)
                        bmp.copyPixelsFromBuffer(flipped)
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val tmpFile = File(snapDir, ".park_${stamp}.jpg.tmp")
                        val finalFile = File(snapDir, "park_${stamp}.jpg")
                        tmpFile.outputStream().use { fos ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                        bmp.recycle()
                        if (tmpFile.exists() && tmpFile.length() > 1024L && tmpFile.renameTo(finalFile)) {
                            // 仅保留最近 24 张驻车四向留证照
                            snapDir.listFiles()
                                ?.filter { it.isFile && it.name.startsWith("park_") && it.name.endsWith(".jpg") }
                                ?.sortedByDescending { it.lastModified() }
                                ?.drop(24)
                                ?.forEach { runCatching { it.delete() } }
                            finalFile
                        } else {
                            runCatching { tmpFile.delete() }
                            null
                        }
                    }.getOrNull()
                    onSaved(saved)
                },
                "xingrui-park-quad-jpeg",
            ).apply {
                priority = Thread.MIN_PRIORITY + 1
                isDaemon = true
                start()
            }
        }

        private fun startNewEncoderSegment(dir: File) {
            val cfg = eglConfig ?: return
            enforceUsbQuotaQuietly(dir)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val finalFile = File(dir, "dvr_${stamp}.mp4")
            val partFile = File(dir, "dvr_${stamp}.mp4$PART_SUFFIX")

            runCatching {
                val format = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC,
                    BdstarEvsSurfaceClient.DVR_WIDTH,
                    BdstarEvsSurfaceClient.DVR_HEIGHT,
                ).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, RECORD_BITRATE_BPS)
                    setInteger(MediaFormat.KEY_FRAME_RATE, RECORD_FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val inSurf = codec.createInputSurface()
                val eglSurf = EGL14.eglCreateWindowSurface(
                    eglDisplay,
                    cfg,
                    inSurf,
                    intArrayOf(EGL14.EGL_NONE),
                    0,
                )
                val mediaMuxer = MediaMuxer(partFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                codec.start()

                synchronized(codecLock) {
                    if (closed || strSleeping.get()) {
                        runCatching { inSurf.release() }
                        runCatching { codec.release() }
                        runCatching { mediaMuxer.release() }
                        if (eglSurf != EGL14.EGL_NO_SURFACE) {
                            runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurf) }
                        }
                        return
                    }
                    encoder = codec
                    encoderInputSurface = inSurf
                    encoderEglSurface = eglSurf
                    muxer = mediaMuxer
                    muxerTrackIndex = -1
                    muxerStarted = false
                    activePartFile = partFile
                    activeFinalFile = finalFile
                    segmentStartElapsedMs = SystemClock.elapsedRealtime()
                    nextEncoderRetryAfterElapsedMs = 0L
                    isEncoderRunning = true
                }
            }.onFailure {
                nextEncoderRetryAfterElapsedMs = SystemClock.elapsedRealtime() + ENCODER_RETRY_BACKOFF_MS
                stopAndFinalizeCurrentSegment(abortFast = true)
            }
        }

        private fun drainEncoderNonBlocking(endOfStream: Boolean) {
            val codec = encoder ?: return
            val activeMuxer = muxer ?: return
            if (endOfStream) {
                runCatching { codec.signalEndOfInputStream() }
            }
            var loops = 0
            while (loops++ < 24) {
                val status = runCatching { codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 2_000L else 0L) }
                    .getOrDefault(MediaCodec.INFO_TRY_AGAIN_LATER)
                when {
                    status == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                    status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerTrackIndex = activeMuxer.addTrack(codec.outputFormat)
                            activeMuxer.start()
                            muxerStarted = true
                        }
                    }
                    status >= 0 -> {
                        val outBuf = codec.getOutputBuffer(status)
                        if (outBuf != null && bufferInfo.size > 0 && muxerStarted &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            runCatching { activeMuxer.writeSampleData(muxerTrackIndex, outBuf, bufferInfo) }
                        }
                        runCatching { codec.releaseOutputBuffer(status, false) }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
        }

        private fun stopAndFinalizeCurrentSegment(abortFast: Boolean) {
            isEncoderRunning = false
            if (!abortFast) {
                runCatching { drainEncoderNonBlocking(endOfStream = true) }
            }
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, encoderEglSurface) }
                encoderEglSurface = EGL14.EGL_NO_SURFACE
            }
            val oldSurf: Surface?
            val oldCodec: MediaCodec?
            val oldMuxer: MediaMuxer?
            val wasStarted: Boolean
            val part: File?
            val finalTarget: File?
            synchronized(codecLock) {
                oldSurf = encoderInputSurface
                encoderInputSurface = null
                oldCodec = encoder
                encoder = null
                oldMuxer = muxer
                wasStarted = muxerStarted
                part = activePartFile
                finalTarget = activeFinalFile
                muxer = null
                muxerStarted = false
                muxerTrackIndex = -1
                activePartFile = null
                activeFinalFile = null
            }
            runCatching { oldSurf?.release() }
            runCatching {
                if (!abortFast) oldCodec?.stop()
            }
            runCatching { oldCodec?.release() }

            if (abortFast) {
                // STRMODE 极速断电：异步释放 muxer 内存对象，绝不阻塞主睡眠链路刷慢速 USB 盘
                if (oldMuxer != null) {
                    Thread({ runCatching { oldMuxer.release() } }, "xingrui-str-muxer-drop").apply {
                        isDaemon = true
                        start()
                    }
                }
                return
            }

            var finalizedOk = false
            if (oldMuxer != null) {
                if (wasStarted) {
                    finalizedOk = runCatching {
                        oldMuxer.stop()
                        true
                    }.getOrDefault(false)
                }
                runCatching { oldMuxer.release() }
            }
            if (finalizedOk && part != null && finalTarget != null && part.exists() && part.length() > MIN_VALID_MP4_BYTES) {
                if (runCatching { part.renameTo(finalTarget) }.getOrDefault(false)) {
                    onSegmentFinalizedCallback?.invoke(finalTarget)
                }
            }
        }

        private fun enforceUsbQuotaQuietly(dir: File) {
            runCatching {
                val files = dir.listFiles()
                    ?.filter { it.isFile && it.name.startsWith("dvr_") && it.name.endsWith(".mp4") }
                    ?.sortedBy { it.lastModified() }
                    ?: return
                var remaining = files.toMutableList()
                while (remaining.size >= MAX_NORMAL_CLIPS ||
                    (remaining.isNotEmpty() && dir.usableSpace in 1L until MIN_FREE_USB_BYTES)
                ) {
                    val oldest = remaining.removeAt(0)
                    // 仅清理本应用外置卷循环池内超期未加锁临时录像，绝不触碰 XingruiLockedEvents
                    oldest.delete()
                }
            }
        }

        private fun cleanupStalePartFilesQuietly() {
            val dir = externalWritableDvrDir ?: return
            runCatching {
                dir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(PART_SUFFIX) }
                    ?.forEach { it.delete() }
            }
        }

        private fun checkStallAndSelfHealIfNeeded() {
            if (closed || strSleeping.get() || !mayAttachToBdstar) return
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val wantPreview = previewSurface?.isValid == true && !avnOffPaused
            val dir = externalWritableDvrDir
            val wantRecord = recordingPreferenceEnabled && dir != null && dir.exists() && dir.canWrite()
            if (!wantPreview && !wantRecord) return

            val now = SystemClock.elapsedRealtime()
            val stalledAfterFrame = lastFrameReceivedElapsedMs > 0L &&
                (now - lastFrameReceivedElapsedMs) >= STREAM_STALL_REBUILD_MS
            val stalledAfterAttach = lastAttachedElapsedMs > 0L &&
                lastFrameReceivedElapsedMs < lastAttachedElapsedMs &&
                (now - lastAttachedElapsedMs) >= STREAM_STALL_REBUILD_MS
            if (!stalledAfterFrame && !stalledAfterAttach) return

            if (lastSurfaceRebuildElapsedMs > 0L &&
                (now - lastSurfaceRebuildElapsedMs) < SURFACE_REBUILD_COOLDOWN_MS
            ) {
                return
            }

            rebuildInputSurfaceAndReattach(now)
        }

        private fun rebuildInputSurfaceAndReattach(nowElapsedMs: Long) {
            if (closed || strSleeping.get() || eglDisplay == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            releaseInputHandlesFallback()
            if (oesTexId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0) }
                oesTexId = 0
            }
            createInputSurfaceOnGlThread()
            lastSurfaceRebuildElapsedMs = nowElapsedMs
            lastFrameReceivedElapsedMs = 0L
            lastAttachedElapsedMs = 0L
            recovery.reset()
            publishStreamState(EvsStreamUiState.PROBING)
            tryAttachInputIfNeeded()
        }

        private fun tryAttachInputIfNeeded() {
            if (closed || strSleeping.get() || !mayAttachToBdstar) return
            val now = SystemClock.elapsedRealtime()
            if (!recovery.shouldAttemptAttach(now, mayAttach = true)) return
            val surface = synchronized(handleLock) { inputSurface } ?: return
            recovery.markAttachAttempted(now)
            val result = BdstarEvsSurfaceClient.attachDvrSurface(surface)
            when {
                result.attached -> {
                    lastAttachedElapsedMs = now
                    publishStreamState(EvsStreamUiState.WAITING_FIRST_FRAME)
                }
                !result.serviceOnline -> publishStreamState(EvsStreamUiState.SERVICE_OFFLINE)
                else -> publishStreamState(EvsStreamUiState.WAITING_FIRST_FRAME)
            }
        }

        private fun initEglAndShaders(): Boolean {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
            val vers = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, vers, 0, vers, 1)) return false

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0
            ) {
                return false
            }
            val chosen = configs[0] ?: return false
            eglConfig = chosen

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (eglContext == EGL14.EGL_NO_CONTEXT) return false

            val pbufAttribs = intArrayOf(EGL14.EGL_WIDTH, 4, EGL14.EGL_HEIGHT, 4, EGL14.EGL_NONE)
            pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, chosen, pbufAttribs, 0)
            if (pbufferSurface == EGL14.EGL_NO_SURFACE) return false
            if (!EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) return false

            programId = buildGlProgram(
                BdstarEvsSurfaceClient.EVS_VERTEX_SHADER,
                BdstarEvsSurfaceClient.EVS_FRAGMENT_SHADER,
            )
            if (programId == 0) return false
            aPosLoc = GLES20.glGetAttribLocation(programId, "aPosition")
            aUvLoc = GLES20.glGetAttribLocation(programId, "aTextureCoord")
            uTexMatLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
            uTexLoc = GLES20.glGetUniformLocation(programId, "sTexture")
            uDimLoc = GLES20.glGetUniformLocation(programId, "uDim")
            uUndistortLoc = GLES20.glGetUniformLocation(programId, "uUndistort")
            uFlipFrontLoc = GLES20.glGetUniformLocation(programId, "uFlipFrontQuad")
            uRenderModeLoc = GLES20.glGetUniformLocation(programId, "uRenderMode")

            createInputSurfaceOnGlThread()
            lastFrameReceivedElapsedMs = 0L
            lastAttachedElapsedMs = 0L
            lastSurfaceRebuildElapsedMs = 0L
            nextEncoderRetryAfterElapsedMs = 0L
            recovery.reset()
            return true
        }

        private fun createInputSurfaceOnGlThread() {
            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            oesTexId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(BdstarEvsSurfaceClient.DVR_WIDTH, BdstarEvsSurfaceClient.DVR_HEIGHT)
                setOnFrameAvailableListener({ onFrameAvailableOnGlThread() }, glHandler)
            }
            val surf = Surface(st)
            synchronized(handleLock) {
                inputTexture = st
                inputSurface = surf
            }
        }

        private fun destroyPreviewEglSurface() {
            boundPreviewNativeSurface = null
            if (previewEglSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, previewEglSurface) }
                previewEglSurface = EGL14.EGL_NO_SURFACE
            }
        }

        fun fastAbortForStrOnGlThread() {
            closed = true
            glHandler.removeCallbacksAndMessages(null)
            releaseInputHandlesFallback()
            stopAndFinalizeCurrentSegment(abortFast = true)
            destroyPreviewEglSurface()
            releaseEglCore()
        }

        fun gracefulTeardownOnGlThread() {
            if (closed) return
            closed = true
            glHandler.removeCallbacksAndMessages(null)
            releaseInputHandlesFallback()
            stopAndFinalizeCurrentSegment(abortFast = false)
            destroyPreviewEglSurface()
            releaseEglCore()
        }

        fun releaseInputHandlesFallback() {
            val oldSurf: Surface?
            val oldTex: SurfaceTexture?
            synchronized(handleLock) {
                oldSurf = inputSurface
                oldTex = inputTexture
                inputSurface = null
                inputTexture = null
            }
            runCatching { oldTex?.setOnFrameAvailableListener(null) }
            runCatching { oldSurf?.release() }
            runCatching { oldTex?.release() }
        }

        fun releaseEncoderHandlesFallback() {
            closed = true
            isEncoderRunning = false
            val oldSurf: Surface?
            val oldCodec: MediaCodec?
            val oldMuxer: MediaMuxer?
            synchronized(codecLock) {
                oldSurf = encoderInputSurface
                encoderInputSurface = null
                oldCodec = encoder
                encoder = null
                oldMuxer = muxer
                muxer = null
                muxerStarted = false
                muxerTrackIndex = -1
                activePartFile = null
                activeFinalFile = null
            }
            runCatching { oldSurf?.release() }
            runCatching { oldCodec?.release() }
            if (oldMuxer != null) {
                Thread({ runCatching { oldMuxer.release() } }, "xingrui-str-muxer-fallback").apply {
                    isDaemon = true
                    start()
                }
            }
        }

        private fun releaseEglCore() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT,
                    )
                }
                if (oesTexId != 0) {
                    runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0) }
                    oesTexId = 0
                }
                if (programId != 0) {
                    runCatching { GLES20.glDeleteProgram(programId) }
                    programId = 0
                }
                if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(eglDisplay, pbufferSurface) }
                    pbufferSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                runCatching { EGL14.eglTerminate(eglDisplay) }
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
        }

        private fun buildGlProgram(vsSrc: String, fsSrc: String): Int {
            fun compile(type: Int, src: String): Int {
                val s = GLES20.glCreateShader(type)
                if (s == 0) return 0
                GLES20.glShaderSource(s, src)
                GLES20.glCompileShader(s)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) {
                    GLES20.glDeleteShader(s)
                    return 0
                }
                return s
            }
            val vs = compile(GLES20.GL_VERTEX_SHADER, vsSrc)
            if (vs == 0) return 0
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fsSrc)
            if (fs == 0) {
                GLES20.glDeleteShader(vs)
                return 0
            }
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
            if (linked[0] == 0) {
                GLES20.glDeleteProgram(prog)
                return 0
            }
            return prog
        }
    }
}
