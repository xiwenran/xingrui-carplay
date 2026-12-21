package com.shilapi.xcertplay.xingrui

import androidx.annotation.DrawableRes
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 星瑞原生与 CarPlay 投屏四页主导航枚举（全系统零顶栏，统一左侧垂直导航轨）。
 */
enum class XingruiPrimaryPage(val shortLabel: String) {
    NAV_SPLIT("导航"),
    WIDGETS("小组件"),
    CABIN("座舱"),
    SETTINGS("设置"),
}

/**
 * Apple WWDC26 / iOS 27 CarPlay 液态玻璃设计令牌唯一真源：
 * 1) 同心圆角几何（R_outer = R_inner + Padding）：外层玻璃面板 26dp、滑柱 22dp、功能磁贴 18dp、分段外槽 16dp / 滑块 12dp；
 * 2) 真·液态玻璃通透双外观：浅色冰川珍珠白蓝 + 顶部柔和镜面高光；深色午夜深海靛蓝 + 透底星云玻璃 + 纯白瓷感激活态；
 * 3) Android 9 (API 28) 零实时高斯模糊、零 Modifier.shadow 离屏渲染：全部玻璃高光与微托底均由 drawWithCache 单帧 Canvas 绘制（< 0.3ms）；
 * 4) 1600dp 车载视网膜画布克制字号阶梯：主读数 34–44sp、分区标题 24sp、功能键 19–20sp、状态副词 16–18sp，充足留白不臃肿。
 */
@Immutable
data class XingruiTokens(
    val darkMode: Boolean,
    val windowBg: Color,
    val railBg: Color,
    val railActiveBg: Color,
    val cardBg: Color,
    val cardBgBottom: Color,
    val popoverBg: Color,
    val popoverBgBottom: Color,
    val subtleFill: Color,
    val subtleHover: Color,
    val activePillBg: Color,
    val activePillText: Color,
    val activePillSubText: Color,
    val hairline: Color,
    val topSpecular: Color,
    val rimBottom: Color,
    val tileRim: Color,
    val activeRim: Color,
    val accentBlue: Color,
    val accentBlueSoft: Color,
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
    val BrandGreen = Color(0xFF30D158)
    const val TabularFeature = "tnum"

    // 1920px 宽屏下 density = 1.20x，等效 1600dp 宽（兼顾 1920×1080 与 1920×968 零裁切）
    const val BaseCanvasLongEdgeDp = 1600f
    val EdgePadDp = 14.dp
    val RailWidthDp = 104.dp
    val StageStartDp = 132.dp // 14 + 104 + 14

    // 同心圆角阶梯
    val RadiusShell = 26.dp
    val RadiusPillar = 22.dp
    val RadiusCard = 18.dp
    val RadiusSegTrack = 16.dp
    val RadiusSegThumb = 12.dp

    // 柔和 Apple 冰川蓝语义渐变（替代刺眼高饱和彩虹色）
    val AccentBlueGradientColors = listOf(
        Color(0xFF5AC8FA),
        Color(0xFF0A84FF),
    )
    val AccentBlueHorizontalBrush: Brush = Brush.horizontalGradient(AccentBlueGradientColors)
    val AccentBlueVerticalBrush: Brush = Brush.verticalGradient(AccentBlueGradientColors)

    // 兼容历史引用：收敛为柔和低饱和 Apple 流光色板
    val SiriGradientColors = listOf(
        Color(0xFF64D2FF),
        Color(0xFF3B8DFF),
        Color(0xFF7D7AFF),
        Color(0xFF5AC8FA),
    )
    val SiriHorizontalBrush: Brush = Brush.horizontalGradient(SiriGradientColors)
    val SiriVerticalBrush: Brush = Brush.verticalGradient(SiriGradientColors)

    fun forMode(darkMode: Boolean): XingruiTokens = if (darkMode) {
        // Apple CarPlay 午夜深海靛蓝液态玻璃
        XingruiTokens(
            darkMode = true,
            windowBg = Color(0xFF0C142B),
            railBg = Color(0xBC161F3B),
            railActiveBg = Color(0xFFFFFFFF),
            cardBg = Color(0xBD1B2444),
            cardBgBottom = Color(0xA3121A34),
            popoverBg = Color(0xEE18213E),
            popoverBgBottom = Color(0xE6111830),
            subtleFill = Color(0x8F2F3B61),
            subtleHover = Color(0xA83A4772),
            activePillBg = Color(0xFFFFFFFF),
            activePillText = Color(0xFF111420),
            activePillSubText = Color(0xFF545D70),
            hairline = Color(0x16FFFFFF),
            topSpecular = Color(0x3DFFFFFF),
            rimBottom = Color(0x0EFFFFFF),
            tileRim = Color(0x1EFFFFFF),
            activeRim = Color(0x33FFFFFF),
            accentBlue = Color(0xFF4CA8FF),
            accentBlueSoft = Color(0x284CA8FF),
            inkPrimary = Color(0xFFF5F8FF),
            inkSecondary = Color(0xFFACB8D4),
            inkMuted = Color(0xFF7B88A8),
            primaryBtnBg = Color(0xFFFFFFFF),
            primaryBtnText = Color(0xFF111420),
            iosSwitchGreen = Color(0xFF30D158),
            brandGreen = Color(0xFF30D158),
            brandGreenSoft = Color(0x2E30D158),
            brandGreenText = Color(0xFF4AE371),
            warmArrow = Color(0xFFFF5E57),
            coolArrow = Color(0xFF3A9BFF),
            warningAmber = Color(0xFFFF9F0A),
            dangerRed = Color(0xFFFF453A),
            dangerSoftBg = Color(0x2EFF453A),
        )
    } else {
        // Apple CarPlay 冰川珍珠白蓝液态玻璃（零发黄发灰，通透亮洁）
        XingruiTokens(
            darkMode = false,
            windowBg = Color(0xFFDDE7F6),
            railBg = Color(0xD6F7FAFF),
            railActiveBg = Color(0xFFFFFFFF),
            cardBg = Color(0xDCFFFFFF),
            cardBgBottom = Color(0xB8F1F6FE),
            popoverBg = Color(0xF7FFFFFF),
            popoverBgBottom = Color(0xEEF2F7FF),
            subtleFill = Color(0xA6D8E2F2),
            subtleHover = Color(0xB8CBD8EC),
            activePillBg = Color(0xFFFFFFFF),
            activePillText = Color(0xFF121622),
            activePillSubText = Color(0xFF566074),
            hairline = Color(0x14152238),
            topSpecular = Color(0xF2FFFFFF),
            rimBottom = Color(0x52B8CAE6),
            tileRim = Color(0x68FFFFFF),
            activeRim = Color(0x1A16243D),
            accentBlue = Color(0xFF007AFF),
            accentBlueSoft = Color(0x1C007AFF),
            inkPrimary = Color(0xFF121622),
            inkSecondary = Color(0xFF525D73),
            inkMuted = Color(0xFF818CA3),
            primaryBtnBg = Color(0xFF121622),
            primaryBtnText = Color(0xFFFFFFFF),
            iosSwitchGreen = Color(0xFF34C759),
            brandGreen = Color(0xFF34C759),
            brandGreenSoft = Color(0x2434C759),
            brandGreenText = Color(0xFF1F9D42),
            warmArrow = Color(0xFFFF3B30),
            coolArrow = Color(0xFF007AFF),
            warningAmber = Color(0xFFFF9500),
            dangerRed = Color(0xFFFF3B30),
            dangerSoftBg = Color(0x1DFF3B30),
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

private object CarPlayWallpaperCache {
    @Volatile
    private var lightBmp: ImageBitmap? = null

    @Volatile
    private var darkBmp: ImageBitmap? = null

    fun get(darkMode: Boolean): ImageBitmap {
        val existing = if (darkMode) darkBmp else lightBmp
        if (existing != null) return existing
        val created = buildPrebakedCarPlaySilkWallpaper(darkMode)
        if (darkMode) darkBmp = created else lightBmp = created
        return created
    }
}

/**
 * 预烘焙 Apple CarPlay 冰川珍珠（浅色）/ 午夜深海（深色）单张壁纸底板：
 * 进程级缓存浅/深各 1 张 480×270 离屏纹理（跨页切 Tab 零重建），运行期每帧仅 1 次贴图绘制，0 实时模糊。
 */
@Composable
fun XingruiLiquidAmbientBackdrop(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val cachedWallpaper: ImageBitmap = remember(tokens.darkMode) {
        CarPlayWallpaperCache.get(tokens.darkMode)
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val dst = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
                onDrawBehind {
                    drawImage(image = cachedWallpaper, dstSize = dst)
                }
            },
    )
}

private fun buildPrebakedCarPlaySilkWallpaper(darkMode: Boolean): ImageBitmap {
    val w = 480
    val h = 270
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    if (darkMode) {
        // 午夜深海纯正靛蓝基底（对齐 iOS27 深色参考稿，无脏紫灰）
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                android.graphics.Color.rgb(11, 18, 42),
                android.graphics.Color.rgb(20, 31, 64),
                android.graphics.Color.rgb(13, 21, 48),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 右上柔和深空星蓝光晕
        paint.shader = android.graphics.RadialGradient(
            w * 0.72f, h * 0.16f, w * 0.62f,
            intArrayOf(
                android.graphics.Color.argb(128, 46, 86, 178),
                android.graphics.Color.argb(0, 16, 26, 58),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 左下微凉深海蓝弧光
        paint.shader = android.graphics.RadialGradient(
            w * 0.18f, h * 0.85f, w * 0.52f,
            intArrayOf(
                android.graphics.Color.argb(95, 36, 68, 146),
                android.graphics.Color.argb(0, 12, 20, 44),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 极细腻 38° 斜向玻璃折光微丝（复刻参考稿背景高级折光线条）
        paint.shader = null
        paint.color = android.graphics.Color.argb(30, 130, 175, 255)
        paint.strokeWidth = 1.6f
        paint.style = android.graphics.Paint.Style.STROKE
        canvas.drawLine(w * 0.18f, h.toFloat(), w * 0.72f, 0f, paint)
        paint.color = android.graphics.Color.argb(16, 160, 200, 255)
        canvas.drawLine(w * 0.56f, h.toFloat(), w.toFloat(), h * 0.24f, paint)
    } else {
        // 冰川珍珠纯净浅蓝白基底（对齐 iOS27 浅色参考稿，彻底去黄去粉）
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                android.graphics.Color.rgb(218, 229, 245),
                android.graphics.Color.rgb(232, 239, 250),
                android.graphics.Color.rgb(222, 233, 247),
            ),
            floatArrayOf(0f, 0.50f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 左上纯净天光冷蓝漫反射
        paint.shader = android.graphics.RadialGradient(
            w * 0.20f, h * 0.14f, w * 0.58f,
            intArrayOf(
                android.graphics.Color.argb(130, 186, 214, 252),
                android.graphics.Color.argb(0, 224, 235, 248),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 右下柔和冰晶珠光白（绝不发黄）
        paint.shader = android.graphics.RadialGradient(
            w * 0.80f, h * 0.78f, w * 0.56f,
            intArrayOf(
                android.graphics.Color.argb(150, 244, 248, 255),
                android.graphics.Color.argb(0, 222, 233, 247),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 极细腻斜向冰晶折光线
        paint.shader = null
        paint.color = android.graphics.Color.argb(115, 255, 255, 255)
        paint.strokeWidth = 1.8f
        paint.style = android.graphics.Paint.Style.STROKE
        canvas.drawLine(w * 0.22f, h.toFloat(), w * 0.74f, 0f, paint)
    }

    return bmp.asImageBitmap()
}

/**
 * WWDC26 真·液态玻璃外层面板：
 * 单次 drawWithCache 绘制通透垂直渐变底面 + 上亮下隐的镜面边缘高光（零实时阴影、零死板黑实框）。
 */
@Composable
fun LiquidGlassShell(
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = XingruiDesignTokens.RadiusShell,
    backgroundColor: Color = Color.Unspecified,
    isPopover: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val topBg = when {
        backgroundColor != Color.Unspecified -> backgroundColor
        isPopover -> tokens.popoverBg
        else -> tokens.cardBg
    }
    val bottomBg = when {
        backgroundColor != Color.Unspecified -> backgroundColor
        isPopover -> tokens.popoverBgBottom
        else -> tokens.cardBgBottom
    }

    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val radiusPx = cornerRadius.toPx()
                val cr = CornerRadius(radiusPx, radiusPx)
                val fillBrush = Brush.verticalGradient(listOf(topBg, bottomBg))
                val rimBrush = Brush.verticalGradient(
                    listOf(
                        if (isPopover) tokens.topSpecular else tokens.topSpecular,
                        tokens.rimBottom,
                    ),
                )
                val strokeW = 1.dp.toPx()
                val half = strokeW / 2f
                onDrawBehind {
                    drawRoundRect(
                        brush = fillBrush,
                        cornerRadius = cr,
                    )
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((radiusPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            },
    ) {
        content()
    }
}

/**
 * WWDC26 同心圆角功能磁贴（激活态悬浮纯白瓷块，未激活态通透玻璃块；零 Modifier.shadow）。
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
    val rimColor = if (active) tokens.activeRim else tokens.tileRim

    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val rPx = cornerRadius.toPx()
                val strokeW = 0.85.dp.toPx()
                val half = strokeW / 2f
                val rimBrush = Brush.verticalGradient(
                    if (active) {
                        listOf(Color.White.copy(alpha = 0.9f), rimColor)
                    } else {
                        listOf(rimColor, rimColor.copy(alpha = rimColor.alpha * 0.25f))
                    },
                )
                onDrawBehind {
                    drawRoundRect(
                        color = bg,
                        cornerRadius = CornerRadius(rPx, rPx),
                    )
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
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
            color = strokeColor.copy(alpha = 0.12f),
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
 * 104dp 宽、26dp 同心圆角、全系统零顶栏一体化左侧垂直导航轨（清爽干练、全矢量图标）。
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
            .width(XingruiDesignTokens.RailWidthDp)
            .fillMaxHeight(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 18.dp, bottom = 14.dp, start = 8.dp, end = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = clockText,
                color = tokens.inkPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                maxLines = 1,
            )
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(tokens.iosSwitchGreen),
                )
                Text(
                    text = "在线",
                    color = tokens.inkSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(20.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RailNavButton(
                    label = "导航",
                    active = currentPage == XingruiPrimaryPage.NAV_SPLIT,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.NAV_SPLIT) },
                ) { tint ->
                    Canvas(Modifier.size(23.dp)) {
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
                    Canvas(Modifier.size(21.dp)) {
                        val cell = size.minDimension * 0.41f
                        val gap = size.minDimension * 0.18f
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
                    XingruiGeelyShieldLogo(size = 24.dp, tint = tint)
                }
                RailNavButton(
                    label = "设置",
                    active = currentPage == XingruiPrimaryPage.SETTINGS,
                    tokens = tokens,
                    onClick = { onSelectPage(XingruiPrimaryPage.SETTINGS) },
                ) { tint ->
                    LvIcon(icon = R.drawable.ic_ms_settings, tint = tint, size = 23.dp)
                }
            }

            Spacer(Modifier.weight(1f))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiquidBentoTile(
                    active = false,
                    onClick = onToggleQuickPopover,
                    tokens = tokens,
                    cornerRadius = 16.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) { fg, sub ->
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = driverTempText,
                            color = fg,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                            maxLines = 1,
                        )
                        Text(
                            text = "快捷空调",
                            color = sub,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }

                LiquidBentoTile(
                    active = false,
                    onClick = onToggleAppearance,
                    tokens = tokens,
                    cornerRadius = 16.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) { fg, _ ->
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                    ) {
                        LvIcon(
                            icon = if (tokens.darkMode) R.drawable.ic_xr_sun else R.drawable.ic_xr_moon,
                            tint = fg,
                            size = 16.dp,
                        )
                        Text(
                            text = if (tokens.darkMode) "深色" else "浅色",
                            color = fg,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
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
    val shape = RoundedCornerShape(16.dp)
    val bg = if (active) tokens.activePillBg else Color.Transparent
    val fg = if (active) tokens.activePillText else tokens.inkSecondary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp)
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
                fontSize = 16.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * WWDC26 苹果原版双态垂直滑柱：
 * - `fillLiquid = false`（温度滑柱）：通透全高玻璃槽 + 顶部红暖上箭头 + 底部蓝冷下箭头 + 居中大号等宽温度读数，无生硬一刀切白块；
 * - `fillLiquid = true`（风量滑柱）：底部内缩圆角纯白胶囊滑块（对齐 WWDC26 Climate Control），图标与档位清晰不骑线。
 */
@Composable
fun LiquidVerticalPillarSlider(
    fraction: Float,
    centerText: String,
    @DrawableRes subIconRes: Int? = null,
    subIconText: String? = null,
    showTicks: Boolean = false,
    warmTopArrow: Boolean = false,
    fillLiquid: Boolean = !warmTopArrow,
    onStepUp: () -> Unit,
    onStepDown: () -> Unit,
    onDragFraction: (Float) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    compactText: Boolean = false,
) {
    val clampedFraction by animateFloatAsState(
        targetValue = if (fillLiquid) fraction.coerceIn(0.44f, 0.98f) else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "pillar-liquid-fill",
    )
    val latestOnStepUp by rememberUpdatedState(onStepUp)
    val latestOnStepDown by rememberUpdatedState(onStepDown)
    val latestOnDrag by rememberUpdatedState(onDragFraction)
    val shape = RoundedCornerShape(XingruiDesignTokens.RadiusPillar)

    Box(
        modifier = modifier
            .clip(shape)
            .drawWithCache {
                val rPx = XingruiDesignTokens.RadiusPillar.toPx()
                val strokeW = 0.85.dp.toPx()
                val half = strokeW / 2f
                val bgBrush = if (warmTopArrow && !fillLiquid) {
                    // 温度槽极淡上暖下冷空气微光（极克制、几乎察觉不到但显质感）
                    Brush.verticalGradient(
                        listOf(
                            if (tokens.darkMode) Color(0xA3101830) else Color(0xBDD5DFEE),
                            if (tokens.darkMode) Color(0x94141D38) else Color(0xB3DCE5F3),
                            if (tokens.darkMode) Color(0xA3101830) else Color(0xBDD2DFF2),
                        ),
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(
                            if (tokens.darkMode) Color(0xA8111932) else Color(0xBDD3DEEE),
                            if (tokens.darkMode) Color(0x9E16203E) else Color(0xB8DBE4F3),
                        ),
                    )
                }
                onDrawBehind {
                    drawRoundRect(brush = bgBrush, cornerRadius = CornerRadius(rPx, rPx))
                    drawRoundRect(
                        color = tokens.tileRim,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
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
                        offset.y < h * 0.24f -> latestOnStepUp()
                        offset.y > h * 0.76f -> latestOnStepDown()
                        else -> latestOnDrag(((h - offset.y) / h).coerceIn(0f, 1f))
                    }
                }
            },
    ) {
        if (!fillLiquid) {
            // 温度纯槽模式：顶部红暖箭头 + 中央清晰大字 + 底部蓝冷箭头（1:1 对齐参考稿）
            PillarTemperatureContent(
                centerText = centerText,
                showTicks = showTicks,
                warmTopArrow = warmTopArrow,
                tokens = tokens,
                compactText = compactText,
            )
        } else {
            // 风量圆角白胶囊模式（1:1 对齐 WWDC26 Climate Control）：
            // 白胶囊按档位平滑升降至满格；顶部加风箭头置顶绘制并在白胶囊覆盖时自动反色，永不遮挡。
            val innerPad = 3.dp
            val thumbRadius = (XingruiDesignTokens.RadiusPillar - innerPad).coerceAtLeast(14.dp)
            val capsuleFraction = clampedFraction.coerceIn(0.44f, 0.98f)

            // 1) 底部独立圆角纯白风量胶囊（风扇与档位在胶囊内稳定居中偏上，高档位不撞顶箭头、低档位不撞下箭头）
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(capsuleFraction)
                    .padding(innerPad)
                    .clip(RoundedCornerShape(thumbRadius))
                    .background(Color.White),
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(
                            top = if (capsuleFraction > 0.80f) 18.dp else 0.dp,
                            bottom = 24.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (subIconRes != null) {
                        LvIcon(
                            icon = subIconRes,
                            tint = Color(0xFF121622),
                            size = 22.dp,
                        )
                    } else if (subIconText != null) {
                        Text(
                            text = subIconText,
                            color = Color(0xFF121622),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = centerText,
                        color = Color(0xFF121622),
                        fontSize = if (compactText) 21.sp else 23.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp),
                ) {
                    LvIcon(
                        icon = R.drawable.ic_xr_chevron_down,
                        tint = Color(0xFF121622).copy(alpha = 0.78f),
                        size = 20.dp,
                    )
                }
            }

            // 2) 顶层加风箭头（始终在最前层，高风量白胶囊到达顶部时自动反色深黑，永不被遮挡）
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp),
            ) {
                LvIcon(
                    icon = R.drawable.ic_xr_chevron_up,
                    tint = if (capsuleFraction >= 0.86f) {
                        Color(0xFF121622).copy(alpha = 0.78f)
                    } else {
                        tokens.inkSecondary
                    },
                    size = 20.dp,
                )
            }
        }
    }
}

@Composable
private fun PillarTemperatureContent(
    centerText: String,
    showTicks: Boolean,
    warmTopArrow: Boolean,
    tokens: XingruiTokens,
    compactText: Boolean,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 20.dp),
        ) {
            LvIcon(
                icon = R.drawable.ic_xr_chevron_up,
                tint = if (warmTopArrow) tokens.warmArrow else tokens.inkSecondary,
                size = 22.dp,
            )
        }

        Text(
            text = centerText,
            color = tokens.inkPrimary,
            fontSize = if (compactText) 30.sp else 33.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.align(Alignment.Center),
        )

        if (showTicks) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .padding(top = 66.dp, bottom = 66.dp, end = 6.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                repeat(7) { idx ->
                    val major = (idx % 2 == 0)
                    Box(
                        modifier = Modifier
                            .width(if (major) 6.dp else 3.dp)
                            .height(1.5.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(tokens.inkSecondary.copy(alpha = if (major) 0.28f else 0.16f)),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp),
        ) {
            LvIcon(
                icon = R.drawable.ic_xr_chevron_down,
                tint = if (warmTopArrow) tokens.coolArrow else tokens.inkSecondary,
                size = 22.dp,
            )
        }
    }
}

/**
 * 水平独立圆角白胶囊 + 双层 clipRect 反色连续亮度条（10%–100%）。
 */
@Composable
fun LiquidHorizontalBrightnessBar(
    percent: Int,
    onPercentChange: (Int) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val fraction by animateFloatAsState(
        targetValue = (percent.coerceIn(10, 100) / 100f).coerceIn(0.18f, 1f),
        animationSpec = tween(durationMillis = 100),
        label = "horizontal-bright-fill",
    )
    val latestOnChange by rememberUpdatedState(onPercentChange)
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .height(52.dp)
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
                .padding(3.dp)
                .clip(RoundedCornerShape(13.dp))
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
            BrightnessBarLabels(percent = percent, fg = Color(0xFF121622))
        }
    }
}

@Composable
private fun BrightnessBarLabels(percent: Int, fg: Color) {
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
            LvIcon(icon = R.drawable.ic_xr_sun, tint = fg, size = 20.dp)
            Text(text = "亮度", color = fg, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(
            text = "${percent.coerceIn(10, 100)}%",
            color = fg,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
        )
    }
}

/**
 * 纯正 iOS 开关（58×34dp 优雅比例，激活态 Apple 蓝/翠绿配纯白圆滑块）。
 */
@Composable
fun XingruiIosSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val thumbOffset by animateFloatAsState(
        targetValue = if (checked) 24f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "ios-switch-thumb",
    )
    Box(
        modifier = modifier
            .width(58.dp)
            .height(34.dp)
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
                .size(28.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * WWDC26 16dp 外槽 + 12dp 纯白选中滑块分段切换器（克制比例，清晰不臃肿）。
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
            .height(if (compact) 40.dp else 46.dp)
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
                    .clip(shape)
                    .background(if (active) tokens.activePillBg else Color.Transparent)
                    .clickable { onSelected(index) }
                    .padding(horizontal = if (compact) 12.dp else 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = if (active) tokens.activePillText else tokens.inkSecondary,
                    fontSize = if (compact) 17.sp else 19.sp,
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
 * 大屏柔和圆角步进器：`− | 数值 | +`（等宽数字零抖动）。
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
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(tokens.subtleFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(46.dp)
                .fillMaxHeight()
                .clickable(onClick = onMinus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "−", color = tokens.inkPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = valueText,
            color = tokens.inkPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = TextStyle(fontFeatureSettings = XingruiDesignTokens.TabularFeature),
            modifier = Modifier
                .widthIn(min = 78.dp)
                .padding(horizontal = 8.dp),
        )
        Box(
            modifier = Modifier
                .width(46.dp)
                .fillMaxHeight()
                .clickable(onClick = onPlus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "+", color = tokens.inkPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}
