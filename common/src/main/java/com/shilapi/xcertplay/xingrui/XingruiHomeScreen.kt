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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.SeatComfortPresetCapsule
import com.shilapi.xcertplay.xingrui.climate.buildSeatPresetSubtitle
import com.shilapi.xcertplay.xingrui.climate.resolvePrimaryAirflowIndex
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 基于屏幕长边物理像素归一化为 1440dp 车载视网膜画布（1920px 下 density = 1.333x），
 * 并全局注入具有真实 Regular(400) / Medium(500) / SemiBold(600) 字重的系统无衬线字体。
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
 * 多台已配对 iPhone 快切胶囊组。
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
            Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
        } else {
            Arrangement.spacedBy(10.dp)
        },
    ) {
        phones.forEach { item ->
            val highlighted = item.isActiveCarPlay || item.isPreferred
            LiquidBentoTile(
                active = highlighted,
                activeTone = XingruiTileTone.ACTIVE_GREEN,
                onClick = { onSelectPhone(item) },
                tokens = tokens,
                cornerRadius = 25.dp,
                modifier = Modifier.height(50.dp),
            ) { fg, _ ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (highlighted) tokens.iosSwitchGreen else tokens.inkMuted),
                    )
                    Text(
                        text = item.displayName,
                        color = fg,
                        fontSize = 20.sp,
                        fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 纯白冰霜液态玻璃无线连接首页（零胎压/油量/水温重复图卡，上车未连手机也可直接滑空调、开座椅冷暖、看记录仪回放）：
 * - 左卡：座舱空调滑动调温、滑动风量、吹窗/吹面/吹脚三段轨 + 座椅通风/座椅加热预设胶囊；
 * - 右卡：大字号无线 CarPlay 连接舞台 + 一键进入「记录仪与视频」/「设置」。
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
    climateActions: ClimateDrawerActions = ClimateDrawerActions(),
    cockpitSnapshot: CockpitUiSnapshot = CockpitUiSnapshot(),
    onOpenClimateDrawer: () -> Unit = {},
    onOpenDvrCenter: () -> Unit = onOpenSettings,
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

        val effectiveFan = if (climateState.hvacPowerOn) climateState.fanSpeed.coerceIn(0, 7) else 0
        val airflowIndex = resolvePrimaryAirflowIndex(climateState.fanDirection)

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

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(22.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // ==================== 左卡：座舱空调与座椅快捷面板（零仪表重复数据） ====================
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 38.dp,
                    modifier = Modifier
                        .weight(1.04f)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp, vertical = 28.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                XingruiGeelyShieldLogo(size = 30.dp, tint = tokens.accentBlue)
                                Text(
                                    text = "座舱空调",
                                    color = tokens.inkPrimary,
                                    fontSize = 31.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = clockText,
                                color = tokens.inkSecondary,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.Medium,
                                style = XingruiDesignTokens.TabularTextStyle,
                            )
                        }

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
                            height = 96.dp,
                            titleSize = 28.sp,
                            valueSize = 38.sp,
                            previewValueText = { f ->
                                val q = (((16.0f + f * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                String.format(Locale.US, "%.1f°", q)
                            },
                            leadingIcon = {
                                XingruiSfSunIcon(tint = XingruiDesignTokens.AccentSunAmber, size = 38.dp)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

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
                            height = 96.dp,
                            titleSize = 28.sp,
                            valueSize = 38.sp,
                            previewValueText = { f ->
                                val lvl = (f * 7f).roundToInt().coerceIn(0, 7)
                                if (lvl == 0) "已关" else "${lvl}档"
                            },
                            leadingIcon = {
                                XingruiSfFanIcon(
                                    tint = if (effectiveFan == 0) tokens.inkMuted else XingruiDesignTokens.AccentIceBlue,
                                    size = 38.dp,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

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
                            trackHeight = 96.dp,
                            trackPadding = 8.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) { idx, isSelected ->
                            val label = when (idx) {
                                0 -> "吹窗"
                                1 -> "吹面"
                                else -> "吹脚"
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                XingruiSfAirflowIcon(
                                    modeIndex = idx,
                                    tint = if (isSelected) XingruiDesignTokens.AccentCoolBlue else tokens.inkSecondary,
                                    size = 34.dp,
                                )
                                Text(
                                    text = label,
                                    color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
                                    fontSize = 25.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(126.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            val ventSub = buildSeatPresetSubtitle(
                                activeLevel = climateState.driverSeatVentLevel,
                                defaultLevel = climateState.defaultSeatVentLevel,
                                linkedTempC = climateState.defaultSeatVentTempC,
                                linkTemp = climateState.seatPresetLinkTempEnabled,
                            )
                            SeatComfortPresetCapsule(
                                title = "座椅通风",
                                subtitle = ventSub,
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
                                XingruiSfSeatVentIcon(tint = XingruiDesignTokens.AccentIceBlue, size = 42.dp)
                            }

                            val heatSub = buildSeatPresetSubtitle(
                                activeLevel = climateState.driverSeatHeatLevel,
                                defaultLevel = climateState.defaultSeatHeatLevel,
                                linkedTempC = climateState.defaultSeatHeatTempC,
                                linkTemp = climateState.seatPresetLinkTempEnabled,
                            )
                            SeatComfortPresetCapsule(
                                title = "座椅加热",
                                subtitle = heatSub,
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
                                XingruiSfSeatHeatIcon(tint = XingruiDesignTokens.AccentWarmOrange, size = 42.dp)
                            }
                        }
                    }
                }

                // ==================== 右卡：无线 CarPlay 连接舞台 + 记录仪回放与设置入口 ====================
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 38.dp,
                    modifier = Modifier
                        .weight(0.96f)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp, vertical = 28.dp),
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
                                        .size(11.dp)
                                        .clip(CircleShape)
                                        .background(if (mfiReady) tokens.iosSwitchGreen else tokens.warningAmber),
                                )
                                Text(
                                    text = "无线 CarPlay",
                                    color = tokens.inkPrimary,
                                    fontSize = 31.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }

                            LiquidBentoTile(
                                active = false,
                                onClick = onOpenSettings,
                                tokens = tokens,
                                cornerRadius = 25.dp,
                                modifier = Modifier.height(50.dp),
                            ) { fg, _ ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxHeight()
                                        .padding(horizontal = 22.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("设置", color = fg, fontSize = 21.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }

                        // 中央无线状态与配对手机快切
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            WirelessRippleOrb(ready = mfiReady, accent = tokens.accentBlue)

                            Text(
                                text = when {
                                    !mfiReady -> "待导入本地连接证书"
                                    statusText.isNotBlank() -> statusText
                                    else -> "正在等待 iPhone 自动连接"
                                },
                                color = tokens.inkPrimary,
                                fontSize = 27.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            Text(
                                text = if (!mfiReady) {
                                    "插入含证书的 U 盘后点下方按钮自动识别"
                                } else if (wireless) {
                                    "保持 iPhone 蓝牙与 Wi-Fi 开启，上车自动无感直连"
                                } else {
                                    "请通过数据线连接你的 iPhone"
                                },
                                color = tokens.inkSecondary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Normal,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                            )

                            if (pairedPhones.isNotEmpty()) {
                                PairedIphoneQuickSwitchRow(
                                    phones = pairedPhones,
                                    darkMode = darkMode,
                                    onSelectPhone = onSelectPairedPhone,
                                    centered = true,
                                )
                            }
                        }

                        // 底部 2×2 大圆角动作胶囊（重连/导入 + 记录仪与视频 + 原车桌面 + 退出 CarPlay）
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(68.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                LiquidBentoTile(
                                    active = true,
                                    onClick = onReconnect,
                                    tokens = tokens,
                                    cornerRadius = 34.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) { fg, _ ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = if (mfiReady) "立即连接" else "导入连接证书",
                                            color = fg,
                                            fontSize = 23.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = onOpenDvrCenter,
                                    tokens = tokens,
                                    cornerRadius = 34.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) { fg, _ ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "记录仪与视频",
                                            color = fg,
                                            fontSize = 23.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(62.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                LiquidBentoTile(
                                    active = false,
                                    onClick = onReturnCarHome,
                                    tokens = tokens,
                                    cornerRadius = 31.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) { fg, _ ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("原车桌面", color = fg, fontSize = 21.sp, fontWeight = FontWeight.Medium)
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = onOneClickRestoreExit,
                                    tokens = tokens,
                                    cornerRadius = 31.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) { _, _ ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "退出 CarPlay",
                                            color = tokens.dangerRed,
                                            fontSize = 21.sp,
                                            fontWeight = FontWeight.Medium,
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

@Composable
private fun WirelessRippleOrb(ready: Boolean, accent: Color) {
    val tint = if (ready) accent else XingruiDesignTokens.AccentSunAmber
    Canvas(modifier = Modifier.size(132.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension / 2f
        drawCircle(tint.copy(alpha = 0.08f), radius = r, center = c)
        drawCircle(tint.copy(alpha = 0.16f), radius = r * 0.72f, center = c)
        drawCircle(Color.White, radius = r * 0.46f, center = c)
        val st = Stroke(width = (r * 0.085f).coerceAtLeast(3f), cap = StrokeCap.Round)
        drawArc(
            color = tint,
            startAngle = 220f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = Offset(c.x - r * 0.24f, c.y - r * 0.20f),
            size = androidx.compose.ui.geometry.Size(r * 0.48f, r * 0.48f),
            style = st,
        )
        drawArc(
            color = tint,
            startAngle = 220f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = Offset(c.x - r * 0.14f, c.y - r * 0.10f),
            size = androidx.compose.ui.geometry.Size(r * 0.28f, r * 0.28f),
            style = st,
        )
        drawCircle(tint, radius = r * 0.055f, center = Offset(c.x, c.y + r * 0.12f))
    }
}
