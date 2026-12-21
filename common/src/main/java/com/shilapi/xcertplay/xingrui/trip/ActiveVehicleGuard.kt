package com.shilapi.xcertplay.xingrui.trip

import com.shilapi.xcertplay.xingrui.core.ObfuscatedVault
import java.util.Locale
import kotlin.math.abs

/**
 * 全车主动护车预警 + 挂 P 档/熄火未开主驾门 <30ms 防漏锁监测引擎：
 * 严格对齐 25 款吉利星瑞已破案实车 VHAL 属性：
 * - 四轮胎温：0x2140A460..0x2140A463（raw - 40 ℃），单胎 >=75℃ 过热或同轴温差 >=12℃ 预警；
 * - 冷车机油温：<50℃ 且发动机转速 >2500 rpm 温柔热车提示；
 * - 12V 蓄电池低电压：0x21408006（raw / 10.0 V），raw < 118（<11.8V）亏电预警；
 * - 油箱盖未关（0x11200308）/ 防滑系统介入（ABS / Traction Control）；
 * - 挂 P 档 / 熄火未开主驾门窗口检测到四门、后备箱或四窗/天窗任一未关严，立即触发防漏锁告警回调与「一键升齐四窗」按钮。
 */
class ActiveVehicleGuard(
    private val alertCooldownMs: Long = DEFAULT_ALERT_COOLDOWN_MS,
    private val maxUnclosedLeakAlerts: Int = MAX_UNCLOSED_LEAK_ALERTS,
    private val onUnclosedLeakAlert: (UnclosedLeakAlert) -> Unit = {},
) {
    enum class AlertSeverity {
        INFO,
        WARNING,
        CRITICAL,
    }

    enum class AlertKind {
        TIRE_OVERHEAT,
        TIRE_AXLE_TEMP_DELTA,
        COLD_OIL_HIGH_RPM,
        BATTERY_12V_LOW,
        FUEL_DOOR_OPEN,
        TRACTION_OR_ABS_ACTIVE,
        UNCLOSED_DOOR_OR_WINDOW,
    }

    data class GuardAlert(
        val kind: AlertKind,
        val severity: AlertSeverity,
        val title: String,
        val detail: String,
        val timestampMs: Long,
        val showCloseAllWindowsAction: Boolean = false,
        val unclosedItems: List<String> = emptyList(),
    )

    data class UnclosedLeakAlert(
        val items: List<String>,
        val hasOpenWindows: Boolean,
        val voicePromptText: String,
        val timestampMs: Long,
    )

    /** 完整车况输入快照（既可直接填入已解码值，也可经 fromRawSignals 转换实车原始寄存器值）。 */
    data class VehicleGuardInput(
        val timestampMs: Long,
        val tireTempFlC: Int? = null,
        val tireTempFrC: Int? = null,
        val tireTempRlC: Int? = null,
        val tireTempRrC: Int? = null,
        val engineOilTempC: Float? = null,
        val engineRpm: Int? = null,
        val battery12vRaw: Int? = null,
        val fuelDoorOpen: Boolean = false,
        val absActive: Boolean = false,
        val tractionControlActive: Boolean = false,
        val isGearPark: Boolean = false,
        val isIgnitionOffPreDoorWindow: Boolean = false,
        val driverDoorOpen: Boolean = false,
        val passengerDoorOpen: Boolean = false,
        val rearLeftDoorOpen: Boolean = false,
        val rearRightDoorOpen: Boolean = false,
        val trunkOpen: Boolean = false,
        val windowFlOpenPct: Int = 0,
        val windowFrOpenPct: Int = 0,
        val windowRlOpenPct: Int = 0,
        val windowRrOpenPct: Int = 0,
        val sunroofOpenPct: Int = 0,
    )

    private val lock = Any()
    private val lastAlertEmitMs = HashMap<AlertKind, Long>()
    private var activeLeakKeys: Set<String> = emptySet()
    private var leakAlertCount: Int = 0
    private var leakSuppressed: Boolean = false

    /** 用户手动点击横幅「知道了」或「四窗全关」时，对当前同一次未关门窗会话立即静音，不因升窗百分比跳变复发。 */
    fun suppressCurrentLeakAlert() {
        synchronized(lock) {
            if (activeLeakKeys.isNotEmpty()) {
                leakSuppressed = true
            }
        }
    }

    /**
     * 评估当前一帧车况，返回按优先级排序的灵动岛告警列表（第 0 条为最高优先展示条）。
     * 当挂 P 档 / 熄火未开主驾门窗口检测到门窗未关严且状态首次出现或变更时，同步触发 onUnclosedLeakAlert。
     */
    fun evaluate(input: VehicleGuardInput): List<GuardAlert> {
        val alerts = mutableListOf<GuardAlert>()

        // 1. 四轮胎温过热（>=75°C）与同轴温差异常（>=12°C）
        val wheels = listOf(
            "左前轮" to input.tireTempFlC,
            "右前轮" to input.tireTempFrC,
            "左后轮" to input.tireTempRlC,
            "右后轮" to input.tireTempRrC,
        )
        val overheated = wheels.filter { (_, temp) -> temp != null && temp >= TIRE_OVERHEAT_THRESHOLD_C }
        if (overheated.isNotEmpty()) {
            val detail = overheated.joinToString("、") { (name, t) -> "$name ${t}°C" }
            alerts += GuardAlert(
                kind = AlertKind.TIRE_OVERHEAT,
                severity = AlertSeverity.CRITICAL,
                title = "胎温过热预警",
                detail = "$detail（≥${TIRE_OVERHEAT_THRESHOLD_C}°C），请减速靠边降温防爆胎",
                timestampMs = input.timestampMs,
            )
        } else {
            val frontDelta = axleDelta(input.tireTempFlC, input.tireTempFrC)
            val rearDelta = axleDelta(input.tireTempRlC, input.tireTempRrC)
            val deltaParts = mutableListOf<String>()
            if (frontDelta != null && frontDelta >= TIRE_AXLE_DELTA_THRESHOLD_C) {
                deltaParts += "前轴温差 ${frontDelta}°C（左前 ${input.tireTempFlC}°C / 右前 ${input.tireTempFrC}°C）"
            }
            if (rearDelta != null && rearDelta >= TIRE_AXLE_DELTA_THRESHOLD_C) {
                deltaParts += "后轴温差 ${rearDelta}°C（左后 ${input.tireTempRlC}°C / 右后 ${input.tireTempRrC}°C）"
            }
            if (deltaParts.isNotEmpty()) {
                alerts += GuardAlert(
                    kind = AlertKind.TIRE_AXLE_TEMP_DELTA,
                    severity = AlertSeverity.WARNING,
                    title = "同轴胎温偏差异常",
                    detail = deltaParts.joinToString("；"),
                    timestampMs = input.timestampMs,
                )
            }
        }

        // 2. 12V 电瓶低电压亏电预警（0x21408006 raw < 118 即 < 11.8V）
        val rawBatt = input.battery12vRaw
        if (rawBatt != null && rawBatt in 1 until BATTERY_12V_LOW_RAW_THRESHOLD) {
            val volts = decodeBattery12vVolts(rawBatt)
            val sev = if (rawBatt < BATTERY_12V_CRITICAL_RAW_THRESHOLD) {
                AlertSeverity.CRITICAL
            } else {
                AlertSeverity.WARNING
            }
            alerts += GuardAlert(
                kind = AlertKind.BATTERY_12V_LOW,
                severity = sev,
                title = "12V 电瓶亏电预警",
                detail = String.format(Locale.US, "当前 %.1fV（低于 11.8V），请勿熄火长听音乐", volts),
                timestampMs = input.timestampMs,
            )
        }

        // 3. 挂 P 档 / 熄火未开主驾门窗口防漏锁监测
        val inPreExitWindow = (input.isGearPark || input.isIgnitionOffPreDoorWindow) && !input.driverDoorOpen
        if (inPreExitWindow) {
            val unclosedDoors = mutableListOf<String>()
            val unclosedKeys = LinkedHashSet<String>()
            if (input.passengerDoorOpen) {
                unclosedDoors += "副驾门"
                unclosedKeys += "door_pax"
            }
            if (input.rearLeftDoorOpen) {
                unclosedDoors += "左后门"
                unclosedKeys += "door_rl"
            }
            if (input.rearRightDoorOpen) {
                unclosedDoors += "右后门"
                unclosedKeys += "door_rr"
            }
            if (input.trunkOpen) {
                unclosedDoors += "后备箱"
                unclosedKeys += "trunk"
            }

            val unclosedWindows = mutableListOf<String>()
            if (input.windowFlOpenPct > 0) {
                unclosedWindows += "主驾窗(${input.windowFlOpenPct}%)"
                unclosedKeys += "win_fl"
            }
            if (input.windowFrOpenPct > 0) {
                unclosedWindows += "副驾窗(${input.windowFrOpenPct}%)"
                unclosedKeys += "win_fr"
            }
            if (input.windowRlOpenPct > 0) {
                unclosedWindows += "左后窗(${input.windowRlOpenPct}%)"
                unclosedKeys += "win_rl"
            }
            if (input.windowRrOpenPct > 0) {
                unclosedWindows += "右后窗(${input.windowRrOpenPct}%)"
                unclosedKeys += "win_rr"
            }
            if (input.sunroofOpenPct > 0) {
                unclosedWindows += "天窗(${input.sunroofOpenPct}%)"
                unclosedKeys += "sunroof"
            }

            val allUnclosed = unclosedDoors + unclosedWindows
            if (allUnclosed.isNotEmpty()) {
                val hasOpenWindows = unclosedWindows.isNotEmpty()
                val detail = "未关严：${allUnclosed.joinToString("、")}"
                val (shouldShowBanner, shouldDispatchVoice) = synchronized(lock) {
                    val lastTs = lastAlertEmitMs[AlertKind.UNCLOSED_DOOR_OR_WINDOW] ?: Long.MIN_VALUE
                    val isFirstInSession = activeLeakKeys.isEmpty()
                    val hasNewlyOpenedItem = !isFirstInSession && (unclosedKeys - activeLeakKeys).isNotEmpty()
                    val withinCap = leakAlertCount < maxUnclosedLeakAlerts

                    // 仅记录仍开着的键集合（不含实时百分比，避免升窗途中 15%->10%->5% 或 1% 抖动误判新状态）
                    activeLeakKeys = unclosedKeys.toSet()

                    when {
                        isFirstInSession && withinCap -> {
                            leakAlertCount = 1
                            leakSuppressed = false
                            lastAlertEmitMs[AlertKind.UNCLOSED_DOOR_OR_WINDOW] = input.timestampMs
                            true to true
                        }
                        hasNewlyOpenedItem && withinCap -> {
                            // 单次驻车内若有原本关着的门/窗新被打开且尚未达总 3 次上限，解除静音补报 1 次
                            leakAlertCount += 1
                            leakSuppressed = false
                            lastAlertEmitMs[AlertKind.UNCLOSED_DOOR_OR_WINDOW] = input.timestampMs
                            true to true
                        }
                        leakSuppressed -> false to false
                        else -> {
                            val cooled = (input.timestampMs - lastTs) >= alertCooldownMs
                            if (cooled && withinCap) {
                                leakAlertCount += 1
                                lastAlertEmitMs[AlertKind.UNCLOSED_DOOR_OR_WINDOW] = input.timestampMs
                                true to true
                            } else if (cooled && !withinCap) {
                                // 已达 3 次提醒上限且本轮展示窗口已过：彻底静音并自动撤下横幅
                                leakSuppressed = true
                                false to false
                            } else {
                                true to false
                            }
                        }
                    }
                }
                if (shouldShowBanner) {
                    alerts += GuardAlert(
                        kind = AlertKind.UNCLOSED_DOOR_OR_WINDOW,
                        severity = AlertSeverity.CRITICAL,
                        title = "离车防漏锁提醒",
                        detail = detail,
                        timestampMs = input.timestampMs,
                        showCloseAllWindowsAction = hasOpenWindows,
                        unclosedItems = allUnclosed,
                    )
                }
                if (shouldDispatchVoice) {
                    val voice = "注意，${allUnclosed.joinToString("、")}未关严"
                    onUnclosedLeakAlert(
                        UnclosedLeakAlert(
                            items = allUnclosed,
                            hasOpenWindows = hasOpenWindows,
                            voicePromptText = voice,
                            timestampMs = input.timestampMs,
                        ),
                    )
                }
            } else {
                synchronized(lock) {
                    activeLeakKeys = emptySet()
                    leakAlertCount = 0
                    leakSuppressed = false
                }
            }
        } else {
            synchronized(lock) {
                activeLeakKeys = emptySet()
                leakAlertCount = 0
                leakSuppressed = false
            }
        }

        // 4. 油箱盖未关
        if (input.fuelDoorOpen) {
            alerts += GuardAlert(
                kind = AlertKind.FUEL_DOOR_OPEN,
                severity = if (input.isGearPark) AlertSeverity.WARNING else AlertSeverity.CRITICAL,
                title = "油箱盖未关",
                detail = "检测到油箱盖处于开启状态，请确认扣紧",
                timestampMs = input.timestampMs,
            )
        }

        // 5. 雨雪湿滑 ABS / 防滑系统介入
        if (input.absActive || input.tractionControlActive) {
            val sysName = when {
                input.absActive && input.tractionControlActive -> "ABS 与防滑系统"
                input.absActive -> "ABS 防抱死"
                else -> "TCS 车身防滑"
            }
            alerts += GuardAlert(
                kind = AlertKind.TRACTION_OR_ABS_ACTIVE,
                severity = AlertSeverity.WARNING,
                title = "路面湿滑 · $sysName 介入",
                detail = "抓地力下降，请平稳控速并拉大车距",
                timestampMs = input.timestampMs,
            )
        }

        // 6. 冬季冷车机油温保护（<50°C 且转速 >2500 rpm）
        val oilTemp = input.engineOilTempC
        val rpm = input.engineRpm
        if (oilTemp != null && rpm != null && oilTemp < COLD_OIL_TEMP_THRESHOLD_C && rpm > COLD_OIL_HIGH_RPM_THRESHOLD) {
            alerts += GuardAlert(
                kind = AlertKind.COLD_OIL_HIGH_RPM,
                severity = AlertSeverity.INFO,
                title = "冷车温柔热车提示",
                detail = String.format(Locale.US, "机油 %.0f°C · 转速 %d rpm，建议缓踩油门待油温升至 50°C", oilTemp, rpm),
                timestampMs = input.timestampMs,
            )
        }

        return alerts.sortedByDescending { priorityScore(it) }
    }

    private fun axleDelta(left: Int?, right: Int?): Int? {
        if (left == null || right == null) return null
        return abs(left - right)
    }

    private fun priorityScore(alert: GuardAlert): Int {
        val sevBase = when (alert.severity) {
            AlertSeverity.CRITICAL -> 300
            AlertSeverity.WARNING -> 200
            AlertSeverity.INFO -> 100
        }
        val kindBonus = when (alert.kind) {
            AlertKind.TIRE_OVERHEAT -> 60
            AlertKind.UNCLOSED_DOOR_OR_WINDOW -> 55
            AlertKind.TRACTION_OR_ABS_ACTIVE -> 45
            AlertKind.FUEL_DOOR_OPEN -> 40
            AlertKind.BATTERY_12V_LOW -> 35
            AlertKind.TIRE_AXLE_TEMP_DELTA -> 30
            AlertKind.COLD_OIL_HIGH_RPM -> 10
        }
        return sevBase + kindBonus
    }

    companion object {
        // 实车私有属性 ID 经 ObfuscatedVault 运行期解码，杜绝 const val 字面量明文内联进 DEX
        val PROP_TIRE_TEMP_FL: Int get() = ObfuscatedVault.propTireTempFl
        val PROP_TIRE_TEMP_FR: Int get() = ObfuscatedVault.propTireTempFr
        val PROP_TIRE_TEMP_RL: Int get() = ObfuscatedVault.propTireTempRl
        val PROP_TIRE_TEMP_RR: Int get() = ObfuscatedVault.propTireTempRr
        val PROP_BATTERY_12V_RAW: Int get() = ObfuscatedVault.propBattery12vVendor
        const val PROP_ENGINE_OIL_TEMP = 0x11600304
        const val PROP_FUEL_DOOR_OPEN = 0x11200308

        const val TIRE_TEMP_OFFSET_C = 40
        const val TIRE_OVERHEAT_THRESHOLD_C = 75
        const val TIRE_AXLE_DELTA_THRESHOLD_C = 12
        const val COLD_OIL_TEMP_THRESHOLD_C = 50.0f
        const val COLD_OIL_HIGH_RPM_THRESHOLD = 2500
        const val BATTERY_12V_LOW_RAW_THRESHOLD = 118 // < 11.8V
        const val BATTERY_12V_CRITICAL_RAW_THRESHOLD = 114 // < 11.4V
        const val DEFAULT_ALERT_COOLDOWN_MS = 10_000L
        const val MAX_UNCLOSED_LEAK_ALERTS = 3

        /** 实车四轮胎温解码：raw - 40 ℃（属性 0x2140A460..463）。 */
        fun decodeRawTireTempCelsius(raw: Int): Int = raw - TIRE_TEMP_OFFSET_C

        /** 实车 12V 蓄电池电压解码：raw / 10.0 V（属性 0x21408006）。 */
        fun decodeBattery12vVolts(raw: Int): Double = raw / 10.0
    }
}
