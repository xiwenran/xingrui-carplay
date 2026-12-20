package com.shilapi.xcertplay.xingrui

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.ui.components.LvIcon
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * 投屏页角落苹果风半透明液态玻璃微胶囊与快捷面板（严守 E02 Android 9 零实时模糊红线）：
 * - 3 秒无操作自动淡化至 35% 透明度，不遮挡 CarPlay 导航与 Dock；
 * - 点击呼出快捷面板：进设置 / 回原车桌面 / 一键拉起原车 360 / 彻底退出归还原车。
 */
@Composable
fun XingruiQuickCapsuleOverlay(
    onOpenSettings: () -> Unit,
    onReturnCarHome: () -> Unit,
    onLaunchCar360: () -> Unit,
    onRequestRestoreExit: () -> Unit,
    modifier: Modifier = Modifier,
    summaryText: String? = null,
    onOpenClimateDrawer: (() -> Unit)? = null,
) {
    ProvideXingruiDensity {
        var panelOpen by remember { mutableStateOf(false) }
        var dimmed by remember { mutableStateOf(false) }
        var lastInteractionAt by remember { mutableLongStateOf(System.currentTimeMillis()) }

        LaunchedEffect(panelOpen, lastInteractionAt) {
            if (panelOpen) {
                dimmed = false
            } else {
                dimmed = false
                delay(CAPSULE_DIM_DELAY_MS)
                dimmed = true
            }
        }

        val capsuleAlpha by animateFloatAsState(
            targetValue = if (!panelOpen && dimmed) CAPSULE_IDLE_ALPHA else 0.94f,
            animationSpec = tween(durationMillis = 260),
            label = "xingrui-capsule-alpha",
        )

        Box(modifier = modifier.fillMaxSize()) {
            // 面板展开时铺一层透明点按收起区（不展开时零遮挡，触摸完整穿透到底层 CarPlay Surface）
            if (panelOpen) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x3D000000))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            panelOpen = false
                            lastInteractionAt = System.currentTimeMillis()
                        },
                )
            }

            // 1) 右侧边缘居中苹果分屏风「液态玻璃侧滑车控拉手」（支持单击或向左滑直接拉开舒适车控抽屉）
            if (onOpenClimateDrawer != null) {
                var dragAccumX by remember { mutableStateOf(0f) }
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .graphicsLayer { alpha = capsuleAlpha }
                        .clip(RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color(0xD91A2230),
                                    Color(0xEB10151F),
                                ),
                            ),
                        )
                        .border(
                            width = 1.dp,
                            color = Color(0x665AC8FA),
                            shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                        )
                        .pointerInput(onOpenClimateDrawer) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragAccumX = 0f },
                                onHorizontalDrag = { _, dragAmount ->
                                    dragAccumX += dragAmount
                                    if (dragAccumX < -28f) {
                                        dragAccumX = 0f
                                        lastInteractionAt = System.currentTimeMillis()
                                        onOpenClimateDrawer()
                                    }
                                },
                            )
                        }
                        .clickable {
                            lastInteractionAt = System.currentTimeMillis()
                            onOpenClimateDrawer()
                        }
                        .padding(start = 10.dp, end = 7.dp, top = 14.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LvIcon(
                            icon = R.drawable.ic_ms_directions_car,
                            tint = Color(0xFF5AC8FA),
                            size = 18.dp,
                        )
                        Text(
                            text = "车\n控",
                            color = Color(0xFFF5F5F7),
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    // 苹果 iPad Split-View 风发光竖向握把条
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(38.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(Color(0xBF5AC8FA)),
                    )
                }
            }

            // 2) 右上角高辨识度「星瑞车控 · 实时温度模式 + 快捷菜单齿轮」胶囊组
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 12.dp, end = 14.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.graphicsLayer { alpha = capsuleAlpha },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0xD9262C38),
                                        Color(0xE0151922),
                                    ),
                                ),
                            )
                            .border(
                                width = 0.9.dp,
                                color = Color(0x665AC8FA),
                                shape = RoundedCornerShape(999.dp),
                            )
                            .clickable {
                                lastInteractionAt = System.currentTimeMillis()
                                if (onOpenClimateDrawer != null) {
                                    panelOpen = false
                                    onOpenClimateDrawer()
                                } else {
                                    panelOpen = !panelOpen
                                }
                            }
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF5AC8FA)),
                        )
                        Text(
                            text = if (!summaryText.isNullOrBlank()) {
                                "舒适车控 · $summaryText"
                            } else {
                                "舒适车控"
                            },
                            color = Color(0xFFF5F5F7),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }

                    // 独立快捷小菜单圆钮（不打断 CarPlay 即可一键进设置 / 360 / 回原车桌面）
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xD91D222D))
                            .border(0.9.dp, Color(0x52FFFFFF), CircleShape)
                            .clickable {
                                lastInteractionAt = System.currentTimeMillis()
                                panelOpen = !panelOpen
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        LvIcon(
                            icon = if (panelOpen) R.drawable.ic_ms_close else R.drawable.ic_ms_settings,
                            tint = Color(0xFFF5F5F7),
                            size = 18.dp,
                        )
                    }
                }

                if (panelOpen) {
                    Column(
                        modifier = Modifier
                            .widthIn(min = 222.dp, max = 256.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0xF0242832),
                                        Color(0xF5151820),
                                    ),
                                ),
                            )
                            .border(
                                width = 0.9.dp,
                                color = Color(0x47FFFFFF),
                                shape = RoundedCornerShape(22.dp),
                            )
                            .padding(vertical = 8.dp, horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (onOpenClimateDrawer != null) {
                            QuickPanelItem(
                                icon = R.drawable.ic_ms_directions_car,
                                label = "打开全屏舒适车控",
                                tint = Color(0xFF5AC8FA),
                                onClick = {
                                    panelOpen = false
                                    lastInteractionAt = System.currentTimeMillis()
                                    onOpenClimateDrawer()
                                },
                            )
                        }
                        QuickPanelItem(
                            icon = R.drawable.ic_ms_settings,
                            label = "星瑞设置（不断连）",
                            tint = Color(0xFFF5F5F7),
                            onClick = {
                                panelOpen = false
                                lastInteractionAt = System.currentTimeMillis()
                                onOpenSettings()
                            },
                        )
                        QuickPanelItem(
                            icon = R.drawable.ic_ms_crop_free,
                            label = "一键拉起原车 360",
                            tint = Color(0xFF5AC8FA),
                            onClick = {
                                panelOpen = false
                                lastInteractionAt = System.currentTimeMillis()
                                onLaunchCar360()
                            },
                        )
                        QuickPanelItem(
                            icon = R.drawable.ic_ms_directions_car,
                            label = "退回原车桌面（后台播歌）",
                            tint = Color(0xFFF5F5F7),
                            onClick = {
                                panelOpen = false
                                lastInteractionAt = System.currentTimeMillis()
                                onReturnCarHome()
                            },
                        )
                        QuickPanelItem(
                            icon = R.drawable.ic_ms_close,
                            label = "彻底退出归还原车",
                            tint = Color(0xFFFF453A),
                            onClick = {
                                panelOpen = false
                                lastInteractionAt = System.currentTimeMillis()
                                onRequestRestoreExit()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPanelItem(
    icon: Int,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x14FFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LvIcon(icon = icon, tint = tint, size = 18.dp)
        Text(
            text = label,
            color = tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

object CarQuickActions {
    private const val CAPSULE_LOG_TAG = "xingrui-quick"

    /** 原车 360 环视候选包名（优先匹配 OneOSAvmApp 与 cn.carlinx.avm）。 */
    private val AVM_PACKAGE_CANDIDATES = listOf(
        "cn.carlinx.avm",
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

    /** 退回原车桌面（通电期保留 CarPlay 连接与音频，仅切后台）。 */
    fun returnToOriginalCarHome(context: Context): Boolean = runCatching {
        val home = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(home)
        true
    }.getOrDefault(false)

    /**
     * 一键拉起原车 360 全景影像（纯标准 Intent 启动，严禁调用底层写接口）：
     * 1) 按明确包名（cn.carlinx.avm 等）查 Launch Intent 启动；
     * 2) 扫描已安装应用，匹配包名或应用名含 OneOSAvmApp / carlinx.avm / avm 的启动入口；
     * 3) 尝试广播/显式组件拉起。
     */
    @Suppress("DEPRECATION")
    @SuppressLint("QueryPermissionsNeeded")
    fun launchOriginalCar360(context: Context): Boolean {
        val pm = context.packageManager

        // 1. 优先精确候选包名
        for (pkg in AVM_PACKAGE_CANDIDATES) {
            val launch = pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(launch); true }.getOrDefault(false)) {
                    return true
                }
            }
        }

        // 2. 按已安装应用匹配 OneOSAvmApp 或 AVM 相关应用（含 LAUNCHER Activity 或导出主 Activity）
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
            // 部分原厂 360 无 LAUNCHER category，查找其首个 exported Activity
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

        // 3. 回退尝试常见原厂 360 Activity Action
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

private const val CAPSULE_DIM_DELAY_MS = 3_500L
private const val CAPSULE_IDLE_ALPHA = 0.72f
