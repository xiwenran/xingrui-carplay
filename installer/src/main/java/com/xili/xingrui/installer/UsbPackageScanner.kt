package com.xili.xingrui.installer

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * 外置 U 盘与车机已装环境扫描器：
 * - 自动枚举外置 USB 挂载点（/storage/<usb>、/mnt/media_rw/<usb> 及 StorageManager 卷），自动跳过内置闪存；
 * - 精准识别最高版本星瑞 CarPlay 安装包、校验 mfi 无线凭证文件完整性，并检测是否存在可安全清理的旧测试包。
 */
object UsbPackageScanner {
    data class ScanSnapshot(
        val usbMounted: Boolean,
        val usbLabel: String,
        val bestApk: InstallerPolicy.ApkCandidate?,
        val mfiReadyOnUsb: Boolean,
        val installedCarPlayVersionName: String?,
        val installedCarPlayVersionCode: Long?,
        val removableLegacyPackages: List<LegacyAppEntry>,
    )

    data class LegacyAppEntry(
        val packageName: String,
        val label: String,
        val versionName: String,
    )

    fun scan(context: Context): ScanSnapshot {
        val pm = context.packageManager
        val roots = collectUsbRoots(context)
        val candidates = ArrayList<InstallerPolicy.ApkCandidate>()
        var mfiFound = false

        for (root in roots) {
            if (!mfiFound && hasValidMfiPair(File(root, "mfi"))) {
                mfiFound = true
            }
            collectApksInDirectory(pm, root, depth = 0, maxDepth = 2, out = candidates)
        }

        // 兜底检查内部 Download/mfi 是否已有之前导入的凭证
        if (!mfiFound) {
            val internalDownloadMfi = File(Environment.getExternalStorageDirectory(), "Download/mfi")
            if (hasValidMfiPair(internalDownloadMfi)) {
                mfiFound = true
            }
        }

        val bestApk = InstallerPolicy.pickBestCarPlayCandidate(candidates)
        val installedInfo = runCatching {
            pm.getPackageInfo(InstallerPolicy.TARGET_CARPLAY_PACKAGE, 0)
        }.getOrNull()

        val legacyList = ArrayList<LegacyAppEntry>()
        for (pkg in InstallerPolicy.ALLOWED_LEGACY_UNINSTALL_PACKAGES) {
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: continue
            val appInfo = info.applicationInfo ?: continue
            if (InstallerPolicy.canSafelyUninstallLegacyPackage(pkg, appInfo.flags)) {
                val appLabel = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkg)
                legacyList.add(
                    LegacyAppEntry(
                        packageName = pkg,
                        label = appLabel,
                        versionName = info.versionName ?: "",
                    ),
                )
            }
        }

        return ScanSnapshot(
            usbMounted = roots.isNotEmpty(),
            usbLabel = roots.firstOrNull()?.name ?: "未检测到 U 盘",
            bestApk = bestApk,
            mfiReadyOnUsb = mfiFound,
            installedCarPlayVersionName = installedInfo?.versionName,
            installedCarPlayVersionCode = installedInfo?.let(::readLongVersionCode),
            removableLegacyPackages = legacyList,
        )
    }

    private fun collectUsbRoots(context: Context): List<File> {
        val seenCanonical = HashSet<String>()
        val result = ArrayList<File>()
        val internalPath = runCatching {
            Environment.getExternalStorageDirectory().canonicalPath
        }.getOrNull()

        fun tryAdd(dir: File?) {
            if (dir == null || !dir.isDirectory || !dir.canRead()) return
            val name = dir.name
            if (name.equals("emulated", ignoreCase = true) ||
                name.equals("self", ignoreCase = true) ||
                name.startsWith(".")
            ) return
            val canon = runCatching { dir.canonicalPath }.getOrNull() ?: return
            if (canon == internalPath || canon.startsWith("/storage/emulated")) return
            if (seenCanonical.add(canon)) {
                result.add(dir)
            }
        }

        // 1) StorageManager 反射枚举可移动外置卷（Android 9 API 28 标准系统接口）
        runCatching {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            if (sm != null) {
                val getVolumes = sm.javaClass.getMethod("getVolumes")
                val volumes = getVolumes.invoke(sm) as? Iterable<*>
                volumes?.forEach { vol ->
                    if (vol == null) return@forEach
                    val pathObj = runCatching {
                        vol.javaClass.getMethod("getPath").invoke(vol) as? File
                    }.getOrNull()
                    tryAdd(pathObj)
                }
            }
        }

        // 2) 扫描 /storage/* 与 /mnt/media_rw/*
        listOf(File("/storage"), File("/mnt/media_rw")).forEach { parent ->
            if (parent.isDirectory && parent.canRead()) {
                parent.listFiles()?.forEach(::tryAdd)
            }
        }
        return result
    }

    private fun collectApksInDirectory(
        pm: PackageManager,
        dir: File,
        depth: Int,
        maxDepth: Int,
        out: MutableList<InstallerPolicy.ApkCandidate>,
    ) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            val name = child.name
            if (name.startsWith(".") || name.startsWith("._")) continue
            if (child.isFile && name.lowercase().contains(".apk")) {
                // 兼容网盘自动加 .apk.1 后缀或标准 .apk 文件
                val isApkLike = name.endsWith(".apk", ignoreCase = true) ||
                    Regex(".*\\.apk(\\.\\d+)+$", RegexOption.IGNORE_CASE).matches(name)
                if (!isApkLike || child.length() <= 1_000_000L) continue
                val pkgInfo = runCatching {
                    pm.getPackageArchiveInfo(child.absolutePath, 0)
                }.getOrNull() ?: continue
                if (pkgInfo.packageName != InstallerPolicy.TARGET_CARPLAY_PACKAGE) continue
                out.add(
                    InstallerPolicy.ApkCandidate(
                        fileName = name,
                        absolutePath = child.absolutePath,
                        packageName = pkgInfo.packageName,
                        versionCode = readLongVersionCode(pkgInfo),
                        versionName = pkgInfo.versionName ?: "未知版本",
                        lastModifiedMs = child.lastModified(),
                        sizeBytes = child.length(),
                        sha256Short = computeSha256Prefix(child),
                    ),
                )
            } else if (child.isDirectory && depth < maxDepth &&
                !name.equals("XingruiDVR", ignoreCase = true) &&
                !name.equals("XingruiLockedEvents", ignoreCase = true) &&
                !name.equals("Android", ignoreCase = true)
            ) {
                collectApksInDirectory(pm, child, depth + 1, maxDepth, out)
            }
        }
    }

    private fun hasValidMfiPair(mfiDir: File): Boolean {
        if (!mfiDir.isDirectory || !mfiDir.canRead()) return false
        val cert = File(mfiDir, "certificate.p7b")
        val key = File(mfiDir, "identity.pk8")
        return cert.isFile && cert.length() >= 64L && key.isFile && key.length() >= 64L
    }

    private fun readLongVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun computeSha256Prefix(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().take(6).joinToString("") { "%02x".format(it) }
    }.getOrDefault("------")
}
