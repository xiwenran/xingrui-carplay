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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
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
import com.shilapi.xcertplay.xingrui.SeatLevelDots
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiGeelyShieldLogo
import com.shilapi.xcertplay.xingrui.XingruiTileTone
import com.shilapi.xcertplay.xingrui.XingruiTokens
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 唯一车控居中悬浮大弹窗（取代笨重的独立座舱整页，浮于 CarPlay 导航或待机画面正中央）：
 * - 尺寸 980dp × 548dp（在 1920×1080 与 1920×968 均留有优雅周边暗化背景，点空白处或停操 5 秒自动收起）；
 * - 左两柱：主驾温度（16.0–32.0°C）与风量（0 关–7 档）0 延迟跟手滑柱（拉到底直关空调）；
 * - 右三行：主副驾通风/加热（蓝/橙高对比）+ 吹窗/吹面/吹脚 + 前挡除雾/A/C/内循环/双区同步；
 * - 底部零冗余操作栏：车窗透气（不含重复「四窗全关」）、天窗透气、行车记录、设置入口（不含重复音效开关）。
 */
@Composable
fun XingruiClimateDrawerSheet(
    visible: Boolean,
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
    onOpenSettings: () -> Unit = onDismiss,
    onOpenDvrQr: (() -> Unit)? = null,
    autoDismissDelayMs: Long = AUTO_DISMISS_IDLE_MS,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var interactionVersion by remember { mutableLongStateOf(0L) }
        val markInteraction = remember { { interactionVersion += 1L } }
        var activeSeatPicker by remember { mutableStateOf<SeatPickerTarget?>(null) }

        LaunchedEffect(visible) {
            if (!visible) activeSeatPicker = null
        }

        LaunchedEffect(visible, interactionVersion, autoDismissDelayMs) {
            if (visible && autoDismissDelayMs > 0L) {
                delay(autoDismissDelayMs)
                onDismiss()
            }
        }

        Box(modifier = modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(160)),
                exit = fadeOut(animationSpec = tween(140)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (darkMode) Color(0x6B040712) else Color(0x52101A30))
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
                    modifier = Modifier
                        .width(980.dp)
                        .height(548.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    val effectiveFan = if (state.hvacPowerOn) state.fanSpeed.coerceIn(0, 7) else 0
                    val hvacStatusLabel = when {
                        effectiveFan == 0 -> "空调已关"
                        state.acEnabled -> "A/C 制冷 · $effectiveFan 档"
                        else -> "自然通风 · $effectiveFan 档"
                    }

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
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 1) 顶部栏：星瑞盾标与当前状态 + 屏幕亮度滑条 + 自动亮度 + 关闭
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.width(248.dp),
                            ) {
                                XingruiGeelyShieldLogo(size = 24.dp, tint = tokens.accentBlue)
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(
                                        text = "快捷车控",
                                        color = tokens.inkPrimary,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = hvacStatusLabel,
                                        color = if (effectiveFan > 0) tokens.accentBlue else tokens.inkSecondary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }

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
                                    .width(120.dp),
                            ) { fg, _ ->
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "自动亮度",
                                        color = fg,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(tokens.subtleFill)
                                    .clickable(onClick = onDismiss),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "✕",
                                    color = tokens.inkPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }

                        // 2) 中央主体：左两柱跟手滑温/滑风 + 右三行高频空调与座椅开关
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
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
                                onStepUp = { actions.onSetDriverTemp((state.driverTempC + 0.5f).coerceAtMost(32.0f)) },
                                onStepDown = { actions.onSetDriverTemp((state.driverTempC - 0.5f).coerceAtLeast(16.0f)) },
                                onDragFraction = { ratio ->
                                    val q = (((16.0f + ratio * 16.0f) * 2f).roundToInt() / 2f).coerceIn(16.0f, 32.0f)
                                    actions.onSetDriverTemp(q)
                                },
                                tokens = tokens,
                                compactText = false,
                                modifier = Modifier
                                    .width(114.dp)
                                    .fillMaxHeight(),
                            )

                            val fanFraction = (effectiveFan / 7f).coerceIn(0f, 1f)
                            LiquidVerticalPillarSlider(
                                fraction = fanFraction,
                                centerText = if (effectiveFan == 0) "已关" else "$effectiveFan 档",
                                subIconRes = R.drawable.ic_xr_fan,
                                warmTopArrow = false,
                                fillLiquid = true,
                                offAtZero = true,
                                previewLabelForFraction = { r ->
                                    val lv = (r * 7f).roundToInt().coerceIn(0, 7)
                                    if (lv == 0) "已关" else "$lv 档"
                                },
                                onStepUp = { actions.onSetFanSpeed((effectiveFan + 1).coerceAtMost(7)) },
                                onStepDown = { actions.onSetFanSpeed((effectiveFan - 1).coerceAtLeast(0)) },
                                onDragFraction = { ratio ->
                                    val lv = (ratio * 7f).roundToInt().coerceIn(0, 7)
                                    actions.onSetFanSpeed(lv)
                                },
                                tokens = tokens,
                                compactText = true,
                                modifier = Modifier
                                    .width(102.dp)
                                    .fillMaxHeight(),
                            )

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                // 第一行：主副驾座椅通风 / 加热（带 3 格/2 格实体灯条，点击原地展开直选档位胶囊）
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1.08f),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val drvVent = state.driverSeatVentLevel
                                    SeatLevelTile(
                                        iconRes = R.drawable.ic_xr_seat_vent,
                                        title = "主驾通风",
                                        level = drvVent,
                                        maxLevel = 3,
                                        activeTone = XingruiTileTone.PRIMARY_BLUE,
                                        pickerSelected = activeSeatPicker == SeatPickerTarget.DRIVER_VENT,
                                        onClick = {
                                            activeSeatPicker = if (activeSeatPicker == SeatPickerTarget.DRIVER_VENT) null
                                            else SeatPickerTarget.DRIVER_VENT
                                        },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val drvHeat = state.driverSeatHeatLevel
                                    SeatLevelTile(
                                        iconRes = R.drawable.ic_xr_seat_heat,
                                        title = "主驾加热",
                                        level = drvHeat,
                                        maxLevel = 2,
                                        activeTone = XingruiTileTone.WARM_ORANGE,
                                        pickerSelected = activeSeatPicker == SeatPickerTarget.DRIVER_HEAT,
                                        onClick = {
                                            activeSeatPicker = if (activeSeatPicker == SeatPickerTarget.DRIVER_HEAT) null
                                            else SeatPickerTarget.DRIVER_HEAT
                                        },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val paxVent = state.passengerSeatVentLevel
                                    SeatLevelTile(
                                        iconRes = R.drawable.ic_xr_seat_vent,
                                        title = "副驾通风",
                                        level = paxVent,
                                        maxLevel = 3,
                                        activeTone = XingruiTileTone.PRIMARY_BLUE,
                                        pickerSelected = activeSeatPicker == SeatPickerTarget.PASSENGER_VENT,
                                        onClick = {
                                            activeSeatPicker = if (activeSeatPicker == SeatPickerTarget.PASSENGER_VENT) null
                                            else SeatPickerTarget.PASSENGER_VENT
                                        },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val paxHeat = state.passengerSeatHeatLevel
                                    SeatLevelTile(
                                        iconRes = R.drawable.ic_xr_seat_heat,
                                        title = "副驾加热",
                                        level = paxHeat,
                                        maxLevel = 2,
                                        activeTone = XingruiTileTone.WARM_ORANGE,
                                        pickerSelected = activeSeatPicker == SeatPickerTarget.PASSENGER_HEAT,
                                        onClick = {
                                            activeSeatPicker = if (activeSeatPicker == SeatPickerTarget.PASSENGER_HEAT) null
                                            else SeatPickerTarget.PASSENGER_HEAT
                                        },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                }

                                // 第二行：点选座椅时原地展开一步到位档位直选条；默认显示吹窗/吹面/吹脚 + 独立副驾温区
                                val picker = activeSeatPicker
                                if (picker != null) {
                                    val (pickerTitle, currentLv, maxLv, tone) = when (picker) {
                                        SeatPickerTarget.DRIVER_VENT -> SeatPickerSpec("主驾通风", state.driverSeatVentLevel, 3, XingruiTileTone.PRIMARY_BLUE)
                                        SeatPickerTarget.DRIVER_HEAT -> SeatPickerSpec("主驾加热", state.driverSeatHeatLevel, 2, XingruiTileTone.WARM_ORANGE)
                                        SeatPickerTarget.PASSENGER_VENT -> SeatPickerSpec("副驾通风", state.passengerSeatVentLevel, 3, XingruiTileTone.PRIMARY_BLUE)
                                        SeatPickerTarget.PASSENGER_HEAT -> SeatPickerSpec("副驾加热", state.passengerSeatHeatLevel, 2, XingruiTileTone.WARM_ORANGE)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(0.96f)
                                            .clip(RoundedCornerShape(XingruiDesignTokens.RadiusCard))
                                            .background(tokens.subtleFill)
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = pickerTitle,
                                            color = tokens.inkPrimary,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            modifier = Modifier.padding(end = 4.dp),
                                        )
                                        for (lv in 0..maxLv) {
                                            val selected = currentLv == lv
                                            LiquidBentoTile(
                                                active = selected,
                                                activeTone = if (lv == 0) XingruiTileTone.WHITE_PILL else tone,
                                                onClick = {
                                                    if (lv != currentLv) {
                                                        when (picker) {
                                                            SeatPickerTarget.DRIVER_VENT -> actions.onSetDriverSeatVent(lv)
                                                            SeatPickerTarget.DRIVER_HEAT -> actions.onSetDriverSeatHeat(lv)
                                                            SeatPickerTarget.PASSENGER_VENT -> actions.onSetPassengerSeatVent(lv)
                                                            SeatPickerTarget.PASSENGER_HEAT -> actions.onSetPassengerSeatHeat(lv)
                                                        }
                                                    }
                                                    activeSeatPicker = null
                                                },
                                                tokens = tokens,
                                                cornerRadius = 14.dp,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight(),
                                            ) { fg, _ ->
                                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = if (lv == 0) "关闭" else "$lv 档",
                                                        color = fg,
                                                        fontSize = 18.sp,
                                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .background(tokens.cardBg)
                                                .clickable { activeSeatPicker = null },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text("✕", color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                } else {
                                    val independentPax = !state.dualZoneSync
                                    val ventWeight = if (independentPax) 0.75f else 1f
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(0.96f),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        VentHorizontalTile(
                                            iconRes = R.drawable.ic_xr_vent_windshield,
                                            label = "吹窗",
                                            active = state.hasWindshieldVent(),
                                            onClick = { actions.onToggleFanDirectionBit(4) },
                                            tokens = tokens,
                                            compact = independentPax,
                                            modifier = Modifier.weight(ventWeight),
                                        )
                                        VentHorizontalTile(
                                            iconRes = R.drawable.ic_xr_vent_face,
                                            label = "吹面",
                                            active = state.hasFaceVent(),
                                            onClick = { actions.onToggleFanDirectionBit(1) },
                                            tokens = tokens,
                                            compact = independentPax,
                                            modifier = Modifier.weight(ventWeight),
                                        )
                                        VentHorizontalTile(
                                            iconRes = R.drawable.ic_xr_vent_foot,
                                            label = "吹脚",
                                            active = state.hasFootVent(),
                                            onClick = { actions.onToggleFanDirectionBit(2) },
                                            tokens = tokens,
                                            compact = independentPax,
                                            modifier = Modifier.weight(ventWeight),
                                        )
                                        if (independentPax) {
                                            Row(
                                                modifier = Modifier
                                                    .weight(1.75f)
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(XingruiDesignTokens.RadiusCard))
                                                    .background(tokens.subtleFill)
                                                    .padding(horizontal = 14.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = "副驾",
                                                    color = tokens.inkSecondary,
                                                    fontSize = 17.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                )
                                                CompactPaxTempStepper(
                                                    tempC = state.passengerTempC,
                                                    onMinus = {
                                                        actions.onSetPassengerTemp((state.passengerTempC - 0.5f).coerceAtLeast(16.0f))
                                                    },
                                                    onPlus = {
                                                        actions.onSetPassengerTemp((state.passengerTempC + 0.5f).coerceAtMost(32.0f))
                                                    },
                                                    tokens = tokens,
                                                )
                                            }
                                        }
                                    }
                                }

                                // 第三行：前挡除雾 / A/C 制冷 / 车内循环 / 双区同步
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1.04f),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val defogOn = state.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG
                                    ModalActionTile(
                                        iconRes = R.drawable.ic_xr_defog_front,
                                        title = "前挡除雾",
                                        stateText = if (defogOn) "开" else "关",
                                        active = defogOn,
                                        onClick = { actions.onToggleFrontDefog() },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    ModalActionTile(
                                        iconRes = R.drawable.ic_xr_snowflake,
                                        title = "A/C 制冷",
                                        stateText = if (state.acEnabled) "开" else "关",
                                        active = state.acEnabled,
                                        onClick = { actions.onToggleAc(!state.acEnabled) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val innerOn = state.recirculationMode == XingruiVehicleActuator.RecirculationMode.INNER
                                    ModalActionTile(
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
                                            actions.onSetRecirculation(next)
                                        },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                    ModalActionTile(
                                        iconRes = R.drawable.ic_xr_dual_sync,
                                        title = "双区同步",
                                        stateText = if (state.dualZoneSync) "已同步" else "独立",
                                        active = state.dualZoneSync,
                                        onClick = { actions.onToggleDualZoneSync(!state.dualZoneSync) },
                                        tokens = tokens,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // 3) 底部精简快捷条：车窗透气 / 天窗透气 / 行车记录 / 设置 ›（去重：无「四窗全关」、无「空间环绕」）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(60.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val ventOpen = state.windowFlPercent in 1..30
                            ModalFooterPill(
                                iconRes = R.drawable.ic_xr_wind_vent,
                                title = if (ventOpen) "关闭透气" else "车窗透气",
                                active = ventOpen,
                                onClick = {
                                    if (ventOpen) actions.onCloseAllWindows()
                                    else actions.onApplyMicroVentilation15()
                                },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            ModalFooterPill(
                                iconRes = R.drawable.ic_xr_sunroof,
                                title = "天窗透气",
                                active = state.sunroofTilted,
                                onClick = { actions.onTiltSunroof(!state.sunroofTilted) },
                                tokens = tokens,
                                modifier = Modifier.weight(1f),
                            )

                            if (onOpenDvrQr != null) {
                                ModalFooterPill(
                                    iconRes = R.drawable.ic_xr_dashcam,
                                    title = "行车记录",
                                    active = false,
                                    onClick = {
                                        onDismiss()
                                        onOpenDvrQr()
                                    },
                                    tokens = tokens,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            LiquidBentoTile(
                                active = false,
                                onClick = {
                                    onDismiss()
                                    onOpenSettings()
                                },
                                tokens = tokens,
                                cornerRadius = 16.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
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
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_ms_settings, tint = tokens.accentBlue, size = 20.dp)
                                        Text(
                                            text = "设置",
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

private enum class SeatPickerTarget {
    DRIVER_VENT,
    DRIVER_HEAT,
    PASSENGER_VENT,
    PASSENGER_HEAT,
}

private data class SeatPickerSpec(
    val title: String,
    val level: Int,
    val maxLevel: Int,
    val tone: XingruiTileTone,
)

@Composable
private fun SeatLevelTile(
    @DrawableRes iconRes: Int,
    title: String,
    level: Int,
    maxLevel: Int,
    activeTone: XingruiTileTone,
    pickerSelected: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val active = level > 0
    val highlightColor = if (activeTone == XingruiTileTone.WARM_ORANGE) Color(0xFFFF6B2C) else tokens.accentBlue
    if (!active && pickerSelected) {
        // 0 档卡片被点中展开选档条时，用清晰浅色调底 + 高亮主题边框明确指示焦点，杜绝白底隐形
        Box(
            modifier = modifier
                .fillMaxHeight()
                .clip(RoundedCornerShape(XingruiDesignTokens.RadiusCard))
                .background(highlightColor.copy(alpha = if (tokens.darkMode) 0.24f else 0.12f))
                .clickable(onClick = onClick)
                .padding(horizontal = 15.dp, vertical = 13.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.Start,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LvIcon(icon = iconRes, tint = highlightColor, size = 21.dp)
                    Text(
                        text = "调档中",
                        color = highlightColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = title,
                        color = highlightColor,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SeatLevelDots(
                        level = 0,
                        maxLevel = maxLevel,
                        activeColor = highlightColor,
                        inactiveColor = highlightColor.copy(alpha = 0.30f),
                    )
                }
            }
        }
        return
    }

    LiquidBentoTile(
        active = active,
        activeTone = activeTone,
        onClick = onClick,
        tokens = tokens,
        modifier = modifier.fillMaxHeight(),
    ) { fg, sub ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LvIcon(icon = iconRes, tint = fg, size = 21.dp)
                Text(
                    text = if (level > 0) "$level 档" else "关",
                    color = sub,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = title,
                    color = fg,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SeatLevelDots(
                    level = level,
                    maxLevel = maxLevel,
                    activeColor = if (active) Color.White else highlightColor,
                    inactiveColor = if (active) Color.White.copy(alpha = 0.35f) else tokens.inkMuted.copy(alpha = 0.28f),
                )
            }
        }
    }
}

@Composable
private fun ModalActionTile(
    @DrawableRes iconRes: Int,
    title: String,
    stateText: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    activeTone: XingruiTileTone = XingruiTileTone.PRIMARY_BLUE,
) {
    LiquidBentoTile(
        active = active,
        activeTone = activeTone,
        onClick = onClick,
        tokens = tokens,
        modifier = modifier.fillMaxHeight(),
    ) { fg, sub ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.Start,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LvIcon(icon = iconRes, tint = fg, size = 22.dp)
                Text(
                    text = stateText,
                    color = sub,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Text(
                text = title,
                color = fg,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VentHorizontalTile(
    @DrawableRes iconRes: Int,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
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
                .padding(horizontal = if (compact) 8.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp, Alignment.CenterHorizontally),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = if (compact) 19.dp else 21.dp)
            Text(
                text = label,
                color = fg,
                fontSize = if (compact) 17.sp else 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CompactPaxTempStepper(
    tempC: Float,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    tokens: XingruiTokens,
) {
    Row(
        modifier = Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(tokens.cardBg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(40.dp)
                .fillMaxHeight()
                .clickable(onClick = onMinus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "−", color = tokens.coolArrow, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = String.format(Locale.US, "%.1f°", tempC),
            color = tokens.inkPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            style = XingruiDesignTokens.TabularTextStyle,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box(
            modifier = Modifier
                .width(40.dp)
                .fillMaxHeight()
                .clickable(onClick = onPlus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "+", color = tokens.warmArrow, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ModalFooterPill(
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
        cornerRadius = 16.dp,
        modifier = modifier.fillMaxHeight(),
    ) { fg, _ ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            LvIcon(icon = iconRes, tint = fg, size = 20.dp)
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

private const val AUTO_DISMISS_IDLE_MS = 5_000L
