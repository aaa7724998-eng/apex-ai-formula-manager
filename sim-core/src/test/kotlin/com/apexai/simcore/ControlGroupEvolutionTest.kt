package com.apexai.simcore

import com.apexai.simcore.ai.EvolutionEngine
import com.apexai.simcore.ai.RacecraftEngine
import com.apexai.simcore.career.DefaultRosterFactory
import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.physics.RaceConfig
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.track.TrackRepository
import kotlin.test.Test
import kotlin.test.assertTrue

class ControlGroupEvolutionTest {

    @Test
    fun thirtyRaceControlGroupShowsFasterLapTimesAndStrongGenomeDivergence() {
        val baseCareer = DefaultRosterFactory.createNewCareer(seed = 202699L)
        val track = TrackRepository.loadDefaultTracks().first { it.id == "al_sakhir_gp" }
        val lut = TrackRepository.buildLut(track)

        // Lock ALL 10 teams to identical CarSpecs(75.0), no R&D
        val equalTeams = baseCareer.teams.map {
            it.copy(specs = CarSpecs.uniform(75.0))
        }.associateBy { it.id }

        // Reset ALL 20 drivers' 8D genomes to identical [0.5]*8 baseline, retaining distinct DNA/personality/focus
        val focuses = TrainingFocus.entries
        var drivers = baseCareer.drivers.mapIndexed { idx, d ->
            d.copy(
                genome = StrategyGenome.baseline(),
                bestGenome = StrategyGenome.baseline(),
                bestReward = Double.NEGATIVE_INFINITY,
                evolutionMomentum = List(StrategyGenome.DIMENSIONS) { 0f },
                trainingFocus = focuses[idx % focuses.size],
                genomeHistory = emptyList()
            )
        }

        val initialStd = EvolutionEngine.computeGenomeStdDev(drivers)
        assertTrue(initialStd.all { it == 0f }, "All drivers must start at identical [0.5]*8 genome")

        val evoRng = DeterministicRng(444555L)
        val meanLaps = mutableListOf<Double>()

        for (raceIdx in 1..30) {
            val engine = RaceEngine(
                trackLut = lut,
                drivers = drivers,
                teamsById = equalTeams,
                config = RaceConfig(
                    totalLaps = 12,
                    seed = 8000L + raceIdx,
                    forceDry = true,
                    disableIncidents = true,
                    disableReliabilityDnf = true,
                    useIdenticalSpecs = true,
                    hooks = RacecraftEngine(enableIncidents = false, enableAdvisorForAutoCars = true)
                )
            )
            val result = engine.runToCompletion()
            val finishedLaps = result.results
                .filter { it.status == CarStatus.FINISHED && it.avgLapSeconds > 0.0 }
                .map { it.avgLapSeconds }
            val fieldMean = finishedLaps.average()
            meanLaps.add(fieldMean)

            drivers = EvolutionEngine.evolveAfterRace(
                drivers = drivers,
                raceResult = result,
                season = 1,
                raceNumber = raceIdx,
                playerTeamId = null, // Pure control group: no player boost bias
                principalImpactMultiplier = 1.0,
                asphaltRoughness = track.asphaltRoughness,
                rng = evoRng.fork(raceIdx.toLong())
            )
        }

        val race1Mean = meanLaps.first()
        val race30Mean = meanLaps.last()
        val improvementSeconds = race1Mean - race30Mean
        val finalStds = EvolutionEngine.computeGenomeStdDev(drivers)
        val meanStd = finalStds.average()
        val dimsAbove004 = finalStds.count { it >= 0.04f }
        val meanDrift = EvolutionEngine.computeMeanDriftFromBaseline(drivers)

        println("=== 30-RACE CONTROL GROUP AI EVOLUTION REPORT ===")
        println("Track: ${track.id} (dry, identical CarSpecs=75.0, aging=OFF, R&D=OFF, initGenome=[0.5]*8)")
        println("Race 1  field mean lap: ${"%.3f".format(race1Mean)}s")
        println("Race 15 field mean lap: ${"%.3f".format(meanLaps[14])}s")
        println("Race 30 field mean lap: ${"%.3f".format(race30Mean)}s")
        println("Lap time improvement (R1 -> R30): ${"%.3f".format(improvementSeconds)}s/lap")
        println("Mean drift from [0.5]*8 baseline: ${"%.4f".format(meanDrift)}")
        println("Mean inter-driver genome StdDev: ${"%.4f".format(meanStd)} (dims >= 0.04: $dimsAbove004/8)")
        for (d in 0 until StrategyGenome.DIMENSIONS) {
            println("  dim[$d] %-14s std=%.4f".format(StrategyGenome.DIMENSION_NAMES[d], finalStds[d]))
        }

        assertTrue(
            improvementSeconds >= 0.25,
            "Expected Race 30 avg lap >= 0.25s faster than Race 1, got ${"%.3f".format(improvementSeconds)}s"
        )
        assertTrue(
            meanStd >= 0.06,
            "Expected mean 8D genome std dev >= 0.06, got ${"%.4f".format(meanStd)}"
        )
        assertTrue(
            dimsAbove004 >= 6,
            "Expected at least 6/8 genome dims with std >= 0.04, got $dimsAbove004/8"
        )
    }
}
