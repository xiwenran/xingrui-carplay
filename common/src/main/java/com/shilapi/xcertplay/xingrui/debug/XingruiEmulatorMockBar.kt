package com.shilapi.xcertplay.xingrui.debug

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.cockpit.XingruiCockpitCoordinator
import com.shilapi.xcertplay.xingrui.trip.ActiveVehicleGuard
import java.util.Locale

/**
 * 严格的桌面虚拟车机环境识别器：
 * 双重硬锁确保在 25 款吉利星瑞真车（`IHU623G` / `ecarx` / `mtk`）上 100% 返回 `false`，物理级零渲染。
 */
object XingruiEmulatorDetector {
    fun isRunningOnDesktopEmulator(): Boolean {
        val device = Build.DEVICE.orEmpty().lowercase(Locale.US)
        val product = Build.PRODUCT.orEmpty().lowercase(Locale.US)
        val hardware = Build.HARDWARE.orEmpty().lowercase(Locale.US)
        val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.US)
        val model = Build.MODEL.orEmpty().lowercase(Locale.US)

        // 真车硬排除（吉利 / 亿咖通 E02 IHU623G）
        if (device.contains("ihu") || product.contains("ihu") || hardware.contains("mt6") || hardware.contains("mt8")) {
            return false
        }
        return hardware.contains("ranchu") ||
            hardware.contains("goldfish") ||
            fingerprint.contains("generic") ||
            fingerprint.contains("sdk_gphone") ||
            product.contains("sdk_gphone") ||
            model.contains("sdk_gphone") ||
            model.contains("emulator")
    }
}

/**
 * 桌面虚拟车机专用「模拟 CarPlay 分屏投屏底板（高德导航 + Apple Music + 左侧苹果 Dock）」：
 * 让车主无需真机 iPhone 无线握手，即可在 Mac 1920x1080 窗口中 1:1 体验投屏态下的：
 * - 右侧边缘滑动/点击车控拉手；
 * - 投屏中点设置「不断连」叠加体验；
 * - 挂 R 挡 2800mm 轴距阿克曼倒车轨迹线叠加；
 * - 橙色四角雷达渐变呼吸光弧 + 顶部苹果灵动岛护车胶囊。
 */
@Composable
fun XingruiMockCarPlayStreamBackdrop(modifier: Modifier = Modifier) {
    ProvideXingruiDensity {
        Row(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFF0C1018))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 左侧 CarPlay 原生风格 Dock 栏
            Column(
                modifier = Modifier
                    .width(74.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xD91A1F2B))
                    .border(0.8.dp, Color(0x2EFFFFFF), RoundedCornerShape(24.dp))
                    .padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("09:41", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text("5G · 满格", color = Color(0x99EBEBF5), fontSize = 11.sp)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    MockDockAppIcon("高德", Color(0xFF0A84FF))
                    MockDockAppIcon("音乐", Color(0xFFFF2D55))
                    MockDockAppIcon("电话", Color(0xFF30D158))
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x26FFFFFF)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("■■", color = Color.White, fontSize = 11.sp)
                }
            }

            // 中间高德地图导航大卡片
            Box(
                modifier = Modifier
                    .weight(1.45f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(26.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF132033), Color(0xFF0E1826), Color(0xFF152538)),
                        ),
                    )
                    .border(0.8.dp, Color(0x26FFFFFF), RoundedCornerShape(26.dp)),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    // 模拟高德暗色道路网格与蓝色导航主路线
                    drawLine(Color(0x1FFFFFFF), Offset(0f, h * 0.65f), Offset(w, h * 0.35f), strokeWidth = 18f)
                    drawLine(Color(0x1AFFFFFF), Offset(w * 0.28f, 0f), Offset(w * 0.58f, h), strokeWidth = 14f)
                    val route = Path().apply {
                        moveTo(w * 0.48f, h * 0.92f)
                        quadraticTo(w * 0.50f, h * 0.52f, w * 0.72f, h * 0.28f)
                    }
                    drawPath(route, color = Color(0xFF0A84FF), style = Stroke(width = 16f, cap = StrokeCap.Round))
                    drawCircle(color = Color(0xFF5AC8FA), radius = 14f, center = Offset(w * 0.50f, h * 0.78f))
                }

                // 左上角高德转向引导卡
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(18.dp)
                        .width(260.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xE6161C28))
                        .border(0.8.dp, Color(0x385AC8FA), RoundedCornerShape(20.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("280 米后 右转", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text("进入 星瑞大道 · 预计 12 分钟到达", color = Color(0xB3EBEBF5), fontSize = 13.sp)
                }

                // 左下角巡航车速标
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(18.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xD9161C28))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("58", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("km/h · 模拟 CarPlay 投屏中", color = Color(0x99EBEBF5), fontSize = 12.sp)
                }
            }

            // 右侧音乐与行程分屏卡
            Column(
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFF231B32), Color(0xFF151824)),
                            ),
                        )
                        .border(0.8.dp, Color(0x26FFFFFF), RoundedCornerShape(26.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("正在播放 · Boom 3D NEON 已激活", color = Color(0xFF5AC8FA), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("晴天 (车载无损空间声场)", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text("周杰伦 · 叶惠美", color = Color(0xB3EBEBF5), fontSize = 14.sp)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Text("⏮", color = Color.White, fontSize = 22.sp)
                        Text("⏸", color = Color.White, fontSize = 24.sp)
                        Text("⏭", color = Color.White, fontSize = 22.sp)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xD9171C26))
                        .border(0.8.dp, Color(0x26FFFFFF), RoundedCornerShape(24.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("提示：试试点右侧边缘「车控」拉手或向左滑", color = Color(0xFF5AC8FA), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("投屏态下打开设置调音效/看油耗将保持连接不断开", color = Color(0xB3EBEBF5), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun MockDockAppIcon(label: String, color: Color) {
    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * 仅在 Mac 电脑虚拟车机窗口底部显示的「星瑞实况模拟调试台」（可一键折叠）。
 */
@Composable
fun XingruiEmulatorMockBar(
    mockStreaming: Boolean,
    onToggleMockStreaming: () -> Unit,
    drawerOpen: Boolean,
    onToggleDrawer: () -> Unit,
    onRefreshPairedPhones: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        var collapsed by remember { mutableStateOf(false) }
        var reverseStep by remember { mutableIntStateOf(0) }
        var radarStep by remember { mutableIntStateOf(0) }
        var alertStep by remember { mutableIntStateOf(0) }
        var mockPhonesInjected by remember { mutableStateOf(false) }

        Row(
            modifier = modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 14.dp, bottom = 10.dp, end = 14.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xE6101520))
                .border(1.dp, Color(0x665AC8FA), RoundedCornerShape(999.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x330A84FF))
                    .clickable { collapsed = !collapsed }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF30D158)),
                )
                Text(
                    text = if (collapsed) "展开 Mac 联调台" else "Mac 虚拟车机联调台",
                    color = Color(0xFF5AC8FA),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (!collapsed) {
                MockChip(
                    label = if (mockStreaming) "退出模拟投屏" else "1.模拟CarPlay投屏",
                    active = mockStreaming,
                    onClick = onToggleMockStreaming,
                )
                MockChip(
                    label = if (drawerOpen) "收起车控抽屉" else "2.舒适车控抽屉",
                    active = drawerOpen,
                    onClick = onToggleDrawer,
                )
                MockChip(
                    label = when (reverseStep) {
                        1 -> "3.R挡轨迹(右打轮)"
                        2 -> "3.R挡轨迹(左打轮)"
                        else -> "3.模拟R挡倒车线"
                    },
                    active = reverseStep > 0,
                    onClick = {
                        reverseStep = (reverseStep + 1) % 3
                        when (reverseStep) {
                            1 -> XingruiCockpitCoordinator.injectEmulatorReverseState(true, 260f)
                            2 -> XingruiCockpitCoordinator.injectEmulatorReverseState(true, -240f)
                            else -> XingruiCockpitCoordinator.injectEmulatorReverseState(false, 0f)
                        }
                    },
                )
                MockChip(
                    label = when (radarStep) {
                        1 -> "4.雷达黄橙(62cm)"
                        2 -> "4.雷达红危(26cm)"
                        else -> "4.四角雷达光弧"
                    },
                    active = radarStep > 0,
                    onClick = {
                        radarStep = (radarStep + 1) % 3
                        XingruiCockpitCoordinator.injectEmulatorRadarDemo(radarStep)
                    },
                )
                MockChip(
                    label = when (alertStep) {
                        1 -> "5.灵动岛:P档未关窗"
                        2 -> "5.灵动岛:胎温过热"
                        else -> "5.灵动岛护车预警"
                    },
                    active = alertStep > 0,
                    onClick = {
                        alertStep = (alertStep + 1) % 3
                        val now = System.currentTimeMillis()
                        val alert = when (alertStep) {
                            1 -> ActiveVehicleGuard.GuardAlert(
                                kind = ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW,
                                severity = ActiveVehicleGuard.AlertSeverity.CRITICAL,
                                title = "P 档驻车提醒：副驾窗与天窗尚未关严",
                                detail = "离车前可点右侧按钮一键升齐四窗与天窗防进水防盗",
                                timestampMs = now,
                                showCloseAllWindowsAction = true,
                                unclosedItems = listOf("副驾窗", "全景天窗"),
                            )
                            2 -> ActiveVehicleGuard.GuardAlert(
                                kind = ActiveVehicleGuard.AlertKind.TIRE_OVERHEAT,
                                severity = ActiveVehicleGuard.AlertSeverity.CRITICAL,
                                title = "左前轮胎温偏高 (82°C)",
                                detail = "建议减速驶入就近服务区降温检查胎压",
                                timestampMs = now,
                                showCloseAllWindowsAction = false,
                            )
                            else -> null
                        }
                        XingruiCockpitCoordinator.injectEmulatorAlertDemo(alert)
                    },
                )
                MockChip(
                    label = if (mockPhonesInjected) "6.已注入双iPhone" else "6.模拟多台iPhone",
                    active = mockPhonesInjected,
                    onClick = {
                        mockPhonesInjected = !mockPhonesInjected
                        if (mockPhonesInjected) {
                            PairedIphoneRegistry.setEmulatorMockPhones(
                                listOf(
                                    PairedIphoneRegistry.PairedIphoneItem(
                                        address = "AA:BB:CC:11:22:01",
                                        displayName = "西里的 iPhone 16 Pro",
                                        isBluetoothConnected = true,
                                        isPreferred = true,
                                        isActiveCarPlay = true,
                                        mruRank = 0,
                                    ),
                                    PairedIphoneRegistry.PairedIphoneItem(
                                        address = "AA:BB:CC:11:22:02",
                                        displayName = "备用 iPhone 15",
                                        isBluetoothConnected = true,
                                        isPreferred = false,
                                        isActiveCarPlay = false,
                                        mruRank = 1,
                                    ),
                                ),
                            )
                        } else {
                            PairedIphoneRegistry.setEmulatorMockPhones(null)
                        }
                        onRefreshPairedPhones()
                    },
                )
            }
        }
    }
}

@Composable
private fun MockChip(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (active) Color(0x4730D158) else Color(0x1FFFFFFF)
    val border = if (active) Color(0x9930D158) else Color(0x33FFFFFF)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(0.8.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color(0xFFF5F5F7),
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
