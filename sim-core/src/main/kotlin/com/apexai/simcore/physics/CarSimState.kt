package com.apexai.simcore.physics

import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.PushMode
import com.apexai.simcore.model.RaceLapRecord
import com.apexai.simcore.model.Team
import com.apexai.simcore.model.TeamOrderType
import com.apexai.simcore.model.TyreCompound

/**
 * Pre-allocated mutable simulation state for one car inside the 60Hz race loop.
 * Avoids per-frame allocations to eliminate GC pauses on mobile hardware.
 */
class CarSimState(
    val index: Int,
    val driver: Driver,
    val team: Team,
    val effectiveSpecs: CarSpecs,
    val startPosition: Int,
    initialCompound: TyreCompound,
    initialFuelKg: Double
) {
    // Frenet kinematic state
    var s: Double = 0.0
    var d: Double = 0.0
    var targetD: Double = 0.0
    var v: Double = 0.0
    var ax: Double = 0.0
    var ay: Double = 0.0
    var lateralG: Double = 0.0
    var throttle: Double = 0.0
    var brake: Double = 0.0

    // World coordinates cached after each physics step
    var worldX: Double = 0.0
    var worldY: Double = 0.0
    var heading: Double = 0.0

    // Interpolation snapshots (previous tick)
    var prevWorldX: Double = 0.0
    var prevWorldY: Double = 0.0
    var prevHeading: Double = 0.0

    // Race progression
    var lap: Int = 1 // 1-based current lap
    var lapsCompleted: Int = 0
    var totalDistance: Double = 0.0
    var status: CarStatus = CarStatus.RACING
    var dnfReason: String? = null
    var position: Int = startPosition
    var finishTimeSeconds: Double = 0.0
    var gapToLeaderSeconds: Double = 0.0
    var intervalSeconds: Double = 0.0

    // Lap timing
    var currentLapStartTime: Double = 0.0
    var lastLapSeconds: Double = 0.0
    var bestLapSeconds: Double = Double.POSITIVE_INFINITY
    var sumCompletedLapSeconds: Double = 0.0
    var lapAvgWetnessAccum: Double = 0.0
    var lapAvgWetnessSamples: Int = 0
    val lapHistory: MutableList<RaceLapRecord> = ArrayList(24)

    // Resources & tyres
    var compound: TyreCompound = initialCompound
    var tyreWear: Double = 0.0
    var tyreTempC: Double = initialCompound.optimalTempC - 8.0
    var tyreAgeLaps: Int = 0
    var fuelKg: Double = initialFuelKg
    var ersCharge: Double = 1.0 // [0, 1]
    var dirtyAirFactor: Double = 0.0
    var slipstreamFactor: Double = 0.0
    var drsEligible: Boolean = false
    var drsActive: Boolean = false
    var blueFlagActive: Boolean = false

    // Compound usage tracking for mandatory 2-dry-compound rule
    var usedDryCompoundsMask: Int = if (!initialCompound.isWetTyre) initialCompound.bitMask else 0
    var usedWetCompound: Boolean = initialCompound.isWetTyre
    var usedCompoundsOrder: MutableList<TyreCompound> = ArrayList(6)

    // Pit state
    var pitStops: Int = 0
    var pitRequested: Boolean = false
    var requestedCompound: TyreCompound? = null
    var inPitLane: Boolean = false
    var pitTimerRemaining: Double = 0.0
    var pitTotalDuration: Double = 0.0

    // Damage, incidents & penalties
    var frontWingDamage: Double = 0.0 // [0, 1]
    var penaltiesSeconds: Int = 0
    val penaltyReasons: MutableList<String> = ArrayList(4)
    var overtakesMade: Int = 0
    var incidents: Int = 0
    var mistakes: Int = 0
    var wingDamageEvents: Int = 0
    var contactCooldown: Double = 0.0
    var mistakeTimer: Double = 0.0
    var mistakeSeverity: Double = 0.0
    var lastPassedCarCooldown: Double = 0.0
    var reliabilityRollDone: Boolean = false

    // Strategy controls
    var pushMode: PushMode = PushMode.STANDARD
    var teamOrder: TeamOrderType = TeamOrderType.NONE
    var orderDisobeyed: Boolean = false
    var autoStrategyEnabled: Boolean = !team.isPlayerTeam
    var plannedPitLap: Int = 7
    var plannedNextCompound: TyreCompound = if (initialCompound == TyreCompound.SOFT) TyreCompound.HARD else TyreCompound.MEDIUM

    // Fixed-size ring buffers for real-time telemetry (no GC!)
    val traceLength = 120
    val throttleTrace = FloatArray(traceLength)
    val brakeTrace = FloatArray(traceLength)
    val speedTrace = FloatArray(traceLength)
    val tyreTempTrace = FloatArray(traceLength)
    val tyreWearTrace = FloatArray(traceLength)
    var traceCursor: Int = 0
    var traceTimer: Double = 0.0

    // 16-sector average lateral offset heatmap (apex cut visualization)
    val sectorCount = 16
    val sectorOffsetSum = DoubleArray(sectorCount)
    val sectorOffsetSamples = IntArray(sectorCount)

    // Cached genome float array (zero alloc during physics step)
    val genomeArr: FloatArray = driver.genome.toFloatArray()

    init {
        usedCompoundsOrder.add(initialCompound)
    }

    fun recordCompoundUsed(c: TyreCompound) {
        if (c.isWetTyre) {
            usedWetCompound = true
        } else {
            usedDryCompoundsMask = usedDryCompoundsMask or c.bitMask
        }
        if (usedCompoundsOrder.isEmpty() || usedCompoundsOrder.last() != c) {
            usedCompoundsOrder.add(c)
        }
    }

    fun distinctDryCompoundsUsed(): Int = Integer.bitCount(usedDryCompoundsMask)

    fun pushTelemetrySample(dt: Double, trackLength: Double) {
        traceTimer += dt
        if (traceTimer < 0.15) return
        traceTimer = 0.0

        val idx = traceCursor
        throttleTrace[idx] = throttle.toFloat()
        brakeTrace[idx] = brake.toFloat()
        speedTrace[idx] = (v * 3.6).toFloat()
        tyreTempTrace[idx] = tyreTempC.toFloat()
        tyreWearTrace[idx] = tyreWear.toFloat()
        traceCursor = (idx + 1) % traceLength

        val sec = ((s / trackLength) * sectorCount).toInt().coerceIn(0, sectorCount - 1)
        sectorOffsetSum[sec] += d
        sectorOffsetSamples[sec]++
    }

    fun averageSectorOffsets(): FloatArray {
        val out = FloatArray(sectorCount)
        for (i in 0 until sectorCount) {
            val n = sectorOffsetSamples[i]
            out[i] = if (n > 0) (sectorOffsetSum[i] / n).toFloat() else 0f
        }
        return out
    }
}
