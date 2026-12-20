package com.shilapi.xcertplay.vehicle.profile

import com.shilapi.xcertplay.transport.Iap2VehicleStatus
import com.shilapi.xcertplay.transport.VehicleSpeedReading
import com.shilapi.xcertplay.transport.VehicleSpeedSource
import com.shilapi.xcertplay.transport.VehicleStatusProvider
import com.shilapi.xcertplay.transport.VehicleStatusSnapshot
import com.shilapi.xcertplay.vehicle.VehicleDataConfig
import com.shilapi.xcertplay.vehicle.VehicleDataFeature
import com.shilapi.xcertplay.vehicle.VehicleGear
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import java.util.concurrent.Executors

/**
 * 零 200ms 轮询的声明式车辆信号引擎：
 * - 正常运行时完全由 VHAL 事件回调 + 死区过滤驱动（ON_CHANGE 0Hz / 连续 ≤10Hz），异步连接就绪后自动补注册；
 * - ON_CHANGE 属性（如档位）在连接存活期内不会因 30s 未变化而被误判过期，CONTINUOUS / requiresEventTime 继续严校时效；
 * - 保留 internal fun tick() 供确定性单元测试与单次诊断快照使用。
 */
class VehicleProfileEngine(
    private val backend: VehiclePropertyBackend,
    val profile: VehicleProfile,
    private val config: VehicleDataConfig,
    private val now: () -> Long,
    private val deviceSdk: Int,
    private val servicePresent: (String) -> Boolean,
    private val diagnostic: Boolean = false,
) : VehicleStatusProvider, VehicleSpeedSource {
    data class SignalState(
        val signal: ProfileSignal,
        val raw: RawPropertySample? = null,
        val normalized: NormalizedField = NormalizedField(reason = "WAITING"),
    )

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vehicle-profile-event").apply { isDaemon = true }
    }
    private val ready = Object()
    private val deadband = VhalDeadbandFilter()
    private val registeredPropertyIds = mutableSetOf<Int>()
    private val stateLock = Any()

    @Volatile private var closed = false
    @Volatile private var started = false
    @Volatile private var speedRequested = false
    @Volatile var subscriptionActive = false
        private set
    @Volatile var catalog = PropertyCatalog(emptyList(), "Waiting for service")
        private set
    @Volatile var states: Map<String, SignalState> = profile.signals.associate { it.id to SignalState(it) }
        private set
    @Volatile private var preflightUntil = 0L
    private var discoveryAt = Long.MIN_VALUE
    private var diagnosticUntil = 0L
    private val denied = mutableSetOf<String>()
    private val readAt = mutableMapOf<String, Long>()

    private val connectionListener: (Boolean) -> Unit = { connected ->
        if (!closed) {
            submitAsync {
                if (connected) {
                    tick()
                    syncCallbacks()
                } else {
                    clearStatesDisconnected()
                }
            }
        }
    }

    val availabilityReason get() = backend.availabilityReason

    private fun enabled(target: CarPlayTarget) =
        target in profile.carplay && config.isEnabled(target.feature)

    private fun wanted(target: CarPlayTarget) = when (target.feature) {
        VehicleDataFeature.WHEEL_SPEED -> speedRequested
        else -> subscriptionActive || now() < preflightUntil
    }

    fun start(): Boolean {
        if (closed) return false
        if (started) return true
        if (!diagnostic && profile.carplay.keys.none { enabled(it) }) return false
        backend.addConnectionListener(connectionListener)
        if (!backend.connect()) {
            backend.removeConnectionListener(connectionListener)
            return false
        }
        started = true
        preflightUntil = now() + 2_000L
        diagnosticUntil = now() + 600_000L
        submitAsync {
            tick()
            syncCallbacks()
        }
        return true
    }

    private fun descriptor(key: PropertyKey) =
        catalog.properties.firstOrNull { it.propertyId == key.propertyId && key.areaId in it.areas }

    fun matchReason(): String? {
        if (profile.androidSdk != null && profile.androidSdk != deviceSdk) return "DEVICE_SDK_MISMATCH"
        if (profile.servicePackage != null && !servicePresent(profile.servicePackage)) return "SERVICE_PACKAGE_MISMATCH"
        if (profile.requires.any { key ->
                descriptor(key)?.let { d ->
                    d.type != PropertyType.of(key.propertyId)?.name || !d.readable
                } != false
            }
        ) {
            return "REQUIRED_CONFIG_MISSING_OR_INACCESSIBLE"
        }
        return null
    }

    private fun desiredSignalIds(time: Long): Set<String> =
        if (diagnostic && time < diagnosticUntil) {
            profile.signals.map { it.id }.toSet()
        } else {
            profile.carplay.filterKeys { enabled(it) && wanted(it) }.values.toSet()
        }

    private fun syncCallbacks() {
        if (closed || !backend.supportsCallbacks || !backend.isConnected) return
        val desiredIds = desiredSignalIds(now())
        val desiredSignals = profile.signals.filter { it.id in desiredIds && it.id !in denied }
        val desiredProps = desiredSignals.map { it.key.propertyId }.toSet()

        val toRemove: List<Int>
        val toAdd: List<Int>
        synchronized(registeredPropertyIds) {
            toRemove = registeredPropertyIds.filter { it !in desiredProps }
            toAdd = desiredProps.filter { it !in registeredPropertyIds }
            toRemove.forEach { registeredPropertyIds.remove(it) }
            toAdd.forEach { registeredPropertyIds.add(it) }
        }
        toRemove.forEach { backend.unregisterCallback(it) }

        toAdd.forEach { propId ->
            val propSignals = desiredSignals.filter { it.key.propertyId == propId }
            val desc = catalog.properties.firstOrNull { it.propertyId == propId }
            val changeMode = desc?.changeMode ?: VhalDeadbandFilter.CHANGE_MODE_ONCHANGE
            val rule = deadband.ruleFor(propId, changeMode, desc?.maximumRateHz)
            backend.registerCallback(
                propertyId = propId,
                rateHz = rule.rateHz,
                onSample = { sample -> onPropertyCallbackSample(sample, propSignals, rule) },
            )
        }
    }

    private fun onPropertyCallbackSample(
        sample: RawPropertySample,
        candidates: List<ProfileSignal>,
        rule: VhalDeadbandFilter.Rule,
    ) {
        if (closed) return
        val matching = candidates.filter { it.key == sample.key }
        if (matching.isEmpty()) return
        val time = now()
        if (!deadband.shouldEmit(sample.key.propertyId, sample.key.areaId, sample.value, sample.status, time, rule)) {
            return
        }
        synchronized(stateLock) {
            val next = states.toMutableMap()
            matching.forEach { signal ->
                next[signal.id] = evaluateSample(signal, sample)
            }
            states = next.toMap()
        }
        synchronized(ready) { ready.notifyAll() }
    }

    private fun clearStatesDisconnected() {
        synchronized(stateLock) {
            states = profile.signals.associate {
                it.id to SignalState(
                    it,
                    normalized = NormalizedField(reason = backend.availabilityReason ?: "DISCONNECTED"),
                )
            }
        }
        synchronized(ready) { ready.notifyAll() }
    }

    /** Exposed for deterministic read-plan/lifecycle tests and one-shot initial/diagnostic reads. */
    internal fun tick() {
        val time = now()
        if (!backend.isConnected) {
            clearStatesDisconnected()
            return
        }
        if (discoveryAt == Long.MIN_VALUE || (catalog.properties.isEmpty() && time - discoveryAt >= 1_000L)) {
            catalog = backend.discoverProperties()
            discoveryAt = time
        }
        val desired = desiredSignalIds(time)
        val ordered = profile.signals.sortedWith(
            compareBy<ProfileSignal> { readAt[it.id] ?: Long.MIN_VALUE }
                .thenBy { if (it.target != null) 0 else 1 },
        )
        var reads = 0
        val updates = LinkedHashMap<String, SignalState>()
        ordered.filter { it.id in desired }.forEach { signal ->
            val d = descriptor(signal.key)
            val rateInterval = d?.maximumRateHz?.takeIf { it.isFinite() && it > 0 }
                ?.let { kotlin.math.ceil(1000.0 / it).toLong() } ?: 0L
            if (signal.id in denied ||
                reads >= 4 ||
                readAt[signal.id]?.let { time - it < maxOf(signal.pollMillis, rateInterval) } == true
            ) {
                return@forEach
            }
            readAt[signal.id] = time
            val reason = when {
                d == null -> "CONFIG_MISSING_OR_INACCESSIBLE"
                !d.readable -> "CONFIG_NOT_READABLE"
                d.type != signal.type.name -> "CONFIG_TYPE_MISMATCH"
                else -> null
            }
            if (reason != null) {
                updates[signal.id] = SignalState(signal, normalized = NormalizedField(reason = reason))
                return@forEach
            }
            reads++
            updates[signal.id] = try {
                val sample = backend.readRaw(signal.key)
                evaluateSample(signal, sample)
            } catch (e: Exception) {
                if (e is SecurityException) denied.add(signal.id)
                SignalState(
                    signal,
                    normalized = NormalizedField(
                        reason = if (e is SecurityException) "PERMISSION_DENIED" else "READ_ERROR:${e.javaClass.simpleName}",
                    ),
                )
            }
        }
        if (updates.isNotEmpty()) {
            synchronized(stateLock) {
                val next = states.toMutableMap()
                next.putAll(updates)
                states = next.toMap()
            }
        }
        synchronized(ready) { ready.notifyAll() }
    }

    private fun evaluateSample(signal: ProfileSignal, sample: RawPropertySample?): SignalState = when {
        sample == null -> SignalState(signal, normalized = NormalizedField(reason = "EMPTY_GETTER"))
        sample.key != signal.key -> SignalState(signal, normalized = NormalizedField(reason = "RESPONSE_ID_AREA_MISMATCH"))
        sample.value == null -> SignalState(
            signal,
            sample,
            NormalizedField(reason = if (sample.status == 0) "EMPTY_GETTER" else "PROPERTY_STATUS_${sample.status}"),
        )
        sample.status != 0 && !signal.ignoreStatus -> SignalState(
            signal,
            sample,
            NormalizedField(reason = "PROPERTY_STATUS_${sample.status}"),
        )
        else -> {
            val normalized = VehicleNormalizer.normalize(signal, sample.value)
            val labelled = if (sample.status != 0 && normalized.reason == null) {
                normalized.copy(reason = "ACCEPTED_STATUS_${sample.status}")
            } else {
                normalized
            }
            SignalState(signal, sample, labelled)
        }
    }

    fun current(id: String?): NormalizedField {
        if (closed || !backend.isConnected) return NormalizedField(reason = "DISCONNECTED")
        val state = states[id] ?: return NormalizedField(reason = "NO_FIELD")
        val raw = state.raw ?: return state.normalized
        val desc = descriptor(state.signal.key)
        val isOnChange = desc?.changeMode == VhalDeadbandFilter.CHANGE_MODE_ONCHANGE
        val needsEventTime = desc?.changeMode == VhalDeadbandFilter.CHANGE_MODE_CONTINUOUS ||
            state.signal.target?.requiresEventTime == true
        // ON_CHANGE 属性（例如高速巡航一直处于 D 档）在连接存活期内不过期，防止无轮询时 30s 误判失效。
        if (isOnChange && !needsEventTime) {
            return state.normalized
        }
        val limit = state.signal.maxAgeMillis
        val eventAge = raw.eventMillis?.let { now() - it }
        if (now() - raw.observedMillis !in 0..limit ||
            (needsEventTime && (eventAge == null || eventAge !in 0..limit))
        ) {
            return NormalizedField(reason = "STALE_OR_MISSING_EVENT_TIME")
        }
        return state.normalized
    }

    fun value(target: CarPlayTarget): NormalizedField {
        matchReason()?.let { return NormalizedField(reason = it) }
        if (!enabled(target)) return NormalizedField(reason = "DISABLED")
        return current(profile.carplay[target])
    }

    override fun snapshot(): VehicleStatusSnapshot? {
        if (closed || diagnostic) return null
        return CarPlayTarget.snapshot(::value).takeIf { Iap2VehicleStatus.capabilities(it).isNotEmpty() }
    }

    override fun latestSpeed(): VehicleSpeedReading? {
        if (closed || diagnostic) return null
        val speed = value(CarPlayTarget.WHEEL_SPEED).number ?: return null
        val gear = value(CarPlayTarget.GEAR).token ?: return null
        val signal = profile.signal(CarPlayTarget.WHEEL_SPEED) ?: return null
        val magnitude = VehicleNormalizer.wheelMagnitude(speed, signal.direction ?: return null, gear) ?: return null
        val timestamp = states[signal.id]?.raw?.eventMillis ?: return null
        return VehicleSpeedReading(
            timestamp,
            magnitude,
            when (gear) {
                "P" -> VehicleGear.PARK
                "R" -> VehicleGear.REVERSE
                "N" -> VehicleGear.NEUTRAL
                "D" -> VehicleGear.DRIVE
                else -> return null
            },
        )
    }

    private fun submitAsync(task: () -> Unit) {
        if (closed) return
        runCatching { worker.execute(task) }
    }

    private fun <T> await(timeout: Long, getter: () -> T?): T? {
        if (started && !closed) {
            submitAsync {
                tick()
                syncCallbacks()
            }
        }
        val deadline = System.nanoTime() + timeout.coerceIn(0, 5_000) * 1_000_000L
        synchronized(ready) {
            while (!closed && getter() == null) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) break
                ready.wait(remaining)
            }
        }
        return getter()
    }

    override fun awaitSnapshot(timeoutMillis: Long): VehicleStatusSnapshot? {
        preflightUntil = now() + timeoutMillis.coerceIn(0, 5_000)
        return await(timeoutMillis, ::snapshot).also { preflightUntil = 0 }
    }

    override fun awaitSpeed(timeoutMillis: Long): VehicleSpeedReading? {
        val old = speedRequested
        requestSpeed(true)
        return await(timeoutMillis, ::latestSpeed).also {
            speedRequested = old
            if (started && !closed) submitAsync { syncCallbacks() }
        }
    }

    override fun requestSpeed(enabled: Boolean) {
        speedRequested = enabled && !closed
        if (started && !closed) {
            submitAsync {
                if (speedRequested) tick()
                syncCallbacks()
            }
        }
    }

    override fun onSubscriptionChanged(active: Boolean) {
        subscriptionActive = active
        if (!active) preflightUntil = 0
        if (started && !closed) {
            submitAsync {
                if (active) tick()
                syncCallbacks()
            }
        }
    }

    override fun close() {
        closed = true
        subscriptionActive = false
        speedRequested = false
        backend.removeConnectionListener(connectionListener)
        val ids = synchronized(registeredPropertyIds) {
            registeredPropertyIds.toList().also { registeredPropertyIds.clear() }
        }
        ids.forEach { runCatching { backend.unregisterCallback(it) } }
        deadband.clear()
        worker.shutdownNow()
        backend.close()
        synchronized(ready) { ready.notifyAll() }
    }
}
