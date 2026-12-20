package com.shilapi.xcertplay.vehicle

import com.shilapi.xcertplay.transport.VehicleStatusProvider
import com.shilapi.xcertplay.transport.VehicleStatusSnapshot
import java.util.concurrent.Executors

/**
 * 零 200ms 轮询的 VHAL 事件回调提供者：
 * - 当底层支持回调时，通过 CarPropertyManager.registerCallback 订阅（ON_CHANGE 0Hz / 连续 ≤10Hz + 死区过滤），
 *   异步连接就绪后自动补注册，取消订阅立即 unregisterCallback，彻底消除 200ms 后台定时唤醒；
 * - 当底层为纯只读测试桩（不支持回调）时，仅在订阅开启或 await 时执行单次按需拉取，零定时循环。
 */
class CarPropertyVehicleProvider(
    private val store: CarPropertyDataStore,
    private val config: VehicleDataConfig,
    private val now: () -> Long,
) : VehicleStatusProvider, com.shilapi.xcertplay.transport.VehicleSpeedSource {
    private val sampleReady = Object()
    private val deadband = VhalDeadbandFilter()
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vehicle-event-bus").apply { isDaemon = true }
    }
    private val activeCallbacks = mutableSetOf<Int>()
    private val primedIds = mutableSetOf<Int>()

    @Volatile private var closed = false
    @Volatile private var started = false
    @Volatile private var speedRequested = false
    @Volatile var subscriptionActive = false
        private set

    private val connectionListener: (Boolean) -> Unit = { connected ->
        if (!closed) {
            if (!connected) {
                synchronized(activeCallbacks) { primedIds.clear() }
            } else {
                submitAsync { syncSubscriptionsAndPrime() }
            }
        }
    }

    val platform: VehiclePlatform get() = store.platform

    override fun onSubscriptionChanged(active: Boolean) {
        subscriptionActive = active
        if (started && !closed) {
            submitAsync { syncSubscriptionsAndPrime() }
        }
    }

    @Synchronized
    fun start(): Boolean {
        if (closed) return false
        if (started) return true
        store.addConnectionListener(connectionListener)
        if (!store.connect()) {
            store.removeConnectionListener(connectionListener)
            return false
        }
        started = true
        submitAsync { syncSubscriptionsAndPrime(preflightStatus = true) }
        return true
    }

    private fun statusPropertyIds(): List<Int> = buildList {
        if (config.platform == VehiclePlatform.STANDARD_ANDROID &&
            config.isEnabled(VehicleDataFeature.OUTSIDE_TEMPERATURE)
        ) {
            add(VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE)
        }
    }

    private fun speedPropertyIds(): List<Int> =
        if (config.isEnabled(VehicleDataFeature.WHEEL_SPEED)) {
            listOf(
                VehicleTelemetrySnapshot.STANDARD_SPEED,
                VehicleTelemetrySnapshot.STANDARD_GEAR,
            )
        } else {
            emptyList()
        }

    private fun desiredPropertyIds(preflightStatus: Boolean = false): Set<Int> {
        val wanted = LinkedHashSet<Int>()
        if (subscriptionActive || preflightStatus) {
            wanted.addAll(statusPropertyIds())
        }
        if (speedRequested) {
            wanted.addAll(speedPropertyIds())
        }
        return wanted
    }

    private fun syncSubscriptionsAndPrime(preflightStatus: Boolean = false) {
        if (closed) return
        val wanted = desiredPropertyIds(preflightStatus)
        val toUnregister: List<Int>
        val toRegister: List<Int>
        val toPrime: List<Int>
        val backendConnected = store.isBackendConnected
        synchronized(activeCallbacks) {
            toUnregister = activeCallbacks.filter { it !in wanted }
            toUnregister.forEach {
                activeCallbacks.remove(it)
                primedIds.remove(it)
            }
            if (backendConnected) {
                toRegister = wanted.filter { it !in activeCallbacks }
                if (store.supportsCallbacks) {
                    toRegister.forEach { activeCallbacks.add(it) }
                }
                toPrime = wanted.filter { it !in primedIds }
                toPrime.forEach { primedIds.add(it) }
            } else {
                toRegister = emptyList()
                toPrime = emptyList()
            }
        }
        toUnregister.forEach { store.unregisterCallback(it) }

        if (toPrime.isNotEmpty() && backendConnected) {
            // 连接就绪后仅对未拉过首帧的属性做单次拉取，随后交由 VHAL 事件回调驱动，零 200ms 轮询。
            store.refresh(
                ids = toPrime,
                onChangeIds = setOf(
                    VehicleTelemetrySnapshot.STANDARD_GEAR,
                    VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE,
                ),
            )
            // 将首帧结果同步喂给死区过滤器建立初始基线
            val snap = store.snapshot()
            toPrime.forEach { propId ->
                val reading = snap.readings[propId] ?: return@forEach
                val rule = ruleForProperty(propId)
                deadband.shouldEmit(propId, 0, reading.value, 0, now(), rule)
            }
        }
        if (store.supportsCallbacks && backendConnected) {
            toRegister.forEach { propId ->
                val isGear = propId == VehicleTelemetrySnapshot.STANDARD_GEAR
                val isTemp = propId == VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE
                val rule = ruleForProperty(propId)
                store.registerCallback(
                    propertyId = propId,
                    rateHz = rule.rateHz,
                    eventDrivenOnChange = isGear || isTemp,
                    shouldAccept = { sample ->
                        deadband.shouldEmit(propId, 0, sample.value, 0, now(), rule)
                    },
                ) {
                    notifySampleReady()
                }
            }
        }
        notifySampleReady()
    }

    private fun ruleForProperty(propId: Int): VhalDeadbandFilter.Rule {
        val changeMode = if (propId == VehicleTelemetrySnapshot.STANDARD_GEAR) {
            VhalDeadbandFilter.CHANGE_MODE_ONCHANGE
        } else {
            VhalDeadbandFilter.CHANGE_MODE_CONTINUOUS
        }
        return deadband.ruleFor(propId, changeMode)
    }

    private fun submitAsync(task: () -> Unit) {
        if (closed) return
        runCatching { worker.execute(task) }
    }

    private fun notifySampleReady() {
        synchronized(sampleReady) { sampleReady.notifyAll() }
    }

    override fun awaitSnapshot(timeoutMillis: Long): VehicleStatusSnapshot? {
        if (!started || closed ||
            (!config.isEnabled(VehicleDataFeature.EV_STATUS) &&
                !config.isEnabled(VehicleDataFeature.OUTSIDE_TEMPERATURE))
        ) {
            return snapshot()
        }
        submitAsync { syncSubscriptionsAndPrime(preflightStatus = true) }
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        synchronized(sampleReady) {
            while (!closed && snapshot() == null) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) break
                sampleReady.wait(remaining)
            }
        }
        return snapshot()
    }

    override fun requestSpeed(enabled: Boolean) {
        val next = enabled && config.isEnabled(VehicleDataFeature.WHEEL_SPEED) && !closed
        if (speedRequested == next) return
        speedRequested = next
        if (started && !closed) {
            submitAsync { syncSubscriptionsAndPrime() }
        }
    }

    override fun latestSpeed(): com.shilapi.xcertplay.transport.VehicleSpeedReading? {
        if (closed || !config.isEnabled(VehicleDataFeature.WHEEL_SPEED)) return null
        val values = store.snapshot()
        val speed = values.speedMetersPerSecond(now()) ?: return null
        val gear = values.gear(now()) ?: return null
        val timestamp = values.readings[VehicleTelemetrySnapshot.STANDARD_SPEED]?.sourceEventMillis
            ?: return null
        return com.shilapi.xcertplay.transport.VehicleSpeedReading(timestamp, speed, gear)
    }

    override fun awaitSpeed(timeoutMillis: Long): com.shilapi.xcertplay.transport.VehicleSpeedReading? {
        if (!started || closed || !config.isEnabled(VehicleDataFeature.WHEEL_SPEED)) return null
        val previousRequest = speedRequested
        requestSpeed(true)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        synchronized(sampleReady) {
            while (!closed && latestSpeed() == null) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) break
                sampleReady.wait(remaining)
            }
        }
        requestSpeed(previousRequest)
        return latestSpeed()
    }

    fun telemetry() = store.snapshot()

    override fun snapshot(): VehicleStatusSnapshot? {
        if (closed) return null
        val sample = store.snapshot()
        val percent = sample.batteryPercent(now()).takeIf { config.isEnabled(VehicleDataFeature.EV_STATUS) }
        val range = sample.rangeKm(now()).takeIf { config.isEnabled(VehicleDataFeature.EV_STATUS) }
        val temperature = sample.outsideTemperatureCelsius(now())
            .takeIf { config.isEnabled(VehicleDataFeature.OUTSIDE_TEMPERATURE) }
        return if (percent == null && range == null && temperature == null) {
            null
        } else {
            VehicleStatusSnapshot(percent, range, outsideTemperatureCelsius = temperature)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        subscriptionActive = false
        speedRequested = false
        store.removeConnectionListener(connectionListener)
        val registered = synchronized(activeCallbacks) {
            primedIds.clear()
            activeCallbacks.toList().also { activeCallbacks.clear() }
        }
        registered.forEach { runCatching { store.unregisterCallback(it) } }
        deadband.clear()
        notifySampleReady()
        worker.shutdownNow()
        store.close()
    }
}
