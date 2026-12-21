package com.shilapi.xcertplay.xingrui.probe

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 10 秒实时四通道信号抓手（专攻 25 款吉利星瑞原厂 360 环视触发接口 & 驾驶模式 4 档真实通道）：
 * - 平时 0 内存/0 CPU/0 后台常驻；仅由用户在设置页主动点击后运行 10 秒，结束后立即释放全部句柄；
 * - 100% 纯只读，严禁发送任何写指令；
 * - 四通道同步抓取：
 *   1) VHAL 高频脉冲差值（~450ms 一轮，捕瞬间闪现值）；
 *   2) 亿咖通 AdaptAPI ICarFunction 实时回调 + AVM/360/DRIVE_MODE 关键词常量轮询跳变；
 *   3) 10 秒时间窗定向过滤 logcat（捕获 Intent / Broadcast / ActivityManager / mtkfastavm / ecarx）；
 *   4) 第 4 秒与第 7 秒顶层前台任务快照（抓无桌面图标的隐藏原厂 Activity 包装层）。
 */
object SignalBurstRecorder {
    enum class TargetMode(val label: String, val userGuide: String) {
        AVM_360(
            label = "原厂 360 触发",
            userGuide = "请立刻点一下原车底栏「360」或方向盘 360 键，过 2 秒再关掉返回本页",
        ),
        DRIVE_MODE(
            label = "驾驶模式 4 档",
            userGuide = "请在 10 秒内依次切换原车「经济→舒适→运动→智能」（每档停约 2 秒）后返回本页",
        ),
    }

    data class TimelineChange(
        val offsetMs: Long,
        val channel: String,
        val key: String,
        val oldVal: String,
        val newVal: String,
    ) {
        fun formatLine(): String =
            String.format(Locale.US, "[+%4.1fs] %-8s %s : %s -> %s", offsetMs / 1000.0, channel, key, oldVal, newVal)
    }

    data class BurstSessionReport(
        val mode: TargetMode,
        val startedAtText: String,
        val durationMs: Long,
        val vhalPolledCount: Int,
        val adaptCheckedCount: Int,
        val changes: List<TimelineChange>,
        val topTaskSnapshots: List<String>,
        val filteredLogcatLines: List<String>,
        val notes: List<String>,
    ) {
        fun shortSummary(): String =
            "已完成「${mode.label}」10 秒抓手：捕获 ${changes.size} 条信号跳变、${filteredLogcatLines.size} 条系统日志，请点「导出报告」写入 U 盘"

        fun formatText(): String = buildString {
            appendLine("=== 10 秒实时信号抓手 [${mode.label}] @ $startedAtText (耗时 ${durationMs}ms) ===")
            appendLine("基线扫描：VHAL 有效项=$vhalPolledCount，AdaptAPI 关键词项=$adaptCheckedCount")
            if (notes.isNotEmpty()) {
                appendLine("诊断备注：${notes.joinToString("；")}")
            }
            appendLine("--- A/B. VHAL + AdaptAPI 实时跳变时间轴 (${changes.size} 条) ---")
            if (changes.isEmpty()) {
                appendLine("(10 秒内未检测到 VHAL 或 AdaptAPI 数值跳变)")
            } else {
                changes.forEach { appendLine(it.formatLine()) }
            }
            appendLine("--- C. 窗口期顶层前台任务快照 (${topTaskSnapshots.size} 次) ---")
            if (topTaskSnapshots.isEmpty()) {
                appendLine("(无)")
            } else {
                topTaskSnapshots.forEach { appendLine(it) }
            }
            appendLine("--- D. 10 秒定向过滤系统日志 (${filteredLogcatLines.size} 行) ---")
            if (filteredLogcatLines.isEmpty()) {
                appendLine("(未捕获到匹配关键词的系统日志)")
            } else {
                filteredLogcatLines.forEach { appendLine(it) }
            }
        }.trimEnd()
    }

    private const val DEFAULT_DURATION_MS = 10_000L
    private const val MAX_STORED_REPORTS = 4
    private const val MAX_TIMELINE_CHANGES = 240
    private const val MAX_LOGCAT_LINES = 180

    private val running = AtomicBoolean(false)
    private val reports = CopyOnWriteArrayList<BurstSessionReport>()

    private val LOGCAT_KEYWORD_REGEX = Regex(
        pattern = "(?i)(avm|360|evs|mtkfast|bdstar|drive[_\\-.]?mode|driving[_\\-.]?mode|drivemode|activitymanager|activitytaskmanager|start u0|displayed |broadcastqueue|ecarx|adaptapi|car_service|oneos|geely.*car|carsettings|park.*assist|apa)",
    )

    private val ADAPT_KEY_REGEX = Regex(
        pattern = "(?i)(avm|360|apa|park|cam|rearview|surround|drive|mode|eco|sport|comfort|smart|intell|power_mode)",
    )

    fun isRunning(): Boolean = running.get()

    fun latestReports(): List<BurstSessionReport> = reports.toList()

    fun clearReports() {
        reports.clear()
    }

    fun formatAllReports(): String {
        val list = reports.toList()
        if (list.isEmpty()) {
            return "(尚未执行 10 秒 360/驾驶模式实时信号抓手，可在设置页点击对应抓手按钮后再导出)"
        }
        return list.joinToString("\n\n") { it.formatText() }
    }

    /**
     * 必须在后台 IO 线程调用：运行 10 秒四通道只读抓手并回调每秒剩余倒计时。
     */
    fun runBurstCapture(
        context: Context,
        mode: TargetMode,
        durationMs: Long = DEFAULT_DURATION_MS,
        onTickRemainingSec: (Int) -> Unit = {},
    ): Result<BurstSessionReport> {
        if (!running.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("已有 10 秒信号抓手正在运行，请稍候"))
        }
        val appCtx = context.applicationContext
        val startWall = Date()
        val startedAtText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(startWall)
        val logcatSince = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(startWall)
        val startMono = SystemClock.elapsedRealtime()
        val endMono = startMono + durationMs.coerceIn(3_000L, 15_000L)

        val timeline = CopyOnWriteArrayList<TimelineChange>()
        val topSnapshots = mutableListOf<String>()
        val notes = mutableListOf<String>()

        var vhalBackend: AndroidCarPropertyBackend? = null
        var adaptCarObj: Any? = null
        var adaptFuncObj: Any? = null
        var adaptWatcherObj: Any? = null

        try {
            // 1) 初始化 VHAL 只读基线（重点：厂商 0x2140xxxx + 标准动力/车身/车控，过滤高频噪声如车速/时间）
            val vhalPrev = LinkedHashMap<PropertyKey, String>()
            val vhalTargets = mutableListOf<PropertyKey>()
            runCatching {
                val b = AndroidCarPropertyBackend(appCtx)
                vhalBackend = b
                if (b.connect()) {
                    val waitEnd = SystemClock.elapsedRealtime() + 1_200L
                    while (!b.isConnected && SystemClock.elapsedRealtime() < waitEnd) {
                        Thread.sleep(60L)
                    }
                    if (b.isConnected) {
                        val catalog = b.discoverProperties()
                        for (desc in catalog.properties) {
                            if (!desc.readable) continue
                            val pid = desc.propertyId
                            // 排除高频噪声（车速 0x11600207、转角 0x11600209、OBD 帧）以把预算留给厂商控制属性
                            if (pid == 0x11600207 || pid == 0x11600209 || pid == 0x11E00D00) continue
                            val isVendor = (pid ushr 24) == 0x21
                            val vhalType = pid and 0x00FF0000
                            val isIntOrBool = vhalType == 0x00400000 || vhalType == 0x00200000
                            if (!isVendor && !isIntOrBool) continue
                            val area = desc.areas.firstOrNull() ?: 0
                            val key = PropertyKey(pid, area)
                            val sample = runCatching { b.readRaw(key) }.getOrNull()
                            if (sample != null) {
                                vhalTargets += key
                                vhalPrev[key] = "${sample.value}(st=${sample.status})"
                            }
                            if (vhalTargets.size >= 420 || SystemClock.elapsedRealtime() - startMono > 1_600L) break
                        }
                    } else {
                        notes += "VHAL 连接超时"
                    }
                } else {
                    notes += "VHAL 不可用(${b.availabilityReason ?: "none"})"
                }
            }.onFailure { err ->
                notes += "VHAL 异常:${LogSanitizer.sanitize(err.message)}"
            }

            // 2) 初始化亿咖通 AdaptAPI ICarFunction 实时回调 + AVM/360/DRIVE_MODE 关键词常量基线
            val adaptTargets = mutableListOf<Pair<String, Int>>()
            val adaptPrev = LinkedHashMap<Int, String>()
            runCatching {
                val carCls = Class.forName(ObfuscatedVault.ecarxCarClass)
                val car = carCls.getMethod("create", Context::class.java).invoke(null, appCtx)
                adaptCarObj = car
                if (car != null) {
                    connectAdaptCarSync(car, timeoutMs = 1_000L)
                    val fn = invokeFirstNoArg(car, listOf("getICarFunction", "getCarFunction"))
                    adaptFuncObj = fn
                    if (fn != null) {
                        // 注册实时值变化监听（如底层主动推 360/驾驶模式回调可毫秒级捕获）
                        runCatching {
                            val watcherIface = Class.forName(ObfuscatedVault.ecarxFuncWatcherClass)
                            val proxy = Proxy.newProxyInstance(
                                watcherIface.classLoader,
                                arrayOf(watcherIface),
                            ) { inst, method, args ->
                                when (method.name) {
                                    "equals" -> inst === args?.firstOrNull()
                                    "hashCode" -> System.identityHashCode(inst)
                                    "toString" -> "SignalBurstWatcher"
                                    "onFunctionValueChanged", "onCustomizeFunctionValueChanged" -> {
                                        if (timeline.size < MAX_TIMELINE_CHANGES) {
                                            val id = (args?.getOrNull(0) as? Number)?.toInt()
                                            val zone = (args?.getOrNull(1) as? Number)?.toInt() ?: 0
                                            val value = args?.getOrNull(2)?.toString() ?: "null"
                                            val hex = id?.let { String.format(Locale.US, "0x%08X", it) } ?: "?"
                                            timeline += TimelineChange(
                                                offsetMs = (SystemClock.elapsedRealtime() - startMono).coerceAtLeast(0L),
                                                channel = "ADAPT_CB",
                                                key = "fn=$id($hex)[z=$zone]",
                                                oldVal = "cb",
                                                newVal = value,
                                            )
                                        }
                                        Unit
                                    }
                                    else -> Unit
                                }
                            }
                            adaptWatcherObj = proxy
                            runCatching {
                                fn.javaClass.getMethod("registerFunctionValueWatcher", watcherIface).invoke(fn, proxy)
                            }
                        }

                        // 反射收集含 AVM/360/PARK/DRIVE/MODE 关键词且受支持的 AdaptAPI 常量
                        val candidateConsts = collectAdaptApiKeywordConstants()
                        val supM = runCatching {
                            fn.javaClass.getMethod("isFunctionSupported", Int::class.javaPrimitiveType!!)
                        }.getOrNull()
                        val getIntM = runCatching {
                            fn.javaClass.getMethod("getFunctionValue", Int::class.javaPrimitiveType!!)
                        }.getOrNull()
                        val getIntZoneM = runCatching {
                            fn.javaClass.getMethod(
                                "getFunctionValue",
                                Int::class.javaPrimitiveType!!,
                                Int::class.javaPrimitiveType!!,
                            )
                        }.getOrNull()

                        for ((name, id) in candidateConsts) {
                            val supStr = runCatching { supM?.invoke(fn, id)?.toString().orEmpty() }.getOrDefault("")
                            if (supStr.contains("NOT", ignoreCase = true) || supStr == "0") continue
                            val rawVal = readAdaptIntSafe(fn, getIntM, getIntZoneM, id)
                            if (rawVal != null) {
                                adaptTargets += (name to id)
                                adaptPrev[id] = rawVal
                            }
                            if (adaptTargets.size >= 160) break
                        }
                    } else {
                        notes += "AdaptAPI getICarFunction 为空"
                    }
                }
            }.onFailure { err ->
                notes += "AdaptAPI 未就绪:${LogSanitizer.sanitize(err.message)}"
            }

            // 3) 10 秒高频差分主循环（每轮 <=450ms，切到原车 360 或原车设置切驾驶模式时后台持续录制）
            var lastReportedSec = -1
            var captured4s = false
            var captured7s = false

            val adaptGetIntM = adaptFuncObj?.let { fn ->
                runCatching { fn.javaClass.getMethod("getFunctionValue", Int::class.javaPrimitiveType!!) }.getOrNull()
            }
            val adaptGetIntZoneM = adaptFuncObj?.let { fn ->
                runCatching {
                    fn.javaClass.getMethod(
                        "getFunctionValue",
                        Int::class.javaPrimitiveType!!,
                        Int::class.javaPrimitiveType!!,
                    )
                }.getOrNull()
            }

            while (SystemClock.elapsedRealtime() < endMono) {
                val loopStart = SystemClock.elapsedRealtime()
                val elapsed = (loopStart - startMono).coerceAtLeast(0L)
                val remSec = (((endMono - loopStart) + 999L) / 1000L).toInt().coerceAtLeast(0)
                if (remSec != lastReportedSec) {
                    lastReportedSec = remSec
                    runCatching { onTickRemainingSec(remSec) }
                }

                // 3a) VHAL 差分扫描
                val b = vhalBackend
                if (b != null && b.isConnected && vhalTargets.isNotEmpty()) {
                    for (key in vhalTargets) {
                        if (SystemClock.elapsedRealtime() - loopStart > 260L) break
                        val sample = runCatching { b.readRaw(key) }.getOrNull() ?: continue
                        val curStr = "${sample.value}(st=${sample.status})"
                        val prev = vhalPrev[key]
                        if (prev != null && prev != curStr) {
                            vhalPrev[key] = curStr
                            if (timeline.size < MAX_TIMELINE_CHANGES) {
                                val hex = String.format(Locale.US, "0x%08X", key.propertyId)
                                timeline += TimelineChange(
                                    offsetMs = (SystemClock.elapsedRealtime() - startMono).coerceAtLeast(0L),
                                    channel = "VHAL",
                                    key = "$hex[a=${key.areaId}]",
                                    oldVal = prev,
                                    newVal = curStr,
                                )
                            }
                        }
                    }
                }

                // 3b) AdaptAPI 关键词常量差分扫描
                val fn = adaptFuncObj
                if (fn != null && adaptTargets.isNotEmpty()) {
                    for ((name, id) in adaptTargets) {
                        if (SystemClock.elapsedRealtime() - loopStart > 380L) break
                        val curStr = readAdaptIntSafe(fn, adaptGetIntM, adaptGetIntZoneM, id) ?: continue
                        val prev = adaptPrev[id]
                        if (prev != null && prev != curStr) {
                            adaptPrev[id] = curStr
                            if (timeline.size < MAX_TIMELINE_CHANGES) {
                                val hex = String.format(Locale.US, "0x%08X", id)
                                timeline += TimelineChange(
                                    offsetMs = (SystemClock.elapsedRealtime() - startMono).coerceAtLeast(0L),
                                    channel = "ADAPT",
                                    key = "$name($id/$hex)",
                                    oldVal = prev,
                                    newVal = curStr,
                                )
                            }
                        }
                    }
                }

                // 3c) 第 4 秒与第 7 秒抓顶层前台任务快照（捕获隐藏的原厂 360 / 设置 Activity）
                if (!captured4s && elapsed >= 3_800L) {
                    captured4s = true
                    topSnapshots += captureTopActivitySummary(appCtx, "+4.0s")
                }
                if (!captured7s && elapsed >= 6_800L) {
                    captured7s = true
                    topSnapshots += captureTopActivitySummary(appCtx, "+7.0s")
                }

                val sleepMs = (450L - (SystemClock.elapsedRealtime() - loopStart)).coerceAtLeast(50L)
                val remaining = (endMono - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (remaining > 0L) {
                    runCatching { Thread.sleep(minOf(sleepMs, remaining)) }
                }
            }
            runCatching { onTickRemainingSec(0) }

            // 4) 结束时一次性拉取 10 秒窗口定向过滤 logcat
            val logLines = collectFilteredLogcatSince(logcatSince)

            val report = BurstSessionReport(
                mode = mode,
                startedAtText = startedAtText,
                durationMs = (SystemClock.elapsedRealtime() - startMono).coerceAtLeast(0L),
                vhalPolledCount = vhalTargets.size,
                adaptCheckedCount = adaptTargets.size,
                changes = timeline.toList(),
                topTaskSnapshots = topSnapshots,
                filteredLogcatLines = logLines,
                notes = notes,
            )
            reports.add(report)
            while (reports.size > MAX_STORED_REPORTS) {
                reports.removeAt(0)
            }
            return Result.success(report)
        } catch (err: Throwable) {
            return Result.failure(err)
        } finally {
            // 严守车机零残留红线：10 秒结束立刻解绑全部回调与底层连接
            runCatching {
                val fn = adaptFuncObj
                val w = adaptWatcherObj
                if (fn != null && w != null) {
                    val watcherIface = Class.forName(ObfuscatedVault.ecarxFuncWatcherClass)
                    fn.javaClass.getMethod("unregisterFunctionValueWatcher", watcherIface).invoke(fn, w)
                }
            }
            runCatching { adaptCarObj?.javaClass?.getMethod("disconnect")?.invoke(adaptCarObj) }
            runCatching { vhalBackend?.close() }
            running.set(false)
        }
    }

    /** 纯函数封装，供单测直接验证 Diff 与 logcat 过滤截断逻辑。 */
    internal fun filterLogcatLines(rawLines: Sequence<String>, maxLines: Int = MAX_LOGCAT_LINES): List<String> {
        val out = ArrayList<String>(minOf(maxLines, 64))
        for (line in rawLines) {
            if (line.isBlank()) continue
            if (LOGCAT_KEYWORD_REGEX.containsMatchIn(line)) {
                out += LogSanitizer.sanitize(line.take(260))
                if (out.size >= maxLines) break
            }
        }
        return out
    }

    internal fun diffStateMap(
        offsetMs: Long,
        channel: String,
        previous: MutableMap<String, String>,
        current: Map<String, String>,
        maxChanges: Int = MAX_TIMELINE_CHANGES,
        out: MutableList<TimelineChange>,
    ) {
        for ((k, newV) in current) {
            val oldV = previous[k]
            if (oldV != null && oldV != newV) {
                previous[k] = newV
                if (out.size < maxChanges) {
                    out += TimelineChange(offsetMs = offsetMs, channel = channel, key = k, oldVal = oldV, newVal = newV)
                }
            } else if (oldV == null) {
                previous[k] = newV
            }
        }
    }

    private fun collectFilteredLogcatSince(sinceTimestamp: String): List<String> = runCatching {
        val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-T", sinceTimestamp)
            .redirectErrorStream(true)
            .start()
        val lines = mutableListOf<String>()
        val readerThread = Thread {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { seq ->
                    lines.addAll(filterLogcatLines(seq, MAX_LOGCAT_LINES))
                }
            }
        }
        readerThread.start()
        proc.waitFor(2_000L, TimeUnit.MILLISECONDS)
        if (proc.isAlive) proc.destroyForcibly()
        readerThread.join(400L)
        lines
    }.getOrDefault(emptyList())

    @Suppress("DEPRECATION")
    private fun captureTopActivitySummary(context: Context, tag: String): String {
        val parts = mutableListOf<String>()
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val tasks = am?.getRunningTasks(3).orEmpty()
            tasks.forEachIndexed { idx, info ->
                val top = info.topActivity?.flattenToShortString() ?: "unknown"
                parts += "task[$idx]=$top"
            }
        }
        runCatching {
            val proc = ProcessBuilder("dumpsys", "activity", "top")
                .redirectErrorStream(true)
                .start()
            val topHits = mutableListOf<String>()
            val t = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { seq ->
                        seq.filter { it.contains("ACTIVITY ") || it.contains("TASK ") }
                            .take(6)
                            .forEach { topHits += it.trim().take(160) }
                    }
                }
            }
            t.start()
            proc.waitFor(800L, TimeUnit.MILLISECONDS)
            if (proc.isAlive) proc.destroyForcibly()
            t.join(200L)
            if (topHits.isNotEmpty()) parts += "dumpsys=[${topHits.joinToString(" | ")}]"
        }
        return "$tag: ${if (parts.isEmpty()) "(无权限或无记录)" else LogSanitizer.sanitize(parts.joinToString("; "))}"
    }

    private fun collectAdaptApiKeywordConstants(): List<Pair<String, Int>> {
        val ifaceSuffixes = listOf(
            "car.vehicle.IVehicle",
            "car.vehicle.IDriveMode",
            "car.vehicle.IBcm",
            "car.vehicle.IParking",
            "car.vehicle.IAvm",
            "car.vehicle.IPas",
            "car.vehicle.IAdas",
            "car.base.ICarFunction",
            "car.setting.ISetting",
        )
        val seenIds = HashSet<Int>()
        val result = mutableListOf<Pair<String, Int>>()
        for (suffix in ifaceSuffixes) {
            val cls = runCatching { Class.forName(ObfuscatedVault.ecarxApi(suffix)) }.getOrNull() ?: continue
            val shortName = cls.simpleName
            for (field in cls.fields) {
                if (!Modifier.isStatic(field.modifiers) || field.type != Int::class.javaPrimitiveType) continue
                val fname = field.name
                if (!ADAPT_KEY_REGEX.containsMatchIn(fname)) continue
                val value = runCatching { field.getInt(null) }.getOrNull() ?: continue
                if (value != 0 && seenIds.add(value)) {
                    result += ("$shortName.$fname" to value)
                }
            }
        }
        return result
    }

    private fun readAdaptIntSafe(
        fn: Any,
        getIntM: java.lang.reflect.Method?,
        getIntZoneM: java.lang.reflect.Method?,
        id: Int,
    ): String? {
        val v1 = runCatching { getIntM?.invoke(fn, id) }.getOrNull()
        if (v1 is Number && v1.toInt() != Int.MIN_VALUE) return v1.toString()
        val v2 = runCatching { getIntZoneM?.invoke(fn, id, 0) }.getOrNull()
        if (v2 is Number && v2.toInt() != Int.MIN_VALUE) return v2.toString()
        return null
    }

    private fun connectAdaptCarSync(car: Any, timeoutMs: Long) {
        val connected = runCatching {
            car.javaClass.getMethod("isConnected").invoke(car) as? Boolean
        }.getOrDefault(false)
        if (connected == true) return
        val latch = CountDownLatch(1)
        runCatching {
            val watcherIface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
            val proxy = Proxy.newProxyInstance(
                watcherIface.classLoader,
                arrayOf(watcherIface),
            ) { inst, method, args ->
                when (method.name) {
                    "equals" -> inst === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(inst)
                    "toString" -> "SignalBurstConnectWatcher"
                    "onConnected" -> {
                        latch.countDown()
                        Unit
                    }
                    else -> Unit
                }
            }
            car.javaClass.getMethod("registerConnectWatcher", watcherIface).invoke(car, proxy)
        }
        runCatching { car.javaClass.getMethod("connect").invoke(car) }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private fun invokeFirstNoArg(target: Any, names: List<String>): Any? {
        for (name in names) {
            val res = runCatching { target.javaClass.getMethod(name).invoke(target) }.getOrNull()
            if (res != null) return res
        }
        return null
    }
}
