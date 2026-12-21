package com.shilapi.xcertplay.xingrui

import androidx.annotation.DrawableRes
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
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.climate.DefogPreset
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 基于屏幕长边物理像素归一化为 1600dp 车载视网膜画布：
 * 在 1920×1080 与 1920×968 下保持 1.20x 清晰缩放与零溢出。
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
                            .background(if (highlighted) tokens.accentBlue else tokens.inkMuted),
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
 * L3 星瑞原生液态玻璃主视图（全系统零顶栏 + 左侧 104dp 统一垂直导航轨）：
 * 承载「座舱控制（完整双区空调与车控）」与「车况小组件（2×2 可视化大卡）」双页切换。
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

            // 1) 左侧统一固定导航轨
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(
                        start = XingruiDesignTokens.EdgePadDp,
                        top = XingruiDesignTokens.EdgePadDp,
                        bottom = XingruiDesignTokens.EdgePadDp,
                    ),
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

            // 2) 右侧主舞台（四边齐平，零顶栏）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = XingruiDesignTokens.StageStartDp,
                        end = XingruiDesignTokens.EdgePadDp,
                        top = XingruiDesignTokens.EdgePadDp,
                        bottom = XingruiDesignTokens.EdgePadDp,
                    ),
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
// 视图 A：完整双区座舱控制页（1:1 对齐 iOS 27 参考稿构图与全矢量图标语言）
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
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 上半三列双区空调与座椅玻璃大卡
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1) 主驾卡
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1.16f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val acLabel = if (climateState.acEnabled) "A/C 制冷" else "自然通风"
                    CardHeaderRow(
                        title = "主驾",
                        meta = acLabel,
                        accentMeta = true,
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val drvTempFrac = (0.14f + ((climateState.driverTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                        LiquidVerticalPillarSlider(
                            fraction = drvTempFrac,
                            centerText = String.format(Locale.US, "%.1f°", climateState.driverTempC),
                            showTicks = false,
                            warmTopArrow = true,
                            fillLiquid = false,
                            onStepUp = { climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(28.5f)) },
                            onStepDown = { climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(15.5f)) },
                            onDragFraction = { r ->
                                val q = (((15.5f + r * 13.0f) * 2f).roundToInt() / 2f).coerceIn(15.5f, 28.5f)
                                climateActions.onSetDriverTemp(q)
                            },
                            tokens = tokens,
                            compactText = false,
                            modifier = Modifier
                                .width(106.dp)
                                .fillMaxHeight(),
                        )

                        val fanFrac = (0.44f + ((climateState.fanSpeed - 1) / 8f) * 0.54f).coerceIn(0.44f, 0.98f)
                        LiquidVerticalPillarSlider(
                            fraction = fanFrac,
                            centerText = "${climateState.fanSpeed} 档",
                            subIconRes = R.drawable.ic_xr_fan,
                            showTicks = false,
                            warmTopArrow = false,
                            fillLiquid = true,
                            onStepUp = { climateActions.onSetFanSpeed((climateState.fanSpeed + 1).coerceAtMost(9)) },
                            onStepDown = { climateActions.onSetFanSpeed((climateState.fanSpeed - 1).coerceAtLeast(1)) },
                            onDragFraction = { r ->
                                val lv = (1 + (r * 8f).roundToInt()).coerceIn(1, 9)
                                climateActions.onSetFanSpeed(lv)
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
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val ventL = climateState.driverSeatVentLevel
                            CabinWideActionTile(
                                iconRes = R.drawable.ic_xr_seat_vent,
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
                                iconRes = R.drawable.ic_xr_seat_heat,
                                title = "主驾加热",
                                stateText = if (heatL > 0) "$heatL 档" else "关",
                                active = heatL > 0,
                                onClick = { climateActions.onSetDriverSeatHeat((heatL + 1) % 3) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            val innerOn = climateState.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                            CabinWideActionTile(
                                iconRes = R.drawable.ic_xr_recirc,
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

            // 2) 出风与除雾卡（对齐参考稿：顶排 4 颗正方形出风键 + 下半充裕 2×2 左上图标左下标题矩阵）
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(0.96f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    CardHeaderRow(
                        title = "出风与除雾",
                        meta = buildVentComboLabel(climateState),
                        accentMeta = true,
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(92.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CabinVentSquareTile(
                            iconRes = R.drawable.ic_xr_vent_windshield,
                            label = "吹窗",
                            active = climateState.hasWindshieldVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(4) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            iconRes = R.drawable.ic_xr_vent_face,
                            label = "吹面",
                            active = climateState.hasFaceVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(1) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            iconRes = R.drawable.ic_xr_vent_foot,
                            label = "吹脚",
                            active = climateState.hasFootVent(),
                            onClick = { climateActions.onToggleFanDirectionBit(2) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        CabinVentSquareTile(
                            iconRes = R.drawable.ic_xr_fan,
                            label = "自动",
                            active = false,
                            onClick = { climateActions.onSetFanDirection(XingruiVehicleActuator.FanDirection.FACE_FOOT) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // 下半 2×2 苹果控制中心经典构图（图标左上、标题左下，无冗余关/开字样）
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val frontDefogOn = climateState.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                            CabinCornerIconTile(
                                iconRes = R.drawable.ic_xr_defog_front,
                                title = "前挡除雾",
                                active = frontDefogOn,
                                onClick = { climateActions.onToggleFrontDefog() },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                            val warmDefogOn = climateState.activeDefogPreset == DefogPreset.WARM_GLASS_DEFOG
                            CabinCornerIconTile(
                                iconRes = R.drawable.ic_xr_thermometer,
                                title = "暖风吹窗",
                                active = warmDefogOn,
                                onClick = { climateActions.onActivateWarmGlassDefog() },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CabinCornerIconTile(
                                iconRes = R.drawable.ic_xr_snowflake,
                                title = "A/C 制冷",
                                active = climateState.acEnabled,
                                onClick = { climateActions.onToggleAc(!climateState.acEnabled) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )
                            CabinCornerIconTile(
                                iconRes = R.drawable.ic_xr_dual_sync,
                                title = "双区同步",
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
                    .weight(0.96f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CardHeaderRow(
                        title = "副驾",
                        meta = if (climateState.dualZoneSync) "已同步" else "独立温区",
                        accentMeta = true,
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val paxTempFrac = (0.14f + ((climateState.passengerTempC - 15.5f) / 13.0f) * 0.80f).coerceIn(0.14f, 0.94f)
                        LiquidVerticalPillarSlider(
                            fraction = paxTempFrac,
                            centerText = String.format(Locale.US, "%.1f°", climateState.passengerTempC),
                            showTicks = false,
                            warmTopArrow = true,
                            fillLiquid = false,
                            onStepUp = { climateActions.onSetPassengerTemp((climateState.passengerTempC + 0.5f).coerceAtMost(28.5f)) },
                            onStepDown = { climateActions.onSetPassengerTemp((climateState.passengerTempC - 0.5f).coerceAtLeast(15.5f)) },
                            onDragFraction = { r ->
                                val q = (((15.5f + r * 13.0f) * 2f).roundToInt() / 2f).coerceIn(15.5f, 28.5f)
                                climateActions.onSetPassengerTemp(q)
                            },
                            tokens = tokens,
                            compactText = false,
                            modifier = Modifier
                                .width(106.dp)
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
                                iconRes = R.drawable.ic_xr_seat_vent,
                                title = "副驾通风",
                                stateText = if (ventR > 0) "$ventR 档" else "关",
                                active = ventR > 0,
                                onClick = { climateActions.onSetPassengerSeatVent((ventR + 1) % 4) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            val heatR = climateState.passengerSeatHeatLevel
                            CabinWideActionTile(
                                iconRes = R.drawable.ic_xr_seat_heat,
                                title = "副驾加热",
                                stateText = if (heatR > 0) "$heatR 档" else "关",
                                active = heatR > 0,
                                onClick = { climateActions.onSetPassengerSeatHeat((heatR + 1) % 3) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            CabinWideActionTile(
                                iconRes = R.drawable.ic_xr_child_lock,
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

        // 下半横贯玻璃卡：左置四档驾驶模式 + 右置 iPhone 状态与自动亮度 + 底排 6 颗居中大图标方块
        LiquidGlassShell(
            tokens = tokens,
            modifier = Modifier
                .fillMaxWidth()
                .height(198.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "驾驶模式",
                            color = tokens.inkPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val modes = XingruiVehicleActuator.DriveMode.entries
                        val modeIdx = modes.indexOf(climateState.driveMode).coerceAtLeast(0)
                        XingruiSegmentedBar(
                            options = modes.map { it.label },
                            selectedIndex = modeIdx,
                            onSelected = { idx -> climateActions.onSelectDriveMode(modes[idx]) },
                            tokens = tokens,
                            modifier = Modifier.width(348.dp),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                    .height(44.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(tokens.subtleFill)
                                    .clickable(onClick = onReconnect)
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (mfiReady) tokens.accentBlue else tokens.warningAmber),
                                )
                                Text(
                                    text = if (rangeKm != null) "$activePhone · 续航 $rangeKm km" else activePhone,
                                    color = tokens.inkPrimary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }

                        LiquidBentoTile(
                            active = false,
                            onClick = onOpenDisplaySettings,
                            tokens = tokens,
                            cornerRadius = 999.dp,
                            modifier = Modifier.height(44.dp),
                        ) { fg, _ ->
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                LvIcon(icon = R.drawable.ic_xr_sun, tint = tokens.accentBlue, size = 18.dp)
                                Text(
                                    text = "${if (climateState.autoBrightnessEnabled) "自动亮度" else "亮度"} · ${climateState.screenBrightnessPercent}%",
                                    color = fg,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                                )
                            }
                        }
                    }
                }

                // 底排 6 颗同心圆角舒展大方块（参考稿同款：居中精致矢量图标 + 下方简洁单行标题）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_ms_crop_free,
                        title = "360 环视",
                        active = false,
                        onClick = onLaunch360,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    val anyVentOpen = climateState.windowFlPercent in 1..30
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_xr_wind_vent,
                        title = "车窗透气",
                        active = anyVentOpen,
                        onClick = {
                            if (anyVentOpen) climateActions.onCloseAllWindows()
                            else climateActions.onApplyMicroVentilation15()
                        },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_xr_window_close,
                        title = "四窗全关",
                        active = !climateState.allWindowsAndRoofClosed(),
                        onClick = { climateActions.onCloseAllWindows() },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_xr_sunroof,
                        title = "天窗透气",
                        active = climateState.sunroofTilted,
                        onClick = { climateActions.onTiltSunroof(!climateState.sunroofTilted) },
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    val boomOn = cockpitSnapshot.boomConfig.enabled
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_ms_graphic_eq,
                        title = "空间音效",
                        active = boomOn,
                        onClick = onToggleSpatialAudio,
                        tokens = tokens,
                        modifier = Modifier.weight(1f),
                    )
                    BottomQuickCard6(
                        iconRes = R.drawable.ic_xr_dashcam,
                        title = "行车记录",
                        active = cockpitSnapshot.lockedIncidentCount > 0,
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
// 视图 B：2×2 宽幅车况小组件专页（去花哨彩虹、留白克制、精修轿跑俯视图）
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
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 上排 2 张大卡
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val isDemo = cockpitSnapshot.isEmulatorDemo
                    CardHeaderRow(
                        title = "胎压与车身",
                        meta = VehicleTelemetryDisplay.evaluateBodyClosureLabel(climateState, cockpitSnapshot),
                        accentMeta = !cockpitSnapshot.anyDoorOrTrunkOpen,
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
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CompactTireCard("左前", sig.tirePressureFlKpa, sig.tireTempFlC, 242f, 35, isDemo, tokens, Modifier.weight(1f))
                            CompactTireCard("左后", sig.tirePressureRlKpa, sig.tireTempRlC, 238f, 34, isDemo, tokens, Modifier.weight(1f))
                        }

                        // 中央精修星瑞流线轿跑俯视图
                        TopDownSedanSilhouette(
                            tokens = tokens,
                            modifier = Modifier
                                .width(124.dp)
                                .fillMaxHeight(0.90f),
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CompactTireCard("右前", sig.tirePressureFrKpa, sig.tireTempFrC, 240f, 36, isDemo, tokens, Modifier.weight(1f))
                            CompactTireCard("右后", sig.tirePressureRrKpa, sig.tireTempRrC, 240f, 34, isDemo, tokens, Modifier.weight(1f))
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
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "续航与油耗",
                            color = tokens.inkPrimary,
                            fontSize = 24.sp,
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
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        val isDemo = cockpitSnapshot.isEmulatorDemo
                        val rangeKm = sig.estimatedRangeKm() ?: if (isDemo) 490 else null
                        val fuelL = sig.fuelRemainingLiters ?: if (isDemo) 34.0f else null
                        val fuelPct = sig.fuelPercent() ?: if (isDemo) 68 else null
                        val oilDisp = VehicleTelemetryDisplay.evaluateOil(sig.oilTempC, isDemo)
                        val battDisp = VehicleTelemetryDisplay.evaluateBattery(sig.batteryVoltageV, isDemo)
                        Box(
                            modifier = Modifier
                                .width(168.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(18.dp))
                                .background(tokens.subtleFill),
                            contentAlignment = Alignment.Center,
                        ) {
                            SiriRangeRingGauge(
                                rangeText = rangeKm?.toString() ?: "—",
                                subLabel = if (fuelL != null) String.format(Locale.US, "km · %.1f L", fuelL) else "km · 待同步",
                                progress = if (fuelPct != null) (fuelPct / 100f).coerceIn(0.12f, 1f) else 0.12f,
                                tokens = tokens,
                                ringSize = 136.dp,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                                    .height(80.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                StatSmallTile("油耗", periodAvg, tokens, Modifier.weight(1f))
                                StatSmallTile("水温", oilDisp.valueText, tokens, Modifier.weight(1f))
                                StatSmallTile("电瓶", battDisp.valueText, tokens, Modifier.weight(1f))
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(tokens.subtleFill)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("百公里油耗", color = tokens.inkSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    Text("L/100km", color = tokens.inkMuted, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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
            horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val acPrefix = if (climateState.acEnabled) "A/C 制冷" else "自然通风"
                    CardHeaderRow(
                        title = "恒温空调",
                        meta = "$acPrefix · ${buildVentComboLabel(climateState)}",
                        accentMeta = true,
                        tokens = tokens,
                    )

                    ThermostatCurveStepperBar(
                        tempC = climateState.driverTempC,
                        subtitle = if (climateState.dualZoneSync) "双区同步" else "主驾独立",
                        onMinus = { climateActions.onSetDriverTemp((climateState.driverTempC - 0.5f).coerceAtLeast(15.5f)) },
                        onPlus = { climateActions.onSetDriverTemp((climateState.driverTempC + 0.5f).coerceAtMost(28.5f)) },
                        onCenterTap = onOpenClimateDrawer,
                        tokens = tokens,
                        heroFontSizeSp = 46,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(58.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_xr_fan,
                            text = "${climateState.fanSpeed} 档",
                            active = true,
                            onClick = { climateActions.onSetFanSpeed((climateState.fanSpeed % 9) + 1) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val ventL = climateState.driverSeatVentLevel
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_xr_seat_vent,
                            text = if (ventL > 0) "通风 $ventL" else "通风",
                            active = ventL > 0,
                            onClick = { climateActions.onSetDriverSeatVent((ventL + 1) % 4) },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val defogOn = climateState.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_xr_defog_front,
                            text = "除雾",
                            active = defogOn,
                            onClick = { climateActions.onToggleFrontDefog() },
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val innerOn = climateState.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_xr_recirc,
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

            // 右下：声场与车控
            LiquidGlassShell(
                tokens = tokens,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CardHeaderRow(
                        title = "音乐与车控",
                        meta = "${climateState.driveMode.label}模式",
                        accentMeta = true,
                        tokens = tokens,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(tokens.subtleFill)
                            .clickable(onClick = onReconnect)
                            .padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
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

                        Column(
                            modifier = Modifier.width(196.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val activePhone = pairedPhones.firstOrNull { it.isActiveCarPlay || it.isPreferred }?.displayName
                                ?: if (mfiReady) "无线 CarPlay 就绪" else "点击配置连接证书"
                            Text(
                                text = activePhone,
                                color = tokens.inkPrimary,
                                fontSize = 19.sp,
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
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }

                        LiveSiriAudioSpectrumBars(
                            active = cockpitSnapshot.isMediaAudioPlaying,
                            tokens = tokens,
                            barCount = 16,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp),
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
                            .height(58.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_ms_crop_free,
                            text = "360 环视",
                            active = false,
                            onClick = onLaunch360,
                            tokens = tokens,
                            modifier = Modifier.weight(1f),
                        )
                        val ventOpen = climateState.windowFlPercent in 1..30
                        WidgetBottomPill(
                            iconRes = R.drawable.ic_xr_wind_vent,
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
                            iconRes = R.drawable.ic_xr_window_close,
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
// 内部排版组件（全矢量图标 + 克制字号 + 呼吸留白）
// =========================================================================================

private fun buildVentComboLabel(state: ClimateCockpitState): String {
    val parts = mutableListOf<String>()
    if (state.hasWindshieldVent()) parts += "吹窗"
    if (state.hasFaceVent()) parts += "吹面"
    if (state.hasFootVent()) parts += "吹脚"
    return if (parts.isEmpty()) "自动配风" else parts.joinToString(" + ")
}

@Composable
private fun CardHeaderRow(
    title: String,
    meta: String,
    tokens: XingruiTokens,
    accentMeta: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            text = meta,
            color = if (accentMeta) tokens.accentBlue else tokens.inkSecondary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun CabinWideActionTile(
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
        modifier = modifier.fillMaxWidth(),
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
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                LvIcon(icon = iconRes, tint = fg, size = 22.dp)
                Text(
                    text = title,
                    color = fg,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                text = stateText,
                color = sub,
                fontSize = 17.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CabinVentSquareTile(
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
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 24.dp)
            Text(text = label, color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/**
 * 苹果控制中心经典构图（1:1 复刻参考稿中列 2×2 大方块）：
 * 左上角精致矢量图标 + 左下角简洁标题，靠白瓷激活态直观反馈开关状态。
 */
@Composable
private fun CabinCornerIconTile(
    @DrawableRes iconRes: Int,
    title: String,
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
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 26.dp)
            Text(
                text = title,
                color = fg,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BottomQuickCard6(
    @DrawableRes iconRes: Int,
    title: String,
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
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 26.dp)
            Text(
                text = title,
                color = fg,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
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
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.subtleFill)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = tokens.inkSecondary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(
            text = value,
            color = tokens.inkPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
            maxLines = 1,
        )
    }
}

@Composable
private fun WidgetBottomPill(
    @DrawableRes iconRes: Int,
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
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 18.dp)
            Text(
                text = text,
                color = fg,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 精修星瑞轿跑俯视矢量剪影（含引擎盖折线、后视镜、圆润流线车身与全景天幕玻璃）。
 */
@Composable
private fun TopDownSedanSilhouette(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bodyTop = if (tokens.darkMode) Color(0xFFF2F6FF) else Color(0xFFFFFFFF)
        val bodyBottom = if (tokens.darkMode) Color(0xFFCED9EE) else Color(0xFFE7EEF9)
        val glassTop = Color(0xFF28324C)
        val glassBottom = Color(0xFF131929)
        val wheelColor = if (tokens.darkMode) Color(0xFF434D66) else Color(0xFF394358)
        val shadowColor = if (tokens.darkMode) Color(0x44000000) else Color(0x1C142038)

        // 柔和底盘投影
        drawRoundRect(
            color = shadowColor,
            topLeft = Offset(w * 0.14f, h * 0.05f),
            size = Size(w * 0.72f, h * 0.92f),
            cornerRadius = CornerRadius(w * 0.34f, w * 0.34f),
        )

        // 四只轮胎
        val wheelW = w * 0.09f
        val wheelH = h * 0.16f
        val wr = CornerRadius(wheelW / 2f, wheelW / 2f)
        drawRoundRect(wheelColor, Offset(w * 0.11f, h * 0.17f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.80f, h * 0.17f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.11f, h * 0.67f), Size(wheelW, wheelH), wr)
        drawRoundRect(wheelColor, Offset(w * 0.80f, h * 0.67f), Size(wheelW, wheelH), wr)

        // 外后视镜（精致流线耳翼）
        val leftMirror = Path().apply {
            moveTo(w * 0.17f, h * 0.30f)
            lineTo(w * 0.05f, h * 0.32f)
            quadraticTo(w * 0.04f, h * 0.35f, w * 0.09f, h * 0.36f)
            lineTo(w * 0.18f, h * 0.35f)
            close()
        }
        val rightMirror = Path().apply {
            moveTo(w * 0.83f, h * 0.30f)
            lineTo(w * 0.95f, h * 0.32f)
            quadraticTo(w * 0.96f, h * 0.35f, w * 0.91f, h * 0.36f)
            lineTo(w * 0.82f, h * 0.35f)
            close()
        }
        drawPath(leftMirror, color = bodyTop)
        drawPath(rightMirror, color = bodyTop)

        // 流线轿跑车身主体（前窄略收、腰线饱满、车尾微收）
        val bodyPath = Path().apply {
            moveTo(w * 0.50f, h * 0.03f)
            cubicTo(w * 0.72f, h * 0.03f, w * 0.82f, h * 0.11f, w * 0.83f, h * 0.24f)
            lineTo(w * 0.84f, h * 0.72f)
            cubicTo(w * 0.84f, h * 0.86f, w * 0.75f, h * 0.95f, w * 0.50f, h * 0.96f)
            cubicTo(w * 0.25f, h * 0.95f, w * 0.16f, h * 0.86f, w * 0.16f, h * 0.72f)
            lineTo(w * 0.17f, h * 0.24f)
            cubicTo(w * 0.18f, h * 0.11f, w * 0.28f, h * 0.03f, w * 0.50f, h * 0.03f)
            close()
        }
        drawPath(bodyPath, brush = Brush.verticalGradient(listOf(bodyTop, bodyBottom)))
        drawPath(
            bodyPath,
            color = tokens.inkSecondary.copy(alpha = 0.24f),
            style = Stroke(width = 1.4.dp.toPx()),
        )

        // 引擎盖两条柔和筋线
        val hoodStroke = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
        val hoodColor = tokens.inkSecondary.copy(alpha = 0.14f)
        drawLine(hoodColor, Offset(w * 0.33f, h * 0.09f), Offset(w * 0.29f, h * 0.26f), hoodStroke.width)
        drawLine(hoodColor, Offset(w * 0.67f, h * 0.09f), Offset(w * 0.71f, h * 0.26f), hoodStroke.width)

        // 前挡风玻璃（弧形倒梯形）
        val windshield = Path().apply {
            moveTo(w * 0.25f, h * 0.29f)
            quadraticTo(w * 0.50f, h * 0.23f, w * 0.75f, h * 0.29f)
            lineTo(w * 0.70f, h * 0.43f)
            quadraticTo(w * 0.50f, h * 0.40f, w * 0.30f, h * 0.43f)
            close()
        }
        drawPath(windshield, brush = Brush.verticalGradient(listOf(glassTop, glassBottom)))

        // 全景天幕与车顶玻璃
        drawRoundRect(
            brush = Brush.verticalGradient(listOf(Color(0xFF202A42), Color(0xFF141B2D))),
            topLeft = Offset(w * 0.29f, h * 0.45f),
            size = Size(w * 0.42f, h * 0.24f),
            cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
        )

        // 后风挡溜背玻璃
        val rearGlass = Path().apply {
            moveTo(w * 0.30f, h * 0.71f)
            quadraticTo(w * 0.50f, h * 0.73f, w * 0.70f, h * 0.71f)
            lineTo(w * 0.73f, h * 0.83f)
            quadraticTo(w * 0.50f, h * 0.87f, w * 0.27f, h * 0.83f)
            close()
        }
        drawPath(rearGlass, brush = Brush.verticalGradient(listOf(glassBottom, glassTop)))

        // 贯穿式精致日行灯与尾灯细节
        drawLine(
            color = Color(0x993A9BFF),
            start = Offset(w * 0.26f, h * 0.075f),
            end = Offset(w * 0.42f, h * 0.06f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0x993A9BFF),
            start = Offset(w * 0.58f, h * 0.06f),
            end = Offset(w * 0.74f, h * 0.075f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawLine(
            color = Color(0xAAFF453A),
            start = Offset(w * 0.27f, h * 0.91f),
            end = Offset(w * 0.73f, h * 0.91f),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}
