package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.LiquidBentoTile
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.LiquidHorizontalBrightnessBar
import com.shilapi.xcertplay.xingrui.LiquidVerticalPillarSlider
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiSfAvm360Icon
import com.shilapi.xcertplay.xingrui.XingruiSfClusterFlyIcon
import com.shilapi.xcertplay.xingrui.XingruiSfSeatHeatIcon
import com.shilapi.xcertplay.xingrui.XingruiSfSeatVentIcon
import com.shilapi.xcertplay.xingrui.XingruiTileTone
import com.shilapi.xcertplay.xingrui.XingruiTokens
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * iOS 27 原生中性透景 Liquid Glass 一屏 Bento 快捷车控中心（方案 A · 零翻页 · 停手 4 秒自动收起）：
 * - 零顶栏标题、无 `✕` 关闭按钮，点四周空白或停手 4 秒平滑淡出，绝不常驻遮挡导航或 App 列表；
 * - 实时跟随 CarPlay 日夜深浅色自动切换中性暖白磨砂与深炭黑烟熏毛玻璃；
 * - 左双竖柱（温度 + 风量）与右侧三层严丝合缝顶底齐平：
 *   1) 第 1 层：左半宽屏幕亮度滑条 ＋ 右半并排「飞屏」（一键飞屏/收回前方 10.2" 仪表）与「360」（同屏唤出自研四路/单路环视）；
 *   2) 第 2 层：「吹窗 ↔ 吹面 ↔ 吹脚」区间连滑＋点按多开胶囊轨（支持窗+面、全开等 1..7 全组合）；
 *   3) 第 3 层：并排「座椅通风」与「座椅加热」一键默认档位＋联动温度大圆角胶囊。
 */
@Composable
fun XingruiClimateDrawerSheet(
    visible: Boolean,
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = false,
    clusterFlyActive: Boolean = false,
    onToggleClusterFly: () -> Unit = {},
    onOpenLive360Modal: (() -> Unit)? = null,
    onEmergencyLockDvr: (() -> Unit)? = null,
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
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(150)),
                exit = fadeOut(animationSpec = tween(130)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (darkMode) Color(0x96060608) else Color(0x58141418))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(160)) + scaleIn(initialScale = 0.96f, animationSpec = tween(170)),
                exit = fadeOut(animationSpec = tween(130)) + scaleOut(targetScale = 0.96f, animationSpec = tween(130)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                LiquidGlassShell(
                    tokens = tokens,
                    isPopover = true,
                    cornerRadius = 44.dp,
                    modifier = Modifier
                        .width(1240.dp)
                        .heightIn(max = 584.dp)
                        .fillMaxHeight(0.86f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    val effectiveFan = if (state.hvacPowerOn) state.fanSpeed.coerceIn(0, 7) else 0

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
                            .padding(36.dp),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // ==================== 左侧：2 根满圆头垂直纯白液面大滑柱 ====================
                        Row(
                            modifier = Modifier
                                .width(340.dp)
                                .fillMaxHeight(),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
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

                        // ==================== 右侧：方案 A 一屏 Bento 三层严丝合缝网格 ====================
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(24.dp),
                        ) {
                            // 第 1 层：屏幕亮度滑条 + [飞屏] + [四向快看（应急弹窗）] + [原车360]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(104.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LiquidHorizontalBrightnessBar(
                                    percent = state.screenBrightnessPercent,
                                    onPercentChange = { pct -> actions.onSetScreenBrightnessPercent(pct) },
                                    tokens = tokens,
                                    height = 104.dp,
                                    modifier = Modifier.weight(if (onOpenLive360Modal != null) 1.16f else 1.36f),
                                )

                                QuickTopBentoActionPill(
                                    label = if (clusterFlyActive) "收飞屏" else "飞屏",
                                    active = clusterFlyActive,
                                    tokens = tokens,
                                    onClick = onToggleClusterFly,
                                    modifier = Modifier
                                        .weight(0.50f)
                                        .fillMaxHeight(),
                                ) { iconTint ->
                                    XingruiSfClusterFlyIcon(tint = iconTint, size = 30.dp)
                                }

                                if (onOpenLive360Modal != null) {
                                    QuickTopBentoActionPill(
                                        label = "四向",
                                        active = false,
                                        tokens = tokens,
                                        onClick = {
                                            onDismiss()
                                            onOpenLive360Modal()
                                        },
                                        modifier = Modifier
                                            .weight(0.48f)
                                            .fillMaxHeight(),
                                    ) { iconTint ->
                                        XingruiSfAvm360Icon(tint = iconTint, size = 28.dp)
                                    }
                                }

                                QuickTopBentoActionPill(
                                    label = "360",
                                    active = false,
                                    tokens = tokens,
                                    onClick = {
                                        onDismiss()
                                        onLaunchCar360()
                                    },
                                    modifier = Modifier
                                        .weight(0.48f)
                                        .fillMaxHeight(),
                                ) { iconTint ->
                                    XingruiSfAvm360Icon(tint = iconTint, size = 30.dp)
                                }
                            }

                            // 第 2 层：吹窗 ↔ 吹面 ↔ 吹脚 区间连滑＋点按多开胶囊轨
                            LiquidAirflowMultiSelectTrack(
                                direction = state.fanDirection,
                                onDirectionChange = { target -> actions.onSetFanDirection(target) },
                                tokens = tokens,
                                trackHeight = 172.dp,
                                trackPadding = 10.dp,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // 第 3 层：并排 2 颗超大满圆角预设联动胶囊（座椅通风 + 座椅加热）
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(22.dp),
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
                                        size = 50.dp,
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
                                        size = 50.dp,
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

@Composable
private fun QuickTopBentoActionPill(
    label: String,
    active: Boolean,
    tokens: XingruiTokens,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable (tint: Color) -> Unit,
) {
    LiquidBentoTile(
        active = active,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 52.dp,
        modifier = modifier,
    ) { fg, _ ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            icon(if (active) XingruiDesignTokens.AccentCoolBlue else fg)
            Text(
                text = label,
                color = fg,
                fontSize = 24.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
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
                .padding(horizontal = if (compact) 14.dp else 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 20.dp),
        ) {
            icon()
            Column(
                verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp),
            ) {
                Text(
                    text = title,
                    color = fg,
                    fontSize = if (compact) 22.sp else 30.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = subtitle,
                    color = sub,
                    fontSize = if (compact) 15.5.sp else 20.sp,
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
    (direction.e02Code and 4) != 0 -> 0
    (direction.e02Code and 1) != 0 -> 1
    (direction.e02Code and 2) != 0 -> 2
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

const val AUTO_DISMISS_IDLE_MS = 4_000L
