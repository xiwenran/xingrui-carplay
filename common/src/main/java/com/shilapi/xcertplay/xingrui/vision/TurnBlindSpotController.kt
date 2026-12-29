package com.shilapi.xcertplay.xingrui.vision

import com.shilapi.xcertplay.xingrui.vision.BdstarEvsSurfaceClient.EvsCameraViewMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 25 款吉利星瑞低速转向补盲与原车全屏 360 零冲突避让纯 JVM 可测状态机：
 * 1) 转向灯信号精确解码：
 *    - 吉利 Vendor 左转向灯 `0x2140209C == 1`、右转向灯 `0x2140209D == 1`（静止值为 `2`，严禁用 `!= 0` 判亮！）；
 *    - 兼容标准转向灯 `0x11400408` E02 反序映射（`0=关, 2=左转, 1=右转, 3=双闪`）；
 * 2) 双闪抑制：左右灯同时 `== 1` 或标准 `0x11400408 == 3` 时立即抑制单侧补盲，并保持关闭后防抖冷却；
 * 3) 低速门禁：融合标准 `0x11600207` 与吉利 Vendor 回调 `0x2140A258 * 0.05625f km/h`，仅在 `< 35 km/h` 触发；
 * 4) 1800ms 关灯防闪烁保持窗口：转向灯熄灭拍无缝保持画面，超期平滑收起；
 * 5) 原车全屏 360 零冲突避让：
 *    - `0x2140A654 == 3`（支持冷启动直读 + 回调）、回调 `0x2140A668 == 1`（严禁静态直读 `0x2140A668`）、
 *      `VIDEO_REQUEST_AVM` 非零、或挂 `R` 档（含退 `R` 档 `1200ms` 迟滞）时，
 *      立即隐藏补盲浮窗且置 `mayAttachEvsStream = false` 暂停 `bdstar.render.engine` 重绑；
 * 6) `STRMODE` 熄火断电：立即清空状态、隐藏浮窗并禁止重绑。
 */
class TurnBlindSpotController(
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val maxTriggerSpeedKmh: Float = DEFAULT_MAX_TRIGGER_SPEED_KMH,
    private val turnHoldMs: Long = TURN_HOLD_MS,
    private val reverseHysteresisMs: Long = REVERSE_HYSTERESIS_MS,
    private val hazardCooldownMs: Long = HAZARD_SUPPRESS_COOLDOWN_MS,
) {
    enum class BlindSpotSide {
        NONE,
        LEFT,
        RIGHT,
    }

    enum class SuppressionReason {
        NONE,
        FEATURE_DISABLED,
        HAZARD_ACTIVE,
        SPEED_UNKNOWN,
        SPEED_TOO_HIGH,
        OEM_AVM_ACTIVE,
        REVERSE_GEAR_HOLD,
        STR_SHUTDOWN,
    }

    data class TurnBlindSpotState(
        val visible: Boolean = false,
        val activeSide: BlindSpotSide = BlindSpotSide.NONE,
        val recommendedCameraMode: EvsCameraViewMode = EvsCameraViewMode.QUAD_ALL,
        val isHoldingAfterLampOff: Boolean = false,
        val holdRemainingMs: Long = 0L,
        val oemAvmConflictActive: Boolean = false,
        val mayAttachEvsStream: Boolean = true,
        val currentSpeedKmh: Float = 0f,
        val suppressionReason: SuppressionReason = SuppressionReason.NONE,
    )

    private val lock = Any()
    private val _state = MutableStateFlow(TurnBlindSpotState())
    val state: StateFlow<TurnBlindSpotState> = _state.asStateFlow()

    private var enabled: Boolean = true
    private var strShutdown: Boolean = false

    // 转向灯双路状态
    private var vendorLeftRaw: Int? = null
    private var vendorRightRaw: Int? = null
    private var stdTurnRaw: Int? = null

    // 双路车速融合
    private var stdSpeedKmh: Float? = null
    private var stdSpeedAtMs: Long = Long.MIN_VALUE
    private var vendorSpeedKmh: Float? = null
    private var vendorSpeedAtMs: Long = Long.MIN_VALUE

    // 原车全屏 360 & R 档避让
    private var currentGearRaw: Int = GEAR_PARK
    private var reverseHoldUntilMs: Long = 0L
    private var avmDisplaySwitchRaw: Int? = null // 0x2140A654: 3=开, 4=关
    private var avmShowModeCallbackRaw: Int? = null // 0x2140A668(仅回调): 1=开, 0/3=关
    private var factoryVideoRequestActive: Boolean = false

    // 保持与双闪冷却计时
    private var latchedSide: BlindSpotSide = BlindSpotSide.NONE
    private var holdDeadlineMs: Long = 0L
    private var hazardCooldownUntilMs: Long = 0L

    fun setEnabled(enabled: Boolean): TurnBlindSpotState = synchronized(lock) {
        this.enabled = enabled
        if (!enabled) {
            clearHoldLocked()
        }
        recomputeLocked(nowMillis())
    }

    /** 吉利 Vendor 左转向灯 `0x2140209C`（1=亮, 0/2=灭，严禁用 !=0）。 */
    fun onVendorLampLeft(raw: Int): TurnBlindSpotState = synchronized(lock) {
        strShutdown = false
        vendorLeftRaw = raw
        recomputeLocked(nowMillis())
    }

    /** 吉利 Vendor 右转向灯 `0x2140209D`（1=亮, 0/2=灭，严禁用 !=0）。 */
    fun onVendorLampRight(raw: Int): TurnBlindSpotState = synchronized(lock) {
        strShutdown = false
        vendorRightRaw = raw
        recomputeLocked(nowMillis())
    }

    /** 标准转向灯 `0x11400408`（E02 反序：0=关, 2=左转, 1=右转, 3=双闪）。 */
    fun onStandardTurnSignal(raw: Int): TurnBlindSpotState = synchronized(lock) {
        strShutdown = false
        stdTurnRaw = raw
        recomputeLocked(nowMillis())
    }

    /** 标准车速 `0x11600207`（km/h）。 */
    fun onStandardSpeedKmh(speedKmh: Float): TurnBlindSpotState = synchronized(lock) {
        if (speedKmh.isFinite() && speedKmh in 0f..MAX_VALID_SPEED_KMH) {
            stdSpeedKmh = speedKmh
            stdSpeedAtMs = nowMillis()
        }
        recomputeLocked(nowMillis())
    }

    /** 吉利 Vendor 车速回调 `0x2140A258`（换算 `raw * 0.05625f km/h`）。 */
    fun onVendorSpeedCallback(raw: Int): TurnBlindSpotState = synchronized(lock) {
        val decoded = decodeGeelyVendorSpeedKmh(raw)
        if (decoded != null) {
            vendorSpeedKmh = decoded
            vendorSpeedAtMs = nowMillis()
        }
        recomputeLocked(nowMillis())
    }

    /** 挡位变化 `0x11400401`（1=N, 2=R, 4=P, 8=D）；挂 R 档立即避让，退 R 档维持 1200ms 迟滞。 */
    fun onGearChanged(gearRaw: Int): TurnBlindSpotState = synchronized(lock) {
        val now = nowMillis()
        val prev = currentGearRaw
        currentGearRaw = gearRaw
        if (gearRaw == GEAR_REVERSE) {
            reverseHoldUntilMs = now + reverseHysteresisMs
            clearHoldLocked()
        } else if (prev == GEAR_REVERSE) {
            reverseHoldUntilMs = maxOf(reverseHoldUntilMs, now + reverseHysteresisMs)
            clearHoldLocked()
        }
        recomputeLocked(now)
    }

    /** 原车 360 开关 `0x2140A654`（3=原车 360 开, 4=关，支持静态直读与回调）。 */
    fun onAvmDisplaySwitchChanged(raw: Int): TurnBlindSpotState = synchronized(lock) {
        avmDisplaySwitchRaw = raw
        if (raw == AVM_SWITCH_OPEN) {
            clearHoldLocked()
        }
        recomputeLocked(nowMillis())
    }

    /**
     * 原车 360 显示状态回调 `0x2140A668` / `0x214001C2`（1=原车 360 显示中, 0/3=空闲）。
     * **注意**：`0x2140A668` 严禁静态 `getProperty` 直读，仅允许由 VHAL `onChangeEvent` 回调喂入！
     */
    fun onAvmShowModeCallback(raw: Int): TurnBlindSpotState = synchronized(lock) {
        avmShowModeCallbackRaw = raw
        if (!isOemAvmModeIdle(raw)) {
            clearHoldLocked()
        }
        recomputeLocked(nowMillis())
    }

    /** 系统属性 `VIDEO_REQUEST_AVM` 变化（非空且非 `"0"` 表示原车正在请求 AVM 视频流）。 */
    fun onFactoryVideoRequestPropChanged(propValue: String?): TurnBlindSpotState = synchronized(lock) {
        factoryVideoRequestActive = isFactoryAvmRequested(propValue)
        if (factoryVideoRequestActive) {
            clearHoldLocked()
        }
        recomputeLocked(nowMillis())
    }

    /** 推进 1800ms 关灯保持窗口、1200ms 退 R 档迟滞与双闪冷却计时。 */
    fun tick(): TurnBlindSpotState = synchronized(lock) {
        recomputeLocked(nowMillis())
    }

    /** `STRMODE` 熄火断电：立即隐藏、清空保持窗口并禁止重绑共享流。 */
    fun onStrSleepShutdown(): TurnBlindSpotState = synchronized(lock) {
        strShutdown = true
        vendorLeftRaw = null
        vendorRightRaw = null
        stdTurnRaw = null
        clearHoldLocked()
        hazardCooldownUntilMs = 0L
        reverseHoldUntilMs = 0L
        val next = TurnBlindSpotState(
            visible = false,
            activeSide = BlindSpotSide.NONE,
            recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
            isHoldingAfterLampOff = false,
            holdRemainingMs = 0L,
            oemAvmConflictActive = false,
            mayAttachEvsStream = false,
            currentSpeedKmh = resolveFusedSpeedKmhLocked(),
            suppressionReason = SuppressionReason.STR_SHUTDOWN,
        )
        _state.value = next
        next
    }

    /** `STRMODE` 唤醒通电：解除休眠封锁并按当前挡位/原车 360 状态重算 `mayAttachEvsStream`。 */
    fun onExitStrWake(): TurnBlindSpotState = synchronized(lock) {
        strShutdown = false
        recomputeLocked(nowMillis())
    }

    private fun recomputeLocked(now: Long): TurnBlindSpotState {
        val speedKmh = resolveFusedSpeedKmhLocked()
        if (strShutdown) {
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = false,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.STR_SHUTDOWN,
            )
            _state.value = next
            return next
        }

        // 1) 原车全屏 360 与 R 档（含退 R 档 1200ms 迟滞）冲突判定：命中即隐藏浮窗并禁止重绑
        val inReverseHold = currentGearRaw == GEAR_REVERSE || now < reverseHoldUntilMs
        val oemDisplayOpen = avmDisplaySwitchRaw == AVM_SWITCH_OPEN
        val oemShowModeOpen = avmShowModeCallbackRaw?.let { !isOemAvmModeIdle(it) } == true
        val oemAvmOpen = oemDisplayOpen || oemShowModeOpen || factoryVideoRequestActive
        val conflictActive = inReverseHold || oemAvmOpen
        val mayAttach = !conflictActive

        if (conflictActive) {
            clearHoldLocked()
            val reason = if (inReverseHold) {
                SuppressionReason.REVERSE_GEAR_HOLD
            } else {
                SuppressionReason.OEM_AVM_ACTIVE
            }
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                isHoldingAfterLampOff = false,
                holdRemainingMs = 0L,
                oemAvmConflictActive = true,
                mayAttachEvsStream = false,
                currentSpeedKmh = speedKmh,
                suppressionReason = reason,
            )
            _state.value = next
            return next
        }

        if (!enabled) {
            clearHoldLocked()
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = true,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.FEATURE_DISABLED,
            )
            _state.value = next
            return next
        }

        // 2) 解码当前左/右灯与双闪（Vendor 0x2140209C/9D == 1 优先，同时融合标准 0x11400408 E02 反序）
        val vendorLeftOn = vendorLeftRaw == VENDOR_LAMP_ON
        val vendorRightOn = vendorRightRaw == VENDOR_LAMP_ON
        val stdHazardOn = stdTurnRaw == STD_TURN_HAZARD
        val stdLeftOn = stdTurnRaw == STD_TURN_LEFT
        val stdRightOn = stdTurnRaw == STD_TURN_RIGHT

        val hazardNow = (vendorLeftOn && vendorRightOn) || stdHazardOn
        if (hazardNow) {
            hazardCooldownUntilMs = now + hazardCooldownMs
            clearHoldLocked()
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = true,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.HAZARD_ACTIVE,
            )
            _state.value = next
            return next
        }

        if (now < hazardCooldownUntilMs) {
            clearHoldLocked()
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = true,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.HAZARD_ACTIVE,
            )
            _state.value = next
            return next
        }

        // 3) 车速门禁：必须已收到有效车速样本且严格 < 35 km/h 才允许触发（缺省不盲当作 0 km/h，超速立即收起）
        if (!hasObservedSpeedSampleLocked()) {
            clearHoldLocked()
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = true,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.SPEED_UNKNOWN,
            )
            _state.value = next
            return next
        }
        if (speedKmh >= maxTriggerSpeedKmh) {
            clearHoldLocked()
            val next = TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                oemAvmConflictActive = false,
                mayAttachEvsStream = true,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.SPEED_TOO_HIGH,
            )
            _state.value = next
            return next
        }

        // 4) 单侧转向识别与 1800ms 关灯防闪烁保持窗口
        val vendorObserved = vendorLeftRaw != null || vendorRightRaw != null
        val liveSide = when {
            vendorLeftOn -> BlindSpotSide.LEFT
            vendorRightOn -> BlindSpotSide.RIGHT
            !vendorObserved && stdLeftOn -> BlindSpotSide.LEFT
            !vendorObserved && stdRightOn -> BlindSpotSide.RIGHT
            vendorObserved && stdLeftOn && vendorRightRaw != VENDOR_LAMP_ON -> BlindSpotSide.LEFT
            vendorObserved && stdRightOn && vendorLeftRaw != VENDOR_LAMP_ON -> BlindSpotSide.RIGHT
            else -> BlindSpotSide.NONE
        }

        val next = if (liveSide != BlindSpotSide.NONE) {
            latchedSide = liveSide
            holdDeadlineMs = 0L
            TurnBlindSpotState(
                visible = true,
                activeSide = liveSide,
                recommendedCameraMode = cameraModeForSide(liveSide),
                isHoldingAfterLampOff = false,
                holdRemainingMs = 0L,
                oemAvmConflictActive = false,
                mayAttachEvsStream = mayAttach,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.NONE,
            )
        } else if (latchedSide != BlindSpotSide.NONE) {
            // 转向灯刚熄灭（闪烁灭拍或拨杆归位）：启动 / 继续 1800ms 防闪烁保持窗口
            if (holdDeadlineMs == 0L) {
                holdDeadlineMs = now + turnHoldMs
            }
            val remaining = holdDeadlineMs - now
            if (remaining > 0L) {
                TurnBlindSpotState(
                    visible = true,
                    activeSide = latchedSide,
                    recommendedCameraMode = cameraModeForSide(latchedSide),
                    isHoldingAfterLampOff = true,
                    holdRemainingMs = remaining,
                    oemAvmConflictActive = false,
                    mayAttachEvsStream = mayAttach,
                    currentSpeedKmh = speedKmh,
                    suppressionReason = SuppressionReason.NONE,
                )
            } else {
                clearHoldLocked()
                TurnBlindSpotState(
                    visible = false,
                    activeSide = BlindSpotSide.NONE,
                    recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                    isHoldingAfterLampOff = false,
                    holdRemainingMs = 0L,
                    oemAvmConflictActive = false,
                    mayAttachEvsStream = mayAttach,
                    currentSpeedKmh = speedKmh,
                    suppressionReason = SuppressionReason.NONE,
                )
            }
        } else {
            TurnBlindSpotState(
                visible = false,
                activeSide = BlindSpotSide.NONE,
                recommendedCameraMode = EvsCameraViewMode.QUAD_ALL,
                isHoldingAfterLampOff = false,
                holdRemainingMs = 0L,
                oemAvmConflictActive = false,
                mayAttachEvsStream = mayAttach,
                currentSpeedKmh = speedKmh,
                suppressionReason = SuppressionReason.NONE,
            )
        }
        _state.value = next
        return next
    }

    private fun hasObservedSpeedSampleLocked(): Boolean =
        stdSpeedKmh != null || vendorSpeedKmh != null

    private fun resolveFusedSpeedKmhLocked(): Float {
        val std = stdSpeedKmh
        val vendor = vendorSpeedKmh
        return when {
            std != null && vendor != null -> {
                val delta = kotlin.math.abs(stdSpeedAtMs - vendorSpeedAtMs)
                if (delta <= SPEED_FUSION_FRESH_WINDOW_MS) {
                    maxOf(std, vendor)
                } else if (vendorSpeedAtMs >= stdSpeedAtMs) {
                    vendor
                } else {
                    std
                }
            }
            vendor != null -> vendor
            std != null -> std
            else -> 0f
        }
    }

    private fun clearHoldLocked() {
        latchedSide = BlindSpotSide.NONE
        holdDeadlineMs = 0L
    }

    companion object {
        // 实车 VHAL 属性 ID（对齐 re_notes_3_bdstar_360_signals.md）
        const val PROP_LAMP_LEFT = 0x2140209C
        const val PROP_LAMP_RIGHT = 0x2140209D
        const val PROP_STD_TURN_SIGNAL = 0x11400408
        const val PROP_STD_VEHICLE_SPEED = 0x11600207
        const val PROP_GEELY_VENDOR_SPEED = 0x2140A258
        const val PROP_CURRENT_GEAR = 0x11400401
        const val PROP_AVM_DISPLAY_SWITCH = 0x2140A654
        /** 仅允许通过 VHAL 回调订阅消费，严禁静态调用 getProperty 直读！ */
        const val PROP_AVM_SHOW_MODE_CALLBACK_ONLY = 0x2140A668
        const val PROP_AVM_SIAVM_SWITCH = 0x214001C2

        const val SYSPROP_VIDEO_REQUEST_AVM = "VIDEO_REQUEST_AVM"

        // 实车精确枚举值
        const val VENDOR_LAMP_ON = 1
        const val VENDOR_LAMP_OFF_IDLE = 2

        const val STD_TURN_OFF = 0
        const val STD_TURN_RIGHT = 1 // E02 反序：1=右
        const val STD_TURN_LEFT = 2  // E02 反序：2=左
        const val STD_TURN_HAZARD = 3

        const val GEAR_NEUTRAL = 1
        const val GEAR_REVERSE = 2
        const val GEAR_PARK = 4
        const val GEAR_DRIVE = 8

        const val AVM_SWITCH_OPEN = 3
        const val AVM_SWITCH_CLOSE = 4
        const val AVM_SHOW_MODE_OPEN = 1
        const val AVM_SHOW_MODE_IDLE_ZERO = 0
        const val AVM_SHOW_MODE_IDLE_CLOSED = 3

        const val GEELY_SPEED_SCALE_KMH = 0.05625f
        const val MAX_VALID_SPEED_KMH = 260.0f
        const val DEFAULT_MAX_TRIGGER_SPEED_KMH = 35.0f
        const val TURN_HOLD_MS = 1_800L
        const val REVERSE_HYSTERESIS_MS = 1_200L
        const val HAZARD_SUPPRESS_COOLDOWN_MS = 1_200L
        private const val SPEED_FUSION_FRESH_WINDOW_MS = 1_500L

        /** 吉利 Vendor 车速 0x2140A258 换算：`raw * 0.05625f km/h`，过滤负值与超 260km/h 非法值。 */
        fun decodeGeelyVendorSpeedKmh(raw: Int): Float? {
            if (raw < 0) return null
            val kmh = raw * GEELY_SPEED_SCALE_KMH
            return if (kmh in 0f..MAX_VALID_SPEED_KMH) kmh else null
        }

        /** 原车 360 显示模式（0x2140A668 / 0x214001C2）是否为空闲态：仅 0 或 3 为空闲。 */
        fun isOemAvmModeIdle(avmMode: Int): Boolean =
            avmMode == AVM_SHOW_MODE_IDLE_ZERO || avmMode == AVM_SHOW_MODE_IDLE_CLOSED

        /** 系统属性 `VIDEO_REQUEST_AVM` 是否指示原车正在请求 AVM 视频流。 */
        fun isFactoryAvmRequested(propValue: String?): Boolean {
            val trimmed = propValue?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            val num = trimmed.toIntOrNull()
            return if (num != null) num != 0 else true
        }

        fun cameraModeForSide(side: BlindSpotSide): EvsCameraViewMode = when (side) {
            BlindSpotSide.LEFT -> EvsCameraViewMode.LEFT
            BlindSpotSide.RIGHT -> EvsCameraViewMode.RIGHT
            BlindSpotSide.NONE -> EvsCameraViewMode.QUAD_ALL
        }
    }
}
