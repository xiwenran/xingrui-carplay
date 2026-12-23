package com.shilapi.xcertplay.xingrui.dvr

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.text.format.DateUtils
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidSlidingSegmentTrack
import com.shilapi.xcertplay.xingrui.VehicleProbeExporter
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class DvrMediaCategory(val label: String) {
    LOOP_DVR("循环录像"),
    LOCKED_INCIDENT("紧急锁定"),
    USB_VIDEO("U 盘视频"),
}

enum class DvrQuadViewAngle(val label: String) {
    FRONT("前视"),
    REAR("后视"),
    LEFT("左盲区"),
    RIGHT("右盲区"),
    QUAD("四路同屏"),
}

data class DvrMediaClipItem(
    val id: String,
    val file: File?,
    val category: DvrMediaCategory,
    val displayTitle: String,
    val durationSec: Int,
    val isLocked: Boolean,
    val modifiedMs: Long,
    val isQuadDvrClip: Boolean,
)

/**
 * 1:1 复刻 Neon 定稿 `04_记录仪回放与视频_iOS液态玻璃定稿.png`：
 * - 顶栏：`[循环录像 | 紧急锁定 | U 盘视频]` 三段式纯白滑块胶囊轨 + 右侧 `手机快传` 胶囊按钮；
 * - 左侧 64% 大屏硬件视频回放器：
 *   - 支持 `TextureView` GPU `Matrix` 零拷贝裁剪切换 `前视 / 后视 / 左盲区 / 右盲区 / 四路同屏` 视角；
 *   - 底部内嵌纯白通透液态玻璃播放控制条（播放/暂停圆钮、`01:18 / 03:00` 等宽液面滑条、一键加锁移入 `XingruiLockedEvents`）；
 *   - `U 盘视频` 严格绑定真实 `P` 档驻车门禁（`isParkedSafeForVideo == true`），行车或未确认驻车时阻断娱乐视频画面保安全；
 * - 右侧 36% 自然中文时间片段大字卡片列表（全程零文件名、零程序员调试字眼）。
 */
@Composable
fun XingruiDvrVideoCenterPane(
    tokens: XingruiTokens,
    isParkedSafeForVideo: Boolean,
    isEmulatorDemo: Boolean,
    onOpenPhoneQuickTransfer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedCategoryIdx by remember { mutableIntStateOf(0) }
    val selectedCategory = DvrMediaCategory.entries[selectedCategoryIdx]
    var selectedAngle by remember { mutableStateOf(DvrQuadViewAngle.FRONT) }

    var allClips by remember { mutableStateOf<List<DvrMediaClipItem>>(emptyList()) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshNonce, isEmulatorDemo) {
        val loaded = withContext(Dispatchers.IO) {
            loadLocalDvrAndUsbClips(context, isEmulatorDemo)
        }
        allClips = loaded
    }

    val filteredClips = remember(allClips, selectedCategory) {
        allClips.filter { it.category == selectedCategory }
    }

    var selectedClipId by remember { mutableStateOf<String?>(null) }
    val activeClip = remember(filteredClips, selectedClipId) {
        filteredClips.firstOrNull { it.id == selectedClipId } ?: filteredClips.firstOrNull()
    }

    LaunchedEffect(filteredClips) {
        if (filteredClips.none { it.id == selectedClipId }) {
            selectedClipId = filteredClips.firstOrNull()?.id
        }
    }

    var isPlaying by remember(activeClip?.id) { mutableStateOf(true) }
    var progressFraction by remember(activeClip?.id) {
        mutableFloatStateOf(if (activeClip?.file == null && isEmulatorDemo) 0.433f else 0f)
    }
    var mediaPlayerRef by remember { mutableStateOf<MediaPlayer?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    // 行车安全门禁：U 盘视频在非确认驻车 P 档时遮蔽画面但保留纯声音播放；记录仪回放在行车时自动暂停画面
    val videoBlockedByDriving = !isParkedSafeForVideo && !isEmulatorDemo
    val allowUsbAudioOnlyWhileDriving = videoBlockedByDriving && selectedCategory == DvrMediaCategory.USB_VIDEO

    LaunchedEffect(videoBlockedByDriving, selectedCategory) {
        if (videoBlockedByDriving && selectedCategory != DvrMediaCategory.USB_VIDEO) {
            runCatching {
                if (mediaPlayerRef?.isPlaying == true) mediaPlayerRef?.pause()
            }
            isPlaying = false
        }
    }

    // 硬件播放器进度同步（真实录像文件或行车纯音频播放时低频 250ms 刷新等宽计时）
    LaunchedEffect(activeClip?.id, isPlaying, videoBlockedByDriving, allowUsbAudioOnlyWhileDriving) {
        while (isActive && isPlaying && (!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving)) {
            val mp = mediaPlayerRef
            if (mp != null && activeClip?.file != null) {
                runCatching {
                    val dur = mp.duration.coerceAtLeast(1)
                    val pos = mp.currentPosition.coerceIn(0, dur)
                    progressFraction = (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                }
            } else if (activeClip != null && activeClip.file == null && isEmulatorDemo) {
                // 桌面模拟器演示片段时间轴体验
                val step = 0.25f / activeClip.durationSec.coerceAtLeast(30)
                val next = progressFraction + step
                progressFraction = if (next >= 1f) 0f else next
            }
            delay(250L)
        }
    }

    LaunchedEffect(selectedAngle, activeClip?.isQuadDvrClip, textureViewRef) {
        val tv = textureViewRef ?: return@LaunchedEffect
        applyQuadCameraViewportTransform(
            textureView = tv,
            angle = if (activeClip?.isQuadDvrClip == true) selectedAngle else DvrQuadViewAngle.QUAD,
        )
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // ==================== 顶栏：三段式纯白滑块轨 + 手机快传胶囊 ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidSlidingSegmentTrack(
                count = DvrMediaCategory.entries.size,
                selectedIndex = selectedCategoryIdx,
                onSelected = { idx -> selectedCategoryIdx = idx },
                tokens = tokens,
                trackHeight = 58.dp,
                trackPadding = 5.dp,
                modifier = Modifier.width(464.dp),
            ) { idx, isSelected ->
                Text(
                    text = DvrMediaCategory.entries[idx].label,
                    color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                    fontSize = 22.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }

            LiquidBentoTile(
                active = true,
                onClick = onOpenPhoneQuickTransfer,
                tokens = tokens,
                cornerRadius = 29.dp,
                modifier = Modifier.height(58.dp),
            ) { fg, _ ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    QrMiniBadgeIcon(tint = XingruiDesignTokens.AccentCoolBlue)
                    Text(
                        text = "手机快传",
                        color = fg,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }

        // ==================== 主体：64% 主播放器视窗 + 36% 自然时间大字片段列表 ====================
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 左侧主播放器大视窗（圆角 28dp）
            Box(
                modifier = Modifier
                    .weight(0.63f)
                    .fillMaxHeight()
                    .shadow(
                        elevation = 10.dp,
                        shape = RoundedCornerShape(28.dp),
                        ambientColor = Color(0x2610203A),
                        spotColor = Color(0x2610203A),
                    )
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF1E293B))
                    .border(1.2.dp, Color(0x88FFFFFF), RoundedCornerShape(28.dp)),
            ) {
                if (activeClip == null) {
                    if (videoBlockedByDriving) {
                        DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = false)
                    } else {
                        EmptyDvrStorageGuideOverlay(category = selectedCategory)
                    }
                } else if (activeClip.file != null && (!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving)) {
                    RealHardwareVideoTexturePlayer(
                        clip = activeClip,
                        angle = if (activeClip.isQuadDvrClip) selectedAngle else DvrQuadViewAngle.QUAD,
                        isPlaying = isPlaying,
                        onPlayerReady = { mp -> mediaPlayerRef = mp },
                        onTextureReady = { tv -> textureViewRef = tv },
                        onCompleted = {
                            isPlaying = false
                            progressFraction = 1f
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (videoBlockedByDriving) {
                        // 行车态 U 盘视频：底层 MediaPlayer 继续输出纯声音，顶层全不透明安全遮罩完全屏蔽画面
                        DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = isPlaying)
                    }
                } else if (videoBlockedByDriving) {
                    DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = false)
                } else {
                    // 桌面模拟器高清白天城市林荫大道实景演示画布（1:1 对齐图 04）
                    DaylightUrbanAvenueSceneCanvas(
                        angle = selectedAngle,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 左上角：液态玻璃视角切换条（仅记录仪四路片段显示）
                if (!videoBlockedByDriving && activeClip != null && activeClip.isQuadDvrClip) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(16.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x52182842))
                            .border(1.dp, Color(0x52FFFFFF), RoundedCornerShape(999.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        DvrQuadViewAngle.entries.forEach { angle ->
                            val active = selectedAngle == angle
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (active) Color.White else Color.Transparent)
                                    .clickable { selectedAngle = angle }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = angle.label,
                                    color = if (active) Color(0xFF1C1C1E) else Color(0xFFF2F6FC),
                                    fontSize = 17.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // 底部内嵌纯白通透液态玻璃播放控制栏
                if ((!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving) && activeClip != null) {
                    val totalSec = activeClip.durationSec.coerceAtLeast(1)
                    val curSec = (progressFraction * totalSec).toInt().coerceIn(0, totalSec)

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(16.dp)
                            .height(70.dp)
                            .clip(RoundedCornerShape(35.dp))
                            .background(Color(0xD9EEF4FC))
                            .border(1.2.dp, Color(0xCCFFFFFF), RoundedCornerShape(35.dp))
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 播放 / 暂停纯白圆钮
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .shadow(4.dp, CircleShape, ambientColor = Color(0x22000000))
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable {
                                    val nextPlay = !isPlaying
                                    isPlaying = nextPlay
                                    runCatching {
                                        val mp = mediaPlayerRef
                                        if (mp != null) {
                                            if (nextPlay) mp.start() else mp.pause()
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayPauseGlyph(isPlaying = isPlaying, tint = Color(0xFF1C1C1E))
                        }

                        Text(
                            text = formatMmSs(curSec),
                            color = Color(0xFF1C1C1E),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Medium,
                            style = XingruiDesignTokens.TabularTextStyle,
                            maxLines = 1,
                        )

                        // 纯白液面可拖拽进度滑轨
                        PlayerScrubBar(
                            fraction = progressFraction,
                            onSeek = { targetF ->
                                val f = targetF.coerceIn(0f, 1f)
                                progressFraction = f
                                runCatching {
                                    val mp = mediaPlayerRef
                                    if (mp != null && activeClip.file != null) {
                                        val dur = mp.duration.coerceAtLeast(1)
                                        mp.seekTo((dur * f).toInt())
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )

                        Text(
                            text = formatMmSs(totalSec),
                            color = Color(0xFF636366),
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Normal,
                            style = XingruiDesignTokens.TabularTextStyle,
                            maxLines = 1,
                        )

                        // 右侧加锁保护圆钮（点击将录像移入/复制到 XingruiLockedEvents）
                        if (selectedCategory != DvrMediaCategory.USB_VIDEO) {
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(if (activeClip.isLocked) Color.White else Color(0x88FFFFFF))
                                    .clickable {
                                        val srcFile = activeClip.file
                                        if (srcFile != null) {
                                            scope.launch(Dispatchers.IO) {
                                                toggleClipLockOnDisk(srcFile, activeClip.isLocked)
                                                refreshNonce += 1
                                            }
                                        } else {
                                            // 模拟器演示片段状态即时切换
                                            allClips = allClips.map { item ->
                                                if (item.id == activeClip.id) {
                                                    item.copy(isLocked = !item.isLocked)
                                                } else {
                                                    item
                                                }
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                LockGlyph(
                                    locked = activeClip.isLocked,
                                    tint = if (activeClip.isLocked) XingruiDesignTokens.AccentWarmOrange else Color(0xFF1C1C1E),
                                )
                            }
                        }
                    }
                }
            }

            // 右侧大字自然时间片段列表（36% 宽）
            Column(
                modifier = Modifier
                    .weight(0.37f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (filteredClips.isEmpty()) {
                    LiquidBentoTile(
                        active = false,
                        onClick = { refreshNonce += 1 },
                        tokens = tokens,
                        cornerRadius = 24.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp),
                    ) { fg, sub ->
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 22.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "暂无${selectedCategory.label}",
                                color = fg,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "轻触刷新存储目录",
                                color = sub,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }
                } else {
                    filteredClips.forEach { clip ->
                        val isCurrent = clip.id == activeClip?.id
                        DvrClipListRow(
                            clip = clip,
                            selected = isCurrent,
                            isPlaying = isCurrent && isPlaying && !videoBlockedByDriving,
                            tokens = tokens,
                            onClick = {
                                selectedClipId = clip.id
                                isPlaying = true
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DvrClipListRow(
    clip: DvrMediaClipItem,
    selected: Boolean,
    isPlaying: Boolean,
    tokens: XingruiTokens,
    onClick: () -> Unit,
) {
    LiquidBentoTile(
        active = selected,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 24.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(98.dp),
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 迷你圆角道路光影缩略图
            RoadMiniThumbnail(
                warmSunset = clip.isLocked,
                modifier = Modifier
                    .width(62.dp)
                    .height(46.dp)
                    .clip(RoundedCornerShape(11.dp)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = clip.displayTitle,
                    color = fg,
                    fontSize = 25.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    style = XingruiDesignTokens.TabularTextStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (clip.isLocked) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(XingruiDesignTokens.AccentWarmOrange),
                        )
                    }
                    val mins = (clip.durationSec / 60).coerceAtLeast(1)
                    val subLabel = if (clip.isLocked) {
                        "已锁定 · ${mins} 分钟"
                    } else {
                        "${mins} 分钟"
                    }
                    Text(
                        text = subLabel,
                        color = sub,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }

            if (selected) {
                PlayingBarsBadge(
                    active = isPlaying,
                    tint = XingruiDesignTokens.AccentCoolBlue,
                )
            }
        }
    }
}

@Composable
private fun RealHardwareVideoTexturePlayer(
    clip: DvrMediaClipItem,
    angle: DvrQuadViewAngle,
    isPlaying: Boolean,
    onPlayerReady: (MediaPlayer?) -> Unit,
    onTextureReady: (TextureView?) -> Unit,
    onCompleted: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filePath = clip.file?.absolutePath ?: return
    var playerHolder by remember(filePath) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(filePath) {
        onDispose {
            onPlayerReady(null)
            runCatching {
                playerHolder?.stop()
            }
            runCatching {
                playerHolder?.release()
            }
            playerHolder = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        applyQuadCameraViewportTransform(this@apply, angle)
                        openMediaPlayerForSurface(
                            filePath = filePath,
                            surface = Surface(st),
                            autoPlay = isPlaying,
                            onReady = { mp ->
                                playerHolder = mp
                                onPlayerReady(mp)
                            },
                            onDone = onCompleted,
                        )
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        applyQuadCameraViewportTransform(this@apply, angle)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        onPlayerReady(null)
                        runCatching { playerHolder?.release() }
                        playerHolder = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
                onTextureReady(this)
            }
        },
        update = { tv ->
            applyQuadCameraViewportTransform(tv, angle)
        },
    )
}

private fun openMediaPlayerForSurface(
    filePath: String,
    surface: Surface,
    autoPlay: Boolean,
    onReady: (MediaPlayer) -> Unit,
    onDone: () -> Unit,
) {
    runCatching {
        val mp = MediaPlayer()
        mp.setDataSource(filePath)
        mp.setSurface(surface)
        mp.setOnPreparedListener { prepared ->
            onReady(prepared)
            if (autoPlay) prepared.start()
        }
        mp.setOnCompletionListener { onDone() }
        mp.prepareAsync()
    }.onFailure {
        runCatching { surface.release() }
    }
}

/**
 * 零拷贝 GPU 合成矩阵变换：对 `1920×800` 2×2 田字格记录仪视频实时放大裁剪任意单路象限。
 */
private fun applyQuadCameraViewportTransform(
    textureView: TextureView,
    angle: DvrQuadViewAngle,
) {
    val w = textureView.width.toFloat()
    val h = textureView.height.toFloat()
    if (w <= 1f || h <= 1f) return
    val m = Matrix()
    when (angle) {
        DvrQuadViewAngle.QUAD -> {
            m.reset()
        }
        DvrQuadViewAngle.FRONT -> {
            m.setScale(2f, 2f, 0f, 0f)
        }
        DvrQuadViewAngle.REAR -> {
            m.setScale(2f, 2f, w, 0f)
        }
        DvrQuadViewAngle.LEFT -> {
            m.setScale(2f, 2f, 0f, h)
        }
        DvrQuadViewAngle.RIGHT -> {
            m.setScale(2f, 2f, w, h)
        }
    }
    textureView.setTransform(m)
}

@Composable
private fun PlayerScrubBar(
    fraction: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safe = fraction.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(28.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    onSeek((change.position.x / w).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    onSeek((offset.x / w).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(Color(0x381C1C1E)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(safe)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color.White),
            )
        }
    }
}

@Composable
private fun DrivingVideoSafetyGateOverlay(
    category: DvrMediaCategory,
    audioContinuing: Boolean = false,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1F2B3E), Color(0xFF151E2C)),
                ),
            )
            .padding(36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (category == DvrMediaCategory.USB_VIDEO && audioContinuing) {
                "行车纯声音播放中"
            } else {
                "行车安全保护中"
            },
            color = Color.White,
            fontSize = 30.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (category == DvrMediaCategory.USB_VIDEO) {
                "行驶中已自动关闭视频画面并保留声音，挂 P 档驻车即可恢复画面"
            } else {
                "挂 P 档驻车后即可在大屏查看记录仪录像回放"
            },
            color = Color(0xFFB8C4D8),
            fontSize = 21.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}

@Composable
private fun EmptyDvrStorageGuideOverlay(category: DvrMediaCategory) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF24344D), Color(0xFF182334)),
                ),
            )
            .padding(36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = when (category) {
                DvrMediaCategory.LOOP_DVR -> "等待外置 U 盘接入自动录像"
                DvrMediaCategory.LOCKED_INCIDENT -> "暂无紧急锁定录像"
                DvrMediaCategory.USB_VIDEO -> "U 盘未发现可播放的 MP4 视频"
            },
            color = Color.White,
            fontSize = 28.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = when (category) {
                DvrMediaCategory.LOOP_DVR -> "插入 U 盘后自动启用原车 360 四路循环录制（不写入车机内置闪存）"
                DvrMediaCategory.LOCKED_INCIDENT -> "急刹碰撞或手动点锁图标的录像将永久保存在此"
                DvrMediaCategory.USB_VIDEO -> "将 MP4 视频放入 U 盘根目录或 Video 文件夹即可驻车播放"
            },
            color = Color(0xFFC2CEE0),
            fontSize = 20.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}

/**
 * 1:1 复刻图 04 的白天城市林荫大道前视宽幅光影画面（供桌面模拟器联调验收）。
 */
@Composable
private fun DaylightUrbanAvenueSceneCanvas(
    angle: DvrQuadViewAngle,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val horizonY = h * 0.54f

        // 晴空天际渐变
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF4F8ED6),
                    Color(0xFF83B8EB),
                    Color(0xFFC7E0F6),
                    Color(0xFFEAF1F8),
                ),
                startY = 0f,
                endY = horizonY,
            ),
            size = Size(w, horizonY),
        )

        // 右上柔和午后阳光散射
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0xCCFFFDF6), Color(0x33FFF3D8), Color.Transparent),
                center = Offset(w * 0.78f, h * 0.24f),
                radius = w * 0.42f,
            ),
            radius = w * 0.42f,
            center = Offset(w * 0.78f, h * 0.24f),
        )

        // 远方城市天际建筑轮廓
        val buildings = listOf(
            Triple(0.36f, 0.34f, 0.055f),
            Triple(0.43f, 0.29f, 0.065f),
            Triple(0.51f, 0.37f, 0.048f),
            Triple(0.57f, 0.27f, 0.070f),
            Triple(0.65f, 0.33f, 0.058f),
        )
        buildings.forEach { (xRatio, topRatio, wRatio) ->
            drawRect(
                color = Color(0x88CFDFF0),
                topLeft = Offset(w * xRatio, h * topRatio),
                size = Size(w * wRatio, horizonY - h * topRatio),
            )
        }

        // 两侧自然林荫绿地与柏油宽幅大道
        drawRect(
            color = Color(0xFF2F4F3A),
            topLeft = Offset(0f, horizonY),
            size = Size(w, h - horizonY),
        )

        val roadPath = Path().apply {
            moveTo(w * 0.45f, horizonY)
            lineTo(w * 0.55f, horizonY)
            lineTo(w * 0.96f, h)
            lineTo(w * 0.04f, h)
            close()
        }
        drawPath(
            path = roadPath,
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF7D8997), Color(0xFF47515D), Color(0xFF2A313B)),
                startY = horizonY,
                endY = h,
            ),
        )

        // 两侧林荫树冠层次
        drawCircle(Color(0xFF3A6444), radius = w * 0.22f, center = Offset(w * 0.06f, h * 0.42f))
        drawCircle(Color(0xFF497853), radius = w * 0.16f, center = Offset(w * 0.18f, h * 0.49f))
        drawCircle(Color(0xFF3A6444), radius = w * 0.23f, center = Offset(w * 0.94f, h * 0.41f))
        drawCircle(Color(0xFF4D7D57), radius = w * 0.16f, center = Offset(w * 0.82f, h * 0.49f))

        // 车道标线（左侧双黄线 + 中间白色虚线 + 右侧边线）
        drawLine(Color(0xFFE5B842), Offset(w * 0.482f, horizonY), Offset(w * 0.14f, h), strokeWidth = 4f)
        drawLine(Color(0xFFE5B842), Offset(w * 0.488f, horizonY), Offset(w * 0.165f, h), strokeWidth = 4f)
        drawLine(Color(0xCCFFFFFF), Offset(w * 0.542f, horizonY), Offset(w * 0.88f, h), strokeWidth = 4f)
        for (seg in 0..3) {
            val t0 = 0.12f + seg * 0.22f
            val t1 = t0 + 0.12f
            val y0 = horizonY + (h - horizonY) * t0
            val y1 = horizonY + (h - horizonY) * t1
            val x0 = w * (0.515f + 0.04f * t0)
            val x1 = w * (0.515f + 0.04f * t1)
            drawLine(Color(0xDDFFFFFF), Offset(x0, y0), Offset(x1, y1), strokeWidth = 5f, cap = StrokeCap.Round)
        }

        // 前方银白色轿车立体剪影
        if (angle != DvrQuadViewAngle.LEFT && angle != DvrQuadViewAngle.RIGHT) {
            val carCx = w * 0.55f
            val carY = h * 0.67f
            drawRoundRect(
                color = Color(0x55000000),
                topLeft = Offset(carCx - w * 0.068f, carY + h * 0.082f),
                size = Size(w * 0.136f, h * 0.024f),
                cornerRadius = CornerRadius(12f, 12f),
            )
            drawRoundRect(
                color = Color(0xFFE8EEF5),
                topLeft = Offset(carCx - w * 0.064f, carY + h * 0.026f),
                size = Size(w * 0.128f, h * 0.058f),
                cornerRadius = CornerRadius(14f, 14f),
            )
            drawRoundRect(
                color = Color(0xFF334155),
                topLeft = Offset(carCx - w * 0.048f, carY),
                size = Size(w * 0.096f, h * 0.036f),
                cornerRadius = CornerRadius(12f, 12f),
            )
            drawRoundRect(
                color = Color(0xFFEF4444),
                topLeft = Offset(carCx - w * 0.056f, carY + h * 0.040f),
                size = Size(w * 0.112f, h * 0.009f),
                cornerRadius = CornerRadius(4f, 4f),
            )
        }
    }
}

@Composable
private fun RoadMiniThumbnail(
    warmSunset: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            brush = Brush.verticalGradient(
                colors = if (warmSunset) {
                    listOf(Color(0xFF6E92C4), Color(0xFFF3C59B))
                } else {
                    listOf(Color(0xFF5D9CE3), Color(0xFFBFE0F8))
                },
                startY = 0f,
                endY = h * 0.55f,
            ),
            size = Size(w, h * 0.55f),
        )
        drawRect(
            color = Color(0xFF3B6647),
            topLeft = Offset(0f, h * 0.55f),
            size = Size(w, h * 0.45f),
        )
        val road = Path().apply {
            moveTo(w * 0.42f, h * 0.55f)
            lineTo(w * 0.58f, h * 0.55f)
            lineTo(w * 0.92f, h)
            lineTo(w * 0.08f, h)
            close()
        }
        drawPath(road, Color(0xFF475260))
        drawLine(Color.White, Offset(w * 0.5f, h * 0.62f), Offset(w * 0.5f, h * 0.92f), strokeWidth = 2f)
    }
}

@Composable
private fun PlayPauseGlyph(isPlaying: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val s = size.minDimension
        if (isPlaying) {
            val barW = s * 0.22f
            drawRoundRect(tint, Offset(s * 0.18f, s * 0.15f), Size(barW, s * 0.70f), CornerRadius(3f, 3f))
            drawRoundRect(tint, Offset(s * 0.60f, s * 0.15f), Size(barW, s * 0.70f), CornerRadius(3f, 3f))
        } else {
            val p = Path().apply {
                moveTo(s * 0.24f, s * 0.14f)
                lineTo(s * 0.84f, s * 0.50f)
                lineTo(s * 0.24f, s * 0.86f)
                close()
            }
            drawPath(p, tint)
        }
    }
}

@Composable
private fun LockGlyph(locked: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val s = size.minDimension
        val stroke = (s * 0.10f).coerceAtLeast(2f)
        drawRoundRect(
            color = tint,
            topLeft = Offset(s * 0.22f, s * 0.44f),
            size = Size(s * 0.56f, s * 0.42f),
            cornerRadius = CornerRadius(s * 0.10f, s * 0.10f),
            style = Stroke(width = stroke),
        )
        drawArc(
            color = tint,
            startAngle = 180f,
            sweepAngle = if (locked) 180f else 135f,
            useCenter = false,
            topLeft = Offset(s * 0.31f, s * 0.16f),
            size = Size(s * 0.38f, s * 0.46f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun QrMiniBadgeIcon(tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val s = size.minDimension
        val cell = s * 0.38f
        val r = CornerRadius(cell * 0.25f, cell * 0.25f)
        val st = Stroke(width = (s * 0.09f).coerceAtLeast(1.8f))
        drawRoundRect(tint, Offset(s * 0.06f, s * 0.06f), Size(cell, cell), r, style = st)
        drawRoundRect(tint, Offset(s * 0.56f, s * 0.06f), Size(cell, cell), r, style = st)
        drawRoundRect(tint, Offset(s * 0.06f, s * 0.56f), Size(cell, cell), r, style = st)
        drawCircle(tint, radius = s * 0.12f, center = Offset(s * 0.75f, s * 0.75f))
    }
}

@Composable
private fun PlayingBarsBadge(active: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val barW = w * 0.18f
        val heights = if (active) floatArrayOf(0.45f, 0.85f, 0.60f) else floatArrayOf(0.35f, 0.35f, 0.35f)
        for (i in 0..2) {
            val bh = h * heights[i]
            drawRoundRect(
                color = tint,
                topLeft = Offset(w * (0.12f + i * 0.30f), h - bh - h * 0.1f),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

private fun formatMmSs(totalSec: Int): String {
    val m = (totalSec / 60).coerceAtLeast(0)
    val s = (totalSec % 60).coerceIn(0, 59)
    return String.format(Locale.US, "%02d:%02d", m, s)
}

private fun formatNaturalClipTitle(file: File, category: DvrMediaCategory): String {
    if (category == DvrMediaCategory.USB_VIDEO) {
        return file.nameWithoutExtension.take(22).ifBlank { "车载视频" }
    }
    val ts = parseTimestampFromDvrName(file.name) ?: file.lastModified()
    val cal = Calendar.getInstance().apply { timeInMillis = ts }
    val nowCal = Calendar.getInstance()
    val timePart = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts))
    return when {
        DateUtils.isToday(ts) -> "今天 $timePart"
        cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            cal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR) - 1 -> "昨天 $timePart"
        else -> SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA).format(Date(ts))
    }
}

private fun parseTimestampFromDvrName(name: String): Long? {
    val regex = Regex("(\\d{8})_(\\d{6})")
    val m = regex.find(name) ?: return null
    return runCatching {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("${m.groupValues[1]}_${m.groupValues[2]}")?.time
    }.getOrNull()
}

private fun probeClipDurationSeconds(file: File): Int {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 60_000L
        ((ms + 500L) / 1000L).toInt().coerceAtLeast(1)
    } catch (_: Throwable) {
        60
    } finally {
        runCatching { retriever.release() }
    }
}

private fun toggleClipLockOnDisk(file: File, currentlyLocked: Boolean) {
    runCatching {
        val parent = file.parentFile ?: return
        if (!currentlyLocked) {
            val lockDir = File(parent, AutoIncidentLocker.LOCKED_DIR_NAME).apply { mkdirs() }
            val dest = File(lockDir, file.name)
            if (!dest.exists()) {
                file.copyTo(dest, overwrite = false)
            }
        } else if (parent.name == AutoIncidentLocker.LOCKED_DIR_NAME) {
            // 仅移除 XingruiLockedEvents 锁定副本（原循环切片不受影响；若无原片则移回上级循环目录）
            val upper = parent.parentFile
            if (upper != null && upper.canWrite()) {
                val backFile = File(upper, file.name)
                if (!backFile.exists()) {
                    file.renameTo(backFile)
                } else {
                    file.delete()
                }
            }
        }
    }
}

private fun loadLocalDvrAndUsbClips(
    context: Context,
    isEmulatorDemo: Boolean,
): List<DvrMediaClipItem> {
    val result = mutableListOf<DvrMediaClipItem>()
    val resolution = runCatching { DvrStorageResolver.resolveAsyncSafe(context) }.getOrNull()
    val dvrRoot = SharedBdstarEvsPipeline.resolveWritableExternalUsbDvrDir(context)
        ?: resolution?.preferredRoot

    // 1) 扫描循环录像与 XingruiLockedEvents 紧急锁定录像
    if (dvrRoot != null && dvrRoot.exists() && dvrRoot.canRead()) {
        dvrRoot.listFiles()
            ?.filter {
                it.isFile &&
                    !it.name.startsWith(".") &&
                    (it.name.endsWith(".mp4", true) || it.name.endsWith(".ts", true))
            }
            ?.sortedByDescending { it.lastModified() }
            ?.take(40)
            ?.forEach { f ->
                val lockedByName = f.name.contains("lock", true) || f.name.contains("event", true)
                val cat = if (lockedByName) DvrMediaCategory.LOCKED_INCIDENT else DvrMediaCategory.LOOP_DVR
                result += DvrMediaClipItem(
                    id = f.absolutePath,
                    file = f,
                    category = cat,
                    displayTitle = formatNaturalClipTitle(f, cat),
                    durationSec = probeClipDurationSeconds(f),
                    isLocked = lockedByName,
                    modifiedMs = f.lastModified(),
                    isQuadDvrClip = true,
                )
            }

        val lockedDir = File(dvrRoot, AutoIncidentLocker.LOCKED_DIR_NAME)
        if (lockedDir.exists() && lockedDir.canRead()) {
            lockedDir.listFiles()
                ?.flatMap { node ->
                    if (node.isDirectory) node.listFiles()?.toList().orEmpty() else listOf(node)
                }
                ?.filter {
                    it.isFile &&
                        !it.name.startsWith(".") &&
                        (it.name.endsWith(".mp4", true) || it.name.endsWith(".ts", true))
                }
                ?.sortedByDescending { it.lastModified() }
                ?.take(30)
                ?.forEach { f ->
                    result += DvrMediaClipItem(
                        id = f.absolutePath,
                        file = f,
                        category = DvrMediaCategory.LOCKED_INCIDENT,
                        displayTitle = formatNaturalClipTitle(f, DvrMediaCategory.LOCKED_INCIDENT),
                        durationSec = probeClipDurationSeconds(f),
                        isLocked = true,
                        modifiedMs = f.lastModified(),
                        isQuadDvrClip = true,
                    )
                }
        }
    }

    // 2) 扫描外置 U 盘上的影视 / 普通 MP4 视频（排除 XingruiDVR 记录仪目录）
    val usbRoots = VehicleProbeExporter.detectReadableUsbDirs(context)
    for (usb in usbRoots) {
        val videoDirs = listOf(usb, File(usb, "Video"), File(usb, "Movies"))
        for (vDir in videoDirs) {
            if (!vDir.exists() || !vDir.isDirectory || !vDir.canRead()) continue
            vDir.listFiles()
                ?.filter {
                    it.isFile &&
                        !it.name.startsWith(".") &&
                        !it.name.startsWith("dvr_", true) &&
                        it.name.endsWith(".mp4", true)
                }
                ?.sortedByDescending { it.lastModified() }
                ?.take(25)
                ?.forEach { f ->
                    if (result.none { it.id == f.absolutePath }) {
                        result += DvrMediaClipItem(
                            id = f.absolutePath,
                            file = f,
                            category = DvrMediaCategory.USB_VIDEO,
                            displayTitle = formatNaturalClipTitle(f, DvrMediaCategory.USB_VIDEO),
                            durationSec = probeClipDurationSeconds(f),
                            isLocked = false,
                            modifiedMs = f.lastModified(),
                            isQuadDvrClip = false,
                        )
                    }
                }
        }
    }

    // 3) 桌面模拟器联调验收态（无外置盘真录像时展示图 04 同款清爽时间列表供交互验证）
    if (result.isEmpty() && isEmulatorDemo) {
        val now = System.currentTimeMillis()
        result += listOf(
            DvrMediaClipItem("demo-1", null, DvrMediaCategory.LOOP_DVR, "今天 18:42", 180, false, now, true),
            DvrMediaClipItem("demo-2", null, DvrMediaCategory.LOOP_DVR, "今天 18:39", 60, true, now - 180_000L, true),
            DvrMediaClipItem("demo-3", null, DvrMediaCategory.LOOP_DVR, "今天 18:36", 180, false, now - 360_000L, true),
            DvrMediaClipItem("demo-4", null, DvrMediaCategory.LOOP_DVR, "今天 18:33", 180, false, now - 540_000L, true),
            DvrMediaClipItem("demo-5", null, DvrMediaCategory.LOOP_DVR, "今天 18:30", 180, false, now - 720_000L, true),
            DvrMediaClipItem("demo-lock-1", null, DvrMediaCategory.LOCKED_INCIDENT, "今天 18:39", 60, true, now - 180_000L, true),
            DvrMediaClipItem("demo-usb-1", null, DvrMediaCategory.USB_VIDEO, "环海公路旅拍记录", 240, false, now - 900_000L, false),
        )
    }

    return result
}
