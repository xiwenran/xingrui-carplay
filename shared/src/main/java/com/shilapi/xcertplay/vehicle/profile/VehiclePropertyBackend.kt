package com.shilapi.xcertplay.vehicle.profile

/** Per-area min/max bounds reported by Android CarPropertyConfig. */
data class AreaBounds(val minValue: Any?, val maxValue: Any?)

/** [type] is a [PropertyType] name, or the platform's class name for types profiles cannot read. */
data class PropertyDescriptor(
    val propertyId: Int,
    val names: List<String>,
    val type: String,
    val areas: List<Int>,
    val access: Int,
    val changeMode: Int,
    val minimumRateHz: Float?,
    val maximumRateHz: Float?,
    val areaBounds: Map<Int, AreaBounds> = emptyMap(),
    val configArray: List<Int> = emptyList(),
) {
    val readable get() = access and 1 != 0
    val writable get() = access and 2 != 0
}

data class PropertyCatalog(val properties: List<PropertyDescriptor>, val error: String? = null)

data class RawPropertySample(
    val key: PropertyKey,
    val value: Any?,
    val status: Int,
    val eventMillis: Long?,
    val observedMillis: Long,
)

interface VehiclePropertyBackend : AutoCloseable {
    val isConnected: Boolean
    val availabilityReason: String?
    val supportsCallbacks: Boolean get() = false
    fun connect(): Boolean
    fun discoverProperties(): PropertyCatalog
    fun readRaw(key: PropertyKey): RawPropertySample?
    fun addConnectionListener(listener: (Boolean) -> Unit) {}
    fun removeConnectionListener(listener: (Boolean) -> Unit) {}
    fun registerCallback(
        propertyId: Int,
        rateHz: Float,
        onSample: (RawPropertySample) -> Unit,
        onError: (Int, Int) -> Unit = { _, _ -> },
    ): Boolean = false
    fun unregisterCallback(propertyId: Int) {}
}
