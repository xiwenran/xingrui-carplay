package com.shilapi.xcertplay.orchestration

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import java.util.Locale

/**
 * 多台已配对 iPhone 宽容识别、MRU 最近使用记忆与一键指定切换注册表：
 * - 修复原上游严格限制 `BluetoothClass.Device.PHONE_SMART (0x020C)` 导致吉利 Android 9 蓝牙栈中
 *   新配对或报告 `Major.PHONE` / `UNCATEGORIZED (0x1F00)` / `null` 的第二台 iPhone 无法识别的缺陷；
 * - 持久化最近成功建立无线 CarPlay 的 MRU 设备序列与用户主动点选的目标手机 MAC；
 * - 为首选/在场手机分配充足 RFCOMM 握手窗口（8.0s），不在车上的历史手机快速探测跳过（3.8s），消除 15s×N 串行卡死。
 */
object PairedIphoneRegistry {
    private const val PREFS_NAME = "xingrui_paired_iphones_v1"
    private const val KEY_PREFERRED_MAC = "preferred_mac"
    private const val KEY_MRU_LIST = "mru_macs"
    private const val KEY_NAME_MAP = "known_names"

    const val IAP2_IPHONE_UUID_LOWER = "00000000-deca-fade-deca-deafdecacafe"
    const val PRIMARY_RFCOMM_TIMEOUT_MS = 8_500L
    const val FALLBACK_RFCOMM_TIMEOUT_MS = 3_800L

    data class RawBondedDeviceInfo(
        val address: String,
        val name: String?,
        val majorDeviceClass: Int?,
        val deviceClass: Int?,
        val serviceUuidsLower: Set<String> = emptySet(),
        val isConnectedNow: Boolean = false,
    )

    data class PairedIphoneItem(
        val address: String,
        val displayName: String,
        val isBluetoothConnected: Boolean,
        val isPreferred: Boolean,
        val isActiveCarPlay: Boolean,
        val mruRank: Int,
    )

    @Volatile
    private var activeCarPlayMacUpper: String? = null

    @Volatile
    private var emulatorMockPhones: List<PairedIphoneItem>? = null

    fun setActiveCarPlayAddress(address: String?) {
        activeCarPlayMacUpper = address?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
    }

    fun getActiveCarPlayAddress(): String? = activeCarPlayMacUpper

    /** 仅供桌面模拟器 UI 联调注入虚拟双 iPhone 列表；真车环境永不调用。 */
    fun setEmulatorMockPhones(items: List<PairedIphoneItem>?) {
        emulatorMockPhones = items
    }

    fun getPreferredAddress(context: Context): String? =
        prefs(context).getString(KEY_PREFERRED_MAC, null)
            ?.trim()
            ?.uppercase(Locale.US)
            ?.takeIf { it.isNotEmpty() }

    fun setPreferredAddress(context: Context, address: String?) {
        val norm = address?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        prefs(context).edit().putString(KEY_PREFERRED_MAC, norm).apply()
        // 同步更新桌面模拟器虚拟列表选中态（若存在）
        emulatorMockPhones?.let { list ->
            emulatorMockPhones = list.map { item ->
                val hit = item.address.equals(norm, ignoreCase = true)
                item.copy(isPreferred = hit, isActiveCarPlay = hit)
            }
        }
    }

    fun getMruAddresses(context: Context): List<String> =
        prefs(context).getString(KEY_MRU_LIST, "")
            .orEmpty()
            .split(',')
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()

    fun recordConnected(context: Context, address: String, deviceName: String?) {
        val norm = address.trim().uppercase(Locale.US)
        if (norm.isEmpty()) return
        activeCarPlayMacUpper = norm
        val updatedMru = buildList {
            add(norm)
            getMruAddresses(context).forEach { if (it != norm) add(it) }
        }.take(8)
        val editor = prefs(context).edit()
            .putString(KEY_MRU_LIST, updatedMru.joinToString(","))
        if (!deviceName.isNullOrBlank()) {
            val map = loadKnownNames(context).toMutableMap()
            map[norm] = deviceName.trim()
            editor.putString(
                KEY_NAME_MAP,
                map.entries.joinToString("\n") { "${it.key}\t${it.value.replace('\n', ' ')}" },
            )
        }
        editor.apply()
    }

    /**
     * 纯函数宽容判定某台已配对蓝牙设备是否可能是 iPhone：
     * 1) 明确排除耳机/音箱(AUDIO_VIDEO)、键鼠手柄(PERIPHERAL)、手表(WEARABLE)、打印机/相机(IMAGING)、玩具/医疗及 OBD 诊断头；
     * 2) 只要满足以下任一条件即纳入候选：
     *    - SDP UUID 已缓存 Apple iAP2 (`00000000-deca-fade-deca-deafdecacafe`)；
     *    - 设备名称包含 `iphone` / `ios` / `apple`；
     *    - `deviceClass == PHONE_SMART (0x020C)` 或 `majorDeviceClass == Major.PHONE (0x0200)`；
     *    - 车机蓝牙协议栈未上报 CoD（`majorDeviceClass == null` 或 `UNCATEGORIZED 0x1F00`）且非已知非手机名称。
     */
    fun isCandidateIphone(info: RawBondedDeviceInfo): Boolean {
        if (IAP2_IPHONE_UUID_LOWER in info.serviceUuidsLower) return true
        val lowerName = info.name?.trim()?.lowercase(Locale.US).orEmpty()
        if (NON_PHONE_NAME_KEYWORDS.any { lowerName.contains(it) }) return false
        if (lowerName.contains("iphone") || lowerName.contains("ios")) return true

        val major = info.majorDeviceClass
        if (major != null && major in EXCLUDED_MAJOR_CLASSES) {
            return false
        }
        if (info.deviceClass == BluetoothClass.Device.PHONE_SMART) return true
        if (major == BluetoothClass.Device.Major.PHONE) return true
        if (major == null || major == BluetoothClass.Device.Major.UNCATEGORIZED) {
            return true
        }
        return false
    }

    /**
     * 纯函数排序：
     * 1) 用户主动点击切换的 `preferredAddress` 永远排第 1；
     * 2) 当前蓝牙已连接 + 曾成功连过 CarPlay (MRU) 的手机；
     * 3) 当前蓝牙已连接的其余候选手机；
     * 4) 历史成功连过 CarPlay 的 MRU 顺序；
     * 5) 名字明确包含 `iPhone` 的设备优先于未命名/未知类别设备；
     * 6) MAC 地址稳定兜底。
     */
    fun sortCandidates(
        candidates: List<RawBondedDeviceInfo>,
        preferredAddress: String?,
        mruAddresses: List<String>,
    ): List<RawBondedDeviceInfo> {
        val pref = preferredAddress?.trim()?.uppercase(Locale.US)
        val mruIndex = mruAddresses.mapIndexed { idx, mac -> mac.uppercase(Locale.US) to idx }.toMap()
        return candidates
            .filter(::isCandidateIphone)
            .sortedWith(
                compareBy<RawBondedDeviceInfo>(
                    { info -> if (pref != null && info.address.equals(pref, ignoreCase = true)) 0 else 1 },
                    { info ->
                        val inMru = info.address.uppercase(Locale.US) in mruIndex
                        when {
                            info.isConnectedNow && inMru -> 0
                            info.isConnectedNow -> 1
                            inMru -> 2
                            else -> 3
                        }
                    },
                    { info -> mruIndex[info.address.uppercase(Locale.US)] ?: Int.MAX_VALUE },
                    { info ->
                        if (info.name?.contains("iphone", ignoreCase = true) == true) 0 else 1
                    },
                    { info -> info.address.uppercase(Locale.US) },
                ),
            )
    }

    fun rfcommTimeoutForCandidate(
        index: Int,
        address: String,
        isConnectedNow: Boolean,
        preferredAddress: String?,
    ): Long {
        val isPreferred = preferredAddress != null && address.equals(preferredAddress, ignoreCase = true)
        return if (isPreferred || isConnectedNow || index == 0) {
            PRIMARY_RFCOMM_TIMEOUT_MS
        } else {
            FALLBACK_RFCOMM_TIMEOUT_MS
        }
    }

    @SuppressLint("MissingPermission")
    fun listPairedIphonesForUi(context: Context): List<PairedIphoneItem> {
        emulatorMockPhones?.let { mock ->
            if (mock.isNotEmpty()) return mock
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        if (bonded.isEmpty()) return emptyList()
        val knownNames = loadKnownNames(context)
        val preferred = getPreferredAddress(context)
        val mru = getMruAddresses(context)
        val active = activeCarPlayMacUpper

        val rawList = bonded.mapNotNull { dev ->
            val addr = runCatching { dev.address }.getOrNull()?.uppercase(Locale.US) ?: return@mapNotNull null
            val btClass = runCatching { dev.bluetoothClass }.getOrNull()
            val uuids = runCatching {
                dev.uuids?.mapNotNull { it?.uuid?.toString()?.lowercase(Locale.US) }?.toSet()
            }.getOrNull().orEmpty()
            RawBondedDeviceInfo(
                address = addr,
                name = runCatching { dev.name }.getOrNull() ?: knownNames[addr],
                majorDeviceClass = btClass?.majorDeviceClass,
                deviceClass = btClass?.deviceClass,
                serviceUuidsLower = uuids,
                isConnectedNow = isDeviceConnectedReflective(dev),
            )
        }
        val sorted = sortCandidates(rawList, preferred, mru)
        return sorted.mapIndexed { idx, info ->
            val shortTail = info.address.takeLast(5)
            val label = info.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: knownNames[info.address]
                ?: "已配对手机 ($shortTail)"
            PairedIphoneItem(
                address = info.address,
                displayName = label,
                isBluetoothConnected = info.isConnectedNow,
                isPreferred = preferred != null && info.address.equals(preferred, ignoreCase = true),
                isActiveCarPlay = active != null && info.address.equals(active, ignoreCase = true),
                mruRank = idx,
            )
        }
    }

    private fun isDeviceConnectedReflective(device: BluetoothDevice): Boolean = runCatching {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as? Boolean == true
    }.getOrDefault(false)

    private fun loadKnownNames(context: Context): Map<String, String> {
        val raw = prefs(context).getString(KEY_NAME_MAP, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return buildMap {
            raw.lineSequence().forEach { line ->
                val parts = line.split('\t', limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    put(parts[0].trim().uppercase(Locale.US), parts[1].trim())
                }
            }
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val EXCLUDED_MAJOR_CLASSES = setOf(
        BluetoothClass.Device.Major.AUDIO_VIDEO,
        BluetoothClass.Device.Major.PERIPHERAL,
        BluetoothClass.Device.Major.IMAGING,
        BluetoothClass.Device.Major.WEARABLE,
        BluetoothClass.Device.Major.TOY,
        BluetoothClass.Device.Major.HEALTH,
        BluetoothClass.Device.Major.COMPUTER,
    )

    private val NON_PHONE_NAME_KEYWORDS = listOf(
        "airpods",
        "beats",
        "earbuds",
        "headset",
        "watch",
        "obd",
        "elm327",
        "vgate",
        "carplaybox",
        "keyboard",
        "mouse",
        "gamepad",
    )
}
