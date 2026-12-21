package com.shilapi.xcertplay.xingrui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 基于屏幕长边物理像素归一化为 1600dp 车载视网膜画布，并全局注入类苹方/SF Pro 几何字体（MiSans 三字重 + 等宽数字）。
 */
@Composable
fun ProvideXingruiDensity(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dm = context.resources.displayMetrics
    val longEdgePx = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(960)
    val normalizedDensity = (longEdgePx / XingruiDesignTokens.BaseCanvasLongEdgeDp).coerceIn(0.75f, 3.0f)
    val xingruiDensity = remember(normalizedDensity) {
        Density(density = normalizedDensity, fontScale = 1f)
    }
    val baseStyle = LocalTextStyle.current
    val xingruiTextStyle = remember(baseStyle) {
        baseStyle.copy(fontFamily = XingruiDesignTokens.XingruiSansFamily)
    }
    CompositionLocalProvider(
        LocalDensity provides xingruiDensity,
        LocalTextStyle provides xingruiTextStyle,
        content = content,
    )
}

/**
 * 多台已配对 iPhone 快切胶囊组（苹果蓝激活态 + 在线圆点）。
 */
@Composable
fun PairedIphoneQuickSwitchRow(
    phones: List<PairedIphoneRegistry.PairedIphoneItem>,
    darkMode: Boolean,
    onSelectPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
) {
    if (phones.isEmpty()) return
    val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (centered) {
            Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        } else {
            Arrangement.spacedBy(8.dp)
        },
    ) {
        phones.forEach { item ->
            val highlighted = item.isActiveCarPlay || item.isPreferred
            LiquidBentoTile(
                active = highlighted,
                onClick = { onSelectPhone(item) },
                tokens = tokens,
                cornerRadius = 15.dp,
                modifier = Modifier.height(44.dp),
            ) { fg, _ ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (highlighted) Color.White else tokens.inkMuted),
                    )
                    Text(
                        text = item.displayName,
                        color = fg,
                        fontSize = 17.sp,
                        fontWeight = if (highlighted) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 极简无线 CarPlay 待机连接页（Apple HIG 纯白通透设计，零大面积死灰块、零空白冷场）：
 * - 左卡：环绕式无灰块 2025 款吉利星瑞·东方曜精绘车身 + 细引导线四轮胎压 + 极净底部指标分隔行；
 * - 右卡：柔和无线 CarPlay 视觉舞台（同心信号波纹 + iPhone 图标 + 连接步骤指引）+ 已配对设备与操作键。
 */
@Composable
fun XingruiHomeScreen(
    darkMode: Boolean,
    statusText: String = "",
    wireless: Boolean = true,
    mfiReady: Boolean = true,
    onReconnect: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onToggleAppearance: () -> Unit = {},
    onReturnCarHome: () -> Unit = {},
    onOneClickRestoreExit: () -> Unit = {},
    modifier: Modifier = Modifier,
    climateState: ClimateCockpitState = ClimateCockpitState(),
    cockpitSnapshot: CockpitUiSnapshot = CockpitUiSnapshot(),
    onOpenClimateDrawer: () -> Unit = {},
    pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit = {},
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var clockText by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.US).format(Date())) }
        LaunchedEffect(Unit) {
            while (true) {
                clockText = SimpleDateFormat("HH:mm", Locale.US).format(Date())
                delay(15_000L)
            }
        }

        Box(
            modifier = modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Final)
                            ev.changes.forEach { it.consume() }
                        }
                    }
                },
        ) {
            XingruiLiquidAmbientBackdrop(tokens = tokens)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // 1) 轻量顶部状态栏
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        XingruiGeelyShieldLogo(size = 28.dp, tint = tokens.accentBlue)
                        Text(
                            text = "星瑞 CarPlay",
                            color = tokens.inkPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = clockText,
                            color = tokens.inkSecondary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = XingruiDesignTokens.TabularTextStyle,
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiquidGlassShell(
                            tokens = tokens,
                            cornerRadius = 999.dp,
                            modifier = Modifier
                                .height(48.dp)
                                .clickable(onClick = onOpenClimateDrawer),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LvIcon(icon = R.drawable.ic_xr_fan, tint = tokens.accentBlue, size = 19.dp)
                                Text(
                                    text = String.format(Locale.US, "车控 · %.1f°", climateState.driverTempC),
                                    color = tokens.inkPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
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
                                .clickable(onClick = onOpenSettings),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                LvIcon(icon = R.drawable.ic_ms_settings, tint = tokens.inkPrimary, size = 19.dp)
                                Text(
                                    text = "设置",
                                    color = tokens.inkPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                // 2) 中央双卡：左星瑞环绕式车况（零灰块）+ 右无线 CarPlay 连接视觉中心
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    val sig = cockpitSnapshot.liveSignals
                    val isDemo = cockpitSnapshot.isEmulatorDemo
                    val rangeKm = sig.estimatedRangeKm() ?: if (isDemo) 490 else null
                    val fuelPct = sig.fuelPercent() ?: if (isDemo) 68 else null
                    val oilDisp = VehicleTelemetryDisplay.evaluateOil(sig.oilTempC, isDemo)
                    val battDisp = VehicleTelemetryDisplay.evaluateBattery(sig.batteryVoltageV, isDemo)

                    // 左卡：星瑞·东方曜环绕式胎压 + 极净底部 3 指标行（零灰色套娃块）
                    LiquidGlassShell(
                        tokens = tokens,
                        modifier = Modifier
                            .weight(1.06f)
                            .fillMaxHeight(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 28.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "星瑞 · 东方曜",
                                        color = tokens.inkPrimary,
                                        fontSize = 25.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "实时胎压与整车状态",
                                        color = tokens.inkMuted,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (cockpitSnapshot.anyDoorOrTrunkOpen) tokens.dangerSoftBg
                                            else tokens.accentBlueSoft,
                                        )
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (cockpitSnapshot.anyDoorOrTrunkOpen) tokens.dangerRed
                                                else tokens.iosSwitchGreen,
                                            ),
                                    )
                                    Text(
                                        text = VehicleTelemetryDisplay.evaluateBodyClosureLabel(climateState, cockpitSnapshot),
                                        color = if (cockpitSnapshot.anyDoorOrTrunkOpen) tokens.dangerRed else tokens.accentBlue,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            XingruiTireCarDiagram(
                                cockpit = cockpitSnapshot,
                                tokens = tokens,
                                compact = false,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                            )

                            // 极净无灰底底部指标行（纯发丝分割线）
                            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(tokens.hairline),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CleanTelemetryItem(
                                        label = "表显续航",
                                        value = if (rangeKm != null) "$rangeKm km" else "—",
                                        sub = if (fuelPct != null) "余油 $fuelPct%" else "待同步",
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box(Modifier.width(1.dp).height(42.dp).background(tokens.hairline))
                                    CleanTelemetryItem(
                                        label = "发动机水温",
                                        value = oilDisp.valueText,
                                        sub = oilDisp.statusText,
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f).padding(start = 22.dp),
                                    )
                                    Box(Modifier.width(1.dp).height(42.dp).background(tokens.hairline))
                                    CleanTelemetryItem(
                                        label = "12V 电瓶",
                                        value = battDisp.valueText,
                                        sub = battDisp.statusText,
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f).padding(start = 22.dp),
                                    )
                                }
                            }
                        }
                    }

                    // 右卡：无线 CarPlay 视觉连接中心（饱满精致，消除空白冷场）
                    LiquidGlassShell(
                        tokens = tokens,
                        modifier = Modifier
                            .weight(0.94f)
                            .fillMaxHeight(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 28.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(if (mfiReady) tokens.iosSwitchGreen else tokens.warningAmber),
                                    )
                                    Text(
                                        text = if (wireless) "无线 CarPlay" else "有线 CarPlay",
                                        color = tokens.inkPrimary,
                                        fontSize = 25.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(
                                    text = if (mfiReady) "等待连接" else "待导入证书",
                                    color = if (mfiReady) tokens.accentBlue else tokens.warningAmber,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            // 中央精致无线连接视觉舞台（同心淡光环 + iPhone 矢量轮廓 + 状态说明）
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
                            ) {
                                WirelessCarPlayVisualBeacon(
                                    ready = mfiReady,
                                    tokens = tokens,
                                    modifier = Modifier.size(168.dp),
                                )

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = if (mfiReady) "上车自动连接你的 iPhone" else "首次使用需导入本地连接证书",
                                        color = tokens.inkPrimary,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = when {
                                            !mfiReady -> "插入含证书的 U 盘，点击下方按钮一键自动识别导入"
                                            statusText.isNotBlank() -> statusText
                                            else -> "请保持 iPhone 蓝牙与 Wi-Fi 开启，系统将自动拉起 CarPlay"
                                        },
                                        color = tokens.inkSecondary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                if (pairedPhones.isNotEmpty()) {
                                    PairedIphoneQuickSwitchRow(
                                        phones = pairedPhones,
                                        darkMode = darkMode,
                                        onSelectPhone = onSelectPairedPhone,
                                        centered = true,
                                    )
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(62.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiquidBentoTile(
                                        active = true,
                                        onClick = if (mfiReady) onReconnect else onOpenSettings,
                                        tokens = tokens,
                                        cornerRadius = 18.dp,
                                        modifier = Modifier
                                            .weight(1.15f)
                                            .fillMaxHeight(),
                                    ) { fg, _ ->
                                        Row(
                                            modifier = Modifier.fillMaxSize(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                        ) {
                                            LvIcon(icon = R.drawable.ic_ms_wifi, tint = fg, size = 21.dp)
                                            Text(
                                                text = if (mfiReady) "重新连接 CarPlay" else "前往配置证书",
                                                color = fg,
                                                fontSize = 19.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }

                                    LiquidBentoTile(
                                        active = false,
                                        onClick = onOpenClimateDrawer,
                                        tokens = tokens,
                                        cornerRadius = 18.dp,
                                        modifier = Modifier
                                            .weight(0.85f)
                                            .fillMaxHeight(),
                                    ) { fg, _ ->
                                        Row(
                                            modifier = Modifier.fillMaxSize(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                        ) {
                                            XingruiGeelyShieldLogo(size = 20.dp, tint = tokens.accentBlue)
                                            Text(
                                                text = "快捷车控",
                                                color = fg,
                                                fontSize = 19.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LiquidBentoTile(
                                        active = false,
                                        onClick = onReturnCarHome,
                                        tokens = tokens,
                                        cornerRadius = 16.dp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight(),
                                    ) { fg, _ ->
                                        Row(
                                            modifier = Modifier.fillMaxSize(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                        ) {
                                            LvIcon(icon = R.drawable.ic_ms_directions_car, tint = fg, size = 18.dp)
                                            Text("原车桌面", color = fg, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(tokens.dangerSoftBg)
                                            .clickable(onClick = onOneClickRestoreExit),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            LvIcon(icon = R.drawable.ic_ms_power_settings_new, tint = tokens.dangerRed, size = 18.dp)
                                            Text(
                                                text = "退出 CarPlay",
                                                color = tokens.dangerRed,
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.Bold,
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
    }
}

/**
 * 苹果 CarPlay Ultra / 保时捷仪表风环绕式无灰块星瑞胎压图：
 * - 彻底取消 4 块大面积死灰矩形，以放大居中的 2025 星瑞·东方曜车身为视觉核心；
 * - 四组无框紧凑读数分列两侧，配极细腻引导线与彩色圆点直指四个车轮位置。
 */
@Composable
internal fun XingruiTireCarDiagram(
    cockpit: CockpitUiSnapshot,
    tokens: XingruiTokens,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val s = cockpit.liveSignals
    val demo = cockpit.isEmulatorDemo
    val fl = VehicleTelemetryDisplay.evaluateTire(s.tirePressureFlKpa, s.tireTempFlC, 242f, 35, demo)
    val fr = VehicleTelemetryDisplay.evaluateTire(s.tirePressureFrKpa, s.tireTempFrC, 240f, 36, demo)
    val rl = VehicleTelemetryDisplay.evaluateTire(s.tirePressureRlKpa, s.tireTempRlC, 238f, 34, demo)
    val rr = VehicleTelemetryDisplay.evaluateTire(s.tirePressureRrKpa, s.tireTempRrC, 240f, 34, demo)

    fun dotColor(sev: Int): Color = when (sev) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.accentBlue
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // 底层柔和冰川光晕 + 四轮极细引导线与端点（单帧 Canvas，零性能开销）
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val glowRadius = size.minDimension * 0.48f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        tokens.accentBlue.copy(alpha = if (tokens.darkMode) 0.16f else 0.10f),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = glowRadius,
                ),
                radius = glowRadius,
                center = Offset(cx, cy),
            )

            val carHalfW = if (compact) 56.dp.toPx() else 104.dp.toPx()
            val carHalfH = carHalfW / 0.43f
            val wheelYTop = cy - carHalfH * 0.52f
            val wheelYBot = cy + carHalfH * 0.48f
            val lineW = 1.25.dp.toPx()
            val dotR = if (compact) 3.5.dp.toPx() else 4.5.dp.toPx()
            // 引导线严格收在车身外缘到文字区留白带之间，数学上保证与 bar/数字 0 相交
            val reach = if (compact) 11.dp.toPx() else 20.dp.toPx()

            fun drawWheelLeader(isLeft: Boolean, wheelY: Float, sev: Int) {
                val c = dotColor(sev)
                val wheelX = if (isLeft) cx - carHalfW * 0.84f else cx + carHalfW * 0.84f
                val outerX = if (isLeft) wheelX - reach else wheelX + reach
                drawLine(
                    color = c.copy(alpha = 0.42f),
                    start = Offset(outerX, wheelY),
                    end = Offset(wheelX, wheelY),
                    strokeWidth = lineW,
                    cap = StrokeCap.Round,
                )
                drawCircle(color = c, radius = dotR, center = Offset(wheelX, wheelY))
            }

            drawWheelLeader(isLeft = true, wheelY = wheelYTop, sev = fl.severity)
            drawWheelLeader(isLeft = false, wheelY = wheelYTop, sev = fr.severity)
            drawWheelLeader(isLeft = true, wheelY = wheelYBot, sev = rl.severity)
            drawWheelLeader(isLeft = false, wheelY = wheelYBot, sev = rr.severity)
        }

        // 中央星瑞·东方曜车身主角
        TopDownSedanSilhouette(
            tokens = tokens,
            modifier = Modifier
                .width(if (compact) 112.dp else 208.dp)
                .aspectRatio(0.43f),
        )

        // 左右四组极净无灰底胎压读数（外移至 carHalfW + reach + 16dp 安全区外，彻底避免压线）
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(end = if (compact) 74.dp else 138.dp),
                verticalArrangement = Arrangement.SpaceAround,
                horizontalAlignment = Alignment.End,
            ) {
                FloatingTireReadout("左前", fl, alignEnd = true, compact = compact, tokens = tokens)
                FloatingTireReadout("左后", rl, alignEnd = true, compact = compact, tokens = tokens)
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = if (compact) 74.dp else 138.dp),
                verticalArrangement = Arrangement.SpaceAround,
                horizontalAlignment = Alignment.Start,
            ) {
                FloatingTireReadout("右前", fr, alignEnd = false, compact = compact, tokens = tokens)
                FloatingTireReadout("右后", rr, alignEnd = false, compact = compact, tokens = tokens)
            }
        }
    }
}

@Composable
private fun FloatingTireReadout(
    wheelName: String,
    disp: TelemetryMetricDisplay,
    alignEnd: Boolean,
    compact: Boolean,
    tokens: XingruiTokens,
) {
    val statusColor = when (disp.severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.inkSecondary
    }
    val dotColor = when (disp.severity) {
        2 -> tokens.dangerRed
        1 -> tokens.warningAmber
        else -> tokens.iosSwitchGreen
    }
    Column(
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!alignEnd) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
            }
            Text(
                text = wheelName,
                color = tokens.inkSecondary,
                fontSize = if (compact) 14.sp else 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            if (alignEnd) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
            }
        }
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = disp.valueText,
                color = tokens.inkPrimary,
                fontSize = if (compact) 26.sp else 36.sp,
                fontWeight = FontWeight.Bold,
                style = XingruiDesignTokens.TabularTextStyle,
                maxLines = 1,
            )
            Text(
                text = "bar",
                color = tokens.inkMuted,
                fontSize = if (compact) 13.sp else 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(bottom = if (compact) 3.dp else 5.dp),
            )
        }
        Text(
            text = disp.statusText,
            color = statusColor,
            fontSize = if (compact) 13.sp else 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun CleanTelemetryItem(
    label: String,
    value: String,
    sub: String,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = tokens.inkSecondary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(sub, color = tokens.accentBlue, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Text(
            text = value,
            color = tokens.inkPrimary,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            style = XingruiDesignTokens.TabularTextStyle,
            maxLines = 1,
        )
    }
}

/**
 * 无线 CarPlay 连接视觉信标（柔和同心信号光环 + 极简 iPhone 图标，0 动画循环、零 GPU 负担）。
 */
@Composable
private fun WirelessCarPlayVisualBeacon(
    ready: Boolean,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val ringColor = if (ready) tokens.accentBlue else tokens.warningAmber
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val rMax = size.minDimension / 2f
            drawCircle(color = ringColor.copy(alpha = 0.06f), radius = rMax, center = Offset(cx, cy))
            drawCircle(color = ringColor.copy(alpha = 0.11f), radius = rMax * 0.72f, center = Offset(cx, cy))
            drawCircle(color = ringColor.copy(alpha = 0.18f), radius = rMax * 0.46f, center = Offset(cx, cy))

            // 中央极简苹果风 iPhone 圆角轮廓
            val pw = size.minDimension * 0.24f
            val ph = pw * 1.82f
            val left = cx - pw / 2f
            val top = cy - ph / 2f
            drawRoundRect(
                color = if (tokens.darkMode) Color(0xFF1F2A48) else Color.White,
                topLeft = Offset(left, top),
                size = Size(pw, ph),
                cornerRadius = CornerRadius(pw * 0.24f, pw * 0.24f),
            )
            drawRoundRect(
                color = ringColor,
                topLeft = Offset(left, top),
                size = Size(pw, ph),
                cornerRadius = CornerRadius(pw * 0.24f, pw * 0.24f),
                style = Stroke(width = 2.4.dp.toPx()),
            )
            // 灵动岛微胶囊
            drawRoundRect(
                color = ringColor.copy(alpha = 0.75f),
                topLeft = Offset(cx - pw * 0.18f, top + ph * 0.10f),
                size = Size(pw * 0.36f, ph * 0.055f),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            )
        }
    }
}

/**
 * 25 款吉利星瑞·东方曜（1.5TD 昆仑版）专属俯视精绘车身轮廓：
 * 还原宽体低趴轿跑比例、直瀑盾形前格栅高光、三段式脉冲 LED 日行灯、修长隆起机盖筋线、全景天幕溜背与贯穿式尾灯。
 */
@Composable
internal fun TopDownSedanSilhouette(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyTop = if (tokens.darkMode) Color(0xFFEAF1FD) else Color(0xFFFFFFFF)
        val bodyMid = if (tokens.darkMode) Color(0xFFC8D5EA) else Color(0xFFEEF3FA)
        val bodyBottom = if (tokens.darkMode) Color(0xFFB3C3DD) else Color(0xFFDFE8F5)
        val glassTop = Color(0xFF222D45)
        val glassBottom = Color(0xFF0E1422)
        val wheelColor = if (tokens.darkMode) Color(0xFF3E4963) else Color(0xFF2E384E)
        val shadowColor = if (tokens.darkMode) Color(0x55000000) else Color(0x1C14223B)

        // 地面宽体投影
        drawRoundRect(
            color = shadowColor,
            topLeft = Offset(w * 0.10f, h * 0.03f),
            size = Size(w * 0.80f, h * 0.95f),
            cornerRadius = CornerRadius(w * 0.36f, w * 0.36f),
        )

        // 四轮（宽胎微露轮拱）
        val wheelW = w * 0.085f
        val wheelH = h * 0.155f
        val wr = CornerRadius(wheelW / 2f, wheelW / 2f)
        drawRoundRect(wheelColor, Offset(w * 0.09f, h * 0.16f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.825f, h * 0.16f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.09f, h * 0.675f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.825f, h * 0.675f), Size(wheelW, wheelH), wr)

        // 流线外后视镜
        val leftMirror = Path().apply {
            moveTo(w * 0.16f, h * 0.305f)
            lineTo(w * 0.03f, h * 0.33f)
            quadraticTo(w * 0.025f, h * 0.36f, w * 0.08f, h * 0.37f)
            lineTo(w * 0.17f, h * 0.355f)
            close()
        }
        val rightMirror = Path().apply {
            moveTo(w * 0.84f, h * 0.305f)
            lineTo(w * 0.97f, h * 0.33f)
            quadraticTo(w * 0.975f, h * 0.36f, w * 0.92f, h * 0.37f)
            lineTo(w * 0.83f, h * 0.355f)
            close()
        }
        drawPath(leftMirror, color = bodyTop)
        drawPath(rightMirror, color = bodyTop)

        // 星瑞东方曜修长宽体轿跑车身
        val bodyPath = Path().apply {
            moveTo(w * 0.50f, h * 0.02f)
            cubicTo(w * 0.74f, h * 0.02f, w * 0.84f, h * 0.08f, w * 0.855f, h * 0.21f)
            cubicTo(w * 0.865f, h * 0.38f, w * 0.845f, h * 0.56f, w * 0.865f, h * 0.74f)
            cubicTo(w * 0.86f, h * 0.88f, w * 0.77f, h * 0.965f, w * 0.50f, h * 0.975f)
            cubicTo(w * 0.23f, h * 0.965f, w * 0.14f, h * 0.88f, w * 0.135f, h * 0.74f)
            cubicTo(w * 0.155f, h * 0.56f, w * 0.135f, h * 0.38f, w * 0.145f, h * 0.21f)
            cubicTo(w * 0.16f, h * 0.08f, w * 0.26f, h * 0.02f, w * 0.50f, h * 0.02f)
            close()
        }
        drawPath(bodyPath, brush = Brush.verticalGradient(listOf(bodyTop, bodyMid, bodyBottom)))
        drawPath(
            bodyPath,
            color = tokens.inkSecondary.copy(alpha = 0.24f),
            style = Stroke(width = 1.4.dp.toPx()),
        )

        // 直瀑盾形前格栅 + 银色吉利盾标
        val grille = Path().apply {
            moveTo(w * 0.34f, h * 0.032f)
            quadraticTo(w * 0.50f, h * 0.022f, w * 0.66f, h * 0.032f)
            lineTo(w * 0.63f, h * 0.056f)
            quadraticTo(w * 0.50f, h * 0.050f, w * 0.37f, h * 0.056f)
            close()
        }
        drawPath(grille, color = Color(0xFF2B354C).copy(alpha = 0.72f))
        drawCircle(color = Color(0xFFEAF2FF), radius = w * 0.024f, center = Offset(w * 0.50f, h * 0.045f))

        // 三段式脉冲 LED 日行灯
        val drlColor = Color(0xFF3A9BFF)
        drawLine(drlColor, Offset(w * 0.21f, h * 0.082f), Offset(w * 0.34f, h * 0.062f), 2.4.dp.toPx(), StrokeCap.Round)
        drawLine(drlColor, Offset(w * 0.66f, h * 0.062f), Offset(w * 0.79f, h * 0.082f), 2.4.dp.toPx(), StrokeCap.Round)

        // 引擎盖四道立体筋线
        val ridgeColor = tokens.inkSecondary.copy(alpha = 0.15f)
        drawLine(ridgeColor, Offset(w * 0.36f, h * 0.08f), Offset(w * 0.32f, h * 0.27f), 1.2.dp.toPx(), StrokeCap.Round)
        drawLine(ridgeColor, Offset(w * 0.64f, h * 0.08f), Offset(w * 0.68f, h * 0.27f), 1.2.dp.toPx(), StrokeCap.Round)
        drawLine(ridgeColor, Offset(w * 0.24f, h * 0.13f), Offset(w * 0.22f, h * 0.29f), 1.0.dp.toPx(), StrokeCap.Round)
        drawLine(ridgeColor, Offset(w * 0.76f, h * 0.13f), Offset(w * 0.78f, h * 0.29f), 1.0.dp.toPx(), StrokeCap.Round)

        // 大倾角前挡风玻璃
        val windshield = Path().apply {
            moveTo(w * 0.22f, h * 0.30f)
            quadraticTo(w * 0.50f, h * 0.235f, w * 0.78f, h * 0.30f)
            lineTo(w * 0.72f, h * 0.44f)
            quadraticTo(w * 0.50f, h * 0.405f, w * 0.28f, h * 0.44f)
            close()
        }
        drawPath(windshield, brush = Brush.verticalGradient(listOf(glassTop, glassBottom)))

        // 全景天窗
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(Color(0xFF1D2840), Color(0xFF111829))),
            topLeft = Offset(w * 0.27f, h * 0.46f),
            size = Size(w * 0.46f, h * 0.25f),
            cornerRadius = CornerRadius(w * 0.07f, w * 0.07f),
        )
        drawLine(
            color = Color.White.copy(alpha = 0.14f),
            start = Offset(w * 0.32f, h * 0.49f),
            end = Offset(w * 0.64f, h * 0.56f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )

        // 溜背式后风挡
        val rearGlass = Path().apply {
            moveTo(w * 0.28f, h * 0.73f)
            quadraticTo(w * 0.50f, h * 0.75f, w * 0.72f, h * 0.73f)
            lineTo(w * 0.76f, h * 0.855f)
            quadraticTo(w * 0.50f, h * 0.895f, w * 0.24f, h * 0.855f)
            close()
        }
        drawPath(rearGlass, brush = Brush.verticalGradient(listOf(glassBottom, glassTop)))

        // 贯穿式展翼尾灯
        val tailPath = Path().apply {
            moveTo(w * 0.21f, h * 0.915f)
            lineTo(w * 0.33f, h * 0.932f)
            lineTo(w * 0.67f, h * 0.932f)
            lineTo(w * 0.79f, h * 0.915f)
        }
        drawPath(
            path = tailPath,
            color = Color(0xFFFF3B30),
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}
