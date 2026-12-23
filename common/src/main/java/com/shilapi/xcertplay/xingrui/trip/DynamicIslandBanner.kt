package com.shilapi.xcertplay.xingrui.trip

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import kotlinx.coroutines.delay
import java.util.Locale

private const val BANNER_AUTO_DISMISS_MS = 2_800L

/**
 * L0 车载高辨识度顶部提醒胶囊（中性深空石墨毛玻璃 + 最多展示 2.8 秒自动平滑淡出收起，绝不长期固定霸占顶部挡手）。
 */
@Composable
fun DynamicIslandBanner(
    alert: ActiveVehicleGuard.GuardAlert?,
    onCloseAllWindows: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
    autoDismissMs: Long = BANNER_AUTO_DISMISS_MS,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        val latestOnDismiss by rememberUpdatedState(onDismiss)
        var autoHidden by remember(alert) { mutableStateOf(false) }

        LaunchedEffect(alert, autoDismissMs) {
            if (alert != null && autoDismissMs > 0L) {
                delay(autoDismissMs)
                autoHidden = true
                latestOnDismiss()
            }
        }

        AnimatedVisibility(
            visible = alert != null && !autoHidden,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200), initialOffsetY = { -it / 2 }),
            exit = fadeOut(tween(240)) + slideOutVertically(tween(240), targetOffsetY = { -it / 2 }),
            modifier = modifier,
        ) {
            if (alert != null) {
                val dotColor = when (alert.severity) {
                    ActiveVehicleGuard.AlertSeverity.CRITICAL -> tokens.dangerRed
                    ActiveVehicleGuard.AlertSeverity.WARNING -> tokens.warningAmber
                    ActiveVehicleGuard.AlertSeverity.INFO -> tokens.iosSwitchGreen
                }

                LiquidGlassShell(
                    tokens = tokens,
                    isPopover = true,
                    cornerRadius = 26.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(min = 420.dp, max = 760.dp)
                            .padding(horizontal = 24.dp, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )

                        Column(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = alert.title,
                                color = tokens.inkPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (alert.detail.isNotBlank()) {
                                Text(
                                    text = alert.detail,
                                    color = tokens.inkSecondary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (alert.showCloseAllWindowsAction) {
                            Box(
                                modifier = Modifier
                                    .height(46.dp)
                                    .clip(RoundedCornerShape(15.dp))
                                    .background(tokens.activePillBg)
                                    .clickable {
                                        autoHidden = true
                                        onCloseAllWindows()
                                    }
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "四窗全关",
                                    color = tokens.activePillText,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(15.dp))
                                .background(tokens.subtleFill)
                                .clickable {
                                    autoHidden = true
                                    onDismiss()
                                }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "知道了",
                                color = tokens.inkPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 挂 P 档弹出的单次行程摘要卡（最多展示 2.8 秒自动平滑淡出收起，绝不常驻顶部挡手）。
 */
@Composable
fun SingleTripRingCardBanner(
    card: NightOwlTripEngine.SingleTripRingCard,
    maintenanceStatus: MaintenanceLedger.MaintenanceStatus? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    darkMode: Boolean = true,
    autoDismissMs: Long = BANNER_AUTO_DISMISS_MS,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        val latestOnDismiss by rememberUpdatedState(onDismiss)
        var autoHidden by remember(card) { mutableStateOf(false) }

        LaunchedEffect(card, autoDismissMs) {
            if (autoDismissMs > 0L) {
                delay(autoDismissMs)
                autoHidden = true
                latestOnDismiss()
            }
        }

        AnimatedVisibility(
            visible = !autoHidden,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200), initialOffsetY = { -it / 2 }),
            exit = fadeOut(tween(240)) + slideOutVertically(tween(240), targetOffsetY = { -it / 2 }),
            modifier = modifier,
        ) {
            LiquidGlassShell(
                tokens = tokens,
                isPopover = true,
                cornerRadius = 24.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 640.dp)
                        .padding(horizontal = 22.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .drawWithCache {
                                val strokeOuter = Stroke(width = 6.5.dp.toPx(), cap = StrokeCap.Round)
                                val strokeMid = Stroke(width = 5.5.dp.toPx(), cap = StrokeCap.Round)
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
                                        brush = XingruiDesignTokens.AccentBlueHorizontalBrush,
                                        startAngle = -90f,
                                        sweepAngle = 360f * card.distanceRingProgress.coerceIn(0.08f, 1f),
                                        useCenter = false,
                                        topLeft = Offset(inset1, inset1),
                                        size = Size(size.width - inset1 * 2f, size.height - inset1 * 2f),
                                        style = strokeOuter,
                                    )
                                    val inset2 = 15.dp.toPx()
                                    drawArc(
                                        color = tokens.iosSwitchGreen.copy(alpha = 0.90f),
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

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val l100 = card.litersPer100Km?.let {
                            String.format(Locale.US, "%.1f L/100km", it)
                        } ?: "短途参考"
                        Text(
                            text = String.format(Locale.US, "%.1f km · %d 分钟", card.distanceKm, card.totalMinutes),
                            color = tokens.inkPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            style = XingruiDesignTokens.TabularTextStyle,
                            maxLines = 1,
                        )
                        Text(
                            text = "$l100 · 耗油 ${String.format(Locale.US, "%.2f L", card.fuelUsedLiters)}",
                            color = tokens.inkSecondary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                            style = XingruiDesignTokens.TabularTextStyle,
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
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .height(46.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(tokens.subtleFill)
                            .clickable {
                                autoHidden = true
                                onDismiss()
                            }
                            .padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(text = "关闭", color = tokens.inkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
