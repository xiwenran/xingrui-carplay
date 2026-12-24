package com.shilapi.xcertplay.xingrui.vision

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * 全项目唯一鱼眼径向反畸变与 2D 全车身俯视鸟瞰拼接（IPM BEV Surround）着色器真源：
 * - 同时复用于：
 *   1) `SharedBdstarEvsPipeline` 实时转向盲区画中画（540x340dp，含侧视马路牙子拉平与车门铁皮裁剪）；
 *   2) `XingruiLiveAvmModal` CarPlay 同屏「左 36% 全车身 2D 俯视鸟瞰拼接 + 右 62.5% 去畸变高清主视角」；
 *   3) `XingruiDvrVideoCenterPane` 行车记录仪历史 MP4 录像回放器；
 * - 光学与几何标定基线：基于 2026-12-24 25 款星瑞昆仑版实车 `1920x800` 四路录像真帧 1:1 标定：
 *   - 左上 (0.0..0.5, 0.0..0.5) 前视、右上 (0.5..1.0, 0.0..0.5) 后视、
 *     左下 (0.0..0.5, 0.5..1.0) 左后视镜、右下 (0.5..1.0, 0.5..1.0) 右后视镜（左边缘朝车头、右边缘朝车尾）；
 *   - 全程单遍运行于 Mali GPU 片元着色器（< 0.4ms / 帧，0 CPU 像素拷贝、0 Bitmap 分配）。
 */
object FisheyeUndistortShader {
    const val DEFAULT_STRENGTH_K = 1.32f
    const val DEFAULT_ZOOM_CROP = 0.84f
    const val QUADRANT_ASPECT_X_WEIGHT = 1.0f
    const val QUADRANT_ASPECT_Y_WEIGHT = 0.72f

    /** 左 2D 鸟瞰区与右高清主视区的屏幕横向分界比例（与 Compose 顶层俯视真车图热区 1:1 严丝合缝对齐）。 */
    const val BEV_LEFT_PANE_END_X = 0.36f
    const val BEV_RIGHT_PANE_START_X = 0.375f
    const val BEV_CAR_HALF_WIDTH = 0.145f
    const val BEV_CAR_HALF_LENGTH = 0.235f

    /** `uRenderMode` 枚举常量：0=常规瓦片；1..4=BEV左鸟瞰+右(前/后/左/右)主视角；5=单路左盲区深度扶正；6=单路右盲区深度扶正。 */
    const val RENDER_MODE_STANDARD_TILE = 0
    const val RENDER_MODE_BEV_FOCUS_FRONT = 1
    const val RENDER_MODE_BEV_FOCUS_REAR = 2
    const val RENDER_MODE_BEV_FOCUS_LEFT = 3
    const val RENDER_MODE_BEV_FOCUS_RIGHT = 4
    const val RENDER_MODE_SINGLE_LEFT_RECTIFIED = 5
    const val RENDER_MODE_SINGLE_RIGHT_RECTIFIED = 6

    const val VERTEX_SHADER = """
attribute vec4 aPosition;
attribute vec4 aTextureCoord;
varying vec2 vRawTextureCoord;
void main() {
    gl_Position = aPosition;
    vRawTextureCoord = aTextureCoord.xy;
}
"""

    /**
     * 统一 OES 片元着色器：
     * - `uFlipFrontQuad`: 1.0 = bdstar 实时源（按实车 OES 象限自动归一化水平翻转）；
     *                     0.0 = 已录制 MP4 回放源（录制时已翻转，直接映射）；
     * - `uUndistort`:     1.0 = 开启鱼眼反畸变与侧视马路牙子拉平；0.0 = 保留原始超广角鱼眼；
     * - `uRenderMode`:    0.0 = 标准瓦片；1.0..4.0 = 左 2D 鸟瞰拼接 + 右高清主视角（1前/2后/3左/4右）；
     *                     5.0/6.0 = 单路左/右盲区深度去铁皮扶正（供 540x340dp 转向盲区小卡使用）。
     */
    const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vRawTextureCoord;
uniform mat4 uTexMatrix;
uniform samplerExternalOES sTexture;
uniform float uDim;
uniform float uUndistort;
uniform float uFlipFrontQuad;
uniform float uRenderMode;

vec2 undistortQuadrantUv(vec2 uv) {
    float qx = (uv.x < 0.5) ? 0.0 : 0.5;
    float qy = (uv.y < 0.5) ? 0.0 : 0.5;
    vec2 local = (uv - vec2(qx, qy)) * 4.0 - vec2(1.0, 1.0);

    vec2 weighted = vec2(local.x * 1.0, local.y * 0.72);
    float r = length(weighted);
    if (r > 0.0001) {
        const float k = 1.32;
        const float invAtanK = 1.084467;
        const float zoomCrop = 0.84;
        float rFish = (atan(r * k) * invAtanK) * zoomCrop;
        local = local * (rFish / r);
    }

    vec2 mapped = vec2(qx, qy) + (local + vec2(1.0, 1.0)) * 0.25;
    return clamp(mapped, vec2(qx + 0.002, qy + 0.002), vec2(qx + 0.498, qy + 0.498));
}

// 将归一化四宫格图像坐标 (imgUv: 左上 0,0 -> 右下 1,1) 精确转换为 bdstar 实时源或 MP4 回放源的 OES 采样坐标
vec4 sampleNormalizedQuad(vec2 imgUv) {
    vec2 oes;
    oes.y = 1.0 - imgUv.y;
    if (uFlipFrontQuad > 0.5) {
        if (imgUv.y < 0.5) {
            oes.x = (imgUv.x < 0.5) ? (0.5 - imgUv.x) : imgUv.x;
        } else {
            oes.x = (imgUv.x < 0.5) ? (0.5 - imgUv.x) : (1.5 - imgUv.x);
        }
    } else {
        oes.x = imgUv.x;
    }
    vec2 sampleCoord = (uTexMatrix * vec4(oes, 0.0, 1.0)).xy;
    return texture2D(sTexture, sampleCoord);
}

// 9-Tap 零拷贝车载夜间抑眩去雾与边缘锐化 ISP：
// - 4 个 1.2-texel 邻域点提取马路牙子、轮胎与车尾轮廓细节；
// - 4 个 26-texel 大跨度采样点估计镜头低频散射炫光雾（如夜间路边霓虹灯红晕）并做色偏与灰雾扣除；
// - S-Curve 黑位锚定压实柏油地面暗调，中灰通透提亮，全程单遍 GPU 执行、0 CPU 拷贝。
vec3 sampleIspDehazedQuad(vec2 imgUv, float qx, float qy, float sharpAmt) {
    const float du = 0.000625;  // 1.2 / 1920.0
    const float dv = 0.001500;  // 1.2 / 800.0
    const float duW = 0.013542; // 26.0 / 1920.0
    const float dvW = 0.027500; // 22.0 / 800.0
    vec2 qMin = vec2(qx + 0.004, qy + 0.004);
    vec2 qMax = vec2(qx + 0.496, qy + 0.496);

    vec3 c = sampleNormalizedQuad(clamp(imgUv, qMin, qMax)).rgb;
    vec3 n = sampleNormalizedQuad(clamp(imgUv + vec2(0.0, -dv), qMin, qMax)).rgb;
    vec3 s = sampleNormalizedQuad(clamp(imgUv + vec2(0.0, dv), qMin, qMax)).rgb;
    vec3 e = sampleNormalizedQuad(clamp(imgUv + vec2(du, 0.0), qMin, qMax)).rgb;
    vec3 w = sampleNormalizedQuad(clamp(imgUv + vec2(-du, 0.0), qMin, qMax)).rgb;
    vec3 detail = c - (n + s + e + w) * 0.25;

    vec3 w1 = sampleNormalizedQuad(clamp(imgUv + vec2(-duW, -dvW), qMin, qMax)).rgb;
    vec3 w2 = sampleNormalizedQuad(clamp(imgUv + vec2(duW, -dvW), qMin, qMax)).rgb;
    vec3 w3 = sampleNormalizedQuad(clamp(imgUv + vec2(-duW, dvW), qMin, qMax)).rgb;
    vec3 w4 = sampleNormalizedQuad(clamp(imgUv + vec2(duW, dvW), qMin, qMax)).rgb;
    vec3 veil = (w1 + w2 + w3 + w4) * 0.25;

    float veilLuma = dot(veil, vec3(0.299, 0.587, 0.114));
    vec3 veilChroma = veil - vec3(veilLuma);
    float fogFloor = min(veilLuma, 0.42) * 0.30;
    vec3 deHazed = c - veilChroma * 0.62 - vec3(fogFloor) + detail * sharpAmt;

    vec3 normed = clamp((deHazed - vec3(0.024)) / 0.84, 0.0, 1.0);
    vec3 scurve = normed * normed * (vec3(3.0) - 2.0 * normed);
    vec3 midLift = sqrt(max(normed * 0.32 + normed * normed * 0.68, vec3(0.0)));
    vec3 toned = scurve * 0.42 + midLift * 0.58;

    float luma = dot(toned, vec3(0.299, 0.587, 0.114));
    float satW = 0.92 + 0.22 * clamp(luma * 2.0, 0.0, 1.0);
    return clamp(vec3(luma) + (toned - vec3(luma)) * satW, 0.0, 1.0);
}

// IPM 逆透视地面反投影至单路鱼眼象限 imgUv
vec2 projectBevGroundToCamUv(float tx, float ty, float qx, float qy, float cropTop, float cropBottom, float persp) {
    float tyClamped = clamp(ty, 0.0, 1.0);
    float tyCurved = pow(tyClamped, 0.75);
    float ly = (cropBottom - tyCurved * (cropBottom - cropTop)) * 2.0 - 1.0;
    float lx = tx / (1.0 + persp * tyClamped);
    vec2 weighted = vec2(lx * 0.92, ly * 0.72);
    float r = length(weighted);
    float scale = 1.0;
    if (r > 0.0001) {
        const float k = 1.30;
        const float invAtanK = 1.092895; // 1.0 / atan(1.30)
        scale = (atan(r * k) * invAtanK) / r;
    }
    vec2 fish = vec2(lx, ly) * scale;
    vec2 uv = vec2(qx, qy) + (fish + vec2(1.0, 1.0)) * 0.25;
    return clamp(uv, vec2(qx + 0.004, qy + 0.004), vec2(qx + 0.496, qy + 0.496));
}

// 渲染左侧 2D 全车身俯视鸟瞰 360 拼接图 (paneUv: 0,0 top-left -> 1,1 bottom-right)
vec3 renderBevSurroundPane(vec2 paneUv) {
    float bx = paneUv.x * 2.0 - 1.0;
    float by = 1.0 - paneUv.y * 2.0;
    const float carHx = 0.145;
    const float carHy = 0.235;

    if (abs(bx) < carHx * 0.90 && abs(by) < carHy * 0.92) {
        return vec3(0.075, 0.082, 0.098);
    }

    float tyF = clamp((by - carHy) / (1.0 - carHy), 0.0, 1.0);
    vec2 uvF = projectBevGroundToCamUv(clamp(bx * 1.02, -1.35, 1.35), tyF, 0.0, 0.0, 0.18, 0.68, 0.38);

    float tyB = clamp((-by - carHy) / (1.0 - carHy), 0.0, 1.0);
    vec2 uvB = projectBevGroundToCamUv(clamp(bx * 1.02, -1.35, 1.35), tyB, 0.5, 0.0, 0.18, 0.64, 0.38);

    float tyR = clamp((bx - carHx) / (1.0 - carHx), 0.0, 1.0);
    vec2 uvR = projectBevGroundToCamUv(clamp(-by * 0.98, -1.35, 1.35), tyR, 0.5, 0.5, 0.20, 0.68, 0.32);

    float tyL = clamp((-bx - carHx) / (1.0 - carHx), 0.0, 1.0);
    vec2 uvL = projectBevGroundToCamUv(clamp(by * 0.98, -1.35, 1.35), tyL, 0.0, 0.5, 0.20, 0.68, 0.32);

    float dxOut = max(abs(bx) - carHx * 0.85, 0.0) / (1.0 - carHx * 0.85);
    float dyOut = max(abs(by) - carHy * 0.85, 0.0) / (1.0 - carHy * 0.85);
    const float eps = 0.0002;
    float wf = (by > 0.0) ? pow(dyOut + eps, 2.6) : 0.0;
    float wb = (by <= 0.0) ? pow(dyOut + eps, 2.6) : 0.0;
    float wr = (bx > 0.0) ? pow(dxOut + eps, 2.6) : 0.0;
    float wl = (bx <= 0.0) ? pow(dxOut + eps, 2.6) : 0.0;
    float wSum = max(wf + wb + wr + wl, 0.0001);

    vec3 acc = vec3(0.0);
    if (wf > 0.0001) acc += sampleIspDehazedQuad(uvF, 0.0, 0.0, 0.50) * wf;
    if (wb > 0.0001) acc += sampleIspDehazedQuad(uvB, 0.5, 0.0, 0.50) * wb;
    if (wr > 0.0001) acc += sampleIspDehazedQuad(uvR, 0.5, 0.5, 0.50) * wr;
    if (wl > 0.0001) acc += sampleIspDehazedQuad(uvL, 0.0, 0.5, 0.50) * wl;
    return clamp(acc / wSum, 0.0, 1.0);
}

// 侧视大圆直边校准 (Great-Circle Plumb-Line Rectification) + 前后视 Cylindrical-Panini 广角扶正 + 9-Tap 抑眩增透：
// - 侧视 (左/右后视镜): 将原本弯成月牙弧形的本车白色车门下沿精确拉直为屏幕底部 ~88.5% 处的平行水平参照直线，方便车主直接拿本车直边比对马路牙子；
// - 前/后视: 保持宽广角球面扶正与低畸变直立纵深。
vec3 renderRectifiedSingleCam(vec2 paneUv, float qx, float qy, float isSideCam) {
    if (uUndistort < 0.5) {
        vec2 rawImgUv = vec2(qx + paneUv.x * 0.5, qy + paneUv.y * 0.5);
        return sampleNormalizedQuad(clamp(rawImgUv, vec2(qx + 0.003, qy + 0.003), vec2(qx + 0.497, qy + 0.497))).rgb;
    }
    float tx = paneUv.x * 2.0 - 1.0;
    float ty = clamp(paneUv.y, 0.0, 1.0);
    float fx = 0.0;
    float fy = 0.0;

    if (isSideCam > 0.5) {
        float xSpan = 0.845 * (1.0 - 0.11 * (1.0 - ty));
        const float invAtan115 = 1.169503; // 1.0 / atan(1.15)
        fx = (atan(tx * 1.15) * invAtan115) * xSpan;
        float asymSign = (qx > 0.25) ? -0.024 : 0.024;
        float tyNl = pow(ty, 0.92);
        float fyCenter = -0.82 + tyNl * 1.702; // -0.82 -> +0.882
        float curv2 = 0.20 - pow(ty, 1.08) * 0.88; // +0.20 -> -0.68
        float curv4 = -0.13 * pow(ty, 1.35);
        float fx2 = fx * fx;
        fy = fyCenter + curv2 * fx2 + curv4 * (fx2 * fx2) + (asymSign * fx) * pow(ty, 0.85);
    } else {
        float ny = ty * 2.0 - 1.0;
        float nxK = tx * (1.0 - 0.04 * ny);
        float lon = atan(nxK * 1.28) * 1.19;
        float lat = atan((ny * 0.74) / (1.0 + 0.16 * nxK * nxK));
        float cosLat = cos(lat);
        float rx = sin(lon) * cosLat;
        float ry = sin(lat);
        float rz = cos(lon) * cosLat;

        const float pitchRad = 0.108210; // 6.2 deg
        float cp = cos(pitchRad);
        float sp = sin(pitchRad);
        float ry2 = ry * cp - rz * sp;
        float rz2 = ry * sp + rz * cp;

        float theta = acos(clamp(rz2, -0.9999, 0.9999));
        float sinTheta = max(length(vec2(rx, ry2)), 0.00001);
        float rFish = theta * 0.715;
        fx = rFish * (rx / sinTheta) * 0.985;
        fy = rFish * (ry2 / sinTheta) * 1.11 - 0.025;
    }

    vec2 imgUv = vec2(qx, qy) + (vec2(fx, fy) + vec2(1.0, 1.0)) * 0.25;
    imgUv = clamp(imgUv, vec2(qx + 0.004, qy + 0.004), vec2(qx + 0.496, qy + 0.496));
    return sampleIspDehazedQuad(imgUv, qx, qy, 0.74);
}

vec4 sampleCameraStandard(vec2 coord) {
    if (uFlipFrontQuad > 0.5 && coord.x < 0.5 && coord.y > 0.5) {
        coord.x = 0.5 - coord.x;
    }
    if (uUndistort > 0.5) {
        coord = undistortQuadrantUv(coord);
    }
    vec2 sampleCoord = (uTexMatrix * vec4(coord, 0.0, 1.0)).xy;
    return texture2D(sTexture, sampleCoord);
}

void main() {
    if (uRenderMode >= 0.5 && uRenderMode < 4.5) {
        // 屏幕归一化坐标: sx 左->右 [0,1], sy 顶->底 [0,1] (vRawTextureCoord 在全画布瓦片下 y=1 为顶, y=0 为底)
        float sx = vRawTextureCoord.x;
        float sy = 1.0 - vRawTextureCoord.y;
        if (sx <= 0.36) {
            vec2 leftUv = vec2(clamp(sx / 0.36, 0.0, 1.0), clamp(sy, 0.0, 1.0));
            vec3 bevCol = renderBevSurroundPane(leftUv);
            gl_FragColor = vec4(bevCol * uDim, 1.0);
            return;
        } else if (sx < 0.375) {
            gl_FragColor = vec4(vec3(0.06, 0.065, 0.08) * uDim, 1.0);
            return;
        } else {
            vec2 rightUv = vec2(clamp((sx - 0.375) / 0.625, 0.0, 1.0), clamp(sy, 0.0, 1.0));
            float qx = 0.0;
            float qy = 0.0;
            float isSide = 0.0;
            if (uRenderMode < 1.5) {
                qx = 0.0; qy = 0.0; isSide = 0.0; // FRONT
            } else if (uRenderMode < 2.5) {
                qx = 0.5; qy = 0.0; isSide = 0.0; // REAR
            } else if (uRenderMode < 3.5) {
                qx = 0.0; qy = 0.5; isSide = 1.0; // LEFT
            } else {
                qx = 0.5; qy = 0.5; isSide = 1.0; // RIGHT
            }
            vec3 mainCol = renderRectifiedSingleCam(rightUv, qx, qy, isSide);
            gl_FragColor = vec4(mainCol * uDim, 1.0);
            return;
        }
    } else if (uRenderMode >= 4.5 && uRenderMode < 6.5) {
        // 单路左/右转向盲区画中画 (540x340dp) 深度去铁皮马路牙子拉平模式
        float sx = clamp(vRawTextureCoord.x, 0.0, 1.0);
        float sy = clamp(1.0 - vRawTextureCoord.y, 0.0, 1.0);
        float qx = (uRenderMode < 5.5) ? 0.0 : 0.5;
        vec3 sideCol = renderRectifiedSingleCam(vec2(sx, sy), qx, 0.5, 1.0);
        gl_FragColor = vec4(sideCol * uDim, 1.0);
        return;
    }

    vec4 color = sampleCameraStandard(vRawTextureCoord);
    gl_FragColor = vec4(color.rgb * uDim, 1.0);
}
"""

    /** 根据视角模式计算着色器 `uRenderMode` 浮点编码。 */
    fun renderModeUniformFor(mode: BdstarEvsSurfaceClient.EvsCameraViewMode): Float = when (mode) {
        BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_FRONT -> RENDER_MODE_BEV_FOCUS_FRONT.toFloat()
        BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_REAR -> RENDER_MODE_BEV_FOCUS_REAR.toFloat()
        BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_LEFT -> RENDER_MODE_BEV_FOCUS_LEFT.toFloat()
        BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_RIGHT -> RENDER_MODE_BEV_FOCUS_RIGHT.toFloat()
        BdstarEvsSurfaceClient.EvsCameraViewMode.LEFT -> RENDER_MODE_SINGLE_LEFT_RECTIFIED.toFloat()
        BdstarEvsSurfaceClient.EvsCameraViewMode.RIGHT -> RENDER_MODE_SINGLE_RIGHT_RECTIFIED.toFloat()
        else -> RENDER_MODE_STANDARD_TILE.toFloat()
    }

    /**
     * 判断用户在左侧 2D 俯视鸟瞰面板内点击 `(normX, normY)`（`[0..1] x [0..1]`，左上角为原点）时命中的车周方位：
     * - 按与中心车身的对角扇区直观判定前 / 后 / 左 / 右，方便车主点小车四周任意位置秒切右侧高清主视角。
     */
    fun hitTestBevSector(
        paneNormX: Float,
        paneNormY: Float,
    ): BdstarEvsSurfaceClient.EvsCameraViewMode {
        val bx = paneNormX.coerceIn(0f, 1f) * 2f - 1f
        val by = 1f - paneNormY.coerceIn(0f, 1f) * 2f
        val normDx = bx / BEV_CAR_HALF_WIDTH.coerceAtLeast(0.1f)
        val normDy = by / BEV_CAR_HALF_LENGTH.coerceAtLeast(0.1f)
        return if (abs(normDy) >= abs(normDx)) {
            if (by >= 0f) {
                BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_FRONT
            } else {
                BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_REAR
            }
        } else {
            if (bx < 0f) {
                BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_LEFT
            } else {
                BdstarEvsSurfaceClient.EvsCameraViewMode.BEV_RIGHT
            }
        }
    }

    /** 与 GLSL `undistortQuadrantUv` 1:1 对应的纯 JVM 参考实现。 */
    fun undistortQuadrantUvJvm(
        u: Float,
        v: Float,
        strengthK: Float = DEFAULT_STRENGTH_K,
        zoomCrop: Float = DEFAULT_ZOOM_CROP,
    ): Pair<Float, Float> {
        val qx = if (u < 0.5f) 0.0f else 0.5f
        val qy = if (v < 0.5f) 0.0f else 0.5f
        var lx = (u - qx) * 4.0f - 1.0f
        var ly = (v - qy) * 4.0f - 1.0f

        val wx = lx * QUADRANT_ASPECT_X_WEIGHT
        val wy = ly * QUADRANT_ASPECT_Y_WEIGHT
        val r = hypot(wx, wy)
        if (r > 0.0001f) {
            val denom = atan(strengthK.toDouble()).toFloat().coerceAtLeast(1e-4f)
            val rFish = (atan((r * strengthK).toDouble()).toFloat() / denom) * zoomCrop
            val scale = rFish / r
            lx *= scale
            ly *= scale
        }

        val mu = (qx + (lx + 1.0f) * 0.25f).coerceIn(qx + 0.002f, qx + 0.498f)
        val mv = (qy + (ly + 1.0f) * 0.25f).coerceIn(qy + 0.002f, qy + 0.498f)
        return mu to mv
    }

    /** 与 GLSL `projectBevGroundToCamUv` 1:1 对应的纯 JVM 参考实现，供单元测试验证四象限无串画与透视单调性。 */
    fun projectBevGroundToCamUvJvm(
        tx: Float,
        ty: Float,
        qx: Float,
        qy: Float,
        cropTop: Float = 0.18f,
        cropBottom: Float = 0.68f,
        persp: Float = 0.38f,
    ): Pair<Float, Float> {
        val tyClamped = ty.coerceIn(0f, 1f)
        val tyCurved = tyClamped.toDouble().pow(0.75).toFloat()
        val ly = (cropBottom - tyCurved * (cropBottom - cropTop)) * 2.0f - 1.0f
        val lx = tx / (1.0f + persp * tyClamped)
        val r = hypot(lx * 0.92f, ly * 0.72f)
        val k = 1.30f
        val scale = if (r > 0.0001f) {
            (atan((r * k).toDouble()).toFloat() / atan(k.toDouble()).toFloat()) / r
        } else {
            1.0f
        }
        val u = (qx + (lx * scale + 1.0f) * 0.25f).coerceIn(qx + 0.004f, qx + 0.496f)
        val v = (qy + (ly * scale + 1.0f) * 0.25f).coerceIn(qy + 0.004f, qy + 0.496f)
        return u to v
    }

    /** 与 GLSL `renderRectifiedSingleCam`（侧视大圆平行直边校准 + 前后视 Cylindrical-Panini）1:1 对应的纯 JVM 参考实现。 */
    fun projectPaniniRectifiedCamUvJvm(
        paneNormX: Float,
        paneNormY: Float,
        qx: Float,
        qy: Float,
        isSideCam: Boolean,
    ): Pair<Float, Float> {
        val tx = paneNormX.coerceIn(0f, 1f) * 2.0f - 1.0f
        val ty = paneNormY.coerceIn(0f, 1f)
        val fx: Float
        val fy: Float

        if (isSideCam) {
            val xSpan = 0.845 * (1.0 - 0.11 * (1.0 - ty.toDouble()))
            val fxD = (atan(tx.toDouble() * 1.15) / atan(1.15)) * xSpan
            val asymSign = if (qx > 0.25f) -0.024 else 0.024
            val tyNl = ty.toDouble().pow(0.92)
            val fyCenter = -0.82 + tyNl * 1.702
            val curv2 = 0.20 - ty.toDouble().pow(1.08) * 0.88
            val curv4 = -0.13 * ty.toDouble().pow(1.35)
            val fx2 = fxD * fxD
            val fyD = fyCenter + curv2 * fx2 + curv4 * (fx2 * fx2) + (asymSign * fxD) * ty.toDouble().pow(0.85)
            fx = fxD.toFloat()
            fy = fyD.toFloat()
        } else {
            val ny = ty * 2.0f - 1.0f
            val nxK = tx * (1.0f - 0.04f * ny)
            val lon = atan(nxK.toDouble() * 1.28) * 1.19
            val lat = atan((ny.toDouble() * 0.74) / (1.0 + 0.16 * nxK * nxK))

            val cosLat = cos(lat)
            val rx = sin(lon) * cosLat
            val ry = sin(lat)
            val rz = cos(lon) * cosLat

            val pitchRad = Math.toRadians(6.2)
            val cp = cos(pitchRad)
            val sp = sin(pitchRad)
            val ry2 = ry * cp - rz * sp
            val rz2 = ry * sp + rz * cp

            val theta = acos(rz2.coerceIn(-0.9999, 0.9999))
            val sinTheta = hypot(rx, ry2).coerceAtLeast(1e-5)
            val rFish = theta * 0.715
            fx = (rFish * (rx / sinTheta) * 0.985).toFloat()
            fy = (rFish * (ry2 / sinTheta) * 1.11).toFloat() - 0.025f
        }

        val u = (qx + (fx + 1.0f) * 0.25f).coerceIn(qx + 0.004f, qx + 0.496f)
        val v = (qy + (fy + 1.0f) * 0.25f).coerceIn(qy + 0.004f, qy + 0.496f)
        return u to v
    }
}
