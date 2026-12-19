package com.shilapi.xcertplay.xingrui

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings
import com.shilapi.xcertplay.orchestration.MfiTarget
import java.io.File

/**
 * 25 款吉利星瑞昆仑版专属预设与轻量配置存储。
 * 独立于上游 AirPlayPersistence，便于后续与 shilapi/xcertplay 上游合并同步。
 */
object XingruiPreset {
    private const val PREFS = "xingrui_carplay_prefs"
    private const val KEY_PRESET_APPLIED = "preset_v1_applied"
    private const val KEY_APPEARANCE_MODE = "appearance_mode"
    private const val KEY_CN_MIRROR_ENABLED = "cn_mirror_enabled"

    const val MODEL_NAME = "25 款星瑞昆仑版"

    /** 外观模式：跟随车机日夜 / 始终深色 / 始终浅色。 */
    enum class AppearanceMode(val label: String) {
        SYSTEM("跟随车机"),
        DARK("始终深色"),
        LIGHT("始终浅色"),
    }

    /** 画面清晰度三档（映射上游 AirPlayDisplaySettings 的 50mm 物理宽度步进）。 */
    enum class ClarityPreset(val label: String, val widthPhysicalMm: Int) {
        FINE("细腻", 350),
        STANDARD("标准", 250),
        LARGE("大图标", 150),
        ;

        companion object {
            fun fromWidthMm(mm: Int): ClarityPreset = when {
                mm >= 300 -> FINE
                mm >= 200 -> STANDARD
                else -> LARGE
            }
        }
    }

    /** 首次启动套用 25 款星瑞昆仑版推荐预设（保留原车底部空调栏、60fps、细腻比例、无线连接）。 */
    fun applyDefaultsIfNeeded(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_PRESET_APPLIED, false)) {
            AirPlayPersistence.saveMfiTarget(context, MfiTarget.LOCAL_FILES)
            AirPlayPersistence.saveHideBottomBar(context, false)
            AirPlayPersistence.saveHideTopBar(context, false)
            AirPlayPersistence.saveFps(context, AirPlayDisplaySettings.MAX_FPS)
            AirPlayPersistence.saveWidthPhysicalMm(context, ClarityPreset.FINE.widthPhysicalMm)
            AirPlayPersistence.saveWirelessEnabled(context, true)
            AirPlayPersistence.saveAudioFocusEnabled(context, true)
            AirPlayPersistence.saveManufacturer(context, "Geely")
            AirPlayPersistence.saveModel(context, "Xingrui25")
            prefs.edit().putBoolean(KEY_PRESET_APPLIED, true).apply()
        }
        autoBindDownloadMfiIfMissing(context)
    }

    /**
     * 若用户尚未绑定本地 MFi 证书（或旧 URI 已失效），自动查找
     * /sdcard/Download/mfi/{certificate.p7b, identity.pk8} 并通过应用内 FileProvider
     * 封装为标准 content:// URI，零侵入满足上游 CarPlayRuntimeConfig 校验。
     */
    fun autoBindDownloadMfiIfMissing(context: Context): Boolean {
        val currentTarget = AirPlayPersistence.loadMfiTarget(context)
        val existingCert = AirPlayPersistence.loadLocalMfiCertificateUri(context)
        val existingKey = AirPlayPersistence.loadLocalMfiPrivateKeyUri(context)
        if (currentTarget == MfiTarget.LOCAL_FILES &&
            isContentUriReadable(context, existingCert) &&
            isContentUriReadable(context, existingKey)
        ) {
            return true
        }
        val mfiDir = defaultDownloadMfiDir() ?: return false
        val certFile = File(mfiDir, "certificate.p7b")
        val keyFile = File(mfiDir, "identity.pk8")
        if (!certFile.isFile || !keyFile.isFile || !certFile.canRead() || !keyFile.canRead()) {
            return false
        }
        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val certUri = FileProvider.getUriForFile(context, authority, certFile).toString()
            val keyUri = FileProvider.getUriForFile(context, authority, keyFile).toString()
            AirPlayPersistence.saveMfiTarget(context, MfiTarget.LOCAL_FILES)
            AirPlayPersistence.saveLocalMfiCertificateUri(context, certUri)
            AirPlayPersistence.saveLocalMfiPrivateKeyUri(context, keyUri)
            true
        }.getOrDefault(false)
    }

    fun isContentUriReadable(context: Context, rawUri: String): Boolean {
        if (!rawUri.startsWith("content://")) return false
        return runCatching {
            context.contentResolver.openInputStream(Uri.parse(rawUri))?.use { true } ?: false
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
    private fun defaultDownloadMfiDir(): File? {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val direct = File(downloads, "mfi")
        if (direct.isDirectory) return direct
        val fallback = File("/sdcard/Download/mfi")
        return fallback.takeIf { it.isDirectory }
    }

    fun loadAppearanceMode(context: Context): AppearanceMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APPEARANCE_MODE, AppearanceMode.SYSTEM.name)
        return AppearanceMode.entries.firstOrNull { it.name == raw } ?: AppearanceMode.SYSTEM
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

    fun loadCnMirrorEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_CN_MIRROR_ENABLED, true)

    fun saveCnMirrorEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_CN_MIRROR_ENABLED, enabled)
            .apply()
    }
}
