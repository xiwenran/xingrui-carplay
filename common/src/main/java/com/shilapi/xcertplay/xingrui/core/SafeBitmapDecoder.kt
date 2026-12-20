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
    const val OEM_ICON_SIZE_PX = 180

    private val oemCacheLock = Any()
    @Volatile private var cachedDefaultOemIconPng: ByteArray? = null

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

    /** 轻量绘制 180x180 星瑞 CarPlay OEM 图标（供预览或转 PNG 缓存使用，零大图磁盘解码）。 */
    fun createDefaultOemIconBitmap(sizePx: Int = OEM_ICON_SIZE_PX): Bitmap {
        val size = sizePx.coerceIn(64, 512)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = size.toFloat()

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                s,
                s,
                intArrayOf(
                    Color.parseColor("#5AC8FA"),
                    Color.parseColor("#0A84FF"),
                    Color.parseColor("#024F97"),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val radius = s * 0.22f
        canvas.drawRoundRect(RectF(0f, 0f, s, s), radius, radius, bgPaint)

        // 顶部柔和液态高光弧
        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                s * 0.55f,
                Color.argb(90, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(RectF(s * 0.04f, s * 0.04f, s * 0.96f, s * 0.52f), radius * 0.85f, radius * 0.85f, glossPaint)

        // 居中极简播放/互联三角标志（Apple 风格几何比例）
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = s * 0.06f
            color = Color.argb(235, 255, 255, 255)
        }
        canvas.drawCircle(s * 0.5f, s * 0.5f, s * 0.29f, ringPaint)

        val playPath = Path().apply {
            moveTo(s * 0.44f, s * 0.37f)
            lineTo(s * 0.64f, s * 0.50f)
            lineTo(s * 0.44f, s * 0.63f)
            close()
        }
        val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        canvas.drawPath(playPath, playPaint)
        return bitmap
    }

    /** 获取并缓存 180x180 轻量默认 OEM 图标 PNG 字节（供 AirPlay info plist 广播）。 */
    fun defaultOemIconPngBytes(): ByteArray {
        cachedDefaultOemIconPng?.let { return it }
        return synchronized(oemCacheLock) {
            cachedDefaultOemIconPng?.let { return it }
            val bmp = createDefaultOemIconBitmap(OEM_ICON_SIZE_PX)
            try {
                val out = ByteArrayOutputStream(8 * 1024)
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray().also { cachedDefaultOemIconPng = it }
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
