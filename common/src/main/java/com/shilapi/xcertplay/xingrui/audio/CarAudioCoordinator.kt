package com.shilapi.xcertplay.xingrui.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.Closeable
import java.util.Locale

/**
 * 25 款吉利星瑞座舱音频协调器：
 * 1) CAR_AUDIO_BUS 导航 / 媒体 / 主驾警示音区查询与 AudioTrack 硬件总线绑定；
 * 2) 倒车自动压音成对状态快照复位：挂 R 档（gear == 2）且车速 > 0.1f 时记录原媒体音量 V_prev，
 *    若 V_prev > 8 则单次调低至 8，退出 R 档无条件恢复 V_prev；
 * 3) 通话自动降空调风噪成对状态快照复位：通话激活时记录原空调风量 F_prev，
 *    若 F_prev >= 3 则单次降至 2 档，挂断或蓝牙断开后无条件恢复 F_prev；
 * 4) 全部车控/音量写操作强制 >= 300ms 防抖与单次跃迁触发，杜绝后台循环刷写 CAN 总线。
 */
class CarAudioCoordinator(
    private val volumeBackend: VolumeControlBackend? = null,
    private val hvacFanBackend: HvacFanControlBackend? = null,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val scheduleDelayed: ((delayMs: Long, task: () -> Unit) -> Unit)? = null,
) : Closeable {

    enum class AudioZoneRole {
        MEDIA,
        NAVIGATION,
        DRIVER_ALERT,
        VOICE_CALL,
    }

    data class AudioBusDescriptor(
        val id: Int,
        val type: Int,
        val address: String,
        val productName: String,
        val sampleRates: IntArray = intArrayOf(48_000),
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioBusDescriptor) return false
            return id == other.id &&
                type == other.type &&
                address == other.address &&
                productName == other.productName &&
                sampleRates.contentEquals(other.sampleRates)
        }

        override fun hashCode(): Int {
            var result = id
            result = 31 * result + type
            result = 31 * result + address.hashCode()
            result = 31 * result + productName.hashCode()
            result = 31 * result + sampleRates.contentHashCode()
            return result
        }
    }

    data class AudioBusBindings(
        val mediaBus: AudioBusDescriptor?,
        val navigationBus: AudioBusDescriptor?,
        val driverAlertBus: AudioBusDescriptor?,
        val voiceCallBus: AudioBusDescriptor?,
        val allBusDevices: List<AudioBusDescriptor>,
    ) {
        fun busFor(role: AudioZoneRole): AudioBusDescriptor? = when (role) {
            AudioZoneRole.MEDIA -> mediaBus
            AudioZoneRole.NAVIGATION -> navigationBus
            AudioZoneRole.DRIVER_ALERT -> driverAlertBus ?: navigationBus
            AudioZoneRole.VOICE_CALL -> voiceCallBus ?: driverAlertBus
        }
    }

    interface VolumeControlBackend {
        fun getMediaVolume(): Int?
        fun setMediaVolume(volume: Int): Boolean
        fun maxMediaVolume(): Int = DEFAULT_MAX_MEDIA_VOLUME
    }

    interface HvacFanControlBackend {
        fun getFanSpeed(): Int?
        fun setFanSpeed(level: Int): Boolean
        fun setFanSpeed(level: Int, urgentReset: Boolean): Boolean = setFanSpeed(level)
        val minFanLevel: Int get() = DEFAULT_MIN_FAN_LEVEL
        val maxFanLevel: Int get() = DEFAULT_MAX_FAN_LEVEL
    }

    data class CoordinatorSnapshot(
        val reverseDuckActive: Boolean,
        val reverseSavedVolume: Int?,
        val pendingVolumeRestore: Int?,
        val callFanReducedActive: Boolean,
        val callSavedFanLevel: Int?,
        val pendingFanRestore: Int?,
    )

    private val lock = Any()

    @Volatile
    var reverseDuckEnabled: Boolean = true

    @Volatile
    var callFanReduceEnabled: Boolean = true

    private var closed = false

    // 倒车自动压音成对状态
    private var reverseDuckActive = false
    private var reverseEvaluatedInCurrentR = false
    private var reverseSavedVolume: Int? = null
    private var pendingVolumeRestore: Int? = null
    private var lastVolumeWriteMs: Long = Long.MIN_VALUE / 4

    // 通话降空调风噪成对状态
    private var callActive = false
    private var callFanReducedActive = false
    private var callEvaluatedInCurrentCall = false
    private var callSavedFanLevel: Int? = null
    private var pendingFanRestore: Int? = null
    private var pendingCallFanReduce = false
    private var lastFanWriteMs: Long = Long.MIN_VALUE / 4

    fun snapshot(): CoordinatorSnapshot = synchronized(lock) {
        CoordinatorSnapshot(
            reverseDuckActive = reverseDuckActive,
            reverseSavedVolume = reverseSavedVolume,
            pendingVolumeRestore = pendingVolumeRestore,
            callFanReducedActive = callFanReducedActive,
            callSavedFanLevel = callSavedFanLevel,
            pendingFanRestore = pendingFanRestore,
        )
    }

    /**
     * 挡位与车速状态跃迁回调：
     * - 挂 R 档（gear == 2）且车速 > 0.1f：记录原媒体音量 V_prev，若 V_prev > 8 则单次调低至 8；
     * - 退出 R 档（gear != 2）：无条件恢复 V_prev（受 >= 300ms 防抖保护，若距上次写不足 300ms 则挂起必达恢复）。
     */
    fun onVehicleStateChanged(
        gear: Int,
        speedMps: Float,
        nowMs: Long = clockMs(),
    ) {
        var delayedRestoreDelay: Long? = null
        synchronized(lock) {
            if (closed) return
            flushPendingLocked(nowMs)

            if (gear != GEAR_REVERSE) {
                reverseEvaluatedInCurrentR = false
                if (reverseDuckActive) {
                    val vPrev = reverseSavedVolume
                    reverseDuckActive = false
                    reverseSavedVolume = null
                    if (vPrev != null) {
                        delayedRestoreDelay = applyOrDeferVolumeRestoreLocked(vPrev, nowMs)
                    }
                }
                return@synchronized
            }

            // 当前处于 R 档
            if (!reverseDuckEnabled || reverseDuckActive || reverseEvaluatedInCurrentR) {
                return@synchronized
            }
            if (!speedMps.isFinite() || speedMps <= REVERSE_SPEED_THRESHOLD_MPS) {
                return@synchronized
            }
            val backend = volumeBackend ?: return@synchronized
            if (!canWrite(lastVolumeWriteMs, nowMs)) {
                return@synchronized
            }

            // 取消任何尚未发出的旧恢复任务，防止旧恢复覆盖新一轮倒车压音
            pendingVolumeRestore = null
            val currentVol = backend.getMediaVolume() ?: return@synchronized
            reverseEvaluatedInCurrentR = true
            if (currentVol > REVERSE_DUCK_TARGET_VOLUME) {
                val target = REVERSE_DUCK_TARGET_VOLUME.coerceIn(0, backend.maxMediaVolume())
                val ok = runCatching { backend.setMediaVolume(target) }.getOrDefault(false)
                if (ok) {
                    lastVolumeWriteMs = nowMs
                    reverseSavedVolume = currentVol
                    reverseDuckActive = true
                    logInfo("reverse duck applied: V_prev=$currentVol -> $target")
                }
            }
        }
        delayedRestoreDelay?.let { delay ->
            scheduleDelayed?.invoke(delay) { flushPendingRestores() }
        }
    }

    /**
     * 通话状态跃迁回调：
     * - 通话激活：记录原空调风量 F_prev，若 F_prev >= 3 则单次降至 2 档（>= 300ms 防抖）；
     * - 通话挂断：无条件恢复 F_prev（>= 300ms 防抖，防抖窗内自动挂起并在窗满后必达恢复）。
     */
    fun onCallStateChanged(
        inCall: Boolean,
        nowMs: Long = clockMs(),
    ) {
        var delayedTaskMs: Long? = null
        synchronized(lock) {
            if (closed) return
            flushPendingLocked(nowMs)
            callActive = inCall

            if (!inCall) {
                callEvaluatedInCurrentCall = false
                pendingCallFanReduce = false
                if (callFanReducedActive) {
                    val fPrev = callSavedFanLevel
                    callFanReducedActive = false
                    callSavedFanLevel = null
                    if (fPrev != null) {
                        delayedTaskMs = applyOrDeferFanRestoreLocked(fPrev, nowMs)
                    }
                }
                return@synchronized
            }

            // 通话已激活
            if (!callFanReduceEnabled || callFanReducedActive || callEvaluatedInCurrentCall) {
                return@synchronized
            }
            if (!canWrite(lastFanWriteMs, nowMs)) {
                pendingCallFanReduce = true
                delayedTaskMs = remainingDebounceMs(lastFanWriteMs, nowMs)
                return@synchronized
            }
            applyCallFanReduceLocked(nowMs)
        }
        delayedTaskMs?.let { delay ->
            scheduleDelayed?.invoke(delay) { flushPendingRestores() }
        }
    }

    /** 刷新因 >= 300ms 防抖而暂挂的音量/空调风量复位或降风请求。 */
    fun flushPendingRestores(nowMs: Long = clockMs()): Boolean = synchronized(lock) {
        if (closed) return false
        flushPendingLocked(nowMs)
    }

    /**
     * 熄火 STRMODE 或「一键彻底退出并归还原车」前无条件归还全部未复位快照，
     * 避免车机休眠或退出后残留被压低的音量或空调风量。
     */
    fun restoreAllSnapshotsForShutdown(nowMs: Long = clockMs()) {
        synchronized(lock) {
            val volToRestore = when {
                reverseDuckActive && reverseSavedVolume != null -> reverseSavedVolume
                pendingVolumeRestore != null -> pendingVolumeRestore
                else -> null
            }
            reverseDuckActive = false
            reverseEvaluatedInCurrentR = false
            reverseSavedVolume = null
            pendingVolumeRestore = null
            val volBackend = volumeBackend
            if (volToRestore != null && volBackend != null) {
                val clamped = volToRestore.coerceIn(0, volBackend.maxMediaVolume())
                runCatching { volBackend.setMediaVolume(clamped) }
                lastVolumeWriteMs = nowMs
                logInfo("shutdown restored media volume=$clamped")
            }

            val fanToRestore = when {
                callFanReducedActive && callSavedFanLevel != null -> callSavedFanLevel
                pendingFanRestore != null -> pendingFanRestore
                else -> null
            }
            callActive = false
            callFanReducedActive = false
            callEvaluatedInCurrentCall = false
            callSavedFanLevel = null
            pendingFanRestore = null
            pendingCallFanReduce = false
            val fanBackend = hvacFanBackend
            if (fanToRestore != null && fanBackend != null) {
                val clamped = fanToRestore.coerceIn(fanBackend.minFanLevel, fanBackend.maxFanLevel)
                runCatching { fanBackend.setFanSpeed(clamped, urgentReset = true) }
                lastFanWriteMs = nowMs
                logInfo("shutdown restored HVAC fan=$clamped")
            }
        }
    }

    override fun close() {
        restoreAllSnapshotsForShutdown()
        synchronized(lock) {
            closed = true
        }
    }

    private fun applyCallFanReduceLocked(nowMs: Long) {
        val backend = hvacFanBackend ?: return
        pendingFanRestore = null
        val currentFan = backend.getFanSpeed() ?: return
        callEvaluatedInCurrentCall = true
        pendingCallFanReduce = false
        if (currentFan >= CALL_FAN_TRIGGER_MIN_LEVEL) {
            val target = CALL_FAN_TARGET_LEVEL.coerceIn(backend.minFanLevel, backend.maxFanLevel)
            val ok = runCatching { backend.setFanSpeed(target) }.getOrDefault(false)
            if (ok) {
                lastFanWriteMs = nowMs
                callSavedFanLevel = currentFan
                callFanReducedActive = true
                logInfo("call HVAC fan reduce applied: F_prev=$currentFan -> $target")
            }
        }
    }

    private fun applyOrDeferVolumeRestoreLocked(vPrev: Int, nowMs: Long): Long? {
        val backend = volumeBackend ?: return null
        val clamped = vPrev.coerceIn(0, backend.maxMediaVolume())
        if (canWrite(lastVolumeWriteMs, nowMs)) {
            val ok = runCatching { backend.setMediaVolume(clamped) }.getOrDefault(false)
            if (ok) {
                lastVolumeWriteMs = nowMs
                pendingVolumeRestore = null
                logInfo("reverse duck restored: V_prev=$clamped")
            } else {
                pendingVolumeRestore = clamped
            }
            return null
        }
        pendingVolumeRestore = clamped
        return remainingDebounceMs(lastVolumeWriteMs, nowMs)
    }

    private fun applyOrDeferFanRestoreLocked(fPrev: Int, nowMs: Long): Long? {
        val backend = hvacFanBackend ?: return null
        val clamped = fPrev.coerceIn(backend.minFanLevel, backend.maxFanLevel)
        if (canWrite(lastFanWriteMs, nowMs)) {
            val ok = runCatching { backend.setFanSpeed(clamped) }.getOrDefault(false)
            if (ok) {
                lastFanWriteMs = nowMs
                pendingFanRestore = null
                logInfo("call HVAC fan restored: F_prev=$clamped")
            } else {
                pendingFanRestore = clamped
            }
            return null
        }
        pendingFanRestore = clamped
        return remainingDebounceMs(lastFanWriteMs, nowMs)
    }

    private fun flushPendingLocked(nowMs: Long): Boolean {
        var flushedAny = false
        val pendingVol = pendingVolumeRestore
        if (pendingVol != null && !reverseDuckActive && canWrite(lastVolumeWriteMs, nowMs)) {
            val backend = volumeBackend
            if (backend != null) {
                val clamped = pendingVol.coerceIn(0, backend.maxMediaVolume())
                val ok = runCatching { backend.setMediaVolume(clamped) }.getOrDefault(false)
                if (ok) {
                    lastVolumeWriteMs = nowMs
                    pendingVolumeRestore = null
                    flushedAny = true
                    logInfo("deferred reverse duck restored: V_prev=$clamped")
                }
            }
        }

        val pendingFan = pendingFanRestore
        if (pendingFan != null && !callFanReducedActive && canWrite(lastFanWriteMs, nowMs)) {
            val backend = hvacFanBackend
            if (backend != null) {
                val clamped = pendingFan.coerceIn(backend.minFanLevel, backend.maxFanLevel)
                val ok = runCatching { backend.setFanSpeed(clamped) }.getOrDefault(false)
                if (ok) {
                    lastFanWriteMs = nowMs
                    pendingFanRestore = null
                    flushedAny = true
                    logInfo("deferred call HVAC fan restored: F_prev=$clamped")
                }
            }
        }

        if (pendingCallFanReduce && callActive && !callFanReducedActive && canWrite(lastFanWriteMs, nowMs)) {
            applyCallFanReduceLocked(nowMs)
            flushedAny = true
        }
        return flushedAny
    }

    private fun canWrite(lastWriteMs: Long, nowMs: Long): Boolean =
        lastWriteMs < 0L || (nowMs - lastWriteMs) >= WRITE_DEBOUNCE_MS

    private fun remainingDebounceMs(lastWriteMs: Long, nowMs: Long): Long {
        if (lastWriteMs < 0L) return 0L
        return (WRITE_DEBOUNCE_MS - (nowMs - lastWriteMs)).coerceAtLeast(1L)
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, LogSanitizer.sanitize(msg)) }
    }

    /** Android 真机 AudioManager 媒体音量读写适配。 */
    class AndroidAudioManagerVolumeBackend(
        private val audioManager: AudioManager,
    ) : VolumeControlBackend {
        override fun getMediaVolume(): Int? = runCatching {
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        }.getOrNull()

        override fun setMediaVolume(volume: Int): Boolean = runCatching {
            val clamped = volume.coerceIn(0, maxMediaVolume())
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            true
        }.getOrDefault(false)

        override fun maxMediaVolume(): Int = runCatching {
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                .coerceIn(1, DEFAULT_MAX_MEDIA_VOLUME)
        }.getOrDefault(DEFAULT_MAX_MEDIA_VOLUME)
    }

    companion object {
        private const val TAG = "xingrui-audio-coord"

        const val GEAR_REVERSE = 2
        const val REVERSE_SPEED_THRESHOLD_MPS = 0.1f
        const val REVERSE_DUCK_TARGET_VOLUME = 8
        const val CALL_FAN_TRIGGER_MIN_LEVEL = 3
        const val CALL_FAN_TARGET_LEVEL = 2
        const val WRITE_DEBOUNCE_MS = 300L
        const val DEFAULT_MAX_MEDIA_VOLUME = 39
        const val DEFAULT_MIN_FAN_LEVEL = 1
        const val DEFAULT_MAX_FAN_LEVEL = 9
        const val AUDIO_DEVICE_TYPE_BUS = 21

        /**
         * 纯 JVM 可测音区解析：优先按 AAOS CAR_AUDIO_BUS address 语义匹配，
         * 当固件未暴露 address（如 E02 IHU623G 实车探针 5 路 48kHz 总线 id=2,5,8,11,14）时，
         * 按总线 id 升序稳定映射到媒体 / 导航 / 主驾警示 / 通话总线。
         */
        fun resolveAudioBusBindings(devices: List<AudioBusDescriptor>): AudioBusBindings {
            val buses = devices
                .filter { it.type == AUDIO_DEVICE_TYPE_BUS }
                .sortedBy { it.id }
            if (buses.isEmpty()) {
                return AudioBusBindings(null, null, null, null, emptyList())
            }

            val mediaByAddr = buses.firstOrNull { matchesAny(it.address, MEDIA_BUS_KEYWORDS) }
            val navByAddr = buses.firstOrNull {
                it.id != mediaByAddr?.id && matchesAny(it.address, NAV_BUS_KEYWORDS)
            }
            val alertByAddr = buses.firstOrNull {
                it.id != mediaByAddr?.id &&
                    it.id != navByAddr?.id &&
                    matchesAny(it.address, ALERT_BUS_KEYWORDS)
            }
            val callByAddr = buses.firstOrNull {
                it.id != mediaByAddr?.id &&
                    it.id != navByAddr?.id &&
                    it.id != alertByAddr?.id &&
                    matchesAny(it.address, CALL_BUS_KEYWORDS)
            }

            val usedIds = mutableSetOf<Int>()
            val media = (mediaByAddr ?: buses.firstOrNull()).also { if (it != null) usedIds.add(it.id) }
            val nav = (navByAddr ?: buses.firstOrNull { it.id !in usedIds } ?: media)
                .also { if (it != null) usedIds.add(it.id) }
            val alert = (alertByAddr ?: buses.firstOrNull { it.id !in usedIds } ?: nav)
                .also { if (it != null) usedIds.add(it.id) }
            val call = (callByAddr ?: buses.firstOrNull { it.id !in usedIds } ?: alert)

            return AudioBusBindings(
                mediaBus = media,
                navigationBus = nav,
                driverAlertBus = alert,
                voiceCallBus = call,
                allBusDevices = buses,
            )
        }

        /** 查询真机 CAR_AUDIO_BUS 输出设备并解析各音区绑定。 */
        fun queryCarAudioBuses(context: Context): AudioBusBindings {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return AudioBusBindings(null, null, null, null, emptyList())
            val outputDevices = runCatching {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrDefault(emptyArray())

            val descriptors = outputDevices.map { dev ->
                AudioBusDescriptor(
                    id = dev.id,
                    type = dev.type,
                    address = runCatching { dev.address.orEmpty() }.getOrDefault(""),
                    productName = runCatching { dev.productName?.toString().orEmpty() }.getOrDefault(""),
                    sampleRates = runCatching { dev.sampleRates }.getOrDefault(IntArray(0)),
                )
            }
            return resolveAudioBusBindings(descriptors)
        }

        /** 将 AudioTrack 优先路由至对应 CAR_AUDIO_BUS 音区总线（实现主驾提示音/导航独立闪避）。 */
        fun bindAudioTrackToZone(
            track: AudioTrack,
            context: Context,
            role: AudioZoneRole,
        ): Boolean {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            val devices = runCatching {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrDefault(emptyArray())
            val descriptors = devices.map { dev ->
                AudioBusDescriptor(
                    id = dev.id,
                    type = dev.type,
                    address = runCatching { dev.address.orEmpty() }.getOrDefault(""),
                    productName = runCatching { dev.productName?.toString().orEmpty() }.getOrDefault(""),
                    sampleRates = runCatching { dev.sampleRates }.getOrDefault(IntArray(0)),
                )
            }
            val targetId = resolveAudioBusBindings(descriptors).busFor(role)?.id ?: return false
            val targetDevice = devices.firstOrNull { it.id == targetId && it.type == AudioDeviceInfo.TYPE_BUS }
                ?: return false
            return runCatching { track.setPreferredDevice(targetDevice) }.getOrDefault(false)
        }

        private val MEDIA_BUS_KEYWORDS = listOf("media", "music", "bus0", "bus_0")
        private val NAV_BUS_KEYWORDS = listOf("nav", "navi", "guidance", "bus1", "bus_1")
        private val ALERT_BUS_KEYWORDS = listOf("alert", "alarm", "driver", "notification", "system", "bus2", "bus_2")
        private val CALL_BUS_KEYWORDS = listOf("call", "voice", "ring", "telephony", "bus3", "bus_3", "bus4", "bus_4")

        private fun matchesAny(raw: String, keywords: List<String>): Boolean {
            if (raw.isBlank()) return false
            val lower = raw.lowercase(Locale.US)
            return keywords.any { lower.contains(it) }
        }
    }
}
