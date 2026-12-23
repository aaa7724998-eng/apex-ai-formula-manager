package com.apexai.simcore.weather

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.track.TrackDefinition
import kotlin.math.abs

data class WeatherSegment(
    val startLap: Int,
    val endLap: Int,
    val condition: WeatherCondition
)

/**
 * Dynamic weather state machine with track wetness [0, 1] and racing line dryness [0, 1].
 * Racing line dries significantly faster than off-line as cars clear standing water.
 */
class WeatherEngine(
    val totalLaps: Int,
    val baseTrackTempC: Double,
    val rainProbability: Double,
    rng: DeterministicRng,
    forcedSchedule: List<WeatherSegment>? = null
) {
    val schedule: List<WeatherSegment> = forcedSchedule ?: generateSchedule(totalLaps, rainProbability, rng)

    var currentCondition: WeatherCondition = schedule.first().condition
        private set

    var trackWetness: Double = currentCondition.targetWetness
        private set

    /**
     * 0.0 = completely soaked racing line; 1.0 = completely dry racing line.
     * Effective wetness on racing line = trackWetness * (1.0 - racingLineDryness * 0.72).
     */
    var racingLineDryness: Double = if (currentCondition == WeatherCondition.DRY) 1.0 else 0.0
        private set

    var trackTempC: Double = computeTrackTemp(baseTrackTempC, currentCondition, trackWetness)
        private set

    var maxTrackWetnessSeen: Double = trackWetness
        private set

    var everWet: Boolean = trackWetness >= WET_RACE_THRESHOLD
        private set

    fun conditionAtLap(lap: Int): WeatherCondition {
        for (seg in schedule) {
            if (lap in seg.startLap..seg.endLap) return seg.condition
        }
        return schedule.last().condition
    }

    /** Forecast looking 1..lookaheadLaps ahead for Smart Auto-Advisor & HUD. */
    fun forecastCondition(currentLap: Int, lookaheadLaps: Int = 2): WeatherCondition =
        conditionAtLap((currentLap + lookaheadLaps).coerceAtMost(totalLaps))

    fun willChangeSoon(currentLap: Int, windowLaps: Int = 3): WeatherCondition? {
        for (delta in 1..windowLaps) {
            val c = conditionAtLap((currentLap + delta).coerceAtMost(totalLaps))
            if (c != currentCondition) return c
        }
        return null
    }

    /**
     * Updates weather wetness and racing line dryness with fixed timestep dt.
     * @param activeCarsOnLine number of cars currently circulating on the track
     */
    fun step(dt: Double, currentLap: Double, activeCarsOnLine: Int) {
        val lapInt = currentLap.toInt().coerceIn(1, totalLaps)
        currentCondition = conditionAtLap(lapInt)

        when (currentCondition) {
            WeatherCondition.DRY -> {
                val evapRate = 0.0046 + (baseTrackTempC - 20.0).coerceAtLeast(0.0) * 0.00018
                trackWetness = (trackWetness - evapRate * dt).coerceAtLeast(0.0)
                // Cars physically disperse water along the racing line faster than ambient evaporation
                val carClearing = activeCarsOnLine.coerceIn(0, 20) * 0.00048
                val dryRate = evapRate * 1.45 + carClearing
                if (trackWetness < 0.02) {
                    racingLineDryness = 1.0
                } else {
                    racingLineDryness = (racingLineDryness + dryRate * dt).coerceAtMost(1.0)
                }
            }
            WeatherCondition.LIGHT_RAIN -> {
                val diff = currentCondition.targetWetness - trackWetness
                val rate = if (diff > 0.0) 0.011 else 0.0055
                trackWetness = (trackWetness + diff.coerceIn(-1.0, 1.0) * abs(rate) * dt * 2.2)
                    .coerceIn(0.0, 1.0)
                if (trackWetness > 0.10) {
                    racingLineDryness = (racingLineDryness - 0.016 * dt).coerceAtLeast(0.0)
                }
            }
            WeatherCondition.HEAVY_RAIN -> {
                val diff = currentCondition.targetWetness - trackWetness
                trackWetness = (trackWetness + diff.coerceAtLeast(0.0) * 0.045 * dt + 0.007 * dt)
                    .coerceIn(0.0, 1.0)
                racingLineDryness = (racingLineDryness - 0.040 * dt).coerceAtLeast(0.0)
            }
        }

        if (trackWetness > maxTrackWetnessSeen) maxTrackWetnessSeen = trackWetness
        if (trackWetness >= WET_RACE_THRESHOLD) everWet = true
        trackTempC = computeTrackTemp(baseTrackTempC, currentCondition, trackWetness)
    }

    /**
     * Effective surface wetness at lateral offset d (meters).
     * Near racing line (|d| <= 2.2m) benefits strongly from racingLineDryness.
     */
    fun effectiveWetnessAt(lateralD: Double): Double {
        val offLineFactor = (abs(lateralD) / 4.2).coerceIn(0.0, 1.0)
        val lineDryReduction = racingLineDryness * (1.0 - offLineFactor * 0.78) * 0.72
        return (trackWetness * (1.0 - lineDryReduction)).coerceIn(0.0, 1.0)
    }

    fun isDeclaredWetRace(): Boolean = everWet || maxTrackWetnessSeen >= WET_RACE_THRESHOLD

    fun copyForTestState(wetness: Double, lineDryness: Double, condition: WeatherCondition) {
        trackWetness = wetness.coerceIn(0.0, 1.0)
        racingLineDryness = lineDryness.coerceIn(0.0, 1.0)
        currentCondition = condition
        if (trackWetness > maxTrackWetnessSeen) maxTrackWetnessSeen = trackWetness
        if (trackWetness >= WET_RACE_THRESHOLD) everWet = true
        trackTempC = computeTrackTemp(baseTrackTempC, currentCondition, trackWetness)
    }

    companion object {
        const val WET_RACE_THRESHOLD = 0.28

        fun fromTrack(
            track: TrackDefinition,
            totalLaps: Int,
            rng: DeterministicRng,
            forceDry: Boolean = false,
            forcedSchedule: List<WeatherSegment>? = null
        ): WeatherEngine {
            val schedule = when {
                forcedSchedule != null -> forcedSchedule
                forceDry -> listOf(WeatherSegment(1, totalLaps, WeatherCondition.DRY))
                else -> null
            }
            return WeatherEngine(
                totalLaps = totalLaps,
                baseTrackTempC = track.baseTrackTempC,
                rainProbability = if (forceDry) 0.0 else track.rainProbability,
                rng = rng,
                forcedSchedule = schedule
            )
        }

        private fun computeTrackTemp(baseTemp: Double, cond: WeatherCondition, wetness: Double): Double {
            val cloudDrop = when (cond) {
                WeatherCondition.DRY -> 0.0
                WeatherCondition.LIGHT_RAIN -> 5.5
                WeatherCondition.HEAVY_RAIN -> 9.0
            }
            return (baseTemp - cloudDrop - wetness * 4.5).coerceAtLeast(11.0)
        }

        private fun generateSchedule(
            totalLaps: Int,
            rainProb: Double,
            rng: DeterministicRng
        ): List<WeatherSegment> {
            val clampedProb = rainProb.coerceIn(0.0, 0.90)
            if (rng.nextDouble() > clampedProb || totalLaps < 4) {
                return listOf(WeatherSegment(1, totalLaps, WeatherCondition.DRY))
            }

            // Pick a dynamic rain scenario: mid-race shower, wet start drying out, or late storm
            val pattern = rng.nextInt(3)
            return when (pattern) {
                0 -> {
                    // Dry start -> rain shower -> drying finish
                    val rainStart = rng.nextInt((totalLaps * 0.22).toInt().coerceAtLeast(2), (totalLaps * 0.50).toInt().coerceAtLeast(3))
                    val rainDur = rng.nextInt(3, (totalLaps * 0.42).toInt().coerceAtLeast(4))
                    val rainEnd = (rainStart + rainDur - 1).coerceAtMost(totalLaps - 1)
                    val rainCond = if (rng.nextBoolean(0.38)) WeatherCondition.HEAVY_RAIN else WeatherCondition.LIGHT_RAIN
                    buildList {
                        add(WeatherSegment(1, rainStart - 1, WeatherCondition.DRY))
                        add(WeatherSegment(rainStart, rainEnd, rainCond))
                        if (rainEnd < totalLaps) add(WeatherSegment(rainEnd + 1, totalLaps, WeatherCondition.DRY))
                    }
                }
                1 -> {
                    // Wet start -> drying track
                    val wetEnd = rng.nextInt((totalLaps * 0.30).toInt().coerceAtLeast(2), (totalLaps * 0.65).toInt().coerceAtLeast(3))
                    val startCond = if (rng.nextBoolean(0.45)) WeatherCondition.HEAVY_RAIN else WeatherCondition.LIGHT_RAIN
                    buildList {
                        add(WeatherSegment(1, wetEnd, startCond))
                        if (wetEnd < totalLaps) add(WeatherSegment(wetEnd + 1, totalLaps, WeatherCondition.DRY))
                    }
                }
                else -> {
                    // Dry start -> late rain escalation
                    val lightStart = rng.nextInt((totalLaps * 0.40).toInt().coerceAtLeast(2), (totalLaps * 0.72).toInt().coerceAtLeast(3))
                    val heavyStart = (lightStart + rng.nextInt(2, 4)).coerceAtMost(totalLaps)
                    buildList {
                        add(WeatherSegment(1, lightStart - 1, WeatherCondition.DRY))
                        if (heavyStart > lightStart) {
                            add(WeatherSegment(lightStart, heavyStart - 1, WeatherCondition.LIGHT_RAIN))
                        }
                        add(WeatherSegment(heavyStart, totalLaps, WeatherCondition.HEAVY_RAIN))
                    }
                }
            }
        }
    }
}
