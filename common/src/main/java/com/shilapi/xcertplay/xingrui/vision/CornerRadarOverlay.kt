package com.shilapi.xcertplay.xingrui.vision

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs

/**
 * 橙色四角三级冗余雷达评估器与零重组光弧覆盖层：
 * 1) 4 个橙色高危保险杠包角（左前/右前/左后/右后）基准阈值：
 *    130cm 黄呼吸弧 -> 95cm 橙光弧+提前弹窗标记 -> <=55cm 红高频脉冲；
 *    相对正前/正后中间雷达（105/75/40cm）额外多留 15~25cm 反应余量；
 * 2) 低速 <15km/h 且 |steeringAngleDeg| > 120° 时，自动对前外摆角与后内轮差角动态上浮 +15cm
 *    （左转 +deg -> 右前角外摆 + 左后角内轮差；右转 -deg -> 左前角外摆 + 右后角内轮差）；
 * 3) UI 严格采用 Modifier.drawWithCache + lambda stateProvider 延迟读态，保证外层主容器 0 重组，
 *    严禁在 Android 9 上使用实时高斯模糊，以多层半透明描边光晕实现苹果液态玻璃光弧。
 */
enum class RadarZone(val isOrangeCorner: Boolean) {
    FRONT_LEFT(isOrangeCorner = true),
    FRONT_CENTER(isOrangeCorner = false),
    FRONT_RIGHT(isOrangeCorner = true),
    REAR_LEFT(isOrangeCorner = true),
    REAR_CENTER(isOrangeCorner = false),
    REAR_RIGHT(isOrangeCorner = true),
}

enum class RadarAlertLevel {
    NONE,
    YELLOW_BREATH,
    ORANGE_POPUP,
    RED_PULSE,
}

@Immutable
data class RadarThresholds(
    val yellowCm: Int,
    val orangeCm: Int,
    val redCm: Int,
    val dynamicBoostApplied: Boolean,
)

@Immutable
data class ZoneAlertState(
    val zone: RadarZone,
    val distanceCm: Int,
    val level: RadarAlertLevel,
    val thresholds: RadarThresholds,
    val shouldPopupWheelCard: Boolean,
    val shouldPlayBeep: Boolean,
)

/**
 * 8 颗雷达融合快照（正前/正后中段取左右中探头最小有效值；distanceCm <= 0 或 >= 999 表示无有效障碍）。
 * 约定 steeringAngleDeg > 0 为向左打方向，steeringAngleDeg < 0 为向右打方向。
 */
@Immutable
data class RadarDistanceSnapshot(
    val frontLeftCm: Int = NO_OBSTACLE_CM,
    val frontCenterCm: Int = NO_OBSTACLE_CM,
    val frontRightCm: Int = NO_OBSTACLE_CM,
    val rearLeftCm: Int = NO_OBSTACLE_CM,
    val rearCenterCm: Int = NO_OBSTACLE_CM,
    val rearRightCm: Int = NO_OBSTACLE_CM,
    val speedKmh: Float = 0f,
    val steeringAngleDeg: Float = 0f,
) {
    fun distanceFor(zone: RadarZone): Int = when (zone) {
        RadarZone.FRONT_LEFT -> frontLeftCm
        RadarZone.FRONT_CENTER -> frontCenterCm
        RadarZone.FRONT_RIGHT -> frontRightCm
        RadarZone.REAR_LEFT -> rearLeftCm
        RadarZone.REAR_CENTER -> rearCenterCm
        RadarZone.REAR_RIGHT -> rearRightCm
    }

    companion object {
        const val NO_OBSTACLE_CM = Int.MAX_VALUE
    }
}

@Immutable
data class CornerRadarEvaluation(
    val zones: Map<RadarZone, ZoneAlertState>,
    val popupCorner: RadarZone?,
    val anyRedPulse: Boolean,
    val anyActiveAlert: Boolean,
)

object CornerRadarEvaluator {
    // 4 个橙色高危包角基准三级阈值（cm）
    const val CORNER_YELLOW_CM = 130
    const val CORNER_ORANGE_CM = 95
    const val CORNER_RED_CM = 55

    // 正前 / 正后中间雷达基准三级阈值（cm）
    const val CENTER_YELLOW_CM = 105
    const val CENTER_ORANGE_CM = 75
    const val CENTER_RED_CM = 40

    // 低速大转角动态补偿条件与上浮余量
    const val LOW_SPEED_MAX_KMH = 15.0f
    const val LARGE_STEER_MIN_DEG = 120.0f
    const val DYNAMIC_SWING_BOOST_CM = 15

    /**
     * 低速 (<15km/h) 且大转角 (|angle| > 120°) 时返回受前外摆角与后内轮差影响的两个橙色高危角。
     */
    fun dynamicBoostedCorners(speedKmh: Float, steeringAngleDeg: Float): Set<RadarZone> {
        if (!speedKmh.isFinite() || !steeringAngleDeg.isFinite()) return emptySet()
        if (speedKmh < 0f || speedKmh >= LOW_SPEED_MAX_KMH) return emptySet()
        if (abs(steeringAngleDeg) <= LARGE_STEER_MIN_DEG) return emptySet()

        return if (steeringAngleDeg > 0f) {
            // 左打大方向：车头向右外摆（右前角） + 后轮向左内切（左后角内轮差）
            setOf(RadarZone.FRONT_RIGHT, RadarZone.REAR_LEFT)
        } else {
            // 右打大方向：车头向左外摆（左前角） + 后轮向右内切（右后角内轮差）
            setOf(RadarZone.FRONT_LEFT, RadarZone.REAR_RIGHT)
        }
    }

    fun thresholdsFor(
        zone: RadarZone,
        speedKmh: Float,
        steeringAngleDeg: Float,
    ): RadarThresholds {
        if (!zone.isOrangeCorner) {
            return RadarThresholds(
                yellowCm = CENTER_YELLOW_CM,
                orangeCm = CENTER_ORANGE_CM,
                redCm = CENTER_RED_CM,
                dynamicBoostApplied = false,
            )
        }
        val boosted = zone in dynamicBoostedCorners(speedKmh, steeringAngleDeg)
        val delta = if (boosted) DYNAMIC_SWING_BOOST_CM else 0
        return RadarThresholds(
            yellowCm = CORNER_YELLOW_CM + delta,
            orangeCm = CORNER_ORANGE_CM + delta,
            redCm = CORNER_RED_CM + delta,
            dynamicBoostApplied = boosted,
        )
    }

    fun evaluateZone(
        zone: RadarZone,
        distanceCm: Int,
        speedKmh: Float,
        steeringAngleDeg: Float,
    ): ZoneAlertState {
        val thresholds = thresholdsFor(zone, speedKmh, steeringAngleDeg)
        val level = when {
            distanceCm <= 0 || distanceCm > thresholds.yellowCm -> RadarAlertLevel.NONE
            distanceCm <= thresholds.redCm -> RadarAlertLevel.RED_PULSE
            distanceCm <= thresholds.orangeCm -> RadarAlertLevel.ORANGE_POPUP
            else -> RadarAlertLevel.YELLOW_BREATH
        }
        val shouldPopup = zone.isOrangeCorner &&
            (level == RadarAlertLevel.ORANGE_POPUP || level == RadarAlertLevel.RED_PULSE)
        val shouldBeep = level == RadarAlertLevel.RED_PULSE
        return ZoneAlertState(
            zone = zone,
            distanceCm = distanceCm,
            level = level,
            thresholds = thresholds,
            shouldPopupWheelCard = shouldPopup,
            shouldPlayBeep = shouldBeep,
        )
    }

    fun evaluate(snapshot: RadarDistanceSnapshot): CornerRadarEvaluation {
        val map = LinkedHashMap<RadarZone, ZoneAlertState>(RadarZone.entries.size)
        var closestPopupCorner: ZoneAlertState? = null
        var anyRed = false
        var anyActive = false

        for (zone in RadarZone.entries) {
            val state = evaluateZone(
                zone = zone,
                distanceCm = snapshot.distanceFor(zone),
                speedKmh = snapshot.speedKmh,
                steeringAngleDeg = snapshot.steeringAngleDeg,
            )
            map[zone] = state
            if (state.level != RadarAlertLevel.NONE) {
                anyActive = true
            }
            if (state.level == RadarAlertLevel.RED_PULSE) {
                anyRed = true
            }
            if (state.shouldPopupWheelCard) {
                val currentClosest = closestPopupCorner
                if (currentClosest == null || state.distanceCm < currentClosest.distanceCm) {
                    closestPopupCorner = state
                }
            }
        }
        return CornerRadarEvaluation(
            zones = map,
            popupCorner = closestPopupCorner?.zone,
            anyRedPulse = anyRed,
            anyActiveAlert = anyActive,
        )
    }
}

private val RadarYellowColor = Color(0xFFFFD60A)
private val RadarOrangeColor = Color(0xFFFF9F0A)
private val RadarRedColor = Color(0xFFFF453A)

/**
 * 全屏四角与前后中段雷达光弧层（无告警时 0 动画帧、0 GPU 开销；有告警时才挂载呼吸过渡）：
 */
@Composable
fun CornerRadarOverlay(
    stateProvider: () -> RadarDistanceSnapshot,
    modifier: Modifier = Modifier,
    hasActiveAlert: Boolean = true,
) {
    if (!hasActiveAlert) return
    val infinite = rememberInfiniteTransition(label = "corner-radar-glow")
    val yellowBreathState = infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "radar-yellow-breath",
    )
    val redPulseState = infinite.animateFloat(
        initialValue = 0.40f,
        targetValue = 1.00f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 260, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "radar-red-pulse",
    )

    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val edgeInset = 18f
                val cornerDiameter = minOf(size.width, size.height) * 0.24f
                val cornerArcSize = Size(cornerDiameter, cornerDiameter)
                val coreStroke = Stroke(width = 10f, cap = StrokeCap.Round)
                val haloStroke = Stroke(width = 24f, cap = StrokeCap.Round)
                val centerSpanW = size.width * 0.26f
                val centerArcH = 44f
                val centerArcSize = Size(centerSpanW, centerArcH)

                val flTopLeft = Offset(edgeInset, edgeInset)
                val frTopLeft = Offset(size.width - edgeInset - cornerDiameter, edgeInset)
                val rlTopLeft = Offset(edgeInset, size.height - edgeInset - cornerDiameter)
                val rrTopLeft = Offset(
                    size.width - edgeInset - cornerDiameter,
                    size.height - edgeInset - cornerDiameter,
                )
                val fcTopLeft = Offset((size.width - centerSpanW) * 0.5f, edgeInset)
                val rcTopLeft = Offset((size.width - centerSpanW) * 0.5f, size.height - edgeInset - centerArcH)

                onDrawBehind {
                    val evaluation = CornerRadarEvaluator.evaluate(stateProvider())
                    if (!evaluation.anyActiveAlert) return@onDrawBehind
                    val yellowBreath = yellowBreathState.value
                    val redPulse = redPulseState.value

                    drawZoneArc(
                        state = evaluation.zones[RadarZone.FRONT_LEFT],
                        topLeft = flTopLeft,
                        arcSize = cornerArcSize,
                        startAngle = 190f,
                        sweepAngle = 70f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                    drawZoneArc(
                        state = evaluation.zones[RadarZone.FRONT_RIGHT],
                        topLeft = frTopLeft,
                        arcSize = cornerArcSize,
                        startAngle = 280f,
                        sweepAngle = 70f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                    drawZoneArc(
                        state = evaluation.zones[RadarZone.REAR_LEFT],
                        topLeft = rlTopLeft,
                        arcSize = cornerArcSize,
                        startAngle = 100f,
                        sweepAngle = 70f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                    drawZoneArc(
                        state = evaluation.zones[RadarZone.REAR_RIGHT],
                        topLeft = rrTopLeft,
                        arcSize = cornerArcSize,
                        startAngle = 10f,
                        sweepAngle = 70f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                    drawZoneArc(
                        state = evaluation.zones[RadarZone.FRONT_CENTER],
                        topLeft = fcTopLeft,
                        arcSize = centerArcSize,
                        startAngle = 205f,
                        sweepAngle = 130f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                    drawZoneArc(
                        state = evaluation.zones[RadarZone.REAR_CENTER],
                        topLeft = rcTopLeft,
                        arcSize = centerArcSize,
                        startAngle = 25f,
                        sweepAngle = 130f,
                        yellowBreath = yellowBreath,
                        redPulse = redPulse,
                        coreStroke = coreStroke,
                        haloStroke = haloStroke,
                    )
                }
            },
    )
}

private fun DrawScope.drawZoneArc(
    state: ZoneAlertState?,
    topLeft: Offset,
    arcSize: Size,
    startAngle: Float,
    sweepAngle: Float,
    yellowBreath: Float,
    redPulse: Float,
    coreStroke: Stroke,
    haloStroke: Stroke,
) {
    if (state == null || state.level == RadarAlertLevel.NONE) return
    val (baseColor, alpha) = when (state.level) {
        RadarAlertLevel.YELLOW_BREATH -> RadarYellowColor to yellowBreath
        RadarAlertLevel.ORANGE_POPUP -> RadarOrangeColor to 0.92f
        RadarAlertLevel.RED_PULSE -> RadarRedColor to redPulse
        RadarAlertLevel.NONE -> return
    }

    // 预烘焙多层半透明描边替代实时高斯模糊，兼容 Android 9 E02 性能红线
    drawArc(
        color = baseColor.copy(alpha = alpha * 0.28f),
        startAngle = startAngle,
        sweepAngle = sweepAngle,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = haloStroke,
    )
    drawArc(
        color = baseColor.copy(alpha = alpha),
        startAngle = startAngle,
        sweepAngle = sweepAngle,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = coreStroke,
    )
}
