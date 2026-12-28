package com.shilapi.xcertplay.xingrui.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.shilapi.xcertplay.xingrui.core.LogSanitizer
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * 车机屏幕人工确认后的 APK 安装执行器：
 * 1) 优先走标准 PackageInstaller.Session 提交，并注册显式 BroadcastReceiver 闭环处理
 *    STATUS_PENDING_USER_ACTION（拉起系统确认界面 EXTRA_INTENT）与安装结果回执；
 * 2) 兼容 API 28 与 targetSdk 37 的 PendingIntent 可变性要求（API 31+ 使用 FLAG_MUTABLE + 显式包名）；
 * 3) 若 PackageInstaller 不可用则降级至 FileProvider(lan_updates/) + ACTION_VIEW，且绝不提前删除 APK。
 */
object LanApkInstaller {
    private const val ACTION_INSTALL_RESULT = "com.xili.xingrui.carplay.ACTION_LAN_INSTALL_RESULT"

    sealed class InstallOutcome {
        data class SessionCommitted(val sessionId: Int) : InstallOutcome()
        data object FallbackInstallerLaunched : InstallOutcome()
        data object NeedsInstallPermission : InstallOutcome()
        data class Failed(val message: String) : InstallOutcome()
    }

    fun hasPrivilegedInstallGrant(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        return android.os.Process.myUid() == android.os.Process.SYSTEM_UID ||
            ContextCompat.checkSelfPermission(
                appContext,
                "android.permission.INSTALL_PACKAGES",
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    internal fun needsUnknownSourcesPermission(
        sdkInt: Int,
        hasPrivilegedGrant: Boolean,
        canRequestPackageInstalls: Boolean,
    ): Boolean = !hasPrivilegedGrant &&
        sdkInt >= Build.VERSION_CODES.O &&
        !canRequestPackageInstalls

    fun needsUnknownSourcesPermission(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        if (hasPrivilegedInstallGrant(appContext)) return false
        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
        return needsUnknownSourcesPermission(
            sdkInt = Build.VERSION.SDK_INT,
            hasPrivilegedGrant = false,
            canRequestPackageInstalls = canInstall,
        )
    }

    fun installConfirmedApk(
        context: Context,
        apkFile: File,
        onAsyncResult: (ok: Boolean, message: String) -> Unit = { _, _ -> },
    ): InstallOutcome {
        if (!apkFile.isFile || !apkFile.canRead()) {
            return InstallOutcome.Failed("待安装 APK 文件不存在或不可读")
        }
        val appContext = context.applicationContext
        if (needsUnknownSourcesPermission(appContext)) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appContext.startActivity(permIntent) }
            return InstallOutcome.NeedsInstallPermission
        }

        // 优先走 PackageInstaller.Session API，并闭环接收 STATUS_PENDING_USER_ACTION / SUCCESS / FAILURE
        val sessionOutcome = runCatching {
            val installer = appContext.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(appContext.packageName)
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            try {
                FileInputStream(apkFile).use { input ->
                    session.openWrite("xingrui_lan_update.apk", 0, apkFile.length()).use { out ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                        session.fsync(out)
                    }
                }
                val action = "$ACTION_INSTALL_RESULT.${UUID.randomUUID()}"
                registerOneShotStatusReceiver(appContext, action, onAsyncResult)
                val pendingIntent = buildSessionCallbackPendingIntent(appContext, sessionId, action)
                // 提交覆写安装前写入 3 分钟自动重开标志，安装完毕由 SelfUpdateRestartReceiver 自动拉起新版
                SelfUpdateRestartReceiver.markPendingAutoRelaunch(appContext)
                session.commit(pendingIntent.intentSender)
                InstallOutcome.SessionCommitted(sessionId)
            } catch (t: Throwable) {
                SelfUpdateRestartReceiver.clearPendingAutoRelaunch(appContext)
                runCatching { session.abandon() }
                throw t
            } finally {
                runCatching { session.close() }
            }
        }

        if (sessionOutcome.isSuccess) {
            return sessionOutcome.getOrThrow()
        }

        // 降级：FileProvider(lan_updates/) + ACTION_VIEW 系统安装器（严禁在此提前删 APK）
        return runCatching {
            val authority = "${appContext.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(appContext, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            SelfUpdateRestartReceiver.markPendingAutoRelaunch(appContext)
            appContext.startActivity(intent)
            InstallOutcome.FallbackInstallerLaunched
        }.getOrElse { err ->
            SelfUpdateRestartReceiver.clearPendingAutoRelaunch(appContext)
            InstallOutcome.Failed("无法启动安装器：${LogSanitizer.sanitize(err.message)}")
        }
    }

    /**
     * PackageInstaller.Session.commit 需要系统往 PendingIntent 写入 EXTRA_STATUS / EXTRA_INTENT，
     * 因此必须可变（API 31+ 显式传 FLAG_MUTABLE，API 28 传 0），并通过 setPackage 锁定仅本应用接收。
     */
    @SuppressLint("UnspecifiedImmutableFlag", "MutableImplicitPendingIntent")
    private fun buildSessionCallbackPendingIntent(
        appContext: Context,
        sessionId: Int,
        action: String,
    ): PendingIntent {
        val callbackIntent = Intent(action).setPackage(appContext.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, flags)
    }

    private fun registerOneShotStatusReceiver(
        appContext: Context,
        action: String,
        onAsyncResult: (ok: Boolean, message: String) -> Unit,
    ) {
        val filter = IntentFilter(action)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val confirmIntent = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        if (confirmIntent != null) {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { appContext.startActivity(confirmIntent) }
                                .onFailure { err ->
                                    SelfUpdateRestartReceiver.clearPendingAutoRelaunch(appContext)
                                    runCatching { appContext.unregisterReceiver(this) }
                                    onAsyncResult(false, "拉起系统确认失败：${LogSanitizer.sanitize(err.message)}")
                                }
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> {
                        runCatching { appContext.unregisterReceiver(this) }
                        onAsyncResult(true, "安装成功")
                    }
                    else -> {
                        SelfUpdateRestartReceiver.clearPendingAutoRelaunch(appContext)
                        runCatching { appContext.unregisterReceiver(this) }
                        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                            ?: "安装被取消或失败（状态码 $status）"
                        onAsyncResult(false, LogSanitizer.sanitize(msg))
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }
}
