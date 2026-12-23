package com.shilapi.xcertplay.xingrui.vision

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.shilapi.xcertplay.xingrui.dvr.SharedBdstarEvsPipeline
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import java.util.concurrent.atomic.AtomicBoolean

/** 实时 360 共享流界面状态。 */
enum class EvsStreamUiState(val title: String, val subtitle: String) {
    PROBING("正在连接 360 共享流", "探测 bdstar.render.engine 零拷贝通道"),
    WAITING_FIRST_FRAME("等待 360 首帧", "已挂载四路共享流，等待画面就绪"),
    STREAMING("360 实时画面在线", "零拷贝硬件直出 · 四路共享无冲突"),
    SERVICE_OFFLINE("360 盲区待机", "连接实车摄像头后自动实时出图"),
    PAUSED_AVNOFF("背光息屏已停帧", "息屏期已暂停预览渲染"),
    OEM_AVM_ACTIVE("原车全屏 360 运行中", "已自动避让原车环视画面"),
    SHUTDOWN("已断电释放", "休眠态已彻底释放视频句柄"),
}

/**
 * 复用 `SharedBdstarEvsPipeline` 单消费者共享管线的零拷贝预览 `SurfaceView`：
 * 自身不再第二次向 `bdstar.render.engine` 发起 `transact(code = 2)`，从而与后台四路行车记录仪录像零冲突共存。
 */
class BdstarEvsSharedPreviewView(
    context: Context,
    private val onStateChanged: (EvsStreamUiState) -> Unit = {},
) : SurfaceView(context), SurfaceHolder.Callback {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val released = AtomicBoolean(false)

    @Volatile private var viewMode: EvsCameraViewMode = EvsCameraViewMode.QUAD_ALL
    @Volatile private var mayAttachStream: Boolean = true
    @Volatile private var pausedForAvnOff: Boolean = false
    @Volatile private var currentSurface: Surface? = null
    @Volatile private var surfaceW: Int = 0
    @Volatile private var surfaceH: Int = 0

    init {
        holder.addCallback(this)
    }

    fun setCameraViewMode(mode: EvsCameraViewMode) {
        if (viewMode == mode) return
        viewMode = mode
        pushPreviewState()
    }

    fun setMayAttach(allowed: Boolean) {
        mayAttachStream = allowed
        SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = allowed, isAvnOff = pausedForAvnOff)
        pushPreviewState()
    }

    fun pauseForAvnOff() {
        pausedForAvnOff = true
        SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = mayAttachStream, isAvnOff = true)
        emitState(EvsStreamUiState.PAUSED_AVNOFF)
    }

    fun resumeFromAvnOn() {
        if (released.get()) return
        pausedForAvnOff = false
        SharedBdstarEvsPipeline.updateAttachPolicy(mayAttach = mayAttachStream, isAvnOff = false)
        pushPreviewState()
    }

    fun releasePreviewHandle() {
        if (!released.compareAndSet(false, true)) return
        val surf = currentSurface
        currentSurface = null
        SharedBdstarEvsPipeline.detachPreview(surf)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (released.get()) return
        currentSurface = holder.surface
        val frame = holder.surfaceFrame
        surfaceW = frame.width().coerceAtLeast(16)
        surfaceH = frame.height().coerceAtLeast(16)
        pushPreviewState()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (released.get()) return
        currentSurface = holder.surface
        surfaceW = width.coerceAtLeast(16)
        surfaceH = height.coerceAtLeast(16)
        pushPreviewState()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val surf = currentSurface
        currentSurface = null
        SharedBdstarEvsPipeline.detachPreview(surf)
    }

    override fun onDetachedFromWindow() {
        val surf = currentSurface
        currentSurface = null
        SharedBdstarEvsPipeline.detachPreview(surf)
        super.onDetachedFromWindow()
    }

    private fun pushPreviewState() {
        val surf = currentSurface
        if (released.get() || surf == null || !surf.isValid || !mayAttachStream || pausedForAvnOff) {
            SharedBdstarEvsPipeline.detachPreview(surf)
            return
        }
        SharedBdstarEvsPipeline.attachOrUpdatePreview(
            surface = surf,
            width = surfaceW.coerceAtLeast(16),
            height = surfaceH.coerceAtLeast(16),
            viewMode = viewMode,
            stateListener = { st -> emitState(st) },
        )
    }

    private fun emitState(next: EvsStreamUiState) {
        mainHandler.post { onStateChanged(next) }
    }
}

@Composable
fun BdstarEvsComposeView(
    modifier: Modifier = Modifier,
    viewMode: EvsCameraViewMode = EvsCameraViewMode.QUAD_ALL,
    onViewModeChange: (EvsCameraViewMode) -> Unit = {},
    isAvnOffPaused: Boolean = false,
    isStrShutdown: Boolean = false,
    isOemAvmActive: Boolean = false,
    mayAttach: Boolean = true,
    showControlsOverlay: Boolean = true,
    onRequestOemFullscreen360: () -> Unit = {},
    onStreamStateChanged: (EvsStreamUiState) -> Unit = {},
) {
    var streamState by remember {
        mutableStateOf(
            when {
                isStrShutdown -> EvsStreamUiState.SHUTDOWN
                isOemAvmActive -> EvsStreamUiState.OEM_AVM_ACTIVE
                isAvnOffPaused -> EvsStreamUiState.PAUSED_AVNOFF
                else -> EvsStreamUiState.PROBING
            },
        )
    }
    var previewViewRef by remember { mutableStateOf<BdstarEvsSharedPreviewView?>(null) }
    val effectiveMayAttach = mayAttach && !isOemAvmActive && !isStrShutdown

    LaunchedEffect(streamState) {
        onStreamStateChanged(streamState)
    }

    LaunchedEffect(viewMode, previewViewRef) {
        previewViewRef?.setCameraViewMode(viewMode)
    }

    LaunchedEffect(effectiveMayAttach, previewViewRef) {
        previewViewRef?.setMayAttach(effectiveMayAttach)
    }

    LaunchedEffect(isAvnOffPaused, isStrShutdown, previewViewRef) {
        val view = previewViewRef ?: return@LaunchedEffect
        when {
            isStrShutdown -> {
                view.releasePreviewHandle()
                streamState = EvsStreamUiState.SHUTDOWN
            }
            isAvnOffPaused -> {
                view.pauseForAvnOff()
                streamState = EvsStreamUiState.PAUSED_AVNOFF
            }
            else -> view.resumeFromAvnOn()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            previewViewRef?.releasePreviewHandle()
            previewViewRef = null
        }
    }

    val glassBg = Brush.verticalGradient(
        colors = listOf(Color(0xFF1A1B20), Color(0xFF131417)),
    )

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(glassBg)
            .border(1.2.dp, Color(0x45FFFFFF), RoundedCornerShape(24.dp)),
    ) {
        if (!isStrShutdown && !isOemAvmActive) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    BdstarEvsSharedPreviewView(ctx) { next ->
                        streamState = next
                    }.also { created ->
                        created.setCameraViewMode(viewMode)
                        created.setMayAttach(effectiveMayAttach)
                        if (isAvnOffPaused) {
                            created.pauseForAvnOff()
                        }
                        previewViewRef = created
                    }
                },
                update = { view ->
                    view.setCameraViewMode(viewMode)
                    view.setMayAttach(effectiveMayAttach)
                },
            )
        }

        val showFallbackLayer = streamState != EvsStreamUiState.STREAMING || isOemAvmActive || isStrShutdown
        if (showFallbackLayer) {
            EvsStandbyOverlay(
                streamState = when {
                    isStrShutdown -> EvsStreamUiState.SHUTDOWN
                    isOemAvmActive -> EvsStreamUiState.OEM_AVM_ACTIVE
                    isAvnOffPaused -> EvsStreamUiState.PAUSED_AVNOFF
                    else -> streamState
                },
                selectedMode = viewMode,
                showControlsOverlay = showControlsOverlay,
                onSelectMode = onViewModeChange,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (showControlsOverlay) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                EvsModeCapsuleStrip(
                    selectedMode = viewMode,
                    onSelectMode = onViewModeChange,
                )
            }
        }
    }
}

@Composable
private fun EvsStandbyOverlay(
    streamState: EvsStreamUiState,
    selectedMode: EvsCameraViewMode,
    showControlsOverlay: Boolean,
    onSelectMode: (EvsCameraViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dotColor = when (streamState) {
        EvsStreamUiState.STREAMING -> Color(0xFF34C759)
        EvsStreamUiState.WAITING_FIRST_FRAME, EvsStreamUiState.PROBING -> Color(0xFFFF9F0A)
        EvsStreamUiState.OEM_AVM_ACTIVE -> Color(0xFF5AC8FA)
        else -> Color(0xFF8E95A3)
    }

    if (!showControlsOverlay) {
        // 无顶栏盲区画中画 / 同屏 360 浮层模式：正中留白居中展示，零遮挡左上角与右上角悬浮胶囊
        Box(
            modifier = modifier
                .background(Color(0xEE16171B))
                .padding(horizontal = 32.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = streamState.title,
                        color = Color(0xFFF5F5F7),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = streamState.subtitle,
                    color = Color(0xFF9EA2AD),
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }

    Column(
        modifier = modifier
            .background(Color(0xE816171B))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = streamState.title,
                    color = Color(0xFFF5F7FA),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = streamState.subtitle,
                    color = Color(0xFFA6B0C2),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (showControlsOverlay) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    EvsCameraViewMode.FRONT,
                    EvsCameraViewMode.REAR,
                    EvsCameraViewMode.LEFT,
                    EvsCameraViewMode.RIGHT,
                ).forEach { cam ->
                    val selected = selectedMode == cam
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectMode(cam) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) Color.White else Color(0xFF242D3C),
                        border = BorderStroke(1.dp, Color(0x33FFFFFF)),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = cam.label,
                                color = if (selected) Color(0xFF1C1C1E) else Color(0xFFE2E7F0),
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "当前盲区视角：${selectedMode.label}",
                color = Color(0xFF98A4B8),
                fontSize = 15.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EvsModeCapsuleStrip(
    selectedMode: EvsCameraViewMode,
    onSelectMode: (EvsCameraViewMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xCC1E2533))
            .border(1.dp, Color(0x30FFFFFF), RoundedCornerShape(999.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        EvsCameraViewMode.entries.forEach { mode ->
            val selected = mode == selectedMode
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) Color.White else Color.Transparent)
                    .clickable { onSelectMode(mode) }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = mode.shortLabel,
                    color = if (selected) Color(0xFF1C1C1E) else Color(0xFFD6DCE8),
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}
