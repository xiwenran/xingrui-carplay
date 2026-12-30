package com.shilapi.xcertplay.xingrui.dvr

import android.content.Context
import android.text.format.DateUtils
import com.shilapi.xcertplay.xingrui.VehicleProbeExporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 零阻塞行车记录仪与车载 U 盘视频索引仓库：
 * - 彻底移除在列表加载阶段对最多 95 个 MP4 文件逐个执行 `MediaMetadataRetriever` 的重度磁盘随机读，
 *   避免与后台 `SharedBdstarEvsPipeline` 实时写 FAT32 U 盘争抢带宽导致切页卡顿；
 * - 仅使用轻量目录元数据（`listFiles` + `lastModified` + `length`）在 `< 5ms` 内构建列表，
 *   真实播放时长在当前选中视频 `MediaPlayer.onPrepared` 时零额外 I/O 写回进程级缓存 [durationCacheSec]；
 * - 同步收录 `ParkingSnapshots/` 下的挂 P 档四向防剐蹭留证照计数，供顶栏手机扫码快传一键查看。
 */
object DvrClipRepository {
    const val PARKING_SNAPSHOTS_DIR_NAME = "ParkingSnapshots"
    const val MAX_LOOP_CATALOG_ITEMS = 360
    const val MAX_LOCKED_CATALOG_ITEMS = 100
    const val MAX_USB_VIDEO_CATALOG_ITEMS = 60
    private const val MAX_USB_VIDEO_SCAN_DEPTH = 3
    private const val DEFAULT_DVR_SEGMENT_SEC = 60
    private val USB_VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "ts")
    private val SKIPPED_USB_VIDEO_DIRS = setOf(
        "xingruidvr",
        "xingruilockedevents",
        "parkingsnapshots",
        "android",
        "lost.dir",
        "system volume information",
        "mfi",
    )

    private fun collectUsbVideosRecursive(
        dir: File,
        depth: Int,
        maxDepth: Int,
        out: MutableList<File>,
        maxCollect: Int,
    ) {
        if (depth > maxDepth || out.size >= maxCollect) return
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (out.size >= maxCollect) break
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                if (name.lowercase(Locale.US) !in SKIPPED_USB_VIDEO_DIRS) {
                    collectUsbVideosRecursive(child, depth + 1, maxDepth, out, maxCollect)
                }
            } else if (child.isFile) {
                val ext = child.extension.lowercase(Locale.US)
                if (ext in USB_VIDEO_EXTENSIONS && !name.startsWith("dvr_", ignoreCase = true)) {
                    out += child
                }
            }
        }
    }

    private val durationCacheSec = ConcurrentHashMap<String, Int>()

    data class CatalogSnapshot(
        val clips: List<DvrMediaClipItem>,
        val parkingSnapshotCount: Int,
        val latestParkingSnapshotFile: File?,
    )

    private fun cacheKey(file: File): String =
        "${file.absolutePath}:${file.lastModified()}:${file.length()}"

    fun recordMeasuredDurationMs(file: File?, durationMs: Int) {
        if (file == null || durationMs <= 0) return
        val sec = ((durationMs + 500L) / 1000L).toInt().coerceAtLeast(1)
        durationCacheSec[cacheKey(file)] = sec
    }

    fun cachedDurationSecOrNull(file: File?): Int? {
        if (file == null) return null
        return durationCacheSec[cacheKey(file)]
    }

    internal fun clearCacheForTest() {
        durationCacheSec.clear()
    }

    fun scanCatalogFast(
        context: Context,
        isEmulatorDemo: Boolean,
    ): CatalogSnapshot {
        val resolution = runCatching { DvrStorageResolver.resolveAsyncSafe(context) }.getOrNull()
        val dvrRoot = SharedBdstarEvsPipeline.resolveWritableExternalUsbDvrDir(context)
            ?: resolution?.preferredRoot
        val usbRoots = VehicleProbeExporter.detectReadableUsbDirs(context)
        return scanDirectoriesFast(
            dvrRoot = dvrRoot,
            usbRoots = usbRoots,
            isEmulatorDemo = isEmulatorDemo,
        )
    }

    /** 纯 JVM 可测快速目录索引（0 MediaMetadataRetriever 调用）。 */
    fun scanDirectoriesFast(
        dvrRoot: File?,
        usbRoots: List<File>,
        isEmulatorDemo: Boolean,
    ): CatalogSnapshot {
        val result = mutableListOf<DvrMediaClipItem>()
        var parkingCount = 0
        var latestParkingFile: File? = null

        if (dvrRoot != null && dvrRoot.exists() && dvrRoot.canRead()) {
            // 1) 循环录像切片
            dvrRoot.listFiles()
                ?.filter {
                    it.isFile &&
                        !it.name.startsWith(".") &&
                        (it.name.endsWith(".mp4", true) || it.name.endsWith(".ts", true))
                }
                ?.sortedByDescending { it.lastModified() }
                ?.take(MAX_LOOP_CATALOG_ITEMS)
                ?.forEach { f ->
                    val lockedByName = f.name.contains("lock", true) || f.name.contains("event", true)
                    val cat = if (lockedByName) DvrMediaCategory.LOCKED_INCIDENT else DvrMediaCategory.LOOP_DVR
                    result += DvrMediaClipItem(
                        id = f.absolutePath,
                        file = f,
                        category = cat,
                        displayTitle = formatNaturalClipTitle(f, cat),
                        durationSec = cachedDurationSecOrNull(f) ?: DEFAULT_DVR_SEGMENT_SEC,
                        durationMeasured = cachedDurationSecOrNull(f) != null,
                        isLocked = lockedByName,
                        modifiedMs = f.lastModified(),
                        isQuadDvrClip = true,
                    )
                }

            // 2) 紧急锁定录像
            val lockedDir = File(dvrRoot, AutoIncidentLocker.LOCKED_DIR_NAME)
            if (lockedDir.exists() && lockedDir.canRead()) {
                lockedDir.listFiles()
                    ?.flatMap { node ->
                        if (node.isDirectory) node.listFiles()?.toList().orEmpty() else listOf(node)
                    }
                    ?.filter {
                        it.isFile &&
                            !it.name.startsWith(".") &&
                            (it.name.endsWith(".mp4", true) || it.name.endsWith(".ts", true))
                    }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(MAX_LOCKED_CATALOG_ITEMS)
                    ?.forEach { f ->
                        result += DvrMediaClipItem(
                            id = f.absolutePath,
                            file = f,
                            category = DvrMediaCategory.LOCKED_INCIDENT,
                            displayTitle = formatNaturalClipTitle(f, DvrMediaCategory.LOCKED_INCIDENT),
                            durationSec = cachedDurationSecOrNull(f) ?: DEFAULT_DVR_SEGMENT_SEC,
                            durationMeasured = cachedDurationSecOrNull(f) != null,
                            isLocked = true,
                            modifiedMs = f.lastModified(),
                            isQuadDvrClip = true,
                        )
                    }
            }

            // 3) 挂 P 档地库四向防剐蹭留证照（.jpg，由 DvrLanStreamServer 纯媒体白名单统一提供扫码快传）
            val parkingDir = File(dvrRoot, PARKING_SNAPSHOTS_DIR_NAME)
            if (parkingDir.exists() && parkingDir.canRead()) {
                val snaps = parkingDir.listFiles()
                    ?.filter { it.isFile && !it.name.startsWith(".") && it.name.endsWith(".jpg", true) }
                    ?.sortedByDescending { it.lastModified() }
                    .orEmpty()
                parkingCount = snaps.size
                latestParkingFile = snaps.firstOrNull()
            }
        }

        // 4) 外置 U 盘普通视频（浅层递归全盘扫描，兼容 .mp4/.mkv/.mov/.ts，自动跳过记录仪与系统目录）
        val seenIds = result.mapTo(HashSet()) { it.id }
        val usbVideos = mutableListOf<File>()
        for (usb in usbRoots) {
            collectUsbVideosRecursive(
                dir = usb,
                depth = 0,
                maxDepth = MAX_USB_VIDEO_SCAN_DEPTH,
                out = usbVideos,
                maxCollect = MAX_USB_VIDEO_CATALOG_ITEMS,
            )
        }
        usbVideos
            .sortedByDescending { it.lastModified() }
            .take(MAX_USB_VIDEO_CATALOG_ITEMS)
            .forEach { f ->
                if (seenIds.add(f.absolutePath)) {
                    val cached = cachedDurationSecOrNull(f)
                    result += DvrMediaClipItem(
                        id = f.absolutePath,
                        file = f,
                        category = DvrMediaCategory.USB_VIDEO,
                        displayTitle = formatNaturalClipTitle(f, DvrMediaCategory.USB_VIDEO),
                        durationSec = cached ?: 0,
                        durationMeasured = cached != null,
                        isLocked = false,
                        modifiedMs = f.lastModified(),
                        isQuadDvrClip = false,
                    )
                }
            }

        if (result.isEmpty() && isEmulatorDemo) {
            val now = System.currentTimeMillis()
            result += listOf(
                DvrMediaClipItem("demo-1", null, DvrMediaCategory.LOOP_DVR, "今天 18:42", 60, false, now, true, true),
                DvrMediaClipItem("demo-2", null, DvrMediaCategory.LOOP_DVR, "今天 18:41", 60, true, now - 60_000L, true, true),
                DvrMediaClipItem("demo-3", null, DvrMediaCategory.LOOP_DVR, "今天 18:40", 60, false, now - 120_000L, true, true),
                DvrMediaClipItem("demo-4", null, DvrMediaCategory.LOOP_DVR, "今天 18:39", 60, false, now - 180_000L, true, true),
                DvrMediaClipItem("demo-lock-1", null, DvrMediaCategory.LOCKED_INCIDENT, "今天 18:41", 60, true, now - 60_000L, true, true),
                DvrMediaClipItem("demo-usb-1", null, DvrMediaCategory.USB_VIDEO, "环海公路旅拍记录", 240, false, now - 900_000L, false, true),
            )
            parkingCount = 2
        }

        return CatalogSnapshot(
            clips = result,
            parkingSnapshotCount = parkingCount,
            latestParkingSnapshotFile = latestParkingFile,
        )
    }

    fun formatNaturalClipTitle(file: File, category: DvrMediaCategory): String {
        if (category == DvrMediaCategory.USB_VIDEO) {
            return file.nameWithoutExtension.take(22).ifBlank { "车载视频" }
        }
        val ts = parseTimestampFromDvrName(file.name) ?: file.lastModified()
        val cal = Calendar.getInstance().apply { timeInMillis = ts }
        val nowCal = Calendar.getInstance()
        val timePart = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts))
        val isTodaySafe = runCatching { DateUtils.isToday(ts) }.getOrElse {
            cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
                cal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        }
        return when {
            isTodaySafe -> "今天 $timePart"
            cal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
                cal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR) - 1 -> "昨天 $timePart"
            else -> SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA).format(Date(ts))
        }
    }

    fun parseTimestampFromDvrName(name: String): Long? {
        val regex = Regex("(\\d{8})_(\\d{6})")
        val m = regex.find(name) ?: return null
        return runCatching {
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("${m.groupValues[1]}_${m.groupValues[2]}")?.time
        }.getOrNull()
    }
}
