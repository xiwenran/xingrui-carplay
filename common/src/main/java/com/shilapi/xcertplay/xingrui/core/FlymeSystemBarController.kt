package com.shilapi.xcertplay.xingrui.core

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.view.Window
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Flyme Auto / 亿咖通 E02 车机系统顶底栏沉浸与零遮挡几何协调器：
 * 1) 零全局屏蔽铁律：严禁通过 uid 1000 调用 StatusBarManager.disable(DISABLE_SEARCH / HOME / BACK / RECENT / EXPAND)，
 *    避免触发车机 SystemUI / 语音交互框架禁用原车「你好吉利」唤醒与语音浮窗；仅保留窗口级 Flyme 沉浸标志，
 *    并在进入/退出时幂等下发一次 StatusBarManager.disable(0) 清除旧版可能残留的全局屏蔽位；
 * 2) 零遮挡几何兜底（修复 IMG_6357 左下角 CarPlay Home 键被未收起底栏盖住半截的问题）：
 *    - 若系统成功收起底栏（Display.getSize 可用高度已扩展至物理高度，或视图本身已被裁剪在可用高度内），bottomPad = 0；
 *    - 若固件硬锁底栏（Display.getRealSize=1080 而 Display.getSize=968，且容器视图高度被 LAYOUT_HIDE_NAVIGATION 撑到 1080），
 *      精准返回被底栏物理遮挡的 112px 差值，确保 CarPlay 画布 100% 贴合在底栏正上方零裁切。
 */
object FlymeSystemBarController {
    // Android StatusBarManager 清零掩码（绝不下发 DISABLE_SEARCH 等全局屏蔽位，保护「你好吉利」原车语音）
    internal const val STATUS_BAR_DISABLE_NONE = 0x00000000
    internal const val STATUS_BAR_DISABLE_EXPAND = 0x00010000
    internal const val STATUS_BAR_DISABLE_HOME = 0x00200000
    internal const val STATUS_BAR_DISABLE_BACK = 0x00400000
    internal const val STATUS_BAR_DISABLE_RECENT = 0x01000000
    internal const val STATUS_BAR_DISABLE_SEARCH = 0x02000000

    private const val MIN_PERSISTENT_DOCK_DELTA_PX = 56

    private val clearedLegacyDisableMask = AtomicBoolean(false)

    /**
     * 纯 JVM 可测全局状态栏禁用掩码决策：
     * 任何顶底栏组合一律返回 STATUS_BAR_DISABLE_NONE（0），永不屏蔽系统语音助手（DISABLE_SEARCH）与全局手势。
     */
    fun resolveStatusBarDisableMask(
        hideTopBar: Boolean,
        hideBottomBar: Boolean,
    ): Int = STATUS_BAR_DISABLE_NONE

    fun bindReturnHook(appContext: Context, hookId: String = "flyme-system-bar", order: Int = 15) {
        val ctx = appContext.applicationContext
        CarReturnCoordinator.registerHook(id = hookId, order = order) {
            restoreSystemBars(ctx)
        }
    }

    /** 前台窗口获焦时仅应用窗口级 Flyme 沉浸标志，并在首帧幂等清零任何旧版残留的全局 StatusBar 禁用位。 */
    fun applyImmersiveSystemBars(
        activity: Activity,
        hideTopBar: Boolean,
        hideBottomBar: Boolean,
    ) {
        applyFlymeWindowImmersiveFlags(activity.window, hideTopBar || hideBottomBar)
        val mask = resolveStatusBarDisableMask(hideTopBar = hideTopBar, hideBottomBar = hideBottomBar)
        if (clearedLegacyDisableMask.compareAndSet(false, true) || mask != STATUS_BAR_DISABLE_NONE) {
            invokeStatusBarDisable(activity.applicationContext, mask)
        }
    }

    /** 窗口失焦、退后台、STRMODE 熄火或一键退出时幂等确保全局状态栏/语音掩码为 0。 */
    fun restoreSystemBars(context: Context) {
        clearedLegacyDisableMask.set(true)
        invokeStatusBarDisable(context.applicationContext, STATUS_BAR_DISABLE_NONE)
    }

    /**
     * 纯 JVM 可测底部留白防遮挡几何决策：
     * @param hideBottomBar 用户是否开启隐藏底栏（满屏模式）
     * @param isDesktopEmulator 是否为桌面模拟器（模拟器无 Flyme 顽固底栏，直接 0 留白满屏）
     * @param insetBottomPx WindowInsets 上报的系统导航栏底部 inset
     * @param viewHeightPx 当前承载容器布局后的高度（0 表示首次尚未完成 measure，先退回 inset 估算）
     * @param displayRealHeightPx 物理屏幕总高度（25 款星瑞为 1080，23 款星瑞为 720）
     * @param displayUsableHeightPx WMS 扣除常驻系统 Dock 后的当前可用高度（25 款底栏在位时为 968，底栏收起后为 1080）
     */
    fun computeEffectiveBottomPadding(
        hideBottomBar: Boolean,
        isDesktopEmulator: Boolean,
        insetBottomPx: Int,
        viewHeightPx: Int,
        displayRealHeightPx: Int,
        displayUsableHeightPx: Int,
    ): Int {
        val safeInset = insetBottomPx.coerceAtLeast(0)
        if (!hideBottomBar) {
            return safeInset
        }
        if (isDesktopEmulator) {
            return 0
        }
        if (displayRealHeightPx <= 0 || displayUsableHeightPx <= 0) {
            return 0
        }
        val persistentDockHeight = (displayRealHeightPx - displayUsableHeightPx).coerceAtLeast(0)
        if (persistentDockHeight < MIN_PERSISTENT_DOCK_DELTA_PX) {
            // 底栏已真正收起（可用高度已铺满物理高度）：0 留白实现 1920x1080 真全屏
            return 0
        }
        // 底栏仍常驻占高（如 1080 - 968 = 112px）：
        // 若容器被 LAYOUT_HIDE_NAVIGATION 撑到了 > 968（例如 1080），补齐重叠差值防止左下角 CarPlay Home 键被底栏切掉半截；
        // 若容器本身已被 WMS 限制在 <= 968，则重叠为 0，无需重复加 padding。
        return if (viewHeightPx > 0) {
            (viewHeightPx - displayUsableHeightPx).coerceIn(0, persistentDockHeight)
        } else {
            safeInset.takeIf { it > 0 } ?: persistentDockHeight
        }
    }

    /** 读取当前窗口所在屏幕的 (realHeightPx, usableHeightPx)。 */
    @Suppress("DEPRECATION")
    fun readDisplayHeights(window: Window): Pair<Int, Int> {
        val display = window.windowManager?.defaultDisplay ?: return 0 to 0
        val real = Point()
        val usable = Point()
        runCatching { display.getRealSize(real) }
        runCatching { display.getSize(usable) }
        return real.y to usable.y
    }

    @SuppressLint("WrongConstant")
    private fun invokeStatusBarDisable(context: Context, mask: Int): Boolean = runCatching {
        val sbm = context.getSystemService("statusbar") ?: return false
        val disableMethod = sbm.javaClass.methods.firstOrNull {
            it.name == "disable" && it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: return false
        disableMethod.isAccessible = true
        disableMethod.invoke(sbm, mask)
        true
    }.getOrDefault(false)

    private fun applyFlymeWindowImmersiveFlags(window: Window?, enabled: Boolean) {
        if (window == null) return
        runCatching {
            val lp = window.attributes ?: return
            val field = lp.javaClass.fields.firstOrNull { it.name == "meizuFlags" }
                ?: lp.javaClass.declaredFields.firstOrNull { it.name == "meizuFlags" }
                ?: return
            field.isAccessible = true
            val current = field.getInt(lp)
            // Flyme 沉浸式导航栏隐藏扩展位 (MEIZU_FLAG_IMMERSIVE / HIDE_NAVIGATION_BAR)
            val flymeBit = 0x00000200
            val next = if (enabled) (current or flymeBit) else (current and flymeBit.inv())
            if (next != current) {
                field.setInt(lp, next)
                window.attributes = lp
            }
        }
    }
}
