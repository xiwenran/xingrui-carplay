package com.shilapi.xcertplay.xingrui.core

import java.nio.charset.StandardCharsets

/**
 * 星瑞私有信号寄存器与反射入口运行期解码舱：
 * - 避免在 Release DEX 常量池中以明文暴露实车破案得到的私有 VHAL 属性 ID、ECARX 适配类名与电源广播名；
 * - 全流程 0 外部依赖、O(n) 轻量解码，搭配 R8 `-repackageclasses` 混淆显著提升静态逆向门槛。
 */
internal object ObfuscatedVault {
    private const val BASE_ID_MASK = 0x5E3A91C7

    private val ECARX_PREFIX_BYTES = intArrayOf(
        59, 28, 123, 231, 137, 228, 219, 47, 8, 5, 182, 148,
        237, 145, 51, 17, 73, 179, 146, 248, 204, 62, 36,
    )

    private val ECARX_SDK_PREFIX_BYTES = intArrayOf(
        94, 121, 30, 130, 236, 129, 190, 74, 109, 96, 216, 224, 138, 244,
    )

    private val ECARX_CAR_BYTES = intArrayOf(
        42, 13, 106, 246, 152, 245, 202, 62, 25, 20,
        167, 133, 252, 128, 34, 0, 88, 162, 131, 233,
        221, 47, 53, 95, 176, 152, 161, 227, 36, 108,
    )

    private val ECARX_WATCHER_BYTES = intArrayOf(
        76, 107, 12, 144, 254, 147, 172, 88, 127, 114,
        193, 227, 154, 230, 68, 102, 62, 196, 229, 143,
        187, 73, 83, 56, 222, 226, 141, 163, 81, 86,
        28, 241, 224, 138, 175, 123, 24, 36, 204, 232,
        139, 89, 61, 63, 16, 199, 235, 140, 90, 119,
        5, 25, 202, 244, 190, 82, 114, 30,
    )

    private val ECARX_CAR_SENSOR_BYTES = intArrayOf(
        17, 54, 81, 205, 163, 206, 241, 5, 34, 47, 156, 190,
        199, 187, 25, 59, 99, 153, 184, 210, 230, 20, 14, 100,
        139, 163, 154, 232, 27, 75, 123, 128, 160, 151, 223, 34,
        84, 94, 149, 185, 201, 14, 54,
    )

    private val ECARX_SENSOR_LISTENER_BYTES = intArrayOf(
        18, 53, 82, 206, 160, 205, 242, 6, 33, 44, 159, 189,
        196, 184, 26, 56, 96, 154, 187, 209, 229, 23, 13, 103,
        136, 160, 153, 235, 24, 72, 120, 131, 163, 148, 214, 19,
        64, 96, 128, 187, 203, 70, 14, 123, 104, 152, 168, 211,
        19, 6, 70, 99, 129, 187, 237, 1, 59,
    )

    private val ECARX_FUNC_WATCHER_BYTES = intArrayOf(
        19, 52, 83, 207, 161, 204, 243, 7, 32, 45, 158, 188,
        197, 185, 27, 57, 97, 155, 186, 208, 228, 22, 12, 102,
        137, 161, 152, 251, 29, 84, 111, 195, 153, 248, 255, 51,
        98, 122, 156, 182, 204, 10, 41, 71, 40, 190, 156, 200,
        14, 40, 90, 120, 155, 177, 212, 4, 36, 70, 115, 174,
        189, 243, 9, 37, 85, 105,
    )

    private val ECARX_DIM_INTERACTION_BYTES = intArrayOf(
        20, 51, 84, 200, 166, 203, 244, 0, 39, 42, 153, 187,
        194, 190, 28, 62, 102, 156, 189, 215, 227, 17, 11, 102,
        134, 185, 216, 240, 15, 69, 127, 139, 180, 200, 240, 41,
        77, 38, 177, 187, 210, 45, 47, 90, 110, 130, 188, 217,
        19, 37, 70, 120,
    )

    private val ANDROID_CAR_BYTES = intArrayOf(
        3, 39, 72, 129, 185, 212, 228, 73, 41, 112,
        134, 245, 253, 228, 26,
    )

    private val STRMODE_ACTION_BYTES = intArrayOf(
        27, 54, 81, 157, 178, 143, 245, 21, 34, 104,
        134, 179, 140, 248, 23, 39, 103, 138, 174, 145,
        234, 30, 91, 110, 148, 243, 235, 195, 32, 100,
        75, 167, 155,
    )

    private val AVNOFF_ACTION_BYTES = intArrayOf(
        24, 53, 82, 158, 177, 140, 246, 22, 33, 107,
        133, 176, 143, 251, 20, 36, 100, 137, 173, 146,
        233, 29, 88, 109, 151, 240, 250, 194, 63, 101,
        65, 166,
    )

    private val AVNON_ACTION_BYTES = intArrayOf(
        25, 52, 83, 159, 176, 141, 247, 23, 32, 106,
        132, 177, 142, 250, 21, 37, 101, 136, 172, 147,
        232, 28, 89, 108, 150, 241, 251, 195, 62, 100,
        72,
    )

    val ecarxPrefix: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x4B, ECARX_PREFIX_BYTES) }
    val ecarxSdkPrefix: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x2E, ECARX_SDK_PREFIX_BYTES) }
    val ecarxCarClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x5A, ECARX_CAR_BYTES) }
    val ecarxWatcherClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x3C, ECARX_WATCHER_BYTES) }
    val ecarxCarSensorClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x61, ECARX_CAR_SENSOR_BYTES) }
    val ecarxSensorListenerClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x62, ECARX_SENSOR_LISTENER_BYTES) }
    val ecarxFuncWatcherClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x63, ECARX_FUNC_WATCHER_BYTES) }
    val ecarxDimInteractionClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x64, ECARX_DIM_INTERACTION_BYTES) }
    val androidCarClass: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x71, ANDROID_CAR_BYTES) }
    val strmodeAction: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x6D, STRMODE_ACTION_BYTES) }
    val avnoffAction: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x6E, AVNOFF_ACTION_BYTES) }
    val avnonAction: String by lazy(LazyThreadSafetyMode.PUBLICATION) { decode(0x6F, AVNON_ACTION_BYTES) }

    fun ecarxApi(suffix: String): String = ecarxPrefix + suffix
    fun ecarxSdk(suffix: String): String = ecarxSdkPrefix + suffix

    val propFuelPercentVendor: Int get() = unmask(0x6E6B25BF, 0x11)
    val propCoolantTempVendor: Int get() = unmask(0x5D58109C, 0x22)
    val propBattery12vVendor: Int get() = unmask(0x4C4922F2, 0x33)
    val propTireTempFl: Int get() = unmask(0x3B3E71E3, 0x44)
    val propTireTempFr: Int get() = unmask(0x3A3F70E3, 0x45)
    val propTireTempRl: Int get() = unmask(0x393C73E3, 0x46)
    val propTireTempRr: Int get() = unmask(0x383D72E3, 0x47)
    val propDriveModeVendor: Int get() = unmask(0x2A2F6107, 0x55)

    fun unmask(masked: Int, salt: Int): Int {
        val spread = (salt and 0xFF) * 0x01010101
        return masked xor (BASE_ID_MASK xor spread)
    }

    fun decode(salt: Int, payload: IntArray): String {
        val out = ByteArray(payload.size)
        for (i in payload.indices) {
            val k = (salt xor ((i * 37 + 19) and 0xFF)) and 0xFF
            out[i] = (payload[i] xor k).toByte()
        }
        return String(out, StandardCharsets.UTF_8)
    }
}
