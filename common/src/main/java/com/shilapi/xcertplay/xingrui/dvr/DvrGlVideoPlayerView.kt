package com.shilapi.xcertplay.xingrui.dvr

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import com.shilapi.xcertplay.xingrui.vision.FisheyeUndistortShader
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 零卡顿后台异步切换 + GPU 鱼眼反畸变硬件视频回放视图：
 * 1) 持久化复用单一 `TextureView`、EGL 上下文与单一 `MediaPlayer`，切换录像文件时全程在后台 `HandlerThread`
 *    执行 `reset() -> setDataSource() -> prepareAsync()`，UI 主线程 **0 毫秒 stop/release 阻塞**；
 * 2) 复用全项目唯一真源 [FisheyeUndistortShader]（`uFlipFrontQuad = 0.0`），对历史录制的四路鱼眼 MP4
 *    同样提供 `< 0.2ms` 纯 GPU 实时鱼眼拉直矫正与 `前视 / 后视 / 左盲区 / 右盲区 / 四路同屏` 零拷贝裁剪秒切。
 */
class DvrGlVideoPlayerView(
    context: Context,
    private val onDurationAndPosition: (durationMs: Int, positionMs: Int, playing: Boolean) -> Unit,
    private val onPlaybackCompleted: () -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val released = AtomicBoolean(false)

    @Volatile private var targetFilePath: String? = null
    @Volatile private var wantPlay: Boolean = true
    @Volatile private var quadClip: Boolean = true
    @Volatile private var viewAngle: DvrQuadViewAngle = DvrQuadViewAngle.FRONT
    @Volatile private var fisheyeUndistort: Boolean = true

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var renderer: GlPlaybackRenderer? = null

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    fun bindPlaybackState(
        file: File?,
        isQuadClip: Boolean,
        angle: DvrQuadViewAngle,
        undistortEnabled: Boolean,
        shouldPlay: Boolean,
    ) {
        val nextPath = file?.absolutePath
        val pathChanged = nextPath != targetFilePath
        val playChanged = shouldPlay != wantPlay
        val renderParamChanged = isQuadClip != quadClip || angle != viewAngle || undistortEnabled != fisheyeUndistort

        targetFilePath = nextPath
        quadClip = isQuadClip
        viewAngle = angle
        fisheyeUndistort = undistortEnabled
        wantPlay = shouldPlay

        val h = glHandler ?: return
        val r = renderer ?: return
        if (pathChanged) {
            h.post { r.openFileAsyncOnGlThread(nextPath, shouldPlay) }
        } else if (playChanged) {
            h.post { r.setPlayingOnGlThread(shouldPlay) }
        }
        if (renderParamChanged) {
            h.post { r.redrawLastFrameOnGlThread() }
        }
    }

    fun seekToFraction(fraction: Float) {
        val f = fraction.coerceIn(0f, 1f)
        val h = glHandler ?: return
        val r = renderer ?: return
        h.post { r.seekFractionOnGlThread(f) }
    }

    fun releaseAllAsync() {
        if (!released.compareAndSet(false, true)) return
        teardownGlThread()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released.get()) return
        startGlThread(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        val h = glHandler ?: return
        val r = renderer ?: return
        h.post { r.onViewportChanged(width, height) }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        teardownGlThread()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onDetachedFromWindow() {
        teardownGlThread()
        super.onDetachedFromWindow()
    }

    private fun startGlThread(outputSurfaceTexture: SurfaceTexture, width: Int, height: Int) {
        teardownGlThread()
        val ht = HandlerThread("xingrui-dvr-gl-player").apply { start() }
        val h = Handler(ht.looper)
        val r = GlPlaybackRenderer(h, outputSurfaceTexture, width, height)
        glThread = ht
        glHandler = h
        renderer = r
        h.post {
            r.initOnGlThread()
            r.openFileAsyncOnGlThread(targetFilePath, wantPlay)
        }
    }

    private fun teardownGlThread() {
        val oldRenderer = renderer
        val oldHandler = glHandler
        val oldThread = glThread
        renderer = null
        glHandler = null
        glThread = null
        if (oldRenderer != null && oldHandler != null) {
            oldHandler.removeCallbacksAndMessages(null)
            oldHandler.post {
                oldRenderer.releaseOnGlThread()
                runCatching { oldThread?.quitSafely() }
            }
        } else {
            runCatching { oldThread?.quitSafely() }
        }
    }

    private inner class GlPlaybackRenderer(
        private val handler: Handler,
        private val outTexture: SurfaceTexture,
        @Volatile private var outW: Int,
        @Volatile private var outH: Int,
    ) {
        private val texMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
        private val vertexBuf: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        private val uvBuf: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var outWindowSurface: Surface? = null

        private var programId = 0
        private var oesTexId = 0
        private var aPosLoc = -1
        private var aUvLoc = -1
        private var uTexMatLoc = -1
        private var uTexLoc = -1
        private var uDimLoc = -1
        private var uUndistortLoc = -1
        private var uFlipFrontLoc = -1
        private var uRenderModeLoc = -1

        private var decodeTexture: SurfaceTexture? = null
        private var decodeSurface: Surface? = null
        private var mediaPlayer: MediaPlayer? = null
        private var mpPrepared = false
        private var currentLoadedPath: String? = null
        private var hasDecodedFrame = false
        @Volatile private var videoW = 0
        @Volatile private var videoH = 0
        private var closed = false

        private val progressTicker = object : Runnable {
            override fun run() {
                if (closed) return
                val mp = mediaPlayer
                if (mp != null && mpPrepared) {
                    runCatching {
                        val dur = mp.duration.coerceAtLeast(1)
                        val pos = mp.currentPosition.coerceIn(0, dur)
                        val playing = mp.isPlaying
                        mainHandler.post { onDurationAndPosition(dur, pos, playing) }
                    }
                }
                handler.postDelayed(this, 220L)
            }
        }

        fun initOnGlThread() {
            if (closed) return
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val vers = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, vers, 0, vers, 1)) return

            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0) || num[0] <= 0) return
            val cfg = configs[0] ?: return

            eglContext = EGL14.eglCreateContext(
                eglDisplay,
                cfg,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0,
            )
            if (eglContext == EGL14.EGL_NO_CONTEXT) return

            val winSurf = Surface(outTexture)
            outWindowSurface = winSurf
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, cfg, winSurf, intArrayOf(EGL14.EGL_NONE), 0)
            if (eglSurface == EGL14.EGL_NO_SURFACE) return
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return

            programId = compileProgram(FisheyeUndistortShader.VERTEX_SHADER, FisheyeUndistortShader.FRAGMENT_SHADER)
            if (programId == 0) return
            aPosLoc = GLES20.glGetAttribLocation(programId, "aPosition")
            aUvLoc = GLES20.glGetAttribLocation(programId, "aTextureCoord")
            uTexMatLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
            uTexLoc = GLES20.glGetUniformLocation(programId, "sTexture")
            uDimLoc = GLES20.glGetUniformLocation(programId, "uDim")
            uUndistortLoc = GLES20.glGetUniformLocation(programId, "uUndistort")
            uFlipFrontLoc = GLES20.glGetUniformLocation(programId, "uFlipFrontQuad")
            uRenderModeLoc = GLES20.glGetUniformLocation(programId, "uRenderMode")

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            oesTexId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(BdstarEvsSurfaceClient.DVR_WIDTH, BdstarEvsSurfaceClient.DVR_HEIGHT)
                setOnFrameAvailableListener({ onVideoFrameAvailable() }, handler)
            }
            decodeTexture = st
            decodeSurface = Surface(st)
            mediaPlayer = MediaPlayer()
            handler.postDelayed(progressTicker, 220L)
        }

        fun onViewportChanged(w: Int, h: Int) {
            outW = w.coerceAtLeast(16)
            outH = h.coerceAtLeast(16)
            redrawLastFrameOnGlThread()
        }

        fun openFileAsyncOnGlThread(path: String?, autoPlay: Boolean) {
            if (closed) return
            val surf = decodeSurface ?: return
            val mp = mediaPlayer ?: MediaPlayer().also { mediaPlayer = it }
            mpPrepared = false
            currentLoadedPath = path
            videoW = 0
            videoH = 0
            if (path.isNullOrBlank()) {
                runCatching { mp.reset() }
                hasDecodedFrame = false
                clearSurfaceOnGlThread()
                return
            }
            val fileObj = File(path)
            if (!fileObj.exists()) {
                runCatching { mp.reset() }
                hasDecodedFrame = false
                clearSurfaceOnGlThread()
                return
            }

            runCatching {
                mp.reset()
                mp.setSurface(surf)
                mp.setOnErrorListener { _, _, _ ->
                    if (!closed && currentLoadedPath == path) {
                        mpPrepared = false
                    }
                    true
                }
                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                    if (closed || currentLoadedPath != path) return@setOnVideoSizeChangedListener
                    if (vw > 0 && vh > 0 && (vw != videoW || vh != videoH)) {
                        videoW = vw
                        videoH = vh
                        if (hasDecodedFrame) {
                            handler.post { redrawLastFrameOnGlThread() }
                        }
                    }
                }
                mp.setDataSource(path)
                mp.setOnPreparedListener { prepared ->
                    if (closed || currentLoadedPath != path) return@setOnPreparedListener
                    mpPrepared = true
                    val vw = runCatching { prepared.videoWidth }.getOrDefault(0)
                    val vh = runCatching { prepared.videoHeight }.getOrDefault(0)
                    if (vw > 0 && vh > 0) {
                        videoW = vw
                        videoH = vh
                    }
                    val dur = runCatching { prepared.duration }.getOrDefault(0)
                    DvrClipRepository.recordMeasuredDurationMs(fileObj, dur)
                    if (wantPlay && autoPlay) {
                        runCatching { prepared.start() }
                    } else {
                        // 暂停态也渲染首帧画面
                        runCatching {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                prepared.seekTo(1L, MediaPlayer.SEEK_CLOSEST)
                            } else {
                                prepared.seekTo(1)
                            }
                        }
                    }
                    mainHandler.post {
                        onDurationAndPosition(dur.coerceAtLeast(1), 0, wantPlay && autoPlay)
                    }
                }
                mp.setOnCompletionListener {
                    if (closed || currentLoadedPath != path) return@setOnCompletionListener
                    mainHandler.post { onPlaybackCompleted() }
                }
                mp.prepareAsync()
            }
        }

        fun setPlayingOnGlThread(play: Boolean) {
            if (closed || !mpPrepared) return
            val mp = mediaPlayer ?: return
            runCatching {
                if (play && !mp.isPlaying) mp.start()
                else if (!play && mp.isPlaying) mp.pause()
            }
        }

        fun seekFractionOnGlThread(fraction: Float) {
            if (closed || !mpPrepared) return
            val mp = mediaPlayer ?: return
            runCatching {
                val dur = mp.duration.coerceAtLeast(1)
                val targetMs = (dur * fraction).toInt().coerceIn(0, dur)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    mp.seekTo(targetMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                } else {
                    mp.seekTo(targetMs)
                }
            }
        }

        private fun clearSurfaceOnGlThread() {
            if (closed || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return
            val w = outW.coerceAtLeast(16)
            val h = outH.coerceAtLeast(16)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0.06f, 0.07f, 0.09f, 1.0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        private fun onVideoFrameAvailable() {
            if (closed || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
            val st = decodeTexture ?: return
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return
            try {
                st.updateTexImage()
                st.getTransformMatrix(texMatrix)
                hasDecodedFrame = true
            } catch (_: Throwable) {
                return
            }
            drawCurrentFrame()
        }

        fun redrawLastFrameOnGlThread() {
            if (closed || !hasDecodedFrame || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return
            drawCurrentFrame()
        }

        private fun drawCurrentFrame() {
            val w = outW.coerceAtLeast(16)
            val h = outH.coerceAtLeast(16)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glClearColor(0.06f, 0.07f, 0.09f, 1.0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            val viewAspect = w.toFloat() / h.toFloat()
            val targetAspect = if (quadClip) {
                BdstarEvsSurfaceClient.DVR_WIDTH.toFloat() / BdstarEvsSurfaceClient.DVR_HEIGHT.toFloat()
            } else if (videoW > 0 && videoH > 0) {
                (videoW.toFloat() / videoH.toFloat()).takeIf { it.isFinite() && it > 0.05f } ?: viewAspect
            } else {
                viewAspect
            }
            val vpX: Int
            val vpY: Int
            val vpW: Int
            val vpH: Int
            if (viewAspect > targetAspect) {
                vpH = h
                vpW = (h * targetAspect).toInt().coerceIn(1, w)
                vpX = (w - vpW) / 2
                vpY = 0
            } else {
                vpW = w
                vpH = (w / targetAspect).toInt().coerceIn(1, h)
                vpX = 0
                vpY = (h - vpH) / 2
            }
            GLES20.glViewport(vpX, vpY, vpW, vpH)

            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(uTexLoc, 0)
            GLES20.glUniformMatrix4fv(uTexMatLoc, 1, false, texMatrix, 0)
            GLES20.glUniform1f(uDimLoc, 1.0f)
            // 已录制 MP4 中的左上前视在录制期已完成翻转，此处 uFlipFrontQuad = 0 防二次翻转；四路同屏或普通视频禁开单镜头径向去畸变
            GLES20.glUniform1f(uFlipFrontLoc, 0.0f)
            GLES20.glUniform1f(
                uUndistortLoc,
                if (quadClip && fisheyeUndistort && viewAngle != DvrQuadViewAngle.QUAD) 1.0f else 0.0f,
            )
            if (uRenderModeLoc >= 0) GLES20.glUniform1f(uRenderModeLoc, 0.0f)

            val mode = if (!quadClip) {
                EvsCameraViewMode.QUAD_ALL
            } else {
                when (viewAngle) {
                    DvrQuadViewAngle.FRONT -> EvsCameraViewMode.FRONT
                    DvrQuadViewAngle.REAR -> EvsCameraViewMode.REAR
                    DvrQuadViewAngle.LEFT -> EvsCameraViewMode.LEFT
                    DvrQuadViewAngle.RIGHT -> EvsCameraViewMode.RIGHT
                    DvrQuadViewAngle.QUAD -> EvsCameraViewMode.QUAD_ALL
                }
            }

            // 注意：已录制的 MP4 四象限是按正序排布的 [左上=前, 右上=后, 左下=左, 右下=右]，不再需要录制期的左右镜像 UV
            val tiles = playbackTilesForMode(mode, isQuadDvr = quadClip)
            for (tile in tiles) {
                val (verts, uvs) = BdstarEvsSurfaceClient.buildVertexAndUvQuad(tile)
                vertexBuf.clear()
                vertexBuf.put(verts).position(0)
                uvBuf.clear()
                uvBuf.put(uvs).position(0)
                GLES20.glEnableVertexAttribArray(aPosLoc)
                GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 0, vertexBuf)
                GLES20.glEnableVertexAttribArray(aUvLoc)
                GLES20.glVertexAttribPointer(aUvLoc, 2, GLES20.GL_FLOAT, false, 0, uvBuf)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            }
            GLES20.glDisableVertexAttribArray(aPosLoc)
            GLES20.glDisableVertexAttribArray(aUvLoc)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            GLES20.glViewport(0, 0, w, h)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        private fun playbackTilesForMode(
            mode: EvsCameraViewMode,
            isQuadDvr: Boolean,
        ): List<BdstarEvsSurfaceClient.RenderTile> {
            if (!isQuadDvr || mode == EvsCameraViewMode.QUAD_ALL) {
                return listOf(
                    BdstarEvsSurfaceClient.RenderTile(
                        EvsCameraViewMode.QUAD_ALL,
                        0f, 0f, 1f, 1f,
                        BdstarEvsSurfaceClient.UvRect(0f, 0f, 1f, 1f),
                    ),
                )
            }
            val uv = when (mode) {
                EvsCameraViewMode.FRONT, EvsCameraViewMode.BEV_FRONT -> BdstarEvsSurfaceClient.UvRect(0.0f, 0.5f, 0.5f, 1.0f)
                EvsCameraViewMode.REAR, EvsCameraViewMode.BEV_REAR -> BdstarEvsSurfaceClient.UvRect(0.5f, 0.5f, 1.0f, 1.0f)
                EvsCameraViewMode.LEFT, EvsCameraViewMode.BEV_LEFT -> BdstarEvsSurfaceClient.UvRect(0.0f, 0.0f, 0.5f, 0.5f)
                EvsCameraViewMode.RIGHT, EvsCameraViewMode.BEV_RIGHT -> BdstarEvsSurfaceClient.UvRect(0.5f, 0.0f, 1.0f, 0.5f)
                EvsCameraViewMode.QUAD_ALL -> BdstarEvsSurfaceClient.UvRect(0.0f, 0.0f, 1.0f, 1.0f)
            }
            return listOf(BdstarEvsSurfaceClient.RenderTile(mode, 0f, 0f, 1f, 1f, uv))
        }

        fun releaseOnGlThread() {
            if (closed) return
            closed = true
            handler.removeCallbacksAndMessages(null)
            runCatching { decodeTexture?.setOnFrameAvailableListener(null) }
            runCatching { mediaPlayer?.stop() }
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            runCatching { decodeSurface?.release() }
            decodeSurface = null
            runCatching { decodeTexture?.release() }
            decodeTexture = null

            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                }
                if (oesTexId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0) }
                if (programId != 0) runCatching { GLES20.glDeleteProgram(programId) }
                if (eglSurface != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
                if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
                runCatching { EGL14.eglTerminate(eglDisplay) }
            }
            runCatching { outWindowSurface?.release() }
            outWindowSurface = null
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun compileProgram(vSrc: String, fSrc: String): Int {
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
            val vs = compile(GLES20.GL_VERTEX_SHADER, vSrc)
            if (vs == 0) return 0
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fSrc)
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
            val ok = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                GLES20.glDeleteProgram(prog)
                return 0
            }
            return prog
        }
    }
}
