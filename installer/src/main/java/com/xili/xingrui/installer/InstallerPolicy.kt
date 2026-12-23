package com.xili.xingrui.installer

/**
 * 星瑞安装助手安全门禁与版本择优纯逻辑：
 * 1) 严禁卸载任何原车预装或系统分区应用（双重硬锁：精确第三方旧包白名单 + 非系统应用 flags）；
 * 2) 严禁写入任何 persist.* 持久系统属性，确保重启与熄火 STR 休眠零残留零耗电；
 * 3) U 盘存在多个历史版本 APK 时，自动挑选 versionCode 最高（同 versionCode 取修改时间最新）的正式包。
 */
object InstallerPolicy {
    const val TARGET_CARPLAY_PACKAGE = "com.xili.xingrui.carplay"

    /** Android ApplicationInfo.FLAG_SYSTEM = 1, FLAG_UPDATED_SYSTEM_APP = 128 */
    private const val APP_FLAG_SYSTEM = 1
    private const val APP_FLAG_UPDATED_SYSTEM = 128

    const val TRANSIENT_ADB_PORT_PROP = "service.adb.tcp.port"
    const val CTL_START_PROP = "ctl.start"
    const val CTL_STOP_PROP = "ctl.stop"

    /** 唯一允许清理的旧版第三方用户态测试包名白名单（严禁包含任何原车或系统包名）。 */
    val ALLOWED_LEGACY_UNINSTALL_PACKAGES: Set<String> = setOf(
        "com.shilapi.xcertplay",
        "com.shilapi.xcertplay.automotive",
        "com.shilapi.xcertplay.mobile",
    )

    data class ApkCandidate(
        val fileName: String,
        val absolutePath: String,
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val sha256Short: String,
    )

    /** 双重硬锁：既必须命中精确旧测试包白名单，又必须是非系统分区普通用户态应用。 */
    fun canSafelyUninstallLegacyPackage(packageName: String, appInfoFlags: Int): Boolean {
        if (packageName !in ALLOWED_LEGACY_UNINSTALL_PACKAGES) return false
        val isSystem = (appInfoFlags and APP_FLAG_SYSTEM) != 0 ||
            (appInfoFlags and APP_FLAG_UPDATED_SYSTEM) != 0
        return !isSystem
    }

    /** 校验系统属性键名：严禁任何 persist.* 持久属性写入。 */
    fun isAllowedTransientSystemProp(key: String): Boolean {
        if (key.startsWith("persist.", ignoreCase = true)) return false
        return key == TRANSIENT_ADB_PORT_PROP || key == CTL_START_PROP || key == CTL_STOP_PROP
    }

    /** 从扫描到的候选 APK 中选出最合适的星瑞 CarPlay 安装包。 */
    fun pickBestCarPlayCandidate(candidates: List<ApkCandidate>): ApkCandidate? =
        candidates
            .filter { it.packageName == TARGET_CARPLAY_PACKAGE && it.sizeBytes > 1_000_000L }
            .maxWithOrNull(
                compareBy<ApkCandidate> { it.versionCode }
                    .thenBy { it.lastModifiedMs },
            )

    /** 脱敏错误文本，剔除底层绝对路径前缀，仅保留用户可读信息。 */
    fun sanitizeMessage(raw: String?): String {
        if (raw.isNullOrBlank()) return "操作未完成，请重试"
        return raw
            .replace(Regex("(/storage|/mnt/media_rw|/data|/system)[^\\s,:;)]*"), "[存储路径]")
            .take(120)
    }
}
