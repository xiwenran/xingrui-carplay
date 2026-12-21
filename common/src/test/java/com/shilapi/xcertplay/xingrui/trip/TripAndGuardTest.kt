package com.shilapi.xcertplay.xingrui.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

class TripAndGuardTest {

    private val shanghaiZone = ZoneId.of("Asia/Shanghai")

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int, min: Int, sec: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, min, sec, 0, shanghaiZone).toInstant().toEpochMilli()

    @Test
    fun nightOwlCrossMidnightContinuousDrivingDayAndAutoSettleAfter2HoursPowerOn() {
        val dir = Files.createTempDirectory("night-owl-trip-test").toFile()
        try {
            val engine = NightOwlTripEngine(
                storageDir = dir,
                zoneId = shanghaiZone,
                fuelPricePerLiterYuan = 8.0,
            )

            // 行程 1：23:10 出发（含 5 分钟原地热车怠速 + 10 分钟 60km/h 行驶），23:25 挂 P 档
            val t0 = epochMs(2026, 6, 10, 23, 10, 0)
            engine.onTelemetrySample(
                NightOwlTripEngine.TelemetrySample(
                    timestampMs = t0,
                    speedKmh = 0f,
                    odometerKm = 10_000.0,
                    fuelLevelLiters = 40.0,
                    instantFuelRateLph = 1.2, // 怠速热车 1.2 L/h
                ),
            )
            // 5 分钟原地热车（按 20s 步进，确保不超过 30s 采样间隔）
            var ts = t0
            repeat(15) {
                ts += 20_000L
                engine.onTelemetrySample(
                    NightOwlTripEngine.TelemetrySample(
                        timestampMs = ts,
                        speedKmh = 0f,
                        odometerKm = 10_000.0,
                        fuelLevelLiters = 39.9,
                        instantFuelRateLph = 1.2,
                    ),
                )
            }
            // 10 分钟 60 km/h 行驶（10 km，瞬时油耗 4.8 L/h -> 0.8 L）
            var odo = 10_000.0
            repeat(30) {
                ts += 20_000L
                odo += (10.0 / 30.0)
                engine.onTelemetrySample(
                    NightOwlTripEngine.TelemetrySample(
                        timestampMs = ts,
                        speedKmh = 60f,
                        odometerKm = odo,
                        fuelLevelLiters = 39.1,
                        instantFuelRateLph = 4.8,
                    ),
                )
            }
            val trip1 = engine.onParkOrStrSleep(ts)
            assertNotNull(trip1)
            // 怠速 300s 耗油 0.10L + 行驶 600s 耗油 0.80L = 0.90L（全量计入原地热车！）
            assertEquals(300L, trip1!!.idleSeconds)
            assertEquals(600L, trip1.movingSeconds)
            assertEquals(10.0, trip1.distanceKm, 0.05)
            assertEquals(0.90, trip1.fuelUsedLiters, 0.03)
            assertEquals(NightOwlTripEngine.FuelMeasureMode.INSTANT_PID_CALIBRATED, trip1.measureMode)
            assertEquals("2026-06-10", engine.currentOpenDrivingDayLabel())

            val ringCard = engine.buildRingCard(trip1)
            assertEquals(5, ringCard.idleMinutes)
            assertEquals(15, ringCard.totalMinutes)
            assertTrue(ringCard.distanceRingProgress in 0.05f..1f)

            // 验证原子落盘 JSON 快照 < 4KB
            val snapFile = engine.snapshotFile()
            assertTrue(snapFile.exists())
            assertTrue("snapshot must be < 4KB", snapFile.length() <= TripAtomicJsonStore.MAX_SNAPSHOT_BYTES)

            // 模拟车机 STRMODE 彻底断电重启（新建引擎实例从快照恢复）
            // 00:15 再次通电（距离 23:25 仅 50 分钟 < 2 小时）：跨 24 点绝不封账断篇！
            val tWakeMidnight = epochMs(2026, 6, 11, 0, 15, 0)
            val engineAfterRestart = NightOwlTripEngine(
                storageDir = dir,
                zoneId = shanghaiZone,
                fuelPricePerLiterYuan = 8.0,
            )
            val powerOnMidnight = engineAfterRestart.onPowerOn(tWakeMidnight)
            assertNull("parking < 2h must NOT settle", powerOnMidnight.settledDailyReport)
            assertTrue(powerOnMidnight.resumedWithoutSettling)
            assertEquals("2026-06-10", powerOnMidnight.activeDrivingDayLabel)

            // 行程 2：00:15..00:25 开 10 km，耗油 0.70L（归入同一 2026-06-10 夜猫子驾驶日）
            var ts2 = tWakeMidnight
            var odo2 = 10_010.0
            engineAfterRestart.onTelemetrySample(
                NightOwlTripEngine.TelemetrySample(ts2, 0f, odo2, 39.1, 4.2),
            )
            repeat(30) {
                ts2 += 20_000L
                odo2 += (10.0 / 30.0)
                engineAfterRestart.onTelemetrySample(
                    NightOwlTripEngine.TelemetrySample(ts2, 60f, odo2, 38.4, 4.2),
                )
            }
            val trip2 = engineAfterRestart.onParkOrStrSleep(ts2)
            assertNotNull(trip2)
            assertEquals("2026-06-10", engineAfterRestart.currentOpenDrivingDayLabel())

            // 次日 08:30 通电（距 00:25 已停满 >= 2 小时）：自动 <10ms 封账跨午夜日报！
            val tNextMorning = epochMs(2026, 6, 11, 8, 30, 0)
            val engineMorning = NightOwlTripEngine(
                storageDir = dir,
                zoneId = shanghaiZone,
                fuelPricePerLiterYuan = 8.0,
            )
            val settledResult = engineMorning.onPowerOn(tNextMorning)
            val report = settledResult.settledDailyReport
            assertNotNull("parking >= 2h must auto settle daily report", report)
            assertEquals("2026-06-10", report!!.drivingDayLabel)
            assertEquals(2, report.tripCount)
            assertTrue("must mark crossedMidnight", report.crossedMidnight)
            assertEquals(20.0, report.totalDistanceKm, 0.1)
            assertEquals(1.60, report.totalFuelUsedLiters, 0.05)
            assertEquals(8.0, report.avgLitersPer100Km!!, 0.3)
            assertNull(engineMorning.currentOpenDrivingDayLabel())
            assertEquals(1, engineMorning.recentDailyReports().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun dualTrackFuelFallbackAutoCalibrationAndRefuelClickCalibration() {
        val dir = Files.createTempDirectory("fuel-calib-test").toFile()
        try {
            val engine = NightOwlTripEngine(storageDir = dir, tankCapacityLiters = 50.0, zoneId = shanghaiZone)

            // 场景 A：无瞬时燃油 PID，短途 6 km 回退油位估算
            val t0 = epochMs(2026, 6, 12, 9, 0, 0)
            engine.onTelemetrySample(NightOwlTripEngine.TelemetrySample(t0, 0f, 5_000.0, 45.0, instantFuelRateLph = null))
            engine.onTelemetrySample(
                NightOwlTripEngine.TelemetrySample(t0 + 20_000L, 40f, 5_003.0, 44.7, instantFuelRateLph = null),
            )
            engine.onTelemetrySample(
                NightOwlTripEngine.TelemetrySample(t0 + 40_000L, 40f, 5_006.0, 44.5, instantFuelRateLph = null),
            )
            val fallbackTrip = engine.onParkOrStrSleep(t0 + 40_000L)!!
            assertEquals(NightOwlTripEngine.FuelMeasureMode.FUEL_LEVEL_FALLBACK, fallbackTrip.measureMode)
            assertTrue(fallbackTrip.isShortTripEstimate)
            assertEquals(0.5, fallbackTrip.fuelUsedLiters, 0.01)

            // 场景 B：独立新周期测试长周期 50L 油箱液位差自动校准（真实降 12L / 150km，而原始 PID 只报 10L -> 系数上调 > 1.0）
            val dirCalib = Files.createTempDirectory("fuel-auto-calib-test").toFile()
            try {
                val calibEngine = NightOwlTripEngine(storageDir = dirCalib, tankCapacityLiters = 50.0, zoneId = shanghaiZone)
                var ts = epochMs(2026, 6, 12, 14, 0, 0)
                var odo = 5_010.0
                var fuel = 44.0
                calibEngine.onTelemetrySample(NightOwlTripEngine.TelemetrySample(ts, 60f, odo, fuel, instantFuelRateLph = 4.0))
                // 2.5 小时 @ 60 km/h = 150 km，4.0 L/h => rawPid = 10.0 L；真实油位下降 12.0 L
                val steps = 360 // 每步 25 秒 = 9000s = 2.5h
                for (i in 1..steps) {
                    ts += 25_000L
                    odo += (150.0 / steps)
                    fuel -= (12.0 / steps)
                    calibEngine.onTelemetrySample(NightOwlTripEngine.TelemetrySample(ts, 60f, odo, fuel, instantFuelRateLph = 4.0))
                }
                val autoCalib = calibEngine.currentCalibration()
                assertTrue("auto calibration factor should move upward from 1.0", autoCalib.calibrationFactor > 1.05)
                assertTrue(autoCalib.calibrationSamplesCount >= 1)
                assertNotNull(autoCalib.longTermLitersPer100Km)
                assertEquals(8.0, autoCalib.longTermLitersPer100Km!!, 0.25)

                // 场景 C：加油跳枪 3 秒手动标定（先记录基准跳枪，再行驶 400km 并跳枪实加 32L）
                calibEngine.recordRefuelClickCalibration(actualAddedLiters = 18.0, currentOdometerKm = 5_160.0)
                var odo3 = 5_160.0
                for (i in 1..400) {
                    ts += 25_000L
                    odo3 += 1.0
                    calibEngine.onTelemetrySample(
                        NightOwlTripEngine.TelemetrySample(ts, 80f, odo3, 40.0, instantFuelRateLph = 10.08),
                    )
                }
                val clickCalib = calibEngine.recordRefuelClickCalibration(
                    actualAddedLiters = 32.0,
                    currentOdometerKm = 5_560.0,
                )
                assertEquals(8.0, clickCalib.longTermLitersPer100Km!!, 0.05)
                assertEquals(5_560.0, clickCalib.lastRefuelOdometerKm!!, 0.01)
                assertTrue(clickCalib.calibrationFactor in 1.05..1.25)
            } finally {
                dirCalib.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun maintenanceLedgerTracks10000KmAnd12MonthsWithAtomicPersistence() {
        val dir = Files.createTempDirectory("maint-ledger-test").toFile()
        try {
            val startTs = epochMs(2026, 1, 1, 10, 0, 0)
            val ledger = MaintenanceLedger(storageDir = dir)
            ledger.recordServiceDone(odometerKm = 12_000.0, timestampMs = startTs, note = "首保完成")

            // 重新加载确认原子落盘有效
            val reloaded = MaintenanceLedger(storageDir = dir)
            assertTrue(reloaded.ledgerFile().exists())
            assertEquals(1, reloaded.recentHistory().size)

            // 正常期：16,500 km，第 100 天
            val normal = reloaded.evaluate(16_500.0, startTs + 100L * 86_400_000L)
            assertEquals(MaintenanceLedger.Urgency.NORMAL, normal.urgency)
            assertEquals(5_500.0, normal.remainingKm, 0.01)
            assertEquals(265, normal.remainingDays)

            // 临近保养：21,200 km（剩余 800 km <= 1,000 km）
            val dueSoon = reloaded.evaluate(21_200.0, startTs + 200L * 86_400_000L)
            assertEquals(MaintenanceLedger.Urgency.DUE_SOON, dueSoon.urgency)

            // 逾期保养：超过 365 天（即便里程未满 10,000 km）
            val overdueByTime = reloaded.evaluate(18_000.0, startTs + 370L * 86_400_000L)
            assertEquals(MaintenanceLedger.Urgency.OVERDUE, overdueByTime.urgency)
            assertTrue(overdueByTime.remainingDays < 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun activeVehicleGuardDetectsTireTempColdOilBattery12vAndUnclosedDoorWindowLeak() {
        val leakCallbacks = mutableListOf<ActiveVehicleGuard.UnclosedLeakAlert>()
        val guard = ActiveVehicleGuard(
            alertCooldownMs = 10_000L,
            onUnclosedLeakAlert = { leakCallbacks.add(it) },
        )

        // 1) 验证实车 0x2140A460..463 raw - 40 解码与 >=75°C 过热 + 0x21408006 (<118 = <11.8V) + 冷车高转速
        val flC = ActiveVehicleGuard.decodeRawTireTempCelsius(116) // 116 - 40 = 76°C (>=75°C 过热)
        val frC = ActiveVehicleGuard.decodeRawTireTempCelsius(95) // 55°C
        assertEquals(76, flC)
        assertEquals(11.6, ActiveVehicleGuard.decodeBattery12vVolts(116), 0.001)

        val alerts1 = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 1_000L,
                tireTempFlC = flC,
                tireTempFrC = frC,
                tireTempRlC = 45,
                tireTempRrC = 46,
                engineOilTempC = 38.0f,
                engineRpm = 2850,
                battery12vRaw = 116, // 11.6V < 11.8V
                fuelDoorOpen = true,
                tractionControlActive = true,
            ),
        )
        assertEquals(ActiveVehicleGuard.AlertKind.TIRE_OVERHEAT, alerts1.first().kind)
        assertTrue(alerts1.any { it.kind == ActiveVehicleGuard.AlertKind.BATTERY_12V_LOW })
        assertTrue(alerts1.any { it.kind == ActiveVehicleGuard.AlertKind.COLD_OIL_HIGH_RPM })
        assertTrue(alerts1.any { it.kind == ActiveVehicleGuard.AlertKind.FUEL_DOOR_OPEN })
        assertTrue(alerts1.any { it.kind == ActiveVehicleGuard.AlertKind.TRACTION_OR_ABS_ACTIVE })

        // 2) 同轴温差 >= 12°C（未达 75°C 过热，但前轴 62°C vs 48°C 温差 14°C）
        val alerts2 = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 2_000L,
                tireTempFlC = 62,
                tireTempFrC = 48,
                tireTempRlC = 45,
                tireTempRrC = 45,
                battery12vRaw = 140,
            ),
        )
        assertEquals(1, alerts2.size)
        assertEquals(ActiveVehicleGuard.AlertKind.TIRE_AXLE_TEMP_DELTA, alerts2.first().kind)

        // 3) 挂 P 档未开主驾门窗口检测到右后窗(15%)与后备箱未关 -> 触发报警回调与「一键升齐四窗」动作
        val alerts3 = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 5_000L,
                isGearPark = true,
                driverDoorOpen = false,
                trunkOpen = true,
                windowRrOpenPct = 15,
            ),
        )
        val leakAlert = alerts3.firstOrNull { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW }
        assertNotNull(leakAlert)
        assertTrue(leakAlert!!.showCloseAllWindowsAction)
        assertEquals(1, leakCallbacks.size)
        assertTrue(leakCallbacks.first().hasOpenWindows)
        assertTrue(leakCallbacks.first().voicePromptText.contains("右后窗"))
        assertTrue(leakCallbacks.first().voicePromptText.contains("后备箱"))

        // 4) 主驾门推开后不再触发挂 P 档未开主驾门窗内防漏锁告警
        val alertsAfterDriverDoorOpen = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 6_000L,
                isGearPark = true,
                driverDoorOpen = true,
                windowRrOpenPct = 15,
            ),
        )
        assertFalse(alertsAfterDriverDoorOpen.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
    }

    @Test
    fun unclosedDoorOrWindowAlertIsCappedAt3TimesAndSupportsManualDismissAndReset() {
        val leakCallbacks = mutableListOf<ActiveVehicleGuard.UnclosedLeakAlert>()
        val guard = ActiveVehicleGuard(
            alertCooldownMs = 10_000L,
            maxUnclosedLeakAlerts = ActiveVehicleGuard.MAX_UNCLOSED_LEAK_ALERTS,
            onUnclosedLeakAlert = { leakCallbacks.add(it) },
        )

        fun openDoorInput(ts: Long) = ActiveVehicleGuard.VehicleGuardInput(
            timestampMs = ts,
            isGearPark = true,
            driverDoorOpen = false,
            passengerDoorOpen = true,
        )

        // 第 1 次（首次检测到未关副驾门）
        val a1 = guard.evaluate(openDoorInput(1_000L))
        assertTrue(a1.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        assertEquals(1, leakCallbacks.size)

        // 冷却期内（5s < 10s）：不重复播报
        guard.evaluate(openDoorInput(6_000L))
        assertEquals(1, leakCallbacks.size)

        // 第 2 次（过 10s 冷却）
        val a2 = guard.evaluate(openDoorInput(11_000L))
        assertTrue(a2.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        assertEquals(2, leakCallbacks.size)

        // 第 3 次（再过 10s 冷却）
        val a3 = guard.evaluate(openDoorInput(21_000L))
        assertTrue(a3.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        assertEquals(3, leakCallbacks.size)

        // 第 4 次、第 5 次（达到 3 次上限后再过冷却）：彻底静默，不再播报也不再反复弹横幅
        val a4 = guard.evaluate(openDoorInput(31_000L))
        val a5 = guard.evaluate(openDoorInput(41_000L))
        assertEquals(3, leakCallbacks.size)
        assertFalse(a4.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        assertFalse(a5.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })

        // 关上副驾门后计数器清零；下次停车再出现未关门窗重新从第 1 次开始
        guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 45_000L,
                isGearPark = true,
                driverDoorOpen = false,
                passengerDoorOpen = false,
            ),
        )
        val afterReset = guard.evaluate(openDoorInput(50_000L))
        assertTrue(afterReset.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        assertEquals(4, leakCallbacks.size)

        // 用户手动点「知道了」静音当前未关状态后，即使再过冷却也不再打扰
        guard.suppressCurrentLeakAlert()
        val afterSuppress = guard.evaluate(openDoorInput(65_000L))
        assertEquals(4, leakCallbacks.size)
        assertFalse(afterSuppress.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
    }

    @Test
    fun windowClosingPercentageJitterOrPartialCloseNeverResets3AlertCapOrBreaksMute() {
        val leakCallbacks = mutableListOf<ActiveVehicleGuard.UnclosedLeakAlert>()
        val guard = ActiveVehicleGuard(
            alertCooldownMs = 10_000L,
            maxUnclosedLeakAlerts = ActiveVehicleGuard.MAX_UNCLOSED_LEAK_ALERTS,
            onUnclosedLeakAlert = { leakCallbacks.add(it) },
        )

        // 1) 挂 P 档检测到副驾门与右后窗 15% 未关 -> 第 1 次触发
        guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 1_000L,
                isGearPark = true,
                passengerDoorOpen = true,
                windowRrOpenPct = 15,
            ),
        )
        assertEquals(1, leakCallbacks.size)

        // 2) 用户点击「四窗全关」静音并开始升窗（15% -> 10% -> 5% -> 1%），百分比连续跳变绝不能击穿静音或重播
        guard.suppressCurrentLeakAlert()
        for ((ts, pct) in listOf(2_000L to 10, 3_000L to 5, 4_000L to 1)) {
            val res = guard.evaluate(
                ActiveVehicleGuard.VehicleGuardInput(
                    timestampMs = ts,
                    isGearPark = true,
                    passengerDoorOpen = true,
                    windowRrOpenPct = pct,
                ),
            )
            assertFalse(res.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })
        }
        assertEquals(1, leakCallbacks.size)

        // 3) 车窗完全关上（只剩副驾门开着，属于子集部分关闭）：同样绝不能解除静音或重置计数
        val afterPartialClose = guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 15_000L,
                isGearPark = true,
                passengerDoorOpen = true,
                windowRrOpenPct = 0,
            ),
        )
        assertEquals(1, leakCallbacks.size)
        assertFalse(afterPartialClose.any { it.kind == ActiveVehicleGuard.AlertKind.UNCLOSED_DOOR_OR_WINDOW })

        // 4) 若单次停车中又新打开了后备箱（新增风险项），允许补报第 2 次；再过冷却补报第 3 次；之后无论百分比怎么抖动均硬封顶 3 次
        guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 16_000L,
                isGearPark = true,
                passengerDoorOpen = true,
                trunkOpen = true,
            ),
        )
        assertEquals(2, leakCallbacks.size)
        guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 27_000L,
                isGearPark = true,
                passengerDoorOpen = true,
                trunkOpen = true,
            ),
        )
        assertEquals(3, leakCallbacks.size)
        // 已达 3 次上限：就算又新开一扇窗或再过多个冷却周期，单次停车严格不超过 3 次
        guard.evaluate(
            ActiveVehicleGuard.VehicleGuardInput(
                timestampMs = 40_000L,
                isGearPark = true,
                passengerDoorOpen = true,
                trunkOpen = true,
                windowFlOpenPct = 20,
            ),
        )
        assertEquals(3, leakCallbacks.size)
    }
}
