package com.shilapi.xcertplay.xingrui.dvr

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
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    val durationMeasured: Boolean = false,
)

/**
 * iOS 27 原生规范行车记录仪回放、P 档车位四向留证与车载视频中心：
 * 1) 零阻塞秒开列表：通过 [DvrClipRepository.scanCatalogFast] 纯元数据秒扫，彻底移除 95 个文件 MediaMetadataRetriever 阻塞；
 * 2) 零卡顿后台切流 + GPU 鱼眼拉直矫正：复用唯一 [DvrGlVideoPlayerView]，切换右侧片段在后台线程异步 reset/prepareAsync，
 *    主线程 0ms 停顿，并在左上角支持实时切换 `[鱼眼矫正]` 与 `前视 / 后视 / 左盲区 / 右盲区 / 四路同屏`；
 * 3) P 档地库四向防剐蹭留证照统一并入顶栏「手机快传（含车位留证）」，零多余一级菜单。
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
    var fisheyeUndistort by remember { mutableStateOf(SharedBdstarEvsPipeline.fisheyeUndistortEnabled) }

    var allClips by remember { mutableStateOf<List<DvrMediaClipItem>>(emptyList()) }
    var parkingSnapshotCount by remember { mutableIntStateOf(0) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshNonce, isEmulatorDemo) {
        val catalog = withContext(Dispatchers.IO) {
            DvrClipRepository.scanCatalogFast(context, isEmulatorDemo)
        }
        allClips = catalog.clips
        parkingSnapshotCount = catalog.parkingSnapshotCount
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
    var measuredDurationSec by remember(activeClip?.id) {
        mutableIntStateOf((activeClip?.durationSec ?: 60).coerceAtLeast(1))
    }
    var progressFraction by remember(activeClip?.id) {
        mutableFloatStateOf(if (activeClip?.file == null && isEmulatorDemo) 0.433f else 0f)
    }
    var glPlayerViewRef by remember { mutableStateOf<DvrGlVideoPlayerView?>(null) }

    val videoBlockedByDriving = !isParkedSafeForVideo && !isEmulatorDemo
    val allowUsbAudioOnlyWhileDriving = videoBlockedByDriving && selectedCategory == DvrMediaCategory.USB_VIDEO

    LaunchedEffect(videoBlockedByDriving, selectedCategory) {
        if (videoBlockedByDriving && selectedCategory != DvrMediaCategory.USB_VIDEO) {
            isPlaying = false
        }
    }

    // 模拟器无真文件时的演示进度步进
    LaunchedEffect(activeClip?.id, isPlaying, videoBlockedByDriving, isEmulatorDemo) {
        while (isActive && isPlaying && !videoBlockedByDriving && activeClip != null && activeClip.file == null && isEmulatorDemo) {
            val step = 0.25f / activeClip.durationSec.coerceAtLeast(30)
            val next = progressFraction + step
            progressFraction = if (next >= 1f) 0f else next
            delay(250L)
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // ==================== 顶栏：三段式胶囊轨 + 地库车位照与手机快传 ====================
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
                trackHeight = 56.dp,
                trackPadding = 5.dp,
                modifier = Modifier.width(448.dp),
            ) { idx, isSelected ->
                Text(
                    text = DvrMediaCategory.entries[idx].label,
                    color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                    fontSize = 21.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (parkingSnapshotCount > 0) {
                    LiquidBentoTile(
                        active = false,
                        onClick = onOpenPhoneQuickTransfer,
                        tokens = tokens,
                        cornerRadius = 28.dp,
                        modifier = Modifier.height(56.dp),
                    ) { fg, sub ->
                        Row(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(tokens.brandGreen),
                            )
                            Text(
                                text = "车位留证 $parkingSnapshotCount 张",
                                color = fg,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Medium,
                                style = XingruiDesignTokens.TabularTextStyle,
                                maxLines = 1,
                            )
                        }
                    }
                }

                LiquidBentoTile(
                    active = true,
                    onClick = onOpenPhoneQuickTransfer,
                    tokens = tokens,
                    cornerRadius = 28.dp,
                    modifier = Modifier.height(56.dp),
                ) { fg, _ ->
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 22.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QrMiniBadgeIcon(tint = tokens.accentBlue)
                        Text(
                            text = "手机快传",
                            color = fg,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // ==================== 主体：63% GPU 鱼眼矫正播放器 + 37% 清爽时间列表 ====================
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(0.63f)
                    .fillMaxHeight()
                    .shadow(
                        elevation = 8.dp,
                        shape = RoundedCornerShape(24.dp),
                        ambientColor = Color(0x28000000),
                        spotColor = Color(0x28000000),
                    )
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF14161B))
                    .border(1.dp, tokens.hairline, RoundedCornerShape(24.dp)),
            ) {
                if (activeClip == null) {
                    if (videoBlockedByDriving) {
                        DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = false)
                    } else {
                        EmptyDvrStorageGuideOverlay(category = selectedCategory)
                    }
                } else if (activeClip.file != null && (!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving)) {
                    DisposableEffect(Unit) {
                        onDispose {
                            glPlayerViewRef?.releaseAllAsync()
                            glPlayerViewRef = null
                        }
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            DvrGlVideoPlayerView(
                                context = ctx,
                                onDurationAndPosition = { durMs, posMs, _ ->
                                    val durSec = ((durMs + 500L) / 1000L).toInt().coerceAtLeast(1)
                                    measuredDurationSec = durSec
                                    progressFraction = (posMs.toFloat() / durMs.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                    // 同步回填列表显示时长，零额外文件扫描
                                    allClips = allClips.map { item ->
                                        if (item.id == activeClip.id && (!item.durationMeasured || item.durationSec != durSec)) {
                                            item.copy(durationSec = durSec, durationMeasured = true)
                                        } else {
                                            item
                                        }
                                    }
                                },
                                onPlaybackCompleted = {
                                    isPlaying = false
                                    progressFraction = 1f
                                },
                            ).also { view ->
                                glPlayerViewRef = view
                                view.bindPlaybackState(
                                    file = activeClip.file,
                                    isQuadClip = activeClip.isQuadDvrClip,
                                    angle = selectedAngle,
                                    undistortEnabled = fisheyeUndistort,
                                    shouldPlay = isPlaying,
                                )
                            }
                        },
                        update = { view ->
                            view.bindPlaybackState(
                                file = activeClip.file,
                                isQuadClip = activeClip.isQuadDvrClip,
                                angle = selectedAngle,
                                undistortEnabled = fisheyeUndistort,
                                shouldPlay = isPlaying && (!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving),
                            )
                        },
                    )
                    if (videoBlockedByDriving) {
                        DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = isPlaying)
                    }
                } else if (videoBlockedByDriving) {
                    DrivingVideoSafetyGateOverlay(category = selectedCategory, audioContinuing = false)
                } else {
                    DaylightUrbanAvenueSceneCanvas(
                        angle = selectedAngle,
                        undistort = fisheyeUndistort,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                // 左上角：视角切换胶囊 + 右上角：鱼眼矫正开关胶囊
                if (!videoBlockedByDriving && activeClip != null && activeClip.isQuadDvrClip) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(14.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x8C1C1C1E))
                            .border(0.8.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        DvrQuadViewAngle.entries.forEach { angle ->
                            val active = selectedAngle == angle
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (active) Color.White else Color.Transparent)
                                    .clickable { selectedAngle = angle }
                                    .padding(horizontal = 13.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = angle.label,
                                    color = if (active) Color(0xFF1C1C1E) else Color(0xFFF2F2F7),
                                    fontSize = 16.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(14.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (fisheyeUndistort) Color.White else Color(0x8C1C1C1E))
                            .border(0.8.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                            .clickable {
                                val next = !fisheyeUndistort
                                fisheyeUndistort = next
                                SharedBdstarEvsPipeline.setFisheyeUndistort(next)
                            }
                            .padding(horizontal = 15.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (fisheyeUndistort) "鱼眼矫正" else "原始广角",
                            color = if (fisheyeUndistort) Color(0xFF1C1C1E) else Color(0xFFF2F2F7),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }

                // 底部内嵌 iOS 27 通透播放控制胶囊（大进度条支持驻车精细拖拽 scrubbing）
                if ((!videoBlockedByDriving || allowUsbAudioOnlyWhileDriving) && activeClip != null) {
                    val totalSec = measuredDurationSec.coerceAtLeast(activeClip.durationSec.coerceAtLeast(1))
                    val curSec = (progressFraction * totalSec).toInt().coerceIn(0, totalSec)

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(14.dp)
                            .height(66.dp)
                            .clip(RoundedCornerShape(33.dp))
                            .background(Color(0xA61C1C1E))
                            .border(0.8.dp, Color(0x40FFFFFF), RoundedCornerShape(33.dp))
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .clickable {
                                    isPlaying = !isPlaying
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            PlayPauseGlyph(isPlaying = isPlaying, tint = Color(0xFF1C1C1E))
                        }

                        Text(
                            text = formatMmSs(curSec),
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            style = XingruiDesignTokens.TabularTextStyle,
                            maxLines = 1,
                        )

                        PlayerScrubBar(
                            fraction = progressFraction,
                            onSeek = { targetF ->
                                val f = targetF.coerceIn(0f, 1f)
                                progressFraction = f
                                glPlayerViewRef?.seekToFraction(f)
                            },
                            modifier = Modifier.weight(1f),
                        )

                        Text(
                            text = formatMmSs(totalSec),
                            color = Color(0xFFB8B8BF),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Normal,
                            style = XingruiDesignTokens.TabularTextStyle,
                            maxLines = 1,
                        )

                        if (selectedCategory != DvrMediaCategory.USB_VIDEO) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(CircleShape)
                                    .background(if (activeClip.isLocked) Color.White else Color(0x33FFFFFF))
                                    .clickable {
                                        val srcFile = activeClip.file
                                        if (srcFile != null) {
                                            scope.launch(Dispatchers.IO) {
                                                toggleClipLockOnDisk(srcFile, activeClip.isLocked)
                                                refreshNonce += 1
                                            }
                                        } else {
                                            allClips = allClips.map { item ->
                                                if (item.id == activeClip.id) item.copy(isLocked = !item.isLocked) else item
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                LockGlyph(
                                    locked = activeClip.isLocked,
                                    tint = if (activeClip.isLocked) XingruiDesignTokens.AccentWarmOrange else Color.White,
                                )
                            }
                        }
                    }
                }
            }

            // 右侧 iOS 27 通透分组时间列表
            Column(
                modifier = Modifier
                    .weight(0.37f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (filteredClips.isEmpty()) {
                    LiquidBentoTile(
                        active = false,
                        onClick = { refreshNonce += 1 },
                        tokens = tokens,
                        cornerRadius = 24.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(106.dp),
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
                                fontSize = 23.sp,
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
            .height(92.dp),
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            RoadMiniThumbnail(
                warmSunset = clip.isLocked,
                modifier = Modifier
                    .width(58.dp)
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = clip.displayTitle,
                    color = fg,
                    fontSize = 24.sp,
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
                    val subLabel = buildClipSubtitle(clip)
                    Text(
                        text = subLabel,
                        color = sub,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Normal,
                        style = XingruiDesignTokens.TabularTextStyle,
                        maxLines = 1,
                    )
                }
            }

            if (selected) {
                PlayingBarsBadge(
                    active = isPlaying,
                    tint = tokens.accentBlue,
                )
            }
        }
    }
}

private fun buildClipSubtitle(clip: DvrMediaClipItem): String {
    val timeText = when {
        clip.durationMeasured && clip.durationSec >= 60 && clip.durationSec % 60 == 0 -> "${clip.durationSec / 60} 分钟"
        clip.durationMeasured && clip.durationSec > 0 -> formatMmSs(clip.durationSec)
        clip.category == DvrMediaCategory.USB_VIDEO && clip.file != null -> {
            val mb = (clip.file.length() / (1024.0 * 1024.0)).coerceAtLeast(0.1)
            String.format(Locale.US, "%.0f MB", mb)
        }
        else -> "${(clip.durationSec / 60).coerceAtLeast(1)} 分钟"
    }
    return if (clip.isLocked) "已锁定 · $timeText" else timeText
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
            .height(30.dp)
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
                .height(9.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(Color(0x40FFFFFF)),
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
                    listOf(Color(0xFF1E2026), Color(0xFF141519)),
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
            fontSize = 29.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (category == DvrMediaCategory.USB_VIDEO) {
                "行驶中已自动关闭视频画面并保留声音，挂 P 档驻车即可恢复画面"
            } else {
                "挂 P 档驻车后即可在大屏查看记录仪录像回放"
            },
            color = Color(0xFFB0B3BC),
            fontSize = 20.sp,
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
                    listOf(Color(0xFF202229), Color(0xFF15161B)),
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
            fontSize = 27.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = when (category) {
                DvrMediaCategory.LOOP_DVR -> "插入 U 盘后自动启用原车 360 四路循环录制（不写入车机内置闪存）"
                DvrMediaCategory.LOCKED_INCIDENT -> "急刹碰撞或手动点锁图标的录像将永久保存在此"
                DvrMediaCategory.USB_VIDEO -> "将 MP4 视频放入 U 盘根目录或 Video 文件夹即可驻车播放"
            },
            color = Color(0xFFB0B3BC),
            fontSize = 19.sp,
            fontWeight = FontWeight.Normal,
        )
    }
}

@Composable
private fun DaylightUrbanAvenueSceneCanvas(
    angle: DvrQuadViewAngle,
    undistort: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (angle == DvrQuadViewAngle.QUAD) {
            val hw = w * 0.5f
            val hh = h * 0.5f
            val cells = listOf(
                Offset(0f, 0f) to "前视",
                Offset(hw, 0f) to "后视",
                Offset(0f, hh) to "左盲区",
                Offset(hw, hh) to "右盲区",
            )
            cells.forEach { (origin, _) ->
                drawSingleDemoRoad(origin.x, origin.y, hw, hh, showCar = origin.y == 0f, undistort = undistort)
            }
            drawLine(Color(0x55FFFFFF), Offset(hw, 0f), Offset(hw, h), strokeWidth = 1.5f)
            drawLine(Color(0x55FFFFFF), Offset(0f, hh), Offset(w, hh), strokeWidth = 1.5f)
        } else {
            drawSingleDemoRoad(
                ox = 0f,
                oy = 0f,
                w = w,
                h = h,
                showCar = angle != DvrQuadViewAngle.LEFT && angle != DvrQuadViewAngle.RIGHT,
                undistort = undistort,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSingleDemoRoad(
    ox: Float,
    oy: Float,
    w: Float,
    h: Float,
    showCar: Boolean,
    undistort: Boolean,
) {
    val horizonY = oy + h * 0.52f
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF4C86C9), Color(0xFF88B8E6), Color(0xFFDCEBF7)),
            startY = oy,
            endY = horizonY,
        ),
        topLeft = Offset(ox, oy),
        size = Size(w, horizonY - oy),
    )
    drawRect(
        color = Color(0xFF33523D),
        topLeft = Offset(ox, horizonY),
        size = Size(w, oy + h - horizonY),
    )
    val roadPath = Path().apply {
        moveTo(ox + w * 0.45f, horizonY)
        lineTo(ox + w * 0.55f, horizonY)
        lineTo(ox + w * 0.96f, oy + h)
        lineTo(ox + w * 0.04f, oy + h)
        close()
    }
    drawPath(
        path = roadPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF75808E), Color(0xFF424A55), Color(0xFF282E36)),
            startY = horizonY,
            endY = oy + h,
        ),
    )
    if (undistort) {
        drawLine(Color(0xFFE5B842), Offset(ox + w * 0.484f, horizonY), Offset(ox + w * 0.15f, oy + h), strokeWidth = 3.5f)
        drawLine(Color(0xCCFFFFFF), Offset(ox + w * 0.540f, horizonY), Offset(ox + w * 0.87f, oy + h), strokeWidth = 3.5f)
    } else {
        val curved = Path().apply {
            moveTo(ox + w * 0.484f, horizonY)
            quadraticBezierTo(ox + w * 0.24f, oy + h * 0.72f, ox + w * 0.12f, oy + h)
        }
        drawPath(curved, Color(0xFFE5B842), style = Stroke(width = 3.5f))
    }
    if (showCar) {
        val carCx = ox + w * 0.54f
        val carY = oy + h * 0.66f
        drawRoundRect(
            color = Color(0xFFE8EEF5),
            topLeft = Offset(carCx - w * 0.062f, carY + h * 0.025f),
            size = Size(w * 0.124f, h * 0.056f),
            cornerRadius = CornerRadius(12f, 12f),
        )
        drawRoundRect(
            color = Color(0xFF334155),
            topLeft = Offset(carCx - w * 0.046f, carY),
            size = Size(w * 0.092f, h * 0.034f),
            cornerRadius = CornerRadius(10f, 10f),
        )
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
                    listOf(Color(0xFF6E8DB8), Color(0xFFEBBF98))
                } else {
                    listOf(Color(0xFF5D94D4), Color(0xFFC2DCF2))
                },
                startY = 0f,
                endY = h * 0.55f,
            ),
            size = Size(w, h * 0.55f),
        )
        drawRect(
            color = Color(0xFF3B6146),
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
        drawPath(road, Color(0xFF454E5B))
        drawLine(Color.White, Offset(w * 0.5f, h * 0.62f), Offset(w * 0.5f, h * 0.92f), strokeWidth = 2f)
    }
}

@Composable
private fun PlayPauseGlyph(isPlaying: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(19.dp)) {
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
    Canvas(modifier = Modifier.size(21.dp)) {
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
    Canvas(modifier = Modifier.size(21.dp)) {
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
    Canvas(modifier = Modifier.size(21.dp)) {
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
