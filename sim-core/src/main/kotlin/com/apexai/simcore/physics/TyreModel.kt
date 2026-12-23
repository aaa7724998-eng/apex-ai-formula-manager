package com.apexai.simcore.physics

import com.apexai.simcore.model.TyreCompound
import kotlin.math.abs

/**
 * Models tyre operating temperature windows, non-linear wear cliff,
 * and severe mismatch penalties for slicks on wet tracks or wets on dry tracks.
 */
object TyreModel {

    /**
     * Returns net grip multiplier for the compound given wear [0, 1], temp (C), and local wetness [0, 1].
     */
    fun computeGrip(
        compound: TyreCompound,
        wear: Double,
        tempC: Double,
        localWetness: Double
    ): Double {
        val w = wear.coerceIn(0.0, 1.0)
        val wet = localWetness.coerceIn(0.0, 1.0)

        // 1. Non-linear wear cliff: mild linear degradation up to cliffThreshold, steep cubic cliff after
        val wearLoss = if (w <= compound.cliffThreshold) {
            w * 0.13
        } else {
            val pre = compound.cliffThreshold * 0.13
            val excess = (w - compound.cliffThreshold) / (1.0 - compound.cliffThreshold).coerceAtLeast(0.05)
            pre + excess * 0.24 + excess * excess * 0.34
        }
        val wearFactor = (1.0 - wearLoss).coerceAtLeast(0.46)

        // 2. Operating temperature window penalty
        val tempDelta = abs(tempC - compound.optimalTempC)
        val excessTemp = (tempDelta - compound.tempWindowHalfWidthC).coerceAtLeast(0.0)
        val tempPenalty = (excessTemp * 0.0085 + excessTemp * excessTemp * 0.00028).coerceAtMost(0.30)
        val tempFactor = 1.0 - tempPenalty

        // 3. Compound vs track surface wetness mismatch
        val surfaceFactor = when (compound) {
            TyreCompound.SOFT, TyreCompound.MEDIUM, TyreCompound.HARD -> {
                if (wet <= 0.10) 1.0
                else {
                    // Slicks lose grip rapidly in standing water (aquaplaning)
                    val x = ((wet - 0.10) / 0.90).coerceIn(0.0, 1.0)
                    (1.0 - x * 0.34 - x * x * 0.28).coerceAtLeast(0.40)
                }
            }
            TyreCompound.INTER -> {
                when {
                    wet < 0.12 -> 0.86 + (wet / 0.12) * 0.14
                    wet <= 0.65 -> 1.00
                    else -> {
                        val x = ((wet - 0.65) / 0.35).coerceIn(0.0, 1.0)
                        1.00 - x * 0.20
                    }
                }
            }
            TyreCompound.WET -> {
                when {
                    wet < 0.32 -> 0.78 + (wet / 0.32) * 0.22
                    else -> 1.01
                }
            }
        }

        return (compound.baseGrip * wearFactor * tempFactor * surfaceFactor).coerceIn(0.35, 1.15)
    }

    /**
     * Returns tyre wear increment for one physics step.
     */
    fun computeWearDelta(
        compound: TyreCompound,
        distanceMeters: Double,
        asphaltRoughness: Double,
        lateralG: Double,
        pushWearFactor: Double,
        chassisTyrePreservation: Double,
        driverSmoothness: Double,
        tempC: Double,
        localWetness: Double,
        exitHeatBias: Double
    ): Double {
        val distKm = distanceMeters / 1000.0
        val wet = localWetness.coerceIn(0.0, 1.0)

        // Mismatch thermal abrasion (wet tyres shred on dry asphalt!)
        val mismatchMult = when (compound) {
            TyreCompound.WET -> when {
                wet < 0.08 -> 4.35
                wet < 0.25 -> 2.75
                wet < 0.45 -> 1.45
                else -> 0.92
            }
            TyreCompound.INTER -> when {
                wet < 0.08 -> 3.15
                wet < 0.22 -> 1.75
                else -> 0.95
            }
            else -> if (wet > 0.40) 0.72 else 1.0
        }

        // Overheating amplifies degradation
        val overheat = (tempC - (compound.optimalTempC + compound.tempWindowHalfWidthC)).coerceAtLeast(0.0)
        val tempMult = 1.0 + overheat * 0.028

        val chassisSave = 1.0 - ((chassisTyrePreservation - 75.0) / 100.0) * 0.32
        val driverSave = 1.0 - ((driverSmoothness - 65.0) / 100.0) * 0.26
        val cornerLoad = 0.70 + (lateralG / 3.8).coerceIn(0.0, 1.45) * 0.65

        return distKm *
            compound.wearRatePerKm *
            asphaltRoughness *
            cornerLoad *
            pushWearFactor *
            mismatchMult *
            tempMult *
            chassisSave.coerceIn(0.68, 1.25) *
            driverSave.coerceIn(0.72, 1.22) *
            (1.0 + exitHeatBias * 0.22)
    }

    /**
     * Updates tyre surface temperature (C) smoothly with zero allocations.
     */
    fun updateTemperature(
        compound: TyreCompound,
        currentTempC: Double,
        trackTempC: Double,
        speedMs: Double,
        lateralG: Double,
        throttle: Double,
        dirtyAirFactor: Double,
        pushHeatFactor: Double,
        localWetness: Double,
        exitHeatBias: Double,
        dt: Double
    ): Double {
        val wet = localWetness.coerceIn(0.0, 1.0)
        val energyHeat = (
            lateralG * 6.8 +
                throttle * 12.0 +
                speedMs * 0.14 +
                dirtyAirFactor * 11.5 +
                exitHeatBias * 7.5
            ) * pushHeatFactor

        // Dry running massively overheats wet/inter tread blocks
        val dryTreadHeat = when (compound) {
            TyreCompound.WET -> if (wet < 0.28) (0.28 - wet) * 145.0 else 0.0
            TyreCompound.INTER -> if (wet < 0.14) (0.14 - wet) * 155.0 else 0.0
            else -> 0.0
        }

        // Standing water rapidly cools slick tyres below their working window
        val waterCooling = when (compound) {
            TyreCompound.SOFT, TyreCompound.MEDIUM, TyreCompound.HARD -> wet * 42.0
            TyreCompound.INTER -> wet * 14.0
            TyreCompound.WET -> wet * 8.0
        }

        val targetTemp = (trackTempC + 28.0 + energyHeat + dryTreadHeat - waterCooling).coerceIn(28.0, 152.0)
        val responseRate = if (targetTemp > currentTempC) 0.18 else 0.12
        return (currentTempC + (targetTemp - currentTempC) * responseRate * dt).coerceIn(25.0, 155.0)
    }

    /** Best theoretical tyre compound for current wetness. */
    fun idealCompoundForWetness(wetness: Double): TyreCompound = when {
        wetness >= 0.62 -> TyreCompound.WET
        wetness >= 0.22 -> TyreCompound.INTER
        else -> TyreCompound.MEDIUM
    }

    /** Rough dry-race stint life expectation in laps based on wear rate. */
    fun expectedStintLaps(compound: TyreCompound, trackLengthMeters: Double, roughness: Double): Double {
        val lapKm = trackLengthMeters / 1000.0
        val wearPerLap = lapKm * compound.wearRatePerKm * roughness * 1.12
        return (compound.cliffThreshold / wearPerLap.coerceAtLeast(0.01))
    }
}
