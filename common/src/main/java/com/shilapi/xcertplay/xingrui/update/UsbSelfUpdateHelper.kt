package com.shilapi.xcertplay.xingrui.update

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
 * 车载外置 U 盘本地一键升级扫描器：
 * - 扫描已插外置 USB 存储中的最高版本星瑞 CarPlay 安装包并计算完整 SHA-256；
 * - 严格配合车机屏幕弹窗人工点一次确认后，交由 LanApkInstaller.installConfirmedApk 原地覆盖升级并自动重开新版。
 */
object UsbSelfUpdateHelper {
    data class UsbApkCandidate(
        val file: File,
        val fileName: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val sizeBytes: Long,
        val sha256: String,
    )

    fun scanBestUsbApk(context: Context): UsbApkCandidate? {
        val appContext = context.applicationContext
        val targetPkg = appContext.packageName
        val pm = appContext.packageManager
        val roots = collectUsbRoots(appContext)
        val matches = ArrayList<Triple<File, String, Long>>()

        for (root in roots) {
            scanDir(pm, targetPkg, root, depth = 0, maxDepth = 2, out = matches)
        }
        val best = matches.maxWithOrNull(
            compareBy<Triple<File, String, Long>> { it.third }
                .thenBy { it.first.lastModified() },
        ) ?: return null

        val file = best.first
        return UsbApkCandidate(
            file = file,
            fileName = file.name,
            packageName = targetPkg,
            versionName = best.second,
            versionCode = best.third,
            sizeBytes = file.length(),
            sha256 = sha256Hex(file),
        )
    }

    private fun collectUsbRoots(context: Context): List<File> {
        val seen = HashSet<String>()
        val list = ArrayList<File>()
        val internalCanon = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrNull()

        fun addIfUsb(dir: File?) {
            if (dir == null || !dir.isDirectory || !dir.canRead()) return
            val name = dir.name
            if (name.equals("emulated", true) || name.equals("self", true) || name.startsWith(".")) return
            val canon = runCatching { dir.canonicalPath }.getOrNull() ?: return
            if (canon == internalCanon || canon.startsWith("/storage/emulated")) return
            if (seen.add(canon)) list.add(dir)
        }

        runCatching {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            val vols = sm?.javaClass?.getMethod("getVolumes")?.invoke(sm) as? Iterable<*>
            vols?.forEach { v ->
                val p = runCatching { v?.javaClass?.getMethod("getPath")?.invoke(v) as? File }.getOrNull()
                addIfUsb(p)
            }
        }
        listOf(File("/storage"), File("/mnt/media_rw")).forEach { parent ->
            if (parent.isDirectory && parent.canRead()) parent.listFiles()?.forEach(::addIfUsb)
        }
        return list
    }

    private fun scanDir(
        pm: PackageManager,
        targetPkg: String,
        dir: File,
        depth: Int,
        maxDepth: Int,
        out: MutableList<Triple<File, String, Long>>,
    ) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            val name = f.name
            if (name.startsWith(".") || name.startsWith("._")) continue
            if (f.isFile && name.lowercase().contains(".apk") && f.length() > 1_000_000L) {
                val info = runCatching { pm.getPackageArchiveInfo(f.absolutePath, 0) }.getOrNull() ?: continue
                if (info.packageName == targetPkg) {
                    out.add(Triple(f, info.versionName ?: "未知", longVersionCode(info)))
                }
            } else if (f.isDirectory && depth < maxDepth &&
                !name.equals("XingruiDVR", true) &&
                !name.equals("XingruiLockedEvents", true) &&
                !name.equals("Android", true)
            ) {
                scanDir(pm, targetPkg, f, depth + 1, maxDepth, out)
            }
        }
    }

    private fun longVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                md.update(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
