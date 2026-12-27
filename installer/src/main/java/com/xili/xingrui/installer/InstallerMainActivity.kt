package com.xili.xingrui.installer

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 《星瑞安装助手》纯白苹果液态玻璃单页向导（零第三方肥胖依赖，APK 体积 < 80KB）：
 * - 自动识别 U 盘最新星瑞 CarPlay 安装包与 mfi 凭证就绪态，全屏唯一主按钮一键静默安装并启动；
 * - 底部折叠「维护与无线调试」：支持安全清理白名单内的旧版第三方测试包、临时开关 5555 无线调试（熄火自动关闭）。
 */
class InstallerMainActivity : Activity() {

    private lateinit var badgeStatusView: TextView
    private lateinit var apkRowValueView: TextView
    private lateinit var mfiRowValueView: TextView
    private lateinit var installedRowValueView: TextView
    private lateinit var feedbackBannerView: TextView
    private lateinit var primaryActionBtn: TextView
    private lateinit var secondaryLaunchBtn: TextView
    private lateinit var advancedContainer: LinearLayout
    private lateinit var advancedToggleBtn: TextView
    private lateinit var legacyCleanRow: LinearLayout
    private lateinit var legacyCleanTitleView: TextView
    private lateinit var legacyCleanBtn: TextView
    private lateinit var adbStatusValueView: TextView
    private lateinit var adbToggleBtn: TextView

    private var latestSnapshot: UsbPackageScanner.ScanSnapshot? = null
    private var busyInstalling = false
    private var advancedExpanded = false

    private val mediaMountReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshAllAsync()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureImmersiveLightWindow()
        setContentView(buildLiquidGlassLayout())
        registerUsbMountReceiver()
        refreshAllAsync()
    }

    override fun onResume() {
        super.onResume()
        refreshAllAsync()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(mediaMountReceiver) }
        super.onDestroy()
    }

    private fun configureImmersiveLightWindow() {
        window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                )
        }
    }

    private fun registerUsbMountReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        runCatching { registerReceiver(mediaMountReceiver, filter) }
    }

    private fun buildLiquidGlassLayout(): View {
        val rootBg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor("#DCE8FA"),
                Color.parseColor("#EDF3FC"),
                Color.parseColor("#F7F9FE"),
            ),
        )
        val root = FrameLayout(this).apply {
            background = rootBg
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val centerWrap = FrameLayout(this).apply {
            setPadding(dp(48), dp(36), dp(48), dp(36))
        }

        // 居中纯白高瓷感液态玻璃主卡片
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#F5FAFCFF"),
                strokeColor = Color.parseColor("#FFFFFFFF"),
                strokePx = dp(2),
                radiusPx = dpF(34f),
            )
            elevation = dpF(18f)
            setPadding(dp(40), dp(34), dp(40), dp(34))
        }
        val cardParams = FrameLayout.LayoutParams(dp(980), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        }

        // 1) 顶部标题行 + 右侧状态胶囊与刷新键
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleText = TextView(this).apply {
            text = "星瑞安装助手"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        titleCol.addView(titleText)
        headerRow.addView(titleCol)

        badgeStatusView = TextView(this).apply {
            text = "正在检测 U 盘…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(Color.parseColor("#007AFF"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#14007AFF"),
                strokeColor = Color.parseColor("#26007AFF"),
                strokePx = dp(1),
                radiusPx = dpF(999f),
            )
            setPadding(dp(18), dp(9), dp(18), dp(9))
        }
        headerRow.addView(badgeStatusView)

        val refreshBtn = TextView(this).apply {
            text = "刷新"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#FFFFFFFF"),
                strokeColor = Color.parseColor("#180F172A"),
                strokePx = dp(1),
                radiusPx = dpF(999f),
            )
            setPadding(dp(22), dp(10), dp(22), dp(10))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = dp(12)
            layoutParams = lp
            setOnClickListener { if (!busyInstalling) refreshAllAsync() }
        }
        headerRow.addView(refreshBtn)
        card.addView(headerRow)

        // 2) 三行状态核对组卡（纯白内嵌胶囊组）
        val infoGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#FFFFFFFF"),
                strokeColor = Color.parseColor("#140F172A"),
                strokePx = dp(1),
                radiusPx = dpF(24f),
            )
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(24)
            layoutParams = lp
            setPadding(dp(26), dp(10), dp(26), dp(10))
        }
        apkRowValueView = addStatusRow(infoGroup, "U 盘星瑞安装包", "检测中…", showDivider = true)
        mfiRowValueView = addStatusRow(infoGroup, "无线互联凭证 (mfi)", "检测中…", showDivider = true)
        installedRowValueView = addStatusRow(infoGroup, "车机当前版本", "检测中…", showDivider = false)
        card.addView(infoGroup)

        // 3) 安装进度或结果提示横幅（平时隐藏，有消息时清晰展示）
        feedbackBannerView = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            setTextColor(Color.parseColor("#007AFF"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#14007AFF"),
                strokeColor = Color.parseColor("#24007AFF"),
                strokePx = dp(1),
                radiusPx = dpF(18f),
            )
            setPadding(dp(22), dp(14), dp(22), dp(14))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(18)
            layoutParams = lp
        }
        card.addView(feedbackBannerView)

        // 4) 核心一键主按钮行
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(24)
            layoutParams = lp
        }

        primaryActionBtn = TextView(this).apply {
            text = "一键安装星瑞 CarPlay"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#007AFF"),
                strokeColor = Color.parseColor("#33FFFFFF"),
                strokePx = dp(1),
                radiusPx = dpF(22f),
            )
            elevation = dpF(6f)
            layoutParams = LinearLayout.LayoutParams(0, dp(72), 1f)
            setOnClickListener { onPrimaryButtonClicked() }
        }
        actionRow.addView(primaryActionBtn)

        secondaryLaunchBtn = TextView(this).apply {
            text = "打开星瑞 CarPlay"
            visibility = View.GONE
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#FFFFFFFF"),
                strokeColor = Color.parseColor("#1F0F172A"),
                strokePx = dp(1),
                radiusPx = dpF(22f),
            )
            val lp = LinearLayout.LayoutParams(dp(260), dp(72))
            lp.leftMargin = dp(16)
            layoutParams = lp
            setOnClickListener { launchInstalledCarPlay() }
        }
        actionRow.addView(secondaryLaunchBtn)
        card.addView(actionRow)

        // 5) 底部折叠维护与无线调试区（默认收起，界面极致清爽）
        val footerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(20)
            layoutParams = lp
        }
        advancedToggleBtn = TextView(this).apply {
            text = "维护与无线调试 ▾"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(Color.parseColor("#6C6C70"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(8), dp(8), dp(16), dp(8))
            setOnClickListener {
                advancedExpanded = !advancedExpanded
                advancedContainer.visibility = if (advancedExpanded) View.VISIBLE else View.GONE
                advancedToggleBtn.text = if (advancedExpanded) "收起维护选项 ▴" else "维护与无线调试 ▾"
            }
        }
        footerBar.addView(advancedToggleBtn)
        card.addView(footerBar)

        advancedContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#EBF4F7FC"),
                strokeColor = Color.parseColor("#140F172A"),
                strokePx = dp(1),
                radiusPx = dpF(22f),
            )
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(10)
            layoutParams = lp
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }

        // 5.1 旧版第三方测试包白名单清理行（仅检测到白名单旧包时可见）
        legacyCleanRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, dp(12))
        }
        legacyCleanTitleView = TextView(this).apply {
            text = "检测到旧版第三方 CarPlay 测试包"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            setTextColor(Color.parseColor("#1C1C1E"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        legacyCleanBtn = TextView(this).apply {
            text = "清理旧包"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(Color.parseColor("#FF3B30"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#FFFFFFFF"),
                strokeColor = Color.parseColor("#33FF3B30"),
                strokePx = dp(1),
                radiusPx = dpF(999f),
            )
            setPadding(dp(20), dp(9), dp(20), dp(9))
            setOnClickListener { onCleanLegacyClicked() }
        }
        legacyCleanRow.addView(legacyCleanTitleView)
        legacyCleanRow.addView(legacyCleanBtn)
        advancedContainer.addView(legacyCleanRow)

        // 5.2 临时无线调试（WiFi ADB 5555）行
        val adbRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val adbTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val adbTitle = TextView(this).apply {
            text = "无线调试端口 (WiFi ADB)"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        adbStatusValueView = TextView(this).apply {
            text = "默认已关闭"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setTextColor(Color.parseColor("#6C6C70"))
        }
        adbTextCol.addView(adbTitle)
        adbTextCol.addView(adbStatusValueView)
        adbRow.addView(adbTextCol)

        adbToggleBtn = TextView(this).apply {
            text = "临时开启"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = roundedGlassDrawable(
                fillColor = Color.parseColor("#FFFFFFFF"),
                strokeColor = Color.parseColor("#1F0F172A"),
                strokePx = dp(1),
                radiusPx = dpF(999f),
            )
            setPadding(dp(20), dp(9), dp(20), dp(9))
            setOnClickListener {
                val cur = WifiAdbController.queryState(this@InstallerMainActivity)
                val next = WifiAdbController.setEnabled(this@InstallerMainActivity, !cur.enabled)
                bindAdbState(next)
            }
        }
        adbRow.addView(adbToggleBtn)
        advancedContainer.addView(adbRow)
        card.addView(advancedContainer)

        centerWrap.addView(card, cardParams)
        scroll.addView(centerWrap)
        root.addView(scroll)
        return root
    }

    private fun addStatusRow(
        parent: LinearLayout,
        label: String,
        initialValue: String,
        showDivider: Boolean,
    ): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(15), 0, dp(15))
        }
        val labelView = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.parseColor("#1C1C1E"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueView = TextView(this).apply {
            text = initialValue
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(Color.parseColor("#6C6C70"))
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(labelView)
        row.addView(valueView)
        parent.addView(row)
        if (showDivider) {
            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#120F172A"))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            }
            parent.addView(divider)
        }
        return valueView
    }

    private fun refreshAllAsync() {
        val adbState = WifiAdbController.queryState(this)
        bindAdbState(adbState)
        Thread(
            {
                val snap = UsbPackageScanner.scan(this)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        latestSnapshot = snap
                        bindSnapshot(snap)
                    }
                }
            },
            "xingrui-usb-scan",
        ).start()
    }

    private fun bindAdbState(state: WifiAdbController.AdbState) {
        adbStatusValueView.text = state.statusText
        if (state.enabled) {
            adbStatusValueView.setTextColor(Color.parseColor("#007AFF"))
            adbToggleBtn.text = "关闭端口"
            adbToggleBtn.setTextColor(Color.parseColor("#FF3B30"))
        } else {
            adbStatusValueView.setTextColor(Color.parseColor("#6C6C70"))
            adbToggleBtn.text = "临时开启"
            adbToggleBtn.setTextColor(Color.parseColor("#1C1C1E"))
        }
    }

    private fun bindSnapshot(snap: UsbPackageScanner.ScanSnapshot) {
        val apk = snap.bestApk
        val installedVer = snap.installedCarPlayVersionName
        val installedCode = snap.installedCarPlayVersionCode

        if (snap.usbMounted && apk != null) {
            badgeStatusView.text = "U 盘已就绪"
            badgeStatusView.setTextColor(Color.parseColor("#248A3D"))
            badgeStatusView.background = roundedGlassDrawable(
                fillColor = Color.parseColor("#1A34C759"),
                strokeColor = Color.parseColor("#3834C759"),
                strokePx = dp(1),
                radiusPx = dpF(999f),
            )
            apkRowValueView.text = "v${apk.versionName}（校验 ${apk.sha256Short}）"
            apkRowValueView.setTextColor(Color.parseColor("#1C1C1E"))
        } else if (snap.usbMounted) {
            badgeStatusView.text = "U 盘未含安装包"
            badgeStatusView.setTextColor(Color.parseColor("#C96A00"))
            apkRowValueView.text = "未找到星瑞 CarPlay 安装包"
            apkRowValueView.setTextColor(Color.parseColor("#8E8E93"))
        } else {
            badgeStatusView.text = "请插入车载 U 盘"
            badgeStatusView.setTextColor(Color.parseColor("#007AFF"))
            apkRowValueView.text = "等待插入主驾侧 U 盘"
            apkRowValueView.setTextColor(Color.parseColor("#8E8E93"))
        }

        if (snap.mfiReadyOnUsb) {
            mfiRowValueView.text = "已就绪（启动后自动绑定）"
            mfiRowValueView.setTextColor(Color.parseColor("#248A3D"))
        } else {
            mfiRowValueView.text = "未检测到 mfi 文件夹"
            mfiRowValueView.setTextColor(Color.parseColor("#8E8E93"))
        }

        if (installedVer != null) {
            installedRowValueView.text = "已安装 v$installedVer"
            installedRowValueView.setTextColor(Color.parseColor("#1C1C1E"))
        } else {
            installedRowValueView.text = "尚未安装"
            installedRowValueView.setTextColor(Color.parseColor("#8E8E93"))
        }

        if (!busyInstalling) {
            when {
                apk != null && (installedCode == null || apk.versionCode > installedCode) -> {
                    primaryActionBtn.isEnabled = true
                    primaryActionBtn.alpha = 1f
                    primaryActionBtn.text = if (installedCode == null) {
                        "一键安装 星瑞 CarPlay v${apk.versionName}"
                    } else {
                        "一键升级至 v${apk.versionName}"
                    }
                    secondaryLaunchBtn.visibility = if (installedVer != null) View.VISIBLE else View.GONE
                }
                apk != null && installedCode != null -> {
                    primaryActionBtn.isEnabled = true
                    primaryActionBtn.alpha = 1f
                    primaryActionBtn.text = "打开 星瑞 CarPlay"
                    secondaryLaunchBtn.visibility = View.VISIBLE
                    secondaryLaunchBtn.text = "重新覆盖安装"
                    secondaryLaunchBtn.setOnClickListener { startInstallCandidate(apk) }
                }
                installedVer != null -> {
                    primaryActionBtn.isEnabled = true
                    primaryActionBtn.alpha = 1f
                    primaryActionBtn.text = "打开 星瑞 CarPlay"
                    secondaryLaunchBtn.visibility = View.GONE
                }
                else -> {
                    primaryActionBtn.isEnabled = false
                    primaryActionBtn.alpha = 0.5f
                    primaryActionBtn.text = "请插入包含安装包的 U 盘"
                    secondaryLaunchBtn.visibility = View.GONE
                }
            }
        }

        val firstLegacy = snap.removableLegacyPackages.firstOrNull()
        if (firstLegacy != null) {
            legacyCleanRow.visibility = View.VISIBLE
            legacyCleanTitleView.text = "可清理旧测试包：${firstLegacy.label} (${firstLegacy.versionName})"
        } else {
            legacyCleanRow.visibility = View.GONE
        }
    }

    private fun onPrimaryButtonClicked() {
        if (busyInstalling) return
        val snap = latestSnapshot
        val apk = snap?.bestApk
        val installedCode = snap?.installedCarPlayVersionCode
        if (apk != null && (installedCode == null || apk.versionCode > installedCode)) {
            startInstallCandidate(apk)
        } else if (installedCode != null) {
            launchInstalledCarPlay()
        }
    }

    private fun startInstallCandidate(apk: InstallerPolicy.ApkCandidate) {
        if (busyInstalling) return
        busyInstalling = true
        primaryActionBtn.isEnabled = false
        primaryActionBtn.alpha = 0.65f
        primaryActionBtn.text = "正在静默安装 v${apk.versionName}…"
        showFeedback("正在写入并校验星瑞 CarPlay v${apk.versionName}，请勿拔出 U 盘…", isError = false)

        SystemApkInstaller.installApk(this, apk) { ok, message ->
            busyInstalling = false
            if (ok) {
                showFeedback("v${apk.versionName} 安装成功！点击下方按钮即可打开自动导入凭证并连接 iPhone。", isError = false)
                secondaryLaunchBtn.setOnClickListener { launchInstalledCarPlay() }
            } else {
                showFeedback("安装未完成：$message", isError = true)
            }
            refreshAllAsync()
        }
    }

    private fun onCleanLegacyClicked() {
        val target = latestSnapshot?.removableLegacyPackages?.firstOrNull() ?: return
        legacyCleanBtn.isEnabled = false
        SystemApkInstaller.uninstallAllowedLegacyPackage(this, target.packageName) { ok, msg ->
            legacyCleanBtn.isEnabled = true
            if (ok) {
                showFeedback("已清理旧版测试包：${target.label}", isError = false)
            } else {
                showFeedback("清理未完成：$msg", isError = true)
            }
            refreshAllAsync()
        }
    }

    private fun launchInstalledCarPlay() {
        val launchIntent = packageManager.getLaunchIntentForPackage(InstallerPolicy.TARGET_CARPLAY_PACKAGE)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val launched = runCatching {
                startActivity(launchIntent)
                true
            }.getOrDefault(false)
            if (launched) {
                // 启动主程序后立即移除安装助手自身任务栈，彻底消除 Flyme Auto 底栏「回到星瑞安装助手」返回胶囊
                runCatching { finishAndRemoveTask() }.onFailure { finish() }
            }
        } else {
            showFeedback("尚未检测到已安装的星瑞 CarPlay，请先点击一键安装", isError = true)
        }
    }

    private fun showFeedback(text: String, isError: Boolean) {
        feedbackBannerView.visibility = View.VISIBLE
        feedbackBannerView.text = text
        if (isError) {
            feedbackBannerView.setTextColor(Color.parseColor("#D70015"))
            feedbackBannerView.background = roundedGlassDrawable(
                fillColor = Color.parseColor("#14FF3B30"),
                strokeColor = Color.parseColor("#2EFF3B30"),
                strokePx = dp(1),
                radiusPx = dpF(18f),
            )
        } else {
            feedbackBannerView.setTextColor(Color.parseColor("#007AFF"))
            feedbackBannerView.background = roundedGlassDrawable(
                fillColor = Color.parseColor("#14007AFF"),
                strokeColor = Color.parseColor("#24007AFF"),
                strokePx = dp(1),
                radiusPx = dpF(18f),
            )
        }
    }

    private fun roundedGlassDrawable(
        fillColor: Int,
        strokeColor: Int,
        strokePx: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        setStroke(strokePx, strokeColor)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    private fun dpF(value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics,
        )
}
