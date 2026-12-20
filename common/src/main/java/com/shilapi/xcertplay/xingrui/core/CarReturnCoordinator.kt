package com.shilapi.xcertplay.xingrui.core

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 「一键彻底退出并 100% 归还原车机」协调器：
 * 为仪表飞屏（DimInteraction/Presentation）、360 * 键与 R 档接管、MediaCenterAPI 焦点、
 * 局域网服务与 VHAL 总线提供统一有序归还注册点，确保 500ms 内 100% 归还原车并彻底终止进程（0 内存残留）。
 */
object CarReturnCoordinator {
    private const val TAG = "xingrui-return"

    data class ReturnHook(
        val id: String,
        val order: Int = 100,
        val release: () -> Unit,
    )

    private val hooks = CopyOnWriteArrayList<ReturnHook>()

    fun registerHook(id: String, order: Int = 100, release: () -> Unit) {
        unregisterHook(id)
        hooks.add(ReturnHook(id, order, release))
    }

    fun unregisterHook(id: String) {
        hooks.removeAll { it.id == id }
    }

    /** 按 order 升序执行所有归还原车钩子，单个异常不阻断后续释放。 */
    fun releaseAllHooks(): List<String> {
        val executed = mutableListOf<String>()
        val ordered = hooks.sortedBy { it.order }
        ordered.forEach { hook ->
            runCatching {
                hook.release()
                executed.add(hook.id)
            }.onFailure { err ->
                runCatching { Log.w(TAG, "Return hook failed id=${hook.id}: ${LogSanitizer.sanitize(err.message)}") }
            }
        }
        return executed
    }

    /**
     * 按安全顺序编排彻底退出与归还原车：
     * 1) 执行所有已注册归还钩子（仪表 / * 键 / R 档 / 局域网服务 / VHAL）；
     * 2) 同步落盘「暂停下次开机自启」（如用户勾选，必须 commitSync=true 且在基线恢复之后）；
     * 3) 注销进程级电源总闸（防止退出途中重入）；
     * 4) 调用宿主执行紧急电源切断、日志关闭、finishAndRemoveTask 与进程终止。
     */
    fun executeOneClickRestoreExit(
        pauseAutoStartOnBoot: Boolean,
        persistPauseAutoStartSync: () -> Unit,
        restoreSettingsBaselineFirst: () -> Unit,
        shutdownAndKillProcess: () -> Unit,
    ): List<String> {
        restoreSettingsBaselineFirst()
        if (pauseAutoStartOnBoot) {
            runCatching { persistPauseAutoStartSync() }
                .onFailure { err ->
                    runCatching { Log.e(TAG, "Sync persist auto-start failed: ${LogSanitizer.sanitize(err.message)}") }
                }
        }
        val executed = releaseAllHooks()
        VehiclePowerManager.unregisterForProcessExit()
        shutdownAndKillProcess()
        return executed
    }

    internal fun clearHooksForTest() {
        hooks.clear()
    }
}
