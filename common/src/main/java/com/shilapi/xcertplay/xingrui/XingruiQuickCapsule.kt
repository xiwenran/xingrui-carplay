package com.shilapi.xcertplay.xingrui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.xingrui.audio.BoomPreset
import com.shilapi.xcertplay.xingrui.climate.ClimateCockpitState
import com.shilapi.xcertplay.xingrui.climate.ClimateDrawerActions
import com.shilapi.xcertplay.xingrui.cockpit.CockpitUiSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 100% 纯净全屏 CarPlay 右侧边缘隐形车控微拉手（已彻底移除遮挡 App 列表与地图的右侧常驻分屏大卡片）：
 * - 行车与导航期 0 像素遮挡 CarPlay 图标和地图控件；
 * - 最右侧边缘垂直居中仅保留一枚 24×84dp 半透明细微指示条，3 秒静止自动退至 22% 极低干扰透明度；
 * - 轻点直接呼出方案 A 居中快捷车控浮层（停手 4 秒自动消失）。
 */
@Composable
fun XingruiQuickCapsuleOverlay(
    darkMode: Boolean = false,
    splitCardsVisible: Boolean = false,
    onToggleSplitMapFullscreen: () -> Unit = {},
    climateState: ClimateCockpitState = ClimateCockpitState(),
    climateActions: ClimateDrawerActions = ClimateDrawerActions(),
    cockpitSnapshot: CockpitUiSnapshot = CockpitUiSnapshot(),
    onOpenFullCabin: () -> Unit = {},
    onOpenWidgetsPage: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onToggleAppearance: () -> Unit = {},
    onReturnCarHome: () -> Unit = {},
    onLaunchCar360: () -> Unit = {},
    onRequestRestoreExit: () -> Unit = {},
    modifier: Modifier = Modifier,
    summaryText: String? = null,
    onOpenClimateDrawer: (() -> Unit)? = null,
    onTriggerSiri: () -> Unit = {},
    onSelectQuickBoomPreset: ((BoomPreset) -> Unit)? = null,
    realtime360Slot: (@Composable () -> Unit)? = null,
) {
    ProvideXingruiDensity {
        val tokens = remember(darkMode) { XingruiDesignTokens.forMode(darkMode) }
        var handleIdle by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            handleIdle = false
            delay(3_000L)
            handleIdle = true
        }

        val handleAlpha by animateFloatAsState(
            targetValue = if (handleIdle) 0.22f else 0.78f,
            animationSpec = tween(durationMillis = 360),
            label = "edge-handle-alpha",
        )
        val edgeShape = RoundedCornerShape(
            topStart = 16.dp,
            bottomStart = 16.dp,
            topEnd = 3.dp,
            bottomEnd = 3.dp,
        )

        Box(modifier = modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .alpha(handleAlpha)
                    .width(24.dp)
                    .height(84.dp)
                    .clip(edgeShape)
                    .background(tokens.popoverBg)
                    .border(0.8.dp, tokens.hairline, edgeShape)
                    .clickable {
                        if (onOpenClimateDrawer != null) {
                            onOpenClimateDrawer()
                        } else {
                            onToggleSplitMapFullscreen()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(3.5.dp)
                        .height(30.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(tokens.inkPrimary.copy(alpha = 0.58f)),
                )
            }
        }
    }
}

// ==================== 保留下游与单测依赖的遥测工具与原生桌面/360 动作桥 ====================

internal data class TelemetryMetricDisplay(
    val valueText: String,
    val statusText: String,
    val severity: Int,
    val fillFraction: Float,
)

internal object VehicleTelemetryDisplay {
    fun evaluateFuelPercent(fuelPercent: Int?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = fuelPercent ?: if (isDemo) 87 else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.14f)
        val clamped = eff.coerceIn(0, 100)
        val valStr = "$clamped%"
        return when {
            clamped <= 12 -> TelemetryMetricDisplay(valStr, "低油量", 2, (clamped / 100f).coerceAtLeast(0.10f))
            clamped <= 22 -> TelemetryMetricDisplay(valStr, "偏低", 1, clamped / 100f)
            else -> TelemetryMetricDisplay(valStr, "充足", 0, clamped / 100f)
        }
    }

    fun evaluateOil(oilTempC: Float?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = oilTempC ?: if (isDemo) 76f else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        val valStr = String.format(Locale.US, "%.0f°C", eff)
        return when {
            eff < 50f -> TelemetryMetricDisplay(valStr, "冷车", 0, 0.28f)
            eff > 118f -> TelemetryMetricDisplay(valStr, "偏高", 2, 0.96f)
            else -> TelemetryMetricDisplay(
                valStr,
                "正常",
                0,
                ((eff - 30f) / 100f).coerceIn(0.32f, 0.88f),
            )
        }
    }

    fun evaluateBattery(voltageV: Number?, isDemo: Boolean): TelemetryMetricDisplay {
        val eff = voltageV?.toFloat() ?: if (isDemo) 14.1f else null
        if (eff == null) return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        val valStr = String.format(Locale.US, "%.1f V", eff)
        return when {
            eff < 11.8f -> TelemetryMetricDisplay(valStr, "低压", 2, 0.24f)
            eff > 15.2f -> TelemetryMetricDisplay(valStr, "偏高", 1, 0.96f)
            else -> TelemetryMetricDisplay(
                valStr,
                "健康",
                0,
                ((eff - 11.2f) / 3.8f).coerceIn(0.36f, 0.92f),
            )
        }
    }

    fun evaluateTire(
        pressureKpa: Float?,
        tempC: Int?,
        demoKpa: Float,
        demoTempC: Int,
        isDemo: Boolean,
    ): TelemetryMetricDisplay {
        val effKpa = pressureKpa ?: if (isDemo) demoKpa else null
        val effTemp = tempC ?: if (isDemo) demoTempC else null
        if (effKpa == null && effTemp == null) {
            return TelemetryMetricDisplay("—", "待同步", 0, 0.15f)
        }
        val barVal = effKpa?.div(100f)
        val barText = barVal?.let { String.format(Locale.US, "%.2f", it) } ?: "—"
        val overheat = effTemp != null && effTemp >= 75
        val lowPress = barVal != null && barVal < 2.00f
        val highPress = barVal != null && barVal > 2.90f
        val (tag, sev) = when {
            overheat -> "过热" to 2
            lowPress -> "偏低" to 1
            highPress -> "偏高" to 1
            else -> "正常" to 0
        }
        val statusLabel = if (effTemp != null) "${effTemp}°C $tag" else tag
        val fill = if (barVal != null) ((barVal - 1.6f) / 1.2f).coerceIn(0.22f, 0.94f) else 0.18f
        return TelemetryMetricDisplay(barText, statusLabel, sev, fill)
    }

    fun evaluateBodyClosureLabel(climate: ClimateCockpitState, cockpit: CockpitUiSnapshot): String = when {
        cockpit.anyDoorOrTrunkOpen -> "车门未关"
        !climate.allWindowsAndRoofClosed() -> "车窗透气"
        cockpit.isEmulatorDemo || (cockpit.doorSignalObserved && climate.windowSignalObserved) -> "门窗已关"
        climate.windowSignalObserved -> "车窗已关"
        cockpit.doorSignalObserved -> "四门已关"
        else -> "待同步"
    }

    fun evaluateWindowsTileState(climate: ClimateCockpitState, isDemo: Boolean): String = when {
        !climate.allWindowsAndRoofClosed() -> "未全关"
        isDemo || climate.windowSignalObserved -> "已关"
        else -> "全关"
    }
}

internal fun buildAmbientSubtitle(
    climate: ClimateCockpitState,
    cockpit: CockpitUiSnapshot,
): String {
    val hvacOff = !climate.hvacPowerOn || climate.fanSpeed <= 0
    val outTemp = climate.outsideTempC ?: cockpit.liveSignals.outsideTempC ?: if (cockpit.isEmulatorDemo) 26.0f else null
    val acLabel = when {
        hvacOff -> "空调已关"
        climate.acEnabled -> "A/C 制冷"
        else -> "自然通风"
    }
    return if (outTemp != null) {
        String.format(Locale.US, "车外 %.0f° · %s", outTemp, acLabel)
    } else {
        acLabel
    }
}

@Composable
fun ThermostatCurveStepperBar(
    tempC: Float,
    subtitle: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCenterTap: () -> Unit,
    tokens: XingruiTokens,
    modifier: Modifier = Modifier,
    heroFontSizeSp: Int = 40,
    onSetTemp: ((Float) -> Unit)? = null,
) {
    val minT = 16.0f
    val maxT = 32.0f
    val fraction = ((tempC - minT) / (maxT - minT)).coerceIn(0f, 1f)
    LiquidHorizontalCapsuleSlider(
        title = "温度",
        valueText = String.format(Locale.US, "%.1f°", tempC),
        fraction = fraction,
        onFractionChange = { f ->
            val q = (((minT + f * (maxT - minT)) * 2f).roundToInt() / 2f).coerceIn(minT, maxT)
            onSetTemp?.invoke(q)
        },
        tokens = tokens,
        modifier = modifier,
        height = 80.dp,
        titleSize = 26.sp,
        valueSize = heroFontSizeSp.sp,
        previewValueText = { f ->
            val q = (((minT + f * (maxT - minT)) * 2f).roundToInt() / 2f).coerceIn(minT, maxT)
            String.format(Locale.US, "%.1f°", q)
        },
        leadingIcon = {
            XingruiSfSunIcon(tint = XingruiDesignTokens.AccentSunAmber, size = 34.dp)
        },
    )
}

@Composable
fun LiveSiriAudioSpectrumBars(
    active: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 20,
    tokens: XingruiTokens? = null,
) {
    var phase by remember { mutableFloatStateOf(0f) }
    if (active) {
        LaunchedEffect(Unit) {
            while (isActive) {
                delay(66L)
                phase = (phase + 0.24f) % 6.28318f
            }
        }
    }

    val barTint = tokens?.accentBlue ?: Color(0xFF0A84FF)
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val gap = (w / (barCount * 2.2f)).coerceAtLeast(3.5f)
        val barW = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(4f)
        val centerIdx = barCount / 2f

        for (i in 0 until barCount) {
            val dist = kotlin.math.abs(i - centerIdx) / centerIdx
            val envelope = (1f - dist * 0.62f).coerceAtLeast(0.24f)
            val wave = if (active) {
                0.55f + 0.45f * sin(phase + i * 0.55f)
            } else {
                0.38f + 0.16f * sin(i * 0.72f)
            }
            val barH = (h * envelope * wave).coerceIn(h * 0.18f, h * 0.92f)
            val left = i * (barW + gap)
            val top = (h - barH) / 2f
            val alpha = (0.35f + 0.60f * envelope).coerceIn(0.30f, 0.95f)
            drawRoundRect(
                color = barTint.copy(alpha = alpha),
                topLeft = Offset(left, top),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

object CarQuickActions {
    private const val CAPSULE_LOG_TAG = "xingrui-quick"

    private val AVM_PACKAGE_CANDIDATES = listOf(
        "cn.carlinx.avm",
        "com.ecarx.oneos.avm",
        "com.ecarx.avm",
        "com.geely.avm",
        "com.oneos.avm",
        "com.bdstar.avm",
    )

    private val AVM_ACTION_CANDIDATES = listOf(
        "cn.carlinx.avm.ACTION_OPEN_AVM",
        "ecarx.intent.action.OPEN_AVM",
        "com.geely.intent.action.OPEN_AVM",
    )

    fun returnToOriginalCarHome(context: Context): Boolean = runCatching {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(home)
        true
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    @SuppressLint("QueryPermissionsNeeded")
    fun launchOriginalCar360(context: Context): Boolean {
        val pm = context.packageManager

        for (pkg in AVM_PACKAGE_CANDIDATES) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val matchedPkg = installed.firstOrNull { app ->
            val pkgLower = app.packageName.lowercase(Locale.US)
            val labelLower = runCatching { pm.getApplicationLabel(app)?.toString().orEmpty() }
                .getOrDefault("")
                .lowercase(Locale.US)
            "oneosavmapp" in pkgLower ||
                "oneosavmapp" in labelLower ||
                "carlinx.avm" in pkgLower ||
                pkgLower.endsWith(".avm") ||
                "avmapp" in pkgLower
        }?.packageName

        if (matchedPkg != null) {
            pm.getLaunchIntentForPackage(matchedPkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                    return true
                }
            }
            val pkgInfo = runCatching {
                pm.getPackageInfo(matchedPkg, android.content.pm.PackageManager.GET_ACTIVITIES)
            }.getOrNull()
            val exportedAct = pkgInfo?.activities?.firstOrNull { it.exported }
            if (exportedAct != null) {
                val explicit = Intent().apply {
                    component = ComponentName(matchedPkg, exportedAct.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (runCatching { context.startActivity(explicit); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        for (action in AVM_ACTION_CANDIDATES) {
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (intent.resolveActivity(pm) != null) {
                if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        android.util.Log.w(CAPSULE_LOG_TAG, "No launchable original 360 AVM app found")
        return false
    }
}
