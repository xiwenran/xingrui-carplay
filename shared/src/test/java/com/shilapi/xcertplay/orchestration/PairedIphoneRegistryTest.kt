package com.shilapi.xcertplay.orchestration

import android.bluetooth.BluetoothClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedIphoneRegistryTest {

    @Test
    fun `accepts uncategorized or null bluetoothClass iPhones while rejecting headsets and obd`() {
        val primary = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "AA:BB:CC:DD:EE:01",
            name = "西里的 iPhone",
            majorDeviceClass = BluetoothClass.Device.Major.PHONE,
            deviceClass = BluetoothClass.Device.PHONE_SMART,
        )
        val secondaryUncategorized = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "AA:BB:CC:DD:EE:02",
            name = "手机2",
            majorDeviceClass = BluetoothClass.Device.Major.UNCATEGORIZED,
            deviceClass = BluetoothClass.Device.Major.UNCATEGORIZED,
        )
        val nullClassDevice = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "AA:BB:CC:DD:EE:03",
            name = null,
            majorDeviceClass = null,
            deviceClass = null,
        )
        val airPods = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "AA:BB:CC:DD:EE:04",
            name = "AirPods Pro",
            majorDeviceClass = BluetoothClass.Device.Major.AUDIO_VIDEO,
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
        )
        val obd = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "AA:BB:CC:DD:EE:05",
            name = "OBDII-ELM327",
            majorDeviceClass = BluetoothClass.Device.Major.UNCATEGORIZED,
            deviceClass = null,
        )

        assertTrue(PairedIphoneRegistry.isCandidateIphone(primary))
        assertTrue(PairedIphoneRegistry.isCandidateIphone(secondaryUncategorized))
        assertTrue(PairedIphoneRegistry.isCandidateIphone(nullClassDevice))
        assertFalse(PairedIphoneRegistry.isCandidateIphone(airPods))
        assertFalse(PairedIphoneRegistry.isCandidateIphone(obd))
    }

    @Test
    fun `prioritizes user preferred phone over previously active phone and cuts fallback timeout`() {
        val phoneA = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "11:22:33:44:55:01",
            name = "iPhone 16 Pro",
            majorDeviceClass = BluetoothClass.Device.Major.PHONE,
            deviceClass = BluetoothClass.Device.PHONE_SMART,
            isConnectedNow = true,
        )
        val phoneB = PairedIphoneRegistry.RawBondedDeviceInfo(
            address = "11:22:33:44:55:02",
            name = "家人的 iPhone 15",
            majorDeviceClass = BluetoothClass.Device.Major.UNCATEGORIZED,
            deviceClass = null,
            isConnectedNow = false,
        )

        val ordered = PairedIphoneRegistry.sortCandidates(
            candidates = listOf(phoneA, phoneB),
            preferredAddress = "11:22:33:44:55:02",
            mruAddresses = listOf("11:22:33:44:55:01"),
        )
        assertEquals("11:22:33:44:55:02", ordered.first().address)
        assertEquals(
            PairedIphoneRegistry.PRIMARY_RFCOMM_TIMEOUT_MS,
            PairedIphoneRegistry.rfcommTimeoutForCandidate(
                index = 0,
                address = phoneB.address,
                isConnectedNow = false,
                preferredAddress = phoneB.address,
            ),
        )
        assertEquals(
            PairedIphoneRegistry.FALLBACK_RFCOMM_TIMEOUT_MS,
            PairedIphoneRegistry.rfcommTimeoutForCandidate(
                index = 1,
                address = "11:22:33:44:55:99",
                isConnectedNow = false,
                preferredAddress = phoneB.address,
            ),
        )
    }
}
