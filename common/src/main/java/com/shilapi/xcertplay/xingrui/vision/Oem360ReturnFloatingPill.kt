package com.shilapi.xcertplay.xingrui.vision

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.xingrui.cockpit.XingruiCockpitCoordinator
import com.shilapi.xcertplay.xingrui.core.CarReturnCoordinator

/**
 * 切往原车 360 (`OneOSAvmApp` / `cn.carlinx.avm`) 期间的系统级一键返回悬浮胶囊：
 * 1) 解决从 CarPlay 点击「原厂 3D」后，需要连点「返回桌面 -> CarPlay -> 下拉 -> 360」多步才能切回对比的痛点；
 * 2) 依托 `android.uid.system` 系统签名权限在屏幕左侧安全区挂载极简 iOS 27 烟熏磨砂胶囊（`◀ 返回 CarPlay 360`），
 *    点按 1 次即同步关闭原车 360 并携带 `EXTRA_REOPEN_LIVE_360` 直回 CarPlay 全景 360（或 CarPlay 主投屏页）；
 * 3) 严守零耗电与零残留红线：回到 `CarPlayHostActivity.onResume`、原车 360 关闭、`STRMODE <=100ms` 熄火或 90 秒超时均无条件销毁。
 */
object Oem360ReturnFloatingPill {
    const val EXTRA_REOPEN_LIVE_360 = "com.xili.xingrui.carplay.EXTRA_REOPEN_LIVE_360"
    private const val AUTO_DISMISS_TIMEOUT_MS = 90_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mountedView: View? = null
    private var mountedWm: WindowManager? = null
    @Volatile var pendingReopenLive360: Boolean = false
        private set

    private val autoDismissRunnable = Runnable {
        dismiss()
    }

    init {
        CarReturnCoordinator.registerHook("oem-360-return-pill", order = 5) {
            dismiss()
        }
    }

    /** 显示悬浮一键切回胶囊；若非系统悬浮权限环境则优雅静默跳过绝不崩溃。 */
    fun show(
        context: Context,
        reopenLive360OnReturn: Boolean,
    ) {
        pendingReopenLive360 = reopenLive360OnReturn
        val appCtx = context.applicationContext
        runOnMain {
            dismissInternal()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                !runCatching { Settings.canDrawOverlays(appCtx) }.getOrDefault(false) &&
                android.os.Process.myUid() != android.os.Process.SYSTEM_UID
            ) {
                return@runOnMain
            }
            val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@runOnMain
            val dm = appCtx.resources.displayMetrics
            fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, dm).toInt()

            val bg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999f).toFloat()
                setColor(Color.argb(218, 26, 28, 34))
                setStroke(dp(1.2f).coerceAtLeast(1), Color.argb(115, 255, 255, 255))
            }

            val dot = View(appCtx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.rgb(48, 209, 88))
                }
                layoutParams = LinearLayout.LayoutParams(dp(10f), dp(10f)).apply {
                    rightMargin = dp(10f)
                }
            }

            val label = TextView(appCtx).apply {
                text = if (reopenLive360OnReturn) "◀ 返回 CarPlay 360" else "◀ 返回 CarPlay"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                isSingleLine = true
            }

            val pill = LinearLayout(appCtx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = bg
                setPadding(dp(20f), dp(13f), dp(22f), dp(13f))
                elevation = dp(12f).toFloat()
                addView(dot)
                addView(label)
                setOnClickListener {
                    val reopen = pendingReopenLive360
                    dismissInternal()
                    runCatching { XingruiCockpitCoordinator.closeOemFullscreen360IfOpenedByApp(appCtx) }
                    bringCarPlayToFront(appCtx, reopenLive360 = reopen)
                }
            }

            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(24f)
                y = dp(28f)
            }

            runCatching {
                wm.addView(pill, lp)
                mountedView = pill
                mountedWm = wm
                mainHandler.removeCallbacks(autoDismissRunnable)
                mainHandler.postDelayed(autoDismissRunnable, AUTO_DISMISS_TIMEOUT_MS)
            }
        }
    }

    /** 原车 360 主动退出（如车主点击了原车 360 自带的关闭按钮）时自动销毁胶囊并切回 CarPlay。 */
    fun onOem360ExitedNaturally(context: Context) {
        val hadPill = mountedView != null || pendingReopenLive360
        val reopen = pendingReopenLive360
        dismiss()
        if (hadPill) {
            bringCarPlayToFront(context.applicationContext, reopenLive360 = reopen)
        }
    }

    fun dismiss() {
        pendingReopenLive360 = false
        runOnMain { dismissInternal() }
    }

    fun bringCarPlayToFront(context: Context, reopenLive360: Boolean = false) {
        pendingReopenLive360 = false
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, CarPlayHostActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
            if (reopenLive360) {
                putExtra(EXTRA_REOPEN_LIVE_360, true)
            }
        }
        runCatching { appCtx.startActivity(intent) }
    }

    private fun dismissInternal() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        val view = mountedView
        val wm = mountedWm
        mountedView = null
        mountedWm = null
        if (view != null && wm != null) {
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() === Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
