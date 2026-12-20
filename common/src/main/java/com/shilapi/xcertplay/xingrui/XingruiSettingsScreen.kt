package com.shilapi.xcertplay.xingrui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.ScreenLogLine
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.update.QrCodeMatrix
import com.shilapi.xcertplay.xingrui.update.WifiQrHelper
import java.util.Locale

enum class XingruiSettingsTab(val title: String, @param:DrawableRes val icon: Int) {
    DISPLAY("显示与连接", R.drawable.ic_ms_display_settings),
    AUDIO("音效与车控", R.drawable.ic_ms_graphic_eq),
    UPDATE("更新与行程", R.drawable.ic_ms_refresh),
}

data class XingruiSettingsState(
    val darkMode: Boolean,
    val versionName: String,
    val hideTopBar: Boolean,
    val keepBottomBar: Boolean,
    val clarity: XingruiPreset.ClarityPreset,
    val quickCapsuleEnabled: Boolean,
    val highRefreshRate: Boolean,
    val appearanceMode: XingruiPreset.AppearanceMode,
    val safeAreaConfigured: Boolean,
    val wirelessEnabled: Boolean,
    val hotspotMode: WirelessHotspotMode,
    val manualHotspotSsid: String,
    val manualHotspotPassphrase: String,
    val autoStartOnBoot: Boolean,
    val mfiReady: Boolean,
    val audioFocusEnabled: Boolean,
    val advancedAudioMappingSupported: Boolean,
    val advancedAudioMapping: Boolean,
    val micGainPercent: Int,
    val usbConnected: Boolean,
    val updateStatusText: String,
    val checkingUpdate: Boolean,
    val downloadingProgress: Int?,
    val pendingRelease: AppUpdater.ReleaseInfo?,
    val lanPushSession: LanApkPushServer.ActiveSessionInfo?,
    val lanPushStatusText: String,
    val pendingLanApk: LanApkPushServer.PendingLanApk?,
    val liveSignals: LiveVehicleSignalsSnapshot,
    val driveModeCaptureStatus: String,
    val driveModeSnapshotCount: Int,
    val latestCapturedKeyText: String,
    val memoryLogKb: Int,
    val exportStatusText: String,
    val logLines: List<ScreenLogLine>,
    val cockpit: CockpitUiSnapshot = CockpitUiSnapshot(),
    val climateState: ClimateCockpitState = ClimateCockpitState(),
    val pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    val isStreamingNow: Boolean = false,
)

data class XingruiSettingsActions(
    val onCloseAndApply: () -> Unit,
    val onDiscard: () -> Unit,
    val onHideTopBarChange: (Boolean) -> Unit,
    val onKeepBottomBarChange: (Boolean) -> Unit,
    val onClarityChange: (XingruiPreset.ClarityPreset) -> Unit,
    val onQuickCapsuleChange: (Boolean) -> Unit,
    val onHighRefreshChange: (Boolean) -> Unit,
    val onAppearanceChange: (XingruiPreset.AppearanceMode) -> Unit,
    val onOpenSafeAreaEditor: () -> Unit,
    val onWirelessChange: (Boolean) -> Unit,
    val onHotspotModeChange: (WirelessHotspotMode) -> Unit,
    val onManualHotspotSsidChange: (String) -> Unit,
    val onManualHotspotPassphraseChange: (String) -> Unit,
    val onAutoStartChange: (Boolean) -> Unit,
    val onAutoBindMfi: () -> Unit,
    val onAudioFocusChange: (Boolean) -> Unit,
    val onAdvancedAudioMappingChange: (Boolean) -> Unit,
    val onMicGainStep: (Int) -> Unit,
    val onCheckUpdate: () -> Unit,
    val onInstallPendingUpdate: () -> Unit,
    val onDismissPendingUpdate: () -> Unit,
    val onStartLanPush: () -> Unit,
    val onStopLanPush: () -> Unit,
    val onConfirmLanApkInstall: () -> Unit,
    val onRejectLanApkInstall: () -> Unit,
    val onRefreshLiveSignals: () -> Unit,
    val onCaptureDriveModeStep: (String) -> Unit,
    val onClearDriveModeCapture: () -> Unit,
    val onExportProbe: () -> Unit,
    val onOneClickRestoreExit: (pauseAutoStart: Boolean) -> Unit,
    val onOpenAdvancedUpstreamSettings: () -> Unit,
    val onOpenClimateDrawer: () -> Unit = {},
    val onToggleNightEyeShield: (Boolean) -> Unit = {},
    val onStepNightEyeShieldDim: (Int) -> Unit = {},
    val onToggleBoomEnabled: (Boolean) -> Unit = {},
    val onSelectBoomPreset: (BoomPreset) -> Unit = {},
    val onStepBoomGain: (Float) -> Unit = {},
    val onStepBoomWidth: (Float) -> Unit = {},
    val onStepBoomBass: (Float) -> Unit = {},
    val onToggleReverseDuck: (Boolean) -> Unit = {},
    val onToggleCallFanReduce: (Boolean) -> Unit = {},
    val onToggleAutoRestoreDriveMode: (Boolean) -> Unit = {},
    val onToggleAutoCloseWindowsOnRain: (Boolean) -> Unit = {},
    val onToggleHometownOdorLock: (Boolean) -> Unit = {},
    val onStartDvrLanQr: () -> Unit = {},
    val onStopDvrLanQr: () -> Unit = {},
    val onStartParkingGuideQr: () -> Unit = {},
    val onStopParkingGuideQr: () -> Unit = {},
    val onCalibrateRefuel: (Double) -> Unit = {},
    val onRecordMaintenanceDone: () -> Unit = {},
    val onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit = {},
)

private data class XingruiPalette(
    val railBg: Color,
    val cardBg: Color,
    val railActiveBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val divider: Color,
    val accentBlue: Color,
    val appleGreen: Color,
    val segTrack: Color,
    val segActiveBg: Color,
    val segActiveText: Color,
)

private fun paletteFor(darkMode: Boolean): XingruiPalette = if (darkMode) {
    XingruiPalette(
        railBg = Color(0xC2181A20),
        cardBg = Color(0xC2181A20),
        railActiveBg = Color(0x21FFFFFF),
        textPrimary = Color(0xFFF5F5F7),
        textSecondary = Color(0x8CEBEBF5),
        textMuted = Color(0x66EBEBF5),
        divider = Color(0x14FFFFFF),
        accentBlue = Color(0xFF0A84FF),
        appleGreen = Color(0xFF30D158),
        segTrack = Color(0x14FFFFFF),
        segActiveBg = Color(0x30FFFFFF),
        segActiveText = Color(0xFFFFFFFF),
    )
} else {
    XingruiPalette(
        railBg = Color(0xB8FFFFFF),
        cardBg = Color(0xBAFFFFFF),
        railActiveBg = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF1D1D1F),
        textSecondary = Color(0xFF636874),
        textMuted = Color(0xFF7C828F),
        divider = Color(0x100F172A),
        accentBlue = Color(0xFF0071E3),
        appleGreen = Color(0xFF30D158),
        segTrack = Color(0x100F172A),
        segActiveBg = Color(0xFFFFFFFF),
        segActiveText = Color(0xFF1D1D1F),
    )
}

/**
 * 25 款星瑞专属苹果圆角分组设置页（v0.5 视觉基线 + 响应式防裁切适配）：
 * 自适应紧凑左栏（支持纵向滚动防底部裁切）+ 无硬边框圆角分组列表 + 底部保留进入完整原版高级设置入口。
 */
@Composable
fun XingruiSettingsScreen(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    modifier: Modifier = Modifier,
) {
    ProvideXingruiDensity {
        val palette = remember(state.darkMode) { paletteFor(state.darkMode) }
        val bgRes = if (state.darkMode) R.drawable.bg_xingrui_dark else R.drawable.bg_xingrui_light
        var selectedTab by remember { mutableStateOf(XingruiSettingsTab.DISPLAY) }
        var showLogsDialog by remember { mutableStateOf(false) }
        var showExitConfirmDialog by remember { mutableStateOf(false) }
        var pauseAutoStartOnExit by remember { mutableStateOf(false) }

        Box(modifier.fillMaxSize()) {
            Image(
                painter = painterResource(bgRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                val railWidth = (maxWidth * 0.26f).coerceIn(184.dp, 240.dp)
                val compactSeg = maxWidth < 760.dp

                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // 左侧紧凑通栏导航（可滚动，确保小高度下底部入口永不被裁切）
                    Column(
                        modifier = Modifier
                            .width(railWidth)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(22.dp))
                            .background(palette.railBg)
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(onClick = actions.onCloseAndApply)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LvIcon(R.drawable.ic_ms_arrow_back, tint = palette.textPrimary, size = 18.dp)
                                Text(
                                    text = if (state.isStreamingNow) "完成返回" else "保存并返回",
                                    color = palette.textPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Spacer(Modifier.height(10.dp))

                            XingruiSettingsTab.entries.forEach { tab ->
                                val active = tab == selectedTab
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (active) palette.railActiveBg else Color.Transparent)
                                        .clickable { selectedTab = tab }
                                        .padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    LvIcon(
                                        icon = tab.icon,
                                        tint = if (active) palette.textPrimary else palette.textSecondary,
                                        size = 18.dp,
                                    )
                                    Text(
                                        text = tab.title,
                                        color = if (active) palette.textPrimary else palette.textSecondary,
                                        fontSize = 15.sp,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                        }

                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        pauseAutoStartOnExit = false
                                        showExitConfirmDialog = true
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "退出归还原车",
                                    color = Color(0xFFFF453A),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(onClick = actions.onOpenAdvancedUpstreamSettings)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "完整高级设置",
                                    color = palette.textSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                LvIcon(R.drawable.ic_ms_chevron_right, tint = palette.textMuted, size = 16.dp)
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "v${state.versionName}",
                                    color = palette.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                )
                                Text(
                                    text = "取消",
                                    color = palette.textMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = actions.onDiscard)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    // 右侧苹果圆角分组列表
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = selectedTab.title,
                            color = palette.textPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 6.dp),
                        )

                        when (selectedTab) {
                            XingruiSettingsTab.DISPLAY -> DisplayTabContent(state, actions, palette, compactSeg)
                            XingruiSettingsTab.AUDIO -> AudioTabContent(state, actions, palette)
                            XingruiSettingsTab.UPDATE -> UpdateTabContent(
                                state = state,
                                actions = actions,
                                palette = palette,
                                onOpenLogs = { showLogsDialog = true },
                                onRequestExit = {
                                    pauseAutoStartOnExit = false
                                    showExitConfirmDialog = true
                                },
                            )
                        }
                    }
                }
            }
        }

        // 在线发现新版本弹窗（附完整 SHA-256 核验提示）
        val release = state.pendingRelease
        if (release != null) {
            AlertDialog(
                onDismissRequest = actions.onDismissPendingUpdate,
                title = { Text("发现新版本 ${release.tagName}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(release.notes)
                        Text(
                            text = "SHA-256: ${release.expectedSha256}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        state.downloadingProgress?.let { pct ->
                            Text("正在下载并校验 SHA-256：$pct%", fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = actions.onInstallPendingUpdate,
                        enabled = state.downloadingProgress == null,
                    ) {
                        Text(if (state.downloadingProgress == null) "校验并更新" else "下载中…")
                    }
                },
                dismissButton = {
                    TextButton(onClick = actions.onDismissPendingUpdate) {
                        Text("稍后再说")
                    }
                },
            )
        }

        // 5GHz 局域网秒推升级双二维码弹窗（免密连 5GHz Wi-Fi 码 + 推送升级码）
        val lanSession = state.lanPushSession
        if (lanSession != null && state.pendingLanApk == null) {
            val qrMatrix = remember(lanSession.url) {
                runCatching { QrCodeMatrix.encode(lanSession.url) }.getOrNull()
            }
            val effectiveSsid = lanSession.temporaryHotspotSsid ?: state.cockpit.active5GhzWifiSsid
            val effectivePass = lanSession.temporaryHotspotPassphrase ?: state.cockpit.active5GhzWifiPassphrase
            val wifiMatrix = remember(effectiveSsid, effectivePass) {
                if (!effectiveSsid.isNullOrBlank()) {
                    runCatching {
                        val sec = if (effectivePass.isNullOrEmpty()) WifiQrHelper.SecurityType.NONE else WifiQrHelper.SecurityType.WPA
                        WifiQrHelper.encodeWifiQrMatrix(effectiveSsid, effectivePass.orEmpty(), sec)
                    }.getOrNull()
                } else {
                    null
                }
            }
            AlertDialog(
                onDismissRequest = actions.onStopLanPush,
                title = { Text("手机 5GHz 局域网免 U 盘秒推升级") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "若 iPhone 正连着无线 CarPlay，直接扫右码上传 APK；若未连，先用苹果相机扫左码自动加入车机 5GHz Wi-Fi：",
                            fontSize = 13.sp,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (wifiMatrix != null && !effectiveSsid.isNullOrBlank()) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    QrCodeView(matrix = wifiMatrix, modifier = Modifier.size(144.dp))
                                    Spacer(Modifier.height(4.dp))
                                    Text("① 扫此码连 5GHz ($effectiveSsid)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            if (qrMatrix != null) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    QrCodeView(matrix = qrMatrix, modifier = Modifier.size(144.dp))
                                    Spacer(Modifier.height(4.dp))
                                    Text("② 扫此码推送 APK 更新", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        Text(
                            text = lanSession.url,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                        if (state.lanPushStatusText.isNotBlank()) {
                            Text(state.lanPushStatusText, fontSize = 12.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = actions.onStopLanPush) {
                        Text("关闭通道并作废令牌")
                    }
                },
            )
        }

        // 60fps 记录仪局域网秒看二维码弹窗
        val dvrUrl = state.cockpit.dvrGalleryUrl
        if (dvrUrl != null) {
            val dvrMatrix = remember(dvrUrl) { runCatching { QrCodeMatrix.encode(dvrUrl) }.getOrNull() }
            AlertDialog(
                onDismissRequest = actions.onStopDvrLanQr,
                title = { Text("60fps 行车记录仪手机秒看与原片下载") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "iPhone 相机扫码直连车机 5GHz 零拷贝流（熄火未开主驾门息屏期仍可流畅拖进度条回放）：",
                            fontSize = 13.sp,
                        )
                        if (dvrMatrix != null) {
                            QrCodeView(matrix = dvrMatrix, modifier = Modifier.size(172.dp))
                        }
                        Text(text = dvrUrl, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        Text(
                            text = "${state.cockpit.dvrRootSummary} · 已自动锁存紧急事件 ${state.cockpit.lockedIncidentCount} 组",
                            fontSize = 12.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = actions.onStopDvrLanQr) {
                        Text("关闭回放通道")
                    }
                },
            )
        }

        // 地库四向留证离线寻车二维码弹窗
        val parkUrl = state.cockpit.parkingGuideUrl
        if (parkUrl != null) {
            val parkMatrix = remember(parkUrl) { runCatching { QrCodeMatrix.encode(parkUrl) }.getOrNull() }
            AlertDialog(
                onDismissRequest = actions.onStopParkingGuideQr,
                title = { Text("地库四向留证 & 离线倒放寻车卡") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "iPhone 相机扫码：可一键将「倒放找车路线 + 四向周边防剐蹭留证拼图」存入相册，或下载离线 .html 单文件：",
                            fontSize = 13.sp,
                        )
                        if (parkMatrix != null) {
                            QrCodeView(matrix = parkMatrix, modifier = Modifier.size(172.dp))
                        }
                        Text(text = parkUrl, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        Text(text = state.cockpit.parkingGuideStatus, fontSize = 12.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = actions.onStopParkingGuideQr) {
                        Text("关闭寻车二维码")
                    }
                },
            )
        }

        // 车机屏幕人工确认弹窗（局域网收包后必须由车主在车机屏幕核对版本与 SHA-256 后点确认）
        val pendingLan = state.pendingLanApk
        if (pendingLan != null) {
            AlertDialog(
                onDismissRequest = actions.onRejectLanApkInstall,
                title = { Text("确认安装手机推送的更新？") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("文件名：${pendingLan.fileName}", fontSize = 13.sp)
                        Text("包名：${pendingLan.packageName}", fontSize = 13.sp)
                        Text(
                            "版本：v${state.versionName} → v${pendingLan.versionName} (${pendingLan.versionCode})",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "体积：${"%.2f".format(pendingLan.sizeBytes / (1024.0 * 1024.0))} MB",
                            fontSize = 13.sp,
                        )
                        Text(
                            text = "完整 SHA-256：\n${pendingLan.sha256}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = actions.onConfirmLanApkInstall) {
                        Text("确认安装此更新")
                    }
                },
                dismissButton = {
                    TextButton(onClick = actions.onRejectLanApkInstall) {
                        Text("取消并删除")
                    }
                },
            )
        }

        // 一键彻底退出并 100% 归还原车机确认弹窗
        if (showExitConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showExitConfirmDialog = false },
                title = { Text("彻底退出并 100% 归还原车机？") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "将立即关闭无线热点、释放音频焦点与车机回调并彻底终止进程（0 后台、0 耗电），完全归还原车系统。",
                            fontSize = 13.sp,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { pauseAutoStartOnExit = !pauseAutoStartOnExit },
                        ) {
                            Checkbox(
                                checked = pauseAutoStartOnExit,
                                onCheckedChange = { pauseAutoStartOnExit = it },
                            )
                            Text("同时暂停下次开机自动启动", fontSize = 14.sp)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showExitConfirmDialog = false
                            actions.onOneClickRestoreExit(pauseAutoStartOnExit)
                        },
                    ) {
                        Text("立即彻底退出", color = Color(0xFFFF453A))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showExitConfirmDialog = false }) {
                        Text("取消")
                    }
                },
            )
        }

        // 折叠的内存环形日志弹窗
        if (showLogsDialog) {
            AlertDialog(
                onDismissRequest = { showLogsDialog = false },
                title = { Text("内存环形调试日志（${state.memoryLogKb} KB / 512 KB）") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        val text = if (state.logLines.isEmpty()) {
                            "暂无日志记录"
                        } else {
                            state.logLines.takeLast(80).joinToString("\n") { it.text }
                        }
                        Text(
                            text = text,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showLogsDialog = false }) {
                        Text("关闭")
                    }
                },
            )
        }
    }
}

@Composable
private fun DisplayTabContent(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    palette: XingruiPalette,
    compactSeg: Boolean,
) {
    SettingsSection("星瑞画面", palette) {
        SettingsValueRow(
            label = "打开全屏舒适车控抽屉",
            value = "空调 · 座椅 · 车窗 · 模式",
            showChevron = true,
            onClick = actions.onOpenClimateDrawer,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "隐藏原车顶部状态栏（防双栏重叠）",
            checked = state.hideTopBar,
            onCheckedChange = actions.onHideTopBarChange,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "保留原车底部空调栏",
            checked = state.keepBottomBar,
            onCheckedChange = actions.onKeepBottomBarChange,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSegmentedRow(
            label = "画面清晰度",
            options = XingruiPreset.ClarityPreset.entries.map { it.label },
            selectedIndex = XingruiPreset.ClarityPreset.entries.indexOf(state.clarity),
            onSelected = { idx -> actions.onClarityChange(XingruiPreset.ClarityPreset.entries[idx]) },
            palette = palette,
            compact = compactSeg,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "投屏右侧液态玻璃车控拉手（支持点击或左滑）",
            checked = state.quickCapsuleEnabled,
            onCheckedChange = actions.onQuickCapsuleChange,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "60 fps 高刷新率",
            checked = state.highRefreshRate,
            onCheckedChange = actions.onHighRefreshChange,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSegmentedRow(
            label = "外观模式",
            options = XingruiPreset.AppearanceMode.entries.map { it.label },
            selectedIndex = XingruiPreset.AppearanceMode.entries.indexOf(state.appearanceMode),
            onSelected = { idx -> actions.onAppearanceChange(XingruiPreset.AppearanceMode.entries[idx]) },
            palette = palette,
            compact = compactSeg,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "深夜高速极暗柔光护眼蒙层",
            checked = state.climateState.nightEyeShieldEnabled,
            onCheckedChange = actions.onToggleNightEyeShield,
            palette = palette,
        )
        if (state.climateState.nightEyeShieldEnabled) {
            SectionDivider(palette)
            SettingsStepValueRow(
                label = "护眼压暗强度（100% 触控透传）",
                valueText = "${state.climateState.nightEyeShieldDimPercent}%",
                onMinus = { actions.onStepNightEyeShieldDim(-10) },
                onPlus = { actions.onStepNightEyeShieldDim(10) },
                palette = palette,
            )
        }
        SectionDivider(palette)
        SettingsValueRow(
            label = "安全区微调",
            value = if (state.safeAreaConfigured) "已自定义" else "默认",
            showChevron = true,
            onClick = actions.onOpenSafeAreaEditor,
            palette = palette,
        )
    }

    SettingsSection("连接", palette) {
        if (state.pairedPhones.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "已配对 iPhone 设备（点选立即直拨切换）",
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                PairedIphoneQuickSwitchRow(
                    phones = state.pairedPhones,
                    darkMode = state.darkMode,
                    onSelectPhone = actions.onSelectPairedPhone,
                )
            }
            SectionDivider(palette)
        }
        SettingsSwitchRow(
            label = "无线 CarPlay",
            checked = state.wirelessEnabled,
            onCheckedChange = actions.onWirelessChange,
            palette = palette,
        )
        if (state.wirelessEnabled) {
            SectionDivider(palette)
            val isManual = state.hotspotMode == WirelessHotspotMode.MANUAL
            SettingsSegmentedRow(
                label = "无线通道",
                options = listOf("本地直连", "车机热点"),
                selectedIndex = if (isManual) 1 else 0,
                onSelected = { idx ->
                    val targetMode = if (idx == 1) {
                        WirelessHotspotMode.MANUAL
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WirelessHotspotMode.WIFI_P2P
                    } else {
                        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT
                    }
                    actions.onHotspotModeChange(targetMode)
                },
                palette = palette,
                compact = compactSeg,
            )
            if (isManual) {
                SectionDivider(palette)
                SettingsTextFieldRow(
                    label = "车机热点名称",
                    value = state.manualHotspotSsid,
                    placeholder = "填写车机 Wi-Fi 热点名称",
                    onValueChange = actions.onManualHotspotSsidChange,
                    palette = palette,
                )
                SectionDivider(palette)
                SettingsTextFieldRow(
                    label = "车机热点密码",
                    value = state.manualHotspotPassphrase,
                    placeholder = "8 位以上密码（无密码留空）",
                    onValueChange = actions.onManualHotspotPassphraseChange,
                    palette = palette,
                )
            }
        }
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "开机自动启动",
            checked = state.autoStartOnBoot,
            onCheckedChange = actions.onAutoStartChange,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsStatusRow(
            label = "本地证书",
            ready = state.mfiReady,
            statusText = if (state.mfiReady) "已就绪" else "点此自动加载",
            onClick = actions.onAutoBindMfi,
            palette = palette,
        )
    }
}

@Composable
private fun AudioTabContent(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    palette: XingruiPalette,
    compactSeg: Boolean = false,
) {
    val boom = state.cockpit.boomConfig
    val engineBadge = when {
        state.cockpit.boomNeonAccelerated -> "C++17 ARM64 NEON 原生机器码已激活"
        state.cockpit.boomNativeLoaded -> "C++17 原生 .so 已加载"
        else -> "零分配 DSP 滤波核已就绪"
    }
    SettingsSection("星瑞 Boom 3D 原生音效引擎 ($engineBadge)", palette) {
        SettingsSwitchRow(
            label = "开启 Boom 3D 座舱音效增强",
            checked = boom.enabled,
            onCheckedChange = actions.onToggleBoomEnabled,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSegmentedRow(
            label = "8 喇叭声学预设",
            options = BoomPreset.entries.map { it.displayName },
            selectedIndex = BoomPreset.entries.indexOf(boom.preset).coerceAtLeast(0),
            onSelected = { idx -> actions.onSelectBoomPreset(BoomPreset.entries[idx]) },
            palette = palette,
            compact = true,
        )
        SectionDivider(palette)
        SettingsStepValueRow(
            label = "响度无损放大（软削波防破音）",
            valueText = String.format(Locale.US, "%.2fx", boom.gainLinear),
            onMinus = { actions.onStepBoomGain(-0.10f) },
            onPlus = { actions.onStepBoomGain(0.10f) },
            palette = palette,
        )
        SectionDivider(palette)
        SettingsStepValueRow(
            label = "3D 环绕声场宽度",
            valueText = String.format(Locale.US, "%.2fx", boom.stereoWidth),
            onMinus = { actions.onStepBoomWidth(-0.10f) },
            onPlus = { actions.onStepBoomWidth(0.10f) },
            palette = palette,
        )
        SectionDivider(palette)
        SettingsStepValueRow(
            label = "65Hz 动态重低音下潜",
            valueText = String.format(Locale.US, "+%.1f dB", boom.bassBoostDb),
            onMinus = { actions.onStepBoomBass(-1.0f) },
            onPlus = { actions.onStepBoomBass(1.0f) },
            palette = palette,
        )
    }

    SettingsSection("座舱智能音频与舒适车控自动化", palette) {
        SettingsActionRow(
            label = "立即展开苹果液态玻璃全屏车控抽屉",
            trailing = state.climateState.formatCapsuleSummary(),
            enabled = true,
            onClick = actions.onOpenClimateDrawer,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "挂 R 倒车挡移动时自动压低媒体音量",
            checked = state.cockpit.reverseDuckEnabled,
            onCheckedChange = actions.onToggleReverseDuck,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "接打电话时自动降低空调大风噪（挂断恢复）",
            checked = state.cockpit.callFanReduceEnabled,
            onCheckedChange = actions.onToggleCallFanReduce,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "点火自动恢复偏爱驾驶模式（${state.climateState.preferredDriveMode.label}）",
            checked = state.climateState.autoRestoreDriveModeOnIgnition,
            onCheckedChange = actions.onToggleAutoRestoreDriveMode,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "感应飘雨自动关严留缝四窗与天窗",
            checked = state.climateState.autoCloseWindowsOnRain,
            onCheckedChange = actions.onToggleAutoCloseWindowsOnRain,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsSwitchRow(
            label = "老家异味驻车锁（挂 P 档/熄火锁死内循环）",
            checked = state.climateState.hometownOdorLockRecircInPark,
            onCheckedChange = actions.onToggleHometownOdorLock,
            palette = palette,
        )
    }

    SettingsSection("车机音频总线与麦克风", palette) {
        SettingsSwitchRow(
            label = "音频焦点管理",
            checked = state.audioFocusEnabled,
            onCheckedChange = actions.onAudioFocusChange,
            palette = palette,
        )
        if (state.advancedAudioMappingSupported) {
            SectionDivider(palette)
            SettingsSwitchRow(
                label = "车机多通道音频映射",
                checked = state.advancedAudioMapping,
                onCheckedChange = actions.onAdvancedAudioMappingChange,
                palette = palette,
            )
        }
        SectionDivider(palette)
        SettingsStepValueRow(
            label = "麦克风增益",
            valueText = "${state.micGainPercent}%",
            onMinus = { actions.onMicGainStep(-25) },
            onPlus = { actions.onMicGainStep(25) },
            palette = palette,
        )
    }
}

@Composable
private fun SettingsStepValueRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StepChip("−", palette, onMinus)
            Text(
                text = valueText,
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            StepChip("+", palette, onPlus)
        }
    }
}

@Composable
private fun UpdateTabContent(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    palette: XingruiPalette,
    onOpenLogs: () -> Unit,
    onRequestExit: () -> Unit,
) {
    SettingsSection("免 U 盘软件更新（国内加速 SHA-256 ＋ 5GHz 双码秒推 ＋ 3秒自动重开）", palette) {
        SettingsValueRow(
            label = "当前版本",
            value = "v${state.versionName}",
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsActionRow(
            label = if (state.lanPushSession != null) "局域网推送服务运行中（点击查看双二维码）" else "手机 5GHz 局域网免 U 盘秒推升级",
            trailing = state.lanPushStatusText.ifBlank { "免密连 5GHz 码 + 推送码" },
            enabled = true,
            onClick = actions.onStartLanPush,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsActionRow(
            label = if (state.checkingUpdate) "正在检查在线更新（官方+国内镜像）…" else "检查在线更新（国内高速镜像 + 强制 SHA-256）",
            trailing = state.updateStatusText,
            enabled = !state.checkingUpdate,
            onClick = actions.onCheckUpdate,
            palette = palette,
        )
    }

    SettingsSection("60fps 记录仪手机秒看 & 地库四向留证离线寻车", palette) {
        SettingsActionRow(
            label = "扫码秒看 60fps 行车记录仪回放与原片下载",
            trailing = "紧急自动锁存 ${state.cockpit.lockedIncidentCount} 组",
            enabled = true,
            onClick = actions.onStartDvrLanQr,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsActionRow(
            label = "生成地库四向防剐蹭留证 & 离线倒放寻车码",
            trailing = "一键存相册 / 离线 .html",
            enabled = true,
            onClick = actions.onStartParkingGuideQr,
            palette = palette,
        )
    }

    SettingsSection("夜猫子真实油耗日报 & 10,000km 机油保养账本", palette) {
        SettingsValueRow(
            label = "最近单次行程小结",
            value = state.cockpit.latestTripRingSummary,
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "夜猫子跨 0 点日报",
            value = state.cockpit.latestDailyReportSummary,
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = state.cockpit.fuelCalibrationSummary,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(30.0 to "+30L标定", 38.0 to "+38L标定", 45.0 to "+45L标定").forEach { (liters, tag) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.segTrack)
                            .clickable { actions.onCalibrateRefuel(liters) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(tag, color = palette.accentBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        SectionDivider(palette)
        SettingsActionRow(
            label = "机油保养倒数（点此登记已完成本次保养）",
            trailing = state.cockpit.maintenanceSummary,
            enabled = true,
            onClick = actions.onRecordMaintenanceDone,
            palette = palette,
        )
    }

    val sig = state.liveSignals
    SettingsSection("实时车况对账卡（已破案 VHAL 信号 · 纯只读）", palette) {
        SettingsActionRow(
            label = "刷新实车 VHAL 实时读数",
            trailing = sig.statusNote,
            enabled = true,
            onClick = actions.onRefreshLiveSignals,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "驾驶模式候选 (0x2140A595)",
            value = sig.formatDriveMode(),
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "12V 蓄电池电压 (0x21408006)",
            value = sig.formatBatteryVoltage(),
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "机油温度 (0x11600304)",
            value = sig.formatOilTemp(),
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        LiveTireTelemetryRows(sig, palette)
    }

    SettingsSection("v0.2 实车无截断全量硬件探针", palette) {
        SettingsActionRow(
            label = "一键导出 v0.2 全量硬件档案到 U 盘",
            trailing = state.exportStatusText.ifBlank {
                if (state.usbConnected) "U 盘已连接" else "将备份至 Download"
            },
            enabled = true,
            onClick = actions.onExportProbe,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "方向盘物理键码捕手",
            value = state.latestCapturedKeyText,
            showChevron = false,
            onClick = null,
            palette = palette,
        )
        SectionDivider(palette)
        DriveModeCaptureRow(
            statusText = state.driveModeCaptureStatus.ifBlank { "已采 ${state.driveModeSnapshotCount} 组快照" },
            onCapture = actions.onCaptureDriveModeStep,
            onClear = actions.onClearDriveModeCapture,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "查看 512 KB 内存环形日志",
            value = "${state.logLines.size} 条 · ${state.memoryLogKb} KB",
            showChevron = true,
            onClick = onOpenLogs,
            palette = palette,
        )
    }

    SettingsSection("电源与归还原车", palette) {
        SettingsActionRow(
            label = "一键彻底退出并 100% 归还原车机",
            trailing = "0 后台 · 0 耗电",
            enabled = true,
            onClick = onRequestExit,
            palette = palette,
        )
        SectionDivider(palette)
        SettingsValueRow(
            label = "车型预设",
            value = XingruiPreset.MODEL_NAME,
            showChevron = false,
            onClick = null,
            palette = palette,
        )
    }
}

@Composable
private fun LiveTireTelemetryRows(
    sig: LiveVehicleSignalsSnapshot,
    palette: XingruiPalette,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "四轮胎压 (0x17600309) & 胎温 (0x2140A460..463)",
            color = palette.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = sig.formatTireWheel("左前", sig.tirePressureFlKpa, sig.tireTempFlC),
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = sig.formatTireWheel("右前", sig.tirePressureFrKpa, sig.tireTempFrC),
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = sig.formatTireWheel("左后", sig.tirePressureRlKpa, sig.tireTempRlC),
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = sig.formatTireWheel("右后", sig.tirePressureRrKpa, sig.tireTempRrC),
                color = palette.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DriveModeCaptureRow(
    statusText: String,
    onCapture: (String) -> Unit,
    onClear: () -> Unit,
    palette: XingruiPalette,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "驾驶模式 / 座椅后视镜跳变捕获",
                color = palette.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "清空",
                color = palette.textMuted,
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Text(
            text = statusText,
            color = palette.textSecondary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            listOf("基线", "经济", "舒适", "运动", "智能", "座椅/镜").forEach { step ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.segTrack)
                        .clickable { onCapture(step) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = step,
                        color = palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
internal fun QrCodeView(
    matrix: QrCodeMatrix.Matrix,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.background(Color.White)) {
        val quiet = 4
        val total = matrix.size + quiet * 2
        val cell = minOf(size.width, size.height) / total
        val offsetX = (size.width - cell * total) / 2f
        val offsetY = (size.height - cell * total) / 2f
        drawRect(color = Color.White, size = size)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix.get(x, y)) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(offsetX + (x + quiet) * cell, offsetY + (y + quiet) * cell),
                        size = Size(cell + 0.5f, cell + 0.5f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: String,
    palette: XingruiPalette,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            color = palette.textSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(start = 14.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(palette.cardBg),
        ) {
            content()
        }
    }
}

@Composable
private fun SectionDivider(palette: XingruiPalette) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 18.dp),
        thickness = 0.8.dp,
        color = palette.divider,
    )
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = palette.appleGreen,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = palette.segTrack,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun SettingsSegmentedRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    palette: XingruiPalette,
    compact: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(palette.segTrack)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            options.forEachIndexed { index, text ->
                val active = index == selectedIndex
                Box(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (active) palette.segActiveBg else Color.Transparent)
                        .clickable { onSelected(index) }
                        .padding(horizontal = if (compact) 10.dp else 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = text,
                        color = if (active) palette.segActiveText else palette.textSecondary,
                        fontSize = if (compact) 12.sp else 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsValueRow(
    label: String,
    value: String,
    showChevron: Boolean,
    onClick: (() -> Unit)?,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = value,
                color = palette.textSecondary,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showChevron) {
                LvIcon(R.drawable.ic_ms_chevron_right, tint = palette.textMuted, size = 16.dp)
            }
        }
    }
}

@Composable
private fun SettingsStatusRow(
    label: String,
    ready: Boolean,
    statusText: String,
    onClick: () -> Unit,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (ready) palette.appleGreen else palette.accentBlue),
            )
            Text(
                text = statusText,
                color = if (ready) palette.textSecondary else palette.accentBlue,
                fontSize = 14.sp,
                fontWeight = if (ready) FontWeight.Normal else FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SettingsActionRow(
    label: String,
    trailing: String,
    enabled: Boolean,
    onClick: () -> Unit,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = if (enabled) palette.accentBlue else palette.textMuted,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 10.dp),
        )
        if (trailing.isNotBlank()) {
            Text(
                text = trailing,
                color = palette.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SettingsTextFieldRow(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    palette: XingruiPalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(end = 12.dp),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.segTrack)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    color = palette.textMuted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = { next -> onValueChange(next.replace("\n", "").replace("\r", "")) },
                singleLine = true,
                textStyle = TextStyle(
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                cursorBrush = SolidColor(palette.accentBlue),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun StepChip(
    symbol: String,
    palette: XingruiPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(palette.segTrack)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = palette.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}
