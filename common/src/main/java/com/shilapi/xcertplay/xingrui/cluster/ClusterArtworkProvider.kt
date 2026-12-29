package com.shilapi.xcertplay.xingrui.cluster

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * 面向 25 款吉利星瑞 10.2" 液晶仪表媒体卡片的零侵入只读单封面 ContentProvider：
 *
 * 根因背景：
 * 此前使用 `exported="false"` 的通用 `FileProvider` 并仅向 4 个猜测包名手动 `grantUriPermission`，
 * 导致星瑞 Flyme Auto 实际拉取封面的仪表渲染服务因无 URI 读权限回退显示默认蓝色音符占位图。
 *
 * 安全设计（严格遵循本地工具安全五标尺）：
 * 1) 零任意文件读取 / 零路径穿越：`openFile` 完全忽略外部传入 URI 的路径参数，仅指向唯一固定的单封面槽位文件；
 * 2) 严格只读与图像魔数白名单：仅允许 `"r"` 只读打开，写入前强制校验 JPEG (`FF D8 FF`) / PNG (`89 50 4E 47`) / WebP 魔数；
 * 3) 车机 eMMC 闪存防磨损：内存缓存上一张封面字节摘要，同一首歌进度刷新绝不重复写盘。
 */
class ClusterArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = activeMimeType

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("ClusterArtworkProvider is strictly read-only")
        }
        val rawPath = uri.path.orEmpty()
        val encodedPath = uri.encodedPath.orEmpty()
        if (rawPath.contains("..") ||
            encodedPath.contains("..", ignoreCase = true) ||
            encodedPath.contains("%2e", ignoreCase = true)
        ) {
            throw SecurityException("Invalid artwork path")
        }
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val currentName = activeFileName
        if (!artworkActive || currentName == null) {
            throw FileNotFoundException("No active CarPlay artwork")
        }
        val requestedName = rawPath.trimStart('/')
        if (requestedName.isEmpty() ||
            requestedName.contains('/') ||
            (requestedName != currentName && requestedName != "cover")
        ) {
            throw FileNotFoundException("Artwork not found for URI path")
        }
        val file = resolveSlotFile(ctx)
        if (!file.isFile || !file.canRead() || file.length() <= 0L) {
            throw FileNotFoundException("Artwork slot empty")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        private const val ARTWORK_SUBDIR = "cluster_artwork"
        private const val SLOT_FILE_NAME = "active_cluster_cover.img"
        private const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024

        private val writeLock = Any()
        @Volatile private var artworkActive: Boolean = false
        @Volatile private var activeFileName: String? = null
        @Volatile private var activeMimeType: String = "image/jpeg"
        @Volatile private var lastPublishedBytes: ByteArray? = null
        @Volatile private var lastPublishedUriString: String? = null
        @Volatile private var lastPublishedUri: Uri? = null

        fun authorityFor(packageName: String): String = "$packageName.clusterartwork"

        private fun resolveSlotFile(context: Context): File =
            File(File(context.applicationContext.cacheDir, ARTWORK_SUBDIR), SLOT_FILE_NAME)

        /** 校验图片头魔数（仅放行 JPEG / PNG / WebP 纯图像，拒绝任何非图像脚本载荷）。 */
        internal fun detectSafeImageMime(bytes: ByteArray): String? {
            if (bytes.size < 12 || bytes.size > MAX_ARTWORK_BYTES) return null
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
                return "image/jpeg"
            }
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) {
                return "image/png"
            }
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
                (bytes[8].toInt() and 0xFF) == 0x57 &&
                (bytes[9].toInt() and 0xFF) == 0x45 &&
                (bytes[10].toInt() and 0xFF) == 0x42 &&
                (bytes[11].toInt() and 0xFF) == 0x50
            ) {
                return "image/webp"
            }
            return null
        }

        /**
         * 原子发布单张专辑封面并返回公开只读 `content://<pkg>.clusterartwork/cover_<sha1>.<ext>` URI；
         * 内容未变时直接命中内存复用，0 磁盘 I/O。
         */
        fun publishArtwork(context: Context, transferId: Int, imageBytes: ByteArray): Uri? {
            val mime = detectSafeImageMime(imageBytes) ?: return null
            val appCtx = context.applicationContext
            synchronized(writeLock) {
                val prevBytes = lastPublishedBytes
                val prevUri = lastPublishedUri
                if (artworkActive && prevBytes != null && prevUri != null && prevBytes.contentEquals(imageBytes)) {
                    return prevUri
                }
                val uriStr = publishArtworkUriStringLocked(
                    cacheDir = appCtx.cacheDir,
                    packageName = appCtx.packageName,
                    mime = mime,
                    imageBytes = imageBytes,
                ) ?: return null
                return runCatching {
                    Uri.parse(uriStr).also {
                        lastPublishedUri = it
                    }
                }.getOrNull()
            }
        }

        internal fun publishArtworkUriString(
            cacheDir: File,
            packageName: String,
            imageBytes: ByteArray,
        ): String? {
            val mime = detectSafeImageMime(imageBytes) ?: return null
            synchronized(writeLock) {
                return publishArtworkUriStringLocked(
                    cacheDir = cacheDir,
                    packageName = packageName,
                    mime = mime,
                    imageBytes = imageBytes,
                )
            }
        }

        private fun publishArtworkUriStringLocked(
            cacheDir: File,
            packageName: String,
            mime: String,
            imageBytes: ByteArray,
        ): String? {
            val prevBytes = lastPublishedBytes
            val prevUriStr = lastPublishedUriString
            if (artworkActive && prevBytes != null && prevUriStr != null && prevBytes.contentEquals(imageBytes)) {
                return prevUriStr
            }
            return runCatching {
                val dir = File(cacheDir, ARTWORK_SUBDIR).apply { mkdirs() }
                val slotFile = File(dir, SLOT_FILE_NAME)
                val tmpFile = File(dir, "$SLOT_FILE_NAME.tmp")
                tmpFile.writeBytes(imageBytes)
                if (slotFile.exists()) {
                    slotFile.delete()
                }
                check(tmpFile.renameTo(slotFile))
                val digest = MessageDigest.getInstance("SHA-1").digest(imageBytes)
                val sha1Prefix = digest.take(8).joinToString("") { "%02x".format(it) }
                val ext = when (mime) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    else -> "jpg"
                }
                val fileName = "cover_${sha1Prefix}.$ext"
                val uriStr = "content://${authorityFor(packageName)}/$fileName"
                activeMimeType = mime
                activeFileName = fileName
                artworkActive = true
                lastPublishedBytes = imageBytes.copyOf()
                lastPublishedUriString = uriStr
                lastPublishedUri = null
                uriStr
            }.getOrNull()
        }

        /** 熄火 STRMODE 或断开连接时立即关闭封面可读标记（0 磁盘写）。 */
        fun clearActiveState() {
            synchronized(writeLock) {
                artworkActive = false
                activeFileName = null
                lastPublishedBytes = null
                lastPublishedUriString = null
                lastPublishedUri = null
            }
        }
    }
}
