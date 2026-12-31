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
import com.shilapi.xcertplay.vehicle.profile.PropertyCatalog
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.probe.DriveModeCaptureSession
import com.shilapi.xcertplay.xingrui.probe.E02HardwareProbe
import com.shilapi.xcertplay.xingrui.probe.KeyEventProbeRecorder
import com.shilapi.xcertplay.xingrui.probe.SignalBurstRecorder
import com.shilapi.xcertplay.xingrui.vhal.SignalRegistry
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v0.2 无截断全量实值硬件探针（100% 纯只读零写入）：
 * 1) 彻底解除 AndroidCarPropertyBackend take(1000) 与本文件 take(500) 双截断，全量输出全部属性与实值；
 * 2) 双通道对账：VHAL (CarPropertyManager) × E02 AdaptAPI (ISensor / ICarFunction) 并列实值采样；
 * 3) 覆盖驾驶模式枚举跳变捕获、座椅/后视镜坐标采样、本车出厂鱼眼标定路径、10.2" 副屏 Display、
 *    亿咖通系统库可达性、DCIM/DVR 权限与方向盘 KeyEvent 键码；
 * 4) 统一经同目录 .tmp + fsync + 原子 renameTo 落盘，保护车机 eMMC 闪存。
 */
object VehicleProbeExporter {
    private const val LIVE_VALUE_READ_BUDGET_MS = 12_000L

    data class ExportResult(
        val ok: Boolean,
        val usbPath: String? = null,
        val downloadPath: String? = null,
        val summary: String,
    )

    val driveModeCaptureSession = DriveModeCaptureSession()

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

    /** 后台线程调用：按车主点击的当前所处档位名（顺序完全自由）执行一次 VHAL + AdaptAPI 只读快照捕获并纳入 Diff。 */
    fun captureDriveModeSnapshot(context: Context, label: String): Result<String> = runCatching {
        val appCtx = context.applicationContext
        val adaptExtras = runCatching {
            E02HardwareProbe.sampleAdaptDriveModeSnapshotReadOnly(appCtx)
        }.getOrDefault(emptyMap())
        val backend = AndroidCarPropertyBackend(appCtx)
        try {
            check(backend.connect()) { "CarPropertyService 连接失败：${backend.availabilityReason ?: "unknown"}" }
            val deadline = System.currentTimeMillis() + 1_500L
            while (!backend.isConnected && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(80L) }
            }
            check(backend.isConnected) { "CarPropertyService 连接超时" }
            val catalog = backend.discoverProperties()
            driveModeCaptureSession.captureFromBackend(label, backend, catalog, adaptExtras)
            formatFriendlyDriveModeProgress()
        } finally {
            runCatching { backend.close() }
        }
    }

    internal fun formatFriendlyDriveModeProgress(): String {
        val labels = driveModeCaptureSession.snapshotLabels()
        val count = labels.size
        val chain = labels.joinToString(" → ")
        return when {
            count == 0 -> "先点一下车子当前正处于的档位作为 ① 号基准，再每切一档点对应按钮（顺序不限）"
            count == 1 -> "已记基准 ①「${labels.first()}」，请去原车切到下一档后再回来点对应按钮"
            count < 4 -> {
                val diffs = driveModeCaptureSession.computeDiffs()
                val cands = diffs.count { it.isDriveModeCandidate }
                "已记 $count/4（$chain）· 捕获 $cands 项候选跳变，请继续切剩余 ${4 - count} 档"
            }
            else -> {
                val diffs = driveModeCaptureSession.computeDiffs()
                val cands = diffs.count { it.isDriveModeCandidate }
                "✓ 4 档已全部录齐（$chain）！锁定 $cands 项候选信号，点右侧「导出 U 盘」即可保存"
            }
        }
    }

    data class CollectedProbe(
        val fileName: String,
        val sanitizedText: String,
    )

    /** 必须在后台线程调用：仅采集并脱敏 v0.2 全量诊断文本（供 U 盘导出、手机扫码快传与 GitHub 直传共用唯一真源）。 */
    fun collectSanitizedReport(
        activity: Activity,
        extraVehicleDiagnosticsText: String?,
        currentWidthPx: Int,
        currentHeightPx: Int,
        memoryRingLogSnapshot: String? = null,
    ): CollectedProbe {
        val appContext = activity.applicationContext
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "xingrui_probe_v02_$timestamp.txt"

        val adaptApiMap = E02HardwareProbe.probeAdaptApiSignalsReadOnly(appContext)
        val vhalSection = probeVhalFullReadOnly(appContext, adaptApiMap)
        val displaysSection = buildString {
            appendLine(E02HardwareProbe.probeDisplays(appContext))
            appendLine()
            appendLine("--- DimClusterBridge / ClusterMap 实车飞屏诊断 ---")
            append(com.shilapi.xcertplay.xingrui.cockpit.XingruiCockpitCoordinator.formatClusterDiagnosticSnapshot())
        }.trimEnd()
        val camerasSection = E02HardwareProbe.probeCamerasReadOnly(appContext)
        val calibSection = buildString {
            appendLine(E02HardwareProbe.formatCalibrationReport(E02HardwareProbe.scanFactoryCalibrationFiles()))
            appendLine()
            appendLine(E02HardwareProbe.listAvmDirectoryAllFiles())
        }.trimEnd()
        val ecarxLibsSection = E02HardwareProbe.probeEcarxLibraries()
        val dvrPathsSection = E02HardwareProbe.probeDvrStoragePaths(appContext)

        val report = LogSanitizer.sanitize(
            buildReport(
                activity = activity,
                displaysSection = displaysSection,
                camerasSection = camerasSection,
                calibSection = calibSection,
                ecarxLibsSection = ecarxLibsSection,
                dvrPathsSection = dvrPathsSection,
                vhalSection = vhalSection,
                extraVehicleDiagnosticsText = extraVehicleDiagnosticsText,
                memoryRingLogSnapshot = memoryRingLogSnapshot,
                currentWidthPx = currentWidthPx,
                currentHeightPx = currentHeightPx,
            ),
        )
        return CollectedProbe(fileName = fileName, sanitizedText = report)
    }

    /** 必须在后台线程调用：执行 v0.2 全量无截断只读硬件探测并原子落盘至 U 盘与 Download。 */
    fun export(
        activity: Activity,
        extraVehicleDiagnosticsText: String?,
        currentWidthPx: Int,
        currentHeightPx: Int,
        memoryRingLogSnapshot: String? = null,
    ): ExportResult {
        val collected = collectSanitizedReport(
            activity = activity,
            extraVehicleDiagnosticsText = extraVehicleDiagnosticsText,
            currentWidthPx = currentWidthPx,
            currentHeightPx = currentHeightPx,
            memoryRingLogSnapshot = memoryRingLogSnapshot,
        )
        val fileName = collected.fileName
        val report = collected.sanitizedText

        var usbWritten: File? = null
        var downloadWritten: File? = null
        val errors = mutableListOf<String>()

        val usbDir = detectWritableUsbDir(activity)
        if (usbDir != null) {
            runCatching {
                usbWritten = writeTextAtomic(File(usbDir, fileName), report)
            }.onFailure { errors.add("U盘写入失败: ${LogSanitizer.sanitize(it.message)}") }
        }

        runCatching {
            @Suppress("DEPRECATION")
            val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            downloadWritten = writeTextAtomic(File(dlDir, fileName), report)
        }.onFailure {
            runCatching {
                val fallbackDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: activity.filesDir
                downloadWritten = writeTextAtomic(File(fallbackDir, fileName), report)
            }.onFailure { errors.add("本地保存失败: ${LogSanitizer.sanitize(it.message)}") }
        }

        val ok = usbWritten != null || downloadWritten != null
        val summary = when {
            usbWritten != null && downloadWritten != null ->
                "v0.2 全量探针已导出到 U 盘（${usbWritten?.name}）并备份至 Download"
            usbWritten != null ->
                "v0.2 全量探针已导出到 U 盘：${usbWritten?.name}"
            downloadWritten != null ->
                "未检测到可写 U 盘，已保存至 Download（${downloadWritten?.name}）"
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

    internal fun writeTextAtomic(target: File, text: String): File {
        val parent = target.absoluteFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val temp = File.createTempFile("${target.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { fos ->
                fos.write(text.toByteArray(Charsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "原子写入失败" }
            return target
        } catch (err: Throwable) {
            temp.delete()
            throw err
        }
    }

    private fun probeVhalFullReadOnly(
        appContext: Context,
        adaptApiMap: Map<String, String>,
    ): String {
        val backend = AndroidCarPropertyBackend(appContext)
        return try {
            val started = backend.connect()
            if (!started) {
                return buildString {
                    appendLine("CarPropertyService 连接未启动: ${backend.availabilityReason ?: "unknown"}")
                    appendLine()
                    appendLine(formatSignalCrossCheck(null, PropertyCatalog(emptyList()), adaptApiMap))
                }
            }
            val deadline = System.currentTimeMillis() + 1_500L
            while (!backend.isConnected && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(80L) }
            }
            if (!backend.isConnected) {
                return buildString {
                    appendLine("等待 CarPropertyService 超时: ${backend.availabilityReason ?: "not connected"}")
                    appendLine()
                    appendLine(formatSignalCrossCheck(null, PropertyCatalog(emptyList()), adaptApiMap))
                }
            }
            val catalog = backend.discoverProperties()
            formatFullVhalAndCrossCheckReport(backend, catalog, adaptApiMap)
        } catch (err: Throwable) {
            "VHAL 枚举异常: ${err.javaClass.simpleName}: ${LogSanitizer.sanitize(err.message)}"
        } finally {
            runCatching { backend.close() }
        }
    }

    /** 纯 JVM 可测：无截断全量输出全部 VHAL 属性目录、实值采样、座椅/后视镜坐标与 E02 双通道对账。 */
    internal fun formatFullVhalAndCrossCheckReport(
        backend: VehiclePropertyBackend,
        catalog: PropertyCatalog,
        adaptApiMap: Map<String, String>,
        readBudgetMillis: Long = LIVE_VALUE_READ_BUDGET_MS,
    ): String = buildString {
        appendLine(formatSignalCrossCheck(backend, catalog, adaptApiMap))
        appendLine()

        appendLine("--- 电动座椅与外后视镜坐标位置专节 (SEAT_* / MIRROR_*) ---")
        val seatAndMirror = catalog.properties.filter { prop ->
            val joined = prop.names.joinToString("|").uppercase(Locale.US)
            "SEAT" in joined || "MIRROR" in joined
        }
        if (seatAndMirror.isEmpty()) {
            appendLine("(VHAL 未枚举到 SEAT_* / MIRROR_* 属性)")
        } else {
            seatAndMirror.forEach { prop ->
                appendLine(formatPropertyLineWithLiveValues(prop, backend, allowLiveRead = true))
            }
        }
        appendLine()

        appendLine("--- 全量可见 VHAL 属性与实值采样 (v0.2 无截断，共 ${catalog.properties.size} 项) ---")
        if (catalog.error != null) {
            appendLine("枚举备注: ${catalog.error}")
        }
        val readDeadline = System.currentTimeMillis() + readBudgetMillis
        var liveReadCount = 0
        var liveReadSuccess = 0
        var liveReadBudgetExceeded = false
        catalog.properties.forEach { prop ->
            val canReadNow = prop.readable && System.currentTimeMillis() < readDeadline
            if (prop.readable && !canReadNow) {
                liveReadBudgetExceeded = true
            }
            val line = formatPropertyLineWithLiveValues(
                prop = prop,
                backend = backend,
                allowLiveRead = canReadNow,
                onReadAttempt = { ok ->
                    liveReadCount++
                    if (ok) liveReadSuccess++
                },
            )
            appendLine(line)
        }
        appendLine(
            "实值采样统计: totalProperties=${catalog.properties.size}, " +
                "liveReadAttempts=$liveReadCount, liveReadValues=$liveReadSuccess, " +
                "budgetExceeded=$liveReadBudgetExceeded",
        )
    }.trimEnd()

    private fun formatSignalCrossCheck(
        backend: VehiclePropertyBackend?,
        catalog: PropertyCatalog,
        adaptApiMap: Map<String, String>,
    ): String = buildString {
        appendLine("--- SignalRegistry VHAL × E02 AdaptAPI 双通道实值对账 (${SignalRegistry.ALL_SPECS.size} 项) ---")
        appendLine("AdaptAPI 状态: ${adaptApiMap["_adaptapi_status"] ?: "未探测"}")
        adaptApiMap["_adaptapi_methods"]?.takeIf { it.isNotBlank() }?.let {
            appendLine("AdaptAPI ICar 方法清单: $it")
        }
        adaptApiMap["_adaptapi_car_key_manager"]?.takeIf { it.isNotBlank() }?.let {
            appendLine()
            appendLine(it)
        }
        adaptApiMap["_adaptapi_device_daynight"]?.takeIf { it.isNotBlank() }?.let {
            appendLine()
            appendLine(it)
        }
        adaptApiMap["_adaptapi_seat_mirror_drive_report"]?.takeIf { it.isNotBlank() }?.let {
            appendLine()
            appendLine(it)
            appendLine()
        }
        val byId = catalog.properties.associateBy { it.propertyId }
        for (spec in SignalRegistry.ALL_SPECS) {
            val vhalText = if (spec.vhalPropertyId != null && backend != null) {
                val desc = byId[spec.vhalPropertyId]
                val areas = desc?.areas?.ifEmpty { spec.vhalAreas } ?: spec.vhalAreas
                val samples = areas.map { area ->
                    val r = runCatching { backend.readRaw(PropertyKey(spec.vhalPropertyId, area)) }.getOrNull()
                    if (r == null) {
                        "0x${area.toUInt().toString(16)}=<null>"
                    } else {
                        "0x${area.toUInt().toString(16)}=${DriveModeCaptureSession.formatSampleValue(r.value)}(st=${r.status})"
                    }
                }
                val hex = String.format(Locale.US, "0x%08X", spec.vhalPropertyId)
                val present = if (desc != null) "IN_CATALOG" else "NOT_IN_CATALOG"
                "VHAL[$hex,$present]: ${samples.joinToString(", ")}"
            } else if (spec.vhalPropertyId != null) {
                String.format(Locale.US, "VHAL[0x%08X]: disconnected", spec.vhalPropertyId)
            } else {
                "VHAL: n/a"
            }

            val adaptText = if (spec.adaptApiId != null) {
                "AdaptAPI[${spec.adaptApiId}]: ${adaptApiMap[spec.key] ?: "no_value"}"
            } else {
                "AdaptAPI: n/a"
            }
            appendLine("- ${spec.key} (${spec.label} | ${spec.channel}) :: $vhalText | $adaptText")
        }
    }.trimEnd()

    internal fun formatPropertyLineWithLiveValues(
        prop: PropertyDescriptor,
        backend: VehiclePropertyBackend?,
        allowLiveRead: Boolean,
        onReadAttempt: (Boolean) -> Unit = {},
    ): String {
        val hex = String.format(Locale.US, "0x%08X", prop.propertyId)
        val names = prop.names.takeIf { it.isNotEmpty() }?.joinToString("|") ?: "VENDOR_OR_UNNAMED"
        val areas = prop.areas.joinToString(",") { String.format(Locale.US, "0x%X", it) }
        val access = when (prop.access) {
            1 -> "R"
            2 -> "W"
            3 -> "RW"
            else -> "A${prop.access}"
        }
        val boundsStr = if (prop.areaBounds.isNotEmpty()) {
            " bounds={" + prop.areaBounds.entries.joinToString(",") { (a, b) ->
                "0x${a.toUInt().toString(16)}:${b.minValue}..${b.maxValue}"
            } + "}"
        } else {
            ""
        }
        val cfgStr = if (prop.configArray.isNotEmpty()) {
            " cfg=${prop.configArray}"
        } else {
            ""
        }
        val liveStr = if (allowLiveRead && prop.readable && backend != null) {
            val targetAreas = prop.areas.ifEmpty { listOf(0) }
            val parts = targetAreas.map { area ->
                val result = runCatching { backend.readRaw(PropertyKey(prop.propertyId, area)) }
                val sample = result.getOrNull()
                if (sample != null && sample.value != null) {
                    onReadAttempt(true)
                    "0x${area.toUInt().toString(16)}=${DriveModeCaptureSession.formatSampleValue(sample.value)}(st=${sample.status})"
                } else if (result.isFailure) {
                    onReadAttempt(false)
                    "0x${area.toUInt().toString(16)}=ERR:${result.exceptionOrNull()?.javaClass?.simpleName}"
                } else {
                    onReadAttempt(false)
                    "0x${area.toUInt().toString(16)}=<null>"
                }
            }
            " val=[${parts.joinToString("; ")}]"
        } else {
            ""
        }
        return "- $hex [$access] cm=${prop.changeMode} ${prop.type} areas=[$areas]$boundsStr$cfgStr $names$liveStr"
    }

    private fun buildReport(
        activity: Activity,
        displaysSection: String,
        camerasSection: String,
        calibSection: String,
        ecarxLibsSection: String,
        dvrPathsSection: String,
        vhalSection: String,
        extraVehicleDiagnosticsText: String?,
        memoryRingLogSnapshot: String?,
        currentWidthPx: Int,
        currentHeightPx: Int,
    ): String = buildString {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        appendLine("========================================")
        appendLine("25款吉利星瑞昆仑版 · v0.2 无截断全量实值诊断档案")
        appendLine("采集时间: $now")
        appendLine("========================================")
        appendLine()

        appendLine("[1. 设备与系统]")
        appendLine("Brand/Manufacturer: ${Build.BRAND} / ${Build.MANUFACTURER}")
        appendLine("Model/Device/Product: ${Build.MODEL} / ${Build.DEVICE} / ${Build.PRODUCT}")
        appendLine("Hardware/Board: ${Build.HARDWARE} / ${Build.BOARD}")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Fingerprint: ${Build.FINGERPRINT}")
        appendLine("App Package: ${activity.packageName} (v${AppUpdater.currentVersionName(activity)})")
        appendLine()

        appendLine("[2. 主屏与安全区尺寸]")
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
        appendLine("Estimated System Bar Delta: width=${realSize.x - usableSize.x}, height=${realSize.y - usableSize.y}")
        appendLine("Density: ${dm.density} (dpi=${dm.densityDpi}, xdpi=${dm.xdpi}, ydpi=${dm.ydpi})")
        appendLine()

        appendLine("[3. 音频输入/输出设备与语音模式只读快照]")
        val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            val modeRaw = runCatching { audioManager.mode }.getOrDefault(-1)
            val micMuted = runCatching { audioManager.isMicrophoneMute }.getOrNull()
            @Suppress("DEPRECATION")
            val scoOn = runCatching { audioManager.isBluetoothScoOn }.getOrNull()
            val musicActive = runCatching { audioManager.isMusicActive }.getOrNull()
            appendLine(
                "AudioManager: mode=${audioModeName(modeRaw)}($modeRaw), micMuted=$micMuted, " +
                    "btScoOn=$scoOn, musicActive=$musicActive, " +
                    "statusBarDisableMask=0x${com.shilapi.xcertplay.xingrui.core.FlymeSystemBarController.resolveStatusBarDisableMask(true, true).toString(16)}",
            )
            val recordings = runCatching { audioManager.activeRecordingConfigurations }.getOrDefault(emptyList())
            if (recordings.isEmpty()) {
                appendLine("ActiveRecordingConfigurations: none")
            } else {
                appendLine("ActiveRecordingConfigurations (${recordings.size}):")
                recordings.forEach { cfg ->
                    val src = runCatching { cfg.clientAudioSource }.getOrDefault(-1)
                    val sid = runCatching { cfg.clientAudioSessionId }.getOrDefault(-1)
                    val fmt = runCatching { cfg.format }.getOrNull()
                    val rate = fmt?.sampleRate ?: -1
                    val ch = fmt?.channelCount ?: -1
                    appendLine("- [REC] source=$src sessionId=$sid rate=${rate}Hz ch=$ch")
                }
            }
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

        appendLine("[5. 10.2\" 仪表副屏与全量 DisplayManager 探测]")
        appendLine(displaysSection)
        appendLine()

        appendLine("[6. CameraManager 通道与本车出厂鱼眼标定路径探测]")
        appendLine(camerasSection)
        appendLine()
        appendLine(calibSection)
        appendLine()

        appendLine("[7. 亿咖通系统库可达性与 DVR DCIM 权限探测]")
        appendLine(ecarxLibsSection)
        appendLine()
        appendLine("--- DVR / DCIM 路径 ---")
        appendLine(dvrPathsSection)
        appendLine()

        appendLine("[8. 驾驶模式枚举 & 座椅/后视镜坐标跳变捕获]")
        appendLine(driveModeCaptureSession.formatReport())
        appendLine()

        appendLine("[8.5. 10 秒原厂 360 触发 & 驾驶模式四通道实时信号抓手]")
        appendLine(SignalBurstRecorder.formatAllReports())
        appendLine()

        appendLine("[9. 方向盘 KeyEvent 与亿咖通方控广播捕手记录]")
        val keys = KeyEventProbeRecorder.snapshot()
        if (keys.isEmpty()) {
            appendLine("(尚未捕获到按键或亿咖通方控广播事件，请先在应用内按方向盘 * 键、上一曲/下一曲、电话键后导出)")
        } else {
            keys.forEach { appendLine("- ${it.formatLine()}") }
        }
        appendLine()

        appendLine("[10. Android Car VHAL × E02 AdaptAPI 全量无截断实值探测]")
        appendLine(vhalSection.trim())

        if (!extraVehicleDiagnosticsText.isNullOrBlank()) {
            appendLine()
            appendLine("[11. 上游车辆信号配置快照]")
            appendLine(extraVehicleDiagnosticsText.trim())
        }

        if (!memoryRingLogSnapshot.isNullOrBlank()) {
            appendLine()
            appendLine("[12. 512 KB 内存环形日志快照（最近 240 行）]")
            val tail = memoryRingLogSnapshot.trimEnd('\n').split('\n').takeLast(240).joinToString("\n")
            appendLine(tail)
        }
    }

    private fun audioModeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "MODE_NORMAL"
        AudioManager.MODE_RINGTONE -> "MODE_RINGTONE"
        AudioManager.MODE_IN_CALL -> "MODE_IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION"
        else -> "MODE_$mode"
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
