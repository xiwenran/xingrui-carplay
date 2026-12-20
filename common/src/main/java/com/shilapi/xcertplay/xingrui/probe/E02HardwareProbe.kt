package com.shilapi.xcertplay.xingrui.probe

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Point
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.Environment
import android.view.Display
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.vhal.SignalRegistry
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * v0.2 吉利星瑞 E02 专属纯只读硬件与系统子探针（严禁修改系统分区、严禁 openCamera 强占、严禁写车控）：
 * 1) 10.2" 副屏 DisplayManager 全量枚举；
 * 2) CameraManager 通道只读属性 + 本车出厂鱼眼标定路径扫描（每根独立配额 + 正向计数 + SHA-256）；
 * 3) 亿咖通系统库（DimInteraction/Car/IDrPosClient/MediaCenterAPI/VrMusicCtrlAPI/IDayNightMode）可达性探测；
 * 4) 亿咖通 AdaptAPI（ISensor / ICarFunction）纯只读反射采样（覆盖 E02 十进制 ID，与 VHAL 双通道对账）；
 * 5) 内置 DCIM / DVR 存储路径只读权限检查。
 */
object E02HardwareProbe {
    private val CALIB_ROOTS = listOf(
        "/vendor/etc",
        "/oem/etc",
        "/system/etc",
        "/odm/etc",
        "/persist",
        "/mnt/vendor",
        "/data/vendor",
        "/data/system",
    )

    private val CALIB_KEYWORDS = listOf(
        "avm", "calib", "fisheye", "surround", "bird.mesh", "360", "camera_param", "lut",
    )

    private val ECARX_CLASSES = listOf(
        "com.ecarx.xui.adaptapi.car.Car",
        "com.ecarx.xui.adaptapi.car.ICar",
        "com.ecarx.xui.adaptapi.car.sensor.ISensor",
        "com.ecarx.xui.adaptapi.car.vehicle.IVehicle",
        "com.ecarx.xui.adaptapi.car.base.ICarFunction",
        "com.ecarx.xui.adaptapi.diminteraction.DimInteraction",
        "com.ecarx.xui.adaptapi.device.ext.IDrPosClient",
        "com.ecarx.xui.adaptapi.navigation.dr.IDrPosClient",
        "com.ecarx.xui.adaptapi.device.daynightmode.IDayNightMode",
        "com.ecarx.xui.adaptapi.ui.IDayNightMode",
        "com.ecarx.sdk.mediacenter.MediaCenterAPI",
        "com.ecarx.sdk.vr.music.VrMusicCtrlAPI",
    )

    private val BINDER_SERVICES = listOf(
        "car_service",
        "ecarx_car",
        "ecarx_dim",
        "ecarx_mediacenter",
        "ecarx_vr",
        "avm",
        "evs",
    )

    data class CalibHit(
        val path: String,
        val readable: Boolean,
        val sizeBytes: Long,
        val sha256: String?,
    )

    data class CalibScanReport(
        val rootsChecked: Int,
        val rootsReadable: Int,
        val totalNodesVisited: Int,
        val hits: List<CalibHit>,
    )

    /** 1) 10.2" 副屏与多屏 DisplayManager 全量枚举 */
    fun probeDisplays(context: Context): String = buildString {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        if (dm == null) {
            appendLine("(DisplayManager 不可用)")
            return@buildString
        }
        val displays = dm.displays
        appendLine("检测到 Display 总数: ${displays.size}")
        displays.forEach { d ->
            val real = Point()
            @Suppress("DEPRECATION")
            d.getRealSize(real)
            val usable = Point()
            @Suppress("DEPRECATION")
            d.getSize(usable)
            val isPres = (d.flags and Display.FLAG_PRESENTATION) != 0
            val stateName = when (d.state) {
                Display.STATE_ON -> "ON"
                Display.STATE_OFF -> "OFF"
                Display.STATE_DOZE -> "DOZE"
                Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND"
                else -> "STATE_${d.state}"
            }
            appendLine(
                "- id=${d.displayId} name=\"${d.name}\" state=$stateName " +
                    "real=${real.x}x${real.y} usable=${usable.x}x${usable.y} " +
                    "hz=${"%.1f".format(Locale.US, d.refreshRate)} rot=${d.rotation} " +
                    "flags=0x${d.flags.toUInt().toString(16)} presentation=$isPres",
            )
        }
    }.trimEnd()

    /** 2) CameraManager 纯只读能力枚举（绝不调用 openCamera） */
    fun probeCamerasReadOnly(context: Context): String = buildString {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cm == null) {
            appendLine("(CameraManager 不可用)")
            return@buildString
        }
        val ids = runCatching { cm.cameraIdList }.getOrElse { err ->
            appendLine("cameraIdList 读取异常: ${LogSanitizer.sanitize(err.message)}")
            return@buildString
        }
        appendLine("CameraManager 通道总数: ${ids.size}")
        ids.forEach { id ->
            runCatching {
                val chars = cm.getCameraCharacteristics(id)
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
                    CameraCharacteristics.LENS_FACING_BACK -> "BACK"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
                    else -> "UNKNOWN"
                }
                val activeRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                val hwLevel = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.take(6)
                    ?.joinToString(",") { "${it.width}x${it.height}" }
                    ?: "none"
                appendLine("- cameraId=$id facing=$facing hwLevel=$hwLevel activeArray=$activeRect yuvTop=[$yuvSizes]")
            }.onFailure { err ->
                appendLine("- cameraId=$id 读取异常: ${LogSanitizer.sanitize(err.message)}")
            }
        }
    }.trimEnd()

    /** 3) 出厂鱼眼标定路径扫描（每根独立配额：深度 ≤ 4、节点 ≤ 200，零写操作） */
    fun scanFactoryCalibrationFiles(
        roots: List<File> = CALIB_ROOTS.map(::File),
        maxDepthPerRoot: Int = 4,
        maxNodesPerRoot: Int = 200,
    ): CalibScanReport {
        var rootsReadable = 0
        var totalNodesVisited = 0
        val hits = mutableListOf<CalibHit>()

        for (root in roots) {
            if (!root.exists() || !root.isDirectory || !root.canRead()) continue
            rootsReadable++
            var nodesInRoot = 0
            val queue = ArrayDeque<Pair<File, Int>>()
            queue.add(root to 0)
            while (queue.isNotEmpty() && nodesInRoot < maxNodesPerRoot) {
                val (dir, depth) = queue.removeFirst()
                val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
                for (child in children) {
                    if (nodesInRoot >= maxNodesPerRoot) break
                    nodesInRoot++
                    totalNodesVisited++
                    val lower = child.name.lowercase(Locale.US)
                    val matched = CALIB_KEYWORDS.any { it in lower }
                    if (child.isFile) {
                        if (matched) {
                            val readable = child.canRead()
                            val size = runCatching { child.length() }.getOrDefault(0L)
                            val hash = if (readable && size in 1..(16L * 1024L * 1024L)) {
                                runCatching { sha256File(child) }.getOrNull()
                            } else {
                                null
                            }
                            hits.add(CalibHit(child.absolutePath, readable, size, hash))
                        }
                    } else if (child.isDirectory && depth < maxDepthPerRoot) {
                        // 若目录名命中关键词则优先深入，否则仍按每根独立配额浅层遍历
                        if (matched) {
                            queue.addFirst(child to (depth + 1))
                        } else {
                            queue.addLast(child to (depth + 1))
                        }
                    }
                }
            }
        }
        return CalibScanReport(
            rootsChecked = roots.size,
            rootsReadable = rootsReadable,
            totalNodesVisited = totalNodesVisited,
            hits = hits,
        )
    }

    fun formatCalibrationReport(report: CalibScanReport): String = buildString {
        appendLine(
            "标定目录扫描完成: rootsChecked=${report.rootsChecked}, " +
                "rootsReadable=${report.rootsReadable}, nodesVisited=${report.totalNodesVisited}, hits=${report.hits.size}",
        )
        if (report.hits.isEmpty()) {
            appendLine("(未在标准系统路径发现可读出厂鱼眼标定文件，将检查是否需应用私域/固件路径)")
        } else {
            report.hits.forEach { hit ->
                appendLine(
                    "- ${hit.path} readable=${hit.readable} bytes=${hit.sizeBytes} sha256=${hit.sha256 ?: "n/a"}",
                )
            }
        }
    }.trimEnd()

    /** 4) 亿咖通系统库类加载与 Binder 服务可达性只读探测 */
    fun probeEcarxLibraries(): String = buildString {
        appendLine("--- Class.forName 可达性 ---")
        ECARX_CLASSES.forEach { className ->
            val cls = runCatching { Class.forName(className) }.getOrNull()
            if (cls == null) {
                appendLine("- [MISSING] $className")
            } else {
                val factories = cls.methods
                    .filter { it.name in setOf("create", "get", "getInstance", "getSensorManager", "getCarFunction") }
                    .map { "${it.name}(${it.parameterTypes.joinToString(",") { p -> p.simpleName }})" }
                    .distinct()
                    .take(6)
                appendLine("- [LOADED]  $className methods=$factories")
            }
        }
        appendLine("--- ServiceManager Binder 服务可达性 ---")
        val smClass = runCatching { Class.forName("android.os.ServiceManager") }.getOrNull()
        val checkMethod = smClass?.let {
            runCatching { it.getMethod("checkService", String::class.java) }.getOrNull()
        }
        if (checkMethod == null) {
            appendLine("(ServiceManager.checkService 不可达)")
        } else {
            BINDER_SERVICES.forEach { svc ->
                val binder = runCatching { checkMethod.invoke(null, svc) }.getOrNull()
                appendLine("- service[$svc]: ${if (binder != null) "PRESENT" else "ABSENT"}")
            }
        }
    }.trimEnd()

    /**
     * 5) 亿咖通 AdaptAPI（ISensor / ICarFunction）纯只读反射采样：
     * 专门覆盖 E02 官方数据库十进制 ID（1051648 / 1051392 / 1052160 / 4211968 / 588267520 /
     * 537921792 / 538247424 / 759237888 / 269764096 / 322964416 等），避免只走 VHAL 导致扑空。
     */
    fun probeAdaptApiSignalsReadOnly(context: Context): Map<String, String> {
        val results = LinkedHashMap<String, String>()
        val carClass = runCatching { Class.forName("com.ecarx.xui.adaptapi.car.Car") }.getOrNull()
        if (carClass == null) {
            results["_adaptapi_status"] = "UNAVAILABLE (com.ecarx.xui.adaptapi.car.Car not in classpath)"
            return results
        }
        val carInstance = runCatching {
            carClass.getMethod("create", Context::class.java).invoke(null, context.applicationContext)
        }.getOrNull()
        if (carInstance == null) {
            results["_adaptapi_status"] = "CREATE_RETURNED_NULL"
            return results
        }
        val sensorMgr = runCatching { carInstance.javaClass.getMethod("getSensorManager").invoke(carInstance) }.getOrNull()
        val carFunc = runCatching { carInstance.javaClass.getMethod("getCarFunction").invoke(carInstance) }.getOrNull()
        results["_adaptapi_status"] = "CONNECTED(sensorMgr=${sensorMgr != null}, carFunction=${carFunc != null})"

        for (spec in SignalRegistry.ALL_SPECS) {
            val id = spec.adaptApiId ?: continue
            val parts = mutableListOf<String>()
            if (spec.channel == SignalRegistry.Channel.ADAPT_API_SENSOR || spec.channel == SignalRegistry.Channel.DUAL) {
                if (sensorMgr != null) {
                    val v = readAdaptSensor(sensorMgr, id)
                    if (v != null) parts.add("sensor=$v")
                }
            }
            if (spec.channel == SignalRegistry.Channel.ADAPT_API_FUNCTION || spec.channel == SignalRegistry.Channel.DUAL) {
                if (carFunc != null) {
                    spec.adaptApiAreas.forEach { area ->
                        val v = readAdaptFunction(carFunc, id, area)
                        if (v != null) parts.add("fn[area=$area]=$v")
                    }
                }
            }
            results[spec.key] = if (parts.isEmpty()) "no_value" else parts.joinToString(", ")
        }
        return results
    }

    private fun readAdaptSensor(sensorMgr: Any, sensorId: Int): String? {
        val latest = runCatching {
            sensorMgr.javaClass.getMethod("getSensorLatestValue", Int::class.javaPrimitiveType!!)
                .invoke(sensorMgr, sensorId)
        }.getOrNull()
        if (latest != null) return latest.toString()
        val event = runCatching {
            sensorMgr.javaClass.getMethod("getSensorEvent", Int::class.javaPrimitiveType!!)
                .invoke(sensorMgr, sensorId)
        }.getOrNull()
        return event?.toString()
    }

    private fun readAdaptFunction(carFunc: Any, functionId: Int, area: Int): String? {
        val cls = carFunc.javaClass
        val floatVal = runCatching {
            cls.getMethod("getCustomizeFunctionValue", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                .invoke(carFunc, functionId, area)
        }.getOrNull()
        val intVal = runCatching {
            cls.getMethod("getFunctionValue", Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                .invoke(carFunc, functionId, area)
        }.getOrNull()
        val intNoArea = if (intVal == null && area == 0) {
            runCatching {
                cls.getMethod("getFunctionValue", Int::class.javaPrimitiveType!!)
                    .invoke(carFunc, functionId)
            }.getOrNull()
        } else {
            null
        }
        return when {
            intVal != null -> "int=$intVal" + (floatVal?.let { "/float=$it" } ?: "")
            floatVal != null -> "float=$floatVal"
            intNoArea != null -> "int=$intNoArea"
            else -> null
        }
    }

    /** 6) 内置 DCIM 与常见行车记录仪存储目录只读权限探测 */
    @Suppress("DEPRECATION")
    fun probeDvrStoragePaths(context: Context): String = buildString {
        val candidates = linkedSetOf<File>()
        runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM) }
            .getOrNull()?.let { candidates.add(it) }
        candidates.add(File("/sdcard/DCIM"))
        candidates.add(File("/storage/emulated/0/DCIM"))
        candidates.add(File("/sdcard/DVR"))
        candidates.add(File("/storage/emulated/0/DVR"))
        candidates.add(File("/sdcard/DriveRecorder"))
        candidates.add(File("/mnt/media_rw"))
        com.shilapi.xcertplay.xingrui.VehicleProbeExporter.detectReadableUsbDirs(context).forEach { usb ->
            candidates.add(File(usb, "DCIM"))
            candidates.add(File(usb, "DVR"))
            candidates.add(usb)
        }
        candidates.forEach { dir ->
            val exists = dir.exists()
            val readable = exists && dir.canRead()
            val writable = exists && dir.canWrite()
            val sampleFiles = if (readable && dir.isDirectory) {
                runCatching {
                    dir.listFiles()
                        ?.sortedByDescending { it.lastModified() }
                        ?.take(5)
                        ?.joinToString(", ") { it.name }
                }.getOrNull().orEmpty()
            } else {
                ""
            }
            appendLine(
                "- ${dir.absolutePath} exists=$exists read=$readable write=$writable" +
                    if (sampleFiles.isNotEmpty()) " recent=[$sampleFiles]" else "",
            )
        }
    }.trimEnd()

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
