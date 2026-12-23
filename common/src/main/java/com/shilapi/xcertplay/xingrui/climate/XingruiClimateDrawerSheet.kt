package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.LiquidHorizontalBrightnessBar
import com.shilapi.xcertplay.xingrui.LiquidSlidingSegmentTrack
import com.shilapi.xcertplay.xingrui.LiquidVerticalPillarSlider
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiSfAirflowIcon
import com.shilapi.xcertplay.xingrui.XingruiSfSeatHeatIcon
import com.shilapi.xcertplay.xingrui.XingruiSfSeatVentIcon
import com.shilapi.xcertplay.xingrui.XingruiTileTone
import com.shilapi.xcertplay.xingrui.XingruiTokens
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 1:1 复刻 Neon 定稿 `01_快捷车控_iOS液态玻璃定稿.png`：
 * - 纯白冰霜液态玻璃居中浮层，无顶栏标题、无「设置」键、**无右上角 `✕` 关闭圆钮**（点四周空白遮罩或停操 5 秒自动收起）；
 * - 左两柱（顶底 100% 齐平）：宽胖满圆头垂直纯白液面大滑柱（温度 16.0°–32.0° + 风量 0 关–7 档）；
 * - 右三层（左右边缘严丝合缝对齐）：
 *   1) 第 1 层：全宽满圆角「亮度」水平纯白液面大胶囊；
 *   2) 第 2 层：从左滑到右三段式「吹窗 → 吹面 → 吹脚」滑动大胶囊轨（移除车上已有实体键的 A/C 与前挡除雾）；
 *   3) 第 3 层：并排 2 颗超大满圆角胶囊「座椅通风」与「座椅加热」（一键按默认档位 + 联动默认空调温度开启，长按可循环微调档位）。
 */
@Composable
fun XingruiClimateDrawerSheet(
    visible: Boolean,
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = false,
    onOpenSettings: () -> Unit = onDismiss,
    onOpenDvrQr: (() -> Unit)? = null,
    autoDismissDelayMs: Long = AUTO_DISMISS_IDLE_MS,
    onLaunchCar360: () -> Unit = {},
    onTriggerSiri: () -> Unit = {},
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
            // 柔和半透明遮罩：点击面板外任意空白处立即自动收起
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(160)),
                exit = fadeOut(animationSpec = tween(140)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (darkMode) Color(0x72060910) else Color(0x4D142036))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(170)) + scaleIn(initialScale = 0.96f, animationSpec = tween(180)),
                exit = fadeOut(animationSpec = tween(140)) + scaleOut(targetScale = 0.96f, animationSpec = tween(140)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                LiquidGlassShell(
                    tokens = tokens,
                    isPopover = true,
                    cornerRadius = 46.dp,
                    modifier = Modifier
                        .width(1220.dp)
                        .height(584.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    val effectiveFan = if (state.hvacPowerOn) state.fanSpeed.coerceIn(0, 7) else 0
                    val airflowIndex = resolvePrimaryAirflowIndex(state.fanDirection)

                    Row(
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
                            .padding(38.dp),
                        horizontalArrangement = Arrangement.spacedBy(30.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // ==================== 左侧：2 根从顶到底满圆头垂直纯白液面大滑柱 ====================
                        Row(
                            modifier = Modifier
                                .width(344.dp)
                                .fillMaxHeight(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            val tempFraction = ((state.driverTempC - 16.0f) / 16.0f).coerceIn(0f, 1f)
                            LiquidVerticalPillarSlider(
                                fraction = tempFraction,
                                centerText = String.format(Locale.US, "%.1f°", state.driverTempC),
                                warmTopArrow = true,
                                fillLiquid = true,
                                previewLabelForFraction = { r ->
                                    val q = (((16.0f + r * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                    String.format(Locale.US, "%.1f°", q)
                                },
                                onStepUp = {
                                    actions.onSetDriverTemp((state.driverTempC + 0.5f).coerceAtMost(32.0f))
                                },
                                onStepDown = {
                                    actions.onSetDriverTemp((state.driverTempC - 0.5f).coerceAtLeast(16.0f))
                                },
                                onDragFraction = { r ->
                                    val q = (((16.0f + r * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                    actions.onSetDriverTemp(q)
                                },
                                tokens = tokens,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )

                            val fanFraction = (effectiveFan / 7f).coerceIn(0f, 1f)
                            LiquidVerticalPillarSlider(
                                fraction = fanFraction,
                                centerText = if (effectiveFan == 0) "已关" else "${effectiveFan}档",
                                warmTopArrow = false,
                                fillLiquid = true,
                                offAtZero = true,
                                previewLabelForFraction = { r ->
                                    val lvl = (r * 7f).roundToInt().coerceIn(0, 7)
                                    if (lvl == 0) "已关" else "${lvl}档"
                                },
                                onStepUp = {
                                    actions.onSetFanSpeed((effectiveFan + 1).coerceAtMost(7))
                                },
                                onStepDown = {
                                    actions.onSetFanSpeed((effectiveFan - 1).coerceAtLeast(0))
                                },
                                onDragFraction = { r ->
                                    val lvl = (r * 7f).roundToInt().coerceIn(0, 7)
                                    actions.onSetFanSpeed(lvl)
                                },
                                tokens = tokens,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }

                        // ==================== 右侧：与左双柱顶底齐平、左右严丝合缝对齐的 3 层控件 ====================
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            // 第 1 层：全宽「亮度」水平纯白液面大胶囊（无右侧 ✕ 按钮，100% 右对齐！）
                            LiquidHorizontalBrightnessBar(
                                percent = state.screenBrightnessPercent,
                                onPercentChange = { pct -> actions.onSetScreenBrightnessPercent(pct) },
                                tokens = tokens,
                                height = 104.dp,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // 第 2 层：从左滑到右三段式吹风模式胶囊轨（吹窗 → 吹面 → 吹脚）
                            LiquidSlidingSegmentTrack(
                                count = 3,
                                selectedIndex = airflowIndex,
                                onSelected = { idx ->
                                    val target = when (idx) {
                                        0 -> XingruiVehicleActuator.FanDirection.WINDSHIELD
                                        1 -> XingruiVehicleActuator.FanDirection.FACE
                                        else -> XingruiVehicleActuator.FanDirection.FOOT
                                    }
                                    actions.onSetFanDirection(target)
                                },
                                tokens = tokens,
                                trackHeight = 172.dp,
                                trackPadding = 10.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) { idx, isSelected ->
                                val label = when (idx) {
                                    0 -> "吹窗"
                                    1 -> "吹面"
                                    else -> "吹脚"
                                }
                                val iconTint = if (isSelected) {
                                    XingruiDesignTokens.AccentCoolBlue
                                } else {
                                    tokens.inkSecondary
                                }
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    XingruiSfAirflowIcon(
                                        modeIndex = idx,
                                        tint = iconTint,
                                        size = 48.dp,
                                    )
                                    Text(
                                        text = label,
                                        color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                                        fontSize = 26.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }

                            // 第 3 层：并排 2 颗超大满圆角预设联动胶囊（座椅通风 + 座椅加热）
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(24.dp),
                            ) {
                                val ventActive = state.driverSeatVentLevel > 0
                                val ventSubtitle = buildSeatPresetSubtitle(
                                    activeLevel = state.driverSeatVentLevel,
                                    defaultLevel = state.defaultSeatVentLevel,
                                    linkedTempC = state.defaultSeatVentTempC,
                                    linkTemp = state.seatPresetLinkTempEnabled,
                                )
                                SeatComfortPresetCapsule(
                                    title = "座椅通风",
                                    subtitle = ventSubtitle,
                                    active = ventActive,
                                    activeTone = XingruiTileTone.PRIMARY_BLUE,
                                    onClick = { actions.onQuickToggleSeatVentPreset() },
                                    onLongClick = {
                                        val next = (state.driverSeatVentLevel + 1) % 4
                                        actions.onSetDriverSeatVent(next)
                                    },
                                    tokens = tokens,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) {
                                    XingruiSfSeatVentIcon(
                                        tint = XingruiDesignTokens.AccentIceBlue,
                                        size = 52.dp,
                                    )
                                }

                                val heatActive = state.driverSeatHeatLevel > 0
                                val heatSubtitle = buildSeatPresetSubtitle(
                                    activeLevel = state.driverSeatHeatLevel,
                                    defaultLevel = state.defaultSeatHeatLevel,
                                    linkedTempC = state.defaultSeatHeatTempC,
                                    linkTemp = state.seatPresetLinkTempEnabled,
                                )
                                SeatComfortPresetCapsule(
                                    title = "座椅加热",
                                    subtitle = heatSubtitle,
                                    active = heatActive,
                                    activeTone = XingruiTileTone.WARM_ORANGE,
                                    onClick = { actions.onQuickToggleSeatHeatPreset() },
                                    onLongClick = {
                                        val next = (state.driverSeatHeatLevel + 1) % 4
                                        actions.onSetDriverSeatHeat(next)
                                    },
                                    tokens = tokens,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) {
                                    XingruiSfSeatHeatIcon(
                                        tint = XingruiDesignTokens.AccentWarmOrange,
                                        size = 52.dp,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SeatComfortPresetCapsule(
    title: String,
    subtitle: String,
    active: Boolean,
    activeTone: XingruiTileTone,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    icon: @Composable () -> Unit,
) {
    val corner = if (compact) 54.dp else 92.dp
    LiquidBentoTile(
        active = active,
        activeTone = activeTone,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = corner,
        modifier = modifier,
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                .padding(horizontal = if (compact) 14.dp else 34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 22.dp),
        ) {
            icon()
            Column(
                verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp),
            ) {
                Text(
                    text = title,
                    color = fg,
                    fontSize = if (compact) 22.sp else 31.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = subtitle,
                    color = sub,
                    fontSize = if (compact) 15.5.sp else 21.sp,
                    fontWeight = FontWeight.Normal,
                    style = XingruiDesignTokens.TabularTextStyle,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

internal fun resolvePrimaryAirflowIndex(direction: XingruiVehicleActuator.FanDirection): Int = when {
    (direction.e02Code and 4) != 0 -> 0 // 吹窗
    (direction.e02Code and 1) != 0 -> 1 // 吹面
    (direction.e02Code and 2) != 0 -> 2 // 吹脚
    else -> 1
}

internal fun buildSeatPresetSubtitle(
    activeLevel: Int,
    defaultLevel: Int,
    linkedTempC: Float,
    linkTemp: Boolean,
): String {
    val tempSuffix = if (linkTemp) {
        String.format(Locale.US, " · %.1f°", linkedTempC)
    } else {
        ""
    }
    return if (activeLevel > 0) {
        "${activeLevel} 档$tempSuffix"
    } else {
        "默认 ${defaultLevel} 档$tempSuffix"
    }
}

private const val AUTO_DISMISS_IDLE_MS = 5_000L
