package com.shilapi.xcertplay.xingrui.dvr

import android.annotation.SuppressLint
import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.shilapi.xcertplay.xingrui.VehicleProbeExporter
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.File
import java.lang.reflect.Proxy
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 星瑞 E02 / IHU623G 行车记录仪录像目录全卷发现与硬件只读诊断器：
 * 1) 必须在后台低优 IO 线程调用，严禁在 UI 线程或状态锁内同步执行；
 * 2) 联合 StorageManager 存储卷、/proc/mounts 挂载分区、MediaStore.Video 视频索引与常见录像子目录，
 *    严格按「目录内实际可读 .mp4 / .ts 录像文件数 > 0」择优绑定根目录，根治被空 /sdcard/DCIM 截胡的缺陷；
 * 3) 当车机本地文件系统确实无录像文件（如未插记录仪存储卡或原厂为内后视镜独立私有摄像头模组）时，
 *    输出完整脱敏挂载卷与 Device.isDVRCameraConfigured 只读诊断依据。
 */
object DvrStorageResolver {
    private val VIDEO_EXTENSIONS = setOf("mp4", "ts")
    private val MEDIA_EXTENSIONS = setOf("mp4", "ts", "jpg")
    private val KNOWN_DVR_SUBDIRS = listOf(
        "DVR",
        "DCIM/DVR",
        "DCIM/Camera",
        "DCIM",
        "DriveRecorder",
        "CarDvr",
        "AvmDvr",
        "Record",
        "Video",
        "Movies/DVR",
        "Movies",
        "NOR",
        "EVENT",
        "LOCK",
        "XingruiDVR",
    )
    private val DVR_PATH_KEYWORDS = listOf(
        "dvr",
        "record",
        "avm",
        "carcam",
        "dashcam",
        "nor",
        "event",
        "lock",
        "dcim",
        "camera",
        "video",
    )
    private val SKIPPED_DIR_NAMES = setOf(
        "obb",
        "cache",
        "code_cache",
        "oat",
        "lost.dir",
        "system volume information",
        "alarms",
        "notifications",
        "ringtones",
        "podcasts",
        "music",
    )

    private const val PER_VOLUME_SCAN_NODES = 600
    private const val MEDIA_STORE_SCAN_NODES = 400
    private const val FALLBACK_SCAN_NODES = 200
    private const val MAX_SUBDIR_DEPTH = 3

    data class Resolution(
        val preferredRoot: File,
        val videoCount: Int,
        val totalMediaCount: Int,
        val lockedIncidentCount: Int,
        val summaryForUi: String,
        val emptyPageHint: String,
    )

    private data class CandidateScore(
        val dir: File,
        val videoCount: Int,
        val mediaCount: Int,
        val latestModifiedMs: Long,
        val keywordBonus: Int,
    )

    /** 后台线程执行：探测最佳可读记录仪媒体目录并统计锁存分段数。 */
    fun resolveAsyncSafe(context: Context): Resolution {
        val appCtx = context.applicationContext
        val fallbackDir = File(appCtx.filesDir, "xingrui_dvr").apply { mkdirs() }
        val volumeRoots = discoverReadableStorageRoots(appCtx)
        val mediaStoreDirs = queryMediaStoreVideoParentDirs(appCtx)
        val dvrHwFlag = probeDeviceDvrConfiguredQuietly(appCtx)
        return resolveFromRoots(
            volumeRoots = volumeRoots,
            mediaStoreDirs = mediaStoreDirs,
            fallbackDir = fallbackDir,
            dvrHwFlag = dvrHwFlag,
        )
    }

    internal fun resolveFromRoots(
        volumeRoots: List<File>,
        mediaStoreDirs: List<File>,
        fallbackDir: File,
        dvrHwFlag: Boolean? = null,
    ): Resolution {
        var best: CandidateScore? = null

        fun considerCandidate(dir: File, budget: Int, maxDepth: Int = MAX_SUBDIR_DEPTH): Int {
            if (budget <= 0) return 0
            val (score, used) = scoreDirectory(dir, budget, maxDepth = maxDepth)
            if (score.mediaCount > 0) {
                val currentBest = best
                if (currentBest == null || isBetterCandidate(score, currentBest)) {
                    best = score
                }
            }
            return used
        }

        // 1) 系统 MediaStore 视频索引独立预算
        var mediaBudget = MEDIA_STORE_SCAN_NODES
        for (dir in mediaStoreDirs) {
            if (mediaBudget <= 0) break
            mediaBudget -= considerCandidate(dir, mediaBudget)
        }

        // 2) 外置 USB/TF 卷严格排在内置存储之前，且每个卷享有独立 PER_VOLUME_SCAN_NODES 预算（防内置离线地图耗尽外置卷预算）
        val (externalRoots, internalRoots) = volumeRoots.partition { !isInternalStoragePath(it.path) }
        for (root in externalRoots + internalRoots) {
            val isExternal = !isInternalStoragePath(root.path)
            val perVolCandidates = linkedSetOf<File>()
            for (sub in KNOWN_DVR_SUBDIRS) {
                val target = File(root, sub)
                if (target.exists() && target.isDirectory && target.canRead()) {
                    perVolCandidates.add(target)
                }
            }
            // 补充卷根下浅层非隐藏目录（兼容如 /storage/1A2B-3C4D/GeelyCam 等厂商命名）
            collectShallowSubdirs(root, perVolCandidates, maxExtra = 24)

            var volBudget = PER_VOLUME_SCAN_NODES
            // 外置 U 盘 / 存储卡额外直接检查卷根目录直存的 .mp4 / .ts 录像（depth=0 不重复递归子目录）
            if (isExternal && root.exists() && root.isDirectory && root.canRead()) {
                volBudget -= considerCandidate(root, volBudget, maxDepth = 0)
            }
            for (dir in perVolCandidates) {
                if (volBudget <= 0) break
                volBudget -= considerCandidate(dir, volBudget)
            }
        }

        // 3) 应用兜底目录独立预算
        if (fallbackDir.exists() && fallbackDir.canRead()) {
            considerCandidate(fallbackDir, FALLBACK_SCAN_NODES)
        }

        val chosenDir = best?.dir ?: fallbackDir
        val lockedCount = runCatching {
            val lockDir = File(chosenDir, AutoIncidentLocker.LOCKED_DIR_NAME)
            lockDir.listFiles()?.count { !it.name.startsWith(".") && (it.isFile || it.isDirectory) } ?: 0
        }.getOrDefault(0)

        return if (best != null && (best.videoCount > 0 || best.mediaCount > 0)) {
            val volTag = describeStorageLocationTag(best!!.dir, volumeRoots)
            Resolution(
                preferredRoot = chosenDir,
                videoCount = best!!.videoCount,
                totalMediaCount = best!!.mediaCount,
                lockedIncidentCount = lockedCount,
                summaryForUi = "已就绪（$volTag · ${best!!.videoCount} 段视频 / 共 ${best!!.totalMediaCountOrMedia()} 项）",
                emptyPageHint = "",
            )
        } else {
            val extCount = externalRoots.size
            val hwDesc = when (dvrHwFlag) {
                true -> "车机报告已配原厂 DVR 模组，但录像未挂载在 Android 本地存储卷"
                false -> "车机报告 isDVRCameraConfigured=false"
                null -> "已扫描内置存储与 $extCount 个外置卷"
            }
            val hint = "已排查内置存储、$extCount 个外置 USB/存储卡卷及系统视频库，均未发现 .mp4/.ts 录像（$hwDesc）。若使用外置记录仪卡，请确认存储卡已插入车机可读 USB/卡槽。"
            Resolution(
                preferredRoot = fallbackDir,
                videoCount = 0,
                totalMediaCount = 0,
                lockedIncidentCount = lockedCount,
                summaryForUi = "本地与 $extCount 个外置卷暂无 .mp4/.ts 录像",
                emptyPageHint = hint,
            )
        }
    }

    private fun CandidateScore.totalMediaCountOrMedia(): Int = mediaCount

    private fun isInternalStoragePath(path: String): Boolean {
        val lower = path.lowercase(Locale.US)
        return lower.contains("/emulated/") || lower == "/sdcard" || lower.startsWith("/sdcard/") || lower.contains("/data/user")
    }

    private fun isBetterCandidate(a: CandidateScore, b: CandidateScore): Boolean {
        if ((a.videoCount > 0) != (b.videoCount > 0)) return a.videoCount > 0
        if (a.keywordBonus != b.keywordBonus) return a.keywordBonus > b.keywordBonus
        if (a.videoCount != b.videoCount) return a.videoCount > b.videoCount
        if (a.latestModifiedMs != b.latestModifiedMs) return a.latestModifiedMs > b.latestModifiedMs
        return a.mediaCount > b.mediaCount
    }

    private fun scoreDirectory(
        root: File,
        nodeBudget: Int,
        maxDepth: Int = MAX_SUBDIR_DEPTH,
    ): Pair<CandidateScore, Int> {
        val canonical = runCatching { root.canonicalFile }.getOrNull()
            ?: return CandidateScore(root, 0, 0, 0L, 0) to 1
        if (!canonical.exists() || !canonical.isDirectory || !canonical.canRead()) {
            return CandidateScore(root, 0, 0, 0L, 0) to 1
        }
        val lowerPath = canonical.path.lowercase(Locale.US)
        val keywordBonus = when {
            listOf("dvr", "driverecorder", "cardvr", "avmdvr").any { it in lowerPath } -> 3
            !isInternalStoragePath(lowerPath) -> 2
            DVR_PATH_KEYWORDS.any { it in lowerPath } -> 1
            else -> 0
        }

        var videos = 0
        var medias = 0
        var latestMs = 0L
        var visited = 0
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(canonical to 0)

        while (queue.isNotEmpty() && visited < nodeBudget && medias < 200) {
            val (dir, depth) = queue.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                if (visited >= nodeBudget || medias >= 200) break
                visited++
                val name = child.name
                if (name.startsWith(".")) continue
                if (child.isDirectory) {
                    if (depth < maxDepth && name.lowercase(Locale.US) !in SKIPPED_DIR_NAMES) {
                        queue.add(child to (depth + 1))
                    }
                } else if (child.isFile && child.length() >= 1_024L) {
                    val ext = child.extension.lowercase(Locale.US)
                    if (ext in MEDIA_EXTENSIONS) {
                        medias++
                        if (ext in VIDEO_EXTENSIONS) videos++
                        val mod = child.lastModified()
                        if (mod > latestMs) latestMs = mod
                    }
                }
            }
        }
        return CandidateScore(canonical, videos, medias, latestMs, keywordBonus) to visited.coerceAtLeast(1)
    }

    private fun collectShallowSubdirs(volumeRoot: File, out: MutableSet<File>, maxExtra: Int) {
        var added = 0
        val topChildren = runCatching { volumeRoot.listFiles() }.getOrNull() ?: return
        for (child in topChildren) {
            if (added >= maxExtra) break
            val lower = child.name.lowercase(Locale.US)
            if (child.name.startsWith(".") || !child.isDirectory || !child.canRead() || lower in SKIPPED_DIR_NAMES) {
                continue
            }
            if (lower == "android") {
                // 检查 /sdcard/Android/data/<dvr-pkg>/files（部分车机记录仪存各自 externalFilesDir）
                val dataDir = File(child, "data")
                val pkgDirs = runCatching { dataDir.listFiles() }.getOrNull().orEmpty()
                for (pkgDir in pkgDirs) {
                    val pkgLower = pkgDir.name.lowercase(Locale.US)
                    if (listOf("dvr", "record", "avm", "camera").any { it in pkgLower } && pkgDir.canRead()) {
                        out.add(pkgDir)
                        added++
                    }
                }
                continue
            }
            out.add(child)
            added++
        }
    }

    private fun describeStorageLocationTag(dir: File, roots: List<File>): String {
        val canonDirPath = runCatching { dir.canonicalPath }.getOrDefault(dir.path)
        if (isInternalStoragePath(canonDirPath)) {
            return "内置存储/${dir.name}"
        }
        val matchedRoot = roots.firstOrNull { root ->
            val rootPath = runCatching { root.canonicalPath }.getOrDefault(root.path)
            !isInternalStoragePath(rootPath) && (canonDirPath == rootPath || canonDirPath.startsWith("$rootPath/"))
        }
        return if (matchedRoot != null) {
            val rootPath = runCatching { matchedRoot.canonicalPath }.getOrDefault(matchedRoot.path)
            if (canonDirPath == rootPath) {
                "外置卷 ${matchedRoot.name}"
            } else {
                "外置卷 ${matchedRoot.name}/${dir.name}"
            }
        } else {
            dir.name
        }
    }

    @Suppress("DEPRECATION")
    fun discoverReadableStorageRoots(context: Context): List<File> {
        val roots = linkedSetOf<File>()
        runCatching { Environment.getExternalStorageDirectory() }.getOrNull()?.let { roots.add(it) }
        roots.add(File("/storage/emulated/0"))
        roots.addAll(VehicleProbeExporter.detectReadableUsbDirs(context))

        // 1) StorageManager.getStorageVolumes() 反射提取全部挂载卷路径
        runCatching {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { vol ->
                val dirFromMethod = runCatching {
                    vol.javaClass.getMethod("getDirectory").invoke(vol) as? File
                }.getOrNull() ?: runCatching {
                    (vol.javaClass.getMethod("getPath").invoke(vol) as? String)?.let(::File)
                }.getOrNull()
                if (dirFromMethod != null) roots.add(dirFromMethod)
            }
        }

        // 2) 解析 /proc/mounts 补充挂载在 /storage 或 /mnt 下的 vfat/exfat/sdcardfs/fuse 分区
        readProcMountStorageDirs().forEach { roots.add(it) }

        val seenCanonical = HashSet<String>()
        val valid = mutableListOf<File>()
        for (dir in roots) {
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (seenCanonical.add(canon)) {
                valid.add(dir)
            }
        }
        return valid
    }

    internal fun readProcMountStorageDirs(): List<File> = runCatching {
        val mounts = File("/proc/mounts")
        if (!mounts.isFile || !mounts.canRead()) return@runCatching emptyList()
        val result = mutableListOf<File>()
        mounts.useLines { lines ->
            lines.forEach { line ->
                val parts = line.split(' ')
                if (parts.size >= 3) {
                    val mountPoint = parts[1]
                    val fsType = parts[2].lowercase(Locale.US)
                    if ((mountPoint.startsWith("/storage/") || mountPoint.startsWith("/mnt/")) &&
                        fsType in setOf("vfat", "exfat", "sdcardfs", "fuse", "texfat", "ntfs", "ext4") &&
                        !mountPoint.contains("/runtime/") &&
                        !mountPoint.endsWith("/self") &&
                        !mountPoint.endsWith("/emulated")
                    ) {
                        result.add(File(mountPoint))
                    }
                }
            }
        }
        result
    }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    private fun queryMediaStoreVideoParentDirs(context: Context): List<File> = runCatching {
        val dirs = linkedSetOf<File>()
        val projection = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        )?.use { cursor ->
            val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
            var rows = 0
            while (cursor.moveToNext() && rows < 30) {
                rows++
                if (dataIdx < 0) continue
                val rawPath = cursor.getString(dataIdx)?.trim().orEmpty()
                if (rawPath.isEmpty()) continue
                val f = File(rawPath)
                if (f.isFile && f.canRead() && f.extension.lowercase(Locale.US) in VIDEO_EXTENSIONS) {
                    f.parentFile?.takeIf { it.isDirectory && it.canRead() }?.let { dirs.add(it) }
                }
            }
        }
        dirs.toList()
    }.getOrDefault(emptyList())

    /** 连接亿咖通 Device 实例后只读查询 isDVRCameraConfigured 硬件配置位。 */
    internal fun probeDeviceDvrConfiguredQuietly(context: Context): Boolean? = runCatching {
        val cls = Class.forName("com.ecarx.xui.adaptapi.device.Device")
        val dev = cls.getMethod("create", Context::class.java).invoke(null, context.applicationContext)
            ?: return@runCatching null
        val latch = CountDownLatch(1)
        runCatching {
            val watcherCls = Class.forName("com.ecarx.xui.adaptapi.binder.IConnectable\$IConnectWatcher")
            val proxy = Proxy.newProxyInstance(watcherCls.classLoader, arrayOf(watcherCls)) { inst, m, args ->
                when (m.name) {
                    "equals" -> inst === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(inst)
                    "toString" -> "XingruiDeviceDvrProbeWatcher"
                    "onConnected" -> {
                        latch.countDown()
                        Unit
                    }
                    else -> Unit
                }
            }
            dev.javaClass.getMethod("registerConnectWatcher", watcherCls).invoke(dev, proxy)
        }
        runCatching { dev.javaClass.getMethod("connect").invoke(dev) }
        runCatching { latch.await(600L, TimeUnit.MILLISECONDS) }
        val configured = runCatching {
            dev.javaClass.getMethod("isDVRCameraConfigured").invoke(dev) as? Boolean
        }.getOrNull()
        runCatching { dev.javaClass.getMethod("disconnect").invoke(dev) }
        configured
    }.getOrNull()

    /** 供 VehicleProbeExporter 导出完整 DVR 存储卷、MediaStore、AdaptAPI IDvr 与相关系统包诊断报告。 */
    @Suppress("DEPRECATION")
    @SuppressLint("QueryPermissionsNeeded")
    fun buildFullDiagnosticReport(context: Context): String = buildString {
        val appCtx = context.applicationContext
        val roots = discoverReadableStorageRoots(appCtx)
        appendLine("可读存储卷根总数: ${roots.size}")
        roots.forEach { r ->
            val topSample = runCatching {
                r.listFiles()?.filter { !it.name.startsWith(".") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(6)
                    ?.joinToString(", ") { it.name }
            }.getOrNull().orEmpty()
            appendLine("- [ROOT] ${r.absolutePath} read=${r.canRead()} write=${r.canWrite()} top=[$topSample]")
        }

        // MediaStore.Video 采样
        val mediaVideos = queryMediaStoreVideoParentDirs(appCtx)
        appendLine("MediaStore.Video 可读视频目录数: ${mediaVideos.size}")
        mediaVideos.take(8).forEach { d ->
            appendLine("- [MEDIASTORE_DIR] ${LogSanitizer.sanitize(d.absolutePath)}")
        }

        // /proc/mounts 关键存储行
        val mountDirs = readProcMountStorageDirs()
        appendLine("/proc/mounts 存储挂载点数: ${mountDirs.size} (${mountDirs.joinToString(", ") { it.absolutePath }})")

        // Device.isDVRCameraConfigured 与 AdaptAPI DVR 类探测
        val dvrConfigured = probeDeviceDvrConfiguredQuietly(appCtx)
        appendLine("AdaptAPI Device.isDVRCameraConfigured: $dvrConfigured")
        val dvrClasses = listOf(
            "com.ecarx.xui.adaptapi.dvr.forp.IDvrManager",
            "com.ecarx.xui.adaptapi.dvr.forp.Dvr",
            "com.ecarx.xui.adaptapi.dvr.IDvr",
            "com.ecarx.xui.adaptapi.dvr.Dvr",
        )
        dvrClasses.forEach { cn ->
            val cls = runCatching { Class.forName(cn) }.getOrNull()
            if (cls != null) {
                val methods = cls.methods.map { it.name }.distinct().sorted().take(20).joinToString(", ")
                appendLine("- [LOADED]  $cn methods=[$methods]")
            } else {
                appendLine("- [MISSING] $cn")
            }
        }

        // 已安装的记录仪 / 环视 / 相机相关系统包清单
        val pm = appCtx.packageManager
        val pkgs = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
        val hitPkgs = pkgs.filter { pi ->
            val p = pi.packageName.lowercase(Locale.US)
            val label = runCatching { pi.applicationInfo?.let { pm.getApplicationLabel(it).toString() }.orEmpty() }
                .getOrDefault("")
                .lowercase(Locale.US)
            listOf("dvr", "record", "avm", "camera", "evsapp", "carlinx").any { it in p || it in label }
        }
        appendLine("车机已安装 DVR/AVM/Camera 相关包数: ${hitPkgs.size}")
        hitPkgs.take(20).forEach { pi ->
            val label = runCatching { pi.applicationInfo?.let { pm.getApplicationLabel(it).toString() }.orEmpty() }
                .getOrDefault("")
            val hasLauncher = pm.getLaunchIntentForPackage(pi.packageName) != null
            appendLine("- [PKG] ${pi.packageName} label=\"$label\" hasLauncher=$hasLauncher")
        }

        val resolved = resolveAsyncSafe(appCtx)
        appendLine("DvrStorageResolver 最终决议: root=${resolved.preferredRoot.absolutePath} videos=${resolved.videoCount} medias=${resolved.totalMediaCount} summary=${resolved.summaryForUi}")
    }.trimEnd()
}
