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
    /** 360 实时环视浮层保活窗口（高于 VhalDeadbandFilter 1500ms 心跳周期，防止打方向盘停手扶稳时轨迹闪烁）。 */
    const val LIVE_AVM_SIGNAL_AGE_MS = 2_500L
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
    fun validateSignal(
        signal: SteeringSignal,
        nowMs: Long,
        maxSignalAgeMs: Long = MAX_SIGNAL_AGE_MS,
    ): String? {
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
        if (ageMs > maxSignalAgeMs) {
            return "转角信号超时（${ageMs}ms > ${maxSignalAgeMs}ms）"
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
        maxSignalAgeMs: Long = MAX_SIGNAL_AGE_MS,
    ): TrajectoryGeometry {
        val innerHalfM = (BODY_WIDTH_MM / 1000f) * 0.5f
        val outerHalfM = (OUTER_CORRIDOR_WIDTH_MM / 1000f) * 0.5f
        val failsafeReason = validateSignal(signal, nowMs, maxSignalAgeMs)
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

    /**
     * 将地面米制轨迹点透视投影到 360 弹窗右栏高清去畸变前视/后视画布：
     * - 前视 (`isForward = true`) 与后视镜像 (`isForward = false`) 下屏幕左均为本车左侧 (`xMeters < 0` -> `xPx < center`)；
     * - 贴合 6.2° Cylindrical-Panini 去畸变后的路面地平线高度，确保 0.5m / 1.0m / 2.0m 严丝合缝铺在真实地面上。
     */
    fun projectToLiveAvmPane(
        point: GroundPoint,
        paneWidth: Float,
        paneHeight: Float,
        isForward: Boolean,
    ): Offset {
        val clampedY = point.yMeters.coerceIn(0f, MAX_TRACE_METERS)
        val depthNorm = clampedY / MAX_TRACE_METERS
        val perspectiveScale = 1f / (1f + clampedY * (if (isForward) 0.48f else 0.45f))
        val halfSpanPx = paneWidth * (if (isForward) 0.30f else 0.315f)
        val xPx = paneWidth * 0.5f + point.xMeters * halfSpanPx * perspectiveScale
        val bottomY = paneHeight * 0.945f
        val horizonY = paneHeight * (if (isForward) 0.465f else 0.480f)
        val yPx = bottomY - (bottomY - horizonY) * (depthNorm * (1.30f - 0.30f * depthNorm))
        return Offset(xPx, yPx)
    }

    /**
     * 将地面米制轨迹点正射投影到 360 弹窗左栏 2D 俯视鸟瞰面板：
     * - `isForward = true` 时从冰晶白星瑞车头向上延伸；`isForward = false` 时从车尾向下延伸。
     */
    fun projectToBevTopDownPane(
        point: GroundPoint,
        paneWidth: Float,
        paneHeight: Float,
        isForward: Boolean,
    ): Offset {
        val cx = paneWidth * 0.5f
        val cy = paneHeight * 0.5f
        val bumperOffsetPx = paneHeight * 0.232f
        val pxPerMeterX = (paneWidth * FisheyeUndistortShader.BEV_CAR_HALF_WIDTH) / ((BODY_WIDTH_MM / 1000f) * 0.5f)
        val pxPerMeterY = paneHeight * 0.102f
        val xPx = cx + point.xMeters * pxPerMeterX * 0.92f
        val clampedY = point.yMeters.coerceIn(0f, 2.35f)
        val yPx = if (isForward) {
            (cy - bumperOffsetPx - clampedY * pxPerMeterY).coerceAtLeast(8f)
        } else {
            (cy + bumperOffsetPx + clampedY * pxPerMeterY).coerceAtMost(paneHeight - 8f)
        }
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

/**
 * 360 弹窗右栏高清去畸变「前视前进 / 后视倒车」引导轨迹层：
 * - 动态态（收到实时方向盘转角信号）：绘制半透明引导光毯 + 红/橙/绿三段式阿克曼随动弯线 + 外扩 15cm 安全包络虚线；
 * - 静态标尺态（未打方向或转角信号静默）：平滑显示等车宽三段式距离标尺框（0.5m 红 / 1.0m 橙 / 2.0m 绿），绝不绘制假弯线。
 */
@Composable
fun AvmMainTrajectoryGuideOverlay(
    isForward: Boolean,
    signalProvider: () -> SteeringSignal,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val carpetPath = Path()
                val outerLeftPath = Path()
                val outerRightPath = Path()
                val outerStroke = Stroke(
                    width = 3.2f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, 12f), 0f),
                )

                onDrawBehind {
                    val geometry = AckermannTrajectoryCalculator.compute(
                        signal = signalProvider(),
                        nowMs = nowMsProvider(),
                        maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
                    )
                    val isDynamic = geometry.mode == TrajectoryMode.DYNAMIC_ACKERMANN
                    val leftPts = geometry.innerLeft
                    val rightPts = geometry.innerRight

                    if (leftPts.size >= 2 && rightPts.size == leftPts.size) {
                        // 1) 极淡 7% 半透明路面引导光毯（不遮挡路面井盖与车轮阴影）
                        carpetPath.reset()
                        leftPts.forEachIndexed { idx, pt ->
                            val p = AckermannTrajectoryCalculator.projectToLiveAvmPane(pt, size.width, size.height, isForward)
                            if (idx == 0) carpetPath.moveTo(p.x, p.y) else carpetPath.lineTo(p.x, p.y)
                        }
                        for (idx in rightPts.indices.reversed()) {
                            val p = AckermannTrajectoryCalculator.projectToLiveAvmPane(rightPts[idx], size.width, size.height, isForward)
                            carpetPath.lineTo(p.x, p.y)
                        }
                        carpetPath.close()
                        drawPath(
                            path = carpetPath,
                            color = if (isForward) Color(0x1430D158) else Color(0x14FF9F0A),
                        )

                        // 2) 外扩 +15cm 后视镜/翼子板外摆安全虚线（动态转向时高亮提醒外摆余量）
                        if (isDynamic) {
                            outerLeftPath.reset()
                            outerRightPath.reset()
                            geometry.outerLeft.forEachIndexed { idx, pt ->
                                val p = AckermannTrajectoryCalculator.projectToLiveAvmPane(pt, size.width, size.height, isForward)
                                if (idx == 0) outerLeftPath.moveTo(p.x, p.y) else outerLeftPath.lineTo(p.x, p.y)
                            }
                            geometry.outerRight.forEachIndexed { idx, pt ->
                                val p = AckermannTrajectoryCalculator.projectToLiveAvmPane(pt, size.width, size.height, isForward)
                                if (idx == 0) outerRightPath.moveTo(p.x, p.y) else outerRightPath.lineTo(p.x, p.y)
                            }
                            val outerCol = Color(0x88FF9F0A)
                            drawPath(outerLeftPath, color = outerCol, style = outerStroke)
                            drawPath(outerRightPath, color = outerCol, style = outerStroke)
                        }

                        // 3) 分段三色（0..0.65m 红 / 0.65..1.15m 橙 / 1.15..2.6m 绿）精细轨迹轨线
                        val redLimitM = (AckermannTrajectoryCalculator.NOMINAL_RED_CM + AckermannTrajectoryCalculator.BRAKE_BUFFER_CM) / 100f
                        val orangeLimitM = (AckermannTrajectoryCalculator.NOMINAL_ORANGE_CM + AckermannTrajectoryCalculator.BRAKE_BUFFER_CM) / 100f
                        val strokeW = if (isDynamic) 5.2f else 4.2f
                        for (i in 0 until leftPts.size - 1) {
                            val midY = (leftPts[i].yMeters + leftPts[i + 1].yMeters) * 0.5f
                            val segCol = when {
                                midY <= redLimitM -> BandRedColor
                                midY <= orangeLimitM -> BandOrangeColor
                                else -> BandGreenColor
                            }.let { base -> if (isDynamic) base else base.copy(alpha = 0.78f) }

                            val l0 = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftPts[i], size.width, size.height, isForward)
                            val l1 = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftPts[i + 1], size.width, size.height, isForward)
                            val r0 = AckermannTrajectoryCalculator.projectToLiveAvmPane(rightPts[i], size.width, size.height, isForward)
                            val r1 = AckermannTrajectoryCalculator.projectToLiveAvmPane(rightPts[i + 1], size.width, size.height, isForward)
                            drawLine(color = segCol, start = l0, end = l1, strokeWidth = strokeW, cap = StrokeCap.Round)
                            drawLine(color = segCol, start = r0, end = r1, strokeWidth = strokeW, cap = StrokeCap.Round)
                        }

                        // 4) 0.5m / 1.0m / 2.0m 梯格距离横档刻度线（中间留空通透视野，不糊满整块路面）
                        geometry.distanceMarkers.forEach { marker ->
                            val lineColor = when (marker.band) {
                                DistanceBand.RED_STOP -> BandRedColor
                                DistanceBand.ORANGE_BRAKE -> BandOrangeColor
                                DistanceBand.GREEN_SAFE -> BandGreenColor
                            }.let { base -> if (isDynamic) base else base.copy(alpha = 0.80f) }

                            val yM = marker.band.bufferedCm / 100f
                            val idxNear = ((yM / AckermannTrajectoryCalculator.MAX_TRACE_METERS) * (leftPts.size - 1))
                                .toInt()
                                .coerceIn(0, leftPts.size - 1)
                            val pL = AckermannTrajectoryCalculator.projectToLiveAvmPane(leftPts[idxNear], size.width, size.height, isForward)
                            val pR = AckermannTrajectoryCalculator.projectToLiveAvmPane(rightPts[idxNear], size.width, size.height, isForward)
                            val spanX = pR.x - pL.x
                            val spanY = pR.y - pL.y
                            val rungW = if (marker.band == DistanceBand.RED_STOP) 4.8f else 3.8f
                            if (marker.band == DistanceBand.RED_STOP) {
                                // 0.5m 红线横贯连接提醒立停边界
                                drawLine(color = lineColor, start = pL, end = pR, strokeWidth = rungW, cap = StrokeCap.Round)
                            } else {
                                // 1.0m / 2.0m 采用原厂精致双侧内折刻度耳（各占 26% 宽度，保持路面中央通透）
                                drawLine(
                                    color = lineColor,
                                    start = pL,
                                    end = Offset(pL.x + spanX * 0.26f, pL.y + spanY * 0.26f),
                                    strokeWidth = rungW,
                                    cap = StrokeCap.Round,
                                )
                                drawLine(
                                    color = lineColor,
                                    start = Offset(pR.x - spanX * 0.26f, pR.y - spanY * 0.26f),
                                    end = pR,
                                    strokeWidth = rungW,
                                    cap = StrokeCap.Round,
                                )
                            }
                        }
                    }
                }
            },
    )
}

/**
 * 360 弹窗左栏 2D 俯视鸟瞰冰晶白星瑞真车前/后同步延伸轨迹带（与右栏主视角方向盘转角 1:1 实时联动）。
 */
@Composable
fun BevTopDownTrajectoryGuideOverlay(
    isForward: Boolean,
    signalProvider: () -> SteeringSignal,
    nowMsProvider: () -> Long = { System.currentTimeMillis() },
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val ribbonPath = Path()
                val leftTrackPath = Path()
                val rightTrackPath = Path()
                val trackStroke = Stroke(width = 3.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val staticStroke = Stroke(
                    width = 2.8f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                )

                onDrawBehind {
                    val geometry = AckermannTrajectoryCalculator.compute(
                        signal = signalProvider(),
                        nowMs = nowMsProvider(),
                        segments = 16,
                        maxSignalAgeMs = AckermannTrajectoryCalculator.LIVE_AVM_SIGNAL_AGE_MS,
                    )
                    val isDynamic = geometry.mode == TrajectoryMode.DYNAMIC_ACKERMANN
                    val leftPts = geometry.innerLeft
                    val rightPts = geometry.innerRight
                    if (leftPts.size < 2 || rightPts.size != leftPts.size) return@onDrawBehind

                    ribbonPath.reset()
                    leftTrackPath.reset()
                    rightTrackPath.reset()
                    leftPts.forEachIndexed { idx, pt ->
                        val p = AckermannTrajectoryCalculator.projectToBevTopDownPane(pt, size.width, size.height, isForward)
                        if (idx == 0) {
                            ribbonPath.moveTo(p.x, p.y)
                            leftTrackPath.moveTo(p.x, p.y)
                        } else {
                            ribbonPath.lineTo(p.x, p.y)
                            leftTrackPath.lineTo(p.x, p.y)
                        }
                    }
                    rightPts.forEachIndexed { idx, pt ->
                        val p = AckermannTrajectoryCalculator.projectToBevTopDownPane(pt, size.width, size.height, isForward)
                        if (idx == 0) rightTrackPath.moveTo(p.x, p.y) else rightTrackPath.lineTo(p.x, p.y)
                    }
                    for (idx in rightPts.indices.reversed()) {
                        val p = AckermannTrajectoryCalculator.projectToBevTopDownPane(rightPts[idx], size.width, size.height, isForward)
                        ribbonPath.lineTo(p.x, p.y)
                    }
                    ribbonPath.close()

                    val accent = if (isForward) Color(0xFF30D158) else Color(0xFFFF9F0A)
                    drawPath(ribbonPath, color = accent.copy(alpha = 0.11f))
                    val st = if (isDynamic) trackStroke else staticStroke
                    val lineAlpha = if (isDynamic) 0.86f else 0.58f
                    drawPath(leftTrackPath, color = accent.copy(alpha = lineAlpha), style = st)
                    drawPath(rightTrackPath, color = accent.copy(alpha = lineAlpha), style = st)
                }
            },
    )
}
