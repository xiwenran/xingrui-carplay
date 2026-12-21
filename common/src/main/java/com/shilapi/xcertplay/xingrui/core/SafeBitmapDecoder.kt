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
    @Volatile private var cachedDefaultOemIconPng: ByteArray? = null
    @Volatile private var cachedOemIcon120Png: ByteArray? = null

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

    /** 轻量绘制 120x120 / 180x180 吉利星瑞六格宝石盾徽金属车标（供 CarPlay OEM 图标与预览使用，零大图磁盘解码）。 */
    fun createDefaultOemIconBitmap(sizePx: Int = OEM_ICON_SIZE_PX): Bitmap {
        val size = sizePx.coerceIn(64, 512)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = size.toFloat()

        // 深空星云板岩底座（与 WWDC26 iOS 27 深色玻璃 Dock 同色系融合）
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                s,
                s,
                intArrayOf(
                    Color.parseColor("#3E455C"),
                    Color.parseColor("#252A3B"),
                    Color.parseColor("#171A26"),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val radius = s * 0.225f
        canvas.drawRoundRect(RectF(0f, 0f, s, s), radius, radius, bgPaint)

        // 顶部柔和液态高光折射
        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                s * 0.48f,
                Color.argb(68, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(
            RectF(s * 0.04f, s * 0.04f, s * 0.96f, s * 0.48f),
            radius * 0.85f,
            radius * 0.85f,
            glossPaint,
        )

        // 吉利星瑞六格宝石盾徽金属外轮廓
        val shieldPath = Path().apply {
            moveTo(s * 0.22f, s * 0.22f)
            lineTo(s * 0.78f, s * 0.22f)
            lineTo(s * 0.78f, s * 0.48f)
            cubicTo(s * 0.78f, s * 0.67f, s * 0.65f, s * 0.77f, s * 0.50f, s * 0.83f)
            cubicTo(s * 0.35f, s * 0.77f, s * 0.22f, s * 0.67f, s * 0.22f, s * 0.48f)
            close()
        }

        val shieldFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                s * 0.22f,
                s * 0.22f,
                s * 0.78f,
                s * 0.83f,
                Color.argb(46, 255, 255, 255),
                Color.argb(14, 200, 215, 255),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(shieldPath, shieldFill)

        val metalStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.042f).coerceAtLeast(2.2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            shader = LinearGradient(
                0f,
                s * 0.20f,
                s,
                s * 0.84f,
                Color.parseColor("#FFFFFF"),
                Color.parseColor("#B8C3D9"),
                Shader.TileMode.CLAMP,
            )
        }

        // 裁剪盾内绘制六格对称宝石分割线
        val saveCount = canvas.save()
        canvas.clipPath(shieldPath)
        val innerLine = Paint(metalStroke).apply {
            strokeWidth = (s * 0.030f).coerceAtLeast(1.6f)
            alpha = 215
        }
        // 中央垂直脊线 + 上下两条横梁 -> 经典六格宝石盾
        canvas.drawLine(s * 0.50f, s * 0.22f, s * 0.50f, s * 0.83f, innerLine)
        canvas.drawLine(s * 0.22f, s * 0.41f, s * 0.78f, s * 0.41f, innerLine)
        canvas.drawLine(s * 0.23f, s * 0.60f, s * 0.77f, s * 0.60f, innerLine)
        canvas.restoreToCount(saveCount)

        canvas.drawPath(shieldPath, metalStroke)
        return bitmap
    }

    /** 获取并缓存 180x180 (@3x) 默认星瑞盾徽 OEM 图标 PNG 字节。 */
    fun defaultOemIconPngBytes(): ByteArray = encodeCachedOemPng(OEM_ICON_SIZE_PX)

    /** 同时返回 120x120 (@2x) 与 180x180 (@3x) 双尺寸星瑞盾徽 PNG，满足 CarPlay 多密度视网膜规范。 */
    fun defaultDualOemIconPngs(): List<Pair<Int, ByteArray>> = listOf(
        OEM_ICON_SIZE_2X_PX to encodeCachedOemPng(OEM_ICON_SIZE_2X_PX),
        OEM_ICON_SIZE_PX to encodeCachedOemPng(OEM_ICON_SIZE_PX),
    )

    private fun encodeCachedOemPng(targetSize: Int): ByteArray {
        val fast = if (targetSize == OEM_ICON_SIZE_2X_PX) cachedOemIcon120Png else cachedDefaultOemIconPng
        if (fast != null) return fast
        return synchronized(oemCacheLock) {
            val again = if (targetSize == OEM_ICON_SIZE_2X_PX) cachedOemIcon120Png else cachedDefaultOemIconPng
            if (again != null) return@synchronized again
            val bmp = createDefaultOemIconBitmap(targetSize)
            try {
                val out = ByteArrayOutputStream(8 * 1024)
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray().also { bytes ->
                    if (targetSize == OEM_ICON_SIZE_2X_PX) {
                        cachedOemIcon120Png = bytes
                    } else {
                        cachedDefaultOemIconPng = bytes
                    }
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
