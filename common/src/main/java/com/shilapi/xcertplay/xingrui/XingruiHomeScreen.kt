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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.DefogPreset
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 基于屏幕长边物理像素归一化为 1920dp 标准车载画布：
 * 确保在 1920×1080 与 1920×968（不论系统 DPI 为 160 / 240 / 320）下 1dp 精确对应 1px 设计标尺。
 */
@Composable
fun ProvideXingruiDensity(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dm = context.resources.displayMetrics
    val longEdgePx = maxOf(dm.widthPixels, dm.heightPixels).coerceAtLeast(960)
    val normalizedDensity = (longEdgePx / 1920f).coerceIn(0.55f, 3.0f)
    val xingruiDensity = remember(normalizedDensity) {
        Density(density = normalizedDensity, fontScale = 1f)
    }
    CompositionLocalProvider(LocalDensity provides xingruiDensity, content = content)
}

/**
 * 多台已配对 iPhone 快切胶囊组（纯白瓷感激活态 + 在线翠绿圆点）。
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
                onClick = { onSelectPhone(item) },
                tokens = tokens,
                cornerRadius = 16.dp,
                modifier = Modifier.height(48.dp),
            ) { fg, _ ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 16.dp),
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
                        fontSize = 19.sp,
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
 * L3 星瑞原生液态玻璃主视图（全系统零顶栏 + 左侧 112dp 统一垂直导航轨）：
 * 承载「座舱控制（完整双区空调与车控）」与「车况小组件（2×2 动态可视化大卡）」双页无缝切换。
 */
@Composable
fun XingruiHomeScreen(
    darkMode: Boolean,
    currentPage: XingruiPrimaryPage = XingruiPrimaryPage.CABIN,
    onSelectPage: (XingruiPrimaryPage) -> Unit = {},
    statusText: String = "",
    wireless: Boolean = true,
    mfiReady: Boolean = true,
    onReconnect: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenDisplaySettings: () -> Unit = onOpenSettings,
    onOpenDvrSettings: () -> Unit = onOpenSettings,
    onLaunch360: () -> Unit = {},
    onToggleAppearance: () -> Unit = {},
    onToggleSpatialAudio: () -> Unit = {},
    onOneClickRestoreExit: () -> Unit = {},
    modifier: Modifier = Modifier,
    climateState: ClimateCockpitState = ClimateCockpitState(),
    climateActions: ClimateDrawerActions = ClimateDrawerActions(),
    cockpitSnapshot: CockpitUiSnapshot = CockpitUiSnapshot(),
    climateSummaryText: String? = null,
    onOpenClimateDrawer: () -> Unit = {},
    pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit = {},
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }

        Box(
            modifier = modifier
                .fillMaxSize()
                // 吞掉一切未被内部控件消费的指针事件，彻底杜绝原生座舱/小组件空白处触摸穿透至后台 CarPlay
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

            // 1) 左侧 112dp 固定导航轨（left=18, top=18, bottom=18）
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = 18.dp, top = 18.dp, bottom = 18.dp),
            ) {
                XingruiLeftNavigationRail(
                    currentPage = currentPage,
                    onSelectPage = { target ->
                        if (target == XingruiPrimaryPage.SETTINGS) {
                            onOpenSettings()
                        } else {
                            onSelectPage(target)
                        }
                    },
                    driverTempText = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                    onToggleQuickPopover = onOpenClimateDrawer,
                    onToggleAppearance = onToggleAppearance,
                    tokens = tokens,
                )
            }

            // 2) 右侧主舞台（left=148, right=18, top=18, bottom=18，四边严格 18dp 齐平，零顶栏！）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 148.dp, end = 18.dp, top = 18.dp, bottom = 18.dp),
            ) {
                when (currentPage) {
                    XingruiPrimaryPage.WIDGETS -> {
                        XingruiWidgetsBentoPage(
                            climateState = climateState,
                            climateActions = climateActions,
                            cockpitSnapshot = cockpitSnapshot,
                            statusText = statusText,
                            mfiReady = mfiReady,
                            pairedPhones = pairedPhones,
                            onSelectPairedPhone = onSelectPairedPhone,
                            onReconnect = onReconnect,
                            onLaunch360 = onLaunch360,
                            onOpenClimateDrawer = onOpenClimateDrawer,
                            tokens = tokens,
                        )
                    }
                    else -> {
                        XingruiFullCabinPage(
                            climateState = climateState,
                            climateActions = climateActions,
                            cockpitSnapshot = cockpitSnapshot,
                            statusText = statusText,
                            mfiReady = mfiReady,
                            pairedPhones = pairedPhones,
                            onSelectPairedPhone = onSelectPairedPhone,
                            onReconnect = onReconnect,
                            onOpenDisplaySettings = onOpenDisplaySettings,
                            onOpenDvrSettings = onOpenDvrSettings,
                            onLaunch360 = onLaunch360,
                            onToggleSpatialAudio = onToggleSpatialAudio,
                            tokens = tokens,
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================================
// 视图 A：完整双区座舱控制页（主驾 + 出风与除雾 + 副驾 + 底部驾驶模式与 6 键快捷栏）
// =========================================================================================

@Composable
private fun XingruiFullCabinPage(
    climateState: ClimateCockpitState,
    climateActions: ClimateDrawerActions,
    cockpitSnapshot: CockpitUiSnapshot,
    statusText: String,
    mfiReady: Boolean,
    pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem>,
    onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit,
    onReconnect: () -> Unit,
    onOpenDisplaySettings: () -> Unit,
    onOpenDvrSettings: () -> Unit,
    onLaunch360: () -> Unit,
    onToggleSpatialAudio: () -> Unit,
    tokens: XingruiTokens,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 上半三列双区空调与座椅大卡
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1) 主驾卡
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1.08f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val ventSummary = buildVentComboLabel(climateState)
                    val acPrefix = if (climateState.acEnabled) "A/C 制冷" else "自然通风"
                    CardHeaderRow(
                        title = "主驾",
                        meta = "$acPrefix · $ventSummary",
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val drvTempFrac = (0.14f + ((climateState.driverTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                        LiquidVerticalPillarSlider(
                            fraction = drvTempFrac,
                            centerText = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                            subIconText = null,
                            showTicks = true,
                            warmTopArrow = true,
                            onStepUp = { climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(28.5f)) },
                            onStepDown = { climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(15.5f)) },
                            onDragFraction = { r ->
                                val q = (((15.5f + r * 13.0f) * 2f).roundToInt() / 2f).coerceIn(15.5f, 28.5f)
                                climateActions.onSetDriverTemp(q)
                            },
                            tokens = tokens,
                            modifier = Modifier
                                .width(136.dp)
                                .fillMaxHeight(),
                        )

                        val fanFrac = (0.14f + ((climateState.fanSpeed - 1) / 8f) * 0.82f).coerceIn(0.14f, 0.96f)
                        LiquidVerticalPillarSlider(
                            fraction = fanFrac,
                            centerText = "${climateState.fanSpeed} 档",
                            subIconText = "❋",
                            showTicks = false,
                            warmTopArrow = false,
                            onStepUp = { climateActions.onSetFanSpeed((climateState.fanSpeed + 1).coerceAtMost(9)) },
                            onStepDown = { climateActions.onSetFanSpeed((climateState.fanSpeed - 1).coerceAtLeast(1)) },
                            onDragFraction = { r ->
                                val lv = (1 + (r * 8f).roundToInt()).coerceIn(1, 9)
                                climateActions.onSetFanSpeed(lv)
                            },
                            tokens = tokens,
                            modifier = Modifier
                                .width(118.dp)
                                .fillMaxHeight(),
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val ventL = climateState.driverSeatVentLevel
                            CabinWideActionTile(
                                glyph = "❖",
                                title = "主驾通风",
                                stateText = if (ventL > 0) "$ventL 档" else "关",
                                active = ventL > 0,
                                onClick = { climateActions.onSetDriverSeatVent((ventL + 1) % 4) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            // 25 款昆仑版实车 003355 探针证实座椅加热走 VHAL 0x1540050B 为 0..2 档
                            val heatL = climateState.driverSeatHeatLevel
                            CabinWideActionTile(
                                glyph = "♨",
                                title = "主驾加热",
                                stateText = if (heatL > 0) "$heatL 档" else "关",
                                active = heatL > 0,
                                onClick = { climateActions.onSetDriverSeatHeat((heatL + 1) % 3) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            val innerOn = climateState.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                            CabinWideActionTile(
                                glyph = "⟳",
                                title = "车内循环",
                                stateText = if (innerOn) "开" else "关",
                                active = innerOn,
                                onClick = {
                                    val next = if (innerOn) {
                                        XingruiVehicleActuator.RecirculationMode.OUTER
                                    } else {
                                        XingruiVehicleActuator.RecirculationMode.INNER
                                    }
                                    climateActions.onSetRecirculation(next)
                                },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 2) 出风与除雾卡
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1.02f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CardHeaderRow(
                        title = "出风与除雾",
                        meta = buildVentComboLabel(climateState),
                        tokens = tokens,
                    )

                    // 4 颗同心圆角出风口键（多选叠加 + 自动配风）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(94.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CabinVentSquareTile(
                            glyph = "⇪",
                            label = "吹窗",
                            active = climateState.hasWindshieldVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(4) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            glyph = "⇉",
                            label = "吹面",
                            active = climateState.hasFaceVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(1) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            glyph = "⇘",
                            label = "吹脚",
                            active = climateState.hasFootVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(2) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            glyph = "❋",
                            label = "自动",
                            active = false,
                            onClick = { climateActions.onSetFanDirection(XingruiVehicleActuator.FanDirection.FACE_FOOT) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // 恒温气流动态贝塞尔曲线展示条
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(tokens.subtleFill)
                            .padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("恒温气流", color = tokens.inkSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        val norm = ((climateState.driverTempC - 15.5f) / 13.0f).coerceIn(0f, 1f)
                        Canvas(modifier = Modifier.weight(1f).height(30.dp)) {
                            val w = size.width
                            val h = size.height
                            val peakY = h * (0.78f - norm * 0.56f)
                            val p = Path().apply {
                                moveTo(0f, h * 0.78f)
                                cubicTo(w * 0.34f, h * 0.72f, w * 0.48f, peakY, w * 0.68f, peakY)
                                cubicTo(w * 0.84f, peakY, w * 0.92f, h * 0.50f, w, h * 0.52f)
                            }
                            drawPath(
                                path = p,
                                brush = XingruiDesignTokens.SiriHorizontalBrush,
                                style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                        Text(
                            text = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                            color = tokens.inkPrimary,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                        )
                    }

                    // 下半 2x2 除雾与制冷同步矩阵
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val frontDefogOn = climateState.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                            CabinWideActionTile(
                                glyph = "⇪",
                                title = "前挡除雾",
                                stateText = if (frontDefogOn) "开" else "关",
                                active = frontDefogOn,
                                onClick = { climateActions.onToggleFrontDefog() },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                            val warmDefogOn = climateState.activeDefogPreset == DefogPreset.WARM_GLASS_DEFOG
                            CabinWideActionTile(
                                glyph = "♨",
                                title = "暖风吹窗",
                                stateText = if (warmDefogOn) "开" else "关",
                                active = warmDefogOn,
                                onClick = { climateActions.onActivateWarmGlassDefog() },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CabinWideActionTile(
                                glyph = "✻",
                                title = "A/C 制冷",
                                stateText = if (climateState.acEnabled) "开" else "关",
                                active = climateState.acEnabled,
                                onClick = { climateActions.onToggleAc(!climateState.acEnabled) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                            CabinWideActionTile(
                                glyph = "⇄",
                                title = "双区同步",
                                stateText = if (climateState.dualZoneSync) "开" else "关",
                                active = climateState.dualZoneSync,
                                onClick = { climateActions.onToggleDualZoneSync(!climateState.dualZoneSync) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            // 3) 副驾卡
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(0.92f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CardHeaderRow(
                        title = "副驾",
                        meta = if (climateState.dualZoneSync) "已同步" else "独立温区",
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val paxTempFrac = (0.14f + ((climateState.passengerTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                        LiquidVerticalPillarSlider(
                            fraction = paxTempFrac,
                            centerText = String.format(Locale.US, "%.1f°", climateState.passengerTempC),
                            subIconText = null,
                            showTicks = true,
                            warmTopArrow = true,
                            onStepUp = { climateActions.onSetPassengerTemp((climateState.passengerTempC + 0.5f).coerceAtMost(28.5f)) },
                            onStepDown = { climateActions.onSetPassengerTemp((climateState.passengerTempC - 0.5f).coerceAtLeast(15.5f)) },
                            onDragFraction = { r ->
                                val q = (((15.5f + r * 13.0f) * 2f).roundToInt() / 2f).coerceIn(15.5f, 28.5f)
                                climateActions.onSetPassengerTemp(q)
                            },
                            tokens = tokens,
                            modifier = Modifier
                                .width(136.dp)
                                .fillMaxHeight(),
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val ventR = climateState.passengerSeatVentLevel
                            CabinWideActionTile(
                                glyph = "❖",
                                title = "副驾通风",
                                stateText = if (ventR > 0) "$ventR 档" else "关",
                                active = ventR > 0,
                                onClick = { climateActions.onSetPassengerSeatVent((ventR + 1) % 4) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            val heatR = climateState.passengerSeatHeatLevel
                            CabinWideActionTile(
                                glyph = "♨",
                                title = "副驾加热",
                                stateText = if (heatR > 0) "$heatR 档" else "关",
                                active = heatR > 0,
                                onClick = { climateActions.onSetPassengerSeatHeat((heatR + 1) % 3) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            CabinWideActionTile(
                                glyph = "⛨",
                                title = "后排窗锁",
                                stateText = if (climateState.rearChildWindowLocked) "已锁" else "关",
                                active = climateState.rearChildWindowLocked,
                                onClick = { climateActions.onToggleChildWindowLock(!climateState.rearChildWindowLocked) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // 下半横贯玻璃卡：左置四档驾驶模式 + 右置 iPhone 连接/续航与自动亮度 + 底排 6 张 20dp 状态磁贴
        LiquidGlassShell(
            tokens = tokens,
            modifier = Modifier
                .fillMaxWidth()
                .height(198.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Text(
                            text = "驾驶模式",
                            color = tokens.inkPrimary,
                            fontSize = 27.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val modes = XingruiVehicleActuator.DriveMode.entries
                        val modeIdx = modes.indexOf(climateState.driveMode).coerceAtLeast(0)
                        XingruiSegmentedBar(
                            options = modes.map { it.label },
                            selectedIndex = modeIdx,
                            onSelected = { idx -> climateActions.onSelectDriveMode(modes[idx]) },
                            tokens = tokens,
                            modifier = Modifier.width(468.dp),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (pairedPhones.size > 1) {
                            PairedIphoneQuickSwitchRow(
                                phones = pairedPhones,
                                darkMode = tokens.darkMode,
                                onSelectPhone = onSelectPairedPhone,
                            )
                        } else {
                            val activePhone = pairedPhones.firstOrNull()?.displayName
                                ?: if (mfiReady) "iPhone 无线互联" else "点击配置证书"
                            val rangeKm = cockpitSnapshot.liveSignals.estimatedRangeKm()
                                ?: if (cockpitSnapshot.isEmulatorDemo) 490 else null
                            Row(
                                modifier = Modifier
                                    .height(54.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(tokens.subtleFill)
                                    .clickable(onClick = onReconnect)
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (mfiReady) tokens.iosSwitchGreen else tokens.warningAmber),
                                )
                                Text(
                                    text = if (rangeKm != null) "$activePhone · 续航 $rangeKm km" else activePhone,
                                    color = tokens.inkPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }

                        LiquidBentoTile(
                            active = false,
                            onClick = onOpenDisplaySettings,
                            tokens = tokens,
                            cornerRadius = 18.dp,
                            modifier = Modifier.height(54.dp),
                        ) { fg, sub ->
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("☼", color = fg, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${if (climateState.autoBrightnessEnabled) "自动亮度" else "亮度"} · ${climateState.screenBrightnessPercent}%",
                                    color = fg,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                                )
                                Text("›", color = sub, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                // 底排 6 张 20dp 同心圆角快捷磁贴
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    BottomQuickCard6(
                        glyph = "◎",
                        title = "360 环视",
                        stateText = "就绪",
                        active = false,
                        onClick = onLaunch360,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    val anyVentOpen = climateState.windowFlPercent in 1..30
                    BottomQuickCard6(
                        glyph = "≋",
                        title = "车窗透气",
                        stateText = if (anyVentOpen) "透气 15%" else "已关闭",
                        active = anyVentOpen,
                        onClick = {
                            if (anyVentOpen) climateActions.onCloseAllWindows()
                            else climateActions.onApplyMicroVentilation15()
                        },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        glyph = "▣",
                        title = "四窗全关",
                        stateText = VehicleTelemetryDisplay.evaluateWindowsTileState(
                            climateState,
                            cockpitSnapshot.isEmulatorDemo,
                        ),
                        active = !climateState.allWindowsAndRoofClosed(),
                        onClick = { climateActions.onCloseAllWindows() },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        glyph = "⬒",
                        title = "天窗透气",
                        stateText = if (climateState.sunroofTilted) "起翘换气" else "已关闭",
                        active = climateState.sunroofTilted,
                        onClick = { climateActions.onTiltSunroof(!climateState.sunroofTilted) },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    val boomOn = cockpitSnapshot.boomConfig.enabled
                    BottomQuickCard6(
                        glyph = "川",
                        title = "空间音效",
                        stateText = if (boomOn) {
                            String.format(Locale.US, "环绕 %.1f×", cockpitSnapshot.boomConfig.gainLinear)
                        } else {
                            "原音直通"
                        },
                        active = boomOn,
                        onClick = onToggleSpatialAudio,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        glyph = "◉",
                        title = "行车记录",
                        stateText = if (cockpitSnapshot.lockedIncidentCount > 0) {
                            "锁存 ${cockpitSnapshot.lockedIncidentCount}"
                        } else {
                            "录制中"
                        },
                        active = false,
                        onClick = onOpenDvrSettings,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

// =========================================================================================
// 视图 B：2×2 宽幅车况小组件专页（四轮胎压与车身 / 燃油续航与能耗 / 座舱恒温曲线 / 声场频谱与连接）
// =========================================================================================

@Composable
private fun XingruiWidgetsBentoPage(
    climateState: ClimateCockpitState,
    climateActions: ClimateDrawerActions,
    cockpitSnapshot: CockpitUiSnapshot,
    statusText: String,
    mfiReady: Boolean,
    pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem>,
    onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit,
    onReconnect: () -> Unit,
    onLaunch360: () -> Unit,
    onOpenClimateDrawer: () -> Unit,
    tokens: XingruiTokens,
) {
    var fuelPeriodIdx by remember { mutableIntStateOf(0) }
    val sig = cockpitSnapshot.liveSignals

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 上排 2 张大卡
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 左上：四轮胎压与车身状态
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val isDemo = cockpitSnapshot.isEmulatorDemo
                    CardHeaderRow(
                        title = "四轮胎压与车身状态",
                        meta = VehicleTelemetryDisplay.evaluateBodyClosureLabel(climateState, cockpitSnapshot),
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CompactTireCard("左前轮", sig.tirePressureFlKpa, sig.tireTempFlC, 242f, 35, isDemo, tokens, Modifier.weight(1f))
                            CompactTireCard("左后轮", sig.tirePressureRlKpa, sig.tireTempRlC, 238f, 34, isDemo, tokens, Modifier.weight(1f))
                        }

                        // 中央星瑞俯视流线轿跑车身图
                        TopDownSedanSilhouette(
                            tokens = tokens,
                            modifier = Modifier
                                .width(126.dp)
                                .fillMaxHeight(0.88f),
                        )

                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            CompactTireCard("右前轮", sig.tirePressureFrKpa, sig.tireTempFrC, 240f, 36, isDemo, tokens, Modifier.weight(1f))
                            CompactTireCard("右后轮", sig.tirePressureRrKpa, sig.tireTempRrC, 240f, 34, isDemo, tokens, Modifier.weight(1f))
                        }
                    }
                }
            }

            // 右上：燃油续航与行程能耗
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "燃油续航与行程能耗",
                            color = tokens.inkPrimary,
                            fontSize = 27.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        XingruiSegmentedBar(
                            options = listOf("本次", "今日", "本箱"),
                            selectedIndex = fuelPeriodIdx,
                            onSelected = { fuelPeriodIdx = it },
                            tokens = tokens,
                            compact = true,
                            fillWidth = false,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        val isDemo = cockpitSnapshot.isEmulatorDemo
                        val rangeKm = sig.estimatedRangeKm() ?: if (isDemo) 490 else null
                        val fuelL = sig.fuelRemainingLiters ?: if (isDemo) 34.0f else null
                        val fuelPct = sig.fuelPercent() ?: if (isDemo) 68 else null
                        val oilDisp = VehicleTelemetryDisplay.evaluateOil(sig.oilTempC, isDemo)
                        val battDisp = VehicleTelemetryDisplay.evaluateBattery(sig.batteryVoltageV, isDemo)
                        Box(
                            modifier = Modifier
                                .width(206.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(20.dp))
                                .background(tokens.subtleFill),
                            contentAlignment = Alignment.Center,
                        ) {
                            SiriRangeRingGauge(
                                rangeText = rangeKm?.toString() ?: "—",
                                subLabel = if (fuelL != null) String.format(Locale.US, "km · %.1f L", fuelL) else "km · 待同步",
                                progress = if (fuelPct != null) (fuelPct / 100f).coerceIn(0.12f, 1f) else 0.12f,
                                tokens = tokens,
                                ringSize = 156.dp,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val rawPeriodAvg = when (fuelPeriodIdx) {
                                0 -> cockpitSnapshot.latestTripAvgFuelL100 ?: cockpitSnapshot.recentSegmentFuelBarsL100.lastOrNull()
                                1 -> cockpitSnapshot.todayAvgFuelL100
                                else -> cockpitSnapshot.longTermAvgFuelL100
                            } ?: if (isDemo) {
                                when (fuelPeriodIdx) {
                                    0 -> 6.8f
                                    1 -> 7.0f
                                    else -> 6.9f
                                }
                            } else {
                                null
                            }
                            val periodAvg = rawPeriodAvg?.let { String.format(Locale.US, "%.1f L", it) } ?: "—"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(86.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                StatSmallTile("平均油耗", periodAvg, tokens, Modifier.weight(1f))
                                StatSmallTile(
                                    "机油温度",
                                    oilDisp.valueText,
                                    tokens,
                                    Modifier.weight(1f),
                                )
                                StatSmallTile(
                                    "电瓶电压",
                                    battDisp.valueText,
                                    tokens,
                                    Modifier.weight(1f),
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(tokens.subtleFill)
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("分段动态能耗趋势", color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                    Text("单位 L/100km", color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                }
                                val bars = if (cockpitSnapshot.recentSegmentFuelBarsL100.isNotEmpty() && !isDemo) {
                                    cockpitSnapshot.recentSegmentFuelBarsL100
                                } else if (isDemo) {
                                    when (fuelPeriodIdx) {
                                        0 -> cockpitSnapshot.recentSegmentFuelBarsL100
                                        1 -> listOf(8.1f, 7.5f, 7.2f, 6.9f, 7.1f, 6.8f, 6.7f)
                                        else -> listOf(7.4f, 7.2f, 7.0f, 6.8f, 6.9f, 7.1f, 6.9f)
                                    }
                                } else {
                                    emptyList()
                                }
                                SegmentedFuelBarChart(
                                    values = bars,
                                    showLabels = true,
                                    tokens = tokens,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 下排 2 张大卡
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 左下：座舱恒温曲线
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val acPrefix = if (climateState.acEnabled) "A/C 制冷" else "自然通风"
                    CardHeaderRow(
                        title = "座舱恒温曲线",
                        meta = "$acPrefix · ${buildVentComboLabel(climateState)}",
                        tokens = tokens,
                    )

                    ThermostatCurveStepperBar(
                        tempC = climateState.driverTempC,
                        subtitle = if (climateState.dualZoneSync) "双区智能恒温目标" else "主驾独立温区目标",
                        onMinus = { climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(15.5f)) },
                        onPlus = { climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(28.5f)) },
                        onCenterTap = onOpenClimateDrawer,
                        tokens = tokens,
                        heroFontSizeSp = 54,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(74.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WidgetBottomPill(
                            text = "❋ ${climateState.fanSpeed} 档",
                            active = true,
                            onClick = { climateActions.onSetFanSpeed((climateState.fanSpeed % 9) + 1) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val ventL = climateState.driverSeatVentLevel
                        WidgetBottomPill(
                            text = if (ventL > 0) "通风 $ventL" else "通风",
                            active = ventL > 0,
                            onClick = { climateActions.onSetDriverSeatVent((ventL + 1) % 4) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val defogOn = climateState.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                        WidgetBottomPill(
                            text = "除雾",
                            active = defogOn,
                            onClick = { climateActions.onToggleFrontDefog() },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val innerOn = climateState.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                        WidgetBottomPill(
                            text = "内循环",
                            active = innerOn,
                            onClick = {
                                climateActions.onSetRecirculation(
                                    if (innerOn) XingruiVehicleActuator.RecirculationMode.OUTER
                                    else XingruiVehicleActuator.RecirculationMode.INNER,
                                )
                            },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 右下：声场频谱与快捷控制（兼无线手机连接切换）
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    CardHeaderRow(
                        title = "声场频谱与快捷控制",
                        meta = "${climateState.driveMode.label}模式",
                        tokens = tokens,
                    )

                    // 频谱与无线连接状态横卡
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(108.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(tokens.subtleFill)
                            .clickable(onClick = onReconnect)
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(XingruiDesignTokens.SiriVerticalBrush),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("♪", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        }

                        Column(
                            modifier = Modifier.width(210.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val activePhone = pairedPhones.firstOrNull { it.isActiveCarPlay || it.isPreferred }?.displayName
                                ?: if (mfiReady) "无线 CarPlay 就绪" else "请导入连接证书"
                            Text(
                                text = activePhone,
                                color = tokens.inkPrimary,
                                fontSize = 23.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (cockpitSnapshot.boomConfig.enabled) {
                                    String.format(Locale.US, "空间环绕 %.1f×", cockpitSnapshot.boomConfig.gainLinear)
                                } else {
                                    "点击快速重连"
                                },
                                color = tokens.inkSecondary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }

                        LiveSiriAudioSpectrumBars(
                            active = cockpitSnapshot.isMediaAudioPlaying,
                            barCount = 22,
                            modifier = Modifier
                                .weight(1f)
                                .height(58.dp),
                        )
                    }

                    if (pairedPhones.isNotEmpty()) {
                        PairedIphoneQuickSwitchRow(
                            phones = pairedPhones,
                            darkMode = tokens.darkMode,
                            onSelectPhone = onSelectPairedPhone,
                        )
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

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(74.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WidgetBottomPill(
                            text = "360 环视",
                            active = false,
                            onClick = onLaunch360,
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val ventOpen = climateState.windowFlPercent in 1..30
                        WidgetBottomPill(
                            text = "车窗透气",
                            active = ventOpen,
                            onClick = {
                                if (ventOpen) climateActions.onCloseAllWindows()
                                else climateActions.onApplyMicroVentilation15()
                            },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        WidgetBottomPill(
                            text = "四窗全关",
                            active = false,
                            onClick = { climateActions.onCloseAllWindows() },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================================
// 内部排版组件
// =========================================================================================

private fun buildVentComboLabel(state: ClimateCockpitState): String {
    val parts = mutableListOf<String>()
    if (state.hasWindshieldVent()) parts += "吹窗"
    if (state.hasFaceVent()) parts += "吹面"
    if (state.hasFootVent()) parts += "吹脚"
    return if (parts.isEmpty()) "自动配风" else parts.joinToString("+")
}

@Composable
private fun CardHeaderRow(
    title: String,
    meta: String,
    tokens: XingruiTokens,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            text = meta,
            color = tokens.inkSecondary,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun CabinWideActionTile(
    glyph: String,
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
        modifier = modifier.fillMaxWidth(),
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = glyph, color = fg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = title,
                    color = fg,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            Text(
                text = stateText,
                color = sub,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CabinVentSquareTile(
    glyph: String,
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
            verticalArrangement = Arrangement.Center,
        ) {
            Text(text = glyph, color = fg, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(text = label, color = fg, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun BottomQuickCard6(
    glyph: String,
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
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = glyph, color = fg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = fg,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    text = stateText,
                    color = sub,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun StatSmallTile(
    label: String,
    value: String,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(
            text = value,
            color = tokens.inkPrimary,
            fontSize = 25.sp,
            fontWeight = FontWeight.ExtraBold,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
            maxLines = 1,
        )
    }
}

@Composable
private fun WidgetBottomPill(
    text: String,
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
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                color = fg,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TopDownSedanSilhouette(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyColor = if (tokens.darkMode) Color(0xFFE5EAF5) else Color(0xFFFFFFFF)
        val glassColor = Color(0xFF1D2233)
        val wheelColor = Color(0xFF3A4154)

        // 四轮
        val wheelW = w * 0.10f
        val wheelH = h * 0.17f
        val wr = CornerRadius(wheelW / 2f, wheelW / 2f)
        drawRoundRect(wheelColor, Offset(w * 0.10f, h * 0.16f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.80f, h * 0.16f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.10f, h * 0.67f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.80f, h * 0.67f), Size(wheelW, wheelH), wr)

        // 车身轮廓
        drawRoundRect(
            color = bodyColor,
            topLeft = Offset(w * 0.17f, h * 0.05f),
            size = Size(w * 0.66f, h * 0.90f),
            cornerRadius = CornerRadius(w * 0.24f, w * 0.24f),
        )
        drawRoundRect(
            color = tokens.inkSecondary.copy(alpha = 0.22f),
            topLeft = Offset(w * 0.17f, h * 0.05f),
            size = Size(w * 0.66f, h * 0.90f),
            cornerRadius = CornerRadius(w * 0.24f, w * 0.24f),
            style = Stroke(width = 2.dp.toPx()),
        )

        // 前后挡风与全景天幕玻璃
        drawRoundRect(
            color = glassColor,
            topLeft = Offset(w * 0.25f, h * 0.24f),
            size = Size(w * 0.50f, h * 0.21f),
            cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
        )
        drawRoundRect(
            color = glassColor,
            topLeft = Offset(w * 0.26f, h * 0.49f),
            size = Size(w * 0.48f, h * 0.26f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
        )
    }
}
