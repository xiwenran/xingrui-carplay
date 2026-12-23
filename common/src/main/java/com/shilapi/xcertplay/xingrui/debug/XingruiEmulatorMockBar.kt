package com.shilapi.xcertplay.xingrui.debug

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.LiquidGlassShell
import com.shilapi.xcertplay.xingrui.ProvideXingruiDensity
import com.shilapi.xcertplay.xingrui.XingruiDesignTokens
import com.shilapi.xcertplay.xingrui.XingruiGeelyShieldLogo
import com.shilapi.xcertplay.xingrui.XingruiLiquidAmbientBackdrop
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.cockpit.XingruiCockpitCoordinator
import com.shilapi.xcertplay.xingrui.trip.ActiveVehicleGuard
import com.shilapi.xcertplay.xingrui.vision.TurnBlindSpotController
import java.util.Locale

/**
 * 严格的桌面虚拟车机环境识别器：
 * 双重硬锁确保在 25 款吉利星瑞真车（`IHU623G` / `ecarx` / `mtk`）上 100% 返回 `false`，物理级零挂载。
 */
object XingruiEmulatorDetector {
    fun isRunningOnDesktopEmulator(): Boolean {
        val device = Build.DEVICE.orEmpty().lowercase(Locale.US)
        val product = Build.PRODUCT.orEmpty().lowercase(Locale.US)
        val hardware = Build.HARDWARE.orEmpty().lowercase(Locale.US)
        val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.US)
        val model = Build.MODEL.orEmpty().lowercase(Locale.US)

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
 * 25 款星瑞 Flyme Auto 原车 `112 px` 底部空调导航栏 1:1 仿真条（供电脑虚拟车机对比 1920x968 与 1920x1080）。
 */
@Composable
fun XingruiMockFlymeBottomBar(
    climateState: ClimateCockpitState,
    onOpenClimateDrawer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .height(112.dp)
                .background(Color(0xFF0E1016))
                .padding(horizontal = 42.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                Text("⊞", color = Color(0xFFD0D5DD), fontSize = 26.sp)
                Text(
                    text = "车辆",
                    color = Color(0xFFD0D5DD),
                    fontSize = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(onClick = onOpenClimateDrawer),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(42.dp),
                modifier = Modifier.clickable(onClick = onOpenClimateDrawer),
            ) {
                Text(
                    text = "‹   ${String.format(Locale.US, "%.1f°", climateState.driverTempC)}   ›",
                    color = Color(0xFFF5F5F7),
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    style = XingruiDesignTokens.TabularTextStyle,
                )
                Text(
                    text = "风量 ${climateState.fanSpeed}",
                    color = Color(0xFFB8C0CC),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "‹   ${String.format(Locale.US, "%.1f°", climateState.passengerTempC)}   ›",
                    color = Color(0xFFF5F5F7),
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    style = XingruiDesignTokens.TabularTextStyle,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                Text("360", color = Color(0xFFD0D5DD), fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("电话", color = Color(0xFFD0D5DD), fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * 1:1 匹配方案 B 定稿原型的 iOS 27 CarPlay 投屏导航仿真画面（仅在桌面虚拟车机无真实 iPhone 视频流时展示）：
 * - 左侧 112dp 宽、28dp 圆角苹果原生 CarPlay Dock（3 颗图标紧贴 09:41 5G 下方顶齐，第 3 颗为星瑞盾徽车标，点按切入原生座舱！）；
 * - 右侧地图画布（随 splitCardsVisible 自动伸缩宽度，模拟真实 iPhone updateViewArea 收缩 safeArea 效果）。
 */
@Composable
fun XingruiMockCarPlayStreamBackdrop(
    darkMode: Boolean,
    splitCardsVisible: Boolean = true,
    onTapOemCarIcon: () -> Unit = {},
    onTapWidgetsIcon: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        val mapBg = if (darkMode) Color(0xFF1A1E26) else Color(0xFFEDF1F8)
        val mapWater = if (darkMode) Color(0xFF212B3E) else Color(0xFFD7E6FB)
        val gridLine = if (darkMode) Color(0x18FFFFFF) else Color(0x1214161F)
        val routeColor = if (darkMode) Color(0xFF0A84FF) else Color(0xFF007AFF)

        Box(modifier = modifier.fillMaxSize()) {
            XingruiLiquidAmbientBackdrop(tokens = tokens)

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(XingruiDesignTokens.EdgePadDp),
                horizontalArrangement = Arrangement.spacedBy(XingruiDesignTokens.EdgePadDp),
            ) {
                // 1) 同宽同框苹果原生 CarPlay Dock（104dp，切页 0 跳动）
                LiquidGlassShell(
                    tokens = tokens,
                    backgroundColor = tokens.railBg,
                    modifier = Modifier
                        .width(XingruiDesignTokens.RailWidthDp)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 22.dp, bottom = 16.dp, start = 8.dp, end = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "09:41",
                            color = tokens.inkPrimary,
                            fontSize = 25.sp,
                            fontWeight = FontWeight.Bold,
                            style = XingruiDesignTokens.TabularTextStyle,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "▂▄▆█ 5G",
                            color = tokens.inkSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )

                        Spacer(Modifier.height(26.dp))

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            // 地图图标（当前选中）
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(Color(0xFF5AC8FA), Color(0xFF007AFF)),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Canvas(Modifier.size(32.dp)) {
                                    val w = size.width
                                    val h = size.height
                                    val p = Path().apply {
                                        moveTo(w * 0.5f, h * 0.14f)
                                        lineTo(w * 0.84f, h * 0.84f)
                                        lineTo(w * 0.5f, h * 0.68f)
                                        lineTo(w * 0.16f, h * 0.84f)
                                        close()
                                    }
                                    drawPath(p, color = Color.White)
                                }
                            }

                            // 音频图标 -> 预览小组件
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(Color(0xFFFF6482), Color(0xFFFA243C)),
                                        ),
                                    )
                                    .clickable(onClick = onTapWidgetsIcon),
                                contentAlignment = Alignment.Center,
                            ) {
                                LvIcon(icon = R.drawable.ic_xr_music_note, tint = Color.White, size = 30.dp)
                            }

                            // 星瑞座舱 OEM 盾徽车标（点击触发 onHostUiRequested 切入星瑞原生座舱！）
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(Color(0xFF3A3E48), Color(0xFF1F222A)),
                                        ),
                                    )
                                    .clickable(onClick = onTapOemCarIcon),
                                contentAlignment = Alignment.Center,
                            ) {
                                XingruiGeelyShieldLogo(size = 38.dp, tint = Color.White)
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        // 底部苹果九宫格键
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(tokens.subtleFill)
                                .clickable(onClick = onTapWidgetsIcon),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(Modifier.size(22.dp)) {
                                val r = 2.6.dp.toPx()
                                val step = size.minDimension / 2f
                                for (row in 0..2) {
                                    for (col in 0..2) {
                                        drawCircle(
                                            color = tokens.inkPrimary,
                                            radius = r,
                                            center = Offset(col * step, row * step),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 2) 中央清爽高明度/深空石墨导航地图卡（右侧展开 446dp+14dp=460dp 小卡片时 1:1 严丝合缝）
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(end = if (splitCardsVisible) 460.dp else 0.dp)
                        .clip(RoundedCornerShape(XingruiDesignTokens.RadiusShell))
                        .background(mapBg),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height

                        // 横向柔和河道带
                        val river = Path().apply {
                            moveTo(0f, h * 0.36f)
                            cubicTo(w * 0.35f, h * 0.30f, w * 0.65f, h * 0.38f, w, h * 0.32f)
                            lineTo(w, h * 0.46f)
                            cubicTo(w * 0.65f, h * 0.52f, w * 0.35f, h * 0.44f, 0f, h * 0.50f)
                            close()
                        }
                        drawPath(river, color = mapWater)

                        // 城市街区清爽网格
                        for (i in 1..4) {
                            val x = w * (i / 5f)
                            drawLine(gridLine, Offset(x, 0f), Offset(x, h), strokeWidth = 2f)
                        }
                        for (j in 1..4) {
                            val y = h * (j / 5f)
                            drawLine(gridLine, Offset(0f, y), Offset(w, y), strokeWidth = 2f)
                        }

                        // 主导航流线道路
                        val route = Path().apply {
                            moveTo(w * 0.42f, h)
                            cubicTo(w * 0.47f, h * 0.62f, w * 0.52f, h * 0.32f, w, h * 0.14f)
                        }
                        drawPath(
                            route,
                            color = routeColor.copy(alpha = 0.25f),
                            style = Stroke(width = 34f, cap = StrokeCap.Round),
                        )
                        drawPath(
                            route,
                            color = routeColor,
                            style = Stroke(width = 20f, cap = StrokeCap.Round),
                        )

                        // 导航光标圆盘
                        val carPos = Offset(w * 0.465f, h * 0.74f)
                        drawCircle(color = Color.White, radius = 24f, center = carPos)
                        val arrow = Path().apply {
                            moveTo(carPos.x, carPos.y - 11f)
                            lineTo(carPos.x + 9f, carPos.y + 9f)
                            lineTo(carPos.x, carPos.y + 4f)
                            lineTo(carPos.x - 9f, carPos.y + 9f)
                            close()
                        }
                        drawPath(arrow, color = Color(0xFF14161F))
                    }

                    // 左上角转向引导大卡
                    LiquidGlassShell(
                        tokens = tokens,
                        cornerRadius = 24.dp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(20.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(62.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(tokens.activePillBg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("↱", color = tokens.activePillText, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "380 米右转",
                                    color = tokens.inkPrimary,
                                    fontSize = 34.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                )
                                Text(
                                    text = "进入世纪大道辅路",
                                    color = tokens.inkSecondary,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    // 左下角剩余时间胶囊
                    LiquidGlassShell(
                        tokens = tokens,
                        cornerRadius = 22.dp,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(20.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .height(66.dp)
                                .padding(horizontal = 26.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                text = "18 分钟",
                                color = tokens.inkPrimary,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text(
                                text = "12.4 公里 · 09:59 到达",
                                color = tokens.inkSecondary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 桌面虚拟车机轻量联调胶囊（默认折叠为右上/右下小圆点，绝不遮挡正式 UI 截图与交互验收）。
 */
@Composable
fun XingruiEmulatorMockBar(
    mockStreaming: Boolean,
    onToggleMockStreaming: () -> Unit,
    mockFlymeBottomBar: Boolean,
    onToggleMockFlymeBottomBar: () -> Unit,
    darkMode: Boolean,
    onToggleAppearance: () -> Unit,
    drawerOpen: Boolean,
    onToggleDrawer: () -> Unit,
    onRefreshPairedPhones: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        var collapsed by remember { mutableStateOf(true) }
        var reverseStep by remember { mutableIntStateOf(0) }
        var blindSpotStep by remember { mutableIntStateOf(0) }
        var radarStep by remember { mutableIntStateOf(0) }
        var alertStep by remember { mutableIntStateOf(0) }
        var mockPhonesInjected by remember { mutableStateOf(false) }

        Row(
            modifier = modifier
                .padding(start = 152.dp, top = 4.dp, end = 22.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (collapsed) Color(0x38181B26) else Color(0xEB181B26))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { collapsed = !collapsed }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(XingruiDesignTokens.BrandGreen),
                )
                Text(
                    text = if (collapsed) "联调" else "收起联调",
                    color = Color(0xFFF5F5F7),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (!collapsed) {
                MockChip(if (mockStreaming) "切座舱页" else "切投屏导航", mockStreaming, onToggleMockStreaming)
                MockChip(if (darkMode) "切浅色" else "切深色", false, onToggleAppearance)
                MockChip(if (mockFlymeBottomBar) "全屏 1080" else "底栏 968", mockFlymeBottomBar, onToggleMockFlymeBottomBar)
                MockChip("快捷浮卡", drawerOpen, onToggleDrawer)
                MockChip(
                    label = when (blindSpotStep) {
                        1 -> "转向补盲：左"
                        2 -> "转向补盲：右"
                        else -> "转向补盲"
                    },
                    active = blindSpotStep > 0,
                    onClick = {
                        blindSpotStep = (blindSpotStep + 1) % 3
                        when (blindSpotStep) {
                            1 -> XingruiCockpitCoordinator.injectEmulatorTurnBlindSpotDemo(
                                TurnBlindSpotController.BlindSpotSide.LEFT,
                            )
                            2 -> XingruiCockpitCoordinator.injectEmulatorTurnBlindSpotDemo(
                                TurnBlindSpotController.BlindSpotSide.RIGHT,
                            )
                            else -> XingruiCockpitCoordinator.injectEmulatorTurnBlindSpotDemo(
                                TurnBlindSpotController.BlindSpotSide.NONE,
                            )
                        }
                    },
                )
                MockChip(
                    label = when (reverseStep) {
                        1 -> "倒车线：右"
                        2 -> "倒车线：左"
                        else -> "倒车线"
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
                        1 -> "雷达中距"
                        2 -> "雷达红区"
                        else -> "四角雷达"
                    },
                    active = radarStep > 0,
                    onClick = {
                        radarStep = (radarStep + 1) % 3
                        XingruiCockpitCoordinator.injectEmulatorRadarDemo(radarStep)
                    },
                )
                MockChip(
                    label = when (alertStep) {
                        1 -> "未关窗提醒"
                        2 -> "胎温提醒"
                        else -> "护车提醒"
                    },
                    active = alertStep > 0,
                    onClick = {
                        alertStep = (alertStep + 1) % 3
                        val now = System.currentTimeMillis()
                        val alert = when (alertStep) {
                            1 -> ActiveVehicleGuard.GuardAlert(
                                kind = ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW,
                                severity = ActiveVehicleGuard.AlertSeverity.CRITICAL,
                                title = "副驾窗与天窗尚未关严",
                                detail = "离车前可点击右侧按钮升齐全部车窗",
                                timestampMs = now,
                                showCloseAllWindowsAction = true,
                                unclosedItems = listOf("副驾窗", "全景天窗"),
                            )
                            2 -> ActiveVehicleGuard.GuardAlert(
                                kind = ActiveVehicleGuard.AlertKind.TIRE_OVERHEAT,
                                severity = ActiveVehicleGuard.AlertSeverity.WARNING,
                                title = "左前轮胎温偏高（82°C）",
                                detail = "建议适当减速并留意胎压变化",
                                timestampMs = now,
                                showCloseAllWindowsAction = false,
                            )
                            else -> null
                        }
                        XingruiCockpitCoordinator.injectEmulatorAlertDemo(alert)
                    },
                )
                MockChip(
                    label = if (mockPhonesInjected) "多手机：开" else "多手机",
                    active = mockPhonesInjected,
                    onClick = {
                        mockPhonesInjected = !mockPhonesInjected
                        if (mockPhonesInjected) {
                            PairedIphoneRegistry.setEmulatorMockPhones(
                                listOf(
                                    PairedIphoneRegistry.PairedIphoneItem(
                                        address = "AA:BB:CC:11:22:01",
                                        displayName = "西里的 iPhone",
                                        isBluetoothConnected = true,
                                        isPreferred = true,
                                        isActiveCarPlay = true,
                                        mruRank = 0,
                                    ),
                                    PairedIphoneRegistry.PairedIphoneItem(
                                        address = "AA:BB:CC:11:22:02",
                                        displayName = "家人的 iPhone",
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
    val bg = if (active) Color(0xFFFFFFFF) else Color(0x24FFFFFF)
    val txt = if (active) Color(0xFF14161F) else Color(0xFFF5F7FC)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = txt,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}
