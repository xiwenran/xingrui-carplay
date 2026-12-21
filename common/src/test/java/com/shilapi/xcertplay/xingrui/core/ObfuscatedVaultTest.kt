package com.shilapi.xcertplay.xingrui.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ObfuscatedVaultTest {
    @Test
    fun decodesProtectedXingruiReflectionTargetsAndVendorPropsAccurately() {
        assertEquals("com.ecarx.xui.adaptapi.", ObfuscatedVault.ecarxPrefix)
        assertEquals("com.ecarx.sdk.", ObfuscatedVault.ecarxSdkPrefix)
        assertEquals("com.ecarx.xui.adaptapi.car.Car", ObfuscatedVault.ecarxCarClass)
        assertEquals(
            "com.ecarx.xui.adaptapi.binder.IConnectable\$IConnectWatcher",
            ObfuscatedVault.ecarxWatcherClass,
        )
        assertEquals("com.ecarx.xui.adaptapi.car.sensor.CarSensor", ObfuscatedVault.ecarxCarSensorClass)
        assertEquals(
            "com.ecarx.xui.adaptapi.car.sensor.ISensor\$ISensorListener",
            ObfuscatedVault.ecarxSensorListenerClass,
        )
        assertEquals(
            "com.ecarx.xui.adaptapi.car.base.ICarFunction\$IFunctionValueWatcher",
            ObfuscatedVault.ecarxFuncWatcherClass,
        )
        assertEquals(
            "com.ecarx.xui.adaptapi.diminteraction.DimInteraction",
            ObfuscatedVault.ecarxDimInteractionClass,
        )
        assertEquals("android.car.Car", ObfuscatedVault.androidCarClass)
        assertEquals("ecarx.intent.action.power.STRMODE", ObfuscatedVault.strmodeAction)
        assertEquals("ecarx.intent.action.power.AVNOFF", ObfuscatedVault.avnoffAction)
        assertEquals("ecarx.intent.action.power.AVNON", ObfuscatedVault.avnonAction)

        assertEquals(0x2140A569, ObfuscatedVault.propFuelPercentVendor)
        assertEquals(0x2140A379, ObfuscatedVault.propCoolantTempVendor)
        assertEquals(0x21408006, ObfuscatedVault.propBattery12vVendor)
        assertEquals(0x2140A460, ObfuscatedVault.propTireTempFl)
        assertEquals(0x2140A461, ObfuscatedVault.propTireTempFr)
        assertEquals(0x2140A462, ObfuscatedVault.propTireTempRl)
        assertEquals(0x2140A463, ObfuscatedVault.propTireTempRr)
        assertEquals(0x2140A595, ObfuscatedVault.propDriveModeVendor)
    }
}
