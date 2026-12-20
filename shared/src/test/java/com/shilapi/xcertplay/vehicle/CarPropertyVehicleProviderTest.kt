package com.shilapi.xcertplay.vehicle

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class CarPropertyVehicleProviderTest {
    private class CallbackBackend : ReadOnlyCarPropertyBackend {
        override val supportsCallbacks: Boolean = true
        @Volatile override var isConnected: Boolean = false
        val readCount = AtomicInteger(0)
        val registeredRates = ConcurrentHashMap<Int, Float>()
        val unregisteredIds = mutableListOf<Int>()
        private val callbacks = ConcurrentHashMap<Int, (CarPropertyValue) -> Unit>()
        private val connListeners = mutableListOf<(Boolean) -> Unit>()

        override fun connect(): Boolean = true

        override fun addConnectionListener(listener: (Boolean) -> Unit) {
            synchronized(connListeners) { connListeners.add(listener) }
        }

        override fun removeConnectionListener(listener: (Boolean) -> Unit) {
            synchronized(connListeners) { connListeners.remove(listener) }
        }

        fun simulateConnected() {
            isConnected = true
            synchronized(connListeners) { connListeners.toList() }.forEach { it(true) }
        }

        override fun read(propertyId: Int): CarPropertyValue? {
            readCount.incrementAndGet()
            return when (propertyId) {
                VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE -> CarPropertyValue(21.5f, 1_000L)
                VehicleTelemetrySnapshot.STANDARD_GEAR -> CarPropertyValue(8, 1_000L)
                VehicleTelemetrySnapshot.STANDARD_SPEED -> CarPropertyValue(10.0f, 1_000L)
                else -> null
            }
        }

        override fun registerValueCallback(
            propertyId: Int,
            rateHz: Float,
            onValue: (CarPropertyValue) -> Unit,
            onError: (Int, Int) -> Unit,
        ): Boolean {
            registeredRates[propertyId] = rateHz
            callbacks[propertyId] = onValue
            return true
        }

        override fun unregisterValueCallback(propertyId: Int) {
            registeredRates.remove(propertyId)
            callbacks.remove(propertyId)
            synchronized(unregisteredIds) { unregisteredIds.add(propertyId) }
        }

        fun push(propertyId: Int, value: Number, eventMs: Long) {
            callbacks[propertyId]?.invoke(CarPropertyValue(value, eventMs))
        }

        override fun close() {
            isConnected = false
            callbacks.clear()
        }
    }

    @Test
    fun eventDrivenSubscriptionAvoids200msPollingAndKeepsOnChangeGearFresh() {
        var clock = 1_000L
        val backend = CallbackBackend()
        val provider = CarPropertyVehicleProvider(
            CarPropertyDataStore(backend, VehiclePlatform.STANDARD_ANDROID) { clock },
            VehicleDataConfig(
                VehiclePlatform.STANDARD_ANDROID,
                setOf(VehicleDataFeature.OUTSIDE_TEMPERATURE, VehicleDataFeature.WHEEL_SPEED),
            ),
            { clock },
        )
        try {
            assertTrue(provider.start())
            provider.onSubscriptionChanged(true)
            provider.requestSpeed(true)
            // 模拟 Android CarService 异步连接完成：必须自动补注册回调
            backend.simulateConnected()
            assertNotNull(provider.awaitSnapshot(1_000))
            assertNotNull(provider.awaitSpeed(1_000))

            assertEquals(0f, backend.registeredRates[VehicleTelemetrySnapshot.STANDARD_GEAR]!!, 0.001f)
            assertTrue(backend.registeredRates[VehicleTelemetrySnapshot.STANDARD_SPEED]!! <= 10f)

            val readsAfterPrime = backend.readCount.get()
            // 停等 600ms，确认无 200ms 后台轮询读
            Thread.sleep(600)
            assertEquals("must not poll in background", readsAfterPrime, backend.readCount.get())

            // 模拟高速巡航 60 秒未换档（ON_CHANGE 0Hz 无新事件），仅车速持续推回调：档位绝不可因 30s 超时变 null
            clock += 60_000L
            backend.push(VehicleTelemetrySnapshot.STANDARD_SPEED, 28.5f, clock)
            val speed = provider.latestSpeed()
            assertNotNull("ON_CHANGE gear must remain valid after 60s without shift", speed)
            assertEquals(VehicleGear.DRIVE, speed!!.gear)
            assertEquals(28.5, speed.metersPerSecond, 0.01)

            // 模拟车速 0.05 m/s 小抖动且未达心跳间隔：死区过滤器必须抑制更新（仍保留 28.5）
            clock += 200L
            backend.push(VehicleTelemetrySnapshot.STANDARD_SPEED, 28.55f, clock)
            assertEquals(28.5, provider.latestSpeed()!!.metersPerSecond, 0.01)

            // 关闭订阅立即解绑回调
            provider.requestSpeed(false)
            provider.onSubscriptionChanged(false)
            Thread.sleep(150)
            assertFalse(backend.registeredRates.containsKey(VehicleTelemetrySnapshot.STANDARD_SPEED))
            assertFalse(backend.registeredRates.containsKey(VehicleTelemetrySnapshot.STANDARD_GEAR))
            assertFalse(backend.registeredRates.containsKey(VehicleTelemetrySnapshot.STANDARD_OUTSIDE_TEMPERATURE))
        } finally {
            provider.close()
        }
    }

    @Test
    fun unavailableBackendDoesNotStartOrWait() {
        val backend = object : ReadOnlyCarPropertyBackend {
            override fun connect() = false
            override fun read(propertyId: Int): CarPropertyValue? = error("must not query")
            override fun close() = Unit
        }
        val provider = CarPropertyVehicleProvider(
            CarPropertyDataStore(backend, VehiclePlatform.STANDARD_ANDROID) { 100 },
            VehicleDataConfig(VehiclePlatform.STANDARD_ANDROID, setOf(VehicleDataFeature.EV_STATUS)),
            { 100 },
        )
        assertFalse(provider.start())
        assertNull(provider.awaitSnapshot(5))
        provider.close()
    }
}
