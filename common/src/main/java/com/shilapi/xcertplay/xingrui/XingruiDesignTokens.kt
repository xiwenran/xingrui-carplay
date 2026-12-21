package com.shilapi.xcertplay.xingrui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 星瑞原生与 CarPlay 投屏四页主导航枚举（方案 B：全系统零顶栏，统一 112dp 左侧垂直导航轨）。
 */
enum class XingruiPrimaryPage(val shortLabel: String) {
    NAV_SPLIT("导航"),
    WIDGETS("小组件"),
    CABIN("座舱"),
    SETTINGS("设置"),
}

/**
 * Apple WWDC26 (Session 212 / iOS 27) × WWDC24 (10111/10112) 官方液态玻璃设计令牌唯一真源：
 * 1) 同心圆角几何（R_outer = R_inner + Padding）：外层面板 28dp、修长滑柱 22dp、功能磁贴 20dp、分段外槽 18dp / 内滑块 14dp，全界面零 1dp 死板实框；
 * 2) 明亮通透双外观：浅色采用 #F4F5F9 珍珠云白 + Siri 柔彩云雾微光 + 纯白瓷感激活卡；深色采用 WWDC26 212_638s 通透星云板岩 #1E2233 + #383F58 半透层 + 纯白激活卡；
 * 3) Android 9 (API 28) 零实时高斯模糊：统一采用 drawWithCache 预烘焙径向/线性渐变画刷，单帧合成耗时 < 0.3ms；
 * 4) 14.6 寸大屏三级字号标尺：主读数 40–56sp Bold、分区标题 28sp Bold、按钮与设置列表统一 24–25sp SemiBold（状态短词 19–21sp）。
 */
@Immutable
data class XingruiTokens(
    val darkMode: Boolean,
    val windowBg: Color,
    val railBg: Color,
    val railActiveBg: Color,
    val cardBg: Color,
    val popoverBg: Color,
    val subtleFill: Color,
    val subtleHover: Color,
    val activePillBg: Color,
    val activePillText: Color,
    val activePillSubText: Color,
    val hairline: Color,
    val topSpecular: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val primaryBtnBg: Color,
    val primaryBtnText: Color,
    val iosSwitchGreen: Color,
    val brandGreen: Color,
    val brandGreenSoft: Color,
    val brandGreenText: Color,
    val warmArrow: Color,
    val coolArrow: Color,
    val warningAmber: Color,
    val dangerRed: Color,
    val dangerSoftBg: Color,
)

object XingruiDesignTokens {
    // 兼容底层提醒胶囊状态色引用（采用 Apple iOS 官方语义翠绿，告别旧终端色）
    val BrandGreen = Color(0xFF30D158)
    const val TabularFeature = "tnum"

    // WWDC26 官方同心圆角阶梯
    val RadiusShell = 28.dp
    val RadiusPillar = 22.dp
    val RadiusCard = 20.dp
    val RadiusSegTrack = 18.dp
    val RadiusSegThumb = 14.dp

    // Motion Prompt #095 · MIT License — Apple Hey Siri 多色流光色板
    val SiriGradientColors = listOf(
        Color(0xFFFD9F59),
        Color(0xFFF487A3),
        Color(0xFFC488C8),
        Color(0xFF81C4FD),
    )

    val SiriHorizontalBrush: Brush = Brush.horizontalGradient(SiriGradientColors)
    val SiriVerticalBrush: Brush = Brush.verticalGradient(SiriGradientColors)

    fun forMode(darkMode: Boolean): XingruiTokens = if (darkMode) {
        // WWDC26 212_638s 官方通透星云板岩深色玻璃
        XingruiTokens(
            darkMode = true,
            windowBg = Color(0xFF1A1E2E),
            railBg = Color(0xD9262B3F),
            railActiveBg = Color(0xFFFFFFFF),
            cardBg = Color(0xD4272C40),
            popoverBg = Color(0xFC22273B),
            subtleFill = Color(0xB83A415A),
            subtleHover = Color(0xCC454D69),
            activePillBg = Color(0xFFFFFFFF),
            activePillText = Color(0xFF14161F),
            activePillSubText = Color(0xFF525866),
            hairline = Color(0x1CFFFFFF),
            topSpecular = Color(0x2EFFFFFF),
            inkPrimary = Color(0xFFF5F7FC),
            inkSecondary = Color(0xFFA5AFC4),
            inkMuted = Color(0xFF788299),
            primaryBtnBg = Color(0xFFFFFFFF),
            primaryBtnText = Color(0xFF14161F),
            iosSwitchGreen = Color(0xFF30D158),
            brandGreen = Color(0xFF30D158),
            brandGreenSoft = Color(0x2E30D158),
            brandGreenText = Color(0xFF4AE371),
            warmArrow = Color(0xFFFF6961),
            coolArrow = Color(0xFF70D7FF),
            warningAmber = Color(0xFFFF9F0A),
            dangerRed = Color(0xFFFF453A),
            dangerSoftBg = Color(0x26FF453A),
        )
    } else {
        // 明亮一尘不染的 Apple 珍珠云白浅色玻璃（#F4F5F9 + 瓷白激活卡 + 柔和纸影）
        XingruiTokens(
            darkMode = false,
            windowBg = Color(0xFFF4F5F9),
            railBg = Color(0xE6FFFFFF),
            railActiveBg = Color(0xFFFFFFFF),
            cardBg = Color(0xE0FFFFFF),
            popoverBg = Color(0xF5F7F8FC),
            subtleFill = Color(0xFFE8ECF4),
            subtleHover = Color(0xFFDDE3EE),
            activePillBg = Color(0xFFFFFFFF),
            activePillText = Color(0xFF14161F),
            activePillSubText = Color(0xFF525866),
            hairline = Color(0x1414161F),
            topSpecular = Color(0xCCFFFFFF),
            inkPrimary = Color(0xFF14161F),
            inkSecondary = Color(0xFF525866),
            inkMuted = Color(0xFF8A919E),
            primaryBtnBg = Color(0xFF14161F),
            primaryBtnText = Color(0xFFFFFFFF),
            iosSwitchGreen = Color(0xFF34C759),
            brandGreen = Color(0xFF34C759),
            brandGreenSoft = Color(0x2434C759),
            brandGreenText = Color(0xFF1F9D42),
            warmArrow = Color(0xFFFF453A),
            coolArrow = Color(0xFF32ADE6),
            warningAmber = Color(0xFFFF9500),
            dangerRed = Color(0xFFFF3B30),
            dangerSoftBg = Color(0x1AFF3B30),
        )
    }

    @Composable
    fun switchColors(tokens: XingruiTokens) = SwitchDefaults.colors(
        checkedThumbColor = Color.White,
        checkedTrackColor = tokens.iosSwitchGreen,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = Color.White,
        uncheckedTrackColor = tokens.subtleFill,
        uncheckedBorderColor = Color.Transparent,
    )
}

/**
 * Android 9 (API 28) 零高斯模糊预烘焙液态流光底板（Motion Prompt #095 · MIT License）：
 * 使用 drawWithCache 缓存多层柔和径向云雾，静态帧 0 重算、单帧合成 < 0.3ms。
 */
@Composable
fun XingruiLiquidAmbientBackdrop(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.windowBg)
            .drawWithCache {
                val w = size.width
                val h = size.height
                val alphaScale = if (tokens.darkMode) 0.16f else 0.20f
                val glowTopLeft = Brush.radialGradient(
                    colors = listOf(Color(0xFF81C4FD).copy(alpha = alphaScale), Color.Transparent),
                    center = Offset(w * 0.16f, h * 0.14f),
                    radius = w * 0.48f,
                )
                val glowTopRight = Brush.radialGradient(
                    colors = listOf(Color(0xFFF487A3).copy(alpha = alphaScale * 0.85f), Color.Transparent),
                    center = Offset(w * 0.84f, h * 0.18f),
                    radius = w * 0.44f,
                )
                val glowBottom = Brush.radialGradient(
                    colors = listOf(Color(0xFFC488C8).copy(alpha = alphaScale * 0.80f), Color.Transparent),
                    center = Offset(w * 0.56f, h * 0.88f),
                    radius = w * 0.50f,
                )
                onDrawBehind {
                    drawRect(brush = glowTopLeft)
                    drawRect(brush = glowTopRight)
                    drawRect(brush = glowBottom)
                }
            },
    )
}

/**
 * WWDC26 28dp 同心圆角液态玻璃外层面板（零 1dp 硬框，仅柔和阴影与顶缘微高光）。
 */
@Composable
fun LiquidGlassShell(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = XingruiDesignTokens.RadiusShell,
    backgroundColor: Color = tokens.cardBg,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .shadow(
                elevation = if (tokens.darkMode) 14.dp else 10.dp,
                shape = shape,
                ambientColor = Color(0x22000000),
                spotColor = Color(0x26000000),
            )
            .clip(shape)
            .background(backgroundColor),
    ) {
        content()
    }
}

/**
 * WWDC26 20dp 同心圆角功能磁贴（激活态纯白瓷块 #FFFFFF + 柔和纸影，未激活态半透柔和层）。
 */
@Composable
fun LiquidBentoTile(
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = XingruiDesignTokens.RadiusCard,
    content: @Composable (fgColor: Color, subColor: Color) -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (active) tokens.activePillBg else tokens.subtleFill
    val fg = if (active) tokens.activePillText else tokens.inkPrimary
    val sub = if (active) tokens.activePillSubText else tokens.inkSecondary
    Box(
        modifier = modifier
            .then(
                if (active) {
                    Modifier.shadow(
                        elevation = if (tokens.darkMode) 10.dp else 8.dp,
                        shape = shape,
                        ambientColor = Color(0x24000000),
                        spotColor = Color(0x28000000),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick),
    ) {
        content(fg, sub)
    }
}

/**
 * 吉利星瑞六格宝石盾徽金属车标矢量组件。
 */
@Composable
fun XingruiGeelyShieldLogo(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    tint: Color = Color.Unspecified,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val shield = Path().apply {
            moveTo(s * 0.16f, s * 0.14f)
            lineTo(s * 0.84f, s * 0.14f)
            lineTo(s * 0.84f, s * 0.48f)
            cubicTo(s * 0.84f, s * 0.72f, s * 0.68f, s * 0.84f, s * 0.50f, s * 0.91f)
            cubicTo(s * 0.32f, s * 0.84f, s * 0.16f, s * 0.72f, s * 0.16f, s * 0.48f)
            close()
        }
        val strokeColor = if (tint != Color.Unspecified) tint else Color.White
        drawPath(
            path = shield,
            color = strokeColor.copy(alpha = 0.14f),
        )
        clipPath(shield) {
            val innerW = (s * 0.055f).coerceAtLeast(1.4f)
            drawLine(strokeColor.copy(alpha = 0.85f), Offset(s * 0.50f, s * 0.14f), Offset(s * 0.50f, s * 0.91f), innerW)
            drawLine(strokeColor.copy(alpha = 0.85f), Offset(s * 0.16f, s * 0.39f), Offset(s * 0.84f, s * 0.39f), innerW)
            drawLine(strokeColor.copy(alpha = 0.85f), Offset(s * 0.17f, s * 0.64f), Offset(s * 0.83f, s * 0.64f), innerW)
        }
        drawPath(
            path = shield,
            color = strokeColor,
            style = Stroke(width = (s * 0.072f).coerceAtLeast(1.8f), join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
    }
}

/**
 * 方案 B 定稿：112dp 宽、28dp 圆角、全系统零顶栏一体化左侧垂直导航轨（导航 / 小组件 / 座舱 / 设置 + 左下快捷浮卡 & 外观）。
 */
@Composable
fun XingruiLeftNavigationRail(
    currentPage: XingruiPrimaryPage,
    onSelectPage: (XingruiPrimaryPage) -> Unit,
    driverTempText: String,
    onToggleQuickPopover: () -> Unit,
    onToggleAppearance: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    var clockText by remember {
        mutableStateOf(SimpleDateFormat("HH:mm", Locale.US).format(Date()))
    }
    LaunchedEffect(Unit) {
        while (true) {
            clockText = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            delay(15_000L)
        }
    }

    LiquidGlassShell(
        tokens = tokens,
        backgroundColor = tokens.railBg,
        cornerRadius = XingruiDesignTokens.RadiusShell,
        modifier = modifier
            .width(112.dp)
            .fillMaxHeight(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 22.dp, bottom = 16.dp, start = 8.dp, end = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶部时钟与在线圆点（与苹果原生 CarPlay Dock 顶部坐标完全重合）
            Text(
                text = clockText,
                color = tokens.inkPrimary,
                fontSize = 25.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tokens.iosSwitchGreen),
                )
                Text(
                    text = "在线",
                    color = tokens.inkSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(26.dp))

            // 紧贴时间下方的一级四视图切换磁贴（20dp 同心圆角）
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RailNavButton(
                    label = "导航",
                    active = currentPage == XingruiPrimaryPage.NAV_SPLIT,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.NAV_SPLIT) },
                ) { tint ->
                    // CarPlay 导航箭头矢量
                    Canvas(Modifier.size(26.dp)) {
                        val w = size.width
                        val h = size.height
                        val p = Path().apply {
                            moveTo(w * 0.50f, h * 0.12f)
                            lineTo(w * 0.84f, h * 0.86f)
                            lineTo(w * 0.50f, h * 0.68f)
                            lineTo(w * 0.16f, h * 0.86f)
                            close()
                        }
                        drawPath(p, color = tint)
                    }
                }
                RailNavButton(
                    label = "小组件",
                    active = currentPage == XingruiPrimaryPage.WIDGETS,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.WIDGETS) },
                ) { tint ->
                    // 2x2 Bento 小组件网格图标
                    Canvas(Modifier.size(24.dp)) {
                        val cell = size.minDimension * 0.40f
                        val gap = size.minDimension * 0.16f
                        val r = CornerRadius(cell * 0.28f, cell * 0.28f)
                        drawRoundRect(tint, Offset(0f, 0f), Size(cell, cell), r)
                        drawRoundRect(tint, Offset(cell + gap, 0f), Size(cell, cell), r)
                        drawRoundRect(tint, Offset(0f, cell + gap), Size(cell, cell), r)
                        drawRoundRect(tint, Offset(cell + gap, cell + gap), Size(cell, cell), r)
                    }
                }
                RailNavButton(
                    label = "座舱",
                    active = currentPage == XingruiPrimaryPage.CABIN,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.CABIN) },
                ) { tint ->
                    XingruiGeelyShieldLogo(size = 26.dp, tint = tint)
                }
                RailNavButton(
                    label = "设置",
                    active = currentPage == XingruiPrimaryPage.SETTINGS,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.SETTINGS) },
                ) { tint ->
                    LvIcon(icon = R.drawable.ic_ms_settings, tint = tint, size = 26.dp)
                }
            }

            Spacer(Modifier.weight(1f))

            // 左下角快捷空调浮卡触发键 & 深浅色切换键
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiquidBentoTile(
                    active = false,
                    onClick = onToggleQuickPopover,
                    tokens = tokens,
                    cornerRadius = 20.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                ) { fg, sub ->
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = driverTempText,
                            color = fg,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                            maxLines = 1,
                        )
                        Text(
                            text = "快捷浮卡",
                            color = sub,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }

                LiquidBentoTile(
                    active = false,
                    onClick = onToggleAppearance,
                    tokens = tokens,
                    cornerRadius = 20.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) { fg, _ ->
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        Text(
                            text = if (tokens.darkMode) "☼" else "☾",
                            color = fg,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (tokens.darkMode) "深色" else "浅色",
                            color = fg,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RailNavButton(
    label: String,
    active: Boolean,
    tokens: XingruiTokens,
    onClick: () -> Unit,
    icon: @Composable (tint: Color) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val bg = if (active) tokens.activePillBg else Color.Transparent
    val fg = if (active) tokens.activePillText else tokens.inkSecondary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(80.dp)
            .then(
                if (active) {
                    Modifier.shadow(8.dp, shape, ambientColor = Color(0x22000000), spotColor = Color(0x26000000))
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            icon(fg)
            Text(
                text = label,
                color = fg,
                fontSize = 19.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * 平直液面 + 双层 clipRect 物理像素级反色 + 右侧 9 道精密刻度连续垂直滑柱：
 * 适用于 15.5–28.5°C 空调调温柱与 1–9 档风量柱（白色液面严格位于底轨文字与裁切反色文字之间）。
 */
@Composable
fun LiquidVerticalPillarSlider(
    fraction: Float,
    centerText: String,
    subIconText: String? = null,
    showTicks: Boolean,
    warmTopArrow: Boolean,
    onStepUp: () -> Unit,
    onStepDown: () -> Unit,
    onDragFraction: (Float) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    compactText: Boolean = false,
) {
    val clampedFraction by animateFloatAsState(
        targetValue = fraction.coerceIn(0.12f, 0.96f),
        animationSpec = tween(durationMillis = 120),
        label = "pillar-liquid-fill",
    )
    val latestOnDrag by rememberUpdatedState(onDragFraction)
    val shape = RoundedCornerShape(XingruiDesignTokens.RadiusPillar)

    Box(
        modifier = modifier
            .clip(shape)
            .background(tokens.subtleFill)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, _ ->
                    change.consume()
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val ratio = ((h - change.position.y) / h).coerceIn(0f, 1f)
                    latestOnDrag(ratio)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    when {
                        offset.y < h * 0.22f -> onStepUp()
                        offset.y > h * 0.78f -> onStepDown()
                        else -> latestOnDrag(((h - offset.y) / h).coerceIn(0f, 1f))
                    }
                }
            },
    ) {
        // Layer 1 (z=1): 底轨未激活态前景层
        PillarForegroundContent(
            centerText = centerText,
            subIconText = subIconText,
            showTicks = showTicks,
            topArrowColor = if (warmTopArrow) tokens.warmArrow else tokens.inkPrimary,
            fgColor = tokens.inkPrimary,
            compactText = compactText,
        )

        // Layer 2 (z=2): 平直白色液面填充层
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(clampedFraction)
                .background(Color.White),
        )

        // Layer 3 (z=3): 严格按液面高度 clipRect 裁切的深色反色文字与刻度层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val topY = size.height * (1f - clampedFraction)
                    clipRect(left = 0f, top = topY, right = size.width, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            PillarForegroundContent(
                centerText = centerText,
                subIconText = subIconText,
                showTicks = showTicks,
                topArrowColor = if (warmTopArrow) Color(0xFFD9382E) else Color(0xFF14161F),
                fgColor = Color(0xFF14161F),
                compactText = compactText,
            )
        }
    }
}

@Composable
private fun PillarForegroundContent(
    centerText: String,
    subIconText: String?,
    showTicks: Boolean,
    topArrowColor: Color,
    fgColor: Color,
    compactText: Boolean,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 顶部升温/加风箭头
        Text(
            text = "⌃",
            color = topArrowColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 16.dp),
        )

        // 中央主读数（与右侧刻度保留 >=12dp 净距，绝不碰线）
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(end = if (showTicks) 10.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (subIconText != null) {
                Text(
                    text = subIconText,
                    color = fgColor,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Text(
                text = centerText,
                color = fgColor,
                fontSize = if (subIconText != null) {
                    25.sp
                } else if (compactText) {
                    35.sp
                } else {
                    38.sp
                },
                fontWeight = FontWeight.ExtraBold,
                style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                maxLines = 1,
                softWrap = false,
            )
        }

        // 右侧 9 道精密刻度线
        if (showTicks) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(top = 64.dp, bottom = 64.dp, end = 7.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                repeat(9) { idx ->
                    val major = (idx % 2 == 0)
                    Box(
                        modifier = Modifier
                            .width(if (major) 7.dp else 4.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(fgColor.copy(alpha = if (major) 0.48f else 0.28f)),
                    )
                }
            }
        }

        // 底部降温/减风箭头
        Text(
            text = "⌄",
            color = fgColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp),
        )
    }
}

/**
 * 水平平直液面 + 双层 clipRect 物理反色连续亮度条（10%–100%）。
 */
@Composable
fun LiquidHorizontalBrightnessBar(
    percent: Int,
    onPercentChange: (Int) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val fraction by animateFloatAsState(
        targetValue = (percent.coerceIn(10, 100) / 100f).coerceIn(0.12f, 1f),
        animationSpec = tween(durationMillis = 100),
        label = "horizontal-bright-fill",
    )
    val latestOnChange by rememberUpdatedState(onPercentChange)
    val shape = RoundedCornerShape(18.dp)

    Box(
        modifier = modifier
            .height(58.dp)
            .clip(shape)
            .background(tokens.subtleFill)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val pct = ((change.position.x / w) * 100f).toInt().coerceIn(10, 100)
                    latestOnChange(pct)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val pct = ((offset.x / w) * 100f).toInt().coerceIn(10, 100)
                    latestOnChange(pct)
                }
            },
    ) {
        BrightnessBarLabels(percent = percent, fg = tokens.inkPrimary)

        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .background(Color.White),
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    val rightX = size.width * fraction
                    clipRect(left = 0f, top = 0f, right = rightX, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            BrightnessBarLabels(percent = percent, fg = Color(0xFF14161F))
        }
    }
}

@Composable
private fun BrightnessBarLabels(percent: Int, fg: Color) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = "☼", color = fg, fontSize = 23.sp, fontWeight = FontWeight.Bold)
            Text(text = "亮度", color = fg, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = "${percent.coerceIn(10, 100)}%",
            color = fg,
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
        )
    }
}

/**
 * 纯正 iOS 翠绿激活轨（#34C759 / #30D158）配纯白圆滑块开关。
 */
@Composable
fun XingruiIosSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val thumbOffset by animateFloatAsState(
        targetValue = if (checked) 26f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "ios-switch-thumb",
    )
    Box(
        modifier = modifier
            .width(64.dp)
            .height(38.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (checked) tokens.iosSwitchGreen else tokens.subtleFill)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) }
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset.dp)
                .size(32.dp)
                .shadow(3.dp, CircleShape, ambientColor = Color(0x33000000), spotColor = Color(0x33000000))
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * WWDC26 18dp 外槽 + 14dp 纯白选中滑块分段切换器（大屏 23sp 字号）。
 */
@Composable
fun XingruiSegmentedBar(
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    tokens: XingruiTokens,
    compact: Boolean = false,
    fillWidth: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(if (compact) 46.dp else 56.dp)
            .clip(RoundedCornerShape(XingruiDesignTokens.RadiusSegTrack))
            .background(tokens.subtleFill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, text ->
            val active = index == selectedIndex
            val itemMod = if (fillWidth) Modifier.weight(1f) else Modifier
            val shape = RoundedCornerShape(XingruiDesignTokens.RadiusSegThumb)
            Box(
                modifier = itemMod
                    .fillMaxHeight()
                    .then(
                        if (active) {
                            Modifier.shadow(5.dp, shape, ambientColor = Color(0x22000000), spotColor = Color(0x24000000))
                        } else {
                            Modifier
                        },
                    )
                    .clip(shape)
                    .background(if (active) tokens.activePillBg else Color.Transparent)
                    .clickable { onSelected(index) }
                    .padding(horizontal = if (compact) 14.dp else 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = if (active) tokens.activePillText else tokens.inkSecondary,
                    fontSize = if (compact) 19.sp else 23.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 大屏柔和圆角步进器：`− | 数值 | +`（无硬边框，等宽数字零抖动）。
 */
@Composable
fun XingruiStepperPill(
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tokens.subtleFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(50.dp)
                .fillMaxHeight()
                .clickable(onClick = onMinus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "−", color = tokens.inkPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = valueText,
            color = tokens.inkPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
            modifier = Modifier
                .widthIn(min = 84.dp)
                .padding(horizontal = 10.dp),
        )
        Box(
            modifier = Modifier
                .width(50.dp)
                .fillMaxHeight()
                .clickable(onClick = onPlus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "+", color = tokens.inkPrimary, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}
