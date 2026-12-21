package com.shilapi.xcertplay.xingrui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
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
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale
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
                            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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
                                        .clickable(onClick = onOpenFullCabin)
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "座舱",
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

                            val modes = XingruiVehicleActuator.DriveMode.entries
                            val modeIdx = modes.indexOf(climateState.driveMode).coerceAtLeast(0)
                            XingruiSegmentedBar(
                                options = modes.map { it.label },
                                selectedIndex = modeIdx,
                                onSelected = { idx -> climateActions.onSelectDriveMode(modes[idx]) },
                                tokens = tokens,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            // 弹性自适应高度调温步进条（兼容 1920x968 与 1920x1080 零挤压）
                            ThermostatCurveStepperBar(
                                tempC = climateState.driverTempC,
                                subtitle = buildAmbientSubtitle(climateState, cockpitSnapshot),
                                onMinus = {
                                    climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(15.5f))
                                },
                                onPlus = {
                                    climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(28.5f))
                                },
                                onCenterTap = { onOpenClimateDrawer?.invoke() },
                                tokens = tokens,
                                heroFontSizeSp = 48,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )

                            // 底部 3 颗清爽矢量图标磁贴
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(58.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                LiquidBentoTile(
                                    active = true,
                                    onClick = { climateActions.onSetFanSpeed((climateState.fanSpeed % 9) + 1) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                ) { fg, _ ->
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_xr_fan, tint = fg, size = 18.dp)
                                        Text(
                                            text = "${climateState.fanSpeed} 档",
                                            color = fg,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }

                                val ventLv = climateState.driverSeatVentLevel
                                LiquidBentoTile(
                                    active = ventLv > 0,
                                    onClick = { climateActions.onSetDriverSeatVent((ventLv + 1) % 4) },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                ) { fg, _ ->
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_xr_seat_vent, tint = fg, size = 18.dp)
                                        Text(
                                            text = if (ventLv > 0) "通风 $ventLv" else "通风",
                                            color = fg,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = onLaunchCar360,
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                ) { fg, _ ->
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_ms_crop_free, tint = fg, size = 18.dp)
                                        Text(
                                            text = "360",
                                            color = fg,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 下小卡：三态切换可视化车况小组件（能耗 / 胎压 / 音乐）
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
                            val titles = listOf("续航", "胎压", "音乐")
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = titles[subWidgetIdx],
                                    color = tokens.inkPrimary,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    modifier = Modifier.clickable(onClick = onOpenWidgetsPage),
                                )
                                XingruiSegmentedBar(
                                    options = listOf("能耗", "胎压", "音乐"),
                                    selectedIndex = subWidgetIdx,
                                    onSelected = { subWidgetIdx = it },
                                    tokens = tokens,
                                    compact = true,
                                    fillWidth = false,
                                )
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (subWidgetIdx) {
                                    0 -> SubWidgetRangeAndFuelBars(cockpitSnapshot, tokens)
                                    1 -> SubWidgetFourTires(cockpitSnapshot, tokens)
                                    else -> SubWidgetLiveSpectrum(cockpitSnapshot, tokens)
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
 * 清爽恒温调温步进条（Apple 蓝降温 / 暖红升温精致矢量圆键 + 极淡克制弧线，告别花哨大波浪）。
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
    heroFontSizeSp: Int = 42,
) {
    val norm = ((tempC - 15.5f) / 13.0f).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 18.dp),
    ) {
        // 极淡底纹曲线（克制低饱和，不抢主数字焦点）
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val peakY = h * (0.76f - norm * 0.36f)
            val curve = Path().apply {
                moveTo(w * 0.08f, h * 0.78f)
                cubicTo(w * 0.34f, h * 0.76f, w * 0.46f, peakY, w * 0.64f, peakY)
                cubicTo(w * 0.80f, peakY, w * 0.88f, h * 0.62f, w * 0.92f, h * 0.64f)
            }
            drawPath(
                path = curve,
                brush = XingruiDesignTokens.AccentBlueHorizontalBrush,
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                alpha = if (tokens.darkMode) 0.28f else 0.24f,
            )
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(if (tokens.darkMode) Color(0x38FFFFFF) else Color(0xCCFFFFFF))
                    .clickable(onClick = onMinus),
                contentAlignment = Alignment.Center,
            ) {
                LvIcon(icon = R.drawable.ic_xr_chevron_down, tint = tokens.coolArrow, size = 22.dp)
            }

            Column(
                modifier = Modifier.clickable(onClick = onCenterTap),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f°", tempC),
                    color = tokens.inkPrimary,
                    fontSize = heroFontSizeSp.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                    maxLines = 1,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = tokens.inkSecondary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(if (tokens.darkMode) Color(0x38FFFFFF) else Color(0xCCFFFFFF))
                    .clickable(onClick = onPlus),
                contentAlignment = Alignment.Center,
            ) {
                LvIcon(icon = R.drawable.ic_xr_chevron_up, tint = tokens.warmArrow, size = 22.dp)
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
                        style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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
                style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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
                        style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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
    val s = cockpit.liveSignals
    val demo = cockpit.isEmulatorDemo
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompactTireCard("左前轮", s.tirePressureFlKpa, s.tireTempFlC, 242f, 35, demo, tokens, Modifier.weight(1f))
            CompactTireCard("右前轮", s.tirePressureFrKpa, s.tireTempFrC, 240f, 36, demo, tokens, Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompactTireCard("左后轮", s.tirePressureRlKpa, s.tireTempRlC, 238f, 34, demo, tokens, Modifier.weight(1f))
            CompactTireCard("右后轮", s.tirePressureRrKpa, s.tireTempRrC, 240f, 34, demo, tokens, Modifier.weight(1f))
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
                style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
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

@Composable
private fun SubWidgetLiveSpectrum(
    cockpit: CockpitUiSnapshot,
    tokens: XingruiTokens,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.subtleFill)
            .padding(18.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFFF5E7E), Color(0xFFFA243C)),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                LvIcon(icon = R.drawable.ic_xr_music_note, tint = Color.White, size = 26.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "CarPlay 无损音频直通",
                    color = tokens.inkPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (cockpit.boomConfig.enabled) {
                        "空间音效 · ${cockpit.boomConfig.preset.displayName} (${String.format(Locale.US, "%.1f×", cockpit.boomConfig.gainLinear)})"
                    } else {
                        "原音直通 · 48kHz PCM"
                    },
                    color = tokens.inkSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        LiveSiriAudioSpectrumBars(
            active = cockpit.isMediaAudioPlaying,
            tokens = tokens,
            barCount = 20,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
        )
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
