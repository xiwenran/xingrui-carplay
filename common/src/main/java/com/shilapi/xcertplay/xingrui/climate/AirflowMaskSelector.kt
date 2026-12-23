package com.shilapi.xcertplay.xingrui.climate

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiSfAirflowIcon
import com.shilapi.xcertplay.xingrui.XingruiTokens
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator

/**
 * 吹窗 / 吹面 / 吹脚 区间连滑与多选位掩码纯逻辑（100% 纯 JVM 可单测）：
 * - 视觉槽从左至右固定为：`0 = 吹窗 (bit 4)`、`1 = 吹面 (bit 1)`、`2 = 吹脚 (bit 2)`；
 * - 连续拖动 `startSlot..endSlot`：取区间内所有视觉槽的位掩码并集（例如：
 *   `0 -> 1` = `4 or 1 = 5` 窗+面同时开；
 *   `0 -> 2` = `4 or 1 or 2 = 7` 窗+面+脚全部打开；
 *   `1 -> 2` = `1 or 2 = 3` 面+脚同时开）；
 * - 单点某格 `slot`：按位切换该槽开关；若当前仅剩该槽开启，保持开启不归零，保证输出始终属于合法 E02 编码 `1..7`。
 */
object AirflowMaskLogic {
    private val SLOT_BITS = intArrayOf(
        4, // slot 0: 吹窗 WINDSHIELD
        1, // slot 1: 吹面 FACE
        2, // slot 2: 吹脚 FOOT
    )

    val SLOT_LABELS = listOf("吹窗", "吹面", "吹脚")

    fun bitForSlot(slot: Int): Int = SLOT_BITS[slot.coerceIn(0, 2)]

    fun isSlotActive(direction: XingruiVehicleActuator.FanDirection, slot: Int): Boolean =
        (direction.e02Code and bitForSlot(slot)) != 0

    /** 从 startSlot 拖动到 endSlot 产生的连通并集 FanDirection。 */
    fun directionForDragRange(startSlot: Int, endSlot: Int): XingruiVehicleActuator.FanDirection {
        val lo = minOf(startSlot, endSlot).coerceIn(0, 2)
        val hi = maxOf(startSlot, endSlot).coerceIn(0, 2)
        var mask = 0
        for (s in lo..hi) {
            mask = mask or bitForSlot(s)
        }
        return XingruiVehicleActuator.FanDirection.fromE02Code(mask.coerceIn(1, 7))
    }

    /** 单独轻点某格：在当前组合上开关该格（至少保留 1 项开启，不产生非法 0 掩码）。 */
    fun directionForSingleTap(
        current: XingruiVehicleActuator.FanDirection,
        tappedSlot: Int,
    ): XingruiVehicleActuator.FanDirection {
        val bit = bitForSlot(tappedSlot)
        val curMask = current.e02Code.coerceIn(1, 7)
        val toggled = curMask xor bit
        val safeMask = if (toggled in 1..7) toggled else bit
        return XingruiVehicleActuator.FanDirection.fromE02Code(safeMask)
    }

    /**
     * 计算当前位掩码在 3 个视觉槽中形成的连通高亮胶囊区间列表 `[startSlot..endSlot]`：
     * - 相邻同时开启（如 `窗+面 = [0..1]`、`全开 = [0..2]`）自动融合成一整条圆润连通白胶囊；
     * - 非相邻同时开启（如 `窗+脚 = [0..0, 2..2]`）自动渲染为左右两颗独立白胶囊。
     */
    fun contiguousActiveSpans(direction: XingruiVehicleActuator.FanDirection): List<IntRange> {
        val spans = ArrayList<IntRange>(2)
        var idx = 0
        while (idx < 3) {
            if (isSlotActive(direction, idx)) {
                val start = idx
                while (idx + 1 < 3 && isSlotActive(direction, idx + 1)) {
                    idx++
                }
                spans.add(start..idx)
            }
            idx++
        }
        return if (spans.isEmpty()) listOf(1..1) else spans
    }
}

/**
 * iOS 27 Liquid Glass 吹风方向连滑多开胶囊轨：
 * - 从左往右拖过哪几格就连通点亮哪几格（如吹窗滑到吹面 = 同时开窗+面；滑到吹脚 = 全开）；
 * - 单独轻点某一格即可叠加或关闭该风向。
 */
@Composable
fun LiquidAirflowMultiSelectTrack(
    direction: XingruiVehicleActuator.FanDirection,
    onDirectionChange: (XingruiVehicleActuator.FanDirection) -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    trackHeight: Dp = 172.dp,
    trackPadding: Dp = 10.dp,
) {
    val latestDirection by rememberUpdatedState(direction)
    val latestOnChange by rememberUpdatedState(onDirectionChange)
    var dragAnchorSlot by remember { mutableIntStateOf(-1) }
    var draggingDirection by remember { mutableStateOf<XingruiVehicleActuator.FanDirection?>(null) }

    val effectiveDirection = draggingDirection ?: direction
    val trackRadius = trackHeight / 2
    val pillRadius = (trackHeight - trackPadding * 2) / 2
    val shadowTint = if (tokens.darkMode) Color(0x45000000) else Color(0x1E000000)
    val activeSpans = remember(effectiveDirection) { AirflowMaskLogic.contiguousActiveSpans(effectiveDirection) }

    BoxWithConstraints(
        modifier = modifier
            .height(trackHeight)
            .clip(RoundedCornerShape(trackRadius))
            .drawWithCache {
                val rPx = trackRadius.toPx()
                val strokeW = 1.3.dp.toPx()
                val half = strokeW / 2f
                val bgBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.subtleFill,
                        tokens.subtleFill.copy(alpha = (tokens.subtleFill.alpha * 0.76f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        tokens.tileRim,
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.35f).coerceIn(0f, 1f)),
                        tokens.tileRim.copy(alpha = (tokens.tileRim.alpha * 0.85f).coerceIn(0f, 1f)),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                )
                onDrawBehind {
                    drawRoundRect(brush = bgBrush, cornerRadius = CornerRadius(rPx, rPx))
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(half, half),
                        size = Size(size.width - strokeW, size.height - strokeW),
                        cornerRadius = CornerRadius((rPx - half).coerceAtLeast(0f)),
                        style = Stroke(width = strokeW),
                    )
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val slot = ((offset.x / w) * 3f).toInt().coerceIn(0, 2)
                        dragAnchorSlot = slot
                        draggingDirection = AirflowMaskLogic.directionForDragRange(slot, slot)
                    },
                    onDragEnd = {
                        val finalDir = draggingDirection
                        dragAnchorSlot = -1
                        draggingDirection = null
                        if (finalDir != null && finalDir != latestDirection) {
                            latestOnChange(finalDir)
                        }
                    },
                    onDragCancel = {
                        dragAnchorSlot = -1
                        draggingDirection = null
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val curSlot = ((change.position.x / w) * 3f).toInt().coerceIn(0, 2)
                        val anchor = if (dragAnchorSlot in 0..2) dragAnchorSlot else curSlot
                        draggingDirection = AirflowMaskLogic.directionForDragRange(anchor, curSlot)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val slot = ((offset.x / w) * 3f).toInt().coerceIn(0, 2)
                    val next = AirflowMaskLogic.directionForSingleTap(latestDirection, slot)
                    latestOnChange(next)
                }
            }
            .padding(trackPadding),
    ) {
        val innerWidth = maxWidth.coerceAtLeast(1.dp)
        val cellWidth = innerWidth / 3

        // 连通高瓷白胶囊底块（多选相邻自动连为一体！）
        for (span in activeSpans) {
            val spanCells = (span.last - span.first + 1).coerceAtLeast(1)
            Box(
                modifier = Modifier
                    .offset(x = cellWidth * span.first)
                    .width(cellWidth * spanCells)
                    .fillMaxHeight()
                    .shadow(
                        elevation = 7.dp,
                        shape = RoundedCornerShape(pillRadius),
                        ambientColor = shadowTint,
                        spotColor = shadowTint,
                    )
                    .clip(RoundedCornerShape(pillRadius))
                    .background(Color.White),
            )
        }

        Row(modifier = Modifier.fillMaxSize()) {
            for (slot in 0..2) {
                val active = AirflowMaskLogic.isSlotActive(effectiveDirection, slot)
                val iconTint = if (active) XingruiDesignTokens.AccentCoolBlue else tokens.inkSecondary
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (trackHeight >= 130.dp) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            XingruiSfAirflowIcon(
                                modeIndex = slot,
                                tint = iconTint,
                                size = 46.dp,
                            )
                            Text(
                                text = AirflowMaskLogic.SLOT_LABELS[slot],
                                color = if (active) tokens.activePillText else tokens.inkSecondary,
                                fontSize = 25.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            XingruiSfAirflowIcon(
                                modeIndex = slot,
                                tint = iconTint,
                                size = 34.dp,
                            )
                            Text(
                                text = AirflowMaskLogic.SLOT_LABELS[slot],
                                color = if (active) tokens.activePillText else tokens.inkSecondary,
                                fontSize = 25.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}
