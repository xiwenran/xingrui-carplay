package com.shilapi.xcertplay.xingrui

import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.view.WindowManager
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 车机内「一键导出星瑞车机档案到 U 盘」纯只读采集器。
 * 零写入任何系统属性或车控接口，仅采集屏幕可用尺寸、系统属性、音频设备以及实车 VHAL 属性目录，
 * 优先写入已挂载 U 盘根目录，并在 /sdcard/Download 保留一份副本。
 */
object VehicleProbeExporter {
    data class ExportResult(
        val ok: Boolean,
        val usbPath: String? = null,
        val downloadPath: String? = null,
        val summary: String,
    )

    fun detectWritableUsbDir(context: Context): File? =
        detectExternalVolumeDirs(context, requireWritable = true).firstOrNull()

    fun detectReadableUsbDirs(context: Context): List<File> =
        detectExternalVolumeDirs(context, requireWritable = false)

    private fun detectExternalVolumeDirs(
        context: Context,
        requireWritable: Boolean,
    ): List<File> {
        val candidates = linkedSetOf<File>()
        val primaryPath = runCatching {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory().canonicalPath
        }.getOrNull()

        context.getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            val root = extractVolumeRoot(dir)
            if (root != null && runCatching { root.canonicalPath }.getOrNull() != primaryPath) {
                candidates.add(root)
            }
        }

        listOf("/storage", "/mnt/media_rw", "/mnt").forEach { base ->
            val baseDir = File(base)
            baseDir.listFiles()?.forEach { child ->
                val name = child.name.lowercase(Locale.US)
                if (child.isDirectory &&
                    name != "emulated" &&
                    name != "self" &&
                    name != "sdcard" &&
                    name != "runtime" &&
                    name != "user" &&
                    name != "asec" &&
                    name != "obb" &&
                    name != "secure" &&
                    name != "vendor" &&
                    name != "appfuse" &&
                    name != "expand"
                ) {
                    if (base != "/mnt" || name.contains("usb") || name.contains("udisk")) {
                        candidates.add(child)
                    }
                }
            }
        }

        return candidates.filter { dir ->
            dir.isDirectory && dir.canRead() && (!requireWritable || dir.canWrite())
        }
    }

    private fun extractVolumeRoot(appExternalDir: File): File? {
        var cur: File? = appExternalDir
        while (cur != null) {
            if (cur.name == "Android") {
                return cur.parentFile
            }
            cur = cur.parentFile
        }
        return null
    }

    /** 必须在后台线程调用：包含实车 CarPropertyService 只读枚举（最长等待 1.2s）。 */
    fun export(
        activity: Activity,
        extraVehicleDiagnosticsText: String?,
        currentWidthPx: Int,
        currentHeightPx: Int,
    ): ExportResult {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "xingrui_probe_$timestamp.txt"
        val vhalCatalogReport = probeVhalCatalogReadOnly(activity.applicationContext)
        val report = buildReport(
            activity = activity,
            vhalCatalogReport = vhalCatalogReport,
            extraVehicleDiagnosticsText = extraVehicleDiagnosticsText,
            currentWidthPx = currentWidthPx,
            currentHeightPx = currentHeightPx,
        )

        var usbWritten: File? = null
        var downloadWritten: File? = null
        val errors = mutableListOf<String>()

        val usbDir = detectWritableUsbDir(activity)
        if (usbDir != null) {
            runCatching {
                val target = File(usbDir, fileName)
                target.writeText(report, Charsets.UTF_8)
                usbWritten = target
            }.onFailure { errors.add("U盘写入失败: ${it.message}") }
        }

        runCatching {
            @Suppress("DEPRECATION")
            val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dlDir.exists()) dlDir.mkdirs()
            val target = File(dlDir, fileName)
            target.writeText(report, Charsets.UTF_8)
            downloadWritten = target
        }.onFailure { err ->
            runCatching {
                val fallbackDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: activity.filesDir
                if (!fallbackDir.exists()) fallbackDir.mkdirs()
                val target = File(fallbackDir, fileName)
                target.writeText(report, Charsets.UTF_8)
                downloadWritten = target
            }.onFailure { errors.add("本地保存失败: ${err.message}") }
        }

        val ok = usbWritten != null || downloadWritten != null
        val summary = when {
            usbWritten != null && downloadWritten != null ->
                "已导出到 U 盘（${usbWritten?.name}）并同步备份至 Download"
            usbWritten != null ->
                "已导出到 U 盘：${usbWritten?.absolutePath}"
            downloadWritten != null ->
                "未检测到可写 U 盘，已保存至 ${downloadWritten?.absolutePath}"
            else ->
                "导出失败：${errors.joinToString("；")}"
        }
        return ExportResult(
            ok = ok,
            usbPath = usbWritten?.absolutePath,
            downloadPath = downloadWritten?.absolutePath,
            summary = summary,
        )
    }

    /**
     * 独立直连 Android CarPropertyService 做一次性只读属性枚举，
     * 专门用于确认吉利星瑞实车暴露的空调 / 车身 / Vendor VHAL 属性清单。
     */
    private fun probeVhalCatalogReadOnly(appContext: Context): String = buildString {
        val backend = AndroidCarPropertyBackend(appContext)
        try {
            val started = backend.connect()
            if (!started) {
                appendLine("CarPropertyService 连接未启动: ${backend.availabilityReason ?: "unknown"}")
                return@buildString
            }
            val deadline = System.currentTimeMillis() + 1200L
            while (!backend.isConnected && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(100L) }
            }
            if (!backend.isConnected) {
                appendLine("等待 CarPropertyService 超时: ${backend.availabilityReason ?: "not connected"}")
                return@buildString
            }
            val catalog = backend.discoverProperties()
            if (catalog.error != null) {
                appendLine("枚举备注: ${catalog.error}")
            }
            appendLine("可见 VHAL 属性总数: ${catalog.properties.size}")
            if (catalog.properties.isEmpty()) return@buildString

            val interesting = catalog.properties.filter(::isInterestingVehicleProperty)
            appendLine()
            appendLine("--- 重点车控 / 空调 / 厂商扩展属性 (${interesting.size} 项) ---")
            interesting.forEach { prop -> appendLine(formatPropertyLine(prop)) }

            appendLine()
            appendLine("--- 全量可见 VHAL 属性目录 (最多列出 500 项) ---")
            catalog.properties.take(500).forEach { prop -> appendLine(formatPropertyLine(prop)) }
        } catch (err: Throwable) {
            appendLine("VHAL 枚举异常: ${err.javaClass.simpleName}: ${err.message}")
        } finally {
            runCatching { backend.close() }
        }
    }

    private fun isInterestingVehicleProperty(prop: PropertyDescriptor): Boolean {
        val isVendor = (prop.propertyId ushr 28) == 0x2
        if (isVendor) return true
        val joined = prop.names.joinToString(",").uppercase(Locale.US)
        return listOf(
            "HVAC", "TEMP", "FAN", "AC_", "AIR", "SEAT", "DEFROST",
            "NIGHT", "BRIGHT", "GEAR", "SPEED", "STEER", "DOOR", "WINDOW", "WHEEL",
        ).any { it in joined }
    }

    private fun formatPropertyLine(prop: PropertyDescriptor): String {
        val hex = String.format(Locale.US, "0x%08X", prop.propertyId)
        val names = prop.names.takeIf { it.isNotEmpty() }?.joinToString("|") ?: "VENDOR_OR_UNNAMED"
        val areas = prop.areas.joinToString(",") { String.format(Locale.US, "0x%X", it) }
        val access = when (prop.access) {
            1 -> "R"
            2 -> "W"
            3 -> "RW"
            else -> "A${prop.access}"
        }
        return "- $hex [$access] ${prop.type} areas=[$areas] $names"
    }

    private fun buildReport(
        activity: Activity,
        vhalCatalogReport: String,
        extraVehicleDiagnosticsText: String?,
        currentWidthPx: Int,
        currentHeightPx: Int,
    ): String = buildString {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        appendLine("========================================")
        appendLine("25款吉利星瑞昆仑版 · 实车只读诊断档案")
        appendLine("采集时间: $now")
        appendLine("========================================")
        appendLine()

        appendLine("[1. 设备与系统]")
        appendLine("Brand/Manufacturer: ${Build.BRAND} / ${Build.MANUFACTURER}")
        appendLine("Model/Device/Product: ${Build.MODEL} / ${Build.DEVICE} / ${Build.PRODUCT}")
        appendLine("Hardware/Board: ${Build.HARDWARE} / ${Build.BOARD}")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Fingerprint: ${Build.FINGERPRINT}")
        appendLine("App Package: ${activity.packageName}")
        appendLine()

        appendLine("[2. 屏幕与安全区尺寸]")
        val dm = activity.resources.displayMetrics
        val realSize = Point()
        val usableSize = Point()
        @Suppress("DEPRECATION")
        val display = (activity.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
        @Suppress("DEPRECATION")
        display?.getRealSize(realSize)
        @Suppress("DEPRECATION")
        display?.getSize(usableSize)
        appendLine("Physical Real Size: ${realSize.x} x ${realSize.y}")
        appendLine("Window Usable Size: ${usableSize.x} x ${usableSize.y}")
        appendLine("Activity Surface Size: $currentWidthPx x $currentHeightPx")
        appendLine("Estimated Bottom/Top System Bar Delta: width=${realSize.x - usableSize.x}, height=${realSize.y - usableSize.y}")
        appendLine("Density: ${dm.density} (dpi=${dm.densityDpi}, xdpi=${dm.xdpi}, ydpi=${dm.ydpi})")
        appendLine()

        appendLine("[3. 音频输入/输出设备]")
        val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            audioManager.getDevices(
                AudioManager.GET_DEVICES_INPUTS or AudioManager.GET_DEVICES_OUTPUTS,
            ).forEach { dev ->
                val dir = if (dev.isSink) "OUT" else "IN"
                val rates = dev.sampleRates.joinToString(",")
                appendLine("- [$dir] id=${dev.id} type=${audioDeviceTypeName(dev.type)} name=${dev.productName} rates=[$rates]")
            }
        } else {
            appendLine("(AudioManager 不可用)")
        }
        appendLine()

        appendLine("[4. 存储空间与外部挂载]")
        runCatching {
            val dataStat = StatFs(Environment.getDataDirectory().path)
            val freeMb = dataStat.availableBytes / (1024 * 1024)
            appendLine("/data 可用空间: $freeMb MB")
        }
        val usb = detectWritableUsbDir(activity)
        appendLine("检测到的可写 U 盘: ${usb?.absolutePath ?: "无"}")
        appendLine()

        appendLine("[5. Android Car / VHAL 实车只读属性枚举]")
        appendLine(vhalCatalogReport.trim())

        if (!extraVehicleDiagnosticsText.isNullOrBlank()) {
            appendLine()
            appendLine("[6. 上游车辆信号配置快照]")
            appendLine(extraVehicleDiagnosticsText.trim())
        }
    }

    private fun audioDeviceTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_BUS -> "CAR_AUDIO_BUS"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        else -> "TYPE_$type"
    }
}
