package com.apexai.simcore.ai

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.DriverRaceResult
import com.apexai.simcore.model.GenomeSnapshot
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.TrainingFocus
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Post-race Evolution Strategies (ES) engine with momentum and personal-best attraction.
 * Evolves each driver's 8D StrategyGenome based on real lap pace, tyre preservation,
 * finishing gain, overtakes, and mistake/incident penalties.
 */
object EvolutionEngine {

    /** Computes a scalar race performance reward for a driver relative to the field. */
    fun computeReward(
        result: DriverRaceResult,
        fieldMeanLap: Double,
        totalCars: Int
    ): Double {
        if (result.avgLapSeconds <= 0.0 || fieldMeanLap <= 0.0) return -3.0
        // Primary signal: lap time advantage vs field mean (seconds faster = higher reward)
        val paceReward = (fieldMeanLap - result.avgLapSeconds) * 2.1
        // Position gain bonus (overcoming grid slot)
        val posGainReward = (result.startPosition - result.finishPosition) * 0.14
        // Finish position base
        val finishBonus = (totalCars - result.finishPosition).toDouble() / totalCars.toDouble() * 1.4
        // Tyre management efficiency
        val tyreBonus = (1.0 - result.remainingTyreWear) * 0.55
        // Racecraft overtakes
        val overtakeBonus = result.overtakesMade * 0.08
        // Penalties for mistakes, wing damage, steward penalties, and DNF
        val mistakePenalty = result.mistakes * 0.45 +
            result.incidents * 0.85 +
            result.wingDamageEvents * 0.60 +
            result.penaltiesSeconds * 0.08 +
            if (result.status == CarStatus.DNF) 2.6 else 0.0

        return paceReward + posGainReward + finishBonus + tyreBonus + overtakeBonus - mistakePenalty
    }

    /**
     * Updates all participating drivers' 8D StrategyGenomes after a race.
     * Supports player principalImpactMultiplier to accelerate player team evolution.
     */
    fun evolveAfterRace(
        drivers: List<Driver>,
        raceResult: RaceResult,
        season: Int,
        raceNumber: Int,
        playerTeamId: String?,
        principalImpactMultiplier: Double,
        asphaltRoughness: Double,
        rng: DeterministicRng,
        maxHistorySize: Int = 40
    ): List<Driver> {
        val validLaps = raceResult.results
            .filter { it.avgLapSeconds > 0.0 && it.status == CarStatus.FINISHED }
            .map { it.avgLapSeconds }
        val fieldMeanLap = if (validLaps.isNotEmpty()) validLaps.average() else 75.0
        val resultById = raceResult.results.associateBy { it.driverId }

        return drivers.map { drv ->
            val res = resultById[drv.id] ?: return@map drv
            val reward = computeReward(res, fieldMeanLap, raceResult.results.size)
            val isPlayerDriver = playerTeamId != null && drv.teamId == playerTeamId
            val principalBoost = if (isPlayerDriver) {
                0.85 + principalImpactMultiplier.coerceIn(1.0, 2.5) * 0.25
            } else {
                1.0
            }

            val cur = drv.genome.toFloatArray()
            val bestArr = drv.bestGenome.toFloatArray()
            val mom = if (drv.evolutionMomentum.size == StrategyGenome.DIMENSIONS) {
                drv.evolutionMomentum.toFloatArray()
            } else {
                FloatArray(StrategyGenome.DIMENSIONS)
            }

            val prior = StrategyGenomePhysics.computeStylePrior(
                dna = drv.dna,
                personality = drv.personality,
                focus = drv.trainingFocus,
                asphaltRoughness = asphaltRoughness
            )

            // Update personal best and compute reward-delta vs previous race
            val prevReward = drv.genomeHistory.lastOrNull()?.reward ?: -1000.0
            val hasPrev = prevReward > -999.0
            val improvedOverPrev = hasPrev && reward > prevReward
            val regressedOverPrev = hasPrev && reward < prevReward
            val hasBest = drv.bestReward > -999.0
            val improvedBest = reward > drv.bestReward
            val newBestReward = if (improvedBest) reward else drv.bestReward
            val newBestGenome = if (improvedBest) drv.genome else drv.bestGenome

            // Learning rate adapts to feedback attribute, training focus, and principal boost
            val feedbackFactor = 0.72 + (drv.dna.feedback / 100.0) * 0.56
            val lr = (0.145 * feedbackFactor * principalBoost).toFloat()
            val exploreSigma = (0.016 * (1.15 - drv.dna.consistency / 140.0) * if (improvedBest) 0.70 else 1.25).toFloat()
            val momentumFactor = when {
                improvedOverPrev -> 0.65f
                regressedOverPrev -> -0.25f
                else -> 0.52f
            }

            // Pull harder toward personal best if current race regressed
            val bestPull = when {
                improvedBest -> 0.0f
                regressedOverPrev -> 0.28f
                else -> 0.18f
            }

            val updated = FloatArray(StrategyGenome.DIMENSIONS)
            for (d in 0 until StrategyGenome.DIMENSIONS) {
                // Gradient combines:
                // 1) Coach/DNA natural affinity gradient (emergent specialization toward driver's strengths)
                // 2) Personal best anchor if current race regressed
                // 3) Mistake suppression (reduce aggressive dimensions after mistakes/incidents)
                var grad = (prior[d] - cur[d]) * 0.90f
                if (!improvedBest && hasBest) {
                    grad += (bestArr[d] - cur[d]) * bestPull
                }
                if (res.mistakes > 0 && (d == 0 || d == 1 || d == 2)) {
                    grad -= 0.06f * res.mistakes.coerceAtMost(3)
                }
                if (res.incidents > 0 && (d == 4 || d == 5)) {
                    grad -= 0.07f * res.incidents.coerceAtMost(2)
                }
                // Tyre cliff feedback encourages smoother exit / more lift & coast
                if (res.remainingTyreWear > 0.72 && (d == 2 || d == 3)) {
                    grad += if (d == 3) 0.09f else -0.07f
                }

                // Training focus amplifies relevant gene plasticity
                val focusMult = focusPlasticityMultiplier(drv.trainingFocus, d)
                val noise = (rng.nextGaussian() * exploreSigma).toFloat()
                val newMom = (mom[d] * momentumFactor + grad * lr * focusMult + noise).coerceIn(-0.085f, 0.085f)
                mom[d] = newMom
                updated[d] = (cur[d] + newMom).coerceIn(0.04f, 0.96f)
            }

            val nextGenome = StrategyGenome.fromArray(updated)
            val snapshot = GenomeSnapshot(
                season = season,
                raceNumber = raceNumber,
                genome = nextGenome,
                avgLapSeconds = res.avgLapSeconds,
                reward = reward
            )
            val nextHistory = (drv.genomeHistory + snapshot).takeLast(maxHistorySize)

            drv.copy(
                genome = nextGenome,
                evolutionMomentum = mom.toList(),
                bestGenome = newBestGenome,
                bestReward = newBestReward,
                genomeHistory = nextHistory
            )
        }
    }

    private fun focusPlasticityMultiplier(focus: TrainingFocus, dim: Int): Float = when (focus) {
        TrainingFocus.BALANCED -> 1.0f
        TrainingFocus.ONE_LAP_PACE -> if (dim in 0..2) 1.30f else 0.92f
        TrainingFocus.TYRE_MASTERY -> if (dim == 2 || dim == 3 || dim == 6) 1.32f else 0.92f
        TrainingFocus.RACECRAFT -> if (dim == 4 || dim == 5 || dim == 0) 1.30f else 0.92f
        TrainingFocus.WET_SPECIALIST -> if (dim == 7 || dim == 1) 1.35f else 0.92f
    }

    /** Computes inter-driver standard deviation for each of the 8 genome dimensions. */
    fun computeGenomeStdDev(drivers: List<Driver>): FloatArray {
        if (drivers.size < 2) return FloatArray(StrategyGenome.DIMENSIONS)
        val n = drivers.size.toDouble()
        val arrays = drivers.map { it.genome.toFloatArray() }
        val stds = FloatArray(StrategyGenome.DIMENSIONS)
        for (d in 0 until StrategyGenome.DIMENSIONS) {
            var sum = 0.0
            for (a in arrays) sum += a[d]
            val mean = sum / n
            var varSum = 0.0
            for (a in arrays) {
                val diff = a[d] - mean
                varSum += diff * diff
            }
            stds[d] = sqrt(varSum / max(1.0, n - 1.0)).toFloat()
        }
        return stds
    }

    /** Mean absolute drift from the initial neutral [0.5]*8 baseline across all drivers and dimensions. */
    fun computeMeanDriftFromBaseline(drivers: List<Driver>): Float {
        if (drivers.isEmpty()) return 0f
        var sum = 0.0
        var count = 0
        for (drv in drivers) {
            for (v in drv.genome.toFloatArray()) {
                sum += abs(v - 0.5f)
                count++
            }
        }
        return (sum / count).toFloat()
    }
}
