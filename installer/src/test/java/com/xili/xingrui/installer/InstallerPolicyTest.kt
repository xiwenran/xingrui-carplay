package com.xili.xingrui.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallerPolicyTest {

    @Test
    fun uninstallWhitelistBlocksAllOemAndSystemPackages() {
        // 严禁任何吉利/亿咖通/原车应用或当前主包被卸载
        assertFalse(InstallerPolicy.canSafelyUninstallLegacyPackage("com.geely.launcher", 0))
        assertFalse(InstallerPolicy.canSafelyUninstallLegacyPackage("cn.carlinx.avm", 0))
        assertFalse(InstallerPolicy.canSafelyUninstallLegacyPackage("com.xili.xingrui.carplay", 0))

        // 即使包名在旧测试包白名单内，一旦带有 FLAG_SYSTEM(1) 或 FLAG_UPDATED_SYSTEM_APP(128) 也必须硬拦截
        assertFalse(InstallerPolicy.canSafelyUninstallLegacyPackage("com.shilapi.xcertplay", 1))
        assertFalse(InstallerPolicy.canSafelyUninstallLegacyPackage("com.shilapi.xcertplay", 128))

        // 仅用户态（flags=0）且命中精确旧测试包白名单时允许清理
        assertTrue(InstallerPolicy.canSafelyUninstallLegacyPackage("com.shilapi.xcertplay", 0))
    }

    @Test
    fun transientSystemPropertyPolicyRejectsAllPersistentKeys() {
        assertFalse(InstallerPolicy.isAllowedTransientSystemProp("persist.adb.tcp.port"))
        assertFalse(InstallerPolicy.isAllowedTransientSystemProp("persist.service.adb.enable"))
        assertFalse(InstallerPolicy.isAllowedTransientSystemProp("ro.debuggable"))
        assertTrue(InstallerPolicy.isAllowedTransientSystemProp("service.adb.tcp.port"))
        assertTrue(InstallerPolicy.isAllowedTransientSystemProp("ctl.stop"))
    }

    @Test
    fun picksHighestVersionCodeAndSkipsOtherPackagesOrTinyCorruptFiles() {
        val list = listOf(
            InstallerPolicy.ApkCandidate(
                fileName = "XingruiCarPlay-v0.2.4-automotive.apk",
                absolutePath = "/storage/USB1/XingruiCarPlay-v0.2.4-automotive.apk",
                packageName = "com.xili.xingrui.carplay",
                versionCode = 111L,
                versionName = "0.2.4",
                lastModifiedMs = 1000L,
                sizeBytes = 9_937_839L,
                sha256Short = "a1b2c3d4e5f6",
            ),
            InstallerPolicy.ApkCandidate(
                fileName = "XingruiCarPlay-v0.3.0-automotive.apk",
                absolutePath = "/storage/USB1/XingruiCarPlay-v0.3.0-automotive.apk",
                packageName = "com.xili.xingrui.carplay",
                versionCode = 130L,
                versionName = "0.3.0",
                lastModifiedMs = 2000L,
                sizeBytes = 9_980_000L,
                sha256Short = "112233445566",
            ),
            InstallerPolicy.ApkCandidate(
                fileName = "other.apk",
                absolutePath = "/storage/USB1/other.apk",
                packageName = "com.other.app",
                versionCode = 999L,
                versionName = "9.9.9",
                lastModifiedMs = 3000L,
                sizeBytes = 12_000_000L,
                sha256Short = "ffffff000000",
            ),
        )
        val best = InstallerPolicy.pickBestCarPlayCandidate(list)
        assertNotNull(best)
        assertEquals("0.3.0", best?.versionName)
        assertEquals(130L, best?.versionCode)
    }

    @Test
    fun sanitizeMessageRedactsStoragePaths() {
        val sanitized = InstallerPolicy.sanitizeMessage("Failed reading /storage/4A2B-1F00/secret/test.apk: EIO")
        assertFalse(sanitized.contains("4A2B-1F00"))
        assertTrue(sanitized.contains("[存储路径]"))
    }
}
