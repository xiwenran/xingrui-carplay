package com.shilapi.xcertplay.xingrui.cluster

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * 陌生商场 B2/B3 地库四向 360° 留证与离线步进寻车导出器（严格对齐安全标尺 ④）：
 * 1) IndoorParkingTrailRecorder：无 GPS 环境下用轮速 + 偏航角速度/阿克曼转角惯导记录进库折线，
 *    自动倒放为「相对人体朝向」步进找车路线（不依赖手机指南针或非 HTTPS 下禁用的 ServiceWorker）；
 * 2) ParkingEvidenceCollageComposer：P 档抓拍前/后/左/右 4 张周边留证照 + 顶部倒放路线示意图，
 *    Android Canvas 合成一张高清留证拼图（记录车位柱号与左右邻居车牌防开门杀逃逸）；
 * 3) ParkingGuideServer（内存路由 /park/{token}）：
 *    - 全部动态字段严格 HTML/JS 转义，拦截 javascript:/vbscript:/data: 危险协议；
 *    - 强制注入严格 CSP：default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'none'；
 *    - 支持一键保存「倒放路线 + 四向留证高清拼图」进相册 & Content-Disposition: attachment 下载自包含离线步进 .html 单文件至 iPhone『文件』App。
 */
object ParkingGuideExporter {
    const val STRICT_CSP =
        "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'none'"

    /** 25 款吉利星瑞轴距 2.80 m，用于仅有方向盘转角时的阿克曼偏航角速度估算。 */
    const val XINGRUI_WHEELBASE_METERS = 2.80
    const val STEERING_TO_WHEEL_RATIO = 15.2

    enum class TurnDirection(val forwardLabel: String, val reverseLabel: String) {
        STRAIGHT("直行", "向前直行"),
        LEFT("左转", "向右转"),
        RIGHT("右转", "向左转"),
        UTURN("掉头", "掉头折返"),
    }

    data class TrailPoint(
        val xMeters: Double,
        val yMeters: Double,
        val headingDeg: Double,
        val timestampMs: Long,
    )

    data class WalkBackStep(
        val stepIndex: Int,
        val direction: TurnDirection,
        val distanceMeters: Double,
        val instruction: String,
    )

    data class FourWayEvidencePhotos(
        val frontJpeg: ByteArray? = null,
        val rearJpeg: ByteArray? = null,
        val leftJpeg: ByteArray? = null,
        val rightJpeg: ByteArray? = null,
    ) {
        fun availableCount(): Int = listOfNotNull(frontJpeg, rearJpeg, leftJpeg, rightJpeg).size
    }

    data class ParkingGuideBundle(
        val garageLabel: String,
        val bayCode: String,
        val parkedTimeText: String,
        val note: String,
        val trailPoints: List<TrailPoint>,
        val walkBackSteps: List<WalkBackStep>,
        val collageJpegBytes: ByteArray,
    )

    /**
     * 地库惯导转向折线轨迹记录器（车速 + 陀螺仪偏航角速度，缺陀螺仪时用方向盘转角阿克曼公式估算）。
     */
    class IndoorParkingTrailRecorder(
        private val maxPoints: Int = 600,
    ) {
        private val lock = Any()
        private val points = ArrayList<TrailPoint>()
        private var x = 0.0
        private var y = 0.0
        private var headingDeg = 0.0 // 0° 沿 +Y 方向，正角度表示逆时针（左转），负角度表示顺时针（右转）
        private var lastTimestampMs: Long? = null

        fun reset() = synchronized(lock) {
            points.clear()
            x = 0.0
            y = 0.0
            headingDeg = 0.0
            lastTimestampMs = null
        }

        /**
         * 喂入惯导采样：
         * @param speedMps 车速（m/s，前进为正）
         * @param yawRateDegPerSec 陀螺仪偏航角速度（°/s，左转为正、右转为负）；若为 null 则由 steeringAngleDeg 估算
         * @param steeringAngleDeg 方向盘转角（度，左打为正、右打为负）
         */
        fun recordSample(
            timestampMs: Long,
            speedMps: Double,
            yawRateDegPerSec: Double? = null,
            steeringAngleDeg: Double? = null,
        ) {
            synchronized(lock) {
                val prevTs = lastTimestampMs
                if (prevTs == null) {
                    lastTimestampMs = timestampMs
                    points.add(TrailPoint(0.0, 0.0, 0.0, timestampMs))
                    return
                }
                val dtSec = ((timestampMs - prevTs) / 1000.0).coerceIn(0.0, 5.0)
                lastTimestampMs = timestampMs
                if (dtSec <= 0.0) return

                val effectiveYawRate = yawRateDegPerSec ?: if (steeringAngleDeg != null) {
                    val wheelRad = (steeringAngleDeg / STEERING_TO_WHEEL_RATIO) * (PI / 180.0)
                    val omegaRad = (speedMps / XINGRUI_WHEELBASE_METERS) * tan(wheelRad)
                    omegaRad * (180.0 / PI)
                } else {
                    0.0
                }

                val midHeadingRad = (headingDeg + effectiveYawRate * dtSec * 0.5) * (PI / 180.0)
                val dist = speedMps * dtSec
                // heading=0 沿 +Y（正前方），左转 (+deg) 朝 -X，右转 (-deg) 朝 +X
                x -= dist * sin(midHeadingRad)
                y += dist * cos(midHeadingRad)
                headingDeg = normalizeAngleDeg(headingDeg + effectiveYawRate * dtSec)

                val last = points.lastOrNull()
                val moved = if (last == null) Double.MAX_VALUE else hypot(x - last.xMeters, y - last.yMeters)
                val turned = if (last == null) 0.0 else abs(shortestAngleDeltaDeg(last.headingDeg, headingDeg))
                if (moved >= 1.0 || turned >= 12.0) {
                    if (points.size >= maxPoints) {
                        points.removeAt(0)
                    }
                    points.add(TrailPoint(x, y, headingDeg, timestampMs))
                }
            }
        }

        fun snapshotPoints(): List<TrailPoint> = synchronized(lock) { points.toList() }

        /**
         * 将「从地库入口开进车位」的惯导轨迹自动倒放为「从出口/电梯口走回车位」或「从车位原路返回入口」的相对人体朝向步进步骤：
         * 注意：进库时向左转（+90°），从停车点面向来路往回走时，原路对应的转向是向右转（左↔右精确反转）。
         */
        fun buildWalkBackSteps(): List<WalkBackStep> {
            val pts = snapshotPoints()
            if (pts.size < 2) {
                return listOf(
                    WalkBackStep(
                        stepIndex = 1,
                        direction = TurnDirection.STRAIGHT,
                        distanceMeters = 0.0,
                        instruction = "已到达停车位附近，请对照下方四向留证照与柱号核认车辆",
                    ),
                )
            }

            // 按倒序遍历（从车位返回地库入口/主通道），按段基准方向累计偏航角，准确识别平滑弧线转弯
            val reversed = pts.asReversed()
            val rawMoves = mutableListOf<Pair<TurnDirection, Double>>()
            var segmentBaseBearingDeg: Double? = null
            var accumStraightMeters = 0.0

            for (i in 0 until reversed.lastIndex) {
                val p0 = reversed[i]
                val p1 = reversed[i + 1]
                val dx = p1.xMeters - p0.xMeters
                val dy = p1.yMeters - p0.yMeters
                val segLen = hypot(dx, dy)
                if (segLen < 0.25) continue

                // 约定：heading=0 朝 +Y，左转 (+deg) 朝 -X，故 bearing = atan2(-dx, dy)
                val bearingDeg = Math.toDegrees(kotlin.math.atan2(-dx, dy))
                val base = segmentBaseBearingDeg
                if (base == null) {
                    segmentBaseBearingDeg = bearingDeg
                    accumStraightMeters += segLen
                } else {
                    val delta = shortestAngleDeltaDeg(base, bearingDeg)
                    val turnDir = classifyTurn(delta)
                    if (turnDir != TurnDirection.STRAIGHT) {
                        if (accumStraightMeters >= 1.0) {
                            rawMoves.add(TurnDirection.STRAIGHT to accumStraightMeters)
                            accumStraightMeters = 0.0
                        }
                        rawMoves.add(turnDir to 0.0)
                        segmentBaseBearingDeg = bearingDeg
                        accumStraightMeters += segLen
                    } else {
                        accumStraightMeters += segLen
                    }
                }
            }
            if (accumStraightMeters >= 0.5) {
                rawMoves.add(TurnDirection.STRAIGHT to accumStraightMeters)
            }

            val steps = mutableListOf<WalkBackStep>()
            var idx = 1
            for ((dir, dist) in rawMoves) {
                val instruction = when (dir) {
                    TurnDirection.STRAIGHT -> String.format(Locale.US, "向前直行约 %.0f 米", dist.coerceAtLeast(1.0))
                    TurnDirection.LEFT -> "在此路口向左转（相对你当前面对方向）"
                    TurnDirection.RIGHT -> "在此路口向右转（相对你当前面对方向）"
                    TurnDirection.UTURN -> "在此处掉头折返"
                }
                steps.add(
                    WalkBackStep(
                        stepIndex = idx++,
                        direction = dir,
                        distanceMeters = dist,
                        instruction = instruction,
                    ),
                )
            }
            steps.add(
                WalkBackStep(
                    stepIndex = idx,
                    direction = TurnDirection.STRAIGHT,
                    distanceMeters = 0.0,
                    instruction = "到达终点参照区，结合四向周边留证拼图核对柱号与相邻车辆",
                ),
            )
            return steps
        }

        private fun classifyTurn(deltaDeg: Double): TurnDirection = when {
            abs(deltaDeg) >= 145.0 -> TurnDirection.UTURN
            deltaDeg >= 38.0 -> TurnDirection.LEFT
            deltaDeg <= -38.0 -> TurnDirection.RIGHT
            else -> TurnDirection.STRAIGHT
        }
    }

    /**
     * P 档四向周边留证 + 倒放路线 Canvas 高清拼图合成器（Android 真机运行）。
     * 输出 1280×1120 JPEG：顶部 320px 倒放折线路线与停车信息栏 + 下方 2×2 前/后/左/右四向留证高清格。
     */
    object ParkingEvidenceCollageComposer {
        const val COLLAGE_WIDTH = 1280
        const val COLLAGE_HEIGHT = 1120
        const val HEADER_HEIGHT = 320

        data class CellRect(val label: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

        /** 纯 JVM 可测布局规格计算：保证 2×2 四向格子与顶部路线区像素精确无重叠。 */
        fun computeLayoutCells(
            width: Int = COLLAGE_WIDTH,
            height: Int = COLLAGE_HEIGHT,
            headerHeight: Int = HEADER_HEIGHT,
            padding: Int = 16,
        ): List<CellRect> {
            val cellW = (width - padding * 3) / 2
            val cellH = (height - headerHeight - padding * 3) / 2
            val topRowY = headerHeight + padding
            val botRowY = topRowY + cellH + padding
            val col1X = padding
            val col2X = padding * 2 + cellW
            return listOf(
                CellRect("前向视角 (车头)", col1X, topRowY, col1X + cellW, topRowY + cellH),
                CellRect("后向视角 (车尾)", col2X, topRowY, col2X + cellW, topRowY + cellH),
                CellRect("左侧相邻车位", col1X, botRowY, col1X + cellW, botRowY + cellH),
                CellRect("右侧相邻车位", col2X, botRowY, col2X + cellW, botRowY + cellH),
            )
        }

        /** 使用 Android Canvas 将四向留证图与倒放折线轨迹合成为一张可一键存相册的高清 JPEG。 */
        fun composeJpeg(
            garageLabel: String,
            bayCode: String,
            parkedTimeText: String,
            trailPoints: List<TrailPoint>,
            photos: FourWayEvidencePhotos,
            jpegQuality: Int = 88,
        ): ByteArray {
            val bitmap = Bitmap.createBitmap(COLLAGE_WIDTH, COLLAGE_HEIGHT, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.rgb(16, 19, 26))

                // 顶部标题与惯导折线缩略图区
                val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(26, 31, 42) }
                canvas.drawRoundRect(RectF(16f, 16f, COLLAGE_WIDTH - 16f, HEADER_HEIGHT - 8f), 22f, 22f, headerPaint)

                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 36f
                    isFakeBoldText = true
                }
                val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(176, 186, 204)
                    textSize = 24f
                }
                canvas.drawText("星瑞地库四向留证 & 倒放寻车卡", 40f, 74f, titlePaint)
                canvas.drawText("位置：${garageLabel.take(28)} · 车位 ${bayCode.take(16)}", 40f, 122f, subPaint)
                canvas.drawText("停稳时间：${parkedTimeText.take(32)}", 40f, 164f, subPaint)
                canvas.drawText("四向实拍留证（柱号 / 左右邻居车牌防剐蹭）", 40f, 212f, subPaint)

                // 右上角绘制惯导倒放折线轨迹
                drawTrailOnCanvas(
                    canvas = canvas,
                    points = trailPoints,
                    box = RectF(COLLAGE_WIDTH - 420f, 34f, COLLAGE_WIDTH - 36f, HEADER_HEIGHT - 26f),
                )

                // 下方 2×2 四向留证照
                val cells = computeLayoutCells()
                val rawList = listOf(photos.frontJpeg, photos.rearJpeg, photos.leftJpeg, photos.rightJpeg)
                val cellBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 35, 46) }
                val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(175, 12, 15, 22) }
                val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = 24f
                    isFakeBoldText = true
                }

                for (i in cells.indices) {
                    val cell = cells[i]
                    val dstRect = Rect(cell.left, cell.top, cell.right, cell.bottom)
                    canvas.drawRect(dstRect, cellBgPaint)
                    val bytes = rawList[i]
                    if (bytes != null && bytes.isNotEmpty()) {
                        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                        if (decoded != null) {
                            try {
                                canvas.drawBitmap(decoded, null, dstRect, null)
                            } finally {
                                decoded.recycle()
                            }
                        }
                    } else {
                        canvas.drawText("未采集图像", cell.left + 24f, (cell.top + cell.bottom) / 2f, subPaint)
                    }
                    canvas.drawRect(
                        cell.left.toFloat(),
                        cell.top.toFloat(),
                        cell.left + 230f,
                        cell.top + 42f,
                        labelBgPaint,
                    )
                    canvas.drawText(cell.label, cell.left + 12f, cell.top + 30f, labelTextPaint)
                }

                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(50, 96), out)
                return out.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }

        private fun drawTrailOnCanvas(canvas: Canvas, points: List<TrailPoint>, box: RectF) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 20, 30) }
            canvas.drawRoundRect(box, 16f, 16f, bg)
            if (points.size < 2) return

            val minX = points.minOf { it.xMeters }
            val maxX = points.maxOf { it.xMeters }
            val minY = points.minOf { it.yMeters }
            val maxY = points.maxOf { it.yMeters }
            val spanX = (maxX - minX).coerceAtLeast(1.0)
            val spanY = (maxY - minY).coerceAtLeast(1.0)
            val pad = 22f
            val scale = minOf((box.width() - pad * 2f) / spanX.toFloat(), (box.height() - pad * 2f) / spanY.toFloat())

            fun mapX(px: Double): Float = box.left + pad + ((px - minX).toFloat() * scale)
            fun mapY(py: Double): Float = box.bottom - pad - ((py - minY).toFloat() * scale)

            val path = Path()
            points.forEachIndexed { idx, p ->
                val sx = mapX(p.xMeters)
                val sy = mapY(p.yMeters)
                if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(10, 132, 255)
                strokeWidth = 6f
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(path, linePaint)

            val startPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(48, 209, 88) }
            val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 69, 58) }
            canvas.drawCircle(mapX(points.first().xMeters), mapY(points.first().yMeters), 8f, startPaint)
            canvas.drawCircle(mapX(points.last().xMeters), mapY(points.last().yMeters), 9f, endPaint)
        }
    }

    /**
     * 安全离线寻车页面构建器（严格零信任转义 + 严格 CSP + 零 ServiceWorker / 零手机指南针外部依赖）。
     */
    object ParkingGuideHtmlBuilder {
        /**
         * 生成寻车页 HTML：
         * @param offlineStandalone true 时嵌入 data:image/jpeg;base64 拼图用于下载到 iPhone『文件』App 离线打开；
         *                          false 时引用同源内存路由 /park/{token}/collage.jpg 降低首屏体积。
         */
        fun buildHtml(
            bundle: ParkingGuideBundle,
            tokenForOnlineRoutes: String?,
            offlineStandalone: Boolean,
        ): String {
            val safeGarage = escapeHtml(sanitizeNoDangerousProtocol(bundle.garageLabel))
            val safeBay = escapeHtml(sanitizeNoDangerousProtocol(bundle.bayCode))
            val safeTime = escapeHtml(sanitizeNoDangerousProtocol(bundle.parkedTimeText))
            val safeNote = escapeHtml(sanitizeNoDangerousProtocol(bundle.note))
            val trailSvg = buildTrailSvg(bundle.trailPoints)

            val imgSrc = if (offlineStandalone) {
                val b64 = Base64.getEncoder().encodeToString(bundle.collageJpegBytes)
                "data:image/jpeg;base64,$b64"
            } else {
                val safeToken = escapeHtml(tokenForOnlineRoutes.orEmpty())
                "/park/$safeToken/collage.jpg"
            }

            val stepsJsArray = bundle.walkBackSteps.joinToString(",") { step ->
                "{\"idx\":${step.stepIndex},\"dir\":\"${escapeJsString(step.direction.name)}\"," +
                    "\"dist\":${step.distanceMeters.roundToInt()}," +
                    "\"text\":\"${escapeJsString(sanitizeNoDangerousProtocol(step.instruction))}\"}"
            }

            val stepsStaticHtml = bundle.walkBackSteps.joinToString("") { step ->
                val text = escapeHtml(sanitizeNoDangerousProtocol(step.instruction))
                "<li><b>第 ${step.stepIndex} 步：</b>$text</li>"
            }

            val onlineActionBar = if (!offlineStandalone && !tokenForOnlineRoutes.isNullOrEmpty()) {
                val safeTok = escapeHtml(tokenForOnlineRoutes)
                """
                <div class="bar">
                  <a class="btn primary" href="/park/$safeTok/collage.jpg?download=1" download="xingrui-parking-evidence.jpg">一键保存四向留证拼图进相册</a>
                  <a class="btn green" href="/park/$safeTok/offline.html" download="xingrui-find-car.html">下载离线寻车单文件 (.html) 至「文件」App</a>
                </div>
                """.trimIndent()
            } else {
                """<div class="hint">当前为 100% 自包含离线寻车单文件：无网络、无信号地库也可直接点击下方步进按钮找车。</div>"""
            }

            return """
                <!doctype html>
                <html lang="zh-CN">
                <head>
                <meta charset="utf-8" />
                <meta name="viewport" content="width=device-width,initial-scale=1" />
                <meta http-equiv="Content-Security-Policy" content="$STRICT_CSP" />
                <title>星瑞离线寻车 · $safeGarage $safeBay</title>
                <style>
                body{font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#0d1017;color:#f5f7fa;margin:0;padding:16px;}
                .wrap{max-width:680px;margin:0 auto;}
                .card{background:#171c26;border:1px solid rgba(255,255,255,.12);border-radius:18px;padding:16px;margin-bottom:14px;}
                h1{font-size:20px;margin:0 0 6px;}
                .sub{font-size:13px;color:#9aa6ba;line-height:1.5;}
                .bar{display:flex;flex-direction:column;gap:10px;margin-top:12px;}
                .btn{display:block;text-align:center;padding:12px 14px;border-radius:999px;border:none;background:#263042;color:#fff;font-size:15px;font-weight:600;text-decoration:none;cursor:pointer;}
                .btn.primary{background:#0a84ff;}
                .btn.green{background:#28a745;}
                .step-box{background:#111622;border-radius:14px;padding:14px;margin-top:10px;}
                .step-num{font-size:13px;color:#64d2ff;margin-bottom:6px;}
                .step-text{font-size:18px;font-weight:700;line-height:1.45;}
                .nav-row{display:flex;gap:10px;margin-top:12px;}
                .nav-row button{flex:1;}
                svg.trail{width:100%;height:190px;background:#0b0f17;border-radius:12px;margin-top:8px;}
                img.evidence{width:100%;border-radius:12px;margin-top:8px;display:block;}
                ol.steps{padding-left:20px;font-size:14px;color:#c9d2e3;line-height:1.65;}
                .hint{margin-top:10px;font-size:13px;color:#8ce99a;}
                </style>
                </head>
                <body>
                <div class="wrap">
                  <div class="card">
                    <h1>星瑞地库寻车向导 · $safeBay</h1>
                    <div class="sub">地库区域：$safeGarage · 停稳时间：$safeTime</div>
                    ${if (safeNote.isNotEmpty()) "<div class=\"sub\">备注：$safeNote</div>" else ""}
                    $onlineActionBar
                  </div>
                  <div class="card">
                    <h1>倒放找车步进向导（相对人体朝向）</h1>
                    <div class="sub">无需网络、无需指南针，按下方按钮一步步原路走回车位。</div>
                    <div class="step-box">
                      <div class="step-num" id="stepNum">准备就绪</div>
                      <div class="step-text" id="stepText">点击「开始找车倒放」启动步进指引</div>
                    </div>
                    <div class="nav-row">
                      <button class="btn primary" id="btnStart" type="button">开始找车倒放</button>
                      <button class="btn" id="btnPrev" type="button">上一步</button>
                      <button class="btn" id="btnNext" type="button">下一步</button>
                    </div>
                    $trailSvg
                    <ol class="steps">$stepsStaticHtml</ol>
                  </div>
                  <div class="card">
                    <h1>四向 360° 周边防剐蹭留证拼图</h1>
                    <div class="sub">长按图片也可直接存入 iPhone 相册（含柱号与左右邻居车牌）。</div>
                    <img class="evidence" src="$imgSrc" alt="四向周边留证拼图" />
                  </div>
                </div>
                <script>
                (function() {
                  const STEPS = [$stepsJsArray];
                  let cur = 0;
                  const numEl = document.getElementById('stepNum');
                  const textEl = document.getElementById('stepText');
                  function render() {
                    if (!STEPS.length) return;
                    const s = STEPS[cur];
                    numEl.textContent = '第 ' + (cur + 1) + ' / ' + STEPS.length + ' 步';
                    textEl.textContent = s.text;
                  }
                  document.getElementById('btnStart').addEventListener('click', function() { cur = 0; render(); });
                  document.getElementById('btnPrev').addEventListener('click', function() { if (cur > 0) cur--; render(); });
                  document.getElementById('btnNext').addEventListener('click', function() { if (cur < STEPS.length - 1) cur++; render(); });
                })();
                </script>
                </body>
                </html>
            """.trimIndent()
        }

        internal fun buildTrailSvg(points: List<TrailPoint>): String {
            if (points.size < 2) {
                return "<svg class=\"trail\" viewBox=\"0 0 360 180\" xmlns=\"http://www.w3.org/2000/svg\">" +
                    "<text x=\"180\" y=\"95\" fill=\"#9aa6ba\" font-size=\"14\" text-anchor=\"middle\">短距离直停 · 请直接对照四向留证照</text></svg>"
            }
            val minX = points.minOf { it.xMeters }
            val maxX = points.maxOf { it.xMeters }
            val minY = points.minOf { it.yMeters }
            val maxY = points.maxOf { it.yMeters }
            val spanX = (maxX - minX).coerceAtLeast(1.0)
            val spanY = (maxY - minY).coerceAtLeast(1.0)
            val pad = 24.0
            val scale = minOf((360.0 - pad * 2) / spanX, (180.0 - pad * 2) / spanY)

            fun mx(x: Double): String = String.format(Locale.US, "%.1f", pad + (x - minX) * scale)
            fun my(y: Double): String = String.format(Locale.US, "%.1f", 180.0 - pad - (y - minY) * scale)

            val poly = points.joinToString(" ") { p -> "${mx(p.xMeters)},${my(p.yMeters)}" }
            val sx = mx(points.first().xMeters)
            val sy = my(points.first().yMeters)
            val ex = mx(points.last().xMeters)
            val ey = my(points.last().yMeters)
            return "<svg class=\"trail\" viewBox=\"0 0 360 180\" xmlns=\"http://www.w3.org/2000/svg\">" +
                "<polyline fill=\"none\" stroke=\"#0a84ff\" stroke-width=\"4\" stroke-linecap=\"round\" stroke-linejoin=\"round\" points=\"$poly\" />" +
                "<circle cx=\"$sx\" cy=\"$sy\" r=\"6\" fill=\"#30d158\" />" +
                "<circle cx=\"$ex\" cy=\"$ey\" r=\"7\" fill=\"#ff453a\" />" +
                "</svg>"
        }
    }

    /**
     * 内存路由局域网寻车服务（/park/{token}、/park/{token}/collage.jpg、/park/{token}/offline.html）。
     * 全程内存响应、不读任意磁盘文件、严格校验 128-bit 随机 Token + Host 白名单 + 严格 CSP。
     */
    class ParkingGuideServer(
        private val bundle: ParkingGuideBundle,
        private val boundHost: String,
        requestedPort: Int = 0,
    ) : NanoHTTPD(boundHost, requestedPort) {

        private val sessionToken: String = generateSecureTokenHex(16)
        private val tokenBytes: ByteArray = sessionToken.toByteArray(Charsets.US_ASCII)

        fun guideUrl(): String = "http://$boundHost:$listeningPort/park/$sessionToken"

        internal fun currentTokenForTest(): String = sessionToken

        override fun serve(session: IHTTPSession): Response {
            val expectedHost = "$boundHost:$listeningPort"
            val hostHeader = session.headers["host"]?.trim()?.lowercase(Locale.US)
            if (hostHeader != expectedHost.lowercase(Locale.US)) {
                return plainText(Response.Status.FORBIDDEN, "Forbidden host")
            }
            if (session.method != Method.GET && session.method != Method.HEAD) {
                return plainText(Response.Status.METHOD_NOT_ALLOWED, "Only GET/HEAD supported")
            }

            val rawUri = session.uri.orEmpty()
            val prefix = "/park/"
            if (!rawUri.startsWith(prefix)) {
                return plainText(Response.Status.NOT_FOUND, "Not Found")
            }
            val rest = rawUri.substring(prefix.length)
            val slash = rest.indexOf('/')
            val candidateToken = if (slash < 0) rest else rest.substring(0, slash)
            if (!constantTimeEquals(candidateToken)) {
                return plainText(Response.Status.FORBIDDEN, "Invalid token")
            }

            val subPath = if (slash < 0) "" else rest.substring(slash)
            val headOnly = session.method == Method.HEAD
            return when (subPath) {
                "", "/" -> {
                    val html = ParkingGuideHtmlBuilder.buildHtml(
                        bundle = bundle,
                        tokenForOnlineRoutes = sessionToken,
                        offlineStandalone = false,
                    )
                    buildHtmlResponse(html, headOnly, attachmentFileName = null)
                }
                "/offline.html" -> {
                    val offlineHtml = ParkingGuideHtmlBuilder.buildHtml(
                        bundle = bundle,
                        tokenForOnlineRoutes = null,
                        offlineStandalone = true,
                    )
                    buildHtmlResponse(offlineHtml, headOnly, attachmentFileName = "xingrui-find-car.html")
                }
                "/collage.jpg" -> {
                    val bytes = bundle.collageJpegBytes
                    val resp = if (headOnly) {
                        newFixedLengthResponse(Response.Status.OK, "image/jpeg", "").apply {
                            addHeader("Content-Length", bytes.size.toString())
                        }
                    } else {
                        newFixedLengthResponse(
                            Response.Status.OK,
                            "image/jpeg",
                            ByteArrayInputStream(bytes),
                            bytes.size.toLong(),
                        )
                    }
                    applySecurityHeaders(resp)
                    if (session.parameters["download"]?.firstOrNull() == "1") {
                        resp.addHeader("Content-Disposition", "attachment; filename=\"xingrui-parking-evidence.jpg\"")
                    }
                    resp
                }
                else -> plainText(Response.Status.NOT_FOUND, "Not Found")
            }
        }

        private fun buildHtmlResponse(html: String, headOnly: Boolean, attachmentFileName: String?): Response {
            val bytes = html.toByteArray(Charsets.UTF_8)
            val resp = if (headOnly) {
                newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", "").apply {
                    addHeader("Content-Length", bytes.size.toString())
                }
            } else {
                newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html)
            }
            applySecurityHeaders(resp)
            if (!attachmentFileName.isNullOrEmpty()) {
                resp.addHeader("Content-Disposition", "attachment; filename=\"$attachmentFileName\"")
            }
            return resp
        }

        private fun applySecurityHeaders(response: Response) {
            response.addHeader("Content-Security-Policy", STRICT_CSP)
            response.addHeader("X-Content-Type-Options", "nosniff")
            response.addHeader("Cache-Control", "no-store")
            response.addHeader("Referrer-Policy", "no-referrer")
        }

        private fun plainText(status: Response.IStatus, text: String): Response =
            newFixedLengthResponse(status, "text/plain; charset=utf-8", LogSanitizer.sanitize(text)).apply {
                applySecurityHeaders(this)
                if (status.requestStatus >= 400) {
                    addHeader("Connection", "close")
                }
            }

        private fun constantTimeEquals(candidate: String): Boolean {
            if (candidate.isEmpty()) return false
            return MessageDigest.isEqual(tokenBytes, candidate.toByteArray(Charsets.US_ASCII))
        }
    }

    internal fun normalizeAngleDeg(deg: Double): Double {
        var a = deg % 360.0
        if (a > 180.0) a -= 360.0
        if (a <= -180.0) a += 360.0
        return a
    }

    internal fun shortestAngleDeltaDeg(fromDeg: Double, toDeg: Double): Double =
        normalizeAngleDeg(toDeg - fromDeg)

    internal fun sanitizeNoDangerousProtocol(raw: String): String {
        val stripped = raw.replace(Regex("(?i)\\b(javascript|vbscript|data)\\s*:"), "[blocked]:")
        return stripped.trim()
    }

    internal fun escapeHtml(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    /** 安全转义嵌入 <script> 的字符串字面量，防止 </script> / <!-- / 换行闭合注入。 */
    internal fun escapeJsString(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\'' -> append("\\u0027")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                '&' -> append("\\u0026")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> append(ch)
            }
        }
    }

    internal fun generateSecureTokenHex(byteLength: Int): String {
        val bytes = ByteArray(byteLength)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
