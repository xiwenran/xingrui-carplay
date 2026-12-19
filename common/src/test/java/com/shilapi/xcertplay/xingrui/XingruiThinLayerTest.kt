package com.shilapi.xcertplay.xingrui

import org.junit.Assert.assertEquals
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
        assertTrue(!XingruiPreset.resolveDarkMode(XingruiPreset.AppearanceMode.LIGHT, systemDark = true))
        assertTrue(XingruiPreset.resolveDarkMode(XingruiPreset.AppearanceMode.SYSTEM, systemDark = true))
    }
}
