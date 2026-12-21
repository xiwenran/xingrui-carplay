package com.shilapi.xcertplay.xingrui.climate

import androidx.annotation.DrawableRes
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.LiquidHorizontalBrightnessBar
import com.shilapi.xcertplay.xingrui.LiquidVerticalPillarSlider
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiGeelyShieldLogo
import com.shilapi.xcertplay.xingrui.XingruiSegmentedBar
import com.shilapi.xcertplay.xingrui.XingruiTokens
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * L2 紧凑悬浮快捷空调浮卡（616dp × 506dp，高对比度液态玻璃浮层 + 暗角遮罩清晰分层）：
 * - 温度纯槽（红上蓝下）与风量圆角白胶囊双滑柱；
 * - 右侧全矢量图标 Bento 矩阵（吹窗/吹面/吹脚多选、通风/除雾、内循环/A/C、完整双区座舱直达）；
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
            // 清晰暗角背景遮罩，彻底解决浅色弹窗与底层卡片糊成一片的问题
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(160)),
                exit = fadeOut(animationSpec = tween(140)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (darkMode) Color(0x52050814) else Color(0x44121E36))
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
                        start = XingruiDesignTokens.StageStartDp,
                        top = if (anchorAtTop) XingruiDesignTokens.EdgePadDp else 0.dp,
                        bottom = if (anchorAtTop) 0.dp else XingruiDesignTokens.EdgePadDp,
                    ),
            ) {
                LiquidGlassShell(
                    tokens = tokens,
                    isPopover = true,
                    modifier = Modifier
                        .width(616.dp)
                        .height(506.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial)
                                        markInteraction()
                                    }
                                }
                            }
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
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

                        // 2) 水平圆角白胶囊亮度条 + 自动亮度磁贴
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                cornerRadius = 16.dp,
                                modifier = Modifier
                                    .height(52.dp)
                                    .width(126.dp),
                            ) { fg, _ ->
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "自动亮度",
                                        color = fg,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // 3) 主体三列（温度纯槽 + 风量胶囊 + 右侧全矢量 Bento 矩阵）
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val tempFraction = (0.14f + ((state.driverTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                            LiquidVerticalPillarSlider(
                                fraction = tempFraction,
                                centerText = String.format(Locale.US, "%.1f°", state.driverTempC),
                                showTicks = false,
                                warmTopArrow = true,
                                fillLiquid = false,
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
                                    .width(104.dp)
                                    .fillMaxHeight(),
                            )

                            val fanFraction = (0.44f + ((state.fanSpeed - 1) / 8f) * 0.54f).coerceIn(0.44f, 0.98f)
                            LiquidVerticalPillarSlider(
                                fraction = fanFraction,
                                centerText = "${state.fanSpeed} 档",
                                subIconRes = R.drawable.ic_xr_fan,
                                showTicks = false,
                                warmTopArrow = false,
                                fillLiquid = true,
                                onStepUp = { actions.onSetFanSpeed((state.fanSpeed + 1).coerceAtMost(9)) },
                                onStepDown = { actions.onSetFanSpeed((state.fanSpeed - 1).coerceAtLeast(1)) },
                                onDragFraction = { ratio ->
                                    val lv = (1 + (ratio * 8f).roundToInt()).coerceIn(1, 9)
                                    actions.onSetFanSpeed(lv)
                                },
                                tokens = tokens,
                                compactText = true,
                                modifier = Modifier
                                    .width(92.dp)
                                    .fillMaxHeight(),
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                // 第一行：吹窗 / 吹面 / 吹脚
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1.08f),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    VentSquareTile(
                                        iconRes = R.drawable.ic_xr_vent_windshield,
                                        label = "吹窗",
                                        active = state.hasWindshieldVent(),
                                        onClick = { actions.onToggleFanDirectionBit(4) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    VentSquareTile(
                                        iconRes = R.drawable.ic_xr_vent_face,
                                        label = "吹面",
                                        active = state.hasFaceVent(),
                                        onClick = { actions.onToggleFanDirectionBit(1) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    VentSquareTile(
                                        iconRes = R.drawable.ic_xr_vent_foot,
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
                                        .weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val ventLv = state.driverSeatVentLevel
                                    PopoverPairTile(
                                        iconRes = R.drawable.ic_xr_seat_vent,
                                        title = "通风",
                                        stateText = if (ventLv > 0) "$ventLv 档" else "关",
                                        active = ventLv > 0,
                                        onClick = { actions.onSetDriverSeatVent((ventLv + 1) % 4) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val defogOn = state.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                                    PopoverPairTile(
                                        iconRes = R.drawable.ic_xr_defog_front,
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
                                        .weight(1f),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val innerOn = state.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                                    PopoverPairTile(
                                        iconRes = R.drawable.ic_xr_recirc,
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
                                        iconRes = R.drawable.ic_xr_snowflake,
                                        title = "A/C",
                                        stateText = if (state.acEnabled) "开" else "关",
                                        active = state.acEnabled,
                                        onClick = { actions.onToggleAc(!state.acEnabled) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                }

                                // 第四行：完整双区座舱与车窗
                                LiquidBentoTile(
                                    active = false,
                                    onClick = {
                                        onDismiss()
                                        onOpenFullCabin()
                                    },
                                    tokens = tokens,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(0.95f),
                                ) { fg, sub ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                                        ) {
                                            XingruiGeelyShieldLogo(size = 21.dp, tint = fg)
                                            Text(
                                                text = "完整双区座舱与车窗",
                                                color = fg,
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        LvIcon(icon = R.drawable.ic_xr_chevron_right, tint = sub, size = 18.dp)
                                    }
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
    @DrawableRes iconRes: Int,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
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
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 22.dp)
            Text(text = label, color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun PopoverPairTile(
    @DrawableRes iconRes: Int,
    title: String,
    stateText: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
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
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                LvIcon(icon = iconRes, tint = fg, size = 18.dp)
                Text(
                    text = title,
                    color = fg,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                text = stateText,
                color = sub,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

private const val AUTO_DISMISS_IDLE_MS = 4_000L
