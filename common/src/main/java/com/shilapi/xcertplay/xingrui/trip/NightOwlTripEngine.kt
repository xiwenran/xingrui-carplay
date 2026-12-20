package com.shilapi.xcertplay.xingrui.trip

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 夜猫子真实油耗日报与双轨自校准引擎（星瑞 1.5TD 50L 油箱专属）：
 * 1) 单次行程圆环卡：实时统计里程、行驶/怠速热车时长、真实油耗与每公里油费；
 * 2) 跨 24 点不断篇 + 停满 >=2 小时下次通电 <10ms 零耗电自动封账日报：
 *    熄火零后台常驻、零定时唤醒；每次挂 P 档或 STRMODE 仅做 <4KB 原子 JSON 快照落盘；
 * 3) 双轨自校准真实油耗：
 *    - 轨道 A：瞬时燃油流率 PID 全量积分（100% 计入原地怠速热车/驻车空调耗油）× 自校准系数；
 *    - 轨道 B：无瞬时燃油 PID 时单次短途回退油位估算，长周期按 50L 油箱真实液位差 / 总里程差自动校准；
 *    - 标定接口：支持加油跳枪 3 秒手动输入实加升数精准校准比例系数。
 */
class NightOwlTripEngine(
    private val storageDir: File,
    private val tankCapacityLiters: Double = DEFAULT_TANK_CAPACITY_LITERS,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val fuelPricePerLiterYuan: Double = DEFAULT_FUEL_PRICE_YUAN,
    private val settlementGapMs: Long = DEFAULT_SETTLEMENT_GAP_MS,
) {
    enum class FuelMeasureMode {
        INSTANT_PID_CALIBRATED,
        FUEL_LEVEL_FALLBACK,
    }

    data class TelemetrySample(
        val timestampMs: Long,
        val speedKmh: Float,
        val odometerKm: Double?,
        val fuelLevelLiters: Double?,
        /** 瞬时燃油流率（L/h），包含原地怠速/驻车吹空调；实车无此 PID 时传 null。 */
        val instantFuelRateLph: Double? = null,
    )

    data class SingleTripRecord(
        val startEpochMs: Long,
        val endEpochMs: Long,
        val distanceKm: Double,
        val movingSeconds: Long,
        val idleSeconds: Long,
        val fuelUsedLiters: Double,
        val rawPidFuelLiters: Double,
        val measureMode: FuelMeasureMode,
        val isShortTripEstimate: Boolean,
        val avgSpeedKmh: Double,
        val litersPer100Km: Double?,
        val costPerKmYuan: Double?,
        val totalCostYuan: Double,
    ) {
        val totalSeconds: Long get() = movingSeconds + idleSeconds
    }

    data class SingleTripRingCard(
        val distanceKm: Double,
        val totalMinutes: Int,
        val idleMinutes: Int,
        val fuelUsedLiters: Double,
        val litersPer100Km: Double?,
        val costPerKmYuan: Double?,
        val isShortTripEstimate: Boolean,
        /** 0f..1f 三个苹果圆环进度：里程环 / 油耗效率环 / 畅通(非怠速)环 */
        val distanceRingProgress: Float,
        val fuelEfficiencyRingProgress: Float,
        val smoothDrivingRingProgress: Float,
        val subtitle: String,
    )

    data class NightOwlDailyReport(
        val drivingDayLabel: String,
        val firstTripStartMs: Long,
        val lastTripEndMs: Long,
        val settledAtMs: Long,
        val tripCount: Int,
        val crossedMidnight: Boolean,
        val totalDistanceKm: Double,
        val totalMovingSeconds: Long,
        val totalIdleSeconds: Long,
        val totalFuelUsedLiters: Double,
        val avgLitersPer100Km: Double?,
        val costPerKmYuan: Double?,
        val totalCostYuan: Double,
        val calibrationFactor: Double,
    )

    data class PowerOnResult(
        val settledDailyReport: NightOwlDailyReport?,
        val activeDrivingDayLabel: String?,
        val resumedWithoutSettling: Boolean,
        val elapsedMs: Long,
    )

    data class CalibrationSnapshot(
        val calibrationFactor: Double,
        val longTermLitersPer100Km: Double?,
        val calibrationSamplesCount: Int,
        val lastRefuelOdometerKm: Double?,
        val tankCapacityLiters: Double,
    )

    private data class ActiveTripAccumulator(
        val startEpochMs: Long,
        var lastSampleMs: Long,
        val startOdometerKm: Double?,
        var lastOdometerKm: Double?,
        val startFuelLevelLiters: Double?,
        var lastFuelLevelLiters: Double?,
        var distanceKm: Double = 0.0,
        var movingSeconds: Double = 0.0,
        var idleSeconds: Double = 0.0,
        var rawPidFuelLiters: Double = 0.0,
        var hasPidSamples: Boolean = false,
    )

    private data class OpenDrivingDay(
        val drivingDayLabel: String,
        val firstTripStartMs: Long,
        var lastTripEndMs: Long,
        var tripCount: Int,
        var crossedMidnight: Boolean,
        var totalDistanceKm: Double,
        var totalMovingSeconds: Long,
        var totalIdleSeconds: Long,
        var totalFuelUsedLiters: Double,
    )

    private val lock = Any()
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    private var activeTrip: ActiveTripAccumulator? = null
    private var openDay: OpenDrivingDay? = null
    private val recentReports = ArrayDeque<NightOwlDailyReport>()

    // 双轨长周期自校准状态
    private var calibrationFactor: Double = 1.0
    private var calibrationSamplesCount: Int = 0
    private var longTermLitersPer100Km: Double? = null
    private var cycleAnchorOdometerKm: Double? = null
    private var cycleAnchorFuelLiters: Double? = null
    private var cycleAccumulatedRawPidLiters: Double = 0.0
    private var lastObservedFuelLiters: Double? = null
    private var lastRefuelOdometerKm: Double? = null
    private var rawPidSinceLastRefuelLiters: Double = 0.0

    init {
        loadSnapshotLocked()
    }

    /**
     * 下次通电瞬间调用（<10ms 零耗电封账）：
     * 若上次停车至今已停满 >=2 小时且存在未封账驾驶日，立即自动汇总封账日报并原子落盘；
     * 若停车不足 2 小时（即便跨 0 点），自动续接同一驾驶日不断篇。
     */
    fun onPowerOn(nowEpochMs: Long): PowerOnResult {
        val startedNs = System.nanoTime()
        synchronized(lock) {
            val open = openDay
            if (open != null && (nowEpochMs - open.lastTripEndMs) >= settlementGapMs) {
                val report = buildDailyReportLocked(open, settledAtMs = nowEpochMs)
                recentReports.addFirst(report)
                while (recentReports.size > MAX_RECENT_REPORTS) {
                    recentReports.removeLast()
                }
                openDay = null
                persistSnapshotLocked()
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                return PowerOnResult(
                    settledDailyReport = report,
                    activeDrivingDayLabel = null,
                    resumedWithoutSettling = false,
                    elapsedMs = elapsedMs,
                )
            }
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            return PowerOnResult(
                settledDailyReport = null,
                activeDrivingDayLabel = open?.drivingDayLabel,
                resumedWithoutSettling = open != null,
                elapsedMs = elapsedMs,
            )
        }
    }

    /** 实时喂入行程样本（建议 1Hz..5Hz 回调，零轮询）。 */
    fun onTelemetrySample(sample: TelemetrySample) {
        synchronized(lock) {
            val clampedFuel = sample.fuelLevelLiters?.coerceIn(0.0, tankCapacityLiters)
            val prevObservedFuel = lastObservedFuelLiters
            if (clampedFuel != null) {
                // 识别中途加油：液位净增超过 3.5L 重置长周期液位差校准锚点，避免污染比例系数
                if (prevObservedFuel != null && (clampedFuel - prevObservedFuel) >= REFUEL_DETECT_JUMP_LITERS) {
                    cycleAnchorFuelLiters = clampedFuel
                    cycleAnchorOdometerKm = sample.odometerKm
                    cycleAccumulatedRawPidLiters = 0.0
                }
                lastObservedFuelLiters = clampedFuel
            }

            val current = activeTrip
            if (current == null) {
                activeTrip = ActiveTripAccumulator(
                    startEpochMs = sample.timestampMs,
                    lastSampleMs = sample.timestampMs,
                    startOdometerKm = sample.odometerKm,
                    lastOdometerKm = sample.odometerKm,
                    startFuelLevelLiters = clampedFuel,
                    lastFuelLevelLiters = clampedFuel,
                )
                if (cycleAnchorFuelLiters == null && clampedFuel != null && sample.odometerKm != null) {
                    cycleAnchorFuelLiters = clampedFuel
                    cycleAnchorOdometerKm = sample.odometerKm
                }
                return
            }

            val dtMs = (sample.timestampMs - current.lastSampleMs).coerceAtLeast(0L)
            val dtSec = (dtMs / 1000.0).coerceAtMost(MAX_SAMPLE_GAP_SECONDS)
            current.lastSampleMs = sample.timestampMs

            if (dtSec > 0.0) {
                val speed = sample.speedKmh.coerceAtLeast(0f).toDouble()
                if (speed >= IDLE_SPEED_THRESHOLD_KMH) {
                    current.movingSeconds += dtSec
                } else {
                    current.idleSeconds += dtSec
                }

                // 里程优先使用总里程表差值，缺失时使用车速积分兜底
                val odo = sample.odometerKm
                val prevOdo = current.lastOdometerKm
                val stepDistKm = if (odo != null && prevOdo != null && odo >= prevOdo && (odo - prevOdo) <= 5.0) {
                    odo - prevOdo
                } else {
                    speed * (dtSec / 3600.0)
                }
                current.distanceKm += stepDistKm
                if (odo != null) current.lastOdometerKm = odo

                // 轨道 A：全量计入怠速热车与驻车空调耗油（不因车速=0跳过）
                val fuelRate = sample.instantFuelRateLph
                if (fuelRate != null && fuelRate >= 0.0 && fuelRate <= MAX_SANE_FUEL_RATE_LPH) {
                    val stepRawLiters = fuelRate * (dtSec / 3600.0)
                    current.rawPidFuelLiters += stepRawLiters
                    current.hasPidSamples = true
                    cycleAccumulatedRawPidLiters += stepRawLiters
                    rawPidSinceLastRefuelLiters += stepRawLiters
                }
            }

            if (clampedFuel != null) {
                current.lastFuelLevelLiters = clampedFuel
            }

            // 尝试触发长周期 50L 油箱液位差自动校准
            tryLongTermAutoCalibrationLocked(sample.odometerKm, clampedFuel)
        }
    }

    /**
     * 挂 P 档或收到 STRMODE 熄火前调用：
     * 结束当前单次行程、计入活跃驾驶日（跨 24 点只要间隔 <2h 自动不断篇），并执行 <4KB 原子落盘。
     */
    fun onParkOrStrSleep(parkEpochMs: Long): SingleTripRecord? {
        synchronized(lock) {
            val acc = activeTrip
            activeTrip = null
            if (acc == null) {
                persistSnapshotLocked()
                return null
            }

            val endMs = maxOf(parkEpochMs, acc.lastSampleMs)
            val movingSec = acc.movingSeconds.toLong().coerceAtLeast(0L)
            val idleSec = acc.idleSeconds.toLong().coerceAtLeast(0L)
            val distKm = acc.distanceKm.coerceAtLeast(0.0)

            val startFuel = acc.startFuelLevelLiters
            val lastFuel = acc.lastFuelLevelLiters
            val levelDelta = if (startFuel != null && lastFuel != null) {
                (startFuel - lastFuel).coerceAtLeast(0.0)
            } else {
                0.0
            }

            val mode: FuelMeasureMode
            val fuelUsedLiters: Double
            val isShortEstimate: Boolean
            if (acc.hasPidSamples) {
                mode = FuelMeasureMode.INSTANT_PID_CALIBRATED
                fuelUsedLiters = (acc.rawPidFuelLiters * calibrationFactor).coerceAtLeast(0.0)
                isShortEstimate = false
            } else {
                mode = FuelMeasureMode.FUEL_LEVEL_FALLBACK
                fuelUsedLiters = levelDelta
                isShortEstimate = distKm < SHORT_TRIP_ESTIMATE_KM
            }

            val totalSec = (movingSec + idleSec).coerceAtLeast(1L)
            val avgSpeed = distKm / (totalSec / 3600.0)
            val lPer100 = if (distKm >= MIN_DISTANCE_FOR_CONSUMPTION_KM) {
                (fuelUsedLiters / distKm) * 100.0
            } else {
                null
            }
            val totalCost = fuelUsedLiters * fuelPricePerLiterYuan
            val costPerKm = if (distKm >= MIN_DISTANCE_FOR_CONSUMPTION_KM) {
                totalCost / distKm
            } else {
                null
            }

            val record = SingleTripRecord(
                startEpochMs = acc.startEpochMs,
                endEpochMs = endMs,
                distanceKm = distKm,
                movingSeconds = movingSec,
                idleSeconds = idleSec,
                fuelUsedLiters = fuelUsedLiters,
                rawPidFuelLiters = acc.rawPidFuelLiters,
                measureMode = mode,
                isShortTripEstimate = isShortEstimate,
                avgSpeedKmh = avgSpeed,
                litersPer100Km = lPer100,
                costPerKmYuan = costPerKm,
                totalCostYuan = totalCost,
            )

            mergeIntoOpenDrivingDayLocked(record)
            persistSnapshotLocked()
            return record
        }
    }

    /**
     * 加油跳枪 3 秒手动标定接口：
     * 车主加满跳枪后填入本次实加升数与当前总里程，立即精准标定长周期油耗与自校准比例系数。
     */
    fun recordRefuelClickCalibration(
        actualAddedLiters: Double,
        currentOdometerKm: Double,
        currentFuelLevelLiters: Double = tankCapacityLiters,
    ): CalibrationSnapshot {
        require(actualAddedLiters in 1.0..(tankCapacityLiters * 1.15)) {
            "实加升数超出合理油箱范围"
        }
        require(currentOdometerKm >= 0.0) { "总里程不能为负" }

        synchronized(lock) {
            val prevRefuelOdo = lastRefuelOdometerKm
            if (prevRefuelOdo != null && currentOdometerKm > prevRefuelOdo) {
                val deltaKm = currentOdometerKm - prevRefuelOdo
                if (deltaKm >= MIN_REFUEL_CALIBRATION_KM) {
                    longTermLitersPer100Km = (actualAddedLiters / deltaKm) * 100.0
                }
            }
            if (rawPidSinceLastRefuelLiters >= MIN_PID_LITERS_FOR_CALIBRATION) {
                val measuredRatio = (actualAddedLiters / rawPidSinceLastRefuelLiters)
                    .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
                calibrationFactor = if (calibrationSamplesCount == 0) {
                    measuredRatio
                } else {
                    (calibrationFactor * 0.4 + measuredRatio * 0.6)
                        .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
                }
                calibrationSamplesCount++
            }

            // 跳枪后复位新周期锚点
            lastRefuelOdometerKm = currentOdometerKm
            rawPidSinceLastRefuelLiters = 0.0
            cycleAnchorOdometerKm = currentOdometerKm
            cycleAnchorFuelLiters = currentFuelLevelLiters.coerceIn(0.0, tankCapacityLiters)
            cycleAccumulatedRawPidLiters = 0.0
            lastObservedFuelLiters = cycleAnchorFuelLiters

            persistSnapshotLocked()
            return currentCalibrationLocked()
        }
    }

    fun buildRingCard(record: SingleTripRecord): SingleTripRingCard {
        val totalMin = ((record.totalSeconds + 30L) / 60L).toInt().coerceAtLeast(1)
        val idleMin = ((record.idleSeconds + 30L) / 60L).toInt().coerceAtLeast(0)
        val distProgress = (record.distanceKm / 30.0).toFloat().coerceIn(0.05f, 1f)
        // 越低油耗圆环越饱满：5.5L/100km -> 1.0, 14.0L/100km -> 0.15
        val fuelProgress = record.litersPer100Km?.let { l100 ->
            (1.0 - ((l100 - 5.5) / 10.0)).toFloat().coerceIn(0.15f, 1f)
        } ?: 0.5f
        val smoothProgress = if (record.totalSeconds > 0L) {
            (record.movingSeconds.toFloat() / record.totalSeconds.toFloat()).coerceIn(0.05f, 1f)
        } else {
            1f
        }
        val subtitle = when {
            record.isShortTripEstimate -> "油位估算参考 · 含原地热车 ${idleMin} 分钟"
            record.measureMode == FuelMeasureMode.INSTANT_PID_CALIBRATED ->
                "瞬时燃油自校准 ×${String.format(Locale.US, "%.2f", calibrationFactor)} · 含怠速 ${idleMin} 分钟"
            else -> "油箱液位核对 · 含怠速 ${idleMin} 分钟"
        }
        return SingleTripRingCard(
            distanceKm = record.distanceKm,
            totalMinutes = totalMin,
            idleMinutes = idleMin,
            fuelUsedLiters = record.fuelUsedLiters,
            litersPer100Km = record.litersPer100Km,
            costPerKmYuan = record.costPerKmYuan,
            isShortTripEstimate = record.isShortTripEstimate,
            distanceRingProgress = distProgress,
            fuelEfficiencyRingProgress = fuelProgress,
            smoothDrivingRingProgress = smoothProgress,
            subtitle = subtitle,
        )
    }

    fun currentCalibration(): CalibrationSnapshot = synchronized(lock) { currentCalibrationLocked() }

    fun recentDailyReports(): List<NightOwlDailyReport> = synchronized(lock) { recentReports.toList() }

    fun currentOpenDrivingDayLabel(): String? = synchronized(lock) { openDay?.drivingDayLabel }

    fun snapshotFile(): File = File(storageDir, SNAPSHOT_FILE_NAME)

    private fun tryLongTermAutoCalibrationLocked(odometerKm: Double?, currentFuelLiters: Double?) {
        val anchorOdo = cycleAnchorOdometerKm ?: return
        val anchorFuel = cycleAnchorFuelLiters ?: return
        val odo = odometerKm ?: return
        val fuel = currentFuelLiters ?: return

        val deltaFuel = anchorFuel - fuel
        val deltaKm = odo - anchorOdo
        if (deltaFuel >= AUTO_CALIBRATION_MIN_FUEL_DELTA_LITERS && deltaKm >= AUTO_CALIBRATION_MIN_DISTANCE_KM) {
            longTermLitersPer100Km = (deltaFuel / deltaKm) * 100.0
            if (cycleAccumulatedRawPidLiters >= MIN_PID_LITERS_FOR_CALIBRATION) {
                val measuredRatio = (deltaFuel / cycleAccumulatedRawPidLiters)
                    .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
                calibrationFactor = (calibrationFactor * 0.65 + measuredRatio * 0.35)
                    .coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
                calibrationSamplesCount++
            }
            // 前推窗口锚点，进入下一个 10L / 100km 自校准周期
            cycleAnchorOdometerKm = odo
            cycleAnchorFuelLiters = fuel
            cycleAccumulatedRawPidLiters = 0.0
        }
    }

    private fun mergeIntoOpenDrivingDayLocked(record: SingleTripRecord) {
        val existing = openDay
        if (existing != null && (record.startEpochMs - existing.lastTripEndMs) >= settlementGapMs) {
            // 若调用方未先调 onPowerOn 直接跨 >2h 产生新行程，先封账旧驾驶日
            val settled = buildDailyReportLocked(existing, settledAtMs = record.startEpochMs)
            recentReports.addFirst(settled)
            while (recentReports.size > MAX_RECENT_REPORTS) {
                recentReports.removeLast()
            }
            openDay = null
        }

        val currentOpen = openDay
        val startDay = formatLocalDate(record.startEpochMs)
        val endDay = formatLocalDate(record.endEpochMs)
        if (currentOpen == null) {
            openDay = OpenDrivingDay(
                drivingDayLabel = startDay,
                firstTripStartMs = record.startEpochMs,
                lastTripEndMs = record.endEpochMs,
                tripCount = 1,
                crossedMidnight = startDay != endDay,
                totalDistanceKm = record.distanceKm,
                totalMovingSeconds = record.movingSeconds,
                totalIdleSeconds = record.idleSeconds,
                totalFuelUsedLiters = record.fuelUsedLiters,
            )
        } else {
            currentOpen.lastTripEndMs = maxOf(currentOpen.lastTripEndMs, record.endEpochMs)
            currentOpen.tripCount += 1
            if (endDay != currentOpen.drivingDayLabel || startDay != currentOpen.drivingDayLabel) {
                currentOpen.crossedMidnight = true
            }
            currentOpen.totalDistanceKm += record.distanceKm
            currentOpen.totalMovingSeconds += record.movingSeconds
            currentOpen.totalIdleSeconds += record.idleSeconds
            currentOpen.totalFuelUsedLiters += record.fuelUsedLiters
        }
    }

    private fun buildDailyReportLocked(open: OpenDrivingDay, settledAtMs: Long): NightOwlDailyReport {
        val avgL100 = if (open.totalDistanceKm >= MIN_DISTANCE_FOR_CONSUMPTION_KM) {
            (open.totalFuelUsedLiters / open.totalDistanceKm) * 100.0
        } else {
            null
        }
        val totalCost = open.totalFuelUsedLiters * fuelPricePerLiterYuan
        val costPerKm = if (open.totalDistanceKm >= MIN_DISTANCE_FOR_CONSUMPTION_KM) {
            totalCost / open.totalDistanceKm
        } else {
            null
        }
        return NightOwlDailyReport(
            drivingDayLabel = open.drivingDayLabel,
            firstTripStartMs = open.firstTripStartMs,
            lastTripEndMs = open.lastTripEndMs,
            settledAtMs = settledAtMs,
            tripCount = open.tripCount,
            crossedMidnight = open.crossedMidnight,
            totalDistanceKm = open.totalDistanceKm,
            totalMovingSeconds = open.totalMovingSeconds,
            totalIdleSeconds = open.totalIdleSeconds,
            totalFuelUsedLiters = open.totalFuelUsedLiters,
            avgLitersPer100Km = avgL100,
            costPerKmYuan = costPerKm,
            totalCostYuan = totalCost,
            calibrationFactor = calibrationFactor,
        )
    }

    private fun currentCalibrationLocked(): CalibrationSnapshot = CalibrationSnapshot(
        calibrationFactor = calibrationFactor,
        longTermLitersPer100Km = longTermLitersPer100Km,
        calibrationSamplesCount = calibrationSamplesCount,
        lastRefuelOdometerKm = lastRefuelOdometerKm,
        tankCapacityLiters = tankCapacityLiters,
    )

    private fun formatLocalDate(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate().format(dateFormatter)

    private fun persistSnapshotLocked() {
        var keepReports = recentReports.size
        while (true) {
            val payload = LinkedHashMap<String, Any?>().apply {
                put("v", 1)
                put("cf", round4(calibrationFactor))
                put("cc", calibrationSamplesCount)
                put("lt", longTermLitersPer100Km?.let(::round3))
                put("cao", cycleAnchorOdometerKm?.let(::round3))
                put("caf", cycleAnchorFuelLiters?.let(::round3))
                put("cap", round4(cycleAccumulatedRawPidLiters))
                put("lof", lastObservedFuelLiters?.let(::round3))
                put("lro", lastRefuelOdometerKm?.let(::round3))
                put("rpr", round4(rawPidSinceLastRefuelLiters))
                put(
                    "open",
                    openDay?.let { o ->
                        mapOf(
                            "d" to o.drivingDayLabel,
                            "fs" to o.firstTripStartMs,
                            "le" to o.lastTripEndMs,
                            "tc" to o.tripCount,
                            "cm" to o.crossedMidnight,
                            "km" to round3(o.totalDistanceKm),
                            "ms" to o.totalMovingSeconds,
                            "is" to o.totalIdleSeconds,
                            "fl" to round4(o.totalFuelUsedLiters),
                        )
                    },
                )
                put(
                    "rep",
                    recentReports.take(keepReports).map { r ->
                        mapOf(
                            "d" to r.drivingDayLabel,
                            "fs" to r.firstTripStartMs,
                            "le" to r.lastTripEndMs,
                            "sa" to r.settledAtMs,
                            "tc" to r.tripCount,
                            "cm" to r.crossedMidnight,
                            "km" to round3(r.totalDistanceKm),
                            "ms" to r.totalMovingSeconds,
                            "is" to r.totalIdleSeconds,
                            "fl" to round4(r.totalFuelUsedLiters),
                            "cf" to round4(r.calibrationFactor),
                        )
                    },
                )
            }
            val json = TripAtomicJsonStore.encode(payload)
            if (json.toByteArray(Charsets.UTF_8).size <= TripAtomicJsonStore.MAX_SNAPSHOT_BYTES || keepReports == 0) {
                TripAtomicJsonStore.writeAtomicJson(
                    baseDir = storageDir,
                    fileName = SNAPSHOT_FILE_NAME,
                    jsonText = json,
                    maxBytes = TripAtomicJsonStore.MAX_SNAPSHOT_BYTES,
                )
                return
            }
            keepReports--
        }
    }

    private fun loadSnapshotLocked() {
        val raw = TripAtomicJsonStore.readJsonIfPresent(storageDir, SNAPSHOT_FILE_NAME) ?: return
        val root = runCatching { TripAtomicJsonStore.parseObject(raw) }.getOrNull() ?: return
        calibrationFactor = root.asDouble("cf")?.coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR) ?: 1.0
        calibrationSamplesCount = root.asInt("cc")?.coerceAtLeast(0) ?: 0
        longTermLitersPer100Km = root.asDouble("lt")
        cycleAnchorOdometerKm = root.asDouble("cao")
        cycleAnchorFuelLiters = root.asDouble("caf")
        cycleAccumulatedRawPidLiters = root.asDouble("cap")?.coerceAtLeast(0.0) ?: 0.0
        lastObservedFuelLiters = root.asDouble("lof")
        lastRefuelOdometerKm = root.asDouble("lro")
        rawPidSinceLastRefuelLiters = root.asDouble("rpr")?.coerceAtLeast(0.0) ?: 0.0

        @Suppress("UNCHECKED_CAST")
        val openMap = root["open"] as? Map<String, Any?>
        if (openMap != null) {
            val label = openMap["d"] as? String
            val fs = openMap.asLong("fs")
            val le = openMap.asLong("le")
            if (label != null && fs != null && le != null) {
                openDay = OpenDrivingDay(
                    drivingDayLabel = label,
                    firstTripStartMs = fs,
                    lastTripEndMs = le,
                    tripCount = openMap.asInt("tc") ?: 1,
                    crossedMidnight = openMap["cm"] as? Boolean ?: false,
                    totalDistanceKm = openMap.asDouble("km") ?: 0.0,
                    totalMovingSeconds = openMap.asLong("ms") ?: 0L,
                    totalIdleSeconds = openMap.asLong("is") ?: 0L,
                    totalFuelUsedLiters = openMap.asDouble("fl") ?: 0.0,
                )
            }
        }

        recentReports.clear()
        val repList = root["rep"] as? List<*>
        repList?.forEach { item ->
            @Suppress("UNCHECKED_CAST")
            val m = item as? Map<String, Any?> ?: return@forEach
            val label = m["d"] as? String ?: return@forEach
            val fs = m.asLong("fs") ?: return@forEach
            val le = m.asLong("le") ?: return@forEach
            val sa = m.asLong("sa") ?: le
            val km = m.asDouble("km") ?: 0.0
            val fl = m.asDouble("fl") ?: 0.0
            val l100 = if (km >= MIN_DISTANCE_FOR_CONSUMPTION_KM) (fl / km) * 100.0 else null
            val cost = fl * fuelPricePerLiterYuan
            val cpk = if (km >= MIN_DISTANCE_FOR_CONSUMPTION_KM) cost / km else null
            recentReports.addLast(
                NightOwlDailyReport(
                    drivingDayLabel = label,
                    firstTripStartMs = fs,
                    lastTripEndMs = le,
                    settledAtMs = sa,
                    tripCount = m.asInt("tc") ?: 1,
                    crossedMidnight = m["cm"] as? Boolean ?: false,
                    totalDistanceKm = km,
                    totalMovingSeconds = m.asLong("ms") ?: 0L,
                    totalIdleSeconds = m.asLong("is") ?: 0L,
                    totalFuelUsedLiters = fl,
                    avgLitersPer100Km = l100,
                    costPerKmYuan = cpk,
                    totalCostYuan = cost,
                    calibrationFactor = m.asDouble("cf") ?: 1.0,
                ),
            )
        }
    }

    private fun round3(v: Double): Double = kotlin.math.round(v * 1000.0) / 1000.0
    private fun round4(v: Double): Double = kotlin.math.round(v * 10000.0) / 10000.0

    private fun Map<String, Any?>.asDouble(key: String): Double? = (this[key] as? Number)?.toDouble()
    private fun Map<String, Any?>.asLong(key: String): Long? = (this[key] as? Number)?.toLong()
    private fun Map<String, Any?>.asInt(key: String): Int? = (this[key] as? Number)?.toInt()

    companion object {
        const val SNAPSHOT_FILE_NAME = "night_owl_trip_snapshot.json"
        const val DEFAULT_TANK_CAPACITY_LITERS = 50.0
        const val DEFAULT_FUEL_PRICE_YUAN = 7.80
        const val DEFAULT_SETTLEMENT_GAP_MS = 2L * 60L * 60L * 1000L // 2 小时
        const val IDLE_SPEED_THRESHOLD_KMH = 1.5
        const val SHORT_TRIP_ESTIMATE_KM = 15.0
        const val MIN_DISTANCE_FOR_CONSUMPTION_KM = 0.2
        const val AUTO_CALIBRATION_MIN_FUEL_DELTA_LITERS = 10.0
        const val AUTO_CALIBRATION_MIN_DISTANCE_KM = 100.0
        const val MIN_REFUEL_CALIBRATION_KM = 30.0
        const val MIN_PID_LITERS_FOR_CALIBRATION = 2.0
        const val REFUEL_DETECT_JUMP_LITERS = 3.5
        const val MIN_CALIBRATION_FACTOR = 0.70
        const val MAX_CALIBRATION_FACTOR = 1.35
        const val MAX_SAMPLE_GAP_SECONDS = 30.0
        const val MAX_SANE_FUEL_RATE_LPH = 60.0
        const val MAX_RECENT_REPORTS = 7
    }
}
