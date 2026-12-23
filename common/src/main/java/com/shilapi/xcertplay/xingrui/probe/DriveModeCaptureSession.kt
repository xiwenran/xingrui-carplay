package com.shilapi.xcertplay.xingrui.probe

import com.shilapi.xcertplay.vehicle.profile.PropertyCatalog
import com.shilapi.xcertplay.vehicle.profile.PropertyDescriptor
import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.VehiclePropertyBackend
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 驾驶模式枚举 & 电动座椅/后视镜坐标跳变捕获器（100% 纯只读快照 Diff）：
 * - 对全部 0x2140xxxx / 0x21xxxxxx (INT32/INT32_VEC) 以及 SEAT_POS / MIRROR_POS 属性按步骤抓取快照；
 * - 车主依次在原车设置切换「经济 / 舒适 / 运动 / 智能」或挪动座椅/右后视镜并点一次「采集快照」；
 * - 自动对比多组快照锁定唯一跳变的属性 ID、[RW] 权限、areaId 与精确整数映射值。
 */
class DriveModeCaptureSession {
    data class ExtraSample(
        val formattedValue: String,
        val access: Int = 3,
        val names: List<String> = emptyList(),
    )

    data class CapturedSnapshot(
        val label: String,
        val capturedAtMillis: Long,
        val values: Map<PropertyKey, String>,
        val accessById: Map<Int, Int>,
        val namesById: Map<Int, List<String>>,
    )

    data class PropertyDiff(
        val key: PropertyKey,
        val access: Int,
        val names: List<String>,
        val valuesByLabel: LinkedHashMap<String, String>,
        val distinctCount: Int,
        val isDriveModeCandidate: Boolean,
        val isSeatOrMirrorPos: Boolean,
    )

    private val lock = Any()
    private val snapshots = mutableListOf<CapturedSnapshot>()

    fun captureFromBackend(
        label: String,
        backend: VehiclePropertyBackend,
        catalog: PropertyCatalog,
        extraSamples: Map<PropertyKey, ExtraSample> = emptyMap(),
    ): CapturedSnapshot {
        val values = LinkedHashMap<PropertyKey, String>()
        val accessById = LinkedHashMap<Int, Int>()
        val namesById = LinkedHashMap<Int, List<String>>()

        val candidates = catalog.properties.filter(::isCaptureCandidate)
        for (prop in candidates) {
            if (!prop.readable) continue
            accessById[prop.propertyId] = prop.access
            namesById[prop.propertyId] = prop.names
            val areas = prop.areas.ifEmpty { listOf(0) }
            for (area in areas) {
                val key = PropertyKey(prop.propertyId, area)
                val sample = runCatching { backend.readRaw(key) }.getOrNull()
                if (sample != null && sample.value != null) {
                    values[key] = formatSampleValue(sample.value)
                }
            }
        }
        for ((key, extra) in extraSamples) {
            values[key] = extra.formattedValue
            accessById[key.propertyId] = extra.access
            if (extra.names.isNotEmpty()) {
                namesById[key.propertyId] = extra.names
            }
        }
        val snap = CapturedSnapshot(
            label = label,
            capturedAtMillis = System.currentTimeMillis(),
            values = values,
            accessById = accessById,
            namesById = namesById,
        )
        addSnapshot(snap)
        return snap
    }

    /**
     * 按档位名自由顺序记录（Upsert）：
     * - 车主可先点当前所处档位（如「运动」）作为 ① 号基准，再按任意顺序切去「经济」「智能」「舒适」逐个点按；
     * - 若同一档位重复点击，原地覆盖刷新该档快照而不产生重复脏条目。
     */
    internal fun addSnapshot(snapshot: CapturedSnapshot) {
        synchronized(lock) {
            val existingIdx = snapshots.indexOfFirst { it.label == snapshot.label }
            if (existingIdx >= 0) {
                snapshots[existingIdx] = snapshot
            } else {
                snapshots.add(snapshot)
            }
        }
    }

    fun snapshotCount(): Int = synchronized(lock) { snapshots.size }

    fun snapshotLabels(): List<String> = synchronized(lock) { snapshots.map { it.label } }

    fun clear() = synchronized(lock) { snapshots.clear() }

    fun computeDiffs(): List<PropertyDiff> = synchronized(lock) {
        if (snapshots.size < 2) return emptyList()
        val allKeys = linkedSetOf<PropertyKey>()
        val accessById = LinkedHashMap<Int, Int>()
        val namesById = LinkedHashMap<Int, List<String>>()
        snapshots.forEach { snap ->
            allKeys.addAll(snap.values.keys)
            accessById.putAll(snap.accessById)
            namesById.putAll(snap.namesById)
        }

        val diffs = mutableListOf<PropertyDiff>()
        for (key in allKeys) {
            val timeline = LinkedHashMap<String, String>()
            val distinct = linkedSetOf<String>()
            snapshots.forEachIndexed { idx, snap ->
                val col = "${idx + 1}:${snap.label}"
                val v = snap.values[key] ?: "<null>"
                timeline[col] = v
                if (v != "<null>") distinct.add(v)
            }
            if (distinct.size >= 2) {
                val access = accessById[key.propertyId] ?: 0
                val names = namesById[key.propertyId].orEmpty()
                val joined = names.joinToString("|").uppercase(Locale.US)
                val isAdaptPseudo = (key.areaId and ADAPT_PSEUDO_AREA_MASK) != 0
                val isVendorDriveModeZone = (key.propertyId ushr 16) == 0x2140
                val isSeatOrMirror = ("SEAT" in joined || "MIRROR" in joined) && "POS" in joined
                diffs.add(
                    PropertyDiff(
                        key = key,
                        access = access,
                        names = names,
                        valuesByLabel = timeline,
                        distinctCount = distinct.size,
                        isDriveModeCandidate = (isVendorDriveModeZone && (access and 2) != 0) || isAdaptPseudo,
                        isSeatOrMirrorPos = isSeatOrMirror,
                    ),
                )
            }
        }
        diffs.sortedWith(
            compareByDescending<PropertyDiff> { it.isDriveModeCandidate }
                .thenByDescending { it.isSeatOrMirrorPos }
                .thenByDescending { it.distinctCount }
                .thenBy { it.key.propertyId },
        )
    }

    fun formatReport(): String = synchronized(lock) {
        if (snapshots.isEmpty()) {
            return "尚未进行步骤式跳变采集（可在设置页「车机诊断 → 驾驶模式/座椅跳变捕获」按档位采样后再导出）"
        }
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        buildString {
            appendLine("已采集快照数: ${snapshots.size}")
            snapshots.forEachIndexed { idx, snap ->
                appendLine("  #${idx + 1} [${snap.label}] @ ${sdf.format(Date(snap.capturedAtMillis))} (读回 ${snap.values.size} 项)")
            }
            val diffs = computeDiffs()
            appendLine("检测到值发生跳变的属性总数: ${diffs.size}")
            diffs.forEach { diff ->
                val isAdapt = (diff.key.areaId and ADAPT_PSEUDO_AREA_MASK) != 0
                val idLabel = if (isAdapt) {
                    val realArea = diff.key.areaId and ADAPT_PSEUDO_AREA_MASK.inv()
                    "AdaptAPI[${diff.key.propertyId} / 0x${diff.key.propertyId.toUInt().toString(16)}] area=$realArea"
                } else {
                    val hex = String.format(Locale.US, "0x%08X", diff.key.propertyId)
                    val areaHex = String.format(Locale.US, "0x%X", diff.key.areaId)
                    "$hex area=$areaHex"
                }
                val accessStr = when (diff.access) {
                    1 -> "R"
                    2 -> "W"
                    3 -> "RW"
                    else -> "A${diff.access}"
                }
                val tag = when {
                    diff.isDriveModeCandidate -> "[★驾驶模式高优候选]"
                    diff.isSeatOrMirrorPos -> "[★座椅/后视镜坐标]"
                    else -> ""
                }
                val nameStr = diff.names.takeIf { it.isNotEmpty() }?.joinToString("|") ?: "VENDOR"
                val pairs = diff.valuesByLabel.entries.joinToString(" -> ") { "${it.key}=${it.value}" }
                appendLine("- $tag $idLabel [$accessStr] $nameStr :: $pairs")
            }
        }.trimEnd()
    }

    companion object {
        const val ADAPT_PSEUDO_AREA_MASK = 0x4000_0000

        internal fun isCaptureCandidate(prop: PropertyDescriptor): Boolean {
            if (!prop.readable) return false
            val isVendorInt = (prop.propertyId ushr 28) == 0x2 &&
                (prop.type == "INT32" || prop.type == "INT32_VEC" || prop.type == "BOOLEAN")
            if (isVendorInt) return true
            val joined = prop.names.joinToString("|").uppercase(Locale.US)
            return "SEAT" in joined || "MIRROR" in joined || "MODE" in joined || "DRIVE" in joined
        }

        internal fun formatSampleValue(value: Any?): String = when (value) {
            null -> "null"
            is IntArray -> value.contentToString()
            is FloatArray -> value.contentToString()
            is LongArray -> value.contentToString()
            is ByteArray -> "bytes(${value.size}):${value.take(16).joinToString("") { "%02x".format(it) }}"
            is Array<*> -> value.joinToString(prefix = "[", postfix = "]") { formatSampleValue(it) }
            else -> value.toString()
        }
    }
}
