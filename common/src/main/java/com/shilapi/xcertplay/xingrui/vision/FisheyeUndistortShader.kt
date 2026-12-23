package com.shilapi.xcertplay.xingrui.vision

import kotlin.math.atan
import kotlin.math.hypot

/**
 * 全项目唯一鱼眼径向反畸变着色器与几何真源（Single Source of Truth）：
 * - 同时复用于：
 *   1) `SharedBdstarEvsPipeline` 实时转向盲区画中画（540x340dp）；
 *   2) `XingruiLiveAvmModal` CarPlay 同屏四路 / 单路 360 实时环视浮层；
 *   3) `XingruiDvrVideoCenterPane` 行车记录仪历史 MP4 录像回放器；
 * - 光学原理：星瑞 4 颗环视鱼眼摄像头（单象限 960x400, UV 跨度 0.5x0.5）呈等距球面桶形畸变；
 *   在每个 [0..0.5]x[0..0.5] 独立象限内部，将归一化坐标反投影至等距鱼眼角 `theta = atan(r * k) / atan(k)`，
 *   配合 `zoomCrop = 0.84` 自然裁去鱼眼四角黑框暗角并将弯曲地面标线与马路牙子拉直，严格 clamp 防跨象限串画；
 * - 全程运行于 Mali GPU 片元着色器（< 0.2ms / 帧，0 CPU 像素拷贝）。
 */
object FisheyeUndistortShader {
    /** 默认反畸变强度系数 k（实测兼顾地面标线拉直与两侧盲区视野保留）。 */
    const val DEFAULT_STRENGTH_K = 1.32f
    /** 适度内缩比例，消除鱼眼镜头四角圆形黑色机械暗角（如实车照片 IMG_6323/6324）。 */
    const val DEFAULT_ZOOM_CROP = 0.84f
    /** 单路象限物理宽高比（960 / 400 = 2.4），用于保持横向与纵向光学曲率比例协调。 */
    const val QUADRANT_ASPECT_X_WEIGHT = 1.0f
    const val QUADRANT_ASPECT_Y_WEIGHT = 0.72f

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
     * - `uFlipFrontQuad`: 1.0 = bdstar 实时源（左上前视象限执行 `0.5 - coord.x` 镜像翻转）；
     *                     0.0 = 已录制 MP4 回放源（录制时已翻转过，不再二次翻转）；
     * - `uUndistort`:     1.0 = 开启等距鱼眼径向反畸变拉直；0.0 = 保留原始超广角鱼眼；
     * - `uDim`:           亮度系数（默认 1.0）。
     */
    const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
precision mediump float;
varying vec2 vRawTextureCoord;
uniform mat4 uTexMatrix;
uniform samplerExternalOES sTexture;
uniform float uDim;
uniform float uUndistort;
uniform float uFlipFrontQuad;

vec2 undistortQuadrantUv(vec2 uv) {
    float qx = (uv.x < 0.5) ? 0.0 : 0.5;
    float qy = (uv.y < 0.5) ? 0.0 : 0.5;
    vec2 local = (uv - vec2(qx, qy)) * 4.0 - vec2(1.0, 1.0); // [-1, 1]

    vec2 weighted = vec2(local.x * 1.0, local.y * 0.72);
    float r = length(weighted);
    if (r > 0.0001) {
        const float k = 1.32;
        const float invAtanK = 1.084467; // 1.0 / atan(1.32)
        const float zoomCrop = 0.84;
        float rFish = (atan(r * k) * invAtanK) * zoomCrop;
        local = local * (rFish / r);
    }

    vec2 mapped = vec2(qx, qy) + (local + vec2(1.0, 1.0)) * 0.25;
    return clamp(mapped, vec2(qx + 0.002, qy + 0.002), vec2(qx + 0.498, qy + 0.498));
}

vec4 sampleCamera(vec2 coord) {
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
    vec4 color = sampleCamera(vRawTextureCoord);
    gl_FragColor = vec4(color.rgb * uDim, 1.0);
}
"""

    /**
     * 与 GLSL `undistortQuadrantUv` 1:1 对应的纯 JVM 参考实现，供单元测试验证象限边界隔离、中心不动点与径向压缩单调性。
     */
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
}
