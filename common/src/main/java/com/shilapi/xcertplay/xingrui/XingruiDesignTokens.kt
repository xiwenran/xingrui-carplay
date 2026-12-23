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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 星瑞原生与 CarPlay 投屏四页主导航枚举（兼容宿主页面路由）。
 */
enum class XingruiPrimaryPage(val shortLabel: String) {
    NAV_SPLIT("导航"),
    WIDGETS("小组件"),
    CABIN("座舱"),
    SETTINGS("设置"),
}

/**
 * iOS 26 纯白液态玻璃（Liquid Glass）＋ 原生 Apple CarPlay 大字号设计令牌唯一真源：
 * 1) 默认浅色冰霜透白液态玻璃主题：柔焦冰蓝云雾基底（#DFE9F5）+ 半透明霜白折射面板 + 纯白高瓷激活胶囊（#FFFFFF）；
 * 2) 严格对齐 Apple 官方文本色阶（#1C1C1E 主字 / #636366 次级字 / #8E8E93 辅助字）与真实 Regular(400) / Medium(500) / SemiBold(600) 字重层次；
 * 3) 1440dp 车载视网膜画布（1920px 宽屏下 density = 1.3333x）原生 CarPlay 大字号阶梯：
 *    - 侧栏一级目录 28sp (=37.3px)、主胶囊标题 26–32sp (=35–43px)、页面大标题 34sp (=45.3px)、滑柱大读数 40–42sp (=53–56px)、副字 19–22sp (=25–29px)；
 * 4) 卡片与浮层启用柔和悬浮景深阴影与 1.5dp 斜向镜面高光边框，60fps 视频主画面保持零 CPU 像素拷贝。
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
    val BrandGreen = Color(0xFF34C759)
    val AccentCoolBlue = Color(0xFF0A84FF)
    val AccentIceBlue = Color(0xFF1FA7FA)
    val AccentWarmOrange = Color(0xFFFF6B2C)
    val AccentSunAmber = Color(0xFFFF9F0A)
    val AccentSiriIndigo = Color(0xFF4C66F5)
    val PorcelainWhite = Color(0xFFFFFFFF)
    val PorcelainInkPrimary = Color(0xFF1C1C1E)
    val PorcelainInkSecondary = Color(0xFF636366)
    val PorcelainInkTertiary = Color(0xFF8E8E93)
    const val TabularFeature = "tnum"

    /**
     * 使用系统原生无衬线字体家族（Flyme Sans / Noto Sans CJK SC）：
     * 完整具备真实 Regular(400) / Medium(500) / SemiBold(600) 字重区分，彻底消除全粗体贴纸感。
     */
    val XingruiSansFamily: FontFamily = FontFamily.SansSerif

    /** 统一等宽数字样式，消除滑动调温与播放计时抖动。 */
    val TabularTextStyle: TextStyle = TextStyle(
        fontFamily = XingruiSansFamily,
        fontFeatureSettings = TabularFeature,
    )

    // 1920px 宽屏下 density = 1.3333x（1dp = 1.3333px，定稿 CSS px * 0.75 = dp/sp）
    const val BaseCanvasLongEdgeDp = 1440f
    val EdgePadDp = 14.dp
    val RailWidthDp = 96.dp
    val StageStartDp = 124.dp

    // iOS 26 Liquid Glass 大圆角体系（与 Neon 定稿 50px/64px/72px 1:1 对应）
    val RadiusShell = 36.dp
    val RadiusPillar = 52.dp
    val RadiusCard = 28.dp
    val RadiusSegTrack = 44.dp
    val RadiusSegThumb = 38.dp

    val AccentBlueGradientColors = listOf(
        Color(0xFF45BEFF),
        Color(0xFF0A84FF),
    )
    val AccentBlueHorizontalBrush: Brush = Brush.horizontalGradient(AccentBlueGradientColors)
    val AccentBlueVerticalBrush: Brush = Brush.verticalGradient(AccentBlueGradientColors)

    val SiriGradientColors = listOf(
        Color(0xFF64D2FF),
        Color(0xFF0A84FF),
        Color(0xFF5E7BFF),
        Color(0xFF5AC8FA),
    )
    val SiriHorizontalBrush: Brush = Brush.horizontalGradient(SiriGradientColors)
    val SiriVerticalBrush: Brush = Brush.verticalGradient(SiriGradientColors)

    fun forMode(darkMode: Boolean): XingruiTokens = if (darkMode) {
        // iOS 27 原生夜间深炭黑中性透景烟熏毛玻璃（零冷蓝偏色，与底部黑色原车栏及深色壁纸无缝融合）
        XingruiTokens(
            darkMode = true,
            windowBg = Color(0xFF141416),
            railBg = Color(0xCC1E1E22),
            railActiveBg = PorcelainWhite,
            cardBg = Color(0xD6202024),
            cardBgBottom = Color(0xCC18181C),
            // Android 9 无窗口级实时 Gaussian Blur，弹出式模态浮层采用 98% 高遮蔽率深炭磨砂基底，彻底隔绝底层地图文字串字
            popoverBg = Color(0xFA242429),
            popoverBgBottom = Color(0xF81B1B1F),
            subtleFill = Color(0x28FFFFFF),
            subtleHover = Color(0x36FFFFFF),
            activePillBg = PorcelainWhite,
            activePillText = PorcelainInkPrimary,
            activePillSubText = PorcelainInkSecondary,
            hairline = Color(0x1FFFFFFF),
            topSpecular = Color(0x42FFFFFF),
            rimBottom = Color(0x14FFFFFF),
            tileRim = Color(0x24FFFFFF),
            activeRim = Color(0x55FFFFFF),
            accentBlue = AccentCoolBlue,
            accentBlueSoft = Color(0x290A84FF),
            inkPrimary = Color(0xFFF5F5F7),
            inkSecondary = Color(0xFFAEAEB2),
            inkMuted = Color(0xFF8E8E93),
            primaryBtnBg = PorcelainWhite,
            primaryBtnText = PorcelainInkPrimary,
            iosSwitchGreen = Color(0xFF30D158),
            brandGreen = Color(0xFF30D158),
            brandGreenSoft = Color(0x2E30D158),
            brandGreenText = Color(0xFF3CE068),
            warmArrow = AccentWarmOrange,
            coolArrow = AccentCoolBlue,
            warningAmber = AccentSunAmber,
            dangerRed = Color(0xFFFF453A),
            dangerSoftBg = Color(0x28FF453A),
        )
    } else {
        // Apple HIG / iOS 27 标准纯净中性银白液态玻璃色板（零暖米黄、零刺眼冰蓝：#F2F2F7 苹果标准银灰底 + tertiarySystemFill + #FFFFFF 高瓷胶囊）
        XingruiTokens(
            darkMode = false,
            windowBg = Color(0xFFF2F2F7),
            railBg = Color(0xD6F6F6F9),
            railActiveBg = PorcelainWhite,
            cardBg = Color(0xDEFFFFFF),
            cardBgBottom = Color(0xD6F7F7FA),
            // 98% 高遮蔽率纯净苹果银白磨砂基底，百搭任意 CarPlay 墙纸与高德浅色地图，零发黄且防文字穿透
            popoverBg = Color(0xFAF8F8FB),
            popoverBgBottom = Color(0xF6F2F2F7),
            subtleFill = Color(0x1F767680),
            subtleHover = Color(0x2E767680),
            activePillBg = PorcelainWhite,
            activePillText = PorcelainInkPrimary,
            activePillSubText = PorcelainInkSecondary,
            hairline = Color(0x1A3C3C43),
            topSpecular = Color(0xF0FFFFFF),
            rimBottom = Color(0x4DFFFFFF),
            tileRim = Color(0x88FFFFFF),
            activeRim = Color(0xFFFFFFFF),
            accentBlue = AccentCoolBlue,
            accentBlueSoft = Color(0x1F0A84FF),
            inkPrimary = PorcelainInkPrimary,
            inkSecondary = PorcelainInkSecondary,
            inkMuted = PorcelainInkTertiary,
            primaryBtnBg = PorcelainWhite,
            primaryBtnText = PorcelainInkPrimary,
            iosSwitchGreen = BrandGreen,
            brandGreen = BrandGreen,
            brandGreenSoft = Color(0x2434C759),
            brandGreenText = Color(0xFF1B9A3E),
            warmArrow = AccentWarmOrange,
            coolArrow = AccentCoolBlue,
            warningAmber = AccentSunAmber,
            dangerRed = Color(0xFFE02E24),
            dangerSoftBg = Color(0x18FF3B30),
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
 * 预烘焙 iOS 26 冰霜丝绸液态玻璃壁纸（进程级单张 640×360 缓存，给半透明毛玻璃面板提供真实折射层次，运行期单次贴图 0 开销）。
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
    val w = 640
    val h = 360
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    if (darkMode) {
        // iOS 27 纯净深空钛灰环境底（零偏色，与 Flyme 底栏黑底及任意夜间 CarPlay 墙纸无缝衔接）
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                android.graphics.Color.rgb(18, 18, 21),
                android.graphics.Color.rgb(26, 26, 30),
                android.graphics.Color.rgb(17, 17, 20),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        paint.shader = android.graphics.RadialGradient(
            w * 0.20f, h * 0.22f, w * 0.56f,
            intArrayOf(
                android.graphics.Color.argb(46, 86, 88, 98),
                android.graphics.Color.argb(0, 19, 19, 22),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        paint.shader = android.graphics.RadialGradient(
            w * 0.78f, h * 0.76f, w * 0.54f,
            intArrayOf(
                android.graphics.Color.argb(42, 74, 78, 92),
                android.graphics.Color.argb(0, 18, 18, 21),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    } else {
        // Apple 标准纯净珍珠银白柔光环境底（彻底抽除暖米黄与高饱和冷蓝，百搭一切 CarPlay 投屏墙纸）
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                android.graphics.Color.rgb(236, 237, 242),
                android.graphics.Color.rgb(245, 245, 248),
                android.graphics.Color.rgb(234, 235, 240),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 左上珍珠纯白漫射高光带
        paint.shader = android.graphics.RadialGradient(
            w * 0.18f, h * 0.22f, w * 0.60f,
            intArrayOf(
                android.graphics.Color.argb(175, 255, 255, 255),
                android.graphics.Color.argb(0, 242, 242, 247),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 右上清透银白柔光带
        paint.shader = android.graphics.RadialGradient(
            w * 0.80f, h * 0.20f, w * 0.54f,
            intArrayOf(
                android.graphics.Color.argb(150, 250, 251, 254),
                android.graphics.Color.argb(0, 240, 241, 246),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

        // 中下极淡银灰丝绸立体折痕
        paint.shader = android.graphics.RadialGradient(
            w * 0.54f, h * 0.90f, w * 0.52f,
            intArrayOf(
                android.graphics.Color.argb(76, 212, 215, 224),
                android.graphics.Color.argb(0, 238, 239, 244),
            ),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
    }

    return bmp.asImageBitmap()
}

/**
 * iOS 26 Liquid Glass 外层大面板：
 * 配备柔和悬浮景深阴影（ambient/spot 低不透明度蓝灰弥散）+ 半透明霜白斜向渐变 + 1.5dp 镜面高光描边。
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
    val elevation = if (isPopover) 22.dp else 12.dp
    val shadowTint = if (tokens.darkMode) Color(0x66000000) else Color(0x28122444)

    Box(
        modifier = modifier
            .shadow(
                elevation = elevation,
                shape = shape,
                ambientColor = shadowTint,
                spotColor = shadowTint,
            )
            .clip(shape)
            .drawWithCache {
                val radiusPx = cornerRadius.toPx()
                val cr = CornerRadius(radiusPx, radiusPx)
                val fillBrush = Brush.linearGradient(
                    colors = listOf(topBg, bottomBg, topBg.copy(alpha = (topBg.alpha * 0.96f).coerceIn(0f, 1f))),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.topSpecular,
                        tokens.rimBottom,
                        tokens.topSpecular.copy(alpha = (tokens.topSpecular.alpha * 0.85f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val strokeW = 1.5.dp.toPx()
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

enum class XingruiTileTone {
    PRIMARY_BLUE,
    WARM_ORANGE,
    WHITE_PILL,
    ACTIVE_GREEN,
    SIRI_INDIGO,
    ;

    fun semanticAccentColor(tokens: XingruiTokens): Color = when (this) {
        PRIMARY_BLUE -> XingruiDesignTokens.AccentIceBlue
        WARM_ORANGE -> XingruiDesignTokens.AccentWarmOrange
        ACTIVE_GREEN -> tokens.iosSwitchGreen
        SIRI_INDIGO -> XingruiDesignTokens.AccentSiriIndigo
        WHITE_PILL -> tokens.accentBlue
    }
}

/**
 * iOS 26 Liquid Glass 功能胶囊 / 磁贴：
 * - 开启激活态：纯白高瓷底（#FFFFFF）＋ 柔和悬浮投影 ＋ 镜面高光内缘 ＋ #1C1C1E 清晰深炭字；
 * - 待机关闭态：清透冰蓝液态毛玻璃槽（subtleFill）＋ 细腻白高光描边。
 */
@Composable
fun LiquidBentoTile(
    active: Boolean,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = XingruiDesignTokens.RadiusCard,
    activeTone: XingruiTileTone = XingruiTileTone.PRIMARY_BLUE,
    content: @Composable (fgColor: Color, subColor: Color) -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fg = if (!active) tokens.inkPrimary else tokens.activePillText
    val sub = if (!active) tokens.inkSecondary else tokens.inkMuted
    val shadowTint = if (tokens.darkMode) Color(0x52000000) else Color(0x22122444)

    val activeState by rememberUpdatedState(active)
    val tokensState by rememberUpdatedState(tokens)

    Box(
        modifier = modifier
            .then(
                if (active) {
                    Modifier.shadow(
                        elevation = 9.dp,
                        shape = shape,
                        ambientColor = shadowTint,
                        spotColor = shadowTint,
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .drawWithCache {
                // 显式读取 State<T> 以确保 Compose CacheDrawModifierNode 在 active 或日夜 tokens 切换而尺寸不变时立即重建画刷
                val isAct = activeState
                val tks = tokensState
                val rPx = cornerRadius.toPx()
                val strokeW = 1.25.dp.toPx()
                val half = strokeW / 2f
                val fillBrush = if (isAct) {
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFFFFFFFF),
                            Color(0xFFFAFBFD),
                        ),
                    )
                } else {
                    Brush.linearGradient(
                        colors = listOf(
                            tks.subtleFill,
                            tks.subtleFill.copy(alpha = (tks.subtleFill.alpha * 0.78f).coerceIn(0f, 1f)),
                        ),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    )
                }
                val rimBrush = if (isAct) {
                    Brush.verticalGradient(
                        listOf(
                            Color.White,
                            tks.activeRim.copy(alpha = 0.75f),
                        ),
                    )
                } else {
                    Brush.linearGradient(
                        colors = listOf(
                            tks.tileRim,
                            tks.tileRim.copy(alpha = (tks.tileRim.alpha * 0.35f).coerceIn(0f, 1f)),
                            tks.tileRim.copy(alpha = (tks.tileRim.alpha * 0.75f).coerceIn(0f, 1f)),
                        ),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    )
                }
                onDrawBehind {
                    drawRoundRect(
                        brush = fillBrush,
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
 * 座椅通风 / 加热档位指示圆点（公开共享组件）。
 */
@Composable
fun SeatLevelDots(
    level: Int,
    maxLevel: Int = 3,
    activeColor: Color,
    inactiveColor: Color,
    dotSize: Dp = 6.dp,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 1..maxLevel) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(if (i <= level) activeColor else inactiveColor),
            )
        }
    }
}

// ==================== 精致 Apple SF Symbol 风格车载矢量微图标集 ====================

/** 暖阳 / 亮度 SF Symbol 矢量图标。 */
@Composable
fun XingruiSfSunIcon(
    tint: Color = XingruiDesignTokens.AccentSunAmber,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val c = Offset(s * 0.5f, s * 0.5f)
        drawCircle(color = tint, radius = s * 0.21f, center = c)
        val stroke = (s * 0.082f).coerceAtLeast(2f)
        val rInner = s * 0.31f
        val rOuter = s * 0.43f
        for (deg in 0 until 360 step 45) {
            val rad = Math.toRadians(deg.toDouble())
            val cos = kotlin.math.cos(rad).toFloat()
            val sin = kotlin.math.sin(rad).toFloat()
            drawLine(
                color = tint,
                start = Offset(c.x + cos * rInner, c.y + sin * rInner),
                end = Offset(c.x + cos * rOuter, c.y + sin * rOuter),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** 四叶冰蓝空调风扇 SF Symbol 矢量图标。 */
@Composable
fun XingruiSfFanIcon(
    tint: Color = XingruiDesignTokens.AccentIceBlue,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val cx = s * 0.5f
        val cy = s * 0.5f
        val blade1 = Path().apply {
            moveTo(cx, cy)
            cubicTo(cx, s * 0.34f, s * 0.62f, s * 0.16f, s * 0.74f, s * 0.21f)
            cubicTo(s * 0.85f, s * 0.25f, s * 0.83f, s * 0.41f, s * 0.71f, s * 0.47f)
            cubicTo(s * 0.64f, s * 0.50f, s * 0.56f, cy, cx, cy)
            close()
        }
        val blade2 = Path().apply {
            moveTo(cx, cy)
            cubicTo(s * 0.66f, cy, s * 0.84f, s * 0.62f, s * 0.79f, s * 0.74f)
            cubicTo(s * 0.75f, s * 0.85f, s * 0.59f, s * 0.83f, s * 0.53f, s * 0.71f)
            cubicTo(s * 0.50f, s * 0.64f, cy, s * 0.56f, cx, cy)
            close()
        }
        val blade3 = Path().apply {
            moveTo(cx, cy)
            cubicTo(cx, s * 0.66f, s * 0.38f, s * 0.84f, s * 0.26f, s * 0.79f)
            cubicTo(s * 0.15f, s * 0.75f, s * 0.17f, s * 0.59f, s * 0.29f, s * 0.53f)
            cubicTo(s * 0.36f, s * 0.50f, s * 0.44f, cy, cx, cy)
            close()
        }
        val blade4 = Path().apply {
            moveTo(cx, cy)
            cubicTo(s * 0.34f, cy, s * 0.16f, s * 0.38f, s * 0.21f, s * 0.26f)
            cubicTo(s * 0.25f, s * 0.15f, s * 0.41f, s * 0.17f, s * 0.47f, s * 0.29f)
            cubicTo(s * 0.50f, s * 0.36f, cy, s * 0.44f, cx, cy)
            close()
        }
        drawPath(blade1, tint)
        drawPath(blade2, tint)
        drawPath(blade3, tint)
        drawPath(blade4, tint)
        drawCircle(Color.White, radius = s * 0.085f, center = Offset(cx, cy))
        drawCircle(tint, radius = s * 0.045f, center = Offset(cx, cy))
    }
}

/** 吹风模式三态（0=吹窗, 1=吹面, 2=吹脚）乘员剪影+方向风箭 SF Symbol 图标。 */
@Composable
fun XingruiSfAirflowIcon(
    modeIndex: Int,
    tint: Color,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val stroke = (s * 0.072f).coerceAtLeast(2f)
        // 右侧坐姿乘员剪影
        drawCircle(color = tint, radius = s * 0.095f, center = Offset(s * 0.66f, s * 0.29f))
        val seatBody = Path().apply {
            moveTo(s * 0.59f, s * 0.44f)
            lineTo(s * 0.52f, s * 0.67f)
            lineTo(s * 0.80f, s * 0.67f)
        }
        drawPath(
            path = seatBody,
            color = tint,
            style = Stroke(width = s * 0.115f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        when (modeIndex) {
            0 -> {
                // 吹窗（左斜向上箭头）
                drawLine(tint, Offset(s * 0.18f, s * 0.52f), Offset(s * 0.34f, s * 0.24f), stroke, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(s * 0.20f, s * 0.26f)
                    lineTo(s * 0.35f, s * 0.23f)
                    lineTo(s * 0.37f, s * 0.38f)
                }
                drawPath(head, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            1 -> {
                // 吹面（水平向右直吹箭头）
                drawLine(tint, Offset(s * 0.17f, s * 0.36f), Offset(s * 0.43f, s * 0.36f), stroke, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(s * 0.34f, s * 0.26f)
                    lineTo(s * 0.45f, s * 0.36f)
                    lineTo(s * 0.34f, s * 0.46f)
                }
                drawPath(head, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            else -> {
                // 吹脚（斜向下箭头）
                drawLine(tint, Offset(s * 0.20f, s * 0.50f), Offset(s * 0.38f, s * 0.72f), stroke, StrokeCap.Round)
                val head = Path().apply {
                    moveTo(s * 0.25f, s * 0.72f)
                    lineTo(s * 0.39f, s * 0.73f)
                    lineTo(s * 0.39f, s * 0.59f)
                }
                drawPath(head, tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** 座椅通风（座椅轮廓 + 三道柔和冰蓝微风）SF Symbol 图标。 */
@Composable
fun XingruiSfSeatVentIcon(
    tint: Color = XingruiDesignTokens.AccentIceBlue,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val seatStroke = (s * 0.115f).coerceAtLeast(2.4f)
        val seat = Path().apply {
            moveTo(s * 0.30f, s * 0.20f)
            lineTo(s * 0.24f, s * 0.64f)
            lineTo(s * 0.66f, s * 0.64f)
        }
        drawPath(seat, tint, style = Stroke(width = seatStroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(tint, Offset(s * 0.24f, s * 0.78f), Offset(s * 0.64f, s * 0.78f), (s * 0.08f).coerceAtLeast(2f), StrokeCap.Round)

        val waveStroke = (s * 0.062f).coerceAtLeast(1.8f)
        for (idx in 0..2) {
            val y = s * (0.28f + idx * 0.12f)
            val wPath = Path().apply {
                moveTo(s * 0.44f, y)
                cubicTo(s * 0.54f, y - s * 0.05f, s * 0.64f, y + s * 0.05f, s * 0.76f, y)
            }
            drawPath(wPath, tint, style = Stroke(width = waveStroke, cap = StrokeCap.Round))
        }
    }
}

/** 座椅加热（座椅轮廓 + 三道向上升腾暖橙热波纹）SF Symbol 图标。 */
@Composable
fun XingruiSfSeatHeatIcon(
    tint: Color = XingruiDesignTokens.AccentWarmOrange,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val seatStroke = (s * 0.115f).coerceAtLeast(2.4f)
        val seat = Path().apply {
            moveTo(s * 0.28f, s * 0.22f)
            lineTo(s * 0.23f, s * 0.66f)
            lineTo(s * 0.68f, s * 0.66f)
        }
        drawPath(seat, tint, style = Stroke(width = seatStroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(tint, Offset(s * 0.24f, s * 0.79f), Offset(s * 0.66f, s * 0.79f), (s * 0.08f).coerceAtLeast(2f), StrokeCap.Round)

        val waveStroke = (s * 0.062f).coerceAtLeast(1.8f)
        for (idx in 0..2) {
            val x = s * (0.46f + idx * 0.13f)
            val hPath = Path().apply {
                moveTo(x, s * 0.50f)
                cubicTo(x - s * 0.045f, s * 0.40f, x + s * 0.045f, s * 0.30f, x, s * 0.20f)
            }
            drawPath(hPath, tint, style = Stroke(width = waveStroke, cap = StrokeCap.Round))
        }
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
 * 96dp 宽一体化左侧垂直导航轨（保留宿主兼容）。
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
                .padding(top = 16.dp, bottom = 14.dp, start = 8.dp, end = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = clockText,
                color = tokens.inkPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                style = XingruiDesignTokens.TabularTextStyle,
                maxLines = 1,
            )
            Spacer(Modifier.height(18.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                XingruiPrimaryPage.entries.forEach { page ->
                    val active = currentPage == page
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) tokens.activePillBg else Color.Transparent)
                            .clickable { onSelectPage(page) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = page.shortLabel,
                            color = if (active) tokens.activePillText else tokens.inkSecondary,
                            fontSize = 18.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            LiquidBentoTile(
                active = false,
                onClick = onToggleQuickPopover,
                tokens = tokens,
                cornerRadius = 18.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) { fg, _ ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = driverTempText,
                        color = fg,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = XingruiDesignTokens.TabularTextStyle,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻 Neon 定稿 `01_快捷车控` 宽胖满圆头垂直纯白液面大滑柱：
 * - 顶部大字号读数（40–42sp SemiBold `tabular-nums`，如 `24.0°`、`2 档`）；
 * - 底部精致语义彩色矢量微图标（暖阳 / 冰蓝四叶风扇）；
 * - 纯白高瓷液面（#FFFFFF）0 延迟跟手上下滑动，拉到底可关停空调。
 */
@Composable
fun LiquidVerticalPillarSlider(
    fraction: Float,
    centerText: String,
    @DrawableRes subIconRes: Int? = null,
    subIconText: String? = null,
    showTicks: Boolean = false,
    warmTopArrow: Boolean = false,
    fillLiquid: Boolean = true,
    offAtZero: Boolean = false,
    previewLabelForFraction: ((Float) -> String)? = null,
    onStepUp: () -> Unit,
    onStepDown: () -> Unit,
    onDragFraction: (Float) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    compactText: Boolean = false,
) {
    var draggingFraction by remember { mutableStateOf<Float?>(null) }
    val targetFraction = (draggingFraction ?: fraction).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = if (draggingFraction != null) 0 else 120),
        label = "pillar-liquid-fill",
    )
    val effectiveFraction = draggingFraction ?: animatedFraction
    val displayLabel = draggingFraction?.let { r -> previewLabelForFraction?.invoke(r) } ?: centerText

    val latestOnStepUp by rememberUpdatedState(onStepUp)
    val latestOnStepDown by rememberUpdatedState(onStepDown)
    val latestOnDrag by rememberUpdatedState(onDragFraction)
    val shape = RoundedCornerShape(XingruiDesignTokens.RadiusPillar)

    val isOff = offAtZero && effectiveFraction <= 0.04f
    val fillHeightRatio = if (isOff) {
        0f
    } else {
        (0.18f + effectiveFraction * 0.80f).coerceIn(0.18f, 0.98f)
    }

    val shadowTint = if (tokens.darkMode) Color(0x45000000) else Color(0x1E122444)

    Box(
        modifier = modifier
            .shadow(
                elevation = 8.dp,
                shape = shape,
                ambientColor = shadowTint,
                spotColor = shadowTint,
            )
            .clip(shape)
            .drawWithCache {
                val rPx = XingruiDesignTokens.RadiusPillar.toPx()
                val strokeW = 1.4.dp.toPx()
                val half = strokeW / 2f
                val bgBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.subtleFill,
                        tokens.subtleFill.copy(alpha = (tokens.subtleFill.alpha * 0.72f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.tileRim,
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.35f).coerceIn(0f, 1f)),
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.85f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                onDrawBehind {
                    drawRoundRect(brush = bgBrush, cornerRadius = CornerRadius(rPx, rPx))
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        draggingFraction = ((h - offset.y) / h).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        draggingFraction?.let { latestOnDrag(it) }
                        draggingFraction = null
                    },
                    onDragCancel = {
                        draggingFraction = null
                    },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        draggingFraction = ((h - change.position.y) / h).coerceIn(0f, 1f)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    when {
                        offset.y < h * 0.22f -> latestOnStepUp()
                        offset.y > h * 0.78f -> latestOnStepDown()
                        else -> latestOnDrag(((h - offset.y) / h).coerceIn(0f, 1f))
                    }
                }
            },
    ) {
        // 纯白液面层（位于文字与图标下层，深炭黑文字 + 彩色 SF 图标在透白槽与纯白液面上均清晰锐利）
        if (fillLiquid && fillHeightRatio > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(fillHeightRatio)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xFFFFFFFF),
                                Color(0xFFFCFDFF),
                            ),
                        ),
                    ),
            )
        }

        // 顶部大号读数 + 底部彩色 SF Symbol 微图标（1:1 复刻图 01）
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 38.dp, bottom = 36.dp, start = 10.dp, end = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = displayLabel,
                color = if (tokens.darkMode && fillHeightRatio < 0.78f) tokens.inkPrimary else XingruiDesignTokens.PorcelainInkPrimary,
                fontSize = if (compactText) 32.sp else 40.sp,
                fontWeight = FontWeight.SemiBold,
                style = XingruiDesignTokens.TabularTextStyle,
                maxLines = 1,
                softWrap = false,
            )

            Box(contentAlignment = Alignment.Center) {
                if (warmTopArrow) {
                    XingruiSfSunIcon(
                        tint = XingruiDesignTokens.AccentSunAmber,
                        size = 50.dp,
                    )
                } else if (subIconRes != null) {
                    LvIcon(
                        icon = subIconRes,
                        tint = XingruiDesignTokens.AccentIceBlue,
                        size = 44.dp,
                    )
                } else {
                    XingruiSfFanIcon(
                        tint = if (isOff) tokens.inkMuted else XingruiDesignTokens.AccentIceBlue,
                        size = 50.dp,
                    )
                }
            }
        }
    }
}

/**
 * 1:1 复刻 Neon 定稿图 01（全宽亮度滑条）与图 02（分屏温度 / 风量整条左右滑动大胶囊）：
 * - 满圆角胶囊（height / 2 圆角）+ 纯白高瓷水平液面 + 左侧彩色微图标与主标题 + 右侧大号等宽读数。
 */
@Composable
fun LiquidHorizontalCapsuleSlider(
    title: String,
    valueText: String,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    height: Dp = 84.dp,
    titleSize: TextUnit = 28.sp,
    valueSize: TextUnit = 34.sp,
    enabled: Boolean = true,
    previewValueText: ((Float) -> String)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val target = (dragging ?: fraction).coerceIn(0f, 1f)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = if (dragging != null) 0 else 110),
        label = "capsule-h-slider",
    )
    val eff = dragging ?: animated
    val displayText = dragging?.let { previewValueText?.invoke(it) } ?: valueText
    val latestOnChange by rememberUpdatedState(onFractionChange)
    val radius = height / 2
    val shape = RoundedCornerShape(radius)
    val shadowTint = if (tokens.darkMode) Color(0x40000000) else Color(0x1A122444)

    Box(
        modifier = modifier
            .height(height)
            .shadow(
                elevation = 6.dp,
                shape = shape,
                ambientColor = shadowTint,
                spotColor = shadowTint,
            )
            .clip(shape)
            .drawWithCache {
                val rPx = radius.toPx()
                val strokeW = 1.3.dp.toPx()
                val half = strokeW / 2f
                val bgBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.subtleFill,
                        tokens.subtleFill.copy(alpha = (tokens.subtleFill.alpha * 0.74f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.tileRim,
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.35f).coerceIn(0f, 1f)),
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.85f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                onDrawBehind {
                    drawRoundRect(brush = bgBrush, cornerRadius = CornerRadius(rPx, rPx))
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
            .then(
                if (enabled) {
                    Modifier
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    dragging = (offset.x / w).coerceIn(0f, 1f)
                                },
                                onDragEnd = {
                                    dragging?.let { latestOnChange(it) }
                                    dragging = null
                                },
                                onDragCancel = { dragging = null },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    dragging = (change.position.x / w).coerceIn(0f, 1f)
                                },
                            )
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                latestOnChange((offset.x / w).coerceIn(0f, 1f))
                            }
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        // 纯白液面层（从左向右跟手填充）
        if (eff > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(eff.coerceIn(0.08f, 1f))
                    .background(
                        if (enabled) {
                            Brush.horizontalGradient(
                                listOf(Color(0xFFFFFFFF), Color(0xFFFCFDFF)),
                            )
                        } else {
                            Brush.horizontalGradient(
                                listOf(tokens.inkMuted.copy(alpha = 0.25f), tokens.inkMuted.copy(alpha = 0.20f)),
                            )
                        },
                    ),
            )
        }

        // 双层裁切文字与图标：未填充区使用当前主题 inkPrimary，纯白液面覆盖区使用深炭黑 #1C1C1E
        CapsuleSliderForegroundRow(
            title = title,
            displayText = displayText,
            fgColor = if (enabled) tokens.inkPrimary else tokens.inkMuted,
            titleSize = titleSize,
            valueSize = valueSize,
            leadingIcon = leadingIcon,
        )

        if (enabled && eff > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        val rightX = size.width * eff.coerceIn(0.08f, 1f)
                        clipRect(left = 0f, top = 0f, right = rightX, bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    },
            ) {
                CapsuleSliderForegroundRow(
                    title = title,
                    displayText = displayText,
                    fgColor = XingruiDesignTokens.PorcelainInkPrimary,
                    titleSize = titleSize,
                    valueSize = valueSize,
                    leadingIcon = leadingIcon,
                )
            }
        }
    }
}

@Composable
private fun CapsuleSliderForegroundRow(
    title: String,
    displayText: String,
    fgColor: Color,
    titleSize: TextUnit,
    valueSize: TextUnit,
    leadingIcon: (@Composable () -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            leadingIcon?.invoke()
            Text(
                text = title,
                color = fgColor,
                fontSize = titleSize,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        Text(
            text = displayText,
            color = fgColor,
            fontSize = valueSize,
            fontWeight = FontWeight.SemiBold,
            style = XingruiDesignTokens.TabularTextStyle,
            maxLines = 1,
        )
    }
}

/**
 * 1:1 复刻 Neon 定稿的水平滑动分段大胶囊轨（支持点按 + 从左滑到右连续拖拽切换！）：
 * 用于：`吹窗 → 吹面 → 吹脚` 三段轨、`原声 | 影院 | 流行 | 人声` 音效四段轨、`循环录像 | 紧急锁定 | U 盘视频` 三段轨。
 */
@Composable
fun LiquidSlidingSegmentTrack(
    count: Int,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    trackHeight: Dp = 84.dp,
    trackPadding: Dp = 7.dp,
    itemContent: @Composable (index: Int, isSelected: Boolean) -> Unit,
) {
    val safeCount = count.coerceAtLeast(1)
    val safeSelected = selectedIndex.coerceIn(0, safeCount - 1)
    val latestOnSelected by rememberUpdatedState(onSelected)
    val trackRadius = trackHeight / 2
    val thumbRadius = (trackHeight - trackPadding * 2) / 2
    val animatedIndex by animateFloatAsState(
        targetValue = safeSelected.toFloat(),
        animationSpec = tween(durationMillis = 170),
        label = "sliding-seg-index",
    )
    val shadowTint = if (tokens.darkMode) Color(0x45000000) else Color(0x1E122444)

    BoxWithConstraints(
        modifier = modifier
            .height(trackHeight)
            .clip(RoundedCornerShape(trackRadius))
            .drawWithCache {
                val rPx = trackRadius.toPx()
                val strokeW = 1.3.dp.toPx()
                val half = strokeW / 2f
                val bgBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.subtleFill,
                        tokens.subtleFill.copy(alpha = (tokens.subtleFill.alpha * 0.72f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.tileRim,
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.35f).coerceIn(0f, 1f)),
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.85f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                onDrawBehind {
                    drawRoundRect(brush = bgBrush, cornerRadius = CornerRadius(rPx, rPx))
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
            .pointerInput(safeCount) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val idx = ((offset.x / w) * safeCount).toInt().coerceIn(0, safeCount - 1)
                        latestOnSelected(idx)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val idx = ((change.position.x / w) * safeCount).toInt().coerceIn(0, safeCount - 1)
                        latestOnSelected(idx)
                    },
                )
            }
            .pointerInput(safeCount) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val idx = ((offset.x / w) * safeCount).toInt().coerceIn(0, safeCount - 1)
                    latestOnSelected(idx)
                }
            }
            .padding(trackPadding),
    ) {
        val innerWidth = (maxWidth).coerceAtLeast(1.dp)
        val cellWidth = innerWidth / safeCount

        // 纯白高瓷悬浮滑动滑块
        Box(
            modifier = Modifier
                .offset(x = cellWidth * animatedIndex)
                .width(cellWidth)
                .fillMaxHeight()
                .shadow(
                    elevation = 7.dp,
                    shape = RoundedCornerShape(thumbRadius),
                    ambientColor = shadowTint,
                    spotColor = shadowTint,
                )
                .clip(RoundedCornerShape(thumbRadius))
                .background(XingruiDesignTokens.PorcelainWhite),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            for (i in 0 until safeCount) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    itemContent(i, i == safeSelected)
                }
            }
        }
    }
}

/** 通用水平滑条（兼容设置子项调用，统一满圆角纯白液面）。 */
@Composable
fun LiquidHorizontalSlider(
    title: String,
    valueText: String,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    tokens: XingruiTokens,
    enabled: Boolean = true,
    previewValueText: ((Float) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    LiquidHorizontalCapsuleSlider(
        title = title,
        valueText = valueText,
        fraction = fraction,
        onFractionChange = onFractionChange,
        tokens = tokens,
        modifier = modifier,
        height = 68.dp,
        titleSize = 23.sp,
        valueSize = 24.sp,
        enabled = enabled,
        previewValueText = previewValueText,
    )
}

/** 全宽水平亮度滑动大胶囊（10%–100%，1:1 复刻图 01 顶部亮度条）。 */
@Composable
fun LiquidHorizontalBrightnessBar(
    percent: Int,
    onPercentChange: (Int) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    height: Dp = 104.dp,
) {
    val clamped = percent.coerceIn(10, 100)
    LiquidHorizontalCapsuleSlider(
        title = "亮度",
        valueText = "$clamped%",
        fraction = (clamped / 100f).coerceIn(0.10f, 1f),
        onFractionChange = { f ->
            onPercentChange((f * 100f).toInt().coerceIn(10, 100))
        },
        tokens = tokens,
        modifier = modifier,
        height = height,
        titleSize = 29.sp,
        valueSize = 32.sp,
        previewValueText = { f -> "${(f * 100f).toInt().coerceIn(10, 100)}%" },
        leadingIcon = {
            XingruiSfSunIcon(tint = XingruiDesignTokens.AccentSunAmber, size = 36.dp)
        },
    )
}

/**
 * 纯正 iOS 翠绿开关（74×44dp 大尺度，车载一眼可辨、一指好点）。
 */
@Composable
fun XingruiIosSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val thumbOffset by animateFloatAsState(
        targetValue = if (checked) 32f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "ios-switch-thumb",
    )
    val offTrackColor = if (tokens.darkMode) Color(0x47FFFFFF) else Color(0x3D787880)
    Box(
        modifier = modifier
            .width(76.dp)
            .height(44.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (checked) tokens.iosSwitchGreen else offTrackColor)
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
                .size(38.dp)
                .shadow(4.dp, CircleShape, ambientColor = Color(0x28000000), spotColor = Color(0x28000000))
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * 满圆角分段滑动切换器（支持点按与左右拖拽切换）。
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
    val h = if (compact) 52.dp else 62.dp
    LiquidSlidingSegmentTrack(
        count = options.size,
        selectedIndex = selectedIndex,
        onSelected = onSelected,
        tokens = tokens,
        modifier = if (fillWidth) modifier.fillMaxWidth() else modifier,
        trackHeight = h,
        trackPadding = 5.dp,
    ) { index, isSelected ->
        Text(
            text = options.getOrElse(index) { "" },
            color = if (isSelected) tokens.activePillText else tokens.inkSecondary,
            fontSize = if (compact) 20.sp else 23.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/**
 * 大屏柔和满圆角步进器：`− | 数值 | +`（等宽数字零抖动）。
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
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(tokens.subtleFill),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .fillMaxHeight()
                .clickable(onClick = onMinus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "−", color = tokens.inkPrimary, fontSize = 26.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            text = valueText,
            color = tokens.inkPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            style = XingruiDesignTokens.TabularTextStyle,
            modifier = Modifier
                .widthIn(min = 90.dp)
                .padding(horizontal = 8.dp),
        )
        Box(
            modifier = Modifier
                .width(52.dp)
                .fillMaxHeight()
                .clickable(onClick = onPlus),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "+", color = tokens.inkPrimary, fontSize = 26.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** 仪表飞屏（双屏投射箭头）SF Symbol 风格矢量微图标。 */
@Composable
fun XingruiSfClusterFlyIcon(
    tint: Color,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val st = (s * 0.082f).coerceAtLeast(2f)
        drawRoundRect(
            color = tint,
            topLeft = Offset(s * 0.12f, s * 0.20f),
            size = Size(s * 0.76f, s * 0.56f),
            cornerRadius = CornerRadius(s * 0.14f, s * 0.14f),
            style = Stroke(width = st),
        )
        val arrow = Path().apply {
            moveTo(s * 0.50f, s * 0.62f)
            lineTo(s * 0.50f, s * 0.34f)
            moveTo(s * 0.37f, s * 0.45f)
            lineTo(s * 0.50f, s * 0.33f)
            lineTo(s * 0.63f, s * 0.45f)
        }
        drawPath(arrow, tint, style = Stroke(width = st, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** 360 全景环视光环 SF Symbol 风格矢量微图标。 */
@Composable
fun XingruiSfAvm360Icon(
    tint: Color,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val st = (s * 0.082f).coerceAtLeast(2f)
        drawArc(
            color = tint,
            startAngle = 25f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(s * 0.12f, s * 0.26f),
            size = Size(s * 0.76f, s * 0.48f),
            style = Stroke(width = st, cap = StrokeCap.Round),
        )
        drawCircle(color = tint, radius = s * 0.13f, center = Offset(s * 0.50f, s * 0.50f))
    }
}

/**
 * 全项目统一 iOS 27 Liquid Glass 模态确认卡片（彻底替代 Android 原生方框 Material3 AlertDialog）：
 * 共享同一套日夜自适应中性透景毛玻璃、36dp 连续大圆角与满圆角胶囊动作按钮。
 */
@Composable
fun XingruiIosGlassModal(
    title: String,
    tokens: XingruiTokens,
    onDismiss: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    confirmDanger: Boolean = false,
    dismissText: String? = "取消",
    onExplicitDismissAction: (() -> Unit)? = null,
    width: Dp = 660.dp,
    body: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (tokens.darkMode) Color(0x88000000) else Color(0x52141418))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        LiquidGlassShell(
            tokens = tokens,
            isPopover = true,
            cornerRadius = 36.dp,
            modifier = Modifier
                .width(width)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Text(
                    text = title,
                    color = tokens.inkPrimary,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                body()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (dismissText != null) {
                        LiquidBentoTile(
                            active = false,
                            onClick = { (onExplicitDismissAction ?: onDismiss).invoke() },
                            tokens = tokens,
                            cornerRadius = 29.dp,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) { fg, _ ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = dismissText,
                                    color = if (onExplicitDismissAction != null) tokens.dangerRed else fg,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    val btnBg = when {
                        !confirmEnabled -> tokens.subtleFill
                        confirmDanger -> tokens.dangerRed
                        else -> tokens.accentBlue
                    }
                    val btnFg = if (!confirmEnabled) tokens.inkMuted else Color.White

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(29.dp))
                            .background(btnBg)
                            .then(
                                if (confirmEnabled) Modifier.clickable(onClick = onConfirm) else Modifier,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = confirmText,
                            color = btnFg,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
