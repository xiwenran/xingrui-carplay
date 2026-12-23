package com.xili.xingrui.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * 系统级一键静默安装与白名单旧包清理执行器：
 * - 运行于 /system/app/XingruiInstaller.apk (android.uid.system + platform 签名)，点 1 下直接静默完成安装/升级；
 * - 卸载严格执行 InstallerPolicy.canSafelyUninstallLegacyPackage 双重硬锁，物理级拒绝任何系统/原车应用。
 */
object SystemApkInstaller {

    fun installApk(
        context: Context,
        candidate: InstallerPolicy.ApkCandidate,
        onResult: (ok: Boolean, message: String) -> Unit,
    ) {
        val apkFile = File(candidate.absolutePath)
        if (!apkFile.isFile || !apkFile.canRead()) {
            onResult(false, "找不到 U 盘安装包，请确认 U 盘已插稳")
            return
        }
        val appContext = context.applicationContext
        val token = UUID.randomUUID().toString()
        InstallStatusReceiver.registerCallback(token, onResult)

        Thread(
            {
                var session: PackageInstaller.Session? = null
                try {
                    val installer = appContext.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    params.setAppPackageName(candidate.packageName)
                    val sessionId = installer.createSession(params)
                    session = installer.openSession(sessionId)
                    FileInputStream(apkFile).use { input ->
                        session.openWrite("xingrui_carplay.apk", 0, apkFile.length()).use { out ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                            session.fsync(out)
                        }
                    }
                    val callbackIntent = Intent(appContext, InstallStatusReceiver::class.java).apply {
                        action = InstallStatusReceiver.ACTION_PACKAGE_RESULT
                        setPackage(appContext.packageName)
                        putExtra(InstallStatusReceiver.EXTRA_CALLBACK_TOKEN, token)
                    }
                    val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    val pendingIntent = PendingIntent.getBroadcast(
                        appContext,
                        sessionId and 0x7FFF_FFFF,
                        callbackIntent,
                        piFlags,
                    )
                    session.commit(pendingIntent.intentSender)
                } catch (t: Throwable) {
                    InstallStatusReceiver.unregisterCallback(token)
                    runCatching { session?.abandon() }
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        onResult(false, InstallerPolicy.sanitizeMessage(t.message))
                    }
                } finally {
                    runCatching { session?.close() }
                }
            },
            "xingrui-pkg-install",
        ).start()
    }

    fun uninstallAllowedLegacyPackage(
        context: Context,
        packageName: String,
        onResult: (ok: Boolean, message: String) -> Unit,
    ) {
        val appContext = context.applicationContext
        val pm = appContext.packageManager
        val info = runCatching { pm.getPackageInfo(packageName, 0) }.getOrNull()
        val appFlags = info?.applicationInfo?.flags ?: return onResult(false, "未找到该旧版测试包")
        if (!InstallerPolicy.canSafelyUninstallLegacyPackage(packageName, appFlags)) {
            onResult(false, "安全拦截：禁止卸载非白名单或原车系统应用")
            return
        }

        val token = UUID.randomUUID().toString()
        InstallStatusReceiver.registerCallback(token, onResult)
        runCatching {
            val callbackIntent = Intent(appContext, InstallStatusReceiver::class.java).apply {
                action = InstallStatusReceiver.ACTION_PACKAGE_RESULT
                setPackage(appContext.packageName)
                putExtra(InstallStatusReceiver.EXTRA_CALLBACK_TOKEN, token)
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                packageName.hashCode() and 0x7FFF_FFFF,
                callbackIntent,
                piFlags,
            )
            pm.packageInstaller.uninstall(packageName, pendingIntent.intentSender)
        }.onFailure { t ->
            InstallStatusReceiver.unregisterCallback(token)
            onResult(false, InstallerPolicy.sanitizeMessage(t.message))
        }
    }
}
