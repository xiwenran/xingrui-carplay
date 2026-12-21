package com.shilapi.xcertplay.xingrui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.shilapi.xcertplay.xingrui.climate.DefogPreset
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.update.QrCodeMatrix
import com.shilapi.xcertplay.xingrui.update.WifiQrHelper
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import java.util.Locale

/**
 * Apple iOS 单职责 7 类设置导航枚举。
 */
enum class XingruiSettingsTab(val title: String, @param:DrawableRes val iconRes: Int) {
    AUTOMATION("智能场景", R.drawable.ic_ms_verified_user),
    DISPLAY("显示与亮度", R.drawable.ic_ms_display_settings),
    WIRELESS("无线连接", R.drawable.ic_ms_wifi),
    AUDIO("音效与语音", R.drawable.ic_ms_graphic_eq),
    CAMERA("环视与记录仪", R.drawable.ic_ms_crop_free),
    TRIP("行程与保养", R.drawable.ic_ms_speed),
    UPDATE("软件更新", R.drawable.ic_ms_refresh),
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
    val burstCaptureRunning: Boolean = false,
    val burstCaptureStatus: String = "未抓取（点按钮后 10 秒内切去原车操作即可自动录下跳变与日志）",
    val latestCapturedKeyText: String,
    val memoryLogKb: Int,
    val exportStatusText: String,
    val logLines: List<ScreenLogLine>,
    val cockpit: CockpitUiSnapshot = CockpitUiSnapshot(),
    val climateState: ClimateCockpitState = ClimateCockpitState(),
    val pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    val isStreamingNow: Boolean = false,
    val initialTab: XingruiSettingsTab = XingruiSettingsTab.AUTOMATION,
)

data class XingruiSettingsActions(
    val onCloseAndApply: () -> Unit,
    val onDiscard: () -> Unit,
    val onNavigatePrimaryPage: (XingruiPrimaryPage) -> Unit = { onCloseAndApply() },
    val onReturnCarHome: () -> Unit = {},
    val onLaunch360: () -> Unit = {},
    val onToggleAppearanceQuick: () -> Unit = {},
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
    val onStartBurstCapture360: () -> Unit = {},
    val onStartBurstCaptureDriveMode: () -> Unit = {},
    val onExportProbe: () -> Unit,
    val onOneClickRestoreExit: (pauseAutoStart: Boolean) -> Unit,
    val onOpenAdvancedUpstreamSettings: () -> Unit,
    val onOpenClimateDrawer: () -> Unit = {},
    val onToggleAutoBrightness: (Boolean) -> Unit = {},
    val onSetScreenBrightnessPercent: (Int) -> Unit = {},
    val onCyclePreferredDriveMode: () -> Unit = {},
    val onToggleAutoSeatComfort: (Boolean) -> Unit = {},
    val onToggleAutoRecircStrategy: (Boolean) -> Unit = {},
    val onToggleNightEyeShield: (Boolean) -> Unit = {},
    val onStepNightEyeShieldDim: (Int) -> Unit = {},
    val onToggleBoomEnabled: (Boolean) -> Unit = {},
    val onSelectBoomPreset: (BoomPreset) -> Unit = {},
    val onStepBoomGain: (Float) -> Unit = {},
    val onStepBoomWidth: (Float) -> Unit = {},
    val onStepBoomBass: (Float) -> Unit = {},
    val onSetBoomGain: (Float) -> Unit = {},
    val onSetBoomWidth: (Float) -> Unit = {},
    val onSetBoomBass: (Float) -> Unit = {},
    val onToggleWarmGlassDefog: () -> Unit = {},
    val onToggleChildWindowLock: (Boolean) -> Unit = {},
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

/**
 * L3 星瑞车辆设置页（简洁两栏架构，彻底取消多层级左侧主导航轨）：
 * - 左侧唯一目录侧栏（286dp）：顶部「‹ 返回 CarPlay」+ 日夜切换 + 快捷车控温度胶囊，中部 7 类单职责设置目录，底部物理隔离「原车桌面」与「退出 CarPlay」；
 * - 右侧全宽液态玻璃内容面板，呼吸空间更充裕，统一大字号与标准 iOS 开关。
 */
@Composable
fun XingruiSettingsScreen(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
) {
    ProvideXingruiDensity {
        val tokens = remember(state.darkMode) { XingruiDesignTokens.forMode(state.darkMode) }
        var selectedTab by remember { mutableStateOf(state.initialTab) }
        LaunchedEffect(state.initialTab) {
            selectedTab = state.initialTab
        }
        var showExitConfirmDialog by remember { mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize()) {
            XingruiLiquidAmbientBackdrop(tokens = tokens)

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(XingruiDesignTokens.EdgePadDp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 唯一左侧目录侧栏：返回 + 快捷车控/日夜 + 7 分类 + 底部退出隔离区
                LiquidGlassShell(
                    tokens = tokens,
                    modifier = Modifier
                        .width(288.dp)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 顶部返回按钮 + 日夜与快捷车控
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LiquidBentoTile(
                                active = true,
                                onClick = actions.onCloseAndApply,
                                tokens = tokens,
                                cornerRadius = 16.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) { fg, _ ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "‹",
                                        color = fg,
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = if (state.isStreamingNow) "返回 CarPlay" else "返回主页",
                                        color = fg,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LiquidBentoTile(
                                    active = false,
                                    onClick = actions.onOpenClimateDrawer,
                                    tokens = tokens,
                                    cornerRadius = 14.dp,
                                    modifier = Modifier
                                        .weight(1.25f)
                                        .fillMaxHeight(),
                                ) { fg, _ ->
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                    ) {
                                        XingruiGeelyShieldLogo(size = 17.dp, tint = tokens.accentBlue)
                                        Text(
                                            text = String.format(Locale.US, "车控 %.1f°", state.climateState.driverTempC),
                                            color = fg,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            style = XingruiDesignTokens.TabularTextStyle,
                                            maxLines = 1,
                                        )
                                    }
                                }

                                LiquidBentoTile(
                                    active = false,
                                    onClick = actions.onToggleAppearanceQuick,
                                    tokens = tokens,
                                    cornerRadius = 14.dp,
                                    modifier = Modifier
                                        .weight(0.75f)
                                        .fillMaxHeight(),
                                ) { fg, _ ->
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                    ) {
                                        LvIcon(
                                            icon = if (state.darkMode) R.drawable.ic_xr_sun else R.drawable.ic_xr_moon,
                                            tint = fg,
                                            size = 16.dp,
                                        )
                                        Text(
                                            text = if (state.darkMode) "深色" else "浅色",
                                            color = fg,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            XingruiSettingsTab.entries.forEach { tab ->
                                val active = selectedTab == tab
                                val rowShape = RoundedCornerShape(16.dp)
                                val rowBg = when {
                                    !active -> Color.Transparent
                                    tokens.darkMode -> tokens.activePillBg
                                    else -> tokens.accentBlueSoft
                                }
                                val rowFg = when {
                                    !active -> tokens.inkPrimary
                                    tokens.darkMode -> tokens.activePillText
                                    else -> tokens.accentBlue
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                        .clip(rowShape)
                                        .background(rowBg)
                                        .clickable { selectedTab = tab }
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    LvIcon(
                                        icon = tab.iconRes,
                                        tint = if (active) tokens.accentBlue else tokens.accentBlue.copy(alpha = 0.78f),
                                        size = 21.dp,
                                    )
                                    Text(
                                        text = tab.title,
                                        color = rowFg,
                                        fontSize = 19.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }

                        // 左下角物理隔离：原车桌面 vs 珊瑚红退出 CarPlay
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LiquidBentoTile(
                                active = false,
                                onClick = actions.onReturnCarHome,
                                tokens = tokens,
                                cornerRadius = 16.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) { fg, sub ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_ms_directions_car, tint = fg, size = 19.dp)
                                        Text("原车桌面", color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    LvIcon(icon = R.drawable.ic_xr_chevron_right, tint = sub, size = 17.dp)
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(tokens.dangerSoftBg)
                                    .clickable { showExitConfirmDialog = true }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        LvIcon(icon = R.drawable.ic_ms_power_settings_new, tint = tokens.dangerRed, size = 19.dp)
                                        Text(
                                            text = "退出 CarPlay",
                                            color = tokens.dangerRed,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                    LvIcon(icon = R.drawable.ic_xr_chevron_right, tint = tokens.dangerRed, size = 17.dp)
                                }
                            }
                        }
                    }
                }

                // 右侧内容大面板
                LiquidGlassShell(
                    tokens = tokens,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 30.dp, vertical = 26.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        when (selectedTab) {
                            XingruiSettingsTab.AUTOMATION -> SettingsAutomationPane(
                                state = state,
                                actions = actions,
                                onJumpToDisplay = { selectedTab = XingruiSettingsTab.DISPLAY },
                                onJumpToAudio = { selectedTab = XingruiSettingsTab.AUDIO },
                                tokens = tokens,
                            )
                            XingruiSettingsTab.DISPLAY -> SettingsDisplayPane(state, actions, tokens)
                            XingruiSettingsTab.WIRELESS -> SettingsWirelessPane(state, actions, tokens)
                            XingruiSettingsTab.AUDIO -> SettingsAudioPane(state, actions, tokens)
                            XingruiSettingsTab.CAMERA -> SettingsCameraDvrPane(state, actions, tokens)
                            XingruiSettingsTab.TRIP -> SettingsTripMaintenancePane(state, actions, tokens)
                            XingruiSettingsTab.UPDATE -> SettingsSoftwareUpdatePane(state, actions, tokens)
                        }
                    }
                }
            }
        }

        // 1) 一键退出确认弹窗
        if (showExitConfirmDialog) {
            var pauseAutoStart by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { showExitConfirmDialog = false },
                title = { Text("退出并返回原车系统？", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("将在 0.5 秒内释放无线热点、声音通道与车身信号监听，彻底关闭后台进程。")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { pauseAutoStart = !pauseAutoStart },
                        ) {
                            Checkbox(checked = pauseAutoStart, onCheckedChange = { pauseAutoStart = it })
                            Text("下次启动车辆时不自动打开")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showExitConfirmDialog = false
                            actions.onOneClickRestoreExit(pauseAutoStart)
                        },
                    ) {
                        Text("确认退出", color = tokens.dangerRed, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showExitConfirmDialog = false }) {
                        Text("取消")
                    }
                },
            )
        }

        // 2) 在线 GitHub Release SHA-256 升级确认弹窗
        val pendingRel = state.pendingRelease
        if (pendingRel != null) {
            AlertDialog(
                onDismissRequest = actions.onDismissPendingUpdate,
                title = { Text("发现官方新版本 ${pendingRel.tagName}", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("安装包：${pendingRel.apkName}")
                        Text(
                            text = "SHA-256：${pendingRel.expectedSha256}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                        )
                        if (state.downloadingProgress != null) {
                            Text("正在下载并校验 SHA-256：${state.downloadingProgress}%", fontWeight = FontWeight.Bold)
                        } else {
                            Text(pendingRel.notes.take(260))
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = state.downloadingProgress == null,
                        onClick = actions.onInstallPendingUpdate,
                    ) {
                        Text("下载并校验安装", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = state.downloadingProgress == null,
                        onClick = actions.onDismissPendingUpdate,
                    ) {
                        Text("稍后")
                    }
                },
            )
        }

        // 3) 5GHz 局域网秒推 APK 车机屏幕人工核验 SHA-256 弹窗（安全标尺 ①④ 硬闸门）
        val pendingLan = state.pendingLanApk
        if (pendingLan != null) {
            AlertDialog(
                onDismissRequest = actions.onRejectLanApkInstall,
                title = { Text("核对局域网推送安装包", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("包名：${pendingLan.packageName}")
                        Text("版本：v${pendingLan.versionName} (${pendingLan.versionCode})")
                        Text(
                            text = "SHA-256：\n${pendingLan.sha256}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                        )
                        Text("请核对版本与摘要无误后点击「确认安装」。")
                    }
                },
                confirmButton = {
                    TextButton(onClick = actions.onConfirmLanApkInstall) {
                        Text("确认安装", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = actions.onRejectLanApkInstall) {
                        Text("拒绝并删除", color = tokens.dangerRed)
                    }
                },
            )
        }
    }
}

// =========================================================================================
// 1. 智能场景子页
// =========================================================================================

@Composable
private fun SettingsAutomationPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    onJumpToDisplay: () -> Unit,
    onJumpToAudio: () -> Unit,
    tokens: XingruiTokens,
) {
    val cs = state.climateState
    val boom = state.cockpit.boomConfig
    val audioSubtitle = if (!boom.enabled || boom.preset == BoomPreset.FLAT_BYPASS) {
        "原车原声（星瑞自带）"
    } else {
        "软件增强 · ${boom.preset.displayName}"
    }

    // 顶部两张突出快捷配置大卡（均为 100% 实车可用高频项）
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ProminentSettingHeroCard(
            iconRes = R.drawable.ic_xr_sun,
            title = "亮度与外观",
            subtitle = "${if (cs.autoBrightnessEnabled) "随光线自动" else "手动"} · ${cs.screenBrightnessPercent}%",
            onClick = onJumpToDisplay,
            tokens = tokens,
            modifier = Modifier.weight(1f),
        )
        ProminentSettingHeroCard(
            iconRes = R.drawable.ic_ms_graphic_eq,
            title = "音响效果",
            subtitle = audioSubtitle,
            onClick = onJumpToAudio,
            tokens = tokens,
            modifier = Modifier.weight(1f),
        )
    }

    // 7 条标准 iOS 单行大字号场景列表（实车真实传感器阈值 + 翠绿白圆球开关）
    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "自动座椅冷暖",
            tagText = ">30° / <8°",
            checked = cs.autoSeatComfortOnStart,
            onCheckedChange = actions.onToggleAutoSeatComfort,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "拥堵自动内循环",
            tagText = "< 20 km/h",
            checked = cs.autoRecircStrategyEnabled,
            onCheckedChange = actions.onToggleAutoRecircStrategy,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "下雨自动关窗",
            tagText = "四窗+天窗",
            checked = cs.autoCloseWindowsOnRain,
            onCheckedChange = actions.onToggleAutoCloseWindowsOnRain,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "倒车自动降音",
            tagText = "8 级",
            checked = state.cockpit.reverseDuckEnabled,
            onCheckedChange = actions.onToggleReverseDuck,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "通话自动降风",
            tagText = "2 档",
            checked = state.cockpit.callFanReduceEnabled,
            onCheckedChange = actions.onToggleCallFanReduce,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "驻车保持内循环",
            tagText = "防异味",
            checked = cs.hometownOdorLockRecircInPark,
            onCheckedChange = actions.onToggleHometownOdorLock,
            tokens = tokens,
        )
    }

    // 原座舱主页收纳的低频车控入口（暖风吹窗 / 后排儿童窗锁）
    PaneSectionTitle("座舱低频控制", tokens)
    SettingsGroupCard(tokens = tokens) {
        val warmDefogOn = cs.activeDefogPreset == DefogPreset.WARM_GLASS_DEFOG
        IosSettingToggleRow(
            title = "暖风吹窗（冬季护玻璃除雾）",
            tagText = if (warmDefogOn) "开启中" else "关",
            checked = warmDefogOn,
            onCheckedChange = { actions.onToggleWarmGlassDefog() },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "后排儿童窗锁",
            tagText = if (cs.rearChildWindowLocked) "已锁定" else "未锁",
            checked = cs.rearChildWindowLocked,
            onCheckedChange = actions.onToggleChildWindowLock,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 2. 显示与亮度子页
// =========================================================================================

@Composable
private fun SettingsDisplayPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    val cs = state.climateState
    PaneSectionTitle("屏幕亮度与外观模式", tokens)

    SettingsGroupCard(tokens = tokens) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidHorizontalBrightnessBar(
                    percent = cs.screenBrightnessPercent,
                    onPercentChange = actions.onSetScreenBrightnessPercent,
                    tokens = tokens,
                    modifier = Modifier.weight(1f),
                )
                LiquidBentoTile(
                    active = cs.autoBrightnessEnabled,
                    onClick = { actions.onToggleAutoBrightness(!cs.autoBrightnessEnabled) },
                    tokens = tokens,
                    cornerRadius = 16.dp,
                    modifier = Modifier
                        .height(52.dp)
                        .width(136.dp),
                ) { fg, _ ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("自动亮度", color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            val modes = listOf(
                XingruiPreset.AppearanceMode.SYSTEM to "自动切换",
                XingruiPreset.AppearanceMode.DARK to "深色外观",
                XingruiPreset.AppearanceMode.LIGHT to "浅色外观",
            )
            val curIdx = modes.indexOfFirst { it.first == state.appearanceMode }.coerceAtLeast(0)
            XingruiSegmentedBar(
                options = modes.map { it.second },
                selectedIndex = curIdx,
                onSelected = { idx -> actions.onAppearanceChange(modes[idx].first) },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsHairline(tokens)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("投屏画面清晰度", color = tokens.inkSecondary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            val clarities = XingruiPreset.ClarityPreset.entries
            val cIdx = clarities.indexOf(state.clarity).coerceAtLeast(0)
            XingruiSegmentedBar(
                options = clarities.map { it.label },
                selectedIndex = cIdx,
                onSelected = { idx -> actions.onClarityChange(clarities[idx]) },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "保留原车底部空调栏",
            tagText = if (state.keepBottomBar) "1920×968" else "1920×1080 全屏",
            checked = state.keepBottomBar,
            onCheckedChange = actions.onKeepBottomBarChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "导航同屏分屏小卡片",
            tagText = if (state.quickCapsuleEnabled) "默认展示" else "全屏地图",
            checked = state.quickCapsuleEnabled,
            onCheckedChange = actions.onQuickCapsuleChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "60fps 高帧率投屏",
            tagText = if (state.highRefreshRate) "60 fps" else "30 fps",
            checked = state.highRefreshRate,
            onCheckedChange = actions.onHighRefreshChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "深夜极暗柔光增强",
            tagText = "压暗 ${cs.nightEyeShieldDimPercent}%",
            checked = cs.nightEyeShieldEnabled,
            onCheckedChange = actions.onToggleNightEyeShield,
            tokens = tokens,
        )
        if (cs.nightEyeShieldEnabled) {
            SettingsHairline(tokens)
            IosSettingStepperRow(
                title = "夜间压暗幅度",
                valueText = "${cs.nightEyeShieldDimPercent}%",
                onMinus = { actions.onStepNightEyeShieldDim(-5) },
                onPlus = { actions.onStepNightEyeShieldDim(5) },
                tokens = tokens,
            )
        }
    }
}

// =========================================================================================
// 3. 无线连接子页
// =========================================================================================

@Composable
private fun SettingsWirelessPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    PaneSectionTitle("已配对 iPhone 与 5GHz 无线通道", tokens)

    if (state.pairedPhones.isNotEmpty()) {
        SettingsGroupCard(tokens = tokens) {
            state.pairedPhones.forEachIndexed { idx, phone ->
                if (idx > 0) SettingsHairline(tokens)
                val active = phone.isActiveCarPlay || phone.isPreferred
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp)
                        .clickable { actions.onSelectPairedPhone(phone) }
                        .padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (active) tokens.iosSwitchGreen else tokens.inkMuted),
                        )
                        Text(
                            text = phone.displayName,
                            color = tokens.inkPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    LiquidBentoTile(
                        active = active,
                        onClick = { actions.onSelectPairedPhone(phone) },
                        tokens = tokens,
                        cornerRadius = 14.dp,
                        modifier = Modifier.height(42.dp),
                    ) { fg, _ ->
                        Box(
                            modifier = Modifier.padding(horizontal = 18.dp).fillMaxHeight(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (active) "已连接" else "切换",
                                color = fg,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }

    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "无线 CarPlay 自动直连",
            tagText = state.cockpit.active5GhzWifiSsid ?: "5GHz 极速通道",
            checked = state.wirelessEnabled,
            onCheckedChange = actions.onWirelessChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "上车通电自动启动",
            tagText = if (state.autoStartOnBoot) "已开启" else "手动打开",
            checked = state.autoStartOnBoot,
            onCheckedChange = actions.onAutoStartChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "互联授权证书状态",
            statusText = if (state.mfiReady) "已就绪" else "点击导入本地证书",
            actionLabel = "重新加载",
            onClick = actions.onAutoBindMfi,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "保存并应用连接变更",
            statusText = if (state.isStreamingNow) "当前投屏在线" else "点击立即重连",
            actionLabel = "应用重连",
            onClick = actions.onCloseAndApply,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 4. 音响效果与语音子页（全听感大白话 + 0 延迟跟手滑条，明确区分「原车原声」与软件增强调音）
// =========================================================================================

@Composable
private fun SettingsAudioPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    val boom = state.cockpit.boomConfig
    val isOriginalCarSound = !boom.enabled || boom.preset == BoomPreset.FLAT_BYPASS
    PaneSectionTitle("音响效果与语音", tokens)

    SettingsGroupCard(tokens = tokens) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "听感模式",
                color = tokens.inkPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )

            // 明确把「原车原声（星瑞自带效果）」排在第一位，后面 3 档为软件增强调音
            val orderedPresets = listOf(
                BoomPreset.FLAT_BYPASS,
                BoomPreset.XINGRUI_BOOM,
                BoomPreset.VOCAL_PODCAST,
                BoomPreset.DEEP_BASS,
            )
            val selectedPreset = if (isOriginalCarSound) BoomPreset.FLAT_BYPASS else boom.preset
            val pIdx = orderedPresets.indexOf(selectedPreset).coerceAtLeast(0)
            XingruiSegmentedBar(
                options = orderedPresets.map { it.displayName },
                selectedIndex = pIdx,
                onSelected = { idx ->
                    val chosen = orderedPresets[idx]
                    if (chosen == BoomPreset.FLAT_BYPASS) {
                        actions.onSelectBoomPreset(BoomPreset.FLAT_BYPASS)
                        if (boom.enabled) actions.onToggleBoomEnabled(false)
                    } else {
                        if (!boom.enabled) actions.onToggleBoomEnabled(true)
                        actions.onSelectBoomPreset(chosen)
                    }
                },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )

            val presetHint = when (selectedPreset) {
                BoomPreset.FLAT_BYPASS -> "不叠加软件调音，完整保留星瑞原车自带音响效果"
                BoomPreset.XINGRUI_BOOM -> "软件增强：在原车 8 喇叭基础上拓宽环绕声场与层次感"
                BoomPreset.VOCAL_PODCAST -> "软件增强：突出人声与对白，听书、播客和导航更清晰"
                BoomPreset.DEEP_BASS -> "软件增强：加强低频下潜与鼓点冲击力，适合流行与电子乐"
            }
            Text(
                text = presetHint,
                color = tokens.accentBlue,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        SettingsHairline(tokens)

        // 3 条直接拖动的跟手滑条（音量增强 / 立体环绕感 / 重低音增强）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val gainMin = 1.0f
            val gainMax = 2.5f
            val gainFrac = ((boom.gainLinear - gainMin) / (gainMax - gainMin)).coerceIn(0f, 1f)
            val gainPct = (gainFrac * 100f).toInt()
            LiquidHorizontalSlider(
                title = "音量增强",
                valueText = if (isOriginalCarSound || gainPct <= 2) "标准" else "+$gainPct%",
                previewValueText = { r ->
                    val pct = (r * 100f).toInt()
                    if (pct <= 2) "标准" else "+$pct%"
                },
                fraction = if (isOriginalCarSound) 0f else gainFrac,
                enabled = !isOriginalCarSound,
                onFractionChange = { r ->
                    actions.onSetBoomGain(gainMin + r * (gainMax - gainMin))
                },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )

            val widthMin = 0.5f
            val widthMax = 1.8f
            val widthFrac = ((boom.stereoWidth - widthMin) / (widthMax - widthMin)).coerceIn(0f, 1f)
            fun widthDesc(r: Float): String = when {
                r < 0.35f -> "集中"
                r < 0.72f -> "立体环绕"
                else -> "宽广声场"
            }
            LiquidHorizontalSlider(
                title = "环绕立体感",
                valueText = if (isOriginalCarSound) "原车默认" else widthDesc(widthFrac),
                previewValueText = { r -> widthDesc(r) },
                fraction = if (isOriginalCarSound) 0f else widthFrac,
                enabled = !isOriginalCarSound,
                onFractionChange = { r ->
                    actions.onSetBoomWidth(widthMin + r * (widthMax - widthMin))
                },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )

            val bassMin = 0f
            val bassMax = 9f
            val bassFrac = ((boom.bassBoostDb - bassMin) / (bassMax - bassMin)).coerceIn(0f, 1f)
            fun bassDesc(r: Float): String = when {
                r <= 0.04f -> "关闭"
                r < 0.42f -> "柔和"
                r < 0.75f -> "饱满"
                else -> "震撼"
            }
            LiquidHorizontalSlider(
                title = "重低音增强",
                valueText = if (isOriginalCarSound) "关闭" else bassDesc(bassFrac),
                previewValueText = { r -> bassDesc(r) },
                fraction = if (isOriginalCarSound) 0f else bassFrac,
                enabled = !isOriginalCarSound,
                onFractionChange = { r ->
                    actions.onSetBoomBass(bassMin + r * (bassMax - bassMin))
                },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "通话麦克风音量",
            valueText = "${state.micGainPercent}%",
            onMinus = { actions.onMicGainStep(-10) },
            onPlus = { actions.onMicGainStep(10) },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "自动接管车机媒体音源",
            tagText = "含防漏锁语音提醒",
            checked = state.audioFocusEnabled,
            onCheckedChange = actions.onAudioFocusChange,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 5. 环视与记录仪子页
// =========================================================================================

@Composable
private fun SettingsCameraDvrPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    PaneSectionTitle("环视说明、行车记录仪与离线寻车", tokens)

    SettingsGroupCard(tokens = tokens) {
        IosInfoSummaryRow(
            title = "原车 360 全景环视说明",
            summary = "25 款星瑞 360 由底层 mtkfastavm 硬件服务直驱（挂 R 档、打低速转向灯或点原车底栏 360 自动弹起，不冲突）。",
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "10 秒抓取原厂 360 触发信号（免连电脑）",
            statusText = state.burstCaptureStatus,
            actionLabel = if (state.burstCaptureRunning) "抓取中…" else "开始 10 秒抓 360",
            onClick = actions.onStartBurstCapture360,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "60fps 行车记录仪手机秒看",
            statusText = "${state.cockpit.dvrRootSummary} · 紧急锁存 ${state.cockpit.lockedIncidentCount} 段",
            actionLabel = if (state.cockpit.dvrGalleryUrl == null) "生成扫码" else "关闭通道",
            onClick = {
                if (state.cockpit.dvrGalleryUrl == null) actions.onStartDvrLanQr()
                else actions.onStopDvrLanQr()
            },
            tokens = tokens,
        )
        val dvrUrl = state.cockpit.dvrGalleryUrl
        if (dvrUrl != null) {
            QrDisplayStrip(
                title = "iPhone 相机扫码 60fps 零流量拖拽回放",
                url = dvrUrl,
                wifiSsid = state.cockpit.active5GhzWifiSsid,
                wifiPass = state.cockpit.active5GhzWifiPassphrase,
                tokens = tokens,
            )
        }
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "地库离线步进寻车卡",
            statusText = state.cockpit.parkingGuideStatus,
            actionLabel = if (state.cockpit.parkingGuideUrl == null) "生成寻车码" else "关闭寻车码",
            onClick = {
                if (state.cockpit.parkingGuideUrl == null) actions.onStartParkingGuideQr()
                else actions.onStopParkingGuideQr()
            },
            tokens = tokens,
        )
        val parkUrl = state.cockpit.parkingGuideUrl
        if (parkUrl != null) {
            QrDisplayStrip(
                title = "扫码保存离线寻车单文件至手机",
                url = parkUrl,
                wifiSsid = state.cockpit.active5GhzWifiSsid,
                wifiPass = state.cockpit.active5GhzWifiPassphrase,
                tokens = tokens,
            )
        }
    }
}

// =========================================================================================
// 6. 行程与保养子页
// =========================================================================================

@Composable
private fun SettingsTripMaintenancePane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    PaneSectionTitle("行程油耗日报、50L 跳枪标定与保养账本", tokens)

    SettingsGroupCard(tokens = tokens) {
        IosInfoSummaryRow("夜猫子跨零点日报", state.cockpit.latestDailyReportSummary, tokens)
        SettingsHairline(tokens)
        IosInfoSummaryRow("最近单次行程", state.cockpit.latestTripRingSummary, tokens)
        SettingsHairline(tokens)
        IosInfoSummaryRow("真实油耗自校准", state.cockpit.fuelCalibrationSummary, tokens)
        SettingsHairline(tokens)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("50L 油箱加油跳枪标定", color = tokens.inkPrimary, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(30.0 to "+30L", 40.0 to "+40L", 45.0 to "满箱 45L").forEach { (liters, label) ->
                    SmallPillButton(label = label, onClick = { actions.onCalibrateRefuel(liters) }, tokens = tokens)
                }
            }
        }

        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "机油保养倒数（10,000km / 12个月）",
            statusText = state.cockpit.maintenanceSummary,
            actionLabel = "登记已保养",
            onClick = actions.onRecordMaintenanceDone,
            tokens = tokens,
        )
    }

    PaneSectionTitle("实车 VHAL 实时车况对账", tokens)
    SettingsGroupCard(tokens = tokens) {
        val sig = state.liveSignals
        IosSettingActionRow(
            title = "车身总线连接状态",
            statusText = "${sig.statusNote} · 电瓶 ${sig.formatBatteryVoltage()} · 机油 ${sig.formatOilTemp()} · 外温 ${sig.formatOutsideTempUi()}",
            actionLabel = "刷新读数",
            onClick = actions.onRefreshLiveSignals,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosInfoSummaryRow(
            "四轮胎压与胎温",
            "${sig.formatTireWheelUi("左前", sig.tirePressureFlKpa, sig.tireTempFlC)}  |  ${sig.formatTireWheelUi("右前", sig.tirePressureFrKpa, sig.tireTempFrC)}",
            tokens,
        )
    }
}

// =========================================================================================
// 7. 软件更新子页
// =========================================================================================

@Composable
private fun SettingsSoftwareUpdatePane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    PaneSectionTitle("版本 v${state.versionName} · 官方更新与实车标定工具", tokens)

    SettingsGroupCard(tokens = tokens) {
        IosSettingActionRow(
            title = "官方 GitHub 在线更新（HTTPS:443 + SHA-256）",
            statusText = state.updateStatusText,
            actionLabel = if (state.checkingUpdate) "检查中…" else "检查更新",
            onClick = actions.onCheckUpdate,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "手机 5GHz 局域网扫码秒推升级",
            statusText = state.lanPushStatusText,
            actionLabel = if (state.lanPushSession == null) "开启秒推" else "关闭通道",
            onClick = {
                if (state.lanPushSession == null) actions.onStartLanPush()
                else actions.onStopLanPush()
            },
            tokens = tokens,
        )
        val lanInfo = state.lanPushSession
        if (lanInfo != null) {
            QrDisplayStrip(
                title = "手机扫码上传 APK（上传后须在车机屏幕核对 SHA-256 点确认）",
                url = lanInfo.url,
                wifiSsid = lanInfo.temporaryHotspotSsid ?: state.cockpit.active5GhzWifiSsid,
                wifiPass = lanInfo.temporaryHotspotPassphrase ?: state.cockpit.active5GhzWifiPassphrase,
                tokens = tokens,
            )
        }
    }

    PaneSectionTitle("10 秒实车信号抓手（360 / 驾驶模式）与硬件诊断", tokens)
    SettingsGroupCard(tokens = tokens) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "10 秒四通道实时抓手：${state.burstCaptureStatus}",
                color = tokens.inkPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SmallPillButton(
                    label = if (state.burstCaptureRunning) "抓取中…" else "10 秒抓 360 触发",
                    onClick = actions.onStartBurstCapture360,
                    tokens = tokens,
                )
                SmallPillButton(
                    label = if (state.burstCaptureRunning) "抓取中…" else "10 秒抓驾驶模式 4 档",
                    onClick = actions.onStartBurstCaptureDriveMode,
                    tokens = tokens,
                )
            }
        }
        SettingsHairline(tokens)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "着车态分步驾驶模式采样（已采 ${state.driveModeSnapshotCount} 档）：${state.driveModeCaptureStatus}",
                color = tokens.inkPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf("经济", "舒适", "运动", "智能").forEach { modeName ->
                    SmallPillButton(
                        label = "采样$modeName",
                        onClick = { actions.onCaptureDriveModeStep(modeName) },
                        tokens = tokens,
                    )
                }
                SmallPillButton(label = "清空", onClick = actions.onClearDriveModeCapture, tokens = tokens)
            }
        }
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "导出全量硬件探针与环形诊断日志（${state.memoryLogKb} KB）",
            statusText = state.exportStatusText,
            actionLabel = "导出报告",
            onClick = actions.onExportProbe,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "投屏安全区与底层协议高级调试",
            statusText = "按键捕获：${state.latestCapturedKeyText}",
            actionLabel = "高级参数",
            onClick = actions.onOpenAdvancedUpstreamSettings,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 公共设置行组件与二维码渲染组件
// =========================================================================================

@Composable
private fun PaneSectionTitle(text: String, tokens: XingruiTokens) {
    Text(
        text = text,
        color = tokens.inkPrimary,
        fontSize = 23.sp,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun ProminentSettingHeroCard(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    LiquidBentoTile(
        active = false,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 20.dp,
        modifier = modifier.height(86.dp),
    ) { fg, sub ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                LvIcon(icon = iconRes, tint = tokens.accentBlue, size = 26.dp)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, color = fg, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(subtitle, color = sub, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
            LvIcon(icon = R.drawable.ic_xr_chevron_right, tint = sub, size = 18.dp)
        }
    }
}

@Composable
private fun SettingsGroupCard(
    tokens: XingruiTokens,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(tokens.subtleFill.copy(alpha = if (tokens.darkMode) 0.56f else 0.52f))
            .padding(vertical = 2.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsHairline(tokens: XingruiTokens) {
    // 复刻 iOS Settings 极淡 0.5dp 缩进分隔细线，让多行设置清晰有序
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp)
            .height(0.75.dp)
            .background(tokens.hairline),
    )
}

@Composable
private fun IosSettingToggleRow(
    title: String,
    tagText: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tokens: XingruiTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (tokens.darkMode) Color(0x52121A32) else Color.White.copy(alpha = 0.78f))
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = tagText,
                    color = tokens.inkSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }

            XingruiIosSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                tokens = tokens,
            )
        }
    }
}

@Composable
private fun IosSettingStepperRow(
    title: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    tokens: XingruiTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        XingruiStepperPill(
            valueText = valueText,
            onMinus = onMinus,
            onPlus = onPlus,
            tokens = tokens,
        )
    }
}

@Composable
private fun IosSettingActionRow(
    title: String,
    statusText: String,
    actionLabel: String,
    onClick: () -> Unit,
    tokens: XingruiTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f).padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                color = tokens.inkPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText,
                color = tokens.inkSecondary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SmallPillButton(label = actionLabel, onClick = onClick, tokens = tokens)
    }
}

@Composable
private fun IosInfoSummaryRow(
    title: String,
    summary: String,
    tokens: XingruiTokens,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, color = tokens.inkSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Text(summary, color = tokens.inkPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SmallPillButton(
    label: String,
    onClick: () -> Unit,
    tokens: XingruiTokens,
) {
    LiquidBentoTile(
        active = true,
        onClick = onClick,
        tokens = tokens,
        cornerRadius = 16.dp,
        modifier = Modifier.height(46.dp),
    ) { fg, _ ->
        Box(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = fg, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun QrDisplayStrip(
    title: String,
    url: String,
    wifiSsid: String?,
    wifiPass: String?,
    tokens: XingruiTokens,
) {
    val pair = remember(url, wifiSsid, wifiPass) {
        if (!wifiSsid.isNullOrBlank()) {
            runCatching { WifiQrHelper.buildDualQrPair(wifiSsid, wifiPass.orEmpty(), url) }.getOrNull()
        } else {
            null
        }
    }
    val singleMatrix = remember(url) { runCatching { QrCodeMatrix.encode(url) }.getOrNull() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 14.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(tokens.cardBg)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (pair != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                QrCodeView(matrix = pair.wifiMatrix, modifier = Modifier.size(144.dp))
                Text("① 扫码连 5GHz", color = tokens.inkSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                QrCodeView(matrix = pair.pushMatrix, modifier = Modifier.size(144.dp))
                Text("② 扫码打开页面", color = tokens.inkSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        } else if (singleMatrix != null) {
            QrCodeView(matrix = singleMatrix, modifier = Modifier.size(148.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = tokens.inkPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (!wifiSsid.isNullOrBlank()) {
                Text("车机 5GHz 热点：$wifiSsid", color = tokens.inkSecondary, fontSize = 18.sp)
            }
            Text("单次安全随机令牌已启用，退出或熄火 100ms 内自动销毁。", color = tokens.inkSecondary, fontSize = 17.sp)
        }
    }
}

@Composable
internal fun QrCodeView(
    matrix: QrCodeMatrix.Matrix,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(8.dp),
    ) {
        val modules = matrix.size.coerceAtLeast(1)
        val cell = size.minDimension / modules.toFloat()
        for (y in 0 until modules) {
            for (x in 0 until modules) {
                if (matrix.get(x, y)) {
                    drawRect(
                        color = Color(0xFF111318),
                        topLeft = Offset(x * cell, y * cell),
                        size = Size(cell + 0.4f, cell + 0.4f),
                    )
                }
            }
        }
    }
}
