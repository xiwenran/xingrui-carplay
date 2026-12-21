package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidHorizontalBrightnessBar
import com.shilapi.xcertplay.xingrui.LiquidVerticalPillarSlider
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiGeelyShieldLogo
import com.shilapi.xcertplay.xingrui.XingruiSegmentedBar
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * L2 紧凑悬浮快捷空调浮卡（696dp × 596dp，WWDC26 同心圆角 28dp -> 22dp/20dp）：
 * - 消除旧版通天长条与突兀孤立大圆圈；
 * - 温度（15.5–28.5°C）与风量（1–9 档）双液面刻度反色连续滑柱；
 * - 右区 20dp 同心圆角 Bento 矩阵（吹窗/吹面/吹脚多选叠加、通风/除雾、内循环/A/C、完整双区座舱直达）；
 * - 停止操作 4 秒平滑自动收起。
 */
@Composable
fun XingruiClimateDrawerSheet(
    visible: Boolean,
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
    anchorAtTop: Boolean = false,
    onOpenFullCabin: () -> Unit = onDismiss,
    autoDismissDelayMs: Long = AUTO_DISMISS_IDLE_MS,
    pairedPhonesHeader: (@Composable () -> Unit)? = null,
    footerBar: (@Composable () -> Unit)? = null,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var interactionVersion by remember { mutableLongStateOf(0L) }
        val markInteraction = remember { { interactionVersion += 1L } }

        LaunchedEffect(visible, interactionVersion, autoDismissDelayMs) {
            if (visible && autoDismissDelayMs > 0L) {
                delay(autoDismissDelayMs)
                onDismiss()
            }
        }

        Box(modifier = modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(160)),
                exit = fadeOut(animationSpec = tween(140)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x28000000))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(170)) + scaleIn(initialScale = 0.97f, animationSpec = tween(180)),
                exit = fadeOut(animationSpec = tween(140)) + scaleOut(targetScale = 0.97f, animationSpec = tween(140)),
                modifier = Modifier
                    .align(if (anchorAtTop) Alignment.TopStart else Alignment.BottomStart)
                    .padding(
                        start = 148.dp,
                        top = if (anchorAtTop) 18.dp else 0.dp,
                        bottom = if (anchorAtTop) 0.dp else 18.dp,
                    ),
            ) {
                val shellShape = RoundedCornerShape(XingruiDesignTokens.RadiusShell)
                Column(
                    modifier = Modifier
                        .width(696.dp)
                        .height(596.dp)
                        .shadow(22.dp, shellShape, ambientColor = Color(0x33000000), spotColor = Color(0x3A000000))
                        .clip(shellShape)
                        .background(tokens.popoverBg)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    markInteraction()
                                }
                            }
                        }
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // 1) 顶部四档驾驶模式切换条
                    val modes = XingruiVehicleActuator.DriveMode.entries
                    val modeIdx = modes.indexOf(state.driveMode).coerceAtLeast(0)
                    XingruiSegmentedBar(
                        options = modes.map { it.label },
                        selectedIndex = modeIdx,
                        onSelected = { idx -> actions.onSelectDriveMode(modes[idx]) },
                        tokens = tokens,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // 2) 水平双层物理反色连续亮度条 + 自动亮度磁贴
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiquidHorizontalBrightnessBar(
                            percent = state.screenBrightnessPercent,
                            onPercentChange = { pct -> actions.onSetScreenBrightnessPercent(pct) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )

                        LiquidBentoTile(
                            active = state.autoBrightnessEnabled,
                            onClick = { actions.onToggleAutoBrightness(!state.autoBrightnessEnabled) },
                            tokens = tokens,
                            cornerRadius = 18.dp,
                            modifier = Modifier
                                .height(58.dp)
                                .width(138.dp),
                        ) { fg, _ ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = "自动亮度",
                                    color = fg,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    // 3) 紧凑主体三列（368dp 高：温度刻度液面柱 + 风量液面柱 + 右侧 20dp 同心圆角 Bento 矩阵）
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val tempFraction = (0.14f + ((state.driverTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                        LiquidVerticalPillarSlider(
                            fraction = tempFraction,
                            centerText = String.format(Locale.US, "%.1f°", state.driverTempC),
                            subIconText = null,
                            showTicks = true,
                            warmTopArrow = true,
                            onStepUp = { actions.onSetDriverTemp((state.driverTempC + 0.5f).coerceAtMost(28.5f)) },
                            onStepDown = { actions.onSetDriverTemp((state.driverTempC - 0.5f).coerceAtLeast(15.5f)) },
                            onDragFraction = { ratio ->
                                val raw = 15.5f + ratio * 13.0f
                                val quantized = ((raw * 2f).roundToInt() / 2f).coerceIn(15.5f, 28.5f)
                                actions.onSetDriverTemp(quantized)
                            },
                            tokens = tokens,
                            compactText = true,
                            modifier = Modifier
                                .width(136.dp)
                                .fillMaxHeight(),
                        )

                        val fanFraction = (0.14f + ((state.fanSpeed - 1) / 8f) * 0.82f).coerceIn(0.14f, 0.96f)
                        LiquidVerticalPillarSlider(
                            fraction = fanFraction,
                            centerText = "${state.fanSpeed} 档",
                            subIconText = "❋",
                            showTicks = false,
                            warmTopArrow = false,
                            onStepUp = { actions.onSetFanSpeed((state.fanSpeed + 1).coerceAtMost(9)) },
                            onStepDown = { actions.onSetFanSpeed((state.fanSpeed - 1).coerceAtLeast(1)) },
                            onDragFraction = { ratio ->
                                val lv = (1 + (ratio * 8f).roundToInt()).coerceIn(1, 9)
                                actions.onSetFanSpeed(lv)
                            },
                            tokens = tokens,
                            compactText = true,
                            modifier = Modifier
                                .width(126.dp)
                                .fillMaxHeight(),
                        )

                        // 右侧 20dp 同心圆角 Bento 矩阵（零大肥圆圈！）
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            // 第一行：吹窗 / 吹面 / 吹脚 多选叠加
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(92.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                VentSquareTile(
                                    glyph = "⇪",
                                    label = "吹窗",
                                    active = state.hasWindshieldVent(),
                                    onClick = { actions.onToggleFanDirectionBit(4) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                                VentSquareTile(
                                    glyph = "⇉",
                                    label = "吹面",
                                    active = state.hasFaceVent(),
                                    onClick = { actions.onToggleFanDirectionBit(1) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                                VentSquareTile(
                                    glyph = "⇘",
                                    label = "吹脚",
                                    active = state.hasFootVent(),
                                    onClick = { actions.onToggleFanDirectionBit(2) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // 第二行：通风 / 除雾
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val ventLv = state.driverSeatVentLevel
                                PopoverPairTile(
                                    title = "通风",
                                    stateText = if (ventLv > 0) "$ventLv 档" else "关",
                                    active = ventLv > 0,
                                    onClick = { actions.onSetDriverSeatVent((ventLv + 1) % 4) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                                val defogOn = state.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                                PopoverPairTile(
                                    title = "除雾",
                                    stateText = if (defogOn) "开" else "关",
                                    active = defogOn,
                                    onClick = { actions.onToggleFrontDefog() },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // 第三行：内循环 / A/C
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val innerOn = state.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                                PopoverPairTile(
                                    title = "内循环",
                                    stateText = if (innerOn) "开" else "关",
                                    active = innerOn,
                                    onClick = {
                                        val next = if (innerOn) {
                                            XingruiVehicleActuator.RecirculationMode.OUTER
                                        } else {
                                            XingruiVehicleActuator.RecirculationMode.INNER
                                        }
                                        actions.onSetRecirculation(next)
                                    },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                                PopoverPairTile(
                                    title = "A/C",
                                    stateText = if (state.acEnabled) "开" else "关",
                                    active = state.acEnabled,
                                    onClick = { actions.onToggleAc(!state.acEnabled) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // 第四行：完整双区座舱与车窗 ›
                            LiquidBentoTile(
                                active = false,
                                onClick = {
                                    onDismiss()
                                    onOpenFullCabin()
                                },
                                tokens = tokens,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            ) { fg, sub ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 18.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        XingruiGeelyShieldLogo(size = 24.dp, tint = fg)
                                        Text(
                                            text = "完整双区座舱与车窗",
                                            color = fg,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(text = "›", color = sub, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VentSquareTile(
    glyph: String,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: com.shilapi.xcertplay.xingrui.XingruiTokens,
    modifier: Modifier = Modifier,
) {
    LiquidBentoTile(
        active = active,
        onClick = onClick,
        tokens = tokens,
        modifier = modifier.fillMaxHeight(),
    ) { fg, _ ->
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(text = glyph, color = fg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(text = label, color = fg, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun PopoverPairTile(
    title: String,
    stateText: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: com.shilapi.xcertplay.xingrui.XingruiTokens,
    modifier: Modifier = Modifier,
) {
    LiquidBentoTile(
        active = active,
        onClick = onClick,
        tokens = tokens,
        modifier = modifier.fillMaxHeight(),
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                color = fg,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(
                text = stateText,
                color = sub,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

private const val AUTO_DISMISS_IDLE_MS = 4_000L
