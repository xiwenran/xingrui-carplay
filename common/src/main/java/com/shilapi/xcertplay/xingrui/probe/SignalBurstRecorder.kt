package com.shilapi.xcertplay.xingrui.probe

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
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
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 10 秒实时四通道信号抓手（专攻 25 款吉利星瑞原厂 360 环视触发接口 & 驾驶模式 4 档真实通道）：
 * - 平时 0 内存/0 CPU/0 后台常驻；仅由用户在设置页主动点击后运行 10 秒，结束后立即释放全部句柄；
 * - 100% 纯只读，严禁发送任何写指令；
 * - 支持 STRMODE 熄火断电 / Activity 销毁时 <=100ms 瞬时中止（打断轮询、强杀子进程、解绑全部监听）；
 * - 四通道同步抓取：
 *   1) VHAL 厂商段优先高频脉冲差值（~450ms 一轮，捕瞬间闪现值）；
 *   2) 亿咖通 AdaptAPI ICarFunction 实时回调（兼容 int[] / (int, watcher) / (watcher) 重载）+ 关键词常量轮询跳变；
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
    private const val MAX_ADAPT_SINGLE_WATCH_IDS = 80

    private val running = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val activeWorkerThread = AtomicReference<Thread?>(null)
    private val activeSubprocess = AtomicReference<Process?>(null)
    private val reports = CopyOnWriteArrayList<BurstSessionReport>()

    private val LOGCAT_KEYWORD_REGEX = Regex(
        pattern = "(?i)(avm|360|evs|mtkfast|bdstar|drive[_\\-.]?mode|driving[_\\-.]?mode|drivemode|activitymanager|activitytaskmanager|start u0|displayed |broadcastqueue|ecarx|adaptapi|car_service|oneos|geely.*car|carsettings|park.*assist|apa|vehiclemodules|carpropertymanager|property\\.service|dm_func|autokeyserver|keyserver|mediasession)",
    )

    private val ADAPT_KEY_REGEX = Regex(
        pattern = "(?i)(avm|360|apa|park|cam|rearview|surround|drive|mode|eco|sport|comfort|smart|intell|power_mode)",
    )

    fun isRunning(): Boolean = running.get()

    /**
     * 非阻塞瞬时中止入口：供 STRMODE 熄火 100ms 断电总闸与 Activity.onDestroy 调用，
     * 立即中断轮询睡眠并强杀正在运行的 logcat/dumpsys 子进程，释放全部句柄。
     */
    fun cancelActiveCapture() {
        cancelRequested.set(true)
        runCatching { activeSubprocess.getAndSet(null)?.destroyForcibly() }
        runCatching { activeWorkerThread.get()?.interrupt() }
    }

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

    private fun isCancelled(): Boolean = cancelRequested.get() || Thread.currentThread().isInterrupted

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
        cancelRequested.set(false)
        activeWorkerThread.set(Thread.currentThread())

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
            // 1) 初始化 VHAL 只读基线（厂商 0x21xxxxxx 私有段绝对优先，避免被前段标准属性挤占 420 项预算）
            val vhalPrev = LinkedHashMap<PropertyKey, String>()
            val vhalTargets = mutableListOf<PropertyKey>()
            if (!isCancelled()) {
                runCatching {
                    val b = AndroidCarPropertyBackend(appCtx)
                    vhalBackend = b
                    if (b.connect()) {
                        val waitEnd = SystemClock.elapsedRealtime() + 1_200L
                        while (!b.isConnected && !isCancelled() && SystemClock.elapsedRealtime() < waitEnd) {
                            if (!sleepInterruptible(60L)) break
                        }
                        if (b.isConnected && !isCancelled()) {
                            val catalog = b.discoverProperties()
                            val ordered = prioritizeVhalDescriptors(catalog.properties)
                            for (desc in ordered) {
                                if (isCancelled()) break
                                val area = desc.areas.firstOrNull() ?: 0
                                val key = PropertyKey(desc.propertyId, area)
                                val sample = runCatching { b.readRaw(key) }.getOrNull()
                                if (sample != null) {
                                    vhalTargets += key
                                    vhalPrev[key] = "${sample.value}(st=${sample.status})"
                                }
                                if (vhalTargets.size >= 420 || SystemClock.elapsedRealtime() - startMono > 1_800L) break
                            }
                        } else if (!isCancelled()) {
                            notes += "VHAL 连接超时"
                        }
                    } else {
                        notes += "VHAL 不可用(${b.availabilityReason ?: "none"})"
                    }
                }.onFailure { err ->
                    notes += "VHAL 异常:${LogSanitizer.sanitize(err.message)}"
                }
            }

            if (isCancelled()) {
                return Result.failure(CancellationException("信号抓手已中止"))
            }

            // 2) 初始化亿咖通 AdaptAPI ICarFunction 关键词常量基线 + 实时回调（兼容 2 参 int[] / (int, watcher) / 1 参重载）
            val adaptTargets = mutableListOf<Pair<String, Int>>()
            val adaptPrev = LinkedHashMap<Int, String>()
            runCatching {
                val carCls = Class.forName(ObfuscatedVault.ecarxCarClass)
                val car = carCls.getMethod("create", Context::class.java).invoke(null, appCtx)
                adaptCarObj = car
                if (car != null && !isCancelled()) {
                    connectAdaptCarSync(car, timeoutMs = 1_000L)
                    if (!isCancelled()) {
                        val fn = invokeFirstNoArg(car, listOf("getICarFunction", "getCarFunction"))
                        adaptFuncObj = fn
                        if (fn != null) {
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
                                if (isCancelled()) break
                                val supStr = runCatching { supM?.invoke(fn, id)?.toString().orEmpty() }.getOrDefault("")
                                if (supStr.contains("NOT", ignoreCase = true) || supStr == "0") continue
                                val rawVal = readAdaptIntSafe(fn, getIntM, getIntZoneM, id)
                                if (rawVal != null) {
                                    adaptTargets += (name to id)
                                    adaptPrev[id] = rawVal
                                }
                                if (adaptTargets.size >= 160) break
                            }

                            if (!isCancelled()) {
                                val watchIds = (adaptTargets.map { it.second } + candidateConsts.map { it.second })
                                    .distinct()
                                    .toIntArray()
                                val regResult = registerAdaptWatcherCompat(
                                    fn = fn,
                                    candidateIds = watchIds,
                                    startMono = startMono,
                                    timeline = timeline,
                                )
                                adaptWatcherObj = regResult.first
                                notes += regResult.second
                            }
                        } else {
                            notes += "AdaptAPI getICarFunction 为空"
                        }
                    }
                }
            }.onFailure { err ->
                notes += "AdaptAPI 未就绪:${LogSanitizer.sanitize(err.message)}"
            }

            if (isCancelled()) {
                return Result.failure(CancellationException("信号抓手已中止"))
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

            while (!isCancelled() && SystemClock.elapsedRealtime() < endMono) {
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
                        if (isCancelled() || SystemClock.elapsedRealtime() - loopStart > 260L) break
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
                if (!isCancelled() && fn != null && adaptTargets.isNotEmpty()) {
                    for ((name, id) in adaptTargets) {
                        if (isCancelled() || SystemClock.elapsedRealtime() - loopStart > 380L) break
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
                if (!isCancelled() && !captured4s && elapsed >= 3_800L) {
                    captured4s = true
                    topSnapshots += captureTopActivitySummary(appCtx, "+4.0s")
                }
                if (!isCancelled() && !captured7s && elapsed >= 6_800L) {
                    captured7s = true
                    topSnapshots += captureTopActivitySummary(appCtx, "+7.0s")
                }

                val sleepMs = (450L - (SystemClock.elapsedRealtime() - loopStart)).coerceAtLeast(50L)
                val remaining = (endMono - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (remaining > 0L && !isCancelled()) {
                    if (!sleepInterruptible(minOf(sleepMs, remaining))) break
                }
            }

            if (isCancelled()) {
                return Result.failure(CancellationException("信号抓手已中止"))
            }

            runCatching { onTickRemainingSec(0) }

            // 4) 结束时一次性拉取 10 秒窗口定向过滤 logcat
            val logLines = if (isCancelled()) emptyList() else collectFilteredLogcatSince(logcatSince)
            if (isCancelled()) {
                return Result.failure(CancellationException("信号抓手已中止"))
            }

            val report = BurstSessionReport(
                mode = mode,
                startedAtText = startedAtText,
                durationMs = (SystemClock.elapsedRealtime() - startMono).coerceAtLeast(0L),
                vhalPolledCount = vhalTargets.size,
                adaptCheckedCount = adaptTargets.size,
                changes = timeline.toList(),
                topTaskSnapshots = topSnapshots.toList(),
                filteredLogcatLines = logLines,
                notes = notes.toList(),
            )
            reports.add(report)
            while (reports.size > MAX_STORED_REPORTS) {
                reports.removeAt(0)
            }
            return Result.success(report)
        } catch (err: Throwable) {
            return Result.failure(err)
        } finally {
            // 严守车机零残留红线：结束或 STRMODE 中止后立刻杀子进程、解绑回调并关闭全部底层连接
            runCatching { activeSubprocess.getAndSet(null)?.destroyForcibly() }
            runCatching {
                val fn = adaptFuncObj
                val w = adaptWatcherObj
                if (fn != null && w != null) {
                    val unreg = fn.javaClass.methods.firstOrNull {
                        it.name == "unregisterFunctionValueWatcher" && it.parameterCount == 1
                    }
                    unreg?.invoke(fn, w)
                }
            }
            runCatching { adaptCarObj?.javaClass?.getMethod("disconnect")?.invoke(adaptCarObj) }
            runCatching { vhalBackend?.close() }
            activeWorkerThread.set(null)
            // 清除当前线程残留中断位，避免污染 Dispatchers.IO 线程池复用线程
            Thread.interrupted()
            running.set(false)
        }
    }

    /**
     * 纯函数封装：过滤不可读与高频噪声属性，并保证 0x21xxxxxx 吉利/亿咖通厂商私有段优先进入高频监控表。
     */
    internal fun prioritizeVhalDescriptors(properties: List<PropertyDescriptor>): List<PropertyDescriptor> {
        val vendor = ArrayList<PropertyDescriptor>()
        val standard = ArrayList<PropertyDescriptor>()
        for (desc in properties) {
            if (!desc.readable) continue
            val pid = desc.propertyId
            // 排除高频噪声（车速 0x11600207、转角 0x11600209、OBD 帧）以把预算留给控制属性
            if (pid == 0x11600207 || pid == 0x11600209 || pid == 0x11E00D00) continue
            val isVendor = (pid ushr 24) == 0x21
            val vhalType = pid and 0x00FF0000
            val isIntOrBool = vhalType == 0x00400000 || vhalType == 0x00200000
            if (isVendor) {
                vendor += desc
            } else if (isIntOrBool) {
                standard += desc
            }
        }
        return vendor + standard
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

    private fun sleepInterruptible(ms: Long): Boolean {
        if (ms <= 0L) return !isCancelled()
        return try {
            Thread.sleep(ms)
            !isCancelled()
        } catch (_: InterruptedException) {
            cancelRequested.set(true)
            false
        }
    }

    private fun registerAdaptWatcherCompat(
        fn: Any,
        candidateIds: IntArray,
        startMono: Long,
        timeline: CopyOnWriteArrayList<TimelineChange>,
    ): Pair<Any?, String> = runCatching {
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
                    if (!cancelRequested.get() && timeline.size < MAX_TIMELINE_CHANGES) {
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

        val methods = fn.javaClass.methods.filter { it.name == "registerFunctionValueWatcher" }
        // 1) 优先兼容亿咖通两参批量重载：registerFunctionValueWatcher(int[], IFunctionValueWatcher)
        val batchMethod = methods.firstOrNull { m ->
            m.parameterCount == 2 &&
                ((m.parameterTypes[0] == IntArray::class.java && m.parameterTypes[1].isAssignableFrom(watcherIface)) ||
                    (m.parameterTypes[1] == IntArray::class.java && m.parameterTypes[0].isAssignableFrom(watcherIface)))
        }
        if (batchMethod != null && candidateIds.isNotEmpty()) {
            val ok = runCatching {
                if (batchMethod.parameterTypes[0] == IntArray::class.java) {
                    batchMethod.invoke(fn, candidateIds, proxy)
                } else {
                    batchMethod.invoke(fn, proxy, candidateIds)
                }
                true
            }.getOrDefault(false)
            if (ok) {
                return@runCatching proxy to "AdaptAPI 实时回调已注册(int[] ${candidateIds.size} 项)"
            }
        }

        // 2) 兼容两参单项重载：registerFunctionValueWatcher(int, IFunctionValueWatcher) / (watcher, int)
        val singleIntMethod = methods.firstOrNull { m ->
            m.parameterCount == 2 &&
                ((m.parameterTypes[0] == Int::class.javaPrimitiveType && m.parameterTypes[1].isAssignableFrom(watcherIface)) ||
                    (m.parameterTypes[1] == Int::class.javaPrimitiveType && m.parameterTypes[0].isAssignableFrom(watcherIface)))
        }
        if (singleIntMethod != null && candidateIds.isNotEmpty()) {
            var count = 0
            for (fid in candidateIds.take(MAX_ADAPT_SINGLE_WATCH_IDS)) {
                if (isCancelled()) break
                val ok = runCatching {
                    if (singleIntMethod.parameterTypes[0] == Int::class.javaPrimitiveType) {
                        singleIntMethod.invoke(fn, fid, proxy)
                    } else {
                        singleIntMethod.invoke(fn, proxy, fid)
                    }
                    true
                }.getOrDefault(false)
                if (ok) count++
            }
            if (count > 0) {
                return@runCatching proxy to "AdaptAPI 实时回调已注册(单项 $count 项)"
            }
        }

        // 3) 兼容单参全局重载：registerFunctionValueWatcher(IFunctionValueWatcher)
        val oneArgMethod = methods.firstOrNull { m ->
            m.parameterCount == 1 && m.parameterTypes[0].isAssignableFrom(watcherIface)
        }
        if (oneArgMethod != null) {
            val ok = runCatching {
                oneArgMethod.invoke(fn, proxy)
                true
            }.getOrDefault(false)
            if (ok) {
                return@runCatching proxy to "AdaptAPI 实时回调已注册(全局)"
            }
        }

        null to "AdaptAPI 实时回调未匹配到可用注册签名(已降级为轮询)"
    }.getOrElse { err ->
        null to "AdaptAPI 回调注册跳过:${LogSanitizer.sanitize(err.message)}"
    }

    private fun collectFilteredLogcatSince(sinceTimestamp: String): List<String> = runCatching {
        if (isCancelled()) return@runCatching emptyList()
        val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-T", sinceTimestamp)
            .redirectErrorStream(true)
            .start()
        activeSubprocess.set(proc)
        val lines = CopyOnWriteArrayList<String>()
        val readerThread = Thread(
            {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { seq ->
                        lines.addAll(filterLogcatLines(seq, MAX_LOGCAT_LINES))
                    }
                }
            },
            "xingrui-burst-logcat-reader",
        ).apply { isDaemon = true }
        try {
            readerThread.start()
            proc.waitFor(2_000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            cancelRequested.set(true)
        } finally {
            if (proc.isAlive) proc.destroyForcibly()
            activeSubprocess.compareAndSet(proc, null)
            runCatching { proc.inputStream.close() }
            runCatching { readerThread.join(250L) }
        }
        lines.toList()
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
        if (!isCancelled()) {
            runCatching {
                val proc = ProcessBuilder("dumpsys", "activity", "top")
                    .redirectErrorStream(true)
                    .start()
                activeSubprocess.set(proc)
                val topHits = CopyOnWriteArrayList<String>()
                val t = Thread(
                    {
                        runCatching {
                            BufferedReader(InputStreamReader(proc.inputStream)).useLines { seq ->
                                seq.filter { it.contains("ACTIVITY ") || it.contains("TASK ") }
                                    .take(6)
                                    .forEach { topHits += it.trim().take(160) }
                            }
                        }
                    },
                    "xingrui-burst-top-reader",
                ).apply { isDaemon = true }
                try {
                    t.start()
                    proc.waitFor(800L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    cancelRequested.set(true)
                } finally {
                    if (proc.isAlive) proc.destroyForcibly()
                    activeSubprocess.compareAndSet(proc, null)
                    runCatching { proc.inputStream.close() }
                    runCatching { t.join(200L) }
                }
                val snap = topHits.toList()
                if (snap.isNotEmpty()) parts += "dumpsys=[${snap.joinToString(" | ")}]"
            }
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
        val v3 = runCatching { getIntZoneM?.invoke(fn, id, Int.MIN_VALUE) }.getOrNull()
        if (v3 is Number && v3.toInt() != Int.MIN_VALUE) return v3.toString()
        return null
    }

    private fun connectAdaptCarSync(car: Any, timeoutMs: Long) {
        val connected = runCatching {
            car.javaClass.getMethod("isConnected").invoke(car) as? Boolean
        }.getOrDefault(false)
        if (connected == true || isCancelled()) return
        val latch = CountDownLatch(1)
        var registeredWatcher: Any? = null
        var watcherIface: Class<*>? = null
        try {
            runCatching {
                val iface = Class.forName(ObfuscatedVault.ecarxWatcherClass)
                watcherIface = iface
                val proxy = Proxy.newProxyInstance(
                    iface.classLoader,
                    arrayOf(iface),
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
                car.javaClass.getMethod("registerConnectWatcher", iface).invoke(car, proxy)
                registeredWatcher = proxy
            }
            if (!isCancelled()) {
                runCatching { car.javaClass.getMethod("connect").invoke(car) }
                try {
                    latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    cancelRequested.set(true)
                }
            }
        } finally {
            val w = registeredWatcher
            val iface = watcherIface
            if (w != null && iface != null) {
                runCatching {
                    val unreg = car.javaClass.methods.firstOrNull {
                        it.name == "unregisterConnectWatcher" && it.parameterCount == 1
                    }
                    unreg?.invoke(car, w)
                }
            }
        }
    }

    private fun invokeFirstNoArg(target: Any, names: List<String>): Any? {
        for (name in names) {
            val res = runCatching { target.javaClass.getMethod(name).invoke(target) }.getOrNull()
            if (res != null) return res
        }
        return null
    }
}
