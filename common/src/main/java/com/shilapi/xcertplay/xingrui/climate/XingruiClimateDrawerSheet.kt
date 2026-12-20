package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 苹果液态玻璃全屏滑出舒适车控抽屉（严守 Android 9 E02 零实时高斯模糊红线）：
 * - 视觉材质：多层半透明线性渐变基底 + 顶部 1px 折射线 + 柔光白描边，零 RenderEffect/blur 开销；
 * - 盲操防遮挡：抽屉内任意点击/滑动/拖动滑块均实时续命，手指停止交互 3 秒后自动平滑收起；
 * - 覆盖驾驶模式四档快切、双区空调+座椅冷暖、双静音除雾、雨雾护航+后视镜烘干、老家驻车内循环锁、
 *   四窗 0-100%(含一键 15% 留缝)+天窗起翘/全开/全关+遮阳帘+儿童窗锁+后视镜折叠、深夜护眼蒙层调节。
 */
@Composable
fun XingruiClimateDrawerSheet(
    visible: Boolean,
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    autoDismissDelayMs: Long = AUTO_DISMISS_IDLE_MS,
    pairedPhonesHeader: (@Composable () -> Unit)? = null,
    footerBar: (@Composable () -> Unit)? = null,
) {
    ProvideXingruiDensity {
        var selectedTab by remember { mutableStateOf(ClimateDrawerTab.HVAC_SEAT) }
        var interactionVersion by remember { mutableLongStateOf(0L) }

        val markInteraction = remember {
            { interactionVersion += 1L }
        }

        LaunchedEffect(visible, interactionVersion, autoDismissDelayMs) {
            if (visible && autoDismissDelayMs > 0L) {
                delay(autoDismissDelayMs)
                onDismiss()
            }
        }

        Box(modifier = modifier.fillMaxSize()) {
            // 展开时半透明柔光背板，点击抽屉外区域立即收起；收起态不占位不拦截触摸
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(animationSpec = tween(200)),
                exit = fadeOut(animationSpec = tween(180)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x5205080F))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        ),
                )
            }

            AnimatedVisibility(
                visible = visible,
                enter = slideInHorizontally(
                    animationSpec = tween(240),
                    initialOffsetX = { fullWidth -> fullWidth },
                ) + fadeIn(animationSpec = tween(200)),
                exit = slideOutHorizontally(
                    animationSpec = tween(200),
                    targetOffsetX = { fullWidth -> fullWidth },
                ) + fadeOut(animationSpec = tween(160)),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(vertical = 12.dp, horizontal = 14.dp),
            ) {
                LiquidGlassDrawerContainer(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(min = 520.dp, max = 760.dp)
                        .fillMaxWidth(0.76f)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial)
                                    markInteraction()
                                }
                            }
                        },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 顶栏：标题 + 驾驶模式四档分段液态胶囊 + 收起按钮
                        DrawerTopHeader(
                            state = state,
                            actions = actions,
                            onInteract = markInteraction,
                            onDismiss = onDismiss,
                        )

                        if (pairedPhonesHeader != null) {
                            pairedPhonesHeader()
                        }

                        // 实时状态反馈条（如网关兜底拉起原车设置、冷车 60s 倒计时、雨天关窗等）
                        if (!state.lastStatusBanner.isNullOrBlank()) {
                            StatusFeedbackPill(text = state.lastStatusBanner)
                        }

                        // 三分组液态玻璃分段栏
                        DrawerTabBar(
                            selected = selectedTab,
                            onSelect = {
                                markInteraction()
                                selectedTab = it
                            },
                        )

                        // 内容滚动区
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when (selectedTab) {
                                ClimateDrawerTab.HVAC_SEAT -> HvacAndSeatTabContent(
                                    state = state,
                                    actions = actions,
                                    onInteract = markInteraction,
                                )
                                ClimateDrawerTab.DEFOG_WEATHER -> DefogAndWeatherTabContent(
                                    state = state,
                                    actions = actions,
                                    onInteract = markInteraction,
                                )
                                ClimateDrawerTab.WINDOWS_SHIELD -> WindowsAndShieldTabContent(
                                    state = state,
                                    actions = actions,
                                    onInteract = markInteraction,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        }

                        if (footerBar != null) {
                            footerBar()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiquidGlassDrawerContainer(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xEB222836),
                        Color(0xF0141822),
                        Color(0xF210131B),
                    ),
                ),
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0x66FFFFFF),
                        Color(0x26FFFFFF),
                        Color(0x14FFFFFF),
                    ),
                ),
                shape = shape,
            ),
    ) {
        // 顶部 1px 液态玻璃折射高光带（零实时模糊，低耗 GPU 渐变）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color(0x00FFFFFF),
                            Color(0x88FFFFFF),
                            Color(0x00FFFFFF),
                        ),
                    ),
                ),
        )
        content()
    }
}

@Composable
private fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    accentColor: Color = GlassAccentBlue,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val bgBrush = if (highlighted) {
        Brush.verticalGradient(
            colors = listOf(
                accentColor.copy(alpha = 0.28f),
                accentColor.copy(alpha = 0.12f),
            ),
        )
    } else {
        Brush.verticalGradient(
            colors = listOf(
                Color(0x24FFFFFF),
                Color(0x12FFFFFF),
            ),
        )
    }
    val borderColor = if (highlighted) accentColor.copy(alpha = 0.72f) else Color(0x2EFFFFFF)
    Box(
        modifier = modifier
            .clip(shape)
            .background(bgBrush)
            .border(width = 0.9.dp, color = borderColor, shape = shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        content()
    }
}

@Composable
private fun DrawerTopHeader(
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onInteract: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LvIcon(icon = R.drawable.ic_ms_directions_car, tint = GlassAccentBlue, size = 20.dp)
                Text(
                    text = "星瑞舒适车控",
                    color = GlassTextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "· ${state.formatCapsuleSummary()}",
                    color = GlassTextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 点火自动恢复偏爱驾驶模式快捷开关
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x1CFFFFFF))
                        .border(0.8.dp, Color(0x2EFFFFFF), RoundedCornerShape(999.dp))
                        .clickable {
                            onInteract()
                            actions.onToggleAutoRestoreDriveMode(!state.autoRestoreDriveModeOnIgnition)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (state.autoRestoreDriveModeOnIgnition) GlassAccentGreen else Color(0x66FFFFFF),
                            ),
                    )
                    Text(
                        text = if (state.autoRestoreDriveModeOnIgnition) {
                            "点火自动恢复「${state.preferredDriveMode.label}」"
                        } else {
                            "点火不自动切模式"
                        },
                        color = GlassTextPrimary,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0x24FFFFFF))
                        .border(0.8.dp, Color(0x3DFFFFFF), CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    LvIcon(icon = R.drawable.ic_ms_close, tint = GlassTextPrimary, size = 18.dp)
                }
            }
        }

        // 四档驾驶模式分段胶囊（经济 / 舒适 / 运动 / 智能）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0x1AFFFFFF))
                .border(0.8.dp, Color(0x29FFFFFF), RoundedCornerShape(16.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            XingruiVehicleActuator.DriveMode.entries.forEach { mode ->
                val selected = state.driveMode == mode
                val accent = when (mode) {
                    XingruiVehicleActuator.DriveMode.ECO -> GlassAccentGreen
                    XingruiVehicleActuator.DriveMode.COMFORT -> GlassAccentBlue
                    XingruiVehicleActuator.DriveMode.SPORT -> GlassAccentOrange
                    XingruiVehicleActuator.DriveMode.SMART -> GlassAccentPurple
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (selected) accent.copy(alpha = 0.36f) else Color.Transparent,
                        )
                        .border(
                            width = if (selected) 1.dp else 0.dp,
                            color = if (selected) accent.copy(alpha = 0.85f) else Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                        )
                        .clickable {
                            onInteract()
                            actions.onSelectDriveMode(mode)
                            actions.onSetPreferredDriveMode(mode)
                        }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = mode.label,
                        color = if (selected) Color.White else GlassTextSecondary,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusFeedbackPill(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x265AC8FA))
            .border(0.8.dp, Color(0x555AC8FA), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(GlassAccentBlue),
        )
        Text(
            text = text,
            color = GlassTextPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DrawerTabBar(
    selected: ClimateDrawerTab,
    onSelect: (ClimateDrawerTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x16FFFFFF))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ClimateDrawerTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (isSelected) Color(0x33FFFFFF) else Color.Transparent)
                    .clickable { onSelect(tab) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = tab.title,
                    color = if (isSelected) GlassTextPrimary else GlassTextSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

// ==================== Tab 1: 空调与座椅 ====================

@Composable
private fun HvacAndSeatTabContent(
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onInteract: () -> Unit,
) {
    // 双区温度行
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TemperatureZoneCard(
            title = if (state.dualZoneSync) "双区同步温度" else "主驾设定温度",
            tempC = state.driverTempC,
            onDecrease = {
                onInteract()
                actions.onSetDriverTemp(state.driverTempC - XingruiVehicleActuator.TEMP_STEP_C)
            },
            onIncrease = {
                onInteract()
                actions.onSetDriverTemp(state.driverTempC + XingruiVehicleActuator.TEMP_STEP_C)
            },
            modifier = Modifier.weight(1f),
        )
        TemperatureZoneCard(
            title = "副驾设定温度",
            tempC = state.passengerTempC,
            onDecrease = {
                onInteract()
                actions.onSetPassengerTemp(state.passengerTempC - XingruiVehicleActuator.TEMP_STEP_C)
            },
            onIncrease = {
                onInteract()
                actions.onSetPassengerTemp(state.passengerTempC + XingruiVehicleActuator.TEMP_STEP_C)
            },
            modifier = Modifier.weight(1f),
        )
    }

    // 风量 1-9 + A/C + 双区同步
    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "空调风量 · ${state.fanSpeed} 档",
                    color = GlassTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassToggleChip(
                        label = "A/C 制冷",
                        active = state.acEnabled,
                        accent = GlassAccentBlue,
                        onClick = {
                            onInteract()
                            actions.onToggleAc(!state.acEnabled)
                        },
                    )
                    GlassToggleChip(
                        label = "双区同步",
                        active = state.dualZoneSync,
                        accent = GlassAccentPurple,
                        onClick = {
                            onInteract()
                            actions.onToggleDualZoneSync(!state.dualZoneSync)
                        },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for (lvl in XingruiVehicleActuator.FAN_SPEED_MIN..XingruiVehicleActuator.FAN_SPEED_MAX) {
                    val active = lvl <= state.fanSpeed
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (active) GlassAccentBlue.copy(alpha = 0.42f) else Color(0x1AFFFFFF),
                            )
                            .border(
                                width = 0.8.dp,
                                color = if (active) GlassAccentBlue else Color(0x26FFFFFF),
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable {
                                onInteract()
                                actions.onSetFanSpeed(lvl)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = lvl.toString(),
                            color = if (active) Color.White else GlassTextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            // 吹风方向 1-7
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                XingruiVehicleActuator.FanDirection.entries.forEach { dir ->
                    val active = state.fanDirection == dir
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (active) Color(0x385AC8FA) else Color(0x16FFFFFF),
                            )
                            .border(
                                width = 0.8.dp,
                                color = if (active) GlassAccentBlue else Color(0x24FFFFFF),
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable {
                                onInteract()
                                actions.onSetFanDirection(dir)
                            }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = dir.label,
                            color = if (active) Color.White else GlassTextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    // 主副驾 3 档通风与加热 + 副驾重力占用标识
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SeatComfortCard(
            title = "主驾座椅",
            subtitle = state.cabinTempC?.let { "舱温 ${String.format(Locale.US, "%.1f°C", it)}" } ?: "自动温控就绪",
            ventLevel = state.driverSeatVentLevel,
            heatLevel = state.driverSeatHeatLevel,
            onVentChange = {
                onInteract()
                actions.onSetDriverSeatVent(it)
            },
            onHeatChange = {
                onInteract()
                actions.onSetDriverSeatHeat(it)
            },
            modifier = Modifier.weight(1f),
        )
        val paxStatus = when (state.passengerOccupied) {
            true -> "重力感应：有人"
            false -> "重力感应：无人省电"
            null -> "重力感应：待回读"
        }
        SeatComfortCard(
            title = "副驾座椅",
            subtitle = paxStatus,
            ventLevel = state.passengerSeatVentLevel,
            heatLevel = state.passengerSeatHeatLevel,
            onVentChange = {
                onInteract()
                actions.onSetPassengerSeatVent(it)
            },
            onHeatChange = {
                onInteract()
                actions.onSetPassengerSeatHeat(it)
            },
            modifier = Modifier.weight(1f),
        )
    }

    // 内外循环与「老家异味驻车锁死内循环」
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        highlighted = state.hometownOdorLockRecircInPark,
        accentColor = GlassAccentOrange,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (state.oxygenRefreshActive) "空气循环 · 巡航换氧中" else "空气内外循环",
                    color = GlassTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    XingruiVehicleActuator.RecirculationMode.entries.forEach { mode ->
                        GlassToggleChip(
                            label = mode.label,
                            active = state.recirculationMode == mode,
                            accent = GlassAccentBlue,
                            onClick = {
                                onInteract()
                                actions.onSetRecirculation(mode)
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "老家异味驻车锁死内循环",
                        color = GlassTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "开启后挂 P 档与熄火前强锁内循环挡板，阻隔车外异味",
                        color = GlassTextSecondary,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = state.hometownOdorLockRecircInPark,
                    onCheckedChange = {
                        onInteract()
                        actions.onToggleHometownOdorLock(it)
                    },
                    colors = glassSwitchColors(GlassAccentOrange),
                )
            }
        }
    }
}

@Composable
private fun TemperatureZoneCard(
    title: String,
    tempC: Float,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LiquidGlassCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text = title, color = GlassTextSecondary, fontSize = 12.sp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StepCircleButton(symbol = "−", onClick = onDecrease)
                Text(
                    text = XingruiVehicleActuator.formatTemp(tempC),
                    color = GlassTextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                StepCircleButton(symbol = "+", onClick = onIncrease)
            }
        }
    }
}

@Composable
private fun StepCircleButton(
    symbol: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(Color(0x28FFFFFF))
            .border(0.9.dp, Color(0x40FFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            color = GlassTextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SeatComfortCard(
    title: String,
    subtitle: String,
    ventLevel: Int,
    heatLevel: Int,
    onVentChange: (Int) -> Unit,
    onHeatChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LiquidGlassCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = title, color = GlassTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(text = subtitle, color = GlassTextSecondary, fontSize = 11.sp)
            }
            SeatLevelSelectorRow(
                label = "通风",
                level = ventLevel,
                accent = GlassAccentBlue,
                onSelect = onVentChange,
            )
            SeatLevelSelectorRow(
                label = "加热",
                level = heatLevel,
                accent = GlassAccentOrange,
                onSelect = onHeatChange,
            )
        }
    }
}

@Composable
private fun SeatLevelSelectorRow(
    label: String,
    level: Int,
    accent: Color,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text = label, color = GlassTextSecondary, fontSize = 12.sp, modifier = Modifier.width(34.dp))
        for (i in 0..3) {
            val active = level == i
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active && i > 0) accent.copy(alpha = 0.42f) else if (active) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                    .border(
                        width = 0.8.dp,
                        color = if (active && i > 0) accent else Color(0x26FFFFFF),
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable { onSelect(i) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (i == 0) "关" else "${i}档",
                    color = if (active) Color.White else GlassTextSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

// ==================== Tab 2: 除雾与雨雾 ====================

@Composable
private fun DefogAndWeatherTabContent(
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onInteract: () -> Unit,
) {
    // 双静音除雾 + 雨雾护航三连卡
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SceneActionCard(
            title = "静音速除雾",
            detail = "24.0°C · A/C 开\n外循环 · 吹窗 2 档",
            active = state.activeDefogPreset == DefogPreset.SILENT_FAST_DEFOG,
            accent = GlassAccentBlue,
            onClick = {
                onInteract()
                actions.onActivateSilentFastDefog()
            },
            modifier = Modifier.weight(1f),
        )
        val warmSub = if (state.warmDefogPhase == WarmDefogPhase.COLD_AC_PRE_DEHUMIDIFY) {
            "冷车除湿倒计时 ${state.warmDefogPreDehumidifyRemainingSec}s\n随后切 25.0°C 暖风"
        } else {
            "25.0°C · 关 A/C\n冷车先 60s 除湿"
        }
        SceneActionCard(
            title = "暖风护玻璃",
            detail = warmSub,
            active = state.activeDefogPreset == DefogPreset.WARM_GLASS_DEFOG,
            accent = GlassAccentOrange,
            onClick = {
                onInteract()
                actions.onActivateWarmGlassDefog()
            },
            modifier = Modifier.weight(1f),
        )
        SceneActionCard(
            title = "雨雾护航",
            detail = if (state.fogLightsEnabled) "雾灯已开 + 静音除雾\n熄火自动复位关雾灯" else "前后雾灯 + 静音除雾\n一键同步护航",
            active = state.activeDefogPreset == DefogPreset.RAIN_FOG_ESCORT || state.fogLightsEnabled,
            accent = GlassAccentRed,
            onClick = {
                onInteract()
                actions.onToggleRainFogEscort(!(state.activeDefogPreset == DefogPreset.RAIN_FOG_ESCORT || state.fogLightsEnabled))
            },
            modifier = Modifier.weight(1f),
        )
    }

    // 外后视镜电加热 + 中大雨自动烘干 + 飘雨自动关窗
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        highlighted = state.mirrorHeatEnabled,
        accentColor = GlassAccentOrange,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.mirrorHeatEnabled && state.mirrorHeatRemainingSec > 0) {
                            "外后视镜烘干中 · 剩余 ${formatCountdown(state.mirrorHeatRemainingSec)}"
                        } else {
                            "外后视镜电加热 / 后挡除霜"
                        },
                        color = GlassTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "当前雨量等级：${rainLevelLabel(state.rainLevel)}（中大雨自动烘干 10 分钟并自动关闭）",
                        color = GlassTextSecondary,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = state.mirrorHeatEnabled,
                    onCheckedChange = {
                        onInteract()
                        actions.onToggleMirrorHeat(it)
                    },
                    colors = glassSwitchColors(GlassAccentOrange),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassToggleChip(
                    label = "中大雨自动烘干后视镜",
                    active = state.autoMirrorHeatOnHeavyRain,
                    accent = GlassAccentBlue,
                    onClick = {
                        onInteract()
                        actions.onToggleAutoMirrorHeatOnRain(!state.autoMirrorHeatOnHeavyRain)
                    },
                )
                GlassToggleChip(
                    label = "飘雨单次自动关严四窗天窗",
                    active = state.autoCloseWindowsOnRain,
                    accent = GlassAccentGreen,
                    onClick = {
                        onInteract()
                        actions.onToggleAutoCloseWindowsOnRain(!state.autoCloseWindowsOnRain)
                    },
                )
            }
        }
    }
}

@Composable
private fun SceneActionCard(
    title: String,
    detail: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LiquidGlassCard(
        modifier = modifier.clickable(onClick = onClick),
        highlighted = active,
        accentColor = accent,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    color = GlassTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (active) accent else Color(0x44FFFFFF)),
                )
            }
            Text(
                text = detail,
                color = GlassTextSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
            )
        }
    }
}

// ==================== Tab 3: 门窗与护眼 ====================

@Composable
private fun WindowsAndShieldTabContent(
    state: ClimateCockpitState,
    actions: ClimateDrawerActions,
    onInteract: () -> Unit,
) {
    // 快捷门窗 + 儿童窗锁 + 外后视镜折叠
    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassActionPill(
                    label = "一键 15% 留缝微通风",
                    accent = GlassAccentBlue,
                    highlighted = state.windowFlPercent == XingruiClimateController.MICRO_VENTILATION_PERCENT &&
                        state.windowFrPercent == XingruiClimateController.MICRO_VENTILATION_PERCENT,
                    onClick = {
                        onInteract()
                        actions.onApplyMicroVentilation15()
                    },
                    modifier = Modifier.weight(1f),
                )
                GlassActionPill(
                    label = "一键全关四窗",
                    accent = GlassAccentGreen,
                    highlighted = false,
                    onClick = {
                        onInteract()
                        actions.onCloseAllWindows()
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WindowSliderColumn(
                    label = "主驾窗",
                    percent = state.windowFlPercent,
                    onValueFinished = {
                        onInteract()
                        actions.onSetWindowPosition(XingruiVehicleActuator.WindowZone.FRONT_LEFT, it)
                    },
                    modifier = Modifier.weight(1f),
                )
                WindowSliderColumn(
                    label = "副驾窗",
                    percent = state.windowFrPercent,
                    onValueFinished = {
                        onInteract()
                        actions.onSetWindowPosition(XingruiVehicleActuator.WindowZone.FRONT_RIGHT, it)
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WindowSliderColumn(
                    label = "左后窗",
                    percent = state.windowRlPercent,
                    onValueFinished = {
                        onInteract()
                        actions.onSetWindowPosition(XingruiVehicleActuator.WindowZone.REAR_LEFT, it)
                    },
                    modifier = Modifier.weight(1f),
                )
                WindowSliderColumn(
                    label = "右后窗",
                    percent = state.windowRrPercent,
                    onValueFinished = {
                        onInteract()
                        actions.onSetWindowPosition(XingruiVehicleActuator.WindowZone.REAR_RIGHT, it)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // 全景天窗起翘/全开/全关 + 遮阳帘 + 儿童窗锁 + 外后视镜折叠
    LiquidGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "全景天窗 · ${if (state.sunroofTilted) "起翘透气" else "${state.sunroofPercent}%"}",
                    color = GlassTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassToggleChip(
                        label = "起翘",
                        active = state.sunroofTilted,
                        accent = GlassAccentBlue,
                        onClick = {
                            onInteract()
                            actions.onTiltSunroof(!state.sunroofTilted)
                        },
                    )
                    GlassToggleChip(
                        label = "全开",
                        active = state.sunroofPercent == 100 && !state.sunroofTilted,
                        accent = GlassAccentGreen,
                        onClick = {
                            onInteract()
                            actions.onOpenSunroofFull()
                        },
                    )
                    GlassToggleChip(
                        label = "全关",
                        active = state.sunroofPercent == 0 && !state.sunroofTilted,
                        accent = GlassAccentPurple,
                        onClick = {
                            onInteract()
                            actions.onCloseSunroofFull()
                        },
                    )
                }
            }

            WindowSliderColumn(
                label = "全景天窗开度",
                percent = state.sunroofPercent,
                onValueFinished = {
                    onInteract()
                    actions.onSetSunroofPercent(it)
                },
                modifier = Modifier.fillMaxWidth(),
            )

            WindowSliderColumn(
                label = "天窗电动遮阳帘",
                percent = state.sunshadePercent,
                onValueFinished = {
                    onInteract()
                    actions.onSetSunshadePercent(it)
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassActionPill(
                    label = if (state.rearChildWindowLocked) "后排儿童窗锁：已锁止" else "后排儿童窗锁：未锁定",
                    accent = GlassAccentRed,
                    highlighted = state.rearChildWindowLocked,
                    onClick = {
                        onInteract()
                        actions.onToggleChildWindowLock(!state.rearChildWindowLocked)
                    },
                    modifier = Modifier.weight(1f),
                )
                GlassActionPill(
                    label = if (state.mirrorFolded) "外后视镜：已折叠" else "外后视镜：展开态",
                    accent = GlassAccentBlue,
                    highlighted = state.mirrorFolded,
                    onClick = {
                        onInteract()
                        actions.onToggleMirrorFold(!state.mirrorFolded)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    // 深夜高速极暗柔光护眼蒙层
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        highlighted = state.nightEyeShieldEnabled,
        accentColor = GlassAccentPurple,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "深夜高速极暗护眼蒙层",
                        color = GlassTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "压暗度 ${state.nightEyeShieldDimPercent}%（15%~65% 柔光透传，绝不拦截 CarPlay 点击）",
                        color = GlassTextSecondary,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = state.nightEyeShieldEnabled,
                    onCheckedChange = {
                        onInteract()
                        actions.onToggleNightEyeShield(it)
                    },
                    colors = glassSwitchColors(GlassAccentPurple),
                )
            }

            var localDim by remember(state.nightEyeShieldDimPercent) {
                mutableFloatStateOf(state.nightEyeShieldDimPercent.toFloat())
            }
            Slider(
                value = localDim,
                onValueChange = {
                    onInteract()
                    localDim = it
                    actions.onSetNightEyeShieldDimPercent(it.roundToInt())
                },
                valueRange = ClimatePreferences.MIN_NIGHT_SHIELD_DIM_PERCENT.toFloat()..
                    ClimatePreferences.MAX_NIGHT_SHIELD_DIM_PERCENT.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = GlassAccentPurple,
                    inactiveTrackColor = Color(0x33FFFFFF),
                ),
            )
        }
    }
}

@Composable
private fun WindowSliderColumn(
    label: String,
    percent: Int,
    onValueFinished: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var sliderPos by remember(percent) { mutableFloatStateOf(percent.toFloat()) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, color = GlassTextSecondary, fontSize = 12.sp)
            Text(
                text = "${sliderPos.roundToInt()}%",
                color = GlassTextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = sliderPos,
            onValueChange = { sliderPos = it },
            onValueChangeFinished = { onValueFinished(sliderPos.roundToInt()) },
            valueRange = 0f..100f,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = GlassAccentBlue,
                inactiveTrackColor = Color(0x2EFFFFFF),
            ),
        )
    }
}

@Composable
private fun GlassToggleChip(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) accent.copy(alpha = 0.36f) else Color(0x1AFFFFFF))
            .border(
                width = 0.8.dp,
                color = if (active) accent.copy(alpha = 0.85f) else Color(0x2EFFFFFF),
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) Color.White else GlassTextSecondary,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun GlassActionPill(
    label: String,
    accent: Color,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (highlighted) accent.copy(alpha = 0.36f) else Color(0x1CFFFFFF))
            .border(
                width = 0.9.dp,
                color = if (highlighted) accent else Color(0x30FFFFFF),
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (highlighted) Color.White else GlassTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun glassSwitchColors(accent: Color) = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = accent,
    uncheckedThumbColor = Color(0xFFE5E7EB),
    uncheckedTrackColor = Color(0x33FFFFFF),
    uncheckedBorderColor = Color(0x40FFFFFF),
)

private fun rainLevelLabel(level: Int): String = when (level) {
    0 -> "无雨"
    1 -> "小雨"
    2 -> "中雨"
    3 -> "大雨"
    else -> "未知"
}

private fun formatCountdown(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val min = safe / 60
    val sec = safe % 60
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

private const val AUTO_DISMISS_IDLE_MS = 3_000L

private val GlassTextPrimary = Color(0xFFF5F7FA)
private val GlassTextSecondary = Color(0xB3D4DCE8)
private val GlassAccentBlue = Color(0xFF5AC8FA)
private val GlassAccentGreen = Color(0xFF30D158)
private val GlassAccentOrange = Color(0xFFFF9F0A)
private val GlassAccentRed = Color(0xFFFF453A)
private val GlassAccentPurple = Color(0xFFBF5AF2)
