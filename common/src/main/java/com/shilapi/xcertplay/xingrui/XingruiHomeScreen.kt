package com.shilapi.xcertplay.xingrui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon

/**
 * 25 款吉利星瑞专属 CarPlay 待连接首页（v0.5 视觉基线）：
 * 预渲染轻量化流体壁纸（E02 零模糊开销）+ 沉稳毛玻璃居中卡片 + 苹果纯白胶囊主按钮 + 右上角极简齿轮。
 */
@Composable
fun XingruiHomeScreen(
    darkMode: Boolean,
    statusText: String,
    wireless: Boolean,
    mfiReady: Boolean,
    onReconnect: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgRes = if (darkMode) R.drawable.bg_xingrui_dark else R.drawable.bg_xingrui_light
    val cardColor = if (darkMode) Color(0x9E14171E) else Color(0xB8FFFFFF)
    val titleColor = if (darkMode) Color(0xFFFFFFFF) else Color(0xFF1D1D1F)
    val subColor = if (darkMode) Color(0xA6EBEBF5) else Color(0xFF636874)
    val primaryBg = if (darkMode) Color(0xFFFFFFFF) else Color(0xFF1D1D1F)
    val primaryText = if (darkMode) Color(0xFF111318) else Color(0xFFFFFFFF)
    val secondaryBg = if (darkMode) Color(0x1FFFFFFF) else Color(0x140F172A)
    val secondaryText = if (darkMode) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)
    val gearBg = if (darkMode) Color(0x1FFFFFFF) else Color(0xB8FFFFFF)
    val gearTint = if (darkMode) Color(0xFFF5F5F7) else Color(0xFF1D1D1F)

    Box(modifier.fillMaxSize()) {
        Image(
            painter = painterResource(bgRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp, vertical = 20.dp),
        ) {
            // 右上角极简设置齿轮
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(gearBg)
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                LvIcon(
                    icon = R.drawable.ic_ms_settings,
                    tint = gearTint,
                    size = 22.dp,
                )
            }

            // 居中极简玻璃面板
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(min = 320.dp, max = 560.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(cardColor)
                    .padding(horizontal = 42.dp, vertical = 38.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 冰蓝液态玻璃图标
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(RoundedCornerShape(22.dp))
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
                        size = 42.dp,
                    )
                }

                Spacer(Modifier.height(24.dp))

                Text(
                    text = if (mfiReady) "正在连接你的 iPhone" else "请先完成证书配置",
                    color = titleColor,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(10.dp))

                val hint = when {
                    !mfiReady -> "未在 Download/mfi 找到证书，请在偏好设置中手动选择"
                    statusText.isNotBlank() -> statusText
                    wireless -> "请确认手机蓝牙与无线网络已开启"
                    else -> "请通过主驾侧 USB 接口连接 iPhone"
                }
                Text(
                    text = hint,
                    color = subColor,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(28.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        modifier = Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(primaryBg)
                            .clickable(onClick = onReconnect)
                            .padding(horizontal = 30.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "重新连接",
                            color = primaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .height(44.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(secondaryBg)
                            .clickable(onClick = onOpenSettings)
                            .padding(horizontal = 26.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "偏好设置",
                            color = secondaryText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}
