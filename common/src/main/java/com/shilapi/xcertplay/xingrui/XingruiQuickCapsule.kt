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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.DefogPreset
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * L1 导航同屏分屏双层可视化小卡片 + 地图右上角轻胶囊（零顶栏侵占、零遮挡左侧真 iPhone CarPlay Dock）：
 * - 右侧 580dp 双小卡与 CarPlay 投屏 safeArea 右侧留白 1:1 咬合，支持一键切换「全屏地图 / 显示小卡片」（触发 updateViewArea）；
 * - 上小卡：座舱快捷（四档驾驶模式 + 内置 Siri 多色恒温曲线调温器 + 风量/通风/360 三磁贴 + 完整座舱直达）；
 * - 下小卡：三态切换动态仪表（270° 续航圆环 & 饱满 7 段行程油耗柱状图 / 四轮胎压刻度 / 实时律动声场频谱）。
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
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var subWidgetIdx by remember { mutableIntStateOf(0) }

        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(XingruiDesignTokens.EdgePadDp),
        ) {
            // 1) 地图区右上角三枚轻量液态玻璃胶囊（分屏时 end=520.dp 严格落在地图框右上内侧，零压界）
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(
                        top = 12.dp,
                        end = if (splitCardsVisible) 520.dp else 14.dp,
                    ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 999.dp,
                    modifier = Modifier
                        .height(48.dp)
                        .clickable { onOpenClimateDrawer?.invoke() },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        XingruiGeelyShieldLogo(size = 21.dp, tint = tokens.inkPrimary)
                        Text(
                            text = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                            color = tokens.inkPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            style = XingruiDesignTokens.TabularTextStyle,
                        )
                    }
                }

                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 999.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onToggleAppearance),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LvIcon(
                            icon = if (darkMode) R.drawable.ic_xr_sun else R.drawable.ic_xr_moon,
                            tint = tokens.inkPrimary,
                            size = 20.dp,
                        )
                    }
                }

                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 999.dp,
                    modifier = Modifier
                        .height(48.dp)
                        .clickable(onClick = onToggleSplitMapFullscreen),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (splitCardsVisible) "全屏地图" else "小卡片",
                            color = tokens.inkPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }

                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 999.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .clickable(onClick = onOpenSettings),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LvIcon(
                            icon = R.drawable.ic_ms_settings,
                            tint = tokens.inkPrimary,
                            size = 20.dp,
                        )
                    }
                }
            }

            // 2) 右侧两张可视化小卡片（492dp + 14dp = 506dp = 607.2px <= 624px safeArea，0 像素遮挡 CarPlay 地图）
            if (splitCardsVisible) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(492.dp)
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
                    // 上小卡：座舱快捷
                    LiquidGlassShell(
                        tokens = tokens,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(0.95f),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "空调",
                                    color = tokens.inkPrimary,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onOpenClimateDrawer?.invoke() }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "更多车控",
                                        color = tokens.accentBlue,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    LvIcon(
                                        icon = R.drawable.ic_xr_chevron_right,
                                        tint = tokens.accentBlue,
                                        size = 16.dp,
                                    )
                                }
                            }

                            // 1) 横向左右跟手调温条（16°–32°）
                            ThermostatCurveStepperBar(
                                tempC = climateState.driverTempC,
                                subtitle = buildAmbientSubtitle(climateState, cockpitSnapshot),
                                onSetTemp = { q -> climateActions.onSetDriverTemp(q) },
                                onMinus = {
                                    climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(16.0f))
                                },
                                onPlus = {
                                    climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(32.0f))
                                },
                                onCenterTap = { onOpenClimateDrawer?.invoke() },
                                tokens = tokens,
                                heroFontSizeSp = 40,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )

                            // 2) 横向左右跟手风量滑轨（关 · 1–7 档，拖动或点按直达任意档位，不再盲点循环）
                            val effectiveFan = if (climateState.hvacPowerOn) climateState.fanSpeed.coerceIn(0, 7) else 0
                            HorizontalFanSliderBar(
                                level = effectiveFan,
                                onSetLevel = { lv -> climateActions.onSetFanSpeed(lv) },
                                tokens = tokens,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp),
                            )

                            // 3) 底部高频双键（主驾通风带 3 格灯条，点按原地展开 [通风: 关|1|2|3 ✕]，4秒无操作自动收起防遮挡除雾）
                            var ventPickerOpen by remember { mutableStateOf(false) }
                            LaunchedEffect(ventPickerOpen) {
                                if (ventPickerOpen) {
                                    delay(4_000L)
                                    ventPickerOpen = false
                                }
                            }
                            val ventLv = climateState.driverSeatVentLevel
                            if (ventPickerOpen) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(tokens.subtleFill)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_xr_seat_vent, tint = tokens.accentBlue, size = 16.dp)
                                        Text(
                                            text = "通风",
                                            color = tokens.inkSecondary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                    listOf(0 to "关", 1 to "1档", 2 to "2档", 3 to "3档").forEach { (lv, label) ->
                                        val selected = ventLv == lv
                                        LiquidBentoTile(
                                            active = selected,
                                            activeTone = if (lv == 0) XingruiTileTone.WHITE_PILL else XingruiTileTone.PRIMARY_BLUE,
                                            onClick = {
                                                if (lv != ventLv) {
                                                    climateActions.onSetDriverSeatVent(lv)
                                                }
                                                ventPickerOpen = false
                                            },
                                            tokens = tokens,
                                            cornerRadius = 12.dp,
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                        ) { fg, _ ->
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = label,
                                                    color = fg,
                                                    fontSize = 15.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(tokens.cardBg)
                                            .clickable { ventPickerOpen = false },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("✕", color = tokens.inkSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            } else {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    LiquidBentoTile(
                                        active = ventLv > 0,
                                        onClick = { ventPickerOpen = true },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1.15f).fillMaxHeight(),
                                    ) { fg, _ ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(horizontal = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                            ) {
                                                LvIcon(icon = R.drawable.ic_xr_seat_vent, tint = fg, size = 18.dp)
                                                Text(
                                                    text = if (ventLv > 0) "通风 $ventLv 档" else "主驾通风",
                                                    color = fg,
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                )
                                            }
                                            SeatLevelDots(
                                                level = ventLv,
                                                maxLevel = 3,
                                                activeColor = if (ventLv > 0) Color.White else tokens.accentBlue,
                                                inactiveColor = if (ventLv > 0) Color.White.copy(alpha = 0.34f) else tokens.inkMuted.copy(alpha = 0.28f),
                                            )
                                        }
                                    }

                                    val defogOn = climateState.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                                    LiquidBentoTile(
                                        active = defogOn,
                                        onClick = { climateActions.onToggleFrontDefog() },
                                        tokens = tokens,
                                        modifier = Modifier.weight(0.85f).fillMaxHeight(),
                                    ) { fg, _ ->
                                        Row(
                                            modifier = Modifier.fillMaxSize(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                        ) {
                                            LvIcon(icon = R.drawable.ic_xr_defog_front, tint = fg, size = 18.dp)
                                            Text(
                                                text = "前挡除雾",
                                                color = fg,
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 下小卡：双态切换可视化车况小组件（能耗 / 胎压 + 星瑞东方曜俯视图）
                    LiquidGlassShell(
                        tokens = tokens,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1.05f),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val clampedIdx = subWidgetIdx.coerceIn(0, 1)
                            val titles = listOf("能耗与续航", "星瑞胎压")
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = titles[clampedIdx],
                                    color = tokens.inkPrimary,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                                XingruiSegmentedBar(
                                    options = listOf("能耗", "胎压"),
                                    selectedIndex = clampedIdx,
                                    onSelected = { subWidgetIdx = it },
                                    tokens = tokens,
                                    compact = true,
                                    fillWidth = false,
                                )
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (clampedIdx) {
                                    0 -> SubWidgetRangeAndFuelBars(cockpitSnapshot, tokens)
                                    else -> SubWidgetFourTires(cockpitSnapshot, tokens)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal data class TelemetryMetricDisplay(
    val valueText: String,
    val statusText: String,
    val severity: Int, // 0=正常/待同步, 1=注意(琥珀), 2=告警(红)
    val fillFraction: Float,
)

internal object VehicleTelemetryDisplay {
    fun evaluateOil(oilTempC: Float?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = oilTempC ?: if (isDemo) 86f else null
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
        val eff = voltageV?.toFloat() ?: if (isDemo) 14.2f else null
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
    val outTemp = climate.outsideTempC ?: cockpit.liveSignals.outsideTempC ?: if (cockpit.isEmulatorDemo) 26.0f else null
    val acLabel = if (climate.acEnabled) "制冷" else "通风"
    return if (outTemp != null) {
        String.format(Locale.US, "外 %.0f° · %s", outTemp, acLabel)
    } else {
        acLabel
    }
}

/**
 * 横向 0 延迟左右跟手调温滑条（供小组件页与导航分屏右卡复用）：
 * - 手指在卡片上直接左右滑动即可顺滑调温（16.0°–32.0°，步进 0.5°），冷暖液面实时跟手伸缩；
 * - 轻点左/右边缘同样支持 ±0.5° 微调，双层反色裁切确保任何位置清晰锐利。
 */
@Composable
fun ThermostatCurveStepperBar(
    tempC: Float,
    subtitle: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCenterTap: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    heroFontSizeSp: Int = 44,
    onSetTemp: ((Float) -> Unit)? = null,
) {
    val minT = 16.0f
    val maxT = 32.0f
    val modelFraction = ((tempC - minT) / (maxT - minT)).coerceIn(0f, 1f)
    var draggingFraction by remember { mutableStateOf<Float?>(null) }
    val targetFraction = (draggingFraction ?: modelFraction).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = if (draggingFraction != null) 0 else 130),
        label = "thermostat-h-fill",
    )
    val eff = draggingFraction ?: animatedFraction
    val displayTemp = draggingFraction?.let { r ->
        ((minT + r * (maxT - minT)) * 2f).roundToInt() / 2f
    } ?: tempC

    val latestSetTemp by rememberUpdatedState(onSetTemp)
    val latestOnMinus by rememberUpdatedState(onMinus)
    val latestOnPlus by rememberUpdatedState(onPlus)
    val latestCenterTap by rememberUpdatedState(onCenterTap)

    val fillBrush = remember(eff, tokens.accentBlue) {
        when {
            eff >= 0.62f -> Brush.horizontalGradient(listOf(Color(0xFF38BDF8), Color(0xFFFF7A38)))
            eff >= 0.40f -> Brush.horizontalGradient(listOf(Color(0xFF38BDF8), tokens.accentBlue))
            else -> Brush.horizontalGradient(listOf(Color(0xFF5AC8FA), Color(0xFF007AFF)))
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.subtleFill)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        // 拖动期纯 0 延迟本地跟随，绝不提前占满 300ms 冷却槽导致松手丢终值回弹
                        draggingFraction = (offset.x / w).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        draggingFraction?.let { r ->
                            val q = (((minT + r * (maxT - minT)) * 2f).roundToInt() / 2f).coerceIn(minT, maxT)
                            latestSetTemp?.invoke(q)
                        }
                        draggingFraction = null
                    },
                    onDragCancel = { draggingFraction = null },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        draggingFraction = (change.position.x / w).coerceIn(0f, 1f)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    when {
                        offset.x < w * 0.20f -> latestOnMinus()
                        offset.x > w * 0.80f -> latestOnPlus()
                        else -> latestCenterTap()
                    }
                }
            }
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 上半大空间：清晰完整温度大字（永不被滑块边线切半黑半白）
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "−",
                    color = tokens.coolArrow,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f°", displayTemp),
                        color = tokens.inkPrimary,
                        fontSize = heroFontSizeSp.sp,
                        fontWeight = FontWeight.Bold,
                        style = XingruiDesignTokens.TabularTextStyle,
                        maxLines = 1,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = if (draggingFraction != null) "左右滑动调温" else subtitle,
                            color = tokens.inkSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }

                Text(
                    text = "+",
                    color = tokens.warmArrow,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            // 下半精致圆角跟手冷暖滑轨（16° ~ 32°，整卡任意处左右滑动同步跟随）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "16°",
                    color = tokens.coolArrow,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = XingruiDesignTokens.TabularTextStyle,
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(22.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (tokens.darkMode) Color(0x55101830) else Color(0x88B9C8E2)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val trackFill = (0.08f + eff * 0.92f).coerceIn(0.08f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(trackFill)
                            .clip(RoundedCornerShape(999.dp))
                            .background(fillBrush),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(end = 3.dp)
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                }
                Text(
                    text = "32°",
                    color = tokens.warmArrow,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = XingruiDesignTokens.TabularTextStyle,
                )
            }
        }
    }
}

@Composable
private fun SubWidgetRangeAndFuelBars(
    cockpit: CockpitUiSnapshot,
    tokens: XingruiTokens,
) {
    val sig = cockpit.liveSignals
    val isDemo = cockpit.isEmulatorDemo
    val rangeKm = sig.estimatedRangeKm() ?: if (isDemo) 490 else null
    val fuelPct = sig.fuelPercent() ?: if (isDemo) 68 else null
    val oilDisp = VehicleTelemetryDisplay.evaluateOil(sig.oilTempC, isDemo)
    val battDisp = VehicleTelemetryDisplay.evaluateBattery(sig.batteryVoltageV, isDemo)

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 左侧 270° Siri 多色续航圆环卡
        Box(
            modifier = Modifier
                .width(142.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(18.dp))
                .background(tokens.subtleFill),
            contentAlignment = Alignment.Center,
        ) {
            SiriRangeRingGauge(
                rangeText = rangeKm?.toString() ?: "—",
                subLabel = if (fuelPct != null) "km · $fuelPct%" else "km · 待同步",
                progress = if (fuelPct != null) (fuelPct / 100f).coerceIn(0.12f, 1f) else 0.12f,
                tokens = tokens,
                ringSize = 118.dp,
            )
        }

        // 右侧上下双层：上行机油/电瓶双指标卡 + 下行饱满 7 段行程油耗柱状图
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MiniMetricGaugeTile(
                    title = "水温",
                    status = oilDisp.statusText,
                    severity = oilDisp.severity,
                    value = oilDisp.valueText,
                    fillFraction = oilDisp.fillFraction,
                    tokens = tokens,
                    modifier = Modifier.weight(1f),
                )
                MiniMetricGaugeTile(
                    title = "电瓶",
                    status = battDisp.statusText,
                    severity = battDisp.severity,
                    value = battDisp.valueText,
                    fillFraction = battDisp.fillFraction,
                    tokens = tokens,
                    modifier = Modifier.weight(1f),
                )
            }

            // Motion Prompt #060 · MIT License — 饱满撑满高度的分段行程油耗柱状图
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(tokens.subtleFill)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val bars = cockpit.recentSegmentFuelBarsL100
                val lastVal = bars.lastOrNull() ?: cockpit.latestTripAvgFuelL100 ?: cockpit.todayAvgFuelL100
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("油耗", color = tokens.inkSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = lastVal?.let { String.format(Locale.US, "%.1f L/100km", it) } ?: "— L/100km",
                        color = tokens.inkPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        style = XingruiDesignTokens.TabularTextStyle,
                    )
                }

                SegmentedFuelBarChart(
                    values = bars,
                    showLabels = false,
                    tokens = tokens,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun SiriRangeRingGauge(
    rangeText: String,
    subLabel: String,
    progress: Float,
    tokens: XingruiTokens,
    ringSize: androidx.compose.ui.unit.Dp,
) {
    Box(modifier = Modifier.size(ringSize), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeW = 11.dp.toPx()
            val inset = strokeW / 2f + 4.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            drawArc(
                color = tokens.inkSecondary.copy(alpha = 0.16f),
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
            drawArc(
                brush = XingruiDesignTokens.AccentBlueHorizontalBrush,
                startAngle = 135f,
                sweepAngle = 270f * progress.coerceIn(0.10f, 1f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = rangeText,
                color = tokens.inkPrimary,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                style = XingruiDesignTokens.TabularTextStyle,
            )
            Text(
                text = subLabel,
                color = tokens.inkSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun MiniMetricGaugeTile(
    title: String,
    status: String,
    severity: Int,
    value: String,
    fillFraction: Float,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val statusColor = when (severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.accentBlue
    }
    val barColor = when (severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.accentBlue.copy(alpha = 0.75f)
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, color = tokens.inkSecondary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(status, color = statusColor, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            text = value,
            color = tokens.inkPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            style = XingruiDesignTokens.TabularTextStyle,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(tokens.inkSecondary.copy(alpha = 0.14f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fillFraction.coerceIn(0.15f, 1f))
                    .clip(RoundedCornerShape(99.dp))
                    .background(barColor),
            )
        }
    }
}

/**
 * Motion Prompt #060 · MIT License — 饱满撑满容器高度的分段动态油耗柱状图（真车无行程时展示诚实占位，绝不造假）。
 */
@Composable
fun SegmentedFuelBarChart(
    values: List<Float>,
    showLabels: Boolean,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    if (values.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = "行驶后显示趋势",
                color = tokens.inkMuted,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        return
    }
    val minV = (values.minOrNull() ?: 5.5f) - 0.8f
    val maxV = (values.maxOrNull() ?: 8.5f).coerceAtLeast(minV + 1.0f)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        values.forEachIndexed { idx, v ->
            val isLast = idx == values.lastIndex
            val ratio = (0.46f + ((v - minV) / (maxV - minV)) * 0.50f).coerceIn(0.46f, 0.96f)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                if (showLabels) {
                    Text(
                        text = String.format(Locale.US, "%.1f", v),
                        color = if (isLast) tokens.inkPrimary else tokens.inkSecondary,
                        fontSize = 15.sp,
                        fontWeight = if (isLast) FontWeight.Bold else FontWeight.SemiBold,
                        style = XingruiDesignTokens.TabularTextStyle,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                val barShape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 4.dp, bottomEnd = 4.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(ratio)
                        .clip(barShape)
                        .then(
                            if (isLast) {
                                Modifier.background(XingruiDesignTokens.AccentBlueVerticalBrush)
                            } else {
                                Modifier.background(tokens.inkSecondary.copy(alpha = 0.22f))
                            },
                        ),
                )
            }
        }
    }
}

@Composable
private fun SubWidgetFourTires(
    cockpit: CockpitUiSnapshot,
    tokens: XingruiTokens,
) {
    XingruiTireCarDiagram(
        cockpit = cockpit,
        tokens = tokens,
        compact = true,
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * 紧凑横向 0–7 档风量跟手滑条（拖动实时预览 + 轻点直达，最左直接关闭空调）。
 */
@Composable
private fun HorizontalFanSliderBar(
    level: Int,
    onSetLevel: (Int) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val clamped = level.coerceIn(0, 7)
    var draggingLv by remember { mutableStateOf<Int?>(null) }
    val displayLv = draggingLv ?: clamped
    val fraction by animateFloatAsState(
        targetValue = (displayLv / 7f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = if (draggingLv != null) 0 else 120),
        label = "fan-h-slider",
    )
    val latestOnSet by rememberUpdatedState(onSetLevel)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LvIcon(
                    icon = R.drawable.ic_xr_fan,
                    tint = if (displayLv > 0) tokens.accentBlue else tokens.inkMuted,
                    size = 16.dp,
                )
                Text(
                    text = "风量",
                    color = tokens.inkSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = if (displayLv == 0) "已关" else "$displayLv 档",
                color = if (displayLv > 0) tokens.accentBlue else tokens.inkMuted,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                style = XingruiDesignTokens.TabularTextStyle,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "关",
                color = if (displayLv == 0) tokens.accentBlue else tokens.inkMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { latestOnSet(0) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            // 手势严格绑定在可见滑轨 Box 自身（1:1 像素对齐，点最左必得 0 关，热区高度 26dp 方便盲操）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                draggingLv = ((offset.x / w).coerceIn(0f, 1f) * 7f).roundToInt().coerceIn(0, 7)
                            },
                            onDragEnd = {
                                draggingLv?.let { latestOnSet(it) }
                                draggingLv = null
                            },
                            onDragCancel = { draggingLv = null },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                draggingLv = ((change.position.x / w).coerceIn(0f, 1f) * 7f).roundToInt().coerceIn(0, 7)
                            },
                        )
                    }
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val target = ((offset.x / w).coerceIn(0f, 1f) * 7f).roundToInt().coerceIn(0, 7)
                            latestOnSet(target)
                        }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (tokens.darkMode) Color(0x55101830) else Color(0xFFD5DCE8)),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (displayLv > 0) {
                        val fillW = (0.14f + (fraction * 0.86f)).coerceIn(0.14f, 1f)
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fillW)
                                .clip(RoundedCornerShape(999.dp))
                                .background(XingruiDesignTokens.AccentBlueHorizontalBrush),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(end = 2.dp)
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                            )
                        }
                    }
                }
            }
            Text(
                text = "7",
                color = if (displayLv == 7) tokens.accentBlue else tokens.inkMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { latestOnSet(7) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
internal fun SeatLevelDots(
    level: Int,
    maxLevel: Int,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 1..maxLevel) {
            Box(
                modifier = Modifier
                    .width(14.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (i <= level) activeColor else inactiveColor),
            )
        }
    }
}

@Composable
internal fun CompactTireCard(
    wheelName: String,
    pressureKpa: Float?,
    tempC: Int?,
    demoKpa: Float = 240f,
    demoTempC: Int = 35,
    isDemo: Boolean = false,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val disp = VehicleTelemetryDisplay.evaluateTire(pressureKpa, tempC, demoKpa, demoTempC, isDemo)
    val statusColor = when (disp.severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.inkSecondary
    }
    val barColor = when (disp.severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.accentBlue.copy(alpha = 0.72f)
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(wheelName, color = tokens.inkSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(disp.statusText, color = statusColor, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = disp.valueText,
                color = tokens.inkPrimary,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                style = XingruiDesignTokens.TabularTextStyle,
            )
            Text(
                text = "bar",
                color = tokens.inkSecondary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(tokens.inkSecondary.copy(alpha = 0.14f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(disp.fillFraction)
                    .clip(RoundedCornerShape(99.dp))
                    .background(barColor),
            )
        }
    }
}

/**
 * 柔和 Apple 冰川蓝均衡声场频谱柱：
 * 严守 E02 车机性能红线——active=false（未在放歌）时完全静态绘制（0 协程、0 动画帧、0 GPU 唤醒）；
 * 仅在真实 PCM 媒体流播放中（active=true）以 ~15fps 轻量步进相位，停播即刻挂起。
 */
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
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2f, barW / 2f),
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
