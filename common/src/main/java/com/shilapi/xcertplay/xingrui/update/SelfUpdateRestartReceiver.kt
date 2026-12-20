package com.shilapi.xcertplay.xingrui.update

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.shilapi.xcertplay.CarPlayHostActivity

/**
 * 免 U 盘覆盖升级自动重开接收器：
 * 1) 在 PackageInstaller.Session 提交安装前写入 3 分钟有效期的 pending_auto_relaunch 时间戳标志；
 * 2) 系统完成覆盖安装并广播 MY_PACKAGE_REPLACED 时，仅当标志存在且在有效期内才清除标志并自动拉起主界面，
 *    避免非自更新场景（如 ADB 调试重装）意外抢屏。
 */
class SelfUpdateRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!consumePendingAutoRelaunchIfValid(context)) return

        val launch = Intent(context, CarPlayHostActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        try {
            context.startActivity(launch)
        } catch (error: RuntimeException) {
            Log.w(TAG, "Self-update auto-relaunch could not start CarPlayHostActivity", error)
        }
    }

    companion object {
        private const val TAG = "xingrui-self-relaunch"
        private const val PREFS_NAME = "xingrui_self_update_relaunch"
        const val KEY_PENDING_AUTO_RELAUNCH_MS = "pending_auto_relaunch"
        const val PENDING_RELAUNCH_TTL_MS = 3L * 60L * 1000L

        /**
         * 覆盖安装进程随时可能被系统重启，必须使用 commit() 同步落盘，避免 apply() 丢失标志。
         */
        @SuppressLint("ApplySharedPref")
        fun markPendingAutoRelaunch(
            context: Context,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putLong(KEY_PENDING_AUTO_RELAUNCH_MS, nowMs).commit()
        }

        @SuppressLint("ApplySharedPref")
        fun clearPendingAutoRelaunch(context: Context) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove(KEY_PENDING_AUTO_RELAUNCH_MS).commit()
        }

        @SuppressLint("ApplySharedPref")
        fun consumePendingAutoRelaunchIfValid(
            context: Context,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val markedAtMs = prefs.getLong(KEY_PENDING_AUTO_RELAUNCH_MS, 0L)
            if (markedAtMs != 0L) {
                prefs.edit().remove(KEY_PENDING_AUTO_RELAUNCH_MS).commit()
            }
            return isPendingAutoRelaunchValid(markedAtMs = markedAtMs, nowMs = nowMs)
        }

        internal fun isPendingAutoRelaunchValid(
            markedAtMs: Long,
            nowMs: Long,
            ttlMs: Long = PENDING_RELAUNCH_TTL_MS,
        ): Boolean {
            if (markedAtMs <= 0L || ttlMs <= 0L) return false
            val elapsed = nowMs - markedAtMs
            return elapsed in 0L..ttlMs
        }
    }
}
