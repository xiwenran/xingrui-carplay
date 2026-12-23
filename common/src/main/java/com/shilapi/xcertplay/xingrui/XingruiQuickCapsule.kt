package com.shilapi.xcertplay.xingrui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.SeatComfortPresetCapsule
import com.shilapi.xcertplay.xingrui.climate.buildSeatPresetSubtitle
import com.shilapi.xcertplay.xingrui.climate.resolvePrimaryAirflowIndex
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

private val QUICK_SOUND_PRESETS = listOf(
    BoomPreset.FLAT_BYPASS to "原声",
    BoomPreset.MOVIE to "影院",
    BoomPreset.POP to "流行",
    BoomPreset.VOCAL_CLARITY to "人声",
)

/**
 * 1:1 复刻 Neon 定稿 `02_CarPlay分屏_滑动调温与车况定稿.png`：
 * - 分屏态右侧两张纯净冰霜白液态玻璃卡（446dp 宽 + 14dp 边距 = 613.3px <= 624px safeArea，0 像素遮挡 CarPlay 地图）；
 * - 上卡（空调）：整条左右滑动调温胶囊 + 整条左右滑动风量胶囊 + 从左滑到右三段式「吹窗 | 吹面 | 吹脚」胶囊轨（右上角保留「车控」与「全屏」）；
 * - 下卡（座舱）：零仪表重复项（彻底移除胎压/油量/水温大卡与假续航、移除多余小齿轮），上方并排「座椅通风 + 座椅加热」预设联动胶囊，下方四段滑动音效快捷轨 `[ 原声 | 影院 | 流行 | 人声 ]`。
 */
@Composable
fun XingruiQuickCapsuleOverlay(
    darkMode: Boolean = false,
    splitCardsVisible: Boolean = true,
    onToggleSplitMapFullscreen: () -> Unit = {},
    climateState: ClimateCockpitState = ClimateCockpitState(),
    climateActions: ClimateDrawerActions = ClimateDrawerActions(),
    cockpitSnapshot: CockpitUiSnapshot = CockpitUiSnapshot(),
    onOpenFullCabin: () -> Unit = {},
    onOpenWidgetsPage: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onToggleAppearance: () -> Unit = {},
    onReturnCarHome: () -> Unit = {},
    onLaunchCar360: () -> Unit = {},
    onRequestRestoreExit: () -> Unit = {},
    modifier: Modifier = Modifier,
    summaryText: String? = null,
    onOpenClimateDrawer: (() -> Unit)? = null,
    onTriggerSiri: () -> Unit = {},
    onSelectQuickBoomPreset: ((BoomPreset) -> Unit)? = null,
    realtime360Slot: (@Composable () -> Unit)? = null,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }

        Box(modifier = modifier.fillMaxSize()) {
            // 1) 全屏导航态：顶部 0 遮挡，仅最右侧边缘垂直居中留一枚半透明细小拉手
            if (!splitCardsVisible) {
                var handleIdle by remember { mutableStateOf(false) }
                LaunchedEffect(splitCardsVisible) {
                    handleIdle = false
                    delay(3_200L)
                    handleIdle = true
                }
                val handleAlpha by animateFloatAsState(
                    targetValue = if (handleIdle) 0.28f else 0.85f,
                    animationSpec = tween(durationMillis = 360),
                    label = "edge-handle-alpha",
                )
                val edgeShape = RoundedCornerShape(
                    topStart = 18.dp,
                    bottomStart = 18.dp,
                    topEnd = 4.dp,
                    bottomEnd = 4.dp,
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .alpha(handleAlpha)
                        .width(30.dp)
                        .height(92.dp)
                        .clip(edgeShape)
                        .background(tokens.popoverBg)
                        .clickable { onToggleSplitMapFullscreen() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(34.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(tokens.inkPrimary.copy(alpha = 0.62f)),
                    )
                }
            }

            // 2) 分屏态右侧两张纯净冰霜白液态玻璃卡
            if (splitCardsVisible) {
                val effectiveFan = if (climateState.hvacPowerOn) climateState.fanSpeed.coerceIn(0, 7) else 0
                val airflowIndex = resolvePrimaryAirflowIndex(climateState.fanDirection)

                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(
                            top = XingruiDesignTokens.EdgePadDp,
                            bottom = XingruiDesignTokens.EdgePadDp,
                            end = XingruiDesignTokens.EdgePadDp,
                        )
                        .width(446.dp)
                        .fillMaxHeight()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Final)
                                    ev.changes.forEach { if (!it.isConsumed) it.consume() }
                                }
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // ==================== 上卡：空调滑动卡 ====================
                    LiquidGlassShell(
                        tokens = tokens,
                        cornerRadius = 36.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1.16f),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            // 卡片顶栏：空调 + [车控] [全屏]
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "空调",
                                    color = tokens.inkPrimary,
                                    fontSize = 27.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    SplitHeaderCapsuleButton(
                                        label = "车控",
                                        onClick = { onOpenClimateDrawer?.invoke() },
                                        tokens = tokens,
                                    )
                                    SplitHeaderCapsuleButton(
                                        label = "全屏",
                                        onClick = onToggleSplitMapFullscreen,
                                        tokens = tokens,
                                    )
                                }
                            }

                            // 1) 温度整条左右滑动纯白液面大胶囊（16.0°–32.0°）
                            val tempFraction = ((climateState.driverTempC - 16.0f) / 16.0f).coerceIn(0f, 1f)
                            LiquidHorizontalCapsuleSlider(
                                title = "温度",
                                valueText = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                                fraction = tempFraction,
                                onFractionChange = { f ->
                                    val q = (((16.0f + f * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                    climateActions.onSetDriverTemp(q)
                                },
                                tokens = tokens,
                                height = 82.dp,
                                titleSize = 26.sp,
                                valueSize = 34.sp,
                                previewValueText = { f ->
                                    val q = (((16.0f + f * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                    String.format(Locale.US, "%.1f°", q)
                                },
                                leadingIcon = {
                                    XingruiSfSunIcon(tint = XingruiDesignTokens.AccentSunAmber, size = 34.dp)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // 2) 风量整条左右滑动纯白液面大胶囊（0 关–7 档）
                            val fanFraction = (effectiveFan / 7f).coerceIn(0f, 1f)
                            LiquidHorizontalCapsuleSlider(
                                title = "风量",
                                valueText = if (effectiveFan == 0) "已关" else "${effectiveFan}档",
                                fraction = fanFraction,
                                onFractionChange = { f ->
                                    val lvl = (f * 7f).roundToInt().coerceIn(0, 7)
                                    climateActions.onSetFanSpeed(lvl)
                                },
                                tokens = tokens,
                                height = 82.dp,
                                titleSize = 26.sp,
                                valueSize = 34.sp,
                                previewValueText = { f ->
                                    val lvl = (f * 7f).roundToInt().coerceIn(0, 7)
                                    if (lvl == 0) "已关" else "${lvl}档"
                                },
                                leadingIcon = {
                                    XingruiSfFanIcon(
                                        tint = if (effectiveFan == 0) tokens.inkMuted else XingruiDesignTokens.AccentIceBlue,
                                        size = 34.dp,
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // 3) 吹风模式三段式从左滑到右胶囊轨（吹窗 | 吹面 | 吹脚）
                            LiquidSlidingSegmentTrack(
                                count = 3,
                                selectedIndex = airflowIndex,
                                onSelected = { idx ->
                                    val dir = when (idx) {
                                        0 -> XingruiVehicleActuator.FanDirection.WINDSHIELD
                                        1 -> XingruiVehicleActuator.FanDirection.FACE
                                        else -> XingruiVehicleActuator.FanDirection.FOOT
                                    }
                                    climateActions.onSetFanDirection(dir)
                                },
                                tokens = tokens,
                                trackHeight = 82.dp,
                                trackPadding = 6.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) { idx, isSelected ->
                                val label = when (idx) {
                                    0 -> "吹窗"
                                    1 -> "吹面"
                                    else -> "吹脚"
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    XingruiSfAirflowIcon(
                                        modeIndex = idx,
                                        tint = if (isSelected) XingruiDesignTokens.AccentCoolBlue else tokens.inkSecondary,
                                        size = 28.dp,
                                    )
                                    Text(
                                        text = label,
                                        color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                                        fontSize = 22.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }

                    // ==================== 下卡：舒适与常用音效快捷卡（无胎压/油量重复、无小齿轮） ====================
                    LiquidGlassShell(
                        tokens = tokens,
                        cornerRadius = 36.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.94f),
                    ) {
                        val currentPreset = cockpitSnapshot.boomConfig.preset
                        val selectedSoundIdx = QUICK_SOUND_PRESETS.indexOfFirst { it.first == currentPreset }
                            .let { if (it >= 0) it else 0 }

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 24.dp, vertical = 20.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "座舱",
                                color = tokens.inkPrimary,
                                fontSize = 27.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )

                            // 上方：并排 2 颗预设联动大圆角胶囊（座椅通风 + 座椅加热）
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(106.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                val ventSubtitle = buildSeatPresetSubtitle(
                                    activeLevel = climateState.driverSeatVentLevel,
                                    defaultLevel = climateState.defaultSeatVentLevel,
                                    linkedTempC = climateState.defaultSeatVentTempC,
                                    linkTemp = climateState.seatPresetLinkTempEnabled,
                                )
                                SeatComfortPresetCapsule(
                                    title = "座椅通风",
                                    subtitle = ventSubtitle,
                                    active = climateState.driverSeatVentLevel > 0,
                                    activeTone = XingruiTileTone.PRIMARY_BLUE,
                                    onClick = { climateActions.onQuickToggleSeatVentPreset() },
                                    onLongClick = {
                                        val next = (climateState.driverSeatVentLevel + 1) % 4
                                        climateActions.onSetDriverSeatVent(next)
                                    },
                                    tokens = tokens,
                                    compact = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) {
                                    XingruiSfSeatVentIcon(
                                        tint = XingruiDesignTokens.AccentIceBlue,
                                        size = 38.dp,
                                    )
                                }

                                val heatSubtitle = buildSeatPresetSubtitle(
                                    activeLevel = climateState.driverSeatHeatLevel,
                                    defaultLevel = climateState.defaultSeatHeatLevel,
                                    linkedTempC = climateState.defaultSeatHeatTempC,
                                    linkTemp = climateState.seatPresetLinkTempEnabled,
                                )
                                SeatComfortPresetCapsule(
                                    title = "座椅加热",
                                    subtitle = heatSubtitle,
                                    active = climateState.driverSeatHeatLevel > 0,
                                    activeTone = XingruiTileTone.WARM_ORANGE,
                                    onClick = { climateActions.onQuickToggleSeatHeatPreset() },
                                    onLongClick = {
                                        val next = (climateState.driverSeatHeatLevel + 1) % 4
                                        climateActions.onSetDriverSeatHeat(next)
                                    },
                                    tokens = tokens,
                                    compact = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) {
                                    XingruiSfSeatHeatIcon(
                                        tint = XingruiDesignTokens.AccentWarmOrange,
                                        size = 38.dp,
                                    )
                                }
                            }

                            // 下方：常用音效四段滑动切换轨 [ 原声 | 影院 | 流行 | 人声 ]
                            LiquidSlidingSegmentTrack(
                                count = QUICK_SOUND_PRESETS.size,
                                selectedIndex = selectedSoundIdx,
                                onSelected = { idx ->
                                    val targetPreset = QUICK_SOUND_PRESETS.getOrNull(idx)?.first ?: return@LiquidSlidingSegmentTrack
                                    onSelectQuickBoomPreset?.invoke(targetPreset)
                                },
                                tokens = tokens,
                                trackHeight = 82.dp,
                                trackPadding = 6.dp,
                                modifier = Modifier.fillMaxWidth(),
                            ) { idx, isSelected ->
                                Text(
                                    text = QUICK_SOUND_PRESETS[idx].second,
                                    color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                                    fontSize = 23.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SplitHeaderCapsuleButton(
    label: String,
    onClick: () -> Unit,
    tokens: XingruiTokens,
) {
    LiquidBentoTile(
        active = false,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 21.dp,
        modifier = Modifier.height(42.dp),
    ) { fg, _ ->
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 19.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

// ==================== 保留下游与单测依赖的遥测工具与原生桌面/360 动作桥 ====================

internal data class TelemetryMetricDisplay(
    val valueText: String,
    val statusText: String,
    val severity: Int,
    val fillFraction: Float,
)

internal object VehicleTelemetryDisplay {
    fun evaluateFuelPercent(fuelPercent: Int?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = fuelPercent ?: if (isDemo) 87 else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.14f)
        val clamped = eff.coerceIn(0, 100)
        val valStr = "$clamped%"
        return when {
            clamped <= 12 -> TelemetryMetricDisplay(valStr, "低油量", 2, (clamped / 100f).coerceAtLeast(0.10f))
            clamped <= 22 -> TelemetryMetricDisplay(valStr, "偏低", 1, clamped / 100f)
            else -> TelemetryMetricDisplay(valStr, "充足", 0, clamped / 100f)
        }
    }

    fun evaluateOil(oilTempC: Float?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = oilTempC ?: if (isDemo) 76f else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        val valStr = String.format(Locale.US, "%.0f°C", eff)
        return when {
            eff < 50f -> TelemetryMetricDisplay(valStr, "冷车", 0, 0.28f)
            eff > 118f -> TelemetryMetricDisplay(valStr, "偏高", 2, 0.96f)
            else -> TelemetryMetricDisplay(
                valStr,
                "正常",
                0,
                ((eff - 30f) / 100f).coerceIn(0.32f, 0.88f),
            )
        }
    }

    fun evaluateBattery(voltageV: Number?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = voltageV?.toFloat() ?: if (isDemo) 14.1f else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        val valStr = String.format(Locale.US, "%.1f V", eff)
        return when {
            eff < 11.8f -> TelemetryMetricDisplay(valStr, "低压", 2, 0.24f)
            eff > 15.2f -> TelemetryMetricDisplay(valStr, "偏高", 1, 0.96f)
            else -> TelemetryMetricDisplay(
                valStr,
                "健康",
                0,
                ((eff - 11.2f) / 3.8f).coerceIn(0.36f, 0.92f),
            )
        }
    }

    fun evaluateTire(
        pressureKpa: Float?,
        tempC: Int?,
        demoKpa: Float,
        demoTempC: Int,
        isDemo: Boolean,
    ): TelemetryMetricDisplay {
        val effKpa = pressureKpa ?: if (isDemo) demoKpa else null
        val effTemp = tempC ?: if (isDemo) demoTempC else null
        if (effKpa == null && effTemp == null) {
            return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        }
        val barVal = effKpa?.div(100f)
        val barText = barVal?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
        val overheat = effTemp != null && effTemp >= 75
        val lowPress = barVal != null && barVal < 2.00f
        val highPress = barVal != null && barVal > 2.90f
        val (tag, sev) = when {
            overheat -> "过热" to 2
            lowPress -> "偏低" to 1
            highPress -> "偏高" to 1
            else -> "正常" to 0
        }
        val statusLabel = if (effTemp != null) "${effTemp}°C $tag" else tag
        val fill = if (barVal != null) ((barVal - 1.6f) / 1.2f).coerceIn(0.22f, 0.94f) else 0.18f
        return TelemetryMetricDisplay(barText, statusLabel, sev, fill)
    }

    fun evaluateBodyClosureLabel(climate: ClimateCockpitState, cockpit: CockpitUiSnapshot): String = when {
        cockpit.anyDoorOrTrunkOpen -> "车门未关"
        !climate.allWindowsAndRoofClosed() -> "车窗透气"
        cockpit.isEmulatorDemo || (cockpit.doorSignalObserved && climate.windowSignalObserved) -> "门窗已关"
        climate.windowSignalObserved -> "车窗已关"
        cockpit.doorSignalObserved -> "四门已关"
        else -> "待同步"
    }

    fun evaluateWindowsTileState(climate: ClimateCockpitState, isDemo: Boolean): String = when {
        !climate.allWindowsAndRoofClosed() -> "未全关"
        isDemo || climate.windowSignalObserved -> "已关"
        else -> "全关"
    }
}

internal fun buildAmbientSubtitle(
    climate: ClimateCockpitState,
    cockpit: CockpitUiSnapshot,
): String {
    val hvacOff = !climate.hvacPowerOn || climate.fanSpeed <= 0
    val outTemp = climate.outsideTempC ?: cockpit.liveSignals.outsideTempC ?: if (cockpit.isEmulatorDemo) 26.0f else null
    val acLabel = when {
        hvacOff -> "空调已关"
        climate.acEnabled -> "A/C 制冷"
        else -> "自然通风"
    }
    return if (outTemp != null) {
        String.format(Locale.US, "车外 %.0f° · %s", outTemp, acLabel)
    } else {
        acLabel
    }
}

@Composable
fun ThermostatCurveStepperBar(
    tempC: Float,
    subtitle: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCenterTap: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    heroFontSizeSp: Int = 40,
    onSetTemp: ((Float) -> Unit)? = null,
) {
    val minT = 16.0f
    val maxT = 32.0f
    val fraction = ((tempC - minT) / (maxT - minT)).coerceIn(0f, 1f)
    LiquidHorizontalCapsuleSlider(
        title = "温度",
        valueText = String.format(Locale.US, "%.1f°", tempC),
        fraction = fraction,
        onFractionChange = { f ->
            val q = (((minT + f * (maxT - minT)) * 2f).roundToInt() / 2f).coerceIn(minT, maxT)
            onSetTemp?.invoke(q)
        },
        tokens = tokens,
        modifier = modifier,
        height = 80.dp,
        titleSize = 26.sp,
        valueSize = heroFontSizeSp.sp,
        previewValueText = { f ->
            val q = (((minT + f * (maxT - minT)) * 2f).roundToInt() / 2f).coerceIn(minT, maxT)
            String.format(Locale.US, "%.1f°", q)
        },
        leadingIcon = {
            XingruiSfSunIcon(tint = XingruiDesignTokens.AccentSunAmber, size = 34.dp)
        },
    )
}

@Composable
fun LiveSiriAudioSpectrumBars(
    active: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 20,
    tokens: XingruiTokens? = null,
) {
    var phase by remember { mutableFloatStateOf(0f) }
    if (active) {
        LaunchedEffect(Unit) {
            while (isActive) {
                delay(66L)
                phase = (phase + 0.24f) % 6.28318f
            }
        }
    }

    val barTint = tokens?.accentBlue ?: Color(0xFF0A84FF)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gap = (w / (barCount * 2.2f)).coerceAtLeast(3.5f)
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(4f)
        val centerIdx = barCount / 2f

        for (i in 0 until barCount) {
            val dist = kotlin.math.abs(i - centerIdx) / centerIdx
            val envelope = (1f - dist * 0.62f).coerceAtLeast(0.24f)
            val wave = if (active) {
                0.55f + 0.45f * sin(phase + i * 0.55f)
            } else {
                0.38f + 0.16f * sin(i * 0.72f)
            }
            val barH = (h * envelope * wave).coerceIn(h * 0.18f, h * 0.92f)
            val left = i * (barW + gap)
            val top = (h - barH) / 2f
            val alpha = (0.35f + 0.60f * envelope).coerceIn(0.30f, 0.95f)
            drawRoundRect(
                color = barTint.copy(alpha = alpha),
                topLeft = Offset(left, top),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

object CarQuickActions {
    private const val CAPSULE_LOG_TAG = "xingrui-quick"

    private val AVM_PACKAGE_CANDIDATES = listOf(
        "cn.carlinx.avm",
        "com.ecarx.oneos.avm",
        "com.ecarx.avm",
        "com.geely.avm",
        "com.oneos.avm",
        "com.bdstar.avm",
    )

    private val AVM_ACTION_CANDIDATES = listOf(
        "cn.carlinx.avm.ACTION_OPEN_AVM",
        "ecarx.intent.action.OPEN_AVM",
        "com.geely.intent.action.OPEN_AVM",
    )

    fun returnToOriginalCarHome(context: Context): Boolean = runCatching {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(home)
        true
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    @SuppressLint("QueryPermissionsNeeded")
    fun launchOriginalCar360(context: Context): Boolean {
        val pm = context.packageManager

        for (pkg in AVM_PACKAGE_CANDIDATES) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val matchedPkg = installed.firstOrNull { app ->
            val pkgLower = app.packageName.lowercase(Locale.US)
            val labelLower = runCatching { pm.getApplicationLabel(app)?.toString().orEmpty() }
                .getOrDefault("")
                .lowercase(Locale.US)
            "oneosavmapp" in pkgLower ||
                "oneosavmapp" in labelLower ||
                "carlinx.avm" in pkgLower ||
                pkgLower.endsWith(".avm") ||
                "avmapp" in pkgLower
        }?.packageName

        if (matchedPkg != null) {
            pm.getLaunchIntentForPackage(matchedPkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                    return true
                }
            }
            val pkgInfo = runCatching {
                pm.getPackageInfo(matchedPkg, android.content.pm.PackageManager.GET_ACTIVITIES)
            }.getOrNull()
            val exportedAct = pkgInfo?.activities?.firstOrNull { it.exported }
            if (exportedAct != null) {
                val explicit = Intent().apply {
                    component = ComponentName(matchedPkg, exportedAct.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(explicit); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        for (action in AVM_ACTION_CANDIDATES) {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (intent.resolveActivity(pm) != null) {
                if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        android.util.Log.w(CAPSULE_LOG_TAG, "No launchable original 360 AVM app found")
        return false
    }
}
