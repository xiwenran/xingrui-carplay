package com.shilapi.xcertplay.vehicle

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.vehicle.profile.AreaBounds
import com.shilapi.xcertplay.vehicle.profile.PropertyCatalog
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.PropertyType
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 纯只读 Android CarPropertyManager 反射后端（零 android.car 编译链接、零 setProperty 写调用）：
 * 1) 解除历史 take(1000) 截断，全量枚举实车属性并按 areaId 提取 Android 9 getMinValue(area)/getMaxValue(area)；
 * 2) 放行 OBD2_LIVE_FRAME (0x11E00D00) 等 MIXED 嵌套数组值，不再抛 UnsupportedOperationException；
 * 3) 支持基于反射 Proxy 的 CarPropertyEventCallback 事件订阅与异步连接就绪补注册，彻底告别 200ms 轮询。
 */
class AndroidCarPropertyBackend(context: Context) : ReadOnlyCarPropertyBackend, VehiclePropertyBackend {
    private val context = context.applicationContext
    private val stateLock = Any()
    private val connectionListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    private data class CallbackRegistration(
        val propertyId: Int,
        val rateHz: Float,
        val onSample: (RawPropertySample) -> Unit,
        val onError: (Int, Int) -> Unit,
        var proxy: Any? = null,
    )

    private val registeredCallbacks = LinkedHashMap<Int, CallbackRegistration>()

    @Volatile private var failure: String? = "car property service not started"
    @Volatile private var car: Any? = null
    @Volatile private var manager: Any? = null
    @Volatile private var closed = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connectedNow: Boolean
            synchronized(stateLock) {
                if (closed) return
                manager = runCatching {
                    car?.javaClass?.getMethod("getCarManager", String::class.java)
                        ?.invoke(car, "property")
                }.getOrNull()
                failure = if (manager == null) "car property manager unavailable" else null
                connectedNow = manager != null
                if (connectedNow) {
                    bindPendingCallbacksLocked()
                }
            }
            notifyConnectionListeners(connectedNow)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            synchronized(stateLock) {
                manager = null
                failure = "car service disconnected"
                registeredCallbacks.values.forEach { it.proxy = null }
            }
            notifyConnectionListeners(false)
        }
    }

    override val supportsCallbacks: Boolean get() = true
    override val isConnected: Boolean get() = !closed && manager != null
    override val availabilityReason: String? get() = failure

    override fun addConnectionListener(listener: (Boolean) -> Unit) {
        connectionListeners.addIfAbsent(listener)
    }

    override fun removeConnectionListener(listener: (Boolean) -> Unit) {
        connectionListeners.remove(listener)
    }

    private fun notifyConnectionListeners(connected: Boolean) {
        connectionListeners.forEach { listener ->
            runCatching { listener(connected) }
                .onFailure { Log.w(TAG, "CarProperty connection listener failed", it) }
        }
    }

    override fun connect(): Boolean = synchronized(stateLock) {
        if (closed) return false
        if (car != null) return true
        return try {
            val type = Class.forName("android.car.Car")
            car = type.getMethod("createCar", Context::class.java, ServiceConnection::class.java)
                .invoke(null, context, connection)
            failure = "waiting for car service"
            type.getMethod("connect").invoke(car)
            true
        } catch (error: Exception) {
            failure = if (error is ClassNotFoundException) {
                "android.car shared library unavailable"
            } else {
                "car service connection failed"
            }
            val oldCar = car
            car = null
            manager = null
            runCatching { oldCar?.javaClass?.getMethod("disconnect")?.invoke(oldCar) }
            Log.i(TAG, "Android Car property service unavailable", error)
            false
        }
    }

    override fun registerCallback(
        propertyId: Int,
        rateHz: Float,
        onSample: (RawPropertySample) -> Unit,
        onError: (Int, Int) -> Unit,
    ): Boolean = synchronized(stateLock) {
        if (closed) return false
        val clampedRate = rateHz.coerceIn(0f, VhalDeadbandFilter.MAX_CONTINUOUS_RATE_HZ)
        unregisterCallbackLocked(propertyId)
        val reg = CallbackRegistration(propertyId, clampedRate, onSample, onError)
        registeredCallbacks[propertyId] = reg
        if (manager == null) {
            // 异步连接尚未就绪：挂起登记，onServiceConnected 后自动补注册。
            return true
        }
        return bindSingleCallbackLocked(reg)
    }

    override fun unregisterCallback(propertyId: Int) = synchronized(stateLock) {
        unregisterCallbackLocked(propertyId)
    }

    override fun registerValueCallback(
        propertyId: Int,
        rateHz: Float,
        onValue: (CarPropertyValue) -> Unit,
        onError: (Int, Int) -> Unit,
    ): Boolean = registerCallback(
        propertyId = propertyId,
        rateHz = rateHz,
        onSample = { sample ->
            if (sample.status == 0) {
                (sample.value as? Number)?.let { number ->
                    onValue(CarPropertyValue(number, sample.eventMillis))
                }
            }
        },
        onError = onError,
    )

    override fun unregisterValueCallback(propertyId: Int) = unregisterCallback(propertyId)

    private fun bindPendingCallbacksLocked() {
        registeredCallbacks.values.forEach { reg ->
            if (reg.proxy == null) {
                bindSingleCallbackLocked(reg)
            }
        }
    }

    private fun bindSingleCallbackLocked(reg: CallbackRegistration): Boolean {
        val target = manager ?: return false
        return runCatching {
            val cbInterface = Class.forName(
                "android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback",
            )
            val proxy = Proxy.newProxyInstance(
                cbInterface.classLoader,
                arrayOf(cbInterface),
            ) { proxyInstance, method, args ->
                when (method.name) {
                    "equals" -> proxyInstance === args?.firstOrNull()
                    "hashCode" -> System.identityHashCode(proxyInstance)
                    "toString" -> "XingruiCarPropertyCallback(0x${reg.propertyId.toUInt().toString(16)})"
                    "onChangeEvent" -> {
                        val rawObj = args?.firstOrNull()
                        if (rawObj != null && !closed) {
                            runCatching { convertCarPropertyValue(rawObj) }
                                .getOrNull()
                                ?.let { sample -> reg.onSample(sample) }
                        }
                        Unit
                    }
                    "onErrorEvent" -> {
                        val propId = (args?.getOrNull(0) as? Int) ?: reg.propertyId
                        val areaId = (args?.getOrNull(1) as? Int) ?: 0
                        if (!closed) {
                            reg.onError(propId, areaId)
                        }
                        Unit
                    }
                    else -> null
                }
            }
            val method = target.javaClass.getMethod(
                "registerCallback",
                cbInterface,
                Int::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!,
            )
            val ok = method.invoke(target, proxy, reg.propertyId, reg.rateHz) as? Boolean ?: true
            if (ok) {
                reg.proxy = proxy
            }
            ok
        }.onFailure { err ->
            Log.w(TAG, "registerCallback failed for 0x${reg.propertyId.toUInt().toString(16)}", err)
        }.getOrDefault(false)
    }

    private fun unregisterCallbackLocked(propertyId: Int) {
        val existing = registeredCallbacks.remove(propertyId) ?: return
        val target = manager ?: return
        val proxy = existing.proxy ?: return
        existing.proxy = null
        runCatching {
            val cbInterface = Class.forName(
                "android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback",
            )
            val unregisterWithProp = runCatching {
                target.javaClass.getMethod("unregisterCallback", cbInterface, Int::class.javaPrimitiveType!!)
            }.getOrNull()
            if (unregisterWithProp != null) {
                unregisterWithProp.invoke(target, proxy, propertyId)
            } else {
                target.javaClass.getMethod("unregisterCallback", cbInterface).invoke(target, proxy)
            }
        }
    }

    override fun read(propertyId: Int): CarPropertyValue? {
        val raw = readRaw(PropertyKey(propertyId)) ?: return null
        if (raw.status != 0) return null
        return (raw.value as? Number)?.let { CarPropertyValue(it, raw.eventMillis) }
    }

    private fun invoke(target: Any, name: String, vararg arguments: Any): Any? {
        val types = arguments.map { arg ->
            when (arg) {
                is Int -> Int::class.javaPrimitiveType!!
                is Float -> Float::class.javaPrimitiveType!!
                is Boolean -> Boolean::class.javaPrimitiveType!!
                else -> arg.javaClass
            }
        }.toTypedArray()
        return try {
            target.javaClass.getMethod(name, *types).invoke(target, *arguments)
        } catch (error: java.lang.reflect.InvocationTargetException) {
            throw (error.targetException as? Exception ?: error)
        }
    }

    override fun readRaw(key: PropertyKey): RawPropertySample? {
        val target = manager ?: return null
        val result = invoke(target, "getProperty", key.propertyId, key.areaId) ?: return null
        val sample = convertCarPropertyValue(result) ?: return null
        require(sample.key == key) { "Property response ID/area mismatch" }
        return sample
    }

    private fun convertCarPropertyValue(result: Any): RawPropertySample? {
        val propertyId = invoke(result, "getPropertyId") as? Int ?: return null
        val areaId = invoke(result, "getAreaId") as? Int ?: 0
        val status = invoke(result, "getStatus") as? Int ?: return null
        val value = runCatching { invoke(result, "getValue") }.getOrNull()
        if (!isAllowedPropertyValue(value)) {
            throw UnsupportedOperationException("Unsupported property value type: ${value?.javaClass?.name}")
        }
        val event = (invoke(result, "getTimestamp") as? Long)?.takeIf { it > 0 }?.div(1_000_000)
        return RawPropertySample(
            key = PropertyKey(propertyId, areaId),
            value = value,
            status = status,
            eventMillis = event,
            observedMillis = SystemClock.elapsedRealtime(),
        )
    }

    override fun discoverProperties(): PropertyCatalog {
        val target = manager
            ?: return PropertyCatalog(emptyList(), availabilityReason ?: "Waiting for car service")
        return try {
            val names = linkedMapOf<Int, MutableList<String>>()
            runCatching {
                Class.forName("android.car.VehiclePropertyIds").fields.forEach { field ->
                    if (field.type == Int::class.javaPrimitiveType &&
                        java.lang.reflect.Modifier.isStatic(field.modifiers)
                    ) {
                        names.getOrPut(field.getInt(null)) { arrayListOf() }.add(field.name)
                    }
                }
            }
            val configs = invoke(target, "getPropertyList") as? List<*>
                ?: return PropertyCatalog(emptyList(), "Empty property list")
            // v0.2：彻底解除历史 configs.take(1000) 截断，全量保留所有实车 VHAL 属性。
            val items = configs.mapNotNull { config ->
                runCatching {
                    if (config == null) return@runCatching null
                    val id = invoke(config, "getPropertyId") as? Int ?: return@runCatching null
                    val type = invoke(config, "getPropertyType") as? Class<*>
                    val typeName = when (type) {
                        Int::class.javaObjectType, Int::class.javaPrimitiveType -> PropertyType.INT32.name
                        Long::class.javaObjectType, Long::class.javaPrimitiveType -> PropertyType.INT64.name
                        Float::class.javaObjectType, Float::class.javaPrimitiveType -> PropertyType.FLOAT32.name
                        Boolean::class.javaObjectType, Boolean::class.javaPrimitiveType -> PropertyType.BOOLEAN.name
                        Array<Int>::class.java, IntArray::class.java -> PropertyType.INT32_VEC.name
                        Array<Long>::class.java, LongArray::class.java -> PropertyType.INT64_VEC.name
                        Array<Float>::class.java, FloatArray::class.java -> PropertyType.FLOAT32_VEC.name
                        else -> type?.name ?: "UNKNOWN"
                    }
                    val rawAreas = (invoke(config, "getAreaIds") as? IntArray)?.toList().orEmpty()
                    val global = runCatching { invoke(config, "isGlobalProperty") == true }.getOrDefault(false)
                    val areas = if (rawAreas.isEmpty() && global) listOf(0) else rawAreas
                    val areaBounds = extractAreaBounds(config, areas)
                    val configArray = extractConfigArray(config)
                    PropertyDescriptor(
                        propertyId = id,
                        names = names[id]?.toList().orEmpty(),
                        type = typeName,
                        areas = areas,
                        access = invoke(config, "getAccess") as? Int ?: 0,
                        changeMode = invoke(config, "getChangeMode") as? Int ?: -1,
                        minimumRateHz = runCatching { invoke(config, "getMinSampleRate") as? Float }.getOrNull(),
                        maximumRateHz = runCatching { invoke(config, "getMaxSampleRate") as? Float }.getOrNull(),
                        areaBounds = areaBounds,
                        configArray = configArray,
                    )
                }.onFailure { Log.w(TAG, "Cannot inspect property config", it) }.getOrNull()
            }
            PropertyCatalog(items)
        } catch (error: Exception) {
            PropertyCatalog(emptyList(), "${error.javaClass.simpleName}: ${error.message}")
        }
    }

    private fun extractAreaBounds(config: Any, areas: List<Int>): Map<Int, AreaBounds> {
        val result = LinkedHashMap<Int, AreaBounds>()
        val targetAreas = if (areas.isEmpty()) listOf(0) else areas
        for (areaId in targetAreas) {
            val min = runCatching { invoke(config, "getMinValue", areaId) }.getOrNull()
                ?: if (areaId == 0) runCatching { invoke(config, "getMinValue") }.getOrNull() else null
            val max = runCatching { invoke(config, "getMaxValue", areaId) }.getOrNull()
                ?: if (areaId == 0) runCatching { invoke(config, "getMaxValue") }.getOrNull() else null
            if (min != null || max != null) {
                result[areaId] = AreaBounds(min, max)
            }
        }
        return result
    }

    private fun extractConfigArray(config: Any): List<Int> {
        val raw = runCatching { invoke(config, "getConfigArray") }.getOrNull() ?: return emptyList()
        return when (raw) {
            is List<*> -> raw.mapNotNull { it as? Int }
            is IntArray -> raw.toList()
            else -> emptyList()
        }
    }

    override fun close() = synchronized(stateLock) {
        closed = true
        failure = "car data source closed"
        val ids = registeredCallbacks.keys.toList()
        ids.forEach { unregisterCallbackLocked(it) }
        registeredCallbacks.clear()
        connectionListeners.clear()
        manager = null
        val oldCar = car
        car = null
        runCatching { oldCar?.javaClass?.getMethod("disconnect")?.invoke(oldCar) }
        Unit
    }

    companion object {
        private const val TAG = "VehicleData"

        /**
         * 兼容标准基本类型、数组及 Android 9 OBD2_LIVE_FRAME (0x11E00D00) 的 MIXED Object[] 结构
         * （Object[] 内可能包含 Number / Boolean / String / ByteArray / IntArray / FloatArray 等只读值）。
         */
        internal fun isAllowedPropertyValue(value: Any?, depth: Int = 0): Boolean {
            if (depth > 3) return false
            return when (value) {
                null, is Number, is Boolean, is String,
                is IntArray, is FloatArray, is LongArray, is ByteArray -> true
                is Array<*> -> value.all { isAllowedPropertyValue(it, depth + 1) }
                else -> false
            }
        }
    }
}
