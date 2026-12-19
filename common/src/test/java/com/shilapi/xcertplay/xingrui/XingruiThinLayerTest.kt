package com.shilapi.xcertplay.xingrui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XingruiThinLayerTest {
    @Test
    fun clarityPresetMapsPhysicalWidthCorrectly() {
        assertEquals(XingruiPreset.ClarityPreset.FINE, XingruiPreset.ClarityPreset.fromWidthMm(350))
        assertEquals(XingruiPreset.ClarityPreset.STANDARD, XingruiPreset.ClarityPreset.fromWidthMm(250))
        assertEquals(XingruiPreset.ClarityPreset.LARGE, XingruiPreset.ClarityPreset.fromWidthMm(150))
    }

    @Test
    fun semverComparisonOrdersVersionsProperly() {
        assertTrue(AppUpdater.compareSemver("0.2.0", "0.1.0") > 0)
        assertTrue(AppUpdater.compareSemver("0.1.1", "0.1.0") > 0)
        assertEquals(0, AppUpdater.compareSemver("0.1.0", "0.1.0"))
        assertTrue(AppUpdater.compareSemver("0.1.0", "0.2.0") < 0)
    }

    @Test
    fun appearanceModeResolvesDarkFlag() {
        assertTrue(XingruiPreset.resolveDarkMode(XingruiPreset.AppearanceMode.DARK, systemDark = false))
        assertFalse(XingruiPreset.resolveDarkMode(XingruiPreset.AppearanceMode.LIGHT, systemDark = true))
        assertTrue(XingruiPreset.resolveDarkMode(XingruiPreset.AppearanceMode.SYSTEM, systemDark = true))
    }

    @Test
    fun updateUrlAllowlistRejectsUntrustedHostsAndHttp() {
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://api.github.com/repos/xiwenran/xingrui-carplay/releases/latest"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://gh-proxy.com/https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))

        assertFalse(AppUpdater.isAllowedUpdateUrl("http://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://evil.example.com/update.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://gh-proxy.com/https://evil.example.com/update.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://github.com:8443/xiwenran/xingrui-carplay"))
    }

    @Test
    fun apkFileNameSanitizationPreventsTraversal() {
        assertEquals("app-debug.apk", AppUpdater.sanitizeApkFileName("../../etc/app-debug.apk"))
        assertEquals("xingrui-carplay-update.apk", AppUpdater.sanitizeApkFileName(".."))
        assertEquals("my_release.apk", AppUpdater.sanitizeApkFileName("my release.apk"))
    }
}
