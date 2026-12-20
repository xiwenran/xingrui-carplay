package com.shilapi.xcertplay.xingrui.vhal

import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.vehicle.AndroidCarPropertyBackend
import com.shilapi.xcertplay.vehicle.VhalDeadbandFilter
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 星瑞车机业务层只读 VHAL 事件回调死区总线：
 * - 零定时轮询，仅通过 CarPropertyManager.registerCallback 接收变更，连续信号硬限频 ≤10Hz 并做死区抑制；
 * - 支持 STRMODE 100ms 内一键全解绑，释放全部底层句柄。
 */
class VhalEventBus(
    private val backend: VehiclePropertyBackend,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
) : Closeable {
    constructor(context: Context) : this(AndroidCarPropertyBackend(context))

    private data class Subscription(
        val propertyId: Int,
        val changeMode: Int,
        val rule: VhalDeadbandFilter.Rule,
        val listeners: CopyOnWriteArrayList<(RawPropertySample) -> Unit> = CopyOnWriteArrayList(),
    )

    private val lock = Any()
    private val deadband = VhalDeadbandFilter()
    private val subscriptions = LinkedHashMap<Int, Subscription>()
    private val latestByKey = ConcurrentHashMap<PropertyKey, RawPropertySample>()
    @Volatile private var started = false
    @Volatile private var closed = false

    private val connectionListener: (Boolean) -> Unit = { connected ->
        if (connected && !closed) {
            synchronized(lock) {
                subscriptions.values.forEach { bindSubscriptionLocked(it) }
            }
        }
    }

    fun start(): Boolean = synchronized(lock) {
        if (closed) return false
        if (started) return true
        backend.addConnectionListener(connectionListener)
        val ok = backend.connect()
        if (ok) {
            started = true
            subscriptions.values.forEach { bindSubscriptionLocked(it) }
        } else {
            backend.removeConnectionListener(connectionListener)
        }
        ok
    }

    fun subscribe(
        propertyId: Int,
        changeMode: Int = VhalDeadbandFilter.CHANGE_MODE_ONCHANGE,
        listener: (RawPropertySample) -> Unit,
    ): Closeable {
        synchronized(lock) {
            check(!closed) { "VhalEventBus is closed" }
            val sub = subscriptions.getOrPut(propertyId) {
                val rule = deadband.ruleFor(propertyId, changeMode)
                Subscription(propertyId, changeMode, rule).also { created ->
                    if (started) bindSubscriptionLocked(created)
                }
            }
            sub.listeners.addIfAbsent(listener)
        }
        return Closeable {
            synchronized(lock) {
                val sub = subscriptions[propertyId] ?: return@synchronized
                sub.listeners.remove(listener)
                if (sub.listeners.isEmpty()) {
                    subscriptions.remove(propertyId)
                    runCatching { backend.unregisterCallback(propertyId) }
                }
            }
        }
    }

    fun latest(propertyId: Int, areaId: Int = 0): RawPropertySample? =
        latestByKey[PropertyKey(propertyId, areaId)]

    private fun bindSubscriptionLocked(sub: Subscription) {
        if (!backend.supportsCallbacks) return
        backend.registerCallback(
            propertyId = sub.propertyId,
            rateHz = sub.rule.rateHz,
            onSample = { sample ->
                if (closed) return@registerCallback
                val now = nowMillis()
                if (!deadband.shouldEmit(
                        propertyId = sample.key.propertyId,
                        areaId = sample.key.areaId,
                        value = sample.value,
                        status = sample.status,
                        nowMillis = now,
                        rule = sub.rule,
                    )
                ) {
                    return@registerCallback
                }
                latestByKey[sample.key] = sample
                sub.listeners.forEach { cb -> runCatching { cb(sample) } }
            },
        )
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            started = false
            backend.removeConnectionListener(connectionListener)
            subscriptions.keys.forEach { propId ->
                runCatching { backend.unregisterCallback(propId) }
            }
            subscriptions.clear()
            latestByKey.clear()
            deadband.clear()
        }
        runCatching { backend.close() }
    }
}
