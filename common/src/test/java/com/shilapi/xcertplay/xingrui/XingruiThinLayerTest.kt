package com.shilapi.xcertplay.xingrui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.nio.file.Files

class XingruiThinLayerTest {
    @Test
    fun clarityPresetMapsPhysicalWidthCorrectly() {
        assertEquals(160, XingruiPreset.ClarityPreset.RETINA_COMPACT.widthPhysicalMm)
        assertEquals(215, XingruiPreset.ClarityPreset.FINE.widthPhysicalMm)
        assertEquals(280, XingruiPreset.ClarityPreset.RELAXED.widthPhysicalMm)
        assertEquals(XingruiPreset.ClarityPreset.RETINA_COMPACT, XingruiPreset.ClarityPreset.fromWidthMm(160))
        assertEquals(XingruiPreset.ClarityPreset.FINE, XingruiPreset.ClarityPreset.fromWidthMm(215))
        assertEquals(XingruiPreset.ClarityPreset.RELAXED, XingruiPreset.ClarityPreset.fromWidthMm(280))
        assertEquals(XingruiPreset.ClarityPreset.RELAXED, XingruiPreset.ClarityPreset.fromWidthMm(350))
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
    fun updateUrlAllowlistStrictlyEnforcesOfficialGithubRepoAndRejectsMirrorsAndSsrf() {
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://api.github.com/repos/xiwenran/xingrui-carplay/releases/latest"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(AppUpdater.isAllowedUpdateUrl("https://release-assets.githubusercontent.com/github-production-release-asset/456"))

        // 第三方代理镜像必须彻底禁止
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://gh-proxy.com/https://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))
        // 非本仓库路径禁止
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://github.com/otheruser/evil-repo/releases/download/v1.0/app.apk"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://api.github.com/repos/otheruser/evil-repo/releases/latest"))
        // 协议、端口、内嵌凭据、IP 字面量禁止
        assertFalse(AppUpdater.isAllowedUpdateUrl("http://github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"))
        val credUrl = "https://" + "usr:pwd" + "@" + "github.com/xiwenran/xingrui-carplay/releases/download/v0.2.0/app.apk"
        assertFalse(AppUpdater.isAllowedUpdateUrl(credUrl))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://github.com:8443/xiwenran/xingrui-carplay"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://127.0.0.1/xiwenran/xingrui-carplay"))
        assertFalse(AppUpdater.isAllowedUpdateUrl("https://evil.example.com/update.apk"))
    }

    @Test
    fun dnsRebindingAndPrivateAddressGuardRejectsNonPublicIps() {
        assertFalse(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("10.0.0.1")))
        assertFalse(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("192.168.1.10")))
        assertFalse(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("169.254.1.1")))
        assertTrue(AppUpdater.isPublicRoutableAddress(InetAddress.getByName("140.82.121.4")))
    }

    @Test
    fun sha256ParsingAndConstantTimeVerificationWorkAcrossAllSources() {
        val hash = "a".repeat(64)
        assertEquals(hash, AppUpdater.parseDigestField("sha256:$hash"))
        assertNull(AppUpdater.parseDigestField("sha256:short"))

        val checksumFile = "$hash  XingruiCarPlay-v0.2.0-automotive.apk\n${"b".repeat(64)}  other.apk"
        assertEquals(hash, AppUpdater.extractSha256FromChecksumText(checksumFile, "XingruiCarPlay-v0.2.0-automotive.apk"))
        assertNull(AppUpdater.extractSha256FromChecksumText(checksumFile, "missing.apk"))

        assertEquals(hash, AppUpdater.extractSha256FromBody("发布说明\nSHA-256: $hash\n"))
        assertTrue(AppUpdater.verifySha256Match(hash, hash.uppercase()))
        assertFalse(AppUpdater.verifySha256Match(hash, "b".repeat(64)))
    }

    @Test
    fun apkFileNameSanitizationPreventsTraversal() {
        assertEquals("app-debug.apk", AppUpdater.sanitizeApkFileName("../../etc/app-debug.apk"))
        assertEquals("xingrui-carplay-update.apk", AppUpdater.sanitizeApkFileName(".."))
        assertEquals("my_release.apk", AppUpdater.sanitizeApkFileName("my release.apk"))
    }

    @Test
    fun validMfiPairRequiresBothFilesWithMinimumLength() {
        val dir = Files.createTempDirectory("xingrui-mfi-test").toFile()
        try {
            val cert = dir.resolve("certificate.p7b")
            val key = dir.resolve("identity.pk8")
            cert.writeBytes(ByteArray(128) { 1 })
            assertFalse(XingruiPreset.isValidMfiPair(cert, key))
            key.writeBytes(ByteArray(16) { 2 })
            assertFalse(XingruiPreset.isValidMfiPair(cert, key))
            key.writeBytes(ByteArray(128) { 2 })
            assertTrue(XingruiPreset.isValidMfiPair(cert, key))
        } finally {
            dir.deleteRecursively()
        }
    }
}
