package com.shilapi.xcertplay.xingrui

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.io.File

/**
 * 25 款吉利星瑞昆仑版专属预设与轻量配置存储。
 * 独立于上游 AirPlayPersistence，便于后续与 shilapi/xcertplay 上游合并同步。
 */
object XingruiPreset {
    private const val PREFS = "xingrui_carplay_prefs"
    private const val KEY_PRESET_APPLIED = "preset_v1_applied"
    private const val KEY_HOTSPOT_V2_APPLIED = "preset_hotspot_v2_applied"
    private const val KEY_CLARITY_V2_APPLIED = "preset_clarity_v2_applied"
    private const val KEY_HEVC_H264_V1_APPLIED = "preset_hevc_h264_v1_applied"
    private const val KEY_HIDE_TOP_BAR_V1_APPLIED = "preset_hide_top_bar_v1_applied"
    private const val KEY_HIDE_BOTTOM_BAR_V2_APPLIED = "preset_hide_bottom_bar_v2_applied"
    private const val KEY_EDGE_GESTURE_V1_APPLIED = "preset_edge_gesture_v1_applied"
    private const val KEY_EDGE_GESTURE_OFF_V3_APPLIED = "preset_edge_gesture_off_v3_applied"
    private const val KEY_LIQUID_LIGHT_V3_APPLIED = "preset_liquid_light_v3_applied"
    private const val KEY_AUTO_START_BOOT_V4_APPLIED = "preset_auto_start_boot_v4_applied"
    private const val KEY_QUICK_CAPSULE_ENABLED = "quick_capsule_enabled"
    private const val KEY_STEERING_STAR_KEY_360_ENABLED = "steering_star_key_360_enabled"
    private const val KEY_APPEARANCE_MODE = "appearance_mode"
    private const val KEY_OEM_ICON_PRESET = "oem_icon_preset"
    private const val MIN_MFI_FILE_BYTES = 64L

    const val MODEL_NAME = "25 款星瑞昆仑版"

    /** CarPlay 左侧 Dock 返回车机图标官方风格三选一。 */
    enum class OemIconPreset(val label: String, val defaultOemLabel: String) {
        APPLE_OFFICIAL("Apple 原厂车标", "原车座舱"),
        XINGRUI_SILVER("星瑞极简银盾", "星瑞座舱"),
        APPLE_EMERALD("CarPlay 翡翠绿", "星瑞座舱"),
    }

    /** 外观模式：跟随车机日夜 / 始终深色 / 始终浅色。 */
    enum class AppearanceMode(val label: String) {
        SYSTEM("跟随车机"),
        DARK("始终深色"),
        LIGHT("始终浅色"),
    }

    /** 画面清晰度三档（CarPlay 视网膜 PPI 精致度：160mm @3x / 215mm @2x 推荐 / 280mm 舒展）。 */
    enum class ClarityPreset(val label: String, val widthPhysicalMm: Int) {
        RETINA_COMPACT("超清视网膜", 160),
        FINE("精致原厂", 215),
        RELAXED("舒展标准", 280),
        ;

        companion object {
            fun fromWidthMm(mm: Int): ClarityPreset = when {
                mm <= 185 -> RETINA_COMPACT
                mm <= 245 -> FINE
                else -> RELAXED
            }
        }
    }

    /**
     * 首次启动套用 25 款星瑞昆仑版推荐预设（保留原车底部空调栏、隐藏顶部状态栏、60fps、H.264 默认低延迟、
     * 精致原厂 215mm、单指边缘下滑进设置、无线本地直连）。
     * 旧版本升级时通过独立迁移键无感迁移默认值。
     */
    fun applyDefaultsIfNeeded(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_PRESET_APPLIED, false)) {
            AirPlayPersistence.saveMfiTarget(context, MfiTarget.LOCAL_FILES)
            AirPlayPersistence.saveHideBottomBar(context, true)
            AirPlayPersistence.saveHideTopBar(context, true)
            AirPlayPersistence.saveHevcEnabled(context, false)
            AirPlayPersistence.saveMoreGesturesToSettings(context, false)
            AirPlayPersistence.saveFps(context, AirPlayDisplaySettings.MAX_FPS)
            AirPlayPersistence.saveWidthPhysicalMm(context, ClarityPreset.FINE.widthPhysicalMm)
            AirPlayPersistence.saveWirelessEnabled(context, true)
            AirPlayPersistence.saveAudioFocusEnabled(context, true)
            AirPlayPersistence.saveManufacturer(context, "Geely")
            AirPlayPersistence.saveModel(context, "Xingrui25")
            prefs.edit()
                .putBoolean(KEY_PRESET_APPLIED, true)
                .putBoolean(KEY_CLARITY_V2_APPLIED, true)
                .putBoolean(KEY_HEVC_H264_V1_APPLIED, true)
                .putBoolean(KEY_HIDE_TOP_BAR_V1_APPLIED, true)
                .putBoolean(KEY_HIDE_BOTTOM_BAR_V2_APPLIED, true)
                .putBoolean(KEY_EDGE_GESTURE_V1_APPLIED, true)
                .putBoolean(KEY_EDGE_GESTURE_OFF_V3_APPLIED, true)
                .apply()
        }
        if (!prefs.getBoolean(KEY_HOTSPOT_V2_APPLIED, false)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.LOCAL_ONLY_HOTSPOT)
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                AirPlayPersistence.saveManualHotspotBand(context, ManualHotspotBand.AUTO)
            }
            prefs.edit().putBoolean(KEY_HOTSPOT_V2_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_CLARITY_V2_APPLIED, false)) {
            val existingMm = AirPlayPersistence.loadWidthPhysicalMm(context)
            // 自动迁移旧版默认 350mm（及上游默认 200mm）至精致原厂 @2x (215mm)
            if (existingMm >= 300 || existingMm == 200) {
                AirPlayPersistence.saveWidthPhysicalMm(context, ClarityPreset.FINE.widthPhysicalMm)
            }
            prefs.edit().putBoolean(KEY_CLARITY_V2_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_HEVC_H264_V1_APPLIED, false)) {
            AirPlayPersistence.saveHevcEnabled(context, false)
            prefs.edit().putBoolean(KEY_HEVC_H264_V1_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_HIDE_TOP_BAR_V1_APPLIED, false)) {
            AirPlayPersistence.saveHideTopBar(context, true)
            prefs.edit().putBoolean(KEY_HIDE_TOP_BAR_V1_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_HIDE_BOTTOM_BAR_V2_APPLIED, false)) {
            AirPlayPersistence.saveHideBottomBar(context, true)
            prefs.edit().putBoolean(KEY_HIDE_BOTTOM_BAR_V2_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_EDGE_GESTURE_V1_APPLIED, false)) {
            AirPlayPersistence.saveMoreGesturesToSettings(context, true)
            prefs.edit().putBoolean(KEY_EDGE_GESTURE_V1_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_EDGE_GESTURE_OFF_V3_APPLIED, false)) {
            // 关闭旧版左上角 1/8 单指边缘拦截，避免从屏幕偏左位置往右滑动时触控被吞
            AirPlayPersistence.saveMoreGesturesToSettings(context, false)
            prefs.edit().putBoolean(KEY_EDGE_GESTURE_OFF_V3_APPLIED, true).apply()
        }
        if (!prefs.getBoolean(KEY_LIQUID_LIGHT_V3_APPLIED, false)) {
            prefs.edit()
                .putString(KEY_APPEARANCE_MODE, AppearanceMode.LIGHT.name)
                .putBoolean(KEY_LIQUID_LIGHT_V3_APPLIED, true)
                .apply()
        }
        if (!prefs.getBoolean(KEY_AUTO_START_BOOT_V4_APPLIED, false)) {
            // 默认启动即自动进入 CarPlay 页面（若用户后续在退出弹窗勾选暂停自启，仅单次迁移不覆盖后续选择）
            AirPlayPersistence.saveAutoStartOnBoot(context, true)
            prefs.edit().putBoolean(KEY_AUTO_START_BOOT_V4_APPLIED, true).apply()
        }
        bindCachedInternalMfiIfPresent(context)
    }

    /**
     * 主线程轻量路径：仅当当前目标为 LOCAL_FILES、尚未就绪且应用私有目录 filesDir/mfi
     * 已存在成对证书时快速绑定 FileProvider URI，不覆盖用户主动选择的 REMOTE/CH341/I2C 模式。
     */
    fun bindCachedInternalMfiIfPresent(context: Context): Boolean {
        if (AirPlayPersistence.loadMfiTarget(context) != MfiTarget.LOCAL_FILES) return false
        val existingCert = AirPlayPersistence.loadLocalMfiCertificateUri(context)
        val existingKey = AirPlayPersistence.loadLocalMfiPrivateKeyUri(context)
        if (existingCert.contains("/internal_mfi/") &&
            existingKey.contains("/internal_mfi/") &&
            isContentUriReadable(context, existingCert) &&
            isContentUriReadable(context, existingKey)
        ) {
            return true
        }
        val internalDir = File(context.filesDir, "mfi")
        val certFile = File(internalDir, "certificate.p7b")
        val keyFile = File(internalDir, "identity.pk8")
        if (!isValidMfiPair(certFile, keyFile)) return false
        return bindInternalPairUris(context, certFile, keyFile)
    }

    /**
     * 后台 IO 线程路径：按优先级扫描多挂载空间 Download/mfi 与已插 U 盘（含只读挂载），
     * 成对原子拷入 filesDir/mfi 并绑定。当 [forceRefreshFromExternal] 为 true（用户手动点击导入）时，
     * 优先从外部 U 盘或 Download/mfi 重新拉取覆盖旧缓存，防止首次误拷坏证书后无法更新。
     */
    @Synchronized
    fun importAndBindExternalMfi(
        context: Context,
        forceRefreshFromExternal: Boolean = false,
    ): Boolean {
        val currentTarget = AirPlayPersistence.loadMfiTarget(context)
        val existingCert = AirPlayPersistence.loadLocalMfiCertificateUri(context)
        val existingKey = AirPlayPersistence.loadLocalMfiPrivateKeyUri(context)
        if (!forceRefreshFromExternal) {
            if (currentTarget == MfiTarget.LOCAL_FILES &&
                existingCert.contains("/internal_mfi/") &&
                existingKey.contains("/internal_mfi/") &&
                isContentUriReadable(context, existingCert) &&
                isContentUriReadable(context, existingKey)
            ) {
                return true
            }
            if (bindCachedInternalMfiIfPresent(context)) {
                return true
            }
        }

        val sourceDir = candidateExternalMfiDirs(context).firstOrNull { dir ->
            isValidMfiPair(File(dir, "certificate.p7b"), File(dir, "identity.pk8"))
        }
        if (sourceDir == null) {
            val internalDir = File(context.filesDir, "mfi")
            val cachedCert = File(internalDir, "certificate.p7b")
            val cachedKey = File(internalDir, "identity.pk8")
            if (isValidMfiPair(cachedCert, cachedKey)) {
                return bindInternalPairUris(context, cachedCert, cachedKey)
            }
            return currentTarget == MfiTarget.LOCAL_FILES &&
                isContentUriReadable(context, existingCert) &&
                isContentUriReadable(context, existingKey)
        }

        val internalDir = File(context.filesDir, "mfi").apply { mkdirs() }
        val certTmp = File(internalDir, "certificate.p7b.tmp")
        val keyTmp = File(internalDir, "identity.pk8.tmp")
        val certDest = File(internalDir, "certificate.p7b")
        val keyDest = File(internalDir, "identity.pk8")

        return runCatching {
            File(sourceDir, "certificate.p7b").inputStream().use { input ->
                certTmp.outputStream().use { output -> input.copyTo(output) }
            }
            File(sourceDir, "identity.pk8").inputStream().use { input ->
                keyTmp.outputStream().use { output -> input.copyTo(output) }
            }
            check(isValidMfiPair(certTmp, keyTmp)) { "copied MFi pair is incomplete" }
            if (certDest.exists()) certDest.delete()
            if (keyDest.exists()) keyDest.delete()
            check(certTmp.renameTo(certDest) && keyTmp.renameTo(keyDest)) { "failed to commit MFi pair" }
            bindInternalPairUris(context, certDest, keyDest)
        }.onFailure {
            certTmp.delete()
            keyTmp.delete()
        }.getOrDefault(false)
    }

    /** 兼容入口：供后台调用。 */
    fun autoBindDownloadMfiIfMissing(context: Context): Boolean =
        bindCachedInternalMfiIfPresent(context) || importAndBindExternalMfi(context)

    private fun bindInternalPairUris(
        context: Context,
        certFile: File,
        keyFile: File,
    ): Boolean = runCatching {
        val authority = "${context.packageName}.fileprovider"
        val certUri = FileProvider.getUriForFile(context, authority, certFile).toString()
        val keyUri = FileProvider.getUriForFile(context, authority, keyFile).toString()
        AirPlayPersistence.saveMfiTarget(context, MfiTarget.LOCAL_FILES)
        AirPlayPersistence.saveLocalMfiCertificateUri(context, certUri)
        AirPlayPersistence.saveLocalMfiPrivateKeyUri(context, keyUri)
        true
    }.getOrDefault(false)

    internal fun isValidMfiPair(certFile: File, keyFile: File): Boolean =
        certFile.isFile &&
            keyFile.isFile &&
            certFile.canRead() &&
            keyFile.canRead() &&
            certFile.length() >= MIN_MFI_FILE_BYTES &&
            keyFile.length() >= MIN_MFI_FILE_BYTES

    fun isContentUriReadable(context: Context, rawUri: String): Boolean {
        if (!rawUri.startsWith("content://")) return false
        return runCatching {
            context.contentResolver.openInputStream(Uri.parse(rawUri))?.use { stream ->
                stream.read() != -1
            } ?: false
        }.getOrDefault(false)
    }

    fun hasLocalMfiReady(
        mfiTarget: MfiTarget,
        certUri: String,
        keyUri: String,
    ): Boolean = mfiTarget == MfiTarget.LOCAL_FILES &&
        certUri.startsWith("content://") &&
        keyUri.startsWith("content://")

    @Suppress("DEPRECATION")
    private fun candidateExternalMfiDirs(context: Context): List<File> {
        val dirs = linkedSetOf<File>()
        dirs.add(File("/storage/emulated/0/Download/mfi"))
        dirs.add(File("/data/media/0/Download/mfi"))
        runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()?.let { dirs.add(File(it, "mfi")) }
        dirs.add(File("/sdcard/Download/mfi"))
        dirs.add(File("/storage/usbotg-otg1/mfi"))
        VehicleProbeExporter.detectReadableUsbDirs(context).forEach { usbRoot ->
            dirs.add(File(usbRoot, "mfi"))
            dirs.add(File(File(usbRoot, "Download"), "mfi"))
        }
        return dirs.toList()
    }

    fun loadAppearanceMode(context: Context): AppearanceMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APPEARANCE_MODE, AppearanceMode.LIGHT.name)
        return AppearanceMode.entries.firstOrNull { it.name == raw } ?: AppearanceMode.LIGHT
    }

    fun saveAppearanceMode(context: Context, mode: AppearanceMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_APPEARANCE_MODE, mode.name)
            .apply()
    }

    fun resolveDarkMode(mode: AppearanceMode, systemDark: Boolean): Boolean = when (mode) {
        AppearanceMode.SYSTEM -> systemDark
        AppearanceMode.DARK -> true
        AppearanceMode.LIGHT -> false
    }

    fun loadQuickCapsuleEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_QUICK_CAPSULE_ENABLED, true)

    fun saveQuickCapsuleEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_QUICK_CAPSULE_ENABLED, enabled)
            .apply()
    }

    fun loadSteeringStarKey360Enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_STEERING_STAR_KEY_360_ENABLED, true)

    fun saveSteeringStarKey360Enabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STEERING_STAR_KEY_360_ENABLED, enabled)
            .apply()
    }

    fun loadOemIconPreset(context: Context): OemIconPreset {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_OEM_ICON_PRESET, OemIconPreset.APPLE_OFFICIAL.name)
        return OemIconPreset.entries.firstOrNull { it.name == raw } ?: OemIconPreset.APPLE_OFFICIAL
    }

    fun saveOemIconPreset(context: Context, preset: OemIconPreset) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_OEM_ICON_PRESET, preset.name)
            .apply()
    }
}
