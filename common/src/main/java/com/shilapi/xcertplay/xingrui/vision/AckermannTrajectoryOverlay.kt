package com.shilapi.xcertplay.xingrui.vision

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * 星瑞（2800mm 轴距 / 1869mm 车身净宽）三层物理安全冗余动态阿克曼倒车轨迹线：
 * 1) 横向外扩包络冗余：内侧实线绘制 1869mm 车身净宽，外侧橙色虚线左右各外扩 15cm（总宽 2169mm ≈ 217cm），
 *    完整覆盖展开后视镜（约 2100mm）与大转角保险杠外摆扫掠区；
 * 2) 纵向制动缓冲冗余：红（50cm 立停）/ 橙（100cm 备刹）/ 绿（200cm 安全）三条距离参考线相对后保险杠物理最外沿
 *    向外额外预留 15cm 反应缓冲（即投影在 65cm / 115cm / 215cm）；
 * 3) 转角信号失真熔断冗余：当 STEERING_ANGLE_DEG 信号时间戳超时 (>300ms) 或超出物理量程 (±540°)，
 *    立即熔断收起弯曲预测线，退回静态最宽安全走廊框（217cm）＋灰标状态提示，绝不绘制假弯线误导倒车。
 */
@Immutable
data class SteeringSignal(
    val angleDeg: Float,
    val timestampMs: Long,
)

enum class TrajectoryMode {
    DYNAMIC_ACKERMANN,
    STATIC_FAILSAFE_CORRIDOR,
}

enum class DistanceBand(
    val nominalCm: Int,
    val bufferedCm: Int,
) {
    RED_STOP(
        nominalCm = AckermannTrajectoryCalculator.NOMINAL_RED_CM,
        bufferedCm = AckermannTrajectoryCalculator.NOMINAL_RED_CM + AckermannTrajectoryCalculator.BRAKE_BUFFER_CM,
    ),
    ORANGE_BRAKE(
        nominalCm = AckermannTrajectoryCalculator.NOMINAL_ORANGE_CM,
        bufferedCm = AckermannTrajectoryCalculator.NOMINAL_ORANGE_CM + AckermannTrajectoryCalculator.BRAKE_BUFFER_CM,
    ),
    GREEN_SAFE(
        nominalCm = AckermannTrajectoryCalculator.NOMINAL_GREEN_CM,
        bufferedCm = AckermannTrajectoryCalculator.NOMINAL_GREEN_CM + AckermannTrajectoryCalculator.BRAKE_BUFFER_CM,
    ),
}

/**
 * 局部地面平面坐标（米）：x > 0 为车尾视角右侧，x < 0 为左侧；y >= 0 为车尾向后延伸距离。
 */
@Immutable
data class GroundPoint(
    val xMeters: Float,
    val yMeters: Float,
)

@Immutable
data class DistanceMarkerLine(
    val band: DistanceBand,
    val leftOuter: GroundPoint,
    val rightOuter: GroundPoint,
)

@Immutable
data class TrajectoryGeometry(
    val mode: TrajectoryMode,
    val failsafeReason: String?,
    val turningRadiusMeters: Float?,
    val innerWidthMm: Float,
    val outerWidthMm: Float,
    val innerLeft: List<GroundPoint>,
    val innerRight: List<GroundPoint>,
    val outerLeft: List<GroundPoint>,
    val outerRight: List<GroundPoint>,
    val distanceMarkers: List<DistanceMarkerLine>,
)

object AckermannTrajectoryCalculator {
    // 25 款吉利星瑞物理尺寸与安全冗余常量
    const val WHEELBASE_MM = 2800f
    const val WHEELBASE_METERS = WHEELBASE_MM / 1000f
    const val BODY_WIDTH_MM = 1869f
    const val LATERAL_MARGIN_EACH_SIDE_CM = 15
    const val LATERAL_MARGIN_EACH_SIDE_MM = LATERAL_MARGIN_EACH_SIDE_CM * 10f
    const val OUTER_CORRIDOR_WIDTH_MM = BODY_WIDTH_MM + LATERAL_MARGIN_EACH_SIDE_MM * 2f // 2169 mm ≈ 217 cm

    const val NOMINAL_RED_CM = 50
    const val NOMINAL_ORANGE_CM = 100
    const val NOMINAL_GREEN_CM = 200
    const val BRAKE_BUFFER_CM = 15

    const val MAX_SIGNAL_AGE_MS = 300L
    const val MAX_FUTURE_DRIFT_MS = 1_000L
    const val MAX_STEERING_ANGLE_DEG = 540f
    const val STRAIGHT_DEADBAND_DEG = 1.0f
    const val STEERING_RATIO = 15.2f

    const val MAX_TRACE_METERS = 2.60f
    const val TRACE_SEGMENTS = 24
    private const val MIN_ARC_RADIUS_METERS = 0.25f

    /**
     * 校验转角信号有效性；返回 null 表示有效，非 null 为触发熔断的原因。
     */
    fun validateSignal(signal: SteeringSignal, nowMs: Long): String? {
        if (!signal.angleDeg.isFinite()) {
            return "转角信号非有限数值"
        }
        if (abs(signal.angleDeg) > MAX_STEERING_ANGLE_DEG) {
            return "转角超出物理量程（±540°）"
        }
        if (signal.timestampMs <= 0L) {
            return "转角时间戳缺失"
        }
        val ageMs = nowMs - signal.timestampMs
        if (ageMs > MAX_SIGNAL_AGE_MS) {
            return "转角信号超时（${ageMs}ms > ${MAX_SIGNAL_AGE_MS}ms）"
        }
        if (ageMs < -MAX_FUTURE_DRIFT_MS) {
            return "转角时间戳异常超前"
        }
        return null
    }

    /**
     * 按星瑞 2800mm 轴距计算阿克曼后轴瞬心半径（米）；直行死区内返回 null（半径无穷大）。
     */
    fun computeTurningRadiusMeters(steeringAngleDeg: Float): Float? {
        val absDeg = abs(steeringAngleDeg)
        if (!absDeg.isFinite() || absDeg < STRAIGHT_DEADBAND_DEG) return null
        val wheelRad = Math.toRadians((absDeg / STEERING_RATIO).toDouble())
        val tanVal = tan(wheelRad)
        if (tanVal <= 1e-5) return null
        return (WHEELBASE_METERS / tanVal).toFloat()
    }

    fun compute(
        signal: SteeringSignal,
        nowMs: Long,
        segments: Int = TRACE_SEGMENTS,
    ): TrajectoryGeometry {
        val innerHalfM = (BODY_WIDTH_MM / 1000f) * 0.5f
        val outerHalfM = (OUTER_CORRIDOR_WIDTH_MM / 1000f) * 0.5f
        val failsafeReason = validateSignal(signal, nowMs)
        val clampedSegments = segments.coerceAtLeast(4)

        if (failsafeReason != null) {
            return buildStraightGeometry(
                mode = TrajectoryMode.STATIC_FAILSAFE_CORRIDOR,
                failsafeReason = failsafeReason,
                innerHalfM = innerHalfM,
                outerHalfM = outerHalfM,
                segments = clampedSegments,
            )
        }

        val radius = computeTurningRadiusMeters(signal.angleDeg)
            ?: return buildStraightGeometry(
                mode = TrajectoryMode.DYNAMIC_ACKERMANN,
                failsafeReason = null,
                innerHalfM = innerHalfM,
                outerHalfM = outerHalfM,
                segments = clampedSegments,
            )

        // 约定正转角为向左打方向：倒车车尾向左弯曲（弯心在左侧 x = -R）；负转角向右弯曲（弯心在右侧 x = +R）
        val turnLeft = signal.angleDeg > 0f
        val innerLeft = ArrayList<GroundPoint>(clampedSegments + 1)
        val innerRight = ArrayList<GroundPoint>(clampedSegments + 1)
        val outerLeft = ArrayList<GroundPoint>(clampedSegments + 1)
        val outerRight = ArrayList<GroundPoint>(clampedSegments + 1)

        for (i in 0..clampedSegments) {
            val arcS = MAX_TRACE_METERS * (i.toFloat() / clampedSegments.toFloat())
            innerLeft.add(sampleArcPoint(arcS, radius, -innerHalfM, turnLeft))
            innerRight.add(sampleArcPoint(arcS, radius, +innerHalfM, turnLeft))
            outerLeft.add(sampleArcPoint(arcS, radius, -outerHalfM, turnLeft))
            outerRight.add(sampleArcPoint(arcS, radius, +outerHalfM, turnLeft))
        }

        val markers = DistanceBand.entries.map { band ->
            val bufferedMeters = band.bufferedCm / 100f
            DistanceMarkerLine(
                band = band,
                leftOuter = sampleArcPoint(bufferedMeters, radius, -outerHalfM, turnLeft),
                rightOuter = sampleArcPoint(bufferedMeters, radius, +outerHalfM, turnLeft),
            )
        }

        return TrajectoryGeometry(
            mode = TrajectoryMode.DYNAMIC_ACKERMANN,
            failsafeReason = null,
            turningRadiusMeters = radius,
            innerWidthMm = BODY_WIDTH_MM,
            outerWidthMm = OUTER_CORRIDOR_WIDTH_MM,
            innerLeft = innerLeft,
            innerRight = innerRight,
            outerLeft = outerLeft,
            outerRight = outerRight,
            distanceMarkers = markers,
        )
    }

    private fun buildStraightGeometry(
        mode: TrajectoryMode,
        failsafeReason: String?,
        innerHalfM: Float,
        outerHalfM: Float,
        segments: Int,
    ): TrajectoryGeometry {
        val innerLeft = ArrayList<GroundPoint>(segments + 1)
        val innerRight = ArrayList<GroundPoint>(segments + 1)
        val outerLeft = ArrayList<GroundPoint>(segments + 1)
        val outerRight = ArrayList<GroundPoint>(segments + 1)

        for (i in 0..segments) {
            val y = MAX_TRACE_METERS * (i.toFloat() / segments.toFloat())
            innerLeft.add(GroundPoint(-innerHalfM, y))
            innerRight.add(GroundPoint(+innerHalfM, y))
            outerLeft.add(GroundPoint(-outerHalfM, y))
            outerRight.add(GroundPoint(+outerHalfM, y))
        }
        val markers = DistanceBand.entries.map { band ->
            val y = band.bufferedCm / 100f
            DistanceMarkerLine(
                band = band,
                leftOuter = GroundPoint(-outerHalfM, y),
                rightOuter = GroundPoint(+outerHalfM, y),
            )
        }
        return TrajectoryGeometry(
            mode = mode,
            failsafeReason = failsafeReason,
            turningRadiusMeters = null,
            innerWidthMm = BODY_WIDTH_MM,
            outerWidthMm = OUTER_CORRIDOR_WIDTH_MM,
            innerLeft = innerLeft,
            innerRight = innerRight,
            outerLeft = outerLeft,
            outerRight = outerRight,
            distanceMarkers = markers,
        )
    }

    private fun sampleArcPoint(
        arcMeters: Float,
        radiusMeters: Float,
        lateralOffsetMeters: Float,
        turnLeft: Boolean,
    ): GroundPoint {
        val theta = (arcMeters / radiusMeters).toDouble()
        val cosT = cos(theta).toFloat()
        val sinT = sin(theta).toFloat()
        return if (turnLeft) {
            val localR = (radiusMeters + lateralOffsetMeters).coerceAtLeast(MIN_ARC_RADIUS_METERS)
            GroundPoint(
                xMeters = -radiusMeters + localR * cosT,
                yMeters = localR * sinT,
            )
        } else {
            val localR = (radiusMeters - lateralOffsetMeters).coerceAtLeast(MIN_ARC_RADIUS_METERS)
            GroundPoint(
                xMeters = radiusMeters - localR * cosT,
                yMeters = localR * sinT,
            )
        }
    }

    /**
     * 将后视地面平面坐标（米）透视投影到画布像素坐标。
     */
    internal fun projectToCanvas(
        point: GroundPoint,
        canvasWidth: Float,
        canvasHeight: Float,
    ): Offset {
        val clampedY = point.yMeters.coerceIn(0f, MAX_TRACE_METERS)
        val depthNorm = clampedY / MAX_TRACE_METERS
        // 近端宽、远端向地平线透视收缩
        val perspectiveScale = 1f / (1f + clampedY * 0.42f)
        val halfSpanPx = canvasWidth * 0.27f
        val xPx = canvasWidth * 0.5f + point.xMeters * halfSpanPx * perspectiveScale
        val bottomY = canvasHeight * 0.94f
        val horizonY = canvasHeight * 0.42f
        val yPx = bottomY - (bottomY - horizonY) * (depthNorm * (1.28f - 0.28f * depthNorm))
        return Offset(xPx, yPx)
    }
}

private val TrajectoryInnerColor = Color(0xE634C759)
private val TrajectoryOuterOrange = Color(0xE6FF9F0A)
private val TrajectoryFailsafeGray = Color(0xCC98989D)
private val BandRedColor = Color(0xF2FF453A)
private val BandOrangeColor = Color(0xF2FF9F0A)
private val BandGreenColor = Color(0xE630D158)

/**
 * 动态阿克曼倒车引导线与静态熔断走廊渲染层（Modifier.drawWithCache 缓存路径与画笔，0 外层重组）。
 */
@Composable
fun AckermannTrajectoryOverlay(
    signalProvider: () -> SteeringSignal,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val innerLeftPath = Path()
                val innerRightPath = Path()
                val outerLeftPath = Path()
                val outerRightPath = Path()
                val innerStroke = Stroke(
                    width = 6f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val outerDashedStroke = Stroke(
                    width = 5f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(20f, 14f), 0f),
                )
                val failsafeStroke = Stroke(
                    width = 6f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
                )

                fun fillPath(path: Path, points: List<GroundPoint>) {
                    path.reset()
                    points.forEachIndexed { idx, pt ->
                        val projected = AckermannTrajectoryCalculator.projectToCanvas(pt, size.width, size.height)
                        if (idx == 0) {
                            path.moveTo(projected.x, projected.y)
                        } else {
                            path.lineTo(projected.x, projected.y)
                        }
                    }
                }

                onDrawBehind {
                    val geometry = AckermannTrajectoryCalculator.compute(
                        signal = signalProvider(),
                        nowMs = nowMsProvider(),
                    )
                    val isFailsafe = geometry.mode == TrajectoryMode.STATIC_FAILSAFE_CORRIDOR

                    fillPath(outerLeftPath, geometry.outerLeft)
                    fillPath(outerRightPath, geometry.outerRight)

                    if (isFailsafe) {
                        // 熔断态：仅绘制静态最宽 217cm 安全走廊灰框，绝不画假弯线
                        drawPath(outerLeftPath, color = TrajectoryFailsafeGray, style = failsafeStroke)
                        drawPath(outerRightPath, color = TrajectoryFailsafeGray, style = failsafeStroke)
                        geometry.distanceMarkers.forEach { marker ->
                            val start = AckermannTrajectoryCalculator.projectToCanvas(
                                marker.leftOuter,
                                size.width,
                                size.height,
                            )
                            val end = AckermannTrajectoryCalculator.projectToCanvas(
                                marker.rightOuter,
                                size.width,
                                size.height,
                            )
                            drawLine(
                                color = TrajectoryFailsafeGray.copy(alpha = 0.72f),
                                start = start,
                                end = end,
                                strokeWidth = 4f,
                                cap = StrokeCap.Round,
                            )
                        }
                    } else {
                        fillPath(innerLeftPath, geometry.innerLeft)
                        fillPath(innerRightPath, geometry.innerRight)

                        // 外侧橙色虚线：217cm 外扩包络
                        drawPath(outerLeftPath, color = TrajectoryOuterOrange, style = outerDashedStroke)
                        drawPath(outerRightPath, color = TrajectoryOuterOrange, style = outerDashedStroke)

                        // 内侧实线：1869mm 车身净宽
                        drawPath(innerLeftPath, color = TrajectoryInnerColor, style = innerStroke)
                        drawPath(innerRightPath, color = TrajectoryInnerColor, style = innerStroke)

                        // 红 50 / 橙 100 / 绿 200cm（均含 +15cm 制动缓冲）横向参考线
                        geometry.distanceMarkers.forEach { marker ->
                            val lineColor = when (marker.band) {
                                DistanceBand.RED_STOP -> BandRedColor
                                DistanceBand.ORANGE_BRAKE -> BandOrangeColor
                                DistanceBand.GREEN_SAFE -> BandGreenColor
                            }
                            val start = AckermannTrajectoryCalculator.projectToCanvas(
                                marker.leftOuter,
                                size.width,
                                size.height,
                            )
                            val end = AckermannTrajectoryCalculator.projectToCanvas(
                                marker.rightOuter,
                                size.width,
                                size.height,
                            )
                            drawLine(
                                color = lineColor,
                                start = start,
                                end = end,
                                strokeWidth = if (marker.band == DistanceBand.RED_STOP) 6f else 4.5f,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            },
    )
}
