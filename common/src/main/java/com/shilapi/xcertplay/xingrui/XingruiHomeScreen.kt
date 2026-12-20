package com.shilapi.xcertplay.xingrui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.ui.components.LvIcon

/**
 * 为星瑞横屏车机界面提供独立的受控密度基准（基于真实显示密度与 640dp 短边基准，
 * 避免上游按手机 375dp 基准放大 2.2 倍后把 1920x1080 车机逻辑画布挤爆）。
 */
@Composable
fun ProvideXingruiDensity(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val baseDensity = context.resources.displayMetrics.density
    val shortestWidthDp = minOf(config.screenWidthDp, config.screenHeightDp).coerceAtLeast(320)
    val scale = (shortestWidthDp / 640f).coerceIn(0.85f, 1.35f)
    val xingruiDensity = remember(baseDensity, scale) {
        Density(density = baseDensity * scale, fontScale = 1f)
    }
    CompositionLocalProvider(LocalDensity provides xingruiDensity, content = content)
}

/**
 * 多场景通用「已配对 iPhone 一键快切胶囊条」（首页 / 车控抽屉 / 设置页共用唯一组件）。
 */
@Composable
fun PairedIphoneQuickSwitchRow(
    phones: List<PairedIphoneRegistry.PairedIphoneItem>,
    darkMode: Boolean,
    onSelectPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (phones.isEmpty()) return
    val labelColor = if (darkMode) Color(0x99EBEBF5) else Color(0xFF636874)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Text(
            text = "切换手机",
            color = labelColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        phones.forEach { item ->
            val highlighted = item.isActiveCarPlay || item.isPreferred
            val bg = when {
                highlighted && darkMode -> Color(0x380A84FF)
                highlighted && !darkMode -> Color(0x24007AFF)
                darkMode -> Color(0x18FFFFFF)
                else -> Color(0x120F172A)
            }
            val borderCol = when {
                highlighted -> Color(0x995AC8FA)
                darkMode -> Color(0x26FFFFFF)
                else -> Color(0x220F172A)
            }
            val txtCol = when {
                highlighted && darkMode -> Color(0xFFFFFFFF)
                highlighted && !darkMode -> Color(0xFF0062CC)
                darkMode -> Color(0xD9EBEBF5)
                else -> Color(0xFF1D1D1F)
            }
            val dotCol = when {
                item.isActiveCarPlay -> Color(0xFF30D158)
                item.isBluetoothConnected -> Color(0xFF5AC8FA)
                item.isPreferred -> Color(0xFF0A84FF)
                else -> Color(0x668E8E93)
            }
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .border(0.9.dp, borderCol, RoundedCornerShape(999.dp))
                    .clickable { onSelectPhone(item) }
                    .padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotCol),
                )
                Text(
                    text = item.displayName,
                    color = txtCol,
                    fontSize = 13.sp,
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.isActiveCarPlay) {
                    Text(
                        text = "当前",
                        color = Color(0xFF30D158),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                } else if (item.isPreferred) {
                    Text(
                        text = "首选",
                        color = Color(0xFF5AC8FA),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * 25 款吉利星瑞专属 CarPlay 待连接首页（v0.2.1 交互与布局精修）：
 * - 醒目三主操作胶囊：「重新连接」+「舒适车控（空调·座椅·车窗·模式）」+「偏好设置」；
 * - 内置「已配对 iPhone 一键快切胶囊排」，点击另一台手机立即直拨切换；
 * - 右上角同时提供舒适车控与偏好设置双快捷圆钮，方便主驾单手盲点。
 */
@Composable
fun XingruiHomeScreen(
    darkMode: Boolean,
    statusText: String,
    wireless: Boolean,
    mfiReady: Boolean,
    onReconnect: () -> Unit,
    onOpenSettings: () -> Unit,
    onOneClickRestoreExit: () -> Unit,
    modifier: Modifier = Modifier,
    climateSummaryText: String? = null,
    onOpenClimateDrawer: () -> Unit = {},
    pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit = {},
) {
    ProvideXingruiDensity {
        val bgRes = if (darkMode) R.drawable.bg_xingrui_dark else R.drawable.bg_xingrui_light
        val cardColor = if (darkMode) Color(0xAD131720) else Color(0xC7FFFFFF)
        val cardBorder = if (darkMode) Color(0x33FFFFFF) else Color(0x52FFFFFF)
        val titleColor = if (darkMode) Color(0xFFFFFFFF) else Color(0xFF1D1D1F)
        val subColor = if (darkMode) Color(0xB3EBEBF5) else Color(0xFF5A606D)
        val primaryBg = if (darkMode) Color(0xFFFFFFFF) else Color(0xFF1D1D1F)
        val primaryText = if (darkMode) Color(0xFF111318) else Color(0xFFFFFFFF)
        val secondaryBg = if (darkMode) Color(0x22FFFFFF) else Color(0x140F172A)
        val secondaryText = if (darkMode) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)
        val climateBtnBrush = if (darkMode) {
            Brush.linearGradient(listOf(Color(0x520A84FF), Color(0x385AC8FA)))
        } else {
            Brush.linearGradient(listOf(Color(0x24007AFF), Color(0x1A5AC8FA)))
        }
        val climateBtnBorder = if (darkMode) Color(0x805AC8FA) else Color(0x66007AFF)
        val climateBtnText = if (darkMode) Color(0xFFFFFFFF) else Color(0xFF005EC4)
        val gearBg = if (darkMode) Color(0x24FFFFFF) else Color(0xC2FFFFFF)
        val gearTint = if (darkMode) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)

        Box(modifier.fillMaxSize()) {
            Image(
                painter = painterResource(bgRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 28.dp, vertical = 20.dp),
            ) {
                val compactHeight = maxHeight < 460.dp
                val cardHPad = if (compactHeight) 28.dp else 42.dp
                val cardVPad = if (compactHeight) 22.dp else 34.dp
                val iconBoxSize = if (compactHeight) 62.dp else 76.dp
                val iconGlyphSize = if (compactHeight) 32.dp else 38.dp

                // 右上角快捷胶囊 + 设置齿轮双入口
                Row(
                    modifier = Modifier.align(Alignment.TopEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(gearBg)
                            .border(0.8.dp, cardBorder, RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenClimateDrawer)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF5AC8FA)),
                        )
                        Text(
                            text = if (!climateSummaryText.isNullOrBlank()) {
                                "舒适车控 · $climateSummaryText"
                            } else {
                                "舒适车控"
                            },
                            color = gearTint,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(gearBg)
                            .border(0.8.dp, cardBorder, CircleShape)
                            .clickable(onClick = onOpenSettings),
                        contentAlignment = Alignment.Center,
                    ) {
                        LvIcon(
                            icon = R.drawable.ic_ms_settings,
                            tint = gearTint,
                            size = 21.dp,
                        )
                    }
                }

                // 居中苹果液态玻璃主面板
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .widthIn(min = 340.dp, max = 610.dp)
                        .clip(RoundedCornerShape(32.dp))
                        .background(cardColor)
                        .border(1.dp, cardBorder, RoundedCornerShape(32.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = cardHPad, vertical = cardVPad),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .size(iconBoxSize)
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        Color(0xFF5AC8FA),
                                        Color(0xFF0A84FF),
                                        Color(0xFF024F97),
                                    ),
                                ),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        LvIcon(
                            icon = R.drawable.ic_ms_play_circle,
                            tint = Color.White,
                            size = iconGlyphSize,
                        )
                    }

                    Spacer(Modifier.height(if (compactHeight) 14.dp else 20.dp))

                    Text(
                        text = if (mfiReady) "正在连接你的 iPhone" else "请先完成证书配置",
                        color = titleColor,
                        fontSize = if (compactHeight) 24.sp else 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(8.dp))

                    val hint = when {
                        !mfiReady -> "未在 Download/mfi 找到证书，请在偏好设置中一键绑定"
                        statusText.isNotBlank() -> statusText
                        wireless -> "请确认手机蓝牙与 Wi-Fi 已开启，靠近车机即可自动无线连接"
                        else -> "请通过主驾侧 USB 数据接口连接 iPhone"
                    }
                    Text(
                        text = hint,
                        color = subColor,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    if (pairedPhones.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        PairedIphoneQuickSwitchRow(
                            phones = pairedPhones,
                            darkMode = darkMode,
                            onSelectPhone = onSelectPairedPhone,
                        )
                    }

                    Spacer(Modifier.height(if (compactHeight) 18.dp else 24.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(primaryBg)
                                .clickable(onClick = onReconnect)
                                .padding(horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "重新连接",
                                color = primaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }

                        Row(
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(climateBtnBrush)
                                .border(1.dp, climateBtnBorder, RoundedCornerShape(999.dp))
                                .clickable(onClick = onOpenClimateDrawer)
                                .padding(horizontal = 22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            LvIcon(
                                icon = R.drawable.ic_ms_directions_car,
                                tint = climateBtnText,
                                size = 18.dp,
                            )
                            Text(
                                text = "舒适车控",
                                color = climateBtnText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }

                        Box(
                            modifier = Modifier
                                .height(46.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(secondaryBg)
                                .clickable(onClick = onOpenSettings)
                                .padding(horizontal = 22.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "偏好设置",
                                color = secondaryText,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    Text(
                        text = "一键彻底退出并归还原车机",
                        color = subColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onOneClickRestoreExit)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}
