package com.shilapi.xcertplay.xingrui.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import com.shilapi.xcertplay.xingrui.XingruiPreset
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * E02 车机轻量图像与壁纸安全解码工具：
 * 1) 外部壁纸解码强制按 `inSampleSize` 降采样至 `<= 1920x1080`（默认 RGB_565 省一半显存），
 *    防止 U 盘 12MB 5K 超大图片直接解码触发车机 OOM 闪退；
 * 2) 默认 CarPlay OEM 图标改用 180x180 轻量矢量绘制 + 内存缓存，彻底移出主线程 1024px 解码。
 */
object SafeBitmapDecoder {
    const val DEFAULT_MAX_WALLPAPER_WIDTH = 1920
    const val DEFAULT_MAX_WALLPAPER_HEIGHT = 1080
    const val OEM_ICON_SIZE_2X_PX = 120
    const val OEM_ICON_SIZE_PX = 180

    private val oemCacheLock = Any()
    private val cachedOemPngByKey = HashMap<String, ByteArray>(8)

    /**
     * 计算 2 的幂次 `inSampleSize`，保证采样后宽高严格 `<= reqMaxWidth x reqMaxHeight`。
     * 纯 JVM 可单测。
     */
    fun calculateInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        reqMaxWidth: Int = DEFAULT_MAX_WALLPAPER_WIDTH,
        reqMaxHeight: Int = DEFAULT_MAX_WALLPAPER_HEIGHT,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqMaxWidth <= 0 || reqMaxHeight <= 0) return 1
        var sample = 1
        while (srcWidth / sample > reqMaxWidth || srcHeight / sample > reqMaxHeight) {
            sample *= 2
        }
        return sample
    }

    /** 安全解码外部壁纸文件，强制降采样且最终尺寸严格不超过 [maxWidth] x [maxHeight]。 */
    fun decodeWallpaperFile(
        file: File,
        maxWidth: Int = DEFAULT_MAX_WALLPAPER_WIDTH,
        maxHeight: Int = DEFAULT_MAX_WALLPAPER_HEIGHT,
        preferRgb565: Boolean = true,
    ): Bitmap? {
        if (!file.isFile || !file.canRead()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            BitmapFactory.decodeFile(file.absolutePath, options)
        }.getOrNull() ?: return null
        return downscaleIfNeeded(decoded, maxWidth, maxHeight)
    }

    /** 安全解码外部壁纸 Content URI，强制降采样至 `<= maxWidth x maxHeight`。 */
    fun decodeWallpaperUri(
        context: Context,
        uri: Uri,
        maxWidth: Int = DEFAULT_MAX_WALLPAPER_WIDTH,
        maxHeight: Int = DEFAULT_MAX_WALLPAPER_HEIGHT,
        preferRgb565: Boolean = true,
    ): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOk = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.getOrDefault(false)
        if (!boundsOk) return null

        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxWidth, maxHeight)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (preferRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        }.getOrNull() ?: return null
        return downscaleIfNeeded(decoded, maxWidth, maxHeight)
    }

    /** 安全解码自定义 OEM 图标至 `<= 180x180`，避免主线程解码 1024px 大图。 */
    fun decodeCustomOemIconPreview(file: File, maxSizePx: Int = OEM_ICON_SIZE_PX): Bitmap? =
        decodeWallpaperFile(
            file = file,
            maxWidth = maxSizePx,
            maxHeight = maxSizePx,
            preferRgb565 = false,
        )

    /** 轻量绘制 120x120 / 180x180 Apple 官方规范 CarPlay OEM 返回车标（支持 3 款官方风格切换，零大图磁盘解码）。 */
    fun createDefaultOemIconBitmap(
        sizePx: Int = OEM_ICON_SIZE_PX,
        preset: XingruiPreset.OemIconPreset = XingruiPreset.OemIconPreset.APPLE_OFFICIAL,
    ): Bitmap {
        val size = sizePx.coerceIn(64, 512)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = size.toFloat()
        val radius = s * 0.225f

        val bgColors = when (preset) {
            XingruiPreset.OemIconPreset.APPLE_EMERALD -> intArrayOf(
                Color.parseColor("#44DF69"),
                Color.parseColor("#28B44B"),
                Color.parseColor("#1D933A"),
            )
            XingruiPreset.OemIconPreset.APPLE_OFFICIAL,
            XingruiPreset.OemIconPreset.XINGRUI_SILVER,
            -> intArrayOf(
                Color.parseColor("#2C2C2E"),
                Color.parseColor("#1C1C1E"),
                Color.parseColor("#121214"),
            )
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                s,
                bgColors,
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(RectF(0f, 0f, s, s), radius, radius, bgPaint)

        when (preset) {
            XingruiPreset.OemIconPreset.APPLE_OFFICIAL -> drawAppleOfficialCarGlyph(canvas, s)
            XingruiPreset.OemIconPreset.APPLE_EMERALD -> drawAppleCarPlayRingGlyph(canvas, s)
            XingruiPreset.OemIconPreset.XINGRUI_SILVER -> drawXingruiMinimalShieldGlyph(canvas, s)
        }
        return bitmap
    }

    /** Apple 官方 CarPlay 原生「汽车/原车」SF Symbol `car.fill` 1:1 极简纯白正视剪影。 */
    private fun drawAppleOfficialCarGlyph(canvas: Canvas, s: Float) {
        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        val darkCutout = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#1C1C1E")
        }
        // 车顶座舱梯形圆弧 + 宽体车身下半部
        val body = Path().apply {
            moveTo(s * 0.27f, s * 0.45f)
            lineTo(s * 0.33f, s * 0.30f)
            cubicTo(s * 0.345f, s * 0.265f, s * 0.38f, s * 0.25f, s * 0.42f, s * 0.25f)
            lineTo(s * 0.58f, s * 0.25f)
            cubicTo(s * 0.62f, s * 0.25f, s * 0.655f, s * 0.265f, s * 0.67f, s * 0.30f)
            lineTo(s * 0.73f, s * 0.45f)
            cubicTo(s * 0.78f, s * 0.46f, s * 0.81f, s * 0.50f, s * 0.81f, s * 0.56f)
            lineTo(s * 0.81f, s * 0.67f)
            cubicTo(s * 0.81f, s * 0.70f, s * 0.79f, s * 0.72f, s * 0.76f, s * 0.72f)
            lineTo(s * 0.24f, s * 0.72f)
            cubicTo(s * 0.21f, s * 0.72f, s * 0.19f, s * 0.70f, s * 0.19f, s * 0.67f)
            lineTo(s * 0.19f, s * 0.56f)
            cubicTo(s * 0.19f, s * 0.50f, s * 0.22f, s * 0.46f, s * 0.27f, s * 0.45f)
            close()
        }
        canvas.drawPath(body, whiteFill)
        // 左右车轮下探圆角柱
        val wheelR = s * 0.032f
        canvas.drawRoundRect(RectF(s * 0.23f, s * 0.69f, s * 0.34f, s * 0.79f), wheelR, wheelR, whiteFill)
        canvas.drawRoundRect(RectF(s * 0.66f, s * 0.69f, s * 0.77f, s * 0.79f), wheelR, wheelR, whiteFill)
        // 前挡风玻璃镂空
        val windshield = Path().apply {
            moveTo(s * 0.33f, s * 0.44f)
            lineTo(s * 0.375f, s * 0.32f)
            lineTo(s * 0.625f, s * 0.32f)
            lineTo(s * 0.67f, s * 0.44f)
            close()
        }
        canvas.drawPath(windshield, darkCutout)
        // 左右对称圆灯镂空（经典 Apple SF Symbol car.fill 标志性双圆灯）
        canvas.drawCircle(s * 0.305f, s * 0.575f, s * 0.048f, darkCutout)
        canvas.drawCircle(s * 0.695f, s * 0.575f, s * 0.048f, darkCutout)
    }

    /** Apple 官方 CarPlay 翡翠绿图标同款：纯白 C 字外环 + 圆角右向播放箭头。 */
    private fun drawAppleCarPlayRingGlyph(canvas: Canvas, s: Float) {
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = (s * 0.072f).coerceAtLeast(3f)
            strokeCap = Paint.Cap.ROUND
        }
        val oval = RectF(s * 0.24f, s * 0.25f, s * 0.76f, s * 0.77f)
        canvas.drawArc(oval, 42f, 276f, false, ringPaint)

        val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            strokeJoin = Paint.Join.ROUND
        }
        val tri = Path().apply {
            moveTo(s * 0.46f, s * 0.39f)
            lineTo(s * 0.67f, s * 0.51f)
            lineTo(s * 0.46f, s * 0.63f)
            close()
        }
        canvas.drawPath(tri, playPaint)
    }

    /** 苹果单色高对比规范的星瑞极简六格纯白盾徽。 */
    private fun drawXingruiMinimalShieldGlyph(canvas: Canvas, s: Float) {
        val shieldPath = Path().apply {
            moveTo(s * 0.24f, s * 0.23f)
            lineTo(s * 0.76f, s * 0.23f)
            lineTo(s * 0.76f, s * 0.48f)
            cubicTo(s * 0.76f, s * 0.66f, s * 0.64f, s * 0.76f, s * 0.50f, s * 0.82f)
            cubicTo(s * 0.36f, s * 0.76f, s * 0.24f, s * 0.66f, s * 0.24f, s * 0.48f)
            close()
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = (s * 0.046f).coerceAtLeast(2.2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val saveCount = canvas.save()
        canvas.clipPath(shieldPath)
        val inner = Paint(stroke).apply {
            strokeWidth = (s * 0.032f).coerceAtLeast(1.6f)
            alpha = 225
        }
        canvas.drawLine(s * 0.50f, s * 0.23f, s * 0.50f, s * 0.82f, inner)
        canvas.drawLine(s * 0.24f, s * 0.42f, s * 0.76f, s * 0.42f, inner)
        canvas.drawLine(s * 0.25f, s * 0.60f, s * 0.75f, s * 0.60f, inner)
        canvas.restoreToCount(saveCount)
        canvas.drawPath(shieldPath, stroke)
    }

    /** 获取并缓存 180x180 (@3x) OEM 图标 PNG 字节。 */
    fun defaultOemIconPngBytes(
        preset: XingruiPreset.OemIconPreset = XingruiPreset.OemIconPreset.APPLE_OFFICIAL,
    ): ByteArray = encodeCachedOemPng(OEM_ICON_SIZE_PX, preset)

    /** 同时返回 120x120 (@2x) 与 180x180 (@3x) 双尺寸 PNG，满足 CarPlay 多密度视网膜规范。 */
    fun defaultDualOemIconPngs(
        preset: XingruiPreset.OemIconPreset = XingruiPreset.OemIconPreset.APPLE_OFFICIAL,
    ): List<Pair<Int, ByteArray>> = listOf(
        OEM_ICON_SIZE_2X_PX to encodeCachedOemPng(OEM_ICON_SIZE_2X_PX, preset),
        OEM_ICON_SIZE_PX to encodeCachedOemPng(OEM_ICON_SIZE_PX, preset),
    )

    private fun encodeCachedOemPng(
        targetSize: Int,
        preset: XingruiPreset.OemIconPreset,
    ): ByteArray {
        val cacheKey = "${preset.name}:$targetSize"
        synchronized(oemCacheLock) {
            cachedOemPngByKey[cacheKey]?.let { return it }
            val bmp = createDefaultOemIconBitmap(targetSize, preset)
            return try {
                val out = ByteArrayOutputStream(8 * 1024)
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray().also { bytes ->
                    cachedOemPngByKey[cacheKey] = bytes
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun downscaleIfNeeded(src: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        if (src.width <= maxWidth && src.height <= maxHeight) return src
        val ratio = minOf(maxWidth.toFloat() / src.width, maxHeight.toFloat() / src.height)
        val targetW = (src.width * ratio).toInt().coerceAtLeast(1)
        val targetH = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)
        if (scaled !== src) {
            src.recycle()
        }
        return scaled
    }
}
