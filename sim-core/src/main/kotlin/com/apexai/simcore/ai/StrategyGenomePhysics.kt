package com.apexai.simcore.ai

import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.DriverDna
import com.apexai.simcore.model.DriverPersonality
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.physics.RaceEngine

/**
 * Maps each driver's unique DNA, personality, and TrainingFocus to
 * physically grounded strategy tendencies across all 8 genome dimensions.
 */
object StrategyGenomePhysics {

    /**
     * Computes the driver's natural style target [0.05..0.95] across the 8 evolvable dimensions.
     * Note: Evolution does NOT teleport to this target — drivers explore with momentum and
     * real physics reward feedback from lap times, tyre wear, overtakes, and incidents.
     */
    fun computeStylePrior(
        dna: DriverDna,
        personality: DriverPersonality,
        focus: TrainingFocus,
        asphaltRoughness: Double = 1.05
    ): FloatArray {
        val base = FloatArray(StrategyGenome.DIMENSIONS)
        base[0] = RaceEngine.computeIdealBrakingOffset(dna.consistency, dna.pace).toFloat()
        base[1] = RaceEngine.computeIdealApexBias(dna.consistency, dna.smoothness).toFloat()
        base[2] = RaceEngine.computeIdealExitThrottle(dna.smoothness, dna.pace).toFloat()
        base[3] = RaceEngine.computeIdealLiftAndCoast(dna.smoothness, asphaltRoughness).toFloat()
        base[4] = (0.18 + (dna.overtaking / 100.0) * 0.42 + (personality.aggression / 100.0) * 0.30).toFloat()
        base[5] = (0.18 + (dna.defending / 100.0) * 0.40 + (personality.ego / 100.0) * 0.28).toFloat()
        base[6] = (0.22 + (dna.smoothness / 100.0) * 0.44 + ((100.0 - personality.risk) / 100.0) * 0.20).toFloat()
        base[7] = RaceEngine.computeIdealWetCaution(dna.wet).toFloat()

        // Training focus gently biases the coaching direction
        when (focus) {
            TrainingFocus.BALANCED -> Unit
            TrainingFocus.ONE_LAP_PACE -> {
                base[0] += 0.08f
                base[1] += 0.07f
                base[2] += 0.08f
                base[3] -= 0.09f
            }
            TrainingFocus.TYRE_MASTERY -> {
                base[2] -= 0.08f
                base[3] += 0.14f
                base[6] += 0.12f
            }
            TrainingFocus.RACECRAFT -> {
                base[4] += 0.14f
                base[5] += 0.13f
                base[0] += 0.05f
            }
            TrainingFocus.WET_SPECIALIST -> {
                base[7] -= 0.15f
                base[1] -= 0.05f
                base[3] += 0.04f
            }
        }

        for (i in base.indices) {
            base[i] = base[i].coerceIn(0.05f, 0.95f)
        }
        return base
    }

    /** Human-readable driving style archetype derived from the driver's evolved 8D genome. */
    fun classifyArchetype(driver: Driver): String {
        val g = driver.genome
        return when {
            g.brakingPointOffset > 0.68f && g.overtakeRiskThreshold > 0.65f -> "Late-Brake Charger"
            g.liftAndCoastRatio > 0.64f && g.pitWindowBias > 0.62f -> "Tyre Whisperer"
            g.defendWeaveBias > 0.66f -> "Iron Wall Defender"
            g.apexCutBias > 0.68f && g.exitThrottleAggression > 0.65f -> "Kerb Apex Hunter"
            g.wetWeatherCaution < 0.34f -> "Rain Master"
            g.pitWindowBias < 0.35f -> "Undercut Tactician"
            else -> "Balanced All-Rounder"
        }
    }

    /** Mean Euclidean distance from neutral baseline [0.5]*8 (measures style specialization). */
    fun specializationScore(genome: StrategyGenome): Float {
        val a = genome.toFloatArray()
        var sumSq = 0.0
        for (v in a) {
            val d = v - 0.5
            sumSq += d * d
        }
        return kotlin.math.sqrt(sumSq / a.size).toFloat()
    }
}
