package com.shilapi.xcertplay.xingrui.vision

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.LiquidSlidingSegmentTrack
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.cockpit.ParkTripSummaryToast
import com.shilapi.xcertplay.xingrui.dvr.SharedBdstarEvsPipeline
import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

/**
 * 1) iOS 27 原生规范无顶栏圆角转向盲区画中画（540×340dp）：
 *    - 避开左侧 CarPlay Dock 栏安全区，采用无边框大圆角（28dp）GPU 侧视马路牙子扶正去铁皮画面；
 *    - 左上角仅叠一枚半透明磨砂微胶囊（转向绿标 + `左盲区 / 右盲区`），右上角点击一键展开「左鸟瞰+右主视」全景 360。
 */
@Composable
fun XingruiBlindSpotPipOverlay(
    darkMode: Boolean,
    blindState: TurnBlindSpotController.TurnBlindSpotState,
    isAvnOffPaused: Boolean,
    isStrSleeping: Boolean,
    onExpandLive360: () -> Unit,
    onDismissCurrentSide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val isLeft = blindState.activeSide == TurnBlindSpotController.BlindSpotSide.LEFT
        val align = if (isLeft) Alignment.BottomStart else Alignment.BottomEnd
        val startPad = if (isLeft) 132.dp else 20.dp
        val endPad = if (isLeft) 20.dp else 24.dp
        val labelText = if (isLeft) "◀ 左盲区" else "右盲区 ▶"
        val shape = RoundedCornerShape(28.dp)

        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .align(align)
                    .padding(start = startPad, end = endPad, bottom = 22.dp)
                    .width(540.dp)
                    .height(340.dp)
                    .shadow(
                        elevation = 18.dp,
                        shape = shape,
                        ambientColor = Color(0x55000000),
                        spotColor = Color(0x55000000),
                    )
                    .clip(shape)
                    .background(Color(0xFF141519))
                    .border(1.2.dp, Color(0x52FFFFFF), shape)
                    .pointerInput(blindState.activeSide) {
                        var dragSum = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { dragSum = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragSum += dragAmount
                                if (abs(dragSum) > 84f) {
                                    dragSum = 0f
                                    onDismissCurrentSide()
                                }
                            },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onExpandLive360,
                    ),
            ) {
                BdstarEvsComposeView(
                    modifier = Modifier.fillMaxSize(),
                    viewMode = blindState.recommendedCameraMode,
                    isAvnOffPaused = isAvnOffPaused,
                    isStrShutdown = isStrSleeping,
                    isOemAvmActive = blindState.oemAvmConflictActive,
                    mayAttach = blindState.mayAttachEvsStream,
                    showControlsOverlay = false,
                    onRequestOemFullscreen360 = onExpandLive360,
                )

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x991C1C1E))
                        .border(0.8.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF30D158)),
                    )
                    Text(
                        text = labelText,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0x991C1C1E))
                            .border(0.8.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                            .clickable(onClick = onExpandLive360)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "全景 360",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0x991C1C1E))
                            .border(0.8.dp, Color(0x38FFFFFF), CircleShape)
                            .clickable(onClick = onDismissCurrentSide),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "✕",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 2) CarPlay 同屏「左 36% 2D 全车身俯视鸟瞰拼接 ＋ 右 62.5% 去畸变高清主视角」360 实时环视浮层：
 *    - 单消费者零拷贝 GPU 直出：左侧实时合成星瑞全车四周 360° 地面鸟瞰，右侧展示当前选中的去畸变平直主画面；
 *    - 三重便捷切换：
 *      ① 直接点左侧小车四周（车头 / 车尾 / 左车身 / 右车身）任意位置秒切对应高清视角；
 *      ② 顶栏 5 档大胶囊轨 `[前视 | 后视 | 左侧 | 右侧 | 四路]` 一键切；
 *      ③ 在右侧主画面上左右轻划循环切换方位；
 *    - 点击 `[原厂 3D]` 自动挂载系统级 `◀ 返回 CarPlay 360` 悬浮胶囊，点 1 下即切回对比。
 */
@Composable
fun XingruiLiveAvmModal(
    visible: Boolean,
    darkMode: Boolean,
    isAvnOffPaused: Boolean,
    isStrSleeping: Boolean,
    oemAvmConflictActive: Boolean,
    mayAttachEvsStream: Boolean,
    preferredBlindSide: TurnBlindSpotController.BlindSpotSide = TurnBlindSpotController.BlindSpotSide.NONE,
    steeringSignalProvider: () -> SteeringSignal = { SteeringSignal(0f, 0L) },
    onSwitchToOem360: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var selectedMode by remember { mutableStateOf(EvsCameraViewMode.QUAD_ALL) }
        var undistort by remember { mutableStateOf(SharedBdstarEvsPipeline.fisheyeUndistortEnabled) }
        var interactionNonce by remember { mutableLongStateOf(0L) }

        // 每次新打开默认四路同屏（点任意一侧立即放大看单边完整视角）；转向灯激活时聚焦对应侧
        LaunchedEffect(visible) {
            if (visible) {
                selectedMode = when (preferredBlindSide) {
                    TurnBlindSpotController.BlindSpotSide.LEFT -> EvsCameraViewMode.LEFT
                    TurnBlindSpotController.BlindSpotSide.RIGHT -> EvsCameraViewMode.RIGHT
                    else -> EvsCameraViewMode.QUAD_ALL
                }
            }
        }

        val modes = remember {
            listOf(
                EvsCameraViewMode.QUAD_ALL to "四路同屏",
                EvsCameraViewMode.FRONT to "前视",
                EvsCameraViewMode.REAR to "后视",
                EvsCameraViewMode.LEFT to "左侧",
                EvsCameraViewMode.RIGHT to "右侧",
            )
        }
        val selectedIdx = modes.indexOfFirst { it.first == selectedMode }.coerceAtLeast(0)

        val cycleOrder = remember {
            listOf(
                EvsCameraViewMode.FRONT,
                EvsCameraViewMode.RIGHT,
                EvsCameraViewMode.REAR,
                EvsCameraViewMode.LEFT,
            )
        }

        LaunchedEffect(visible, oemAvmConflictActive) {
            if (visible && oemAvmConflictActive) {
                onDismiss()
            }
        }

        LaunchedEffect(visible, interactionNonce) {
            if (visible) {
                delay(30_000L)
                onDismiss()
            }
        }

        Box(modifier = modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(130)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (darkMode) Color(0x9E050507) else Color(0x62121216))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.96f, animationSpec = tween(170)),
                exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.96f, animationSpec = tween(130)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                LiquidGlassShell(
                    tokens = tokens,
                    isPopover = true,
                    cornerRadius = 38.dp,
                    modifier = Modifier
                        .width(1284.dp)
                        .height(752.dp)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    interactionNonce += 1L
                                }
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 顶栏：5 档视角胶囊轨 + [畸变矫正] + [原厂 3D] + [✕]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LiquidSlidingSegmentTrack(
                                count = modes.size,
                                selectedIndex = selectedIdx,
                                onSelected = { idx -> selectedMode = modes[idx].first },
                                tokens = tokens,
                                trackHeight = 56.dp,
                                trackPadding = 5.dp,
                                modifier = Modifier.width(640.dp),
                            ) { idx, isSelected ->
                                Text(
                                    text = modes[idx].second,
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
                                LiquidBentoTile(
                                    active = undistort,
                                    onClick = {
                                        val next = !undistort
                                        undistort = next
                                        SharedBdstarEvsPipeline.setFisheyeUndistort(next)
                                    },
                                    tokens = tokens,
                                    cornerRadius = 28.dp,
                                    modifier = Modifier.height(56.dp),
                                ) { fg, _ ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .padding(horizontal = 20.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (undistort) "畸变矫正" else "原始广角",
                                            color = fg,
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = {
                                        onDismiss()
                                        onSwitchToOem360()
                                    },
                                    tokens = tokens,
                                    cornerRadius = 28.dp,
                                    modifier = Modifier.height(56.dp),
                                ) { fg, _ ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .padding(horizontal = 20.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "原厂 3D",
                                            color = fg,
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = onDismiss,
                                    tokens = tokens,
                                    cornerRadius = 28.dp,
                                    modifier = Modifier.size(56.dp),
                                ) { fg, _ ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("✕", color = fg, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        }

                        // 主视频舞台（单一 SurfaceView 零拷贝同时绘制左 36% 2D 鸟瞰 + 右 62.5% 高清主视角）
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            BdstarEvsComposeView(
                                modifier = Modifier.fillMaxSize(),
                                viewMode = selectedMode,
                                onViewModeChange = { selectedMode = it },
                                isAvnOffPaused = isAvnOffPaused,
                                isStrShutdown = isStrSleeping,
                                isOemAvmActive = oemAvmConflictActive,
                                mayAttach = mayAttachEvsStream,
                                showControlsOverlay = false,
                                onRequestOemFullscreen360 = {
                                    onDismiss()
                                    onSwitchToOem360()
                                },
                            )

                            // 四路同屏态：点击任意象限立刻放大查看该单边完整视角；单边全屏态点画面或顶栏一键切回四路
                            if (selectedMode == EvsCameraViewMode.QUAD_ALL) {
                                QuadTapToFocusOverlay(
                                    onSelectSide = { side -> selectedMode = side },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else if (!selectedMode.isBevSplitMode) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pointerInput(selectedMode) {
                                            detectTapGestures {
                                                selectedMode = EvsCameraViewMode.QUAD_ALL
                                            }
                                        },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .padding(bottom = 16.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(Color(0x991C1C1E))
                                            .border(0.8.dp, Color(0x40FFFFFF), RoundedCornerShape(999.dp))
                                            .clickable { selectedMode = EvsCameraViewMode.QUAD_ALL }
                                            .padding(horizontal = 20.dp, vertical = 9.dp),
                                    ) {
                                        Text(
                                            text = "点击画面返回四路同屏",
                                            color = Color.White,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }

                            // BEV 双栏交互与俯视星瑞车模层（与 GLSL 分栏 0.36 / 0.375 像素级 1:1 对齐）
                            if (selectedMode.isBevSplitMode) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    // 左 36%：2D 俯视鸟瞰真车 + 扇形视野高亮 + 前后随动轨迹带 + 点击任意车周方位秒切主视角
                                    BevTopDownInteractiveOverlay(
                                        selectedMode = selectedMode,
                                        steeringSignalProvider = steeringSignalProvider,
                                        onSelectSector = { target -> selectedMode = target },
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .weight(0.36f),
                                    )

                                    // 中间 1.5% 分隔带
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .weight(0.015f),
                                    )

                                    // 右 62.5%：高清主视角 + 前进/倒车引导线与侧向平行贴边线 + 左右滑动顺滑切视角
                                    BevRightMainInteractiveOverlay(
                                        selectedMode = selectedMode,
                                        undistort = undistort,
                                        steeringSignalProvider = steeringSignalProvider,
                                        onSwipeStep = { delta ->
                                            val curIdx = cycleOrder.indexOf(selectedMode).coerceAtLeast(0)
                                            val nextIdx = (curIdx + delta + cycleOrder.size) % cycleOrder.size
                                            selectedMode = cycleOrder[nextIdx]
                                        },
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .weight(0.625f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 四路同屏 2×2 交互热区（对应星瑞 bdstar 1920×800 四宫格：左上前、右上后、左下左、右下右）：
 * 点击任意一边立刻切至该单边全幅去鱼眼视角。
 */
@Composable
private fun QuadTapToFocusOverlay(
    onSelectSide: (EvsCameraViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            QuadSectorBadgeCell("前视 · 点按放大", Modifier.weight(1f).fillMaxHeight()) {
                onSelectSide(EvsCameraViewMode.FRONT)
            }
            QuadSectorBadgeCell("后视 · 点按放大", Modifier.weight(1f).fillMaxHeight()) {
                onSelectSide(EvsCameraViewMode.REAR)
            }
        }
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            QuadSectorBadgeCell("左侧 · 点按放大", Modifier.weight(1f).fillMaxHeight()) {
                onSelectSide(EvsCameraViewMode.LEFT)
            }
            QuadSectorBadgeCell("右侧 · 点按放大", Modifier.weight(1f).fillMaxHeight()) {
                onSelectSide(EvsCameraViewMode.RIGHT)
            }
        }
    }
}

@Composable
private fun QuadSectorBadgeCell(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .border(0.6.dp, Color(0x28FFFFFF))
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x8814161B))
                .border(0.7.dp, Color(0x36FFFFFF), RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                text = label,
                color = Color(0xF2FFFFFF),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/**
 * 左侧 36% 2D 全车身俯视鸟瞰图顶层 25 款吉利星瑞珍珠白真车俯视图、视野光锥与四向快切热区：
 * - 点击车头、车尾、左车身、右车身任意处即刻切换右侧高清主视角；
 * - 四周同时配有高对比轻巧方位胶囊按钮（`前 / 后 / 左 / 右`），盲点零思考秒切。
 */
@Composable
private fun BevTopDownInteractiveOverlay(
    selectedMode: EvsCameraViewMode,
    steeringSignalProvider: () -> SteeringSignal,
    onSelectSector: (EvsCameraViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSelectSector(FisheyeUndistortShader.hitTestBevSector(nx, ny))
                }
            },
    ) {
        // 1) 当前选中视角的柔和扇形视野高亮光锥
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val highlightColor = Color(0xFF30D158)
            val sweepStart = when (selectedMode) {
                EvsCameraViewMode.BEV_FRONT -> 225f
                EvsCameraViewMode.BEV_RIGHT -> 315f
                EvsCameraViewMode.BEV_REAR -> 45f
                EvsCameraViewMode.BEV_LEFT -> 135f
                else -> 225f
            }
            val arcRadius = maxOf(w, h) * 0.48f
            drawArc(
                brush = Brush.radialGradient(
                    colors = listOf(
                        highlightColor.copy(alpha = 0.25f),
                        highlightColor.copy(alpha = 0.03f),
                    ),
                    center = Offset(cx, cy),
                    radius = arcRadius,
                ),
                startAngle = sweepStart,
                sweepAngle = 90f,
                useCenter = true,
                topLeft = Offset(cx - arcRadius, cy - arcRadius),
                size = Size(arcRadius * 2f, arcRadius * 2f),
            )
        }

        // 1.5) 前视 / 后视模式下在俯视真车车头或车尾同步延伸阿克曼轨迹带
        if (selectedMode == EvsCameraViewMode.BEV_FRONT || selectedMode == EvsCameraViewMode.BEV_REAR) {
            BevTopDownTrajectoryGuideOverlay(
                isForward = selectedMode == EvsCameraViewMode.BEV_FRONT,
                signalProvider = steeringSignalProvider,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 2) 2025 款吉利星瑞珍珠白正射俯视真车图层（静态 GPU 纹理合成，0 视频帧拷贝）
        Image(
            painter = painterResource(id = R.drawable.img_xingrui_white_topdown),
            contentDescription = "25款吉利星瑞白色俯视图",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxHeight(0.51f),
        )

        // 四周快切方位徽标（点徽标或点地面均可立即切换）
        BevDirectionBadge(
            label = "前",
            selected = selectedMode == EvsCameraViewMode.BEV_FRONT,
            onClick = { onSelectSector(EvsCameraViewMode.BEV_FRONT) },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp),
        )
        BevDirectionBadge(
            label = "后",
            selected = selectedMode == EvsCameraViewMode.BEV_REAR,
            onClick = { onSelectSector(EvsCameraViewMode.BEV_REAR) },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
        )
        BevDirectionBadge(
            label = "左",
            selected = selectedMode == EvsCameraViewMode.BEV_LEFT,
            onClick = { onSelectSector(EvsCameraViewMode.BEV_LEFT) },
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 10.dp),
        )
        BevDirectionBadge(
            label = "右",
            selected = selectedMode == EvsCameraViewMode.BEV_RIGHT,
            onClick = { onSelectSector(EvsCameraViewMode.BEV_RIGHT) },
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 10.dp),
        )
    }
}

@Composable
private fun BevDirectionBadge(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) Color(0xE630D158) else Color(0xA61C1C1E)
    val borderCol = if (selected) Color(0xCCFFFFFF) else Color(0x40FFFFFF)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, borderCol, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun BevRightMainInteractiveOverlay(
    selectedMode: EvsCameraViewMode,
    undistort: Boolean,
    steeringSignalProvider: () -> SteeringSignal,
    onSwipeStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewTitle = when (selectedMode) {
        EvsCameraViewMode.BEV_FRONT -> "正前广角主视"
        EvsCameraViewMode.BEV_REAR -> "车尾倒车广角"
        EvsCameraViewMode.BEV_LEFT -> "左侧路沿盲区"
        EvsCameraViewMode.BEV_RIGHT -> "右侧路沿盲区"
        else -> selectedMode.label
    }
    val isSideMode = selectedMode == EvsCameraViewMode.BEV_LEFT || selectedMode == EvsCameraViewMode.BEV_RIGHT
    val isFrontOrRearMode = selectedMode == EvsCameraViewMode.BEV_FRONT || selectedMode == EvsCameraViewMode.BEV_REAR
    val liveSignal = steeringSignalProvider()
    val hasDynamicSteering = undistort && isFrontOrRearMode &&
        AckermannTrajectoryCalculator.validateSignal(
            signal = liveSignal,
            nowMs = System.currentTimeMillis(),
            maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
        ) == null
    val subTag = when {
        !undistort -> "原始广角"
        isSideMode -> "车身平行拉直"
        isFrontOrRearMode && hasDynamicSteering -> {
            val degInt = kotlin.math.round(abs(liveSignal.angleDeg)).toInt()
            when {
                degInt < 2 -> "随动引导 · 直行"
                liveSignal.angleDeg > 0f -> "随动引导 · 左 ${degInt}°"
                else -> "随动引导 · 右 ${degInt}°"
            }
        }
        selectedMode == EvsCameraViewMode.BEV_FRONT -> "前进距离引导线"
        selectedMode == EvsCameraViewMode.BEV_REAR -> "倒车距离引导线"
        else -> "抑眩去雾增透"
    }
    val isSideClearanceView = undistort && isSideMode
    val showTrajectoryGuide = undistort && isFrontOrRearMode

    Box(
        modifier = modifier
            .pointerInput(selectedMode) {
                var dragSum = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragSum = 0f },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        dragSum += dragAmount
                        if (dragSum <= -78f) {
                            dragSum = 0f
                            onSwipeStep(+1)
                        } else if (dragSum >= 78f) {
                            dragSum = 0f
                            onSwipeStep(-1)
                        }
                    },
                )
            },
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(14.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xA61C1C1E))
                .border(0.8.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                .padding(horizontal = 16.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF30D158)),
            )
            Text(
                text = "$viewTitle · $subTag",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }

        if (showTrajectoryGuide) {
            AvmMainTrajectoryGuideOverlay(
                isForward = selectedMode == EvsCameraViewMode.BEV_FRONT,
                signalProvider = steeringSignalProvider,
                modifier = Modifier.fillMaxSize(),
            )

            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(14.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x9E14161A))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("0.5m", color = Color(0xFFFF6961), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("1.0m", color = Color(0xFFFFB340), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text("2.0m", color = Color(0xFF32D74B), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (isSideClearanceView) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val guideY = size.height * 0.785f
                val padX = 32.dp.toPx()
                drawLine(
                    color = Color(0xBE30D158),
                    start = Offset(padX, guideY),
                    end = Offset((size.width - padX).coerceAtLeast(padX + 10f), guideY),
                    strokeWidth = 2.6.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(18.dp.toPx(), 13.dp.toPx()), 0f),
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 30.dp, bottom = 140.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xAD14161A))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "30cm 平行贴边线",
                    color = Color(0xF082F5A0),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(14.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x8C1C1C1E))
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(
                text = "点左侧车周或左右划切视角",
                color = Color(0xDDFFFFFF),
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

/**
 * 3) 挂 P 档驻车（熄火推门前窗口）5 秒自动消失的「本次行程油耗 ＋ 地库四向留证扫码」轻胶囊提醒。
 */
@Composable
fun XingruiParkSummaryToast(
    toast: ParkTripSummaryToast?,
    darkMode: Boolean,
    onOpenParkingPhotosQr: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }

        LaunchedEffect(toast?.createdAtMs) {
            if (toast != null) {
                delay(5_200L)
                onDismiss()
            }
        }

        Box(modifier = modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = toast != null,
                enter = fadeIn(tween(180)) + slideInVertically(initialOffsetY = { -it / 2 }, animationSpec = tween(200)),
                exit = fadeOut(tween(160)) + slideOutVertically(targetOffsetY = { -it / 2 }, animationSpec = tween(160)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp),
            ) {
                if (toast != null) {
                    LiquidGlassShell(
                        tokens = tokens,
                        isPopover = true,
                        cornerRadius = 40.dp,
                        modifier = Modifier.height(78.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(start = 24.dp, end = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(tokens.brandGreen),
                            )

                            val distanceStr = String.format(Locale.US, "%.1f km", toast.distanceKm)
                            val fuelStr = if (toast.litersPer100Km != null) {
                                String.format(
                                    Locale.US,
                                    "耗油约 %.1f L（%.1f L/100km）",
                                    toast.fuelUsedLiters,
                                    toast.litersPer100Km,
                                )
                            } else {
                                String.format(Locale.US, "用时 %d 分钟", toast.durationMinutes)
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "驻车小结 · 本次行驶 $distanceStr",
                                    color = tokens.inkPrimary,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = XingruiDesignTokens.TabularTextStyle,
                                    maxLines = 1,
                                )
                                Text(
                                    text = fuelStr,
                                    color = tokens.inkSecondary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Normal,
                                    style = XingruiDesignTokens.TabularTextStyle,
                                    maxLines = 1,
                                )
                            }

                            LiquidBentoTile(
                                active = true,
                                onClick = {
                                    onDismiss()
                                    onOpenParkingPhotosQr()
                                },
                                tokens = tokens,
                                cornerRadius = 26.dp,
                                modifier = Modifier.height(52.dp),
                            ) { fg, _ ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .padding(horizontal = 20.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "扫码存车位",
                                        color = fg,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
