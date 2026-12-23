package com.shilapi.xcertplay.xingrui.probe

import com.shilapi.xcertplay.vehicle.profile.PropertyKey
import com.shilapi.xcertplay.vehicle.profile.RawPropertySample
import com.shilapi.xcertplay.xingrui.dvr.AutoIncidentLocker
import com.shilapi.xcertplay.xingrui.dvr.DvrStorageResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class V022RealVehicleFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sample(
        propId: Int,
        value: Any?,
        status: Int = 0,
        areaId: Int = 0,
    ): RawPropertySample = RawPropertySample(
        key = PropertyKey(propertyId = propId, areaId = areaId),
        value = value,
        status = status,
        eventMillis = 1_000L,
        observedMillis = 1_000L,
    )

    @Test
    fun `vendor fuel percent 0x2140A569 computes exact percent liters and range`() {
        var snap = LiveVehicleSignalsSnapshot()
        // 003355 低油量探针：17%
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 17, status = 0),
        )
        assertEquals(17, snap.fuelPercent())
        assertEquals(8.5f, snap.fuelRemainingLiters ?: -1f, 0.01f)
        assertEquals(123, snap.estimatedRangeKm(6.9f))

        // 120902 加满油探针：97%
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 97, status = 0),
        )
        assertEquals(97, snap.fuelPercent())
        assertEquals(48.5f, snap.fuelRemainingLiters ?: -1f, 0.01f)
        assertEquals(702, snap.estimatedRangeKm(6.9f))
    }

    @Test
    fun `ecarx status=3 whitelist accepts live battery tire temps and coolant temp`() {
        var snap = LiveVehicleSignalsSnapshot()
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 141, status = 3),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, 61, status = 3),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, 110, status = 3),
        )

        assertEquals(14.1, snap.batteryVoltageV ?: -1.0, 0.01)
        assertEquals(21, snap.tireTempFlC)
        assertEquals(70.0f, snap.oilTempC ?: -1f, 0.01f)
        assertTrue(snap.oilTempFromVendor)

        // 新增真实发动机转速 0x2140A609 (st=3 白名单放行，raw / 4.0f RPM)
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_ENGINE_RPM_VENDOR, 3230, status = 3),
        )
        assertEquals(807.5f, snap.engineRpm ?: -1f, 0.01f)
        assertEquals("807 RPM", snap.formatEngineRpm())

        // 0 与 65535 哨兵严格过滤，不覆盖有效转速
        for (sentinel in listOf(0, 65535, -1, 40_001)) {
            val before = snap
            snap = LiveVehicleSignalsSnapshot.applySample(
                snap,
                sample(LiveVehicleSignalsSnapshot.PROP_ENGINE_RPM_VENDOR, sentinel, status = 3),
            )
            assertSame(before, snap)
        }
    }

    @Test
    fun `CAN 0 and 255 sentinels on status=3 vendor sensors are strictly rejected`() {
        var snap = LiveVehicleSignalsSnapshot()
        for (sentinel in listOf(0, 255, -1, 999)) {
            snap = LiveVehicleSignalsSnapshot.applySample(
                snap,
                sample(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, sentinel, status = 3),
            )
            snap = LiveVehicleSignalsSnapshot.applySample(
                snap,
                sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, sentinel, status = 3),
            )
            snap = LiveVehicleSignalsSnapshot.applySample(
                snap,
                sample(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, sentinel, status = 3),
            )
        }
        assertNull(snap.batteryVoltageV)
        assertNull(snap.tireTempFlC)
        assertNull(snap.oilTempC)
    }

    @Test
    fun `Toy Vehicle status=3 fake stubs 25C 15000mL and 101C are strictly blocked`() {
        var snap = LiveVehicleSignalsSnapshot()
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_OUTSIDE_TEMP, 25.0f, status = 3),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_LEVEL, 15000.0f, status = 3),
        )
        snap = LiveVehicleSignalsSnapshot.applySample(
            snap,
            sample(LiveVehicleSignalsSnapshot.PROP_ENGINE_OIL_TEMP, 101.0f, status = 3),
        )

        assertNull(snap.outsideTempC)
        assertNull(snap.fuelRemainingLiters)
        assertNull(snap.oilTempC)
    }

    @Test
    fun `identical sample returns exact same snapshot reference for zero redundant recomposition`() {
        val initial = LiveVehicleSignalsSnapshot.applySample(
            LiveVehicleSignalsSnapshot(),
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 97, status = 0),
        )
        val duplicate = LiveVehicleSignalsSnapshot.applySample(
            initial,
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 97, status = 0),
        )
        assertSame(initial, duplicate)
    }

    @Test
    fun `DvrStorageResolver skips empty internal DCIM and binds external volume with real mp4 clips`() {
        val tempRoot = tempFolder.newFolder("xingrui_dvr_test")
        val emulated0 = File(tempRoot, "storage/emulated/0").apply { mkdirs() }
        // 模拟实车存在但为空的 /storage/emulated/0/DCIM 与小碎片文件
        val emptyDcim = File(emulated0, "DCIM").apply { mkdirs() }
        File(emptyDcim, "tiny_stub.mp4").writeBytes(ByteArray(128))

        // 模拟外置记录仪 U 盘 / 存储卡上的非标准厂商目录
        val usbVol = File(tempRoot, "storage/9C33-6BBD").apply { mkdirs() }
        val realCamDir = File(usbVol, "GeelyCam/Front").apply { mkdirs() }
        val clip1 = File(realCamDir, "20261221_120500.mp4").apply { writeBytes(ByteArray(4_096)) }
        val clip2 = File(realCamDir, "20261221_120600.ts").apply { writeBytes(ByteArray(4_096)) }
        val lockDir = File(usbVol, "GeelyCam/${AutoIncidentLocker.LOCKED_DIR_NAME}").apply { mkdirs() }
        val lockClip = File(lockDir, "event_01.mp4").apply { writeBytes(ByteArray(2_048)) }

        val fallback = File(tempRoot, "files/xingrui_dvr").apply { mkdirs() }

        val res = DvrStorageResolver.resolveFromRoots(
            volumeRoots = listOf(emulated0, usbVol),
            mediaStoreDirs = emptyList(),
            fallbackDir = fallback,
            dvrHwFlag = true,
        )

        assertEquals(File(usbVol, "GeelyCam").canonicalFile, res.preferredRoot.canonicalFile)
        assertTrue(res.videoCount >= 2)
        assertEquals(1, res.lockedIncidentCount)
        assertEquals("", res.emptyPageHint)

        // 验证无录像目录时输出清晰诊断说明而非盲绑定空 DCIM
        val emptyRoot = tempFolder.newFolder("xingrui_dvr_empty")
        val emptyEmu = File(emptyRoot, "storage/emulated/0").apply { File(this, "DCIM").mkdirs() }
        val emptyUsb = File(emptyRoot, "storage/9C33-6BBD").apply { mkdirs() }
        val emptyFallback = File(emptyRoot, "files/xingrui_dvr").apply { mkdirs() }
        check(clip1.exists() && clip2.exists() && lockClip.exists())

        val emptyRes = DvrStorageResolver.resolveFromRoots(
            volumeRoots = listOf(emptyEmu, emptyUsb),
            mediaStoreDirs = emptyList(),
            fallbackDir = emptyFallback,
            dvrHwFlag = true,
        )
        assertEquals(emptyFallback.canonicalFile, emptyRes.preferredRoot.canonicalFile)
        assertEquals(0, emptyRes.videoCount)
        assertTrue(emptyRes.emptyPageHint.contains("已配原厂 DVR 模组"))
    }

    @Test
    fun `DvrStorageResolver gives external USB independent budget and scans root-level mp4 even when internal storage is flooded`() {
        val tempRoot = tempFolder.newFolder("xingrui_dvr_flood_test")
        val emulated0 = File(tempRoot, "storage/emulated/0").apply { mkdirs() }
        // 在内置存储制造 900 个非媒体碎片文件（足以耗尽旧版全局共享预算）
        val mapCache = File(emulated0, "amapauto9/data").apply { mkdirs() }
        repeat(900) { idx ->
            File(mapCache, "tile_$idx.dat").writeBytes(ByteArray(32))
        }

        // 外置 USB 卷根目录直存 .mp4 录像（无 DVR 子文件夹）
        val usbVol = File(tempRoot, "storage/USB_CARD_01").apply { mkdirs() }
        File(usbVol, "front_root_clip.mp4").writeBytes(ByteArray(4_096))
        val fallback = File(tempRoot, "files/xingrui_dvr").apply { mkdirs() }

        val res = DvrStorageResolver.resolveFromRoots(
            volumeRoots = listOf(emulated0, usbVol),
            mediaStoreDirs = emptyList(),
            fallbackDir = fallback,
            dvrHwFlag = null,
        )

        assertEquals(usbVol.canonicalFile, res.preferredRoot.canonicalFile)
        assertEquals(1, res.videoCount)
        assertTrue(res.summaryForUi.contains("外置卷 USB_CARD_01"))
    }

    @Test
    fun `concurrent locked LiveVehicleSignals updates preserve all 12 initial sensor samples without race loss`() {
        val lock = Any()
        var accum = LiveVehicleSignalsSnapshot()
        val samples = listOf(
            sample(LiveVehicleSignalsSnapshot.PROP_FUEL_PERCENT_VENDOR, 97, status = 0),
            sample(LiveVehicleSignalsSnapshot.PROP_COOLANT_OIL_TEMP_VENDOR, 110, status = 3),
            sample(LiveVehicleSignalsSnapshot.PROP_BATTERY_12V_RAW, 141, status = 3),
            sample(LiveVehicleSignalsSnapshot.PROP_DRIVE_MODE_CANDIDATE, 2, status = 0),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, 270.5f, status = 0, areaId = LiveVehicleSignalsSnapshot.AREA_TIRE_FL),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, 270.5f, status = 0, areaId = LiveVehicleSignalsSnapshot.AREA_TIRE_FR),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, 268.0f, status = 0, areaId = LiveVehicleSignalsSnapshot.AREA_TIRE_RL),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_PRESSURE, 268.0f, status = 0, areaId = LiveVehicleSignalsSnapshot.AREA_TIRE_RR),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FL, 61, status = 3),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_FR, 61, status = 3),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RL, 57, status = 3),
            sample(LiveVehicleSignalsSnapshot.PROP_TIRE_TEMP_RR, 57, status = 3),
        )

        val threads = samples.map { s ->
            Thread {
                repeat(25) {
                    synchronized(lock) {
                        val base = if (accum.connected) accum else accum.copy(connected = true)
                        accum = LiveVehicleSignalsSnapshot.applySample(base, s)
                    }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertTrue(accum.connected)
        assertEquals(97, accum.fuelPercent())
        assertEquals(70.0f, accum.oilTempC ?: -1f, 0.01f)
        assertEquals(14.1, accum.batteryVoltageV ?: -1.0, 0.01)
        assertEquals(2, accum.driveModeRaw)
        assertEquals(270.5f, accum.tirePressureFlKpa ?: -1f, 0.01f)
        assertEquals(268.0f, accum.tirePressureRrKpa ?: -1f, 0.01f)
        assertEquals(21, accum.tireTempFlC)
        assertEquals(17, accum.tireTempRrC)
    }
}
