package com.shilapi.xcertplay.xingrui.probe

import android.content.Context
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import android.graphics.ImageFormat
import android.graphics.Point
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.os.Environment
import android.view.Display
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.vhal.SignalRegistry
import java.io.File
import java.io.FileInputStream
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    private val ECARX_CLASSES: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        listOf(
            ObfuscatedVault.ecarxCarClass,
            ObfuscatedVault.ecarxApi("car.ICar"),
            ObfuscatedVault.ecarxCarSensorClass,
            ObfuscatedVault.ecarxApi("car.sensor.ISensor"),
            ObfuscatedVault.ecarxApi("car.vehicle.IVehicle"),
            ObfuscatedVault.ecarxApi("car.base.ICarFunction"),
            ObfuscatedVault.ecarxApi("car.key.ICarKey"),
            ObfuscatedVault.ecarxDimInteractionClass,
            ObfuscatedVault.ecarxApi("device.Device"),
            ObfuscatedVault.ecarxApi("device.ext.IDrPosClient"),
            ObfuscatedVault.ecarxApi("navigation.dr.IDrPosClient"),
            ObfuscatedVault.ecarxApi("device.daynigntmode.IDayNightMode"),
            ObfuscatedVault.ecarxApi("device.daynightmode.IDayNightMode"),
            ObfuscatedVault.ecarxApi("ui.IDayNightMode"),
            ObfuscatedVault.ecarxSdk("mediacenter.MediaCenterAPI"),
            ObfuscatedVault.ecarxSdk("vr.music.VrMusicCtrlAPI"),
        )
    }

    private val BINDER_SERVICES = listOf(
        "car_service",
        "ecarx_car",
        "ecarx_dim",
        "ecarx_mediacenter",
        "ecarx_vr",
        "bdstar.render.engine",
        "avm",
        "evs",
    )

    const val AVM_SYSTEM_ETC_DIR = "/system/etc/automotive/evsapp/avm_ss11_a2"

    private val AVM_HASH_EXTENSIONS = setOf(
        "json", "xml", "cfg", "conf", "ini", "txt", "bin", "dat", "lut", "mesh", "yaml", "yml", "cal", "calib",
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

    /** 3b) 全量无截断列出 /system/etc/automotive/evsapp/avm_ss11_a2 目录全部文件 */
    fun listAvmDirectoryAllFiles(
        rootDir: File = File(AVM_SYSTEM_ETC_DIR),
    ): String = buildString {
        appendLine("--- AVM 资源全目录清单 (${rootDir.absolutePath}) ---")
        if (!rootDir.exists()) {
            appendLine("(目录不存在)")
            return@buildString
        }
        if (!rootDir.isDirectory || !rootDir.canRead()) {
            appendLine("(目录不可读: isDirectory=${rootDir.isDirectory}, canRead=${rootDir.canRead()})")
            return@buildString
        }
        val files = mutableListOf<File>()
        val queue = ArrayDeque<File>()
        queue.add(rootDir)
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull()?.sortedBy { it.name } ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    queue.addLast(child)
                } else {
                    files.add(child)
                }
            }
        }
        appendLine("文件总数: ${files.size}")
        files.sortedBy { it.absolutePath }.forEach { file ->
            val rel = file.absolutePath.removePrefix(rootDir.absolutePath).trimStart('/')
            val readable = file.canRead()
            val size = runCatching { file.length() }.getOrDefault(0L)
            val ext = file.extension.lowercase(Locale.US)
            val hashSuffix = if (readable && ext in AVM_HASH_EXTENSIONS && size in 1..(16L * 1024L * 1024L)) {
                runCatching { " sha256=${sha256File(file)}" }.getOrDefault("")
            } else {
                ""
            }
            appendLine("- $rel readable=$readable bytes=$size$hashSuffix")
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

    private val ADAPT_CONSTANT_INTERFACES: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        listOf(
            ObfuscatedVault.ecarxApi("car.vehicle.ISeat"),
            ObfuscatedVault.ecarxApi("car.vehicle.IBcm"),
            ObfuscatedVault.ecarxApi("car.vehicle.IVehicle"),
            ObfuscatedVault.ecarxApi("car.vehicle.IDriveMode"),
            ObfuscatedVault.ecarxApi("car.hvac.IHvac"),
            ObfuscatedVault.ecarxApi("car.sensor.ISensor"),
            ObfuscatedVault.ecarxApi("car.base.ICarFunction"),
        )
    }

    private val ADAPT_FOCUS_KEYWORDS = listOf(
        "SEAT", "MIRROR", "MEMORY", "POS", "TILT", "DIP", "WELCOME", "DRIVE_MODE", "DRIVING", "REARVIEW",
    )

    /**
     * 5) 亿咖通 AdaptAPI（ISensor / ICarFunction）纯只读反射采样：
     * - 完整等待 IConnectable 异步 connect() 就绪（最多 2 秒），兼容 getICarFunction() / getCarFunction()；
     * - 采样 SignalRegistry 全部 E02 十进制 ID，并额外扫描 ISeat / IBcm / IVehicle / IDriveMode 接口，
     *   直接探测实车亿咖通私有通道是否支持座椅位置坐标、后视镜坐标与驾驶模式。
     */
    fun probeAdaptApiSignalsReadOnly(context: Context): Map<String, String> {
        val results = LinkedHashMap<String, String>()
        val carClass = runCatching { Class.forName(ObfuscatedVault.ecarxCarClass) }.getOrNull()
        if (carClass == null) {
            results["_adaptapi_status"] = "UNAVAILABLE (adaptapi car class not in classpath)"
            return results
        }
        val carInstance = runCatching {
            carClass.getMethod("create", Context::class.java).invoke(null, context.applicationContext)
        }.getOrNull()
        if (carInstance == null) {
            results["_adaptapi_status"] = "CREATE_RETURNED_NULL"
            return results
        }

        val methodNames = runCatching {
            carInstance.javaClass.methods
                .filter { it.parameterCount == 0 && (it.name.startsWith("get") || it.name.startsWith("is") || it.name == "connect") }
                .map { it.name }
                .distinct()
                .sorted()
                .take(40)
        }.getOrDefault(emptyList())
        results["_adaptapi_methods"] = methodNames.joinToString(", ")

        var connectedEvent = false
        var standaloneCarSensor: Any? = null
        try {
            connectedEvent = connectAdaptApiIfSupported(carInstance, timeoutMs = 2_000L)
            var sensorMgr = waitForSensorManager(carInstance, waitMs = 800L)
            var sensorSource = if (sensorMgr != null) "ICar.getSensorManager" else "none"
            if (sensorMgr == null) {
                standaloneCarSensor = tryCreateStandaloneCarSensor(context.applicationContext)
                if (standaloneCarSensor != null) {
                    sensorMgr = standaloneCarSensor
                    sensorSource = "CarSensor.create"
                }
            }
            val carFunc = invokeFirstNoArg(carInstance, listOf("getICarFunction", "getCarFunction"))
            val carInfo = invokeFirstNoArg(carInstance, listOf("getCarInfoManager", "getICarInfo"))
            val carKeyMgr = invokeFirstNoArg(carInstance, listOf("getCarKeyManager", "getICarKeyManager", "getCarKey"))
            results["_adaptapi_status"] =
                "CONNECTED(watcherOk=$connectedEvent, sensorMgr=${sensorMgr != null}($sensorSource), " +
                    "carFunction=${carFunc != null}, carInfo=${carInfo != null}, carKeyMgr=${carKeyMgr != null})"
            results["_adaptapi_car_key_manager"] = probeCarKeyManagerReadOnly(carKeyMgr)
            results["_adaptapi_device_daynight"] = probeEcarxDeviceDayNightReadOnly(context.applicationContext)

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

            // 专项深度探测：亿咖通私有通道座椅位置、后视镜坐标与驾驶模式支持情况（全只读）
            results["_adaptapi_seat_mirror_drive_report"] = probeAdaptSeatMirrorDriveConstants(
                sensorMgr = sensorMgr,
                carFunc = carFunc,
            )
        } finally {
            if (standaloneCarSensor != null) {
                runCatching { standaloneCarSensor.javaClass.getMethod("disconnect").invoke(standaloneCarSensor) }
            }
            runCatching { carInstance.javaClass.getMethod("disconnect").invoke(carInstance) }
        }
        return results
    }

    private fun waitForSensorManager(carInstance: Any, waitMs: Long): Any? {
        invokeFirstNoArg(carInstance, listOf("getSensorManager", "getISensor"))?.let { return it }
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            runCatching { Thread.sleep(80L) }
            invokeFirstNoArg(carInstance, listOf("getSensorManager", "getISensor"))?.let { return it }
        }
        return null
    }

    private fun tryCreateStandaloneCarSensor(appContext: Context): Any? {
        val candidates = listOf(
            ObfuscatedVault.ecarxCarSensorClass,
            ObfuscatedVault.ecarxApi("car.sensor.Sensor"),
        )
        for (className in candidates) {
            val cls = runCatching { Class.forName(className) }.getOrNull() ?: continue
            val created = runCatching {
                cls.getMethod("create", Context::class.java).invoke(null, appContext)
            }.getOrNull() ?: continue
            // 若返回的 CarSensor 实现了 IConnectable，等待其异步 connect 完成
            connectAdaptApiIfSupported(created, timeoutMs = 1_500L)
            return created
        }
        return null
    }

    private fun probeCarKeyManagerReadOnly(carKeyMgr: Any?): String = buildString {
        appendLine("--- ICar.getCarKeyManager() 方控管理器只读探测 ---")
        if (carKeyMgr == null) {
            appendLine("(getCarKeyManager 返回 null)")
            return@buildString
        }
        appendLine("实现类: ${carKeyMgr.javaClass.name}")
        val methods = runCatching {
            carKeyMgr.javaClass.methods
                .filter { it.declaringClass != Any::class.java }
                .map { m -> "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }}):${m.returnType.simpleName}" }
                .distinct()
                .sorted()
                .take(40)
        }.getOrDefault(emptyList())
        appendLine("方法清单(${methods.size}): ${methods.joinToString("; ")}")
        val keyIface = runCatching { Class.forName(ObfuscatedVault.ecarxApi("car.key.ICarKey")) }.getOrNull()
        if (keyIface != null) {
            val consts = keyIface.fields
                .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
                .take(30)
                .mapNotNull { f -> runCatching { "${f.name}=${f.getInt(null)}" }.getOrNull() }
            if (consts.isNotEmpty()) {
                appendLine("ICarKey 常量: ${consts.joinToString(", ")}")
            }
        }
    }.trimEnd()

    /** 探测 Device.create(context) 与原厂拼写 com.ecarx.xui.adaptapi.device.daynigntmode.IDayNightMode */
    fun probeEcarxDeviceDayNightReadOnly(appContext: Context): String = buildString {
        appendLine("--- Device.create & IDayNightMode (daynigntmode) 只读探测 ---")
        val deviceCls = runCatching { Class.forName(ObfuscatedVault.ecarxApi("device.Device")) }.getOrNull()
        if (deviceCls == null) {
            appendLine("(adaptapi Device 不在 classpath)")
            return@buildString
        }
        val device = runCatching {
            deviceCls.getMethod("create", Context::class.java).invoke(null, appContext)
        }.getOrNull()
        if (device == null) {
            appendLine("(Device.create 返回 null)")
            return@buildString
        }
        try {
            val connected = connectAdaptApiIfSupported(device, timeoutMs = 1_500L)
            val methods = runCatching {
                device.javaClass.methods
                    .filter { it.declaringClass != Any::class.java && it.parameterCount == 0 }
                    .map { it.name }
                    .distinct()
                    .sorted()
                    .take(35)
            }.getOrDefault(emptyList())
            appendLine("Device 实现类=${device.javaClass.name} connected=$connected")
            appendLine("Device 无参方法: ${methods.joinToString(", ")}")
            val dnMgr = invokeFirstNoArg(
                device,
                listOf("getDayNightMode", "getIDayNightMode", "getDayNigntMode", "getDayNightManager"),
            )
            if (dnMgr == null) {
                appendLine("DayNightMode 管理器: null")
            } else {
                appendLine("DayNightMode 管理器类: ${dnMgr.javaClass.name}")
                val dnMethods = runCatching {
                    dnMgr.javaClass.methods
                        .filter { it.declaringClass != Any::class.java }
                        .map { m -> "${m.name}(${m.parameterTypes.joinToString(",") { it.simpleName }})" }
                        .distinct()
                        .sorted()
                        .take(25)
                }.getOrDefault(emptyList())
                appendLine("DayNightMode 方法: ${dnMethods.joinToString(", ")}")
                val modeVal = invokeFirstNoArg(dnMgr, listOf("getDayNightMode", "getDayNightModeState", "getMode", "getCurrentDayNightMode"))
                appendLine("DayNightMode 当前只读值: $modeVal")
            }
        } finally {
            runCatching { device.javaClass.getMethod("disconnect").invoke(device) }
        }
    }.trimEnd()

    private fun connectAdaptApiIfSupported(carInstance: Any, timeoutMs: Long): Boolean {
        val alreadyConnected = runCatching {
            carInstance.javaClass.getMethod("isConnected").invoke(carInstance) as? Boolean
        }.getOrDefault(false)
        if (alreadyConnected == true) return true

        val latch = CountDownLatch(1)
        val watcherRegistered = runCatching {
            val watcherInterface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
            val proxy = Proxy.newProxyInstance(
                watcherInterface.classLoader,
                arrayOf(watcherInterface),
            ) { instance, method, args ->
                when (method.name) {
                    "equals" -> instance === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(instance)
                    "toString" -> "XingruiAdaptConnectWatcher"
                    "onConnected" -> {
                        latch.countDown()
                        Unit
                    }
                    else -> Unit
                }
            }
            carInstance.javaClass.getMethod("registerConnectWatcher", watcherInterface)
                .invoke(carInstance, proxy)
            true
        }.getOrDefault(false)

        runCatching { carInstance.javaClass.getMethod("connect").invoke(carInstance) }
        if (watcherRegistered) {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            if (latch.count == 0L) return true
        }
        // 若固件不支持 watcher，做有限等待直到 getICarFunction / getSensorManager 非空
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 1_500L)
        while (System.currentTimeMillis() < deadline) {
            val sm = invokeFirstNoArg(carInstance, listOf("getSensorManager", "getISensor"))
            val cf = invokeFirstNoArg(carInstance, listOf("getICarFunction", "getCarFunction"))
            if (sm != null || cf != null) return true
            runCatching { Thread.sleep(100L) }
        }
        return false
    }

    private fun invokeFirstNoArg(target: Any, names: List<String>): Any? {
        for (name in names) {
            val v = runCatching { target.javaClass.getMethod(name).invoke(target) }.getOrNull()
            if (v != null) return v
        }
        return null
    }

    private fun probeAdaptSeatMirrorDriveConstants(
        sensorMgr: Any?,
        carFunc: Any?,
    ): String = buildString {
        appendLine("--- 亿咖通 AdaptAPI 座椅/后视镜坐标与驾驶模式专项探测 ---")
        if (sensorMgr == null && carFunc == null) {
            appendLine("(sensorMgr 与 carFunction 均为空，无法通过 AdaptAPI 探测座椅/后视镜/驾驶模式)")
            return@buildString
        }
        val discovered = linkedMapOf<Int, MutableList<String>>()
        for (ifaceName in ADAPT_CONSTANT_INTERFACES) {
            val cls = runCatching { Class.forName(ifaceName) }.getOrNull() ?: continue
            val shortCls = ifaceName.substringAfterLast('.')
            cls.fields.forEach { field ->
                if (field.type == Int::class.javaPrimitiveType && Modifier.isStatic(field.modifiers)) {
                    val nameUpper = field.name.uppercase(Locale.US)
                    // IDriveMode 接口下全部静态常量无条件纳入（防止 DM_FUNC_* 等缩写被漏筛）
                    if (shortCls == "IDriveMode" || ADAPT_FOCUS_KEYWORDS.any { it in nameUpper }) {
                        val id = runCatching { field.getInt(null) }.getOrNull() ?: return@forEach
                        discovered.getOrPut(id) { mutableListOf() }.add("$shortCls.${field.name}")
                    }
                }
            }
        }
        appendLine("亿咖通接口反射命中座椅/后视镜/驾驶模式常量数: ${discovered.size}")
        if (discovered.isEmpty()) {
            appendLine("(未在标准 AdaptAPI 接口发现相关常量)")
            return@buildString
        }
        val probeAreas = listOf(0, 1, 2, 4, 5)
        var supportedCount = 0
        discovered.entries.take(400).forEach { (id, names) ->
            val label = names.distinct().joinToString("|")
            val isSensor = label.contains("ISensor.")
            if (isSensor && sensorMgr != null) {
                val sup = checkAdaptSensorSupported(sensorMgr, id)
                val valStr = readAdaptSensor(sensorMgr, id)
                if (sup == "SUPPORTED" || valStr != null) {
                    supportedCount++
                    appendLine("- [SENSOR] id=$id (0x${id.toUInt().toString(16)}) $label sup=$sup val=$valStr")
                }
            } else if (carFunc != null) {
                val supNoArea = checkAdaptFunctionSupported(carFunc, id, null)
                val hits = mutableListOf<String>()
                for (area in probeAreas) {
                    val supArea = checkAdaptFunctionSupported(carFunc, id, area)
                    if (supArea == "SUPPORTED" || supNoArea == "SUPPORTED") {
                        val v = readAdaptFunction(carFunc, id, area)
                        if (v != null || supArea == "SUPPORTED") {
                            hits.add("area=$area($supArea):${v ?: "null"}")
                        }
                    }
                }
                if (supNoArea == "SUPPORTED" || hits.isNotEmpty()) {
                    supportedCount++
                    appendLine(
                        "- [FUNC]   id=$id (0x${id.toUInt().toString(16)}) $label sup=$supNoArea " +
                            if (hits.isNotEmpty()) hits.joinToString(", ") else "",
                    )
                }
            }
        }
        appendLine("实车 AdaptAPI 返回 SUPPORTED 或有效值的座椅/后视镜/驾驶模式项总数: $supportedCount")
    }.trimEnd()

    private fun checkAdaptSensorSupported(sensorMgr: Any, sensorId: Int): String = runCatching {
        val v = sensorMgr.javaClass.getMethod("isSensorSupported", Int::class.javaPrimitiveType!!)
            .invoke(sensorMgr, sensorId)
        formatFunctionStatus(v)
    }.getOrDefault("unknown")

    private fun checkAdaptFunctionSupported(carFunc: Any, functionId: Int, area: Int?): String = runCatching {
        val v = if (area == null) {
            carFunc.javaClass.getMethod("isFunctionSupported", Int::class.javaPrimitiveType!!)
                .invoke(carFunc, functionId)
        } else {
            carFunc.javaClass.getMethod(
                "isFunctionSupported",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            ).invoke(carFunc, functionId, area)
        }
        formatFunctionStatus(v)
    }.getOrDefault("unknown")

    private fun formatFunctionStatus(raw: Any?): String {
        val name = raw?.toString()?.uppercase(Locale.US) ?: return "null"
        return when {
            "NOTACTIVE" in name || "NOT_ACTIVE" in name -> "NOT_ACTIVE"
            "NOTAVAILABLE" in name || "NOT_AVAILABLE" in name -> "NOT_AVAILABLE"
            "ERROR" in name -> "ERROR"
            name == "ACTIVE" || name.endsWith("_ACTIVE") || name == "0" || name == "TRUE" -> "SUPPORTED"
            else -> name
        }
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

    /**
     * 供 4 档自由顺序按键快照标定调用的亿咖通 AdaptAPI 驾驶模式只读快采：
     * 无条件覆盖 IDriveMode 全部静态常量及 IVehicle 中含 DRIVE / MODE / DM_ 的函数，与 VHAL 同帧对比。
     */
    fun sampleAdaptDriveModeSnapshotReadOnly(
        context: Context,
    ): Map<PropertyKey, DriveModeCaptureSession.ExtraSample> {
        val out = LinkedHashMap<PropertyKey, DriveModeCaptureSession.ExtraSample>()
        val carClass = runCatching { Class.forName(ObfuscatedVault.ecarxCarClass) }.getOrNull() ?: return out
        val carInstance = runCatching {
            carClass.getMethod("create", Context::class.java).invoke(null, context.applicationContext)
        }.getOrNull() ?: return out

        try {
            connectAdaptApiIfSupported(carInstance, timeoutMs = 1_200L)
            val carFunc = invokeFirstNoArg(carInstance, listOf("getICarFunction", "getCarFunction")) ?: return out
            val targetIfaces = listOf(
                ObfuscatedVault.ecarxApi("car.vehicle.IDriveMode"),
                ObfuscatedVault.ecarxApi("car.vehicle.IVehicle"),
            )
            val candidateIds = LinkedHashMap<Int, MutableList<String>>()
            for (ifaceName in targetIfaces) {
                val cls = runCatching { Class.forName(ifaceName) }.getOrNull() ?: continue
                val shortCls = ifaceName.substringAfterLast('.')
                cls.fields.forEach { field ->
                    if (field.type == Int::class.javaPrimitiveType && Modifier.isStatic(field.modifiers)) {
                        val upper = field.name.uppercase(Locale.US)
                        if (shortCls == "IDriveMode" || "DRIVE" in upper || "MODE" in upper || upper.startsWith("DM_")) {
                            val id = runCatching { field.getInt(null) }.getOrNull() ?: return@forEach
                            candidateIds.getOrPut(id) { mutableListOf() }.add("$shortCls.${field.name}")
                        }
                    }
                }
            }
            for ((funcId, names) in candidateIds) {
                for (area in listOf(0, 1)) {
                    val v = readAdaptFunction(carFunc, funcId, area)
                    if (v != null && !v.contains("-2147483648")) {
                        val pseudoKey = PropertyKey(
                            propertyId = funcId,
                            areaId = DriveModeCaptureSession.ADAPT_PSEUDO_AREA_MASK or area,
                        )
                        out[pseudoKey] = DriveModeCaptureSession.ExtraSample(
                            formattedValue = v,
                            access = 3,
                            names = names.distinct(),
                        )
                    }
                }
            }
        } finally {
            runCatching { carInstance.javaClass.getMethod("disconnect").invoke(carInstance) }
        }
        return out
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
        appendLine("--- 全卷 DVR / StorageManager / MediaStore / IDvr 深度探测 ---")
        appendLine(
            runCatching {
                com.shilapi.xcertplay.xingrui.dvr.DvrStorageResolver.buildFullDiagnosticReport(context)
            }.getOrElse { "DvrStorageResolver probe error: ${LogSanitizer.sanitize(it.message)}" },
        )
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
