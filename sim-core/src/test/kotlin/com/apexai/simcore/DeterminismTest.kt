package com.apexai.simcore

import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.DriverDna
import com.apexai.simcore.model.DriverPersonality
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.Team
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.physics.RaceConfig
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.track.TrackRepository
import com.apexai.simcore.weather.WeatherSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeterminismTest {

    @Test
    fun sameSeedProducesBitExactIdenticalRaceResultsWithDynamicRain() {
        val track = TrackRepository.loadDefaultTracks().first()
        val lut = TrackRepository.buildLut(track)
        val (teams, drivers) = createTestGrid()

        val rainSchedule = listOf(
            WeatherSegment(1, 4, WeatherCondition.DRY),
            WeatherSegment(5, 9, WeatherCondition.HEAVY_RAIN),
            WeatherSegment(10, 15, WeatherCondition.DRY)
        )

        val config = RaceConfig(
            totalLaps = 15,
            seed = 20261223L,
            forcedWeatherSchedule = rainSchedule
        )

        val run1 = RaceEngine(lut, drivers, teams, config).runToCompletion()
        val run2 = RaceEngine(lut, drivers, teams, config).runToCompletion()

        assertEquals(run1.declaredWetRace, run2.declaredWetRace)
        assertTrue(run1.declaredWetRace, "Expected rain schedule to trigger declared wet race")
        assertEquals(run1.maxTrackWetness.toRawBits(), run2.maxTrackWetness.toRawBits())
        assertEquals(run1.safetyCarDeployments, run2.safetyCarDeployments)
        assertEquals(run1.vscDeployments, run2.vscDeployments)
        assertEquals(run1.fastestLapDriverId, run2.fastestLapDriverId)
        assertEquals(run1.fastestLapSeconds.toRawBits(), run2.fastestLapSeconds.toRawBits())
        assertEquals(run1.results.size, run2.results.size)

        for (i in run1.results.indices) {
            val a = run1.results[i]
            val b = run2.results[i]
            assertEquals(a.driverId, b.driverId, "Order mismatch at P${i + 1}")
            assertEquals(a.finishPosition, b.finishPosition)
            assertEquals(a.status, b.status)
            assertEquals(a.totalTimeSeconds.toRawBits(), b.totalTimeSeconds.toRawBits(), "Time bit mismatch for ${a.driverId}")
            assertEquals(a.bestLapSeconds.toRawBits(), b.bestLapSeconds.toRawBits(), "Best lap bit mismatch for ${a.driverId}")
            assertEquals(a.remainingTyreWear.toRawBits(), b.remainingTyreWear.toRawBits(), "Wear bit mismatch for ${a.driverId}")
            assertEquals(a.remainingFuelKg.toRawBits(), b.remainingFuelKg.toRawBits(), "Fuel bit mismatch for ${a.driverId}")
            assertEquals(a.pitStops, b.pitStops)
            assertEquals(a.penaltiesSeconds, b.penaltiesSeconds)
            assertEquals(a.pointsAwarded, b.pointsAwarded)
        }
        println("Determinism OK: 15-lap wet/dry transition race (${run1.results.size} cars, winner=${run1.results.first().driverCode}, time=${"%.3f".format(run1.results.first().totalTimeSeconds)}s, SC=${run1.safetyCarDeployments}, VSC=${run1.vscDeployments})")
    }

    companion object {
        fun createTestGrid(): Pair<Map<String, Team>, List<Driver>> {
            val teams = (0 until 10).map { t ->
                val rating = 70.0 + (9 - t) * 1.6
                Team(
                    id = "team_$t",
                    name = "Team $t",
                    shortName = "T$t",
                    primaryColorHex = "#00E5FF",
                    secondaryColorHex = "#101820",
                    accentColorHex = "#FFB300",
                    specs = CarSpecs.uniform(rating),
                    isPlayerTeam = (t == 0)
                )
            }
            val drivers = (0 until 20).map { i ->
                val t = i / 2
                Driver(
                    id = "drv_$i",
                    code = "D%02d".format(i),
                    name = "Driver $i",
                    nationality = "TST",
                    age = 22 + (i % 12),
                    teamId = "team_$t",
                    carNumber = (i % 2) + 1,
                    dna = DriverDna(
                        pace = 68.0 + (i * 7 % 25),
                        smoothness = 60.0 + (i * 11 % 30),
                        overtaking = 62.0 + (i * 5 % 30),
                        defending = 60.0 + (i * 13 % 28),
                        consistency = 65.0 + (i * 3 % 27),
                        wet = 58.0 + (i * 9 % 34),
                        feedback = 64.0 + (i * 4 % 28)
                    ),
                    personality = DriverPersonality(
                        aggression = 40.0 + (i * 7 % 50),
                        composure = 45.0 + (i * 5 % 45),
                        ego = 35.0 + (i * 11 % 55),
                        obedience = 40.0 + (i * 6 % 50),
                        risk = 35.0 + (i * 8 % 55)
                    ),
                    genome = StrategyGenome.baseline()
                )
            }
            return teams.associateBy { it.id } to drivers
        }
    }
}
