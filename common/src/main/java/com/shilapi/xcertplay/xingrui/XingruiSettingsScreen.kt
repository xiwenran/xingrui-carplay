package com.shilapi.xcertplay.xingrui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.ScreenLogLine
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.PairedIphoneRegistry
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.ui.components.LvIcon
import com.shilapi.xcertplay.xingrui.audio.BoomDspConfig
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import com.shilapi.xcertplay.xingrui.dvr.XingruiDvrVideoCenterPane
import com.shilapi.xcertplay.xingrui.probe.LiveVehicleSignalsSnapshot
import com.shilapi.xcertplay.xingrui.update.LanApkInstaller
import com.shilapi.xcertplay.xingrui.update.LanApkPushServer
import com.shilapi.xcertplay.xingrui.update.UsbSelfUpdateHelper
import com.shilapi.xcertplay.xingrui.vhal.XingruiVehicleActuator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.shilapi.xcertplay.xingrui.update.QrCodeMatrix
import com.shilapi.xcertplay.xingrui.update.WifiQrHelper
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 1:1 复刻 Neon 定稿 `03` 与 `04` 的左侧 5 项原生 CarPlay 大字号一级导航目录
 * （彻底移除无法从总线精确获取的「行程与保养」，首项为高频「记录仪与视频」）。
 */
enum class XingruiSettingsTab(
    val title: String,
    @param:DrawableRes val iconRes: Int,
    val badgeTopColor: Color,
    val badgeBottomColor: Color,
) {
    CAMERA("记录仪与视频", R.drawable.ic_ms_play_circle, Color(0xFF5E5CE6), Color(0xFF4845D2)),
    AUTOMATION("智能与双屏", R.drawable.ic_ms_cast, Color(0xFF34C759), Color(0xFF248A3D)),
    DISPLAY("显示与亮度", R.drawable.ic_xr_sun, Color(0xFF32ADE6), Color(0xFF007AFF)),
    AUDIO("音效设置", R.drawable.ic_ms_graphic_eq, Color(0xFFFF375F), Color(0xFFD70035)),
    WIRELESS("连接与更新", R.drawable.ic_ms_wifi, Color(0xFF0A84FF), Color(0xFF0060DF)),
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
    val oemIconPreset: XingruiPreset.OemIconPreset = XingruiPreset.OemIconPreset.APPLE_OFFICIAL,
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
    val capturedDriveModeLabels: List<String> = emptyList(),
    val capturingDriveModeLabel: String? = null,
    val burstCaptureRunning: Boolean = false,
    val burstCaptureStatus: String = "未抓取",
    val latestCapturedKeyText: String,
    val memoryLogKb: Int,
    val exportStatusText: String,
    val probeShareUrl: String? = null,
    val probeGitHubStatusText: String = "",
    val probeGitHubUploading: Boolean = false,
    val probeGitHubTokenHint: String = "",
    val logLines: List<ScreenLogLine>,
    val cockpit: CockpitUiSnapshot = CockpitUiSnapshot(),
    val climateState: ClimateCockpitState = ClimateCockpitState(),
    val pairedPhones: List<PairedIphoneRegistry.PairedIphoneItem> = emptyList(),
    val isStreamingNow: Boolean = false,
    val initialTab: XingruiSettingsTab = XingruiSettingsTab.CAMERA,
    val clusterMapEnabled: Boolean = true,
    val turnBlindSpotEnabled: Boolean = true,
    val steeringStarKey360Enabled: Boolean = true,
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
    val onOemIconPresetChange: (XingruiPreset.OemIconPreset) -> Unit = {},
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
    val onSelectPreferredDriveMode: (XingruiVehicleActuator.DriveMode) -> Unit = {},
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
    val onSelectPairedPhone: (PairedIphoneRegistry.PairedIphoneItem) -> Unit = {},
    val onClusterMapEnabledChange: (Boolean) -> Unit = {},
    val onTurnBlindSpotChange: (Boolean) -> Unit = {},
    val onSteeringStarKey360Change: (Boolean) -> Unit = {},
    val onSetBoomBandOffset: (bandIndex: Int, offsetDb: Float) -> Unit = { _, _ -> },
    val onResetBoomBandOffsets: () -> Unit = {},
    val onToggleUsbDvrAutoRecord: (Boolean) -> Unit = {},
    val onTriggerEmergencyDvrLock: () -> Unit = {},
    val onToggleParkSummaryEnabled: (Boolean) -> Unit = {},
    val onSetSeatPresetLinkTempEnabled: (Boolean) -> Unit = {},
    val onStepDefaultSeatVentLevel: (Int) -> Unit = {},
    val onStepDefaultSeatVentTemp: (Float) -> Unit = {},
    val onStepDefaultSeatHeatLevel: (Int) -> Unit = {},
    val onStepDefaultSeatHeatTemp: (Float) -> Unit = {},
    val onStartProbeLanShare: () -> Unit = {},
    val onStopProbeLanShare: () -> Unit = {},
    val onUploadProbeToGitHub: () -> Unit = {},
)

/**
 * 1:1 复刻 Neon 定稿 `03_原生大字号设置与FineTune音效定稿.png` 与 `04_记录仪回放与视频_iOS液态玻璃定稿.png`：
 * - 左侧 408dp (=544px @1920) 纯白液态玻璃侧栏：`< 返回 CarPlay` 满圆角胶囊 + 5 项高行距 (88dp) 大字号 (28sp) 目录 + 底部 `原车桌面 / 退出 CarPlay`；
 * - 右侧主面板：音效设置页零灰色程序员备注文字；记录仪与视频页提供大屏硬件视频回放与手机快传。
 */
@Composable
fun XingruiSettingsScreen(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
) {
    ProvideXingruiDensity {
        val tokens = remember(state.darkMode) { XingruiDesignTokens.forMode(state.darkMode) }
        var selectedTab by remember { mutableStateOf(state.initialTab) }
        var dvrFullscreen by remember { mutableStateOf(false) }
        LaunchedEffect(state.initialTab) {
            selectedTab = state.initialTab
        }
        LaunchedEffect(selectedTab) {
            if (selectedTab != XingruiSettingsTab.CAMERA) {
                dvrFullscreen = false
            }
        }
        BackHandler(enabled = dvrFullscreen) {
            dvrFullscreen = false
        }
        var showExitConfirmDialog by remember { mutableStateOf(false) }
        var showDvrQrModal by remember { mutableStateOf(false) }

        Box(modifier = Modifier.fillMaxSize()) {
            XingruiLiquidAmbientBackdrop(tokens = tokens)

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (dvrFullscreen) 0.dp else 20.dp),
                horizontalArrangement = Arrangement.spacedBy(if (dvrFullscreen) 0.dp else 18.dp),
            ) {
                // ==================== 左侧毛玻璃侧栏：原生 CarPlay 大字尺度（全屏视频回放时自动收起） ====================
                if (!dvrFullscreen) {
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = 38.dp,
                    modifier = Modifier
                        .width(408.dp)
                        .fillMaxHeight(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 21.dp, vertical = 22.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        // 顶部：`< 返回 CarPlay` 纯白满圆角大胶囊
                        LiquidBentoTile(
                            active = true,
                            onClick = actions.onCloseAndApply,
                            tokens = tokens,
                            cornerRadius = 35.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(70.dp),
                        ) { fg, _ ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "‹",
                                    color = fg,
                                    fontSize = 30.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = if (state.isStreamingNow) "返回 CarPlay" else "返回主页",
                                    color = fg,
                                    fontSize = 25.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }

                        // 中部：5 项高行距 (86dp) 大字号 (28sp) 一级目录
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(11.dp),
                        ) {
                            XingruiSettingsTab.entries.forEach { tab ->
                                val active = selectedTab == tab
                                LiquidBentoTile(
                                    active = active,
                                    onClick = { selectedTab = tab },
                                    tokens = tokens,
                                    cornerRadius = 27.dp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(86.dp),
                                ) { fg, sub ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(start = 17.dp, end = 20.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                                        ) {
                                            CarPlayGradientBadge(
                                                tab = tab,
                                                topColor = tab.badgeTopColor,
                                                bottomColor = tab.badgeBottomColor,
                                            )
                                            Text(
                                                text = tab.title,
                                                color = fg,
                                                fontSize = 28.sp,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = "›",
                                            color = if (active) fg else sub,
                                            fontSize = 25.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }

                        // 底部：原车桌面 + 退出 CarPlay 并排双胶囊
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(62.dp),
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                        ) {
                            LiquidBentoTile(
                                active = false,
                                onClick = actions.onReturnCarHome,
                                tokens = tokens,
                                cornerRadius = 31.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            ) { fg, _ ->
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                                ) {
                                    Text("⊞", color = fg, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                                    Text("原车桌面", color = fg, fontSize = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                }
                            }

                            LiquidBentoTile(
                                active = false,
                                onClick = { showExitConfirmDialog = true },
                                tokens = tokens,
                                cornerRadius = 31.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            ) { _, _ ->
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                ) {
                                    Text(
                                        text = "退出 CarPlay",
                                        color = tokens.dangerRed,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                }

                // ==================== 右侧主面板 ====================
                LiquidGlassShell(
                    tokens = tokens,
                    cornerRadius = if (dvrFullscreen) 0.dp else 38.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    when (selectedTab) {
                        XingruiSettingsTab.CAMERA -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(
                                        horizontal = if (dvrFullscreen) 0.dp else 32.dp,
                                        vertical = if (dvrFullscreen) 0.dp else 28.dp,
                                    ),
                            ) {
                                XingruiDvrVideoCenterPane(
                                    tokens = tokens,
                                    isParkedSafeForVideo = state.cockpit.isParkedSafeForVideo,
                                    isEmulatorDemo = state.cockpit.isEmulatorDemo,
                                    isFullscreen = dvrFullscreen,
                                    onToggleFullscreen = { dvrFullscreen = !dvrFullscreen },
                                    onOpenPhoneQuickTransfer = {
                                        if (state.cockpit.dvrGalleryUrl == null) {
                                            actions.onStartDvrLanQr()
                                        }
                                        showDvrQrModal = true
                                    },
                                )
                            }
                        }

                        XingruiSettingsTab.AUDIO -> {
                            // 音效设置：固定整屏黄金比例一屏呈现（零滚动、零灰色备注文字，1:1 复刻图 03）
                            SettingsAudioPurePane(
                                state = state,
                                actions = actions,
                                tokens = tokens,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 36.dp, vertical = 30.dp),
                            )
                        }

                        else -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 34.dp, vertical = 28.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                when (selectedTab) {
                                    XingruiSettingsTab.AUTOMATION -> SettingsAutomationDualScreenPane(state, actions, tokens)
                                    XingruiSettingsTab.DISPLAY -> SettingsDisplayPane(state, actions, tokens)
                                    XingruiSettingsTab.WIRELESS -> SettingsWirelessAndUpdatePane(state, actions, tokens)
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }

        // 手机快传二维码弹窗（统一 iOS 27 Liquid Glass 模态卡片）
        if (showDvrQrModal) {
            val dvrUrl = state.cockpit.dvrGalleryUrl
            XingruiIosGlassModal(
                title = "手机扫码免流量快传",
                tokens = tokens,
                onDismiss = { showDvrQrModal = false },
                confirmText = "完成",
                onConfirm = { showDvrQrModal = false },
                dismissText = if (dvrUrl != null) "关闭快传" else null,
                onExplicitDismissAction = if (dvrUrl != null) {
                    {
                        actions.onStopDvrLanQr()
                        showDvrQrModal = false
                    }
                } else {
                    null
                },
                width = 820.dp,
            ) {
                if (dvrUrl != null) {
                    QrDisplayStrip(
                        title = "打开手机相机扫码即可浏览回放与车位留证原图",
                        url = dvrUrl,
                        wifiSsid = state.cockpit.active5GhzWifiSsid,
                        wifiPass = state.cockpit.active5GhzWifiPassphrase,
                        tokens = tokens,
                    )
                } else {
                    Text(
                        text = "正在准备 5GHz 局域网快传通道，请确认已插入记录仪 U 盘。",
                        color = tokens.inkSecondary,
                        fontSize = 21.sp,
                    )
                }
            }
        }

        // 1) 一键退出确认弹窗（统一 iOS 27 Liquid Glass 模态卡片）
        if (showExitConfirmDialog) {
            var pauseAutoStart by remember { mutableStateOf(false) }
            XingruiIosGlassModal(
                title = "退出并返回原车系统？",
                tokens = tokens,
                onDismiss = { showExitConfirmDialog = false },
                confirmText = "确认退出",
                confirmDanger = true,
                onConfirm = {
                    showExitConfirmDialog = false
                    actions.onOneClickRestoreExit(pauseAutoStart)
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = "将立即释放无线热点、音频通道、仪表飞屏与摄像头句柄，恢复原车状态。",
                        color = tokens.inkSecondary,
                        fontSize = 20.sp,
                    )
                    SettingsGroupCard(tokens = tokens) {
                        IosSettingToggleRow(
                            title = "下次启动车辆时不自动打开",
                            tagText = if (pauseAutoStart) "仅本次暂停" else "保持自动",
                            checked = pauseAutoStart,
                            onCheckedChange = { pauseAutoStart = it },
                            tokens = tokens,
                        )
                    }
                }
            }
        }

        // 2) 在线 GitHub Release SHA-256 升级确认弹窗
        val pendingRel = state.pendingRelease
        if (pendingRel != null) {
            XingruiIosGlassModal(
                title = "发现新版本 ${pendingRel.tagName}",
                tokens = tokens,
                onDismiss = {
                    if (state.downloadingProgress == null) actions.onDismissPendingUpdate()
                },
                confirmText = if (state.downloadingProgress != null) "下载中 ${state.downloadingProgress}%" else "下载并安装",
                confirmEnabled = state.downloadingProgress == null,
                onConfirm = actions.onInstallPendingUpdate,
                dismissText = if (state.downloadingProgress == null) "稍后" else null,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("安装包：${pendingRel.apkName}", color = tokens.inkPrimary, fontSize = 20.sp)
                    Text(
                        text = "SHA-256：${pendingRel.expectedSha256}",
                        color = tokens.inkSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp,
                    )
                    if (state.downloadingProgress != null) {
                        Text(
                            text = "正在下载并校验：${state.downloadingProgress}%",
                            color = tokens.accentBlue,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        Text(
                            text = pendingRel.notes.take(260),
                            color = tokens.inkSecondary,
                            fontSize = 18.sp,
                        )
                    }
                }
            }
        }

        // 3) 5GHz 局域网推送 APK 车机人工核验 SHA-256 弹窗
        val pendingLan = state.pendingLanApk
        if (pendingLan != null) {
            XingruiIosGlassModal(
                title = "核对局域网推送安装包",
                tokens = tokens,
                onDismiss = actions.onRejectLanApkInstall,
                confirmText = "确认安装",
                onConfirm = actions.onConfirmLanApkInstall,
                dismissText = "取消",
                onExplicitDismissAction = actions.onRejectLanApkInstall,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("包名：${pendingLan.packageName}", color = tokens.inkPrimary, fontSize = 20.sp)
                    Text(
                        text = "版本：v${pendingLan.versionName} (${pendingLan.versionCode})",
                        color = tokens.inkPrimary,
                        fontSize = 20.sp,
                    )
                    Text(
                        text = "SHA-256：\n${pendingLan.sha256}",
                        color = tokens.inkSecondary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 15.sp,
                    )
                    Text(
                        text = "核对版本与摘要无误后点击「确认安装」。",
                        color = tokens.inkSecondary,
                        fontSize = 18.sp,
                    )
                }
            }
        }
    }
}

// =========================================================================================
// 音效设置纯享页（1:1 复刻图 03：零灰色程序员备注小字、12 组大胶囊预设 + 10 段纯白液面推子）
// =========================================================================================

private val FINE_TUNE_BAND_LABELS = listOf(
    "32", "64", "125", "250", "500", "1k", "2k", "4k", "8k", "16k",
)

@Composable
private fun SettingsAudioPurePane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
) {
    val boom = state.cockpit.boomConfig
    val isBypassed = !boom.enabled || boom.preset == BoomPreset.FLAT_BYPASS

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // 顶栏：仅保留「音效设置」大标题 + 右侧「恢复默认」与 iOS 绿色开关（零备注副文！）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "音效设置",
                color = tokens.inkPrimary,
                fontSize = 36.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                LiquidBentoTile(
                    active = false,
                    onClick = { actions.onResetBoomBandOffsets() },
                    tokens = tokens,
                    cornerRadius = 26.dp,
                    modifier = Modifier.height(52.dp),
                ) { fg, _ ->
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "恢复默认",
                            color = fg,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }

                XingruiIosSwitch(
                    checked = boom.enabled,
                    onCheckedChange = actions.onToggleBoomEnabled,
                    tokens = tokens,
                )
            }
        }

        // 中部：3×4 舒展满圆角 12 组官方预设大胶囊
        val allPresets = BoomPreset.entries
        val rows = remember(allPresets) { allPresets.chunked(4) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            rows.forEach { rowPresets ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    rowPresets.forEach { preset ->
                        val selected = if (preset == BoomPreset.FLAT_BYPASS) {
                            isBypassed
                        } else {
                            boom.enabled && boom.preset == preset
                        }
                        LiquidBentoTile(
                            active = selected,
                            onClick = {
                                if (preset == BoomPreset.FLAT_BYPASS) {
                                    actions.onSelectBoomPreset(preset)
                                    actions.onResetBoomBandOffsets()
                                    if (boom.enabled) actions.onToggleBoomEnabled(false)
                                } else {
                                    if (!boom.enabled) actions.onToggleBoomEnabled(true)
                                    actions.onSelectBoomPreset(preset)
                                    actions.onResetBoomBandOffsets()
                                }
                            },
                            tokens = tokens,
                            cornerRadius = 33.dp,
                            modifier = Modifier
                                .weight(1f)
                                .height(66.dp),
                        ) { fg, _ ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = preset.displayName,
                                    color = fg,
                                    fontSize = 23.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    repeat(4 - rowPresets.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 下部：10 根宽润纯白液面垂直均衡器推子（无多余副标题）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(332.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(tokens.subtleFill.copy(alpha = if (tokens.darkMode) 0.55f else 0.45f))
                .padding(horizontal = 18.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            for (bandIdx in 0 until BoomDspConfig.EQ_BAND_COUNT) {
                val baseDb = if (isBypassed) 0f else boom.preset.bandGainDb(bandIdx)
                val customOffset = if (bandIdx < boom.customBandOffsetsDb.size) boom.customBandOffsetsDb[bandIdx] else 0f
                val totalDb = if (isBypassed) 0f else (baseDb + customOffset).coerceIn(-12f, 12f)
                val freqLabel = FINE_TUNE_BAND_LABELS.getOrElse(bandIdx) { "${bandIdx + 1}" }

                LiquidEqPillFader(
                    freqLabel = freqLabel,
                    totalDb = totalDb,
                    tokens = tokens,
                    onSetTotalDb = { targetTotalDb ->
                        if (!boom.enabled) {
                            actions.onToggleBoomEnabled(true)
                        }
                        val presetBase = boom.preset.bandGainDb(bandIdx)
                        val nextOffset = (targetTotalDb - presetBase).coerceIn(
                            BoomDspConfig.MIN_CUSTOM_BAND_DB,
                            BoomDspConfig.MAX_CUSTOM_BAND_DB,
                        )
                        actions.onSetBoomBandOffset(bandIdx, nextOffset)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

/**
 * 1:1 复刻图 03 的宽润满圆角纯白液面 + 悬浮圆钮 EQ 推子（32Hz–16kHz）。
 */
@Composable
private fun LiquidEqPillFader(
    freqLabel: String,
    totalDb: Float,
    tokens: XingruiTokens,
    onSetTotalDb: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val minDb = -12f
    val maxDb = 12f
    var draggingDb by remember { mutableStateOf<Float?>(null) }
    val targetDb = (draggingDb ?: totalDb).coerceIn(minDb, maxDb)
    val animatedDb by animateFloatAsState(
        targetValue = targetDb,
        animationSpec = tween(durationMillis = if (draggingDb != null) 0 else 130),
        label = "liquid-eq-$freqLabel",
    )
    val displayDb = draggingDb ?: animatedDb
    val latestOnSet by rememberUpdatedState(onSetTotalDb)

    fun yToQuantizedDb(y: Float, height: Float): Float {
        val norm = (1f - (y / height.coerceAtLeast(1f))).coerceIn(0f, 1f)
        val raw = minDb + norm * (maxDb - minDb)
        return ((raw * 2f).roundToInt() / 2f).coerceIn(minDb, maxDb)
    }

    val dbText = remember(displayDb) {
        val rounded = (displayDb * 2f).roundToInt() / 2f
        when {
            abs(rounded) < 0.05f -> "0"
            rounded > 0f -> if (rounded % 1f == 0f) "+${rounded.toInt()}" else String.format(Locale.US, "+%.1f", rounded)
            else -> if (rounded % 1f == 0f) "${rounded.toInt()}" else String.format(Locale.US, "%.1f", rounded)
        }
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = dbText,
            color = tokens.inkSecondary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            style = XingruiDesignTokens.TabularTextStyle,
            maxLines = 1,
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .width(50.dp)
                .pointerInput(Unit) {
                    var lastEmitted = Float.NaN
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            val q = yToQuantizedDb(offset.y, size.height.toFloat())
                            draggingDb = q
                            lastEmitted = q
                            latestOnSet(q)
                        },
                        onDragEnd = {
                            draggingDb?.let { latestOnSet(it) }
                            draggingDb = null
                        },
                        onDragCancel = { draggingDb = null },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val q = yToQuantizedDb(change.position.y, size.height.toFloat())
                            draggingDb = q
                            if (lastEmitted.isNaN() || abs(q - lastEmitted) >= 0.5f) {
                                lastEmitted = q
                                latestOnSet(q)
                            }
                        },
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        latestOnSet(yToQuantizedDb(offset.y, size.height.toFloat()))
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val pillR = CornerRadius(w / 2f, w / 2f)

                // 0dB 中心细虚基准线
                drawLine(
                    color = tokens.hairline,
                    start = Offset(0f, h * 0.5f),
                    end = Offset(w, h * 0.5f),
                    strokeWidth = 1.2.dp.toPx(),
                )

                // 冰蓝液态毛玻璃底槽
                drawRoundRect(
                    color = tokens.subtleFill,
                    cornerRadius = pillR,
                )

                // 从底部升起的纯白高瓷液面柱 + 顶部纯白立体悬浮圆球
                val ratio = ((displayDb - minDb) / (maxDb - minDb)).coerceIn(0.14f, 0.94f)
                val fillH = (h * ratio).coerceAtLeast(w)
                val topY = (h - fillH).coerceIn(0f, h - w)
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(0f, topY),
                    size = Size(w, h - topY),
                    cornerRadius = pillR,
                )

                val knobCenter = Offset(w / 2f, topY + w / 2f)
                drawCircle(
                    color = Color(0x1F122444),
                    radius = w * 0.44f + 1.5.dp.toPx(),
                    center = Offset(knobCenter.x, knobCenter.y + 2.dp.toPx()),
                )
                drawCircle(
                    color = Color(0xFFFDFEFF),
                    radius = w * 0.44f,
                    center = knobCenter,
                )
            }
        }

        Text(
            text = freqLabel,
            color = tokens.inkPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Medium,
            style = XingruiDesignTokens.TabularTextStyle,
            maxLines = 1,
        )
    }
}

// =========================================================================================
// 智能与双屏页（正前方仪表高德飞屏、转向盲区、四路记录仪录像、座椅默认档位与联动温度）
// =========================================================================================

@Composable
private fun SettingsAutomationDualScreenPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    val cs = state.climateState
    PanePageTitle("智能与双屏", tokens)

    PaneSectionTitle("双屏飞屏与行车辅助", tokens)
    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "正前方仪表屏高德导航飞屏（支持三指左滑飞屏）",
            tagText = if (state.clusterMapEnabled) "已启用" else "已关",
            checked = state.clusterMapEnabled,
            onCheckedChange = actions.onClusterMapEnabledChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "方向盘自定义按键（*）一键唤起原车 360 环视",
            tagText = if (state.steeringStarKey360Enabled) "短按 * 键 · 零冲突" else "已关",
            checked = state.steeringStarKey360Enabled,
            onCheckedChange = actions.onSteeringStarKey360Change,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "U 盘接入时后台静默录制四向 360 行车记录（急刹/ABS 自动防覆盖锁存）",
            tagText = if (state.cockpit.usbDvrRecordingActive) "四向录制中" else "插 U 盘即录",
            checked = state.cockpit.usbDvrAutoRecordEnabled,
            onCheckedChange = actions.onToggleUsbDvrAutoRecord,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "挂 P 档驻车油耗与地库车位留证提醒",
            tagText = "≥ 2 km 轻弹窗",
            checked = state.cockpit.parkSummaryEnabled,
            onCheckedChange = actions.onToggleParkSummaryEnabled,
            tokens = tokens,
        )
    }

    PaneSectionTitle("座椅通风与加热一键默认预设", tokens)
    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "点按座椅通风/加热时自动联动空调温度",
            tagText = if (cs.seatPresetLinkTempEnabled) "已联动" else "仅开座椅",
            checked = cs.seatPresetLinkTempEnabled,
            onCheckedChange = actions.onSetSeatPresetLinkTempEnabled,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "座椅通风默认档位",
            valueText = "${cs.defaultSeatVentLevel} 档",
            onMinus = { actions.onStepDefaultSeatVentLevel(-1) },
            onPlus = { actions.onStepDefaultSeatVentLevel(1) },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "座椅通风联动温度",
            valueText = String.format(Locale.US, "%.1f°", cs.defaultSeatVentTempC),
            onMinus = { actions.onStepDefaultSeatVentTemp(-0.5f) },
            onPlus = { actions.onStepDefaultSeatVentTemp(0.5f) },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "座椅加热默认档位",
            valueText = "${cs.defaultSeatHeatLevel} 档",
            onMinus = { actions.onStepDefaultSeatHeatLevel(-1) },
            onPlus = { actions.onStepDefaultSeatHeatLevel(1) },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "座椅加热联动温度",
            valueText = String.format(Locale.US, "%.1f°", cs.defaultSeatHeatTempC),
            onMinus = { actions.onStepDefaultSeatHeatTemp(-0.5f) },
            onPlus = { actions.onStepDefaultSeatHeatTemp(0.5f) },
            tokens = tokens,
        )
    }

    PaneSectionTitle("贴心座舱联动", tokens)
    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "倒车自动压低音乐音量",
            tagText = "R 档",
            checked = state.cockpit.reverseDuckEnabled,
            onCheckedChange = actions.onToggleReverseDuck,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "通话自动降低空调风声",
            tagText = "2 档",
            checked = state.cockpit.callFanReduceEnabled,
            onCheckedChange = actions.onToggleCallFanReduce,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "低速拥堵自动切内循环",
            tagText = "< 20 km/h",
            checked = cs.autoRecircStrategyEnabled,
            onCheckedChange = actions.onToggleAutoRecircStrategy,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 显示与亮度页
// =========================================================================================

@Composable
private fun SettingsDisplayPane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    val cs = state.climateState
    PanePageTitle("显示与亮度", tokens)

    SettingsGroupCard(tokens = tokens) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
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
                    height = 76.dp,
                    modifier = Modifier.weight(1f),
                )
                LiquidBentoTile(
                    active = cs.autoBrightnessEnabled,
                    activeTone = XingruiTileTone.ACTIVE_GREEN,
                    onClick = { actions.onToggleAutoBrightness(!cs.autoBrightnessEnabled) },
                    tokens = tokens,
                    cornerRadius = 38.dp,
                    modifier = Modifier
                        .height(76.dp)
                        .width(156.dp),
                ) { fg, _ ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("自动亮度", color = fg, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            val modes = listOf(
                XingruiPreset.AppearanceMode.LIGHT to "浅色玻璃",
                XingruiPreset.AppearanceMode.SYSTEM to "跟随车机",
                XingruiPreset.AppearanceMode.DARK to "深色外观",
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
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("画面清晰度比例", color = tokens.inkPrimary, fontSize = 24.sp, fontWeight = FontWeight.Medium)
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

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("CarPlay 左侧车标样式", color = tokens.inkPrimary, fontSize = 24.sp, fontWeight = FontWeight.Medium)
            val iconPresets = XingruiPreset.OemIconPreset.entries
            val iconIdx = iconPresets.indexOf(state.oemIconPreset).coerceAtLeast(0)
            XingruiSegmentedBar(
                options = iconPresets.map { it.label },
                selectedIndex = iconIdx,
                onSelected = { idx -> actions.onOemIconPresetChange(iconPresets[idx]) },
                tokens = tokens,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "右侧边缘隐形快捷车控拉手",
            tagText = if (state.quickCapsuleEnabled) "已启用" else "仅三指手势",
            checked = state.quickCapsuleEnabled,
            onCheckedChange = actions.onQuickCapsuleChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "保留原车底部空调栏",
            tagText = if (state.keepBottomBar) "开启" else "全屏铺满",
            checked = state.keepBottomBar,
            onCheckedChange = actions.onKeepBottomBarChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "60 帧高刷流畅投屏",
            tagText = if (state.highRefreshRate) "60 fps" else "30 fps",
            checked = state.highRefreshRate,
            onCheckedChange = actions.onHighRefreshChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "深夜柔和护眼压暗",
            tagText = "${cs.nightEyeShieldDimPercent}%",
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
// 连接与更新页（整合无线直连、多手机切换、在线/扫码升级与诊断）
// =========================================================================================

@Composable
private fun SettingsWirelessAndUpdatePane(
    state: XingruiSettingsState,
    actions: XingruiSettingsActions,
    tokens: XingruiTokens,
) {
    PanePageTitle("连接与更新 · v${state.versionName}", tokens)

    if (state.pairedPhones.isNotEmpty()) {
        SettingsGroupCard(tokens = tokens) {
            state.pairedPhones.forEachIndexed { idx, phone ->
                if (idx > 0) SettingsHairline(tokens)
                val active = phone.isActiveCarPlay || phone.isPreferred
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(78.dp)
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
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(if (active) tokens.iosSwitchGreen else tokens.inkMuted),
                        )
                        Text(
                            text = phone.displayName,
                            color = tokens.inkPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    SmallPillButton(
                        label = if (active) "当前连接" else "切换",
                        onClick = { actions.onSelectPairedPhone(phone) },
                        tokens = tokens,
                    )
                }
            }
        }
    }

    SettingsGroupCard(tokens = tokens) {
        IosSettingToggleRow(
            title = "无线 CarPlay 5GHz 自动直连",
            tagText = state.cockpit.active5GhzWifiSsid ?: "高速通道",
            checked = state.wirelessEnabled,
            onCheckedChange = actions.onWirelessChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingToggleRow(
            title = "启动车辆自动进入 CarPlay",
            tagText = if (state.autoStartOnBoot) "已开启" else "手动",
            checked = state.autoStartOnBoot,
            onCheckedChange = actions.onAutoStartChange,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingStepperRow(
            title = "通话麦克风增益",
            valueText = "${state.micGainPercent}%",
            onMinus = { actions.onMicGainStep(-10) },
            onPlus = { actions.onMicGainStep(10) },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "互联证书状态",
            statusText = if (state.mfiReady) "已就绪" else "请插入含证书的 U 盘导入",
            actionLabel = "重新加载",
            onClick = actions.onAutoBindMfi,
            tokens = tokens,
        )
    }

    val usbContext = LocalContext.current
    val usbScope = rememberCoroutineScope()
    var scanningUsbApk by remember { mutableStateOf(false) }
    var usbScanStatusText by remember { mutableStateOf("插入含新版的 U 盘可直接覆盖升级") }
    var pendingUsbApk by remember { mutableStateOf<UsbSelfUpdateHelper.UsbApkCandidate?>(null) }

    val confirmUsbCandidate = pendingUsbApk
    if (confirmUsbCandidate != null) {
        XingruiIosGlassModal(
            title = "确认从 U 盘升级至 v${confirmUsbCandidate.versionName}",
            tokens = tokens,
            onDismiss = { pendingUsbApk = null },
            confirmText = "确认安装",
            onConfirm = {
                val target = confirmUsbCandidate
                pendingUsbApk = null
                usbScanStatusText = "正在从 U 盘写入升级包 v${target.versionName}…"
                usbScope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        LanApkInstaller.installConfirmedApk(usbContext, target.file) { ok, msg ->
                            usbScope.launch(Dispatchers.Main) {
                                usbScanStatusText = if (ok) "升级完成，正在重开新版" else msg
                            }
                        }
                    }
                    when (outcome) {
                        is LanApkInstaller.InstallOutcome.Failed -> {
                            usbScanStatusText = outcome.message
                        }
                        LanApkInstaller.InstallOutcome.NeedsInstallPermission -> {
                            usbScanStatusText = "请先授予未知来源应用安装权限后再试"
                        }
                        is LanApkInstaller.InstallOutcome.SessionCommitted,
                        LanApkInstaller.InstallOutcome.FallbackInstallerLaunched -> Unit
                    }
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("安装包：${confirmUsbCandidate.fileName}", color = tokens.inkPrimary, fontSize = 20.sp)
                Text(
                    text = "当前版本：v${state.versionName}  →  目标版本：v${confirmUsbCandidate.versionName}",
                    color = tokens.inkPrimary,
                    fontSize = 20.sp,
                )
                Text(
                    text = "SHA-256：\n${confirmUsbCandidate.sha256}",
                    color = tokens.inkSecondary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.5.sp,
                )
            }
        }
    }

    PaneSectionTitle("软件升级与维护", tokens)
    SettingsGroupCard(tokens = tokens) {
        IosSettingActionRow(
            title = "从车载 U 盘一键升级",
            statusText = usbScanStatusText,
            actionLabel = if (scanningUsbApk) "扫描中…" else "检测 U 盘",
            onClick = {
                if (!scanningUsbApk) {
                    scanningUsbApk = true
                    usbScanStatusText = "正在扫描外置 U 盘安装包…"
                    usbScope.launch {
                        val found = withContext(Dispatchers.IO) {
                            UsbSelfUpdateHelper.scanBestUsbApk(usbContext)
                        }
                        scanningUsbApk = false
                        if (found != null) {
                            usbScanStatusText = "已发现 v${found.versionName}（${found.fileName}）"
                            pendingUsbApk = found
                        } else {
                            usbScanStatusText = "未在外置 U 盘检测到星瑞 CarPlay 安装包"
                        }
                    }
                }
            },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "在线检查新版本",
            statusText = state.updateStatusText,
            actionLabel = if (state.checkingUpdate) "检查中…" else "检查更新",
            onClick = actions.onCheckUpdate,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "手机扫码局域网传包升级",
            statusText = state.lanPushStatusText,
            actionLabel = if (state.lanPushSession == null) "开启扫码" else "关闭通道",
            onClick = {
                if (state.lanPushSession == null) actions.onStartLanPush()
                else actions.onStopLanPush()
            },
            tokens = tokens,
        )
        val lanInfo = state.lanPushSession
        if (lanInfo != null) {
            QrDisplayStrip(
                title = "手机扫码上传安装包（车机弹窗核验后生效）",
                url = lanInfo.url,
                wifiSsid = lanInfo.temporaryHotspotSsid ?: state.cockpit.active5GhzWifiSsid,
                wifiPass = lanInfo.temporaryHotspotPassphrase ?: state.cockpit.active5GhzWifiPassphrase,
                tokens = tokens,
            )
        }
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "导出诊断日志（${state.memoryLogKb} KB）",
            statusText = state.exportStatusText,
            actionLabel = "导出至 U 盘",
            onClick = actions.onExportProbe,
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "免 U 盘扫码传日志 / 传 GitHub",
            statusText = state.probeShareUrl?.let { "扫码可下载 .txt 或在手机端一键直传 GitHub" }
                ?: "无需插拔 U 盘，手机扫码直接收日志并传至 GitHub",
            actionLabel = if (state.probeShareUrl == null) "开启扫码" else "关闭通道",
            onClick = {
                if (state.probeShareUrl == null) actions.onStartProbeLanShare()
                else actions.onStopProbeLanShare()
            },
            tokens = tokens,
        )
        val probeUrl = state.probeShareUrl
        if (probeUrl != null) {
            QrDisplayStrip(
                title = "手机扫码收诊断日志（支持直传 GitHub docs/probes/）",
                url = probeUrl,
                wifiSsid = state.cockpit.active5GhzWifiSsid,
                wifiPass = state.cockpit.active5GhzWifiPassphrase,
                tokens = tokens,
            )
        }
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "车机联网直传 GitHub",
            statusText = state.probeGitHubStatusText.ifBlank { state.probeGitHubTokenHint },
            actionLabel = if (state.probeGitHubUploading) "上传中…" else "直传 GitHub",
            onClick = {
                if (!state.probeGitHubUploading) actions.onUploadProbeToGitHub()
            },
            tokens = tokens,
        )
        SettingsHairline(tokens)
        IosSettingActionRow(
            title = "底层连接与画面高级选项",
            statusText = if (state.isStreamingNow) "无线连接在线" else "点击展开高级协议参数",
            actionLabel = "打开",
            onClick = actions.onOpenAdvancedUpstreamSettings,
            tokens = tokens,
        )
    }
}

// =========================================================================================
// 公共原生 Apple CarPlay 大字号设置基础组件
// =========================================================================================

@Composable
private fun CarPlayGradientBadge(
    tab: XingruiSettingsTab,
    topColor: Color,
    bottomColor: Color,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .size(50.dp)
            .shadow(6.dp, shape, ambientColor = Color(0x28122444), spotColor = Color(0x28122444))
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topColor, bottomColor))),
        contentAlignment = Alignment.Center,
    ) {
        AppleSfSettingsTabGlyph(tab = tab, tint = Color.White, modifier = Modifier.size(27.dp))
    }
}

/**
 * 纯正 Apple iOS / SF Symbols 官方风格设置一级菜单矢量图标（取代原安卓 Material 图标）：
 * - CAMERA: SF Symbol `video.fill`（圆角摄影机身 + 右侧梯形取景锥）
 * - AUTOMATION: SF Symbol `car.fill`（苹果原生座舱圆润正视轿车 + 双圆灯）
 * - DISPLAY: SF Symbol `sun.max.fill`（中心圆阳 + 8 道圆头光芒）
 * - AUDIO: SF Symbol `waveform`（Apple Music 标志性 5 柱对称圆头声波）
 * - WIRELESS: SF Symbol `wifi`（iOS 标准三层同心圆头扇弧 + 底圆点）
 */
@Composable
private fun AppleSfSettingsTabGlyph(
    tab: XingruiSettingsTab,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        when (tab) {
            XingruiSettingsTab.CAMERA -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.25f),
                    size = Size(w * 0.54f, h * 0.50f),
                    cornerRadius = CornerRadius(w * 0.13f, w * 0.13f),
                )
                val cone = Path().apply {
                    moveTo(w * 0.67f, h * 0.41f)
                    lineTo(w * 0.90f, h * 0.28f)
                    lineTo(w * 0.90f, h * 0.72f)
                    lineTo(w * 0.67f, h * 0.59f)
                    close()
                }
                drawPath(cone, color = tint)
            }
            XingruiSettingsTab.AUTOMATION -> {
                val car = Path().apply {
                    moveTo(w * 0.19f, h * 0.46f)
                    lineTo(w * 0.27f, h * 0.26f)
                    cubicTo(w * 0.29f, h * 0.22f, w * 0.33f, h * 0.20f, w * 0.38f, h * 0.20f)
                    lineTo(w * 0.62f, h * 0.20f)
                    cubicTo(w * 0.67f, h * 0.20f, w * 0.71f, h * 0.22f, w * 0.73f, h * 0.26f)
                    lineTo(w * 0.81f, h * 0.46f)
                    cubicTo(w * 0.87f, h * 0.48f, w * 0.90f, h * 0.53f, w * 0.90f, h * 0.60f)
                    lineTo(w * 0.90f, h * 0.72f)
                    lineTo(w * 0.10f, h * 0.72f)
                    lineTo(w * 0.10f, h * 0.60f)
                    cubicTo(w * 0.10f, h * 0.53f, w * 0.13f, h * 0.48f, w * 0.19f, h * 0.46f)
                    close()
                }
                drawPath(car, color = tint)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.15f, h * 0.69f),
                    size = Size(w * 0.15f, h * 0.14f),
                    cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.70f, h * 0.69f),
                    size = Size(w * 0.15f, h * 0.14f),
                    cornerRadius = CornerRadius(w * 0.04f, w * 0.04f),
                )
                val cutout = Color(0xFF289D43)
                val glass = Path().apply {
                    moveTo(w * 0.27f, h * 0.44f)
                    lineTo(w * 0.33f, h * 0.29f)
                    lineTo(w * 0.67f, h * 0.29f)
                    lineTo(w * 0.73f, h * 0.44f)
                    close()
                }
                drawPath(glass, color = cutout)
                drawCircle(color = cutout, radius = w * 0.062f, center = Offset(w * 0.24f, h * 0.59f))
                drawCircle(color = cutout, radius = w * 0.062f, center = Offset(w * 0.76f, h * 0.59f))
            }
            XingruiSettingsTab.DISPLAY -> {
                drawCircle(color = tint, radius = w * 0.21f, center = Offset(w * 0.50f, h * 0.50f))
                val rayStroke = w * 0.085f
                val r1 = w * 0.31f
                val r2 = w * 0.44f
                for (i in 0 until 8) {
                    val rad = Math.toRadians((i * 45.0))
                    val c = kotlin.math.cos(rad).toFloat()
                    val s = kotlin.math.sin(rad).toFloat()
                    drawLine(
                        color = tint,
                        start = Offset(w * 0.50f + c * r1, h * 0.50f + s * r1),
                        end = Offset(w * 0.50f + c * r2, h * 0.50f + s * r2),
                        strokeWidth = rayStroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            XingruiSettingsTab.AUDIO -> {
                val barStroke = w * 0.105f
                val xs = floatArrayOf(0.16f, 0.33f, 0.50f, 0.67f, 0.84f)
                val halfHeights = floatArrayOf(0.13f, 0.27f, 0.38f, 0.24f, 0.15f)
                for (i in xs.indices) {
                    val x = w * xs[i]
                    val hh = h * halfHeights[i]
                    drawLine(
                        color = tint,
                        start = Offset(x, h * 0.50f - hh),
                        end = Offset(x, h * 0.50f + hh),
                        strokeWidth = barStroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            XingruiSettingsTab.WIRELESS -> {
                val arcStroke = w * 0.095f
                drawArc(
                    color = tint,
                    startAngle = 225f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(w * 0.06f, h * 0.18f),
                    size = Size(w * 0.88f, h * 0.88f),
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round),
                )
                drawArc(
                    color = tint,
                    startAngle = 225f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(w * 0.21f, h * 0.35f),
                    size = Size(w * 0.58f, h * 0.58f),
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round),
                )
                drawCircle(
                    color = tint,
                    radius = w * 0.075f,
                    center = Offset(w * 0.50f, h * 0.76f),
                )
            }
        }
    }
}

@Composable
private fun PanePageTitle(text: String, tokens: XingruiTokens) {
    Text(
        text = text,
        color = tokens.inkPrimary,
        fontSize = 34.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun PaneSectionTitle(text: String, tokens: XingruiTokens) {
    Text(
        text = text,
        color = tokens.inkSecondary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun SettingsGroupCard(
    tokens: XingruiTokens,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.cardBg)
            .padding(vertical = 4.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsHairline(tokens: XingruiTokens) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 20.dp)
            .height(0.8.dp)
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
            .height(78.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = tagText,
                color = tokens.inkSecondary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )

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
            .height(78.dp)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            color = tokens.inkPrimary,
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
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
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                color = tokens.inkPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText,
                color = tokens.inkSecondary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SmallPillButton(label = actionLabel, onClick = onClick, tokens = tokens)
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
        cornerRadius = 25.dp,
        modifier = Modifier.height(50.dp),
    ) { fg, _ ->
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(label, color = fg, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1)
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
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(tokens.cardBg)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (pair != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                QrCodeView(matrix = pair.wifiMatrix, modifier = Modifier.size(144.dp))
                Text("① 扫码连车机热点", color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                QrCodeView(matrix = pair.pushMatrix, modifier = Modifier.size(144.dp))
                Text("② 扫码打开页面", color = tokens.inkSecondary, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
        } else if (singleMatrix != null) {
            QrCodeView(matrix = singleMatrix, modifier = Modifier.size(148.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, color = tokens.inkPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (!wifiSsid.isNullOrBlank()) {
                Text("车机 5GHz 热点：$wifiSsid", color = tokens.inkSecondary, fontSize = 18.sp)
            }
            Text("单次安全令牌已启用，熄火自动销毁。", color = tokens.inkSecondary, fontSize = 17.sp)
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
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .padding(8.dp),
    ) {
        val modules = matrix.size.coerceAtLeast(1)
        val cell = size.minDimension / modules.toFloat()
        for (y in 0 until modules) {
            for (x in 0 until modules) {
                if (matrix.get(x, y)) {
                    drawRect(
                        color = Color(0xFF1C1C1E),
                        topLeft = Offset(x * cell, y * cell),
                        size = Size(cell + 0.4f, cell + 0.4f),
                    )
                }
            }
        }
    }
}
