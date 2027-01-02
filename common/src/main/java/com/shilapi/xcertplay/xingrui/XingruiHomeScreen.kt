package com.shilapi.xcertplay.xingrui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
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
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

/** 全屏 CarPlay 自动连接动画舞台阶段（纯模型，供 UI 与 JVM 单测共用）。 */
enum class AutoConnectStage {
    MISSING_MFI,
    PREPARING_CHANNEL,
    CONNECTING_PHONE,
    ESTABLISHING_STREAM,
    FAILED_RETRY,
}

data class AutoConnectUiModel(
    val stage: AutoConnectStage,
    val title: String,
    val subtitle: String,
    val activeStepIndex: Int, // 0=无线通道, 1=手机握手, 2=CarPlay画面, -1=异常/缺件
    val animatePulse: Boolean,
    val showPrimaryAction: Boolean,
    val primaryActionLabel: String,
)

/**
 * 纯函数：把底层 CarPlayStatus 映射为简洁直观的全屏自动连接舞台文案、进度与按钮显隐。
 * 核心防误触原则：后台正在自动连接时绝不显示「立即连接」按钮，避免车主误触把正在握手的会话掐断重来；
 * 仅在缺证书或自动重试耗尽时呈现主动作按钮。
 */
fun resolveAutoConnectUiModel(
    status: CarPlayStatus?,
    mfiReady: Boolean,
    reconnectExhausted: Boolean,
    wireless: Boolean,
    targetPhoneName: String?,
    fallbackStatusText: String = "",
): AutoConnectUiModel {
    val cleanPhone = targetPhoneName?.trim()?.takeIf { it.isNotEmpty() }
    if (!mfiReady) {
        return AutoConnectUiModel(
            stage = AutoConnectStage.MISSING_MFI,
            title = "待导入本地连接证书",
            subtitle = "插入含证书的 U 盘后点下方按钮自动识别",
            activeStepIndex = -1,
            animatePulse = false,
            showPrimaryAction = true,
            primaryActionLabel = "导入连接证书",
        )
    }
    if (reconnectExhausted) {
        val reason = fallbackStatusText.trim().takeIf { it.isNotEmpty() }
            ?: "请确认 iPhone 蓝牙与 Wi-Fi 已开启后重试"
        return AutoConnectUiModel(
            stage = AutoConnectStage.FAILED_RETRY,
            title = "未能自动连接 iPhone",
            subtitle = reason,
            activeStepIndex = -1,
            animatePulse = false,
            showPrimaryAction = true,
            primaryActionLabel = "重试连接",
        )
    }
    val phoneHint = if (wireless) {
        "正在后台自动连接，保持 iPhone 蓝牙与 Wi-Fi 开启即可"
    } else {
        "请通过数据线连接你的 iPhone，自动拉起投屏"
    }
    return when (status) {
        is CarPlayStatus.RunningWireless,
        CarPlayStatus.WirelessActive,
        CarPlayStatus.RunningControl,
        -> AutoConnectUiModel(
            stage = AutoConnectStage.ESTABLISHING_STREAM,
            title = if (cleanPhone != null) "正在进入 $cleanPhone 的 CarPlay…" else "正在建立 CarPlay 画面…",
            subtitle = "无线通道已握手成功，画面马上就绪",
            activeStepIndex = 2,
            animatePulse = true,
            showPrimaryAction = false,
            primaryActionLabel = "",
        )
        CarPlayStatus.WaitingForPairedIphone,
        CarPlayStatus.AttachingNetwork,
        CarPlayStatus.ConnectingBluetooth,
        CarPlayStatus.DiscoveringIphone,
        CarPlayStatus.WaitingForIphone,
        CarPlayStatus.Pairing,
        CarPlayStatus.ConnectingControl,
        -> AutoConnectUiModel(
            stage = AutoConnectStage.CONNECTING_PHONE,
            title = if (cleanPhone != null) "正在自动连接 $cleanPhone…" else "正在自动连接你的 iPhone…",
            subtitle = phoneHint,
            activeStepIndex = 1,
            animatePulse = true,
            showPrimaryAction = false,
            primaryActionLabel = "",
        )
        CarPlayStatus.StartingHotspot,
        is CarPlayStatus.HotspotReady,
        CarPlayStatus.DiscoveringMfi,
        CarPlayStatus.WaitingForMfi,
        CarPlayStatus.RequestingMfiPermission,
        CarPlayStatus.MfiReady,
        null,
        -> AutoConnectUiModel(
            stage = AutoConnectStage.PREPARING_CHANNEL,
            title = if (wireless) "正在开启 5GHz 无线通道…" else "正在准备 CarPlay 连接…",
            subtitle = phoneHint,
            activeStepIndex = 0,
            animatePulse = true,
            showPrimaryAction = false,
            primaryActionLabel = "",
        )
        is CarPlayStatus.Failed -> AutoConnectUiModel(
            stage = AutoConnectStage.CONNECTING_PHONE,
            title = "正在自动重连你的 iPhone…",
            subtitle = phoneHint,
            activeStepIndex = 1,
            animatePulse = true,
            showPrimaryAction = false,
            primaryActionLabel = "",
        )
        else -> AutoConnectUiModel(
            stage = AutoConnectStage.CONNECTING_PHONE,
            title = if (cleanPhone != null) "正在自动连接 $cleanPhone…" else "正在自动连接 CarPlay…",
            subtitle = phoneHint,
            activeStepIndex = 1,
            animatePulse = true,
            showPrimaryAction = false,
            primaryActionLabel = "",
        )
    }
}

/**
 * 全屏「CarPlay 自动连接中」液态玻璃动画舞台：
 * - 一进 App 即呈现正中央 Apple CarPlay 官方翡翠绿动态脉冲徽章 + 实时三步进度指示，后台全程自动连接；
 * - 连接中彻底隐藏易误触的「立即连接」按钮（避免中途打断握手重来），仅在缺证书或重试耗尽时展示主按钮；
 * - 底部提供极简液态玻璃悬浮 Dock：一键呼出座舱空调浮层、记录仪与视频、设置、原车桌面与退出；
 * - 一旦 CarPlay 视频首帧到达即刻淡出卸载，投屏期 0 动画开销。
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
    carPlayStatus: CarPlayStatus? = null,
    reconnectExhausted: Boolean = false,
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

        val targetPhone = remember(pairedPhones) {
            pairedPhones.firstOrNull { it.isActiveCarPlay }
                ?: pairedPhones.firstOrNull { it.isPreferred }
                ?: pairedPhones.firstOrNull()
        }
        val uiModel = remember(
            carPlayStatus,
            mfiReady,
            reconnectExhausted,
            wireless,
            targetPhone?.displayName,
            statusText,
        ) {
            resolveAutoConnectUiModel(
                status = carPlayStatus,
                mfiReady = mfiReady,
                reconnectExhausted = reconnectExhausted,
                wireless = wireless,
                targetPhoneName = targetPhone?.displayName,
                fallbackStatusText = statusText,
            )
        }

        val tempBadgeText = remember(climateState.driverTempC, climateState.hvacPowerOn) {
            if (climateState.hvacPowerOn) {
                String.format(Locale.US, "%.1f°", climateState.driverTempC)
            } else {
                ""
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
                    .padding(horizontal = 36.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // ==================== 顶栏：极简品牌标识 + 时钟 ====================
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        XingruiGeelyShieldLogo(size = 28.dp, tint = tokens.inkSecondary)
                        Text(
                            text = "星瑞 CarPlay",
                            color = tokens.inkPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(tokens.brandGreenSoft)
                                .padding(horizontal = 14.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = if (wireless) "5GHz 无线" else "USB 有线",
                                color = tokens.brandGreenText,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    Text(
                        text = clockText,
                        color = tokens.inkSecondary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Medium,
                        style = XingruiDesignTokens.TabularTextStyle,
                    )
                }

                // ==================== 中央全屏动态舞台：CarPlay 脉冲徽章 + 实时自动连接进度 ====================
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CarPlayAutoConnectEmblem(
                        animating = uiModel.animatePulse,
                        warning = !mfiReady || reconnectExhausted,
                        darkMode = darkMode,
                    )

                    Spacer(Modifier.height(22.dp))

                    Text(
                        text = uiModel.title,
                        color = tokens.inkPrimary,
                        fontSize = 36.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = uiModel.subtitle,
                        color = tokens.inkSecondary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (uiModel.activeStepIndex >= 0) {
                        Spacer(Modifier.height(22.dp))
                        AutoConnectStepIndicator(
                            activeStep = uiModel.activeStepIndex,
                            wireless = wireless,
                            tokens = tokens,
                        )
                    }

                    if (uiModel.showPrimaryAction) {
                        Spacer(Modifier.height(24.dp))
                        LiquidBentoTile(
                            active = true,
                            activeTone = XingruiTileTone.PRIMARY_BLUE,
                            onClick = onReconnect,
                            tokens = tokens,
                            cornerRadius = 32.dp,
                            modifier = Modifier
                                .height(64.dp)
                                .width(260.dp),
                        ) { fg, _ ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = uiModel.primaryActionLabel,
                                    color = fg,
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    } else if (pairedPhones.isNotEmpty()) {
                        Spacer(Modifier.height(22.dp))
                        PairedIphoneQuickSwitchRow(
                            phones = pairedPhones,
                            darkMode = darkMode,
                            onSelectPhone = onSelectPairedPhone,
                            centered = true,
                        )
                    }
                }

                // ==================== 底部极简悬浮液态玻璃 Dock（空调 / 记录仪 / 设置 / 原车 / 退出） ====================
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 36.dp,
                    modifier = Modifier.height(74.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DockPillAction(
                            label = if (tempBadgeText.isNotEmpty()) "座舱空调 · $tempBadgeText" else "座舱空调",
                            tokens = tokens,
                            onClick = onOpenClimateDrawer,
                        )
                        DockPillAction(
                            label = "记录仪与视频",
                            tokens = tokens,
                            onClick = onOpenDvrCenter,
                        )
                        DockPillAction(
                            label = "设置",
                            tokens = tokens,
                            onClick = onOpenSettings,
                        )
                        DockPillAction(
                            label = "原车桌面",
                            tokens = tokens,
                            onClick = onReturnCarHome,
                        )
                        DockPillAction(
                            label = "退出",
                            tokens = tokens,
                            danger = true,
                            onClick = onOneClickRestoreExit,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DockPillAction(
    label: String,
    tokens: XingruiTokens,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    LiquidBentoTile(
        active = false,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 28.dp,
        modifier = Modifier.fillMaxHeight(),
    ) { fg, _ ->
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (danger) tokens.dangerRed else fg,
                fontSize = 21.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AutoConnectStepIndicator(
    activeStep: Int,
    wireless: Boolean,
    tokens: XingruiTokens,
) {
    val steps = remember(wireless) {
        if (wireless) listOf("5GHz 通道", "iPhone 握手", "CarPlay 画面")
        else listOf("USB 认证", "iPhone 握手", "CarPlay 画面")
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        steps.forEachIndexed { idx, label ->
            val done = idx < activeStep
            val current = idx == activeStep
            val dotColor = when {
                done -> tokens.iosSwitchGreen
                current -> tokens.accentBlue
                else -> tokens.inkMuted.copy(alpha = 0.45f)
            }
            val textColor = when {
                done -> tokens.brandGreenText
                current -> tokens.inkPrimary
                else -> tokens.inkMuted
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(if (current) 10.dp else 8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = label,
                    color = textColor,
                    fontSize = 18.sp,
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
            if (idx < steps.lastIndex) {
                Box(
                    modifier = Modifier
                        .width(26.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(
                            if (done) tokens.iosSwitchGreen.copy(alpha = 0.65f)
                            else tokens.hairline,
                        ),
                )
            }
        }
    }
}

/**
 * Apple 官方风翡翠绿 CarPlay 动态自动连接徽章：
 * - 3 层错峰扩散柔和光波 + 旋转扫光弧 + 中心微呼吸浮感；
 * - 仅在未出画面时组合运行，CarPlay 首帧到达即销毁零开销。
 */
@Composable
private fun CarPlayAutoConnectEmblem(
    animating: Boolean,
    warning: Boolean,
    darkMode: Boolean,
) {
    val ringColor = when {
        warning -> XingruiDesignTokens.AccentSunAmber
        darkMode -> Color(0xFF34D058)
        else -> Color(0xFF28CD41)
    }
    val tileBrush = remember(warning) {
        if (warning) {
            Brush.linearGradient(
                colors = listOf(Color(0xFFFFB340), Color(0xFFFF8A00)),
            )
        } else {
            Brush.linearGradient(
                colors = listOf(Color(0xFF43E26A), Color(0xFF1DB954)),
            )
        }
    }

    var badgeScale = 1f
    Box(
        modifier = Modifier.size(236.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (animating) {
            val transition = rememberInfiniteTransition(label = "carplay-autoconnect")
            val pulsePhase by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "pulse",
            )
            val sweepAngle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "sweep",
            )
            val breatheScale by transition.animateFloat(
                initialValue = 0.985f,
                targetValue = 1.025f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "breathe",
            )
            badgeScale = breatheScale

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val maxR = size.minDimension / 2f
                val baseR = maxR * 0.48f
                for (wave in 0 until 3) {
                    val p = (pulsePhase + wave / 3f) % 1f
                    val radius = baseR + (maxR - baseR) * p
                    val alpha = (1f - p) * (1f - p) * (if (darkMode) 0.42f else 0.34f)
                    drawCircle(
                        color = ringColor.copy(alpha = alpha),
                        radius = radius,
                        center = center,
                        style = Stroke(width = (3.5f - p * 1.8f).coerceAtLeast(1.2f).dp.toPx()),
                    )
                }
                val arcR = baseR + 14.dp.toPx()
                drawArc(
                    color = ringColor.copy(alpha = if (darkMode) 0.72f else 0.62f),
                    startAngle = sweepAngle,
                    sweepAngle = 78f,
                    useCenter = false,
                    topLeft = Offset(center.x - arcR, center.y - arcR),
                    size = Size(arcR * 2f, arcR * 2f),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val baseR = size.minDimension / 2f * 0.48f
                drawCircle(
                    color = ringColor.copy(alpha = 0.14f),
                    radius = baseR + 22.dp.toPx(),
                    center = center,
                )
            }
        }

        // 中心 Apple CarPlay 翡翠绿圆角徽章（C 型环弧 + 圆角右向播放箭头）
        Box(
            modifier = Modifier
                .size(116.dp)
                .graphicsLayer {
                    scaleX = badgeScale
                    scaleY = badgeScale
                }
                .shadow(
                    elevation = 20.dp,
                    shape = RoundedCornerShape(30.dp),
                    ambientColor = ringColor.copy(alpha = 0.35f),
                    spotColor = ringColor.copy(alpha = 0.35f),
                )
                .clip(RoundedCornerShape(30.dp))
                .background(tileBrush),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(86.dp)) {
                val w = size.width
                val h = size.height
                val cx = w * 0.5f
                val cy = h * 0.5f
                val ringR = w * 0.33f
                // 顶部淡淡高光玻璃感
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.24f), Color.Transparent),
                        startY = 0f,
                        endY = h * 0.45f,
                    ),
                    cornerRadius = CornerRadius(w * 0.2f, w * 0.2f),
                )
                // 官方风格纯白圆头 C 型开口环弧（右侧留开口）
                drawArc(
                    color = Color.White,
                    startAngle = 42f,
                    sweepAngle = 276f,
                    useCenter = false,
                    topLeft = Offset(cx - ringR, cy - ringR),
                    size = Size(ringR * 2f, ringR * 2f),
                    style = Stroke(width = w * 0.095f, cap = StrokeCap.Round),
                )
                // 居中圆角右向播放箭头
                val triPath = Path().apply {
                    val leftX = cx - w * 0.06f
                    val rightX = cx + w * 0.26f
                    val topY = cy - h * 0.17f
                    val botY = cy + h * 0.17f
                    moveTo(leftX, topY)
                    lineTo(rightX, cy)
                    lineTo(leftX, botY)
                    close()
                }
                drawPath(path = triPath, color = Color.White)
            }
        }
    }
}
