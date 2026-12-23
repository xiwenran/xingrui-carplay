package com.xili.xingrui.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 监听亿咖通 STR 休眠断电广播，30ms 内同步关闭临时无线调试端口，确保锁车待机 0 mA。 */
class StrSleepAdbReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == "ecarx.intent.action.power.STRMODE" || action == Intent.ACTION_SHUTDOWN) {
            WifiAdbController.disableImmediately(context)
        }
    }
}
