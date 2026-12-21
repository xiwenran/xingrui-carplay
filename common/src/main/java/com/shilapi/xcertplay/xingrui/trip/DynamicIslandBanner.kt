package com.shilapi.xcertplay.xingrui.trip

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import java.util.Locale

/**
 * L0 车载大号高辨识度安全提醒悬浮胶囊（接入 1.20x 车载视网膜密度 + 放大字号与按钮，主驾一米外余光清晰可读；零实时阴影层）。
 */
@Composable
fun DynamicIslandBanner(
    alert: ActiveVehicleGuard.GuardAlert?,
    onCloseAllWindows: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
) {
    ProvideXingruiDensity {
        val tokens = XingruiDesignTokens.forMode(darkMode)
        AnimatedVisibility(
            visible = alert != null,
            enter = fadeIn() + slideInVertically(initialOffsetY = { -it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { -it / 2 }),
            modifier = modifier,
        ) {
            if (alert != null) {
                val dotColor = when (alert.severity) {
                    ActiveVehicleGuard.AlertSeverity.CRITICAL -> tokens.dangerRed
                    ActiveVehicleGuard.AlertSeverity.WARNING -> tokens.warningAmber
                    ActiveVehicleGuard.AlertSeverity.INFO -> tokens.iosSwitchGreen
                }
                val shape = RoundedCornerShape(26.dp)

                Row(
                    modifier = Modifier
                        .widthIn(min = 460.dp, max = 820.dp)
                        .clip(shape)
                        .background(tokens.popoverBg)
                        .padding(horizontal = 26.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )

                    Column(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = alert.title,
                            color = tokens.inkPrimary,
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (alert.detail.isNotBlank()) {
                            Text(
                                text = alert.detail,
                                color = tokens.inkSecondary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (alert.showCloseAllWindowsAction) {
                        Box(
                            modifier = Modifier
                                .height(50.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(tokens.primaryBtnBg)
                                .clickable(onClick = onCloseAllWindows)
                                .padding(horizontal = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "四窗全关",
                                color = tokens.primaryBtnText,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .height(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(tokens.subtleFill)
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "知道了",
                            color = tokens.inkPrimary,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 挂 P 档弹出的单次行程摘要卡（Siri 多色渐变圆环 + 大屏清晰字号）。
 */
@Composable
fun SingleTripRingCardBanner(
    card: NightOwlTripEngine.SingleTripRingCard,
    maintenanceStatus: MaintenanceLedger.MaintenanceStatus? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
) {
    ProvideXingruiDensity {
        val tokens = XingruiDesignTokens.forMode(darkMode)
        val shape = RoundedCornerShape(24.dp)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .clip(shape)
                .background(tokens.popoverBg)
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .drawWithCache {
                        val strokeOuter = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round)
                        val strokeMid = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round)
                        onDrawBehind {
                            val inset1 = 5.dp.toPx()
                            drawArc(
                                color = tokens.inkSecondary.copy(alpha = 0.18f),
                                startAngle = -90f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = Offset(inset1, inset1),
                                size = Size(size.width - inset1 * 2f, size.height - inset1 * 2f),
                                style = strokeOuter,
                            )
                            drawArc(
                                brush = XingruiDesignTokens.SiriHorizontalBrush,
                                startAngle = -90f,
                                sweepAngle = 360f * card.distanceRingProgress.coerceIn(0.08f, 1f),
                                useCenter = false,
                                topLeft = Offset(inset1, inset1),
                                size = Size(size.width - inset1 * 2f, size.height - inset1 * 2f),
                                style = strokeOuter,
                            )
                            val inset2 = 16.dp.toPx()
                            drawArc(
                                color = tokens.iosSwitchGreen.copy(alpha = 0.85f),
                                startAngle = -90f,
                                sweepAngle = 360f * card.fuelEfficiencyRingProgress.coerceIn(0.08f, 1f),
                                useCenter = false,
                                topLeft = Offset(inset2, inset2),
                                size = Size(size.width - inset2 * 2f, size.height - inset2 * 2f),
                                style = strokeMid,
                            )
                        }
                    },
            )

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val l100 = card.litersPer100Km?.let {
                    String.format(Locale.US, "%.1f L/100km", it)
                } ?: "短途参考"
                Text(
                    text = String.format(Locale.US, "%.1f km · %d 分钟", card.distanceKm, card.totalMinutes),
                    color = tokens.inkPrimary,
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    text = "$l100 · 耗油 ${String.format(Locale.US, "%.2f L", card.fuelUsedLiters)}",
                    color = tokens.inkSecondary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                if (maintenanceStatus != null && maintenanceStatus.urgency != MaintenanceLedger.Urgency.NORMAL) {
                    Text(
                        text = maintenanceStatus.summaryText,
                        color = if (maintenanceStatus.urgency == MaintenanceLedger.Urgency.OVERDUE) {
                            tokens.dangerRed
                        } else {
                            tokens.warningAmber
                        },
                        fontSize = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .height(48.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.subtleFill)
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "关闭", color = tokens.inkPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
