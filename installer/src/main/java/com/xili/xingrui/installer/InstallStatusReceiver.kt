package com.xili.xingrui.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/** 接收系统 PackageInstaller 安装与白名单卸载回调并通知界面刷新。 */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(EXTRA_CALLBACK_TOKEN) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
                return
            }
        }

        val callback = callbacks.remove(token) ?: return
        val ok = status == PackageInstaller.STATUS_SUCCESS
        val msg = if (ok) {
            "已完成"
        } else {
            InstallerPolicy.sanitizeMessage(rawMsg ?: "系统返回状态码 $status")
        }
        mainHandler.post { callback(ok, msg) }
    }

    companion object {
        const val ACTION_PACKAGE_RESULT = "com.xili.xingrui.installer.ACTION_PACKAGE_RESULT"
        const val EXTRA_CALLBACK_TOKEN = "callback_token"
        private val mainHandler = Handler(Looper.getMainLooper())
        private val callbacks = ConcurrentHashMap<String, (Boolean, String) -> Unit>()

        fun registerCallback(token: String, onResult: (Boolean, String) -> Unit) {
            callbacks[token] = onResult
        }

        fun unregisterCallback(token: String) {
            callbacks.remove(token)
        }
    }
}
