package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * 深夜高速极暗柔光护眼蒙层（独立叠加层，严守 E02 Android 9 零实时模糊与 100% Touch 透传红线）：
 * - 压暗度强制硬限幅在 15%~65%，避免误拉黑屏影响行车安全；
 * - 仅绘制轻量化半透明暖琥珀暗光滤层，绝不注册任何 clickable / pointerInput，触摸事件 100% 透传给底层 CarPlay 与抽屉；
 * - 关闭且淡出完成后直接跳过绘制，零 GPU 合成开销。
 */
@Composable
fun NightEyeShieldOverlay(
    enabled: Boolean,
    dimPercent: Int,
    modifier: Modifier = Modifier,
    warmTint: Boolean = true,
) {
    val targetAlpha = resolveNightEyeShieldAlpha(enabled = enabled, dimPercent = dimPercent)
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 220),
        label = "xingrui-night-eye-shield-alpha",
    )
    if (animatedAlpha <= 0.001f) return

    // 柔和深黑基底 + 极轻微暖琥珀色调，压低深夜蓝光刺眼感而不产生色偏失真
    val topTint = if (warmTint) Color(0xFF0E0905) else Color(0xFF000000)
    val bottomTint = if (warmTint) Color(0xFF140D07) else Color(0xFF000000)

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    topTint.copy(alpha = animatedAlpha),
                    bottomTint.copy(alpha = (animatedAlpha * 0.94f).coerceIn(0f, MAX_EYE_SHIELD_ALPHA)),
                ),
            ),
        )
    }
}

/** 纯逻辑映射函数（供单测直接校验 15%~65% 硬限幅与开关态）。 */
internal fun resolveNightEyeShieldAlpha(enabled: Boolean, dimPercent: Int): Float {
    if (!enabled) return 0f
    val clamped = dimPercent.coerceIn(
        ClimatePreferences.MIN_NIGHT_SHIELD_DIM_PERCENT,
        ClimatePreferences.MAX_NIGHT_SHIELD_DIM_PERCENT,
    )
    return clamped / 100f
}

private const val MAX_EYE_SHIELD_ALPHA = 0.65f
