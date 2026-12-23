package com.shilapi.xcertplay.xingrui.vision

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
 *    - 彻底移除旧版白条顶栏与「右转向实时补盲 ▶ 0 km/h」工程文字；
 *    - 避开左侧 CarPlay Dock 栏安全区，采用无边框大圆角（28dp）GPU 鱼眼拉直画面；
 *    - 左上角仅叠一枚半透明磨砂微胶囊（转向绿标 + `左盲区 / 右盲区`），右上角轻巧展开与收起圆钮，支持左右轻划收起。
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
        // 左侧严格避开 CarPlay 原生 Dock 栏（约 116dp）留出呼吸间距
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

                // 左上角：极简 iOS 27 烟熏磨砂状态微胶囊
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

                // 右上角：轻巧半透明四路展开与收起圆钮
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
                            text = "四路",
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
 * 2) CarPlay 同屏快捷唤出的自研 iOS 27 液态玻璃 360 实时环视浮层：
 *    - 点击快捷车控「360」或盲区画中画即可直接在 CarPlay 同屏弹出，无需跳出 CarPlay；
 *    - 支持秒切 `四路同屏 / 前视 / 后视 / 左盲区 / 右盲区`、`[鱼眼矫正 | 原始广角]` 以及一键 `[原厂 3D]` 零冲突切换；
 *    - 挂 R 档时自动关闭并让路给原厂倒车影像。
 */
@Composable
fun XingruiLiveAvmModal(
    visible: Boolean,
    darkMode: Boolean,
    isAvnOffPaused: Boolean,
    isStrSleeping: Boolean,
    oemAvmConflictActive: Boolean,
    mayAttachEvsStream: Boolean,
    onSwitchToOem360: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var selectedMode by remember { mutableStateOf(EvsCameraViewMode.QUAD_ALL) }
        var undistort by remember { mutableStateOf(SharedBdstarEvsPipeline.fisheyeUndistortEnabled) }
        var interactionNonce by remember { mutableLongStateOf(0L) }

        val modes = remember {
            listOf(
                EvsCameraViewMode.QUAD_ALL to "四路同屏",
                EvsCameraViewMode.FRONT to "前视",
                EvsCameraViewMode.REAR to "后视",
                EvsCameraViewMode.LEFT to "左盲区",
                EvsCameraViewMode.RIGHT to "右盲区",
            )
        }
        val selectedIdx = modes.indexOfFirst { it.first == selectedMode }.coerceAtLeast(0)

        // 挂 R 档或原厂 360 激活时自动让路关闭
        LaunchedEffect(visible, oemAvmConflictActive) {
            if (visible && oemAvmConflictActive) {
                onDismiss()
            }
        }

        // 无操作 25 秒自动收起防长期遮挡
        LaunchedEffect(visible, interactionNonce) {
            if (visible) {
                delay(25_000L)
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
                        .width(1260.dp)
                        .height(736.dp)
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
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // 顶栏：5 视角滑动胶囊轨 + [鱼眼矫正] + [原厂 3D]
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
                                modifier = Modifier.width(660.dp),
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
                                            text = if (undistort) "鱼眼矫正" else "原始广角",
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

                        // 视频主画面（零拷贝复用单消费者 SharedBdstarEvsPipeline）
                        BdstarEvsComposeView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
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
                    }
                }
            }
        }
    }
}

/**
 * 3) 挂 P 档驻车（熄火推门前窗口）5 秒自动消失的「本次行程油耗 ＋ 地库四向留证扫码」轻胶囊提醒：
 *    - 基于实测 0x2140A569 (1% 精确油量) 与 NightOwlTripEngine 单次行驶 >= 2 km 触发；
 *    - 右侧带 `[扫码存车位]` 胶囊，一键打开包含刚抓拍的 P 档四向周边留证照的手机快传二维码。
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
