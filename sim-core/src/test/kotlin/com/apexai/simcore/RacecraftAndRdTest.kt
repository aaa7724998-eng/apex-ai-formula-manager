package com.apexai.simcore

import com.apexai.simcore.ai.RacecraftEngine
import com.apexai.simcore.career.RdEngine
import com.apexai.simcore.career.RdRiskLevel
import com.apexai.simcore.career.RdSubsystem
import com.apexai.simcore.career.DefaultRosterFactory
import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.physics.RaceConfig
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.strategy.SmartAutoAdvisor
import com.apexai.simcore.track.TrackRepository
import com.apexai.simcore.weather.WeatherSegment
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RacecraftAndRdTest {

    @Test
    fun teammateObedienceDropsUnderHighEgoAndRivalry() {
        val loyal = RacecraftEngine.checkObeyProbability(
            obedience = 90.0, ego = 25.0, rivalry = 0.1, positionDelta = 1, principalBonus = 12.0
        )
        val rebellious = RacecraftEngine.checkObeyProbability(
            obedience = 25.0, ego = 95.0, rivalry = 0.85, positionDelta = -1, principalBonus = 0.0
        )
        assertTrue(loyal > 0.80, "Loyal low-ego teammate should obey (got $loyal)")
        assertTrue(rebellious < 0.25, "High-ego high-rivalry teammate should strongly resist orders (got $rebellious)")
    }

    @Test
    fun atrEfficiencyScalesInverselyWithChampionshipRank() {
        val p1 = RdEngine.computeAtrEfficiency(1, 10)
        val p5 = RdEngine.computeAtrEfficiency(5, 10)
        val p10 = RdEngine.computeAtrEfficiency(10, 10)
        assertTrue(p1 < p5 && p5 < p10, "Lower ranked teams must receive higher ATR efficiency ($p1 < $p5 < $p10)")
    }

    @Test
    fun aggressiveRdCanTriggerWindTunnelCorrelationError() {
        val state = DefaultRosterFactory.createNewCareer(seed = 123L)
        val team = state.playerTeam()
        val drivers = state.activeDriversForTeam(team.id)
        val rng = DeterministicRng(98765L)

        var negativeCount = 0
        var positiveCount = 0
        for (i in 0 until 80) {
            val (_, res) = RdEngine.developSubsystem(
                team = team.copy(budgetMillions = 135.0, costCapSpentMillions = 0.0, windTunnelCalibration = 0.62),
                teamDrivers = drivers,
                subsystem = RdSubsystem.AERO,
                risk = RdRiskLevel.AGGRESSIVE,
                principalImpactMultiplier = 1.0,
                rng = rng.fork(i.toLong())
            )
            if (res.negativeUpgrade) negativeCount++ else positiveCount++
        }
        assertTrue(negativeCount >= 3, "Aggressive R&D should occasionally hit negative correlation errors (got $negativeCount/80)")
        assertTrue(positiveCount >= 40, "Majority of R&D projects should succeed (got $positiveCount/80)")
        println("R&D wind tunnel correlation OK: positive=$positiveCount, negative=$negativeCount out of 80 aggressive projects")
    }

    @Test
    fun smartAutoAdvisorRecommendsWetsInRainAndBoxOnWingDamage() {
        val state = DefaultRosterFactory.createNewCareer(seed = 55L)
        val lut = TrackRepository.buildLut(TrackRepository.loadDefaultTracks().first())
        val engine = RaceEngine(
            trackLut = lut,
            drivers = state.drivers.take(4),
            teamsById = state.teams.associateBy { it.id },
            config = RaceConfig(
                totalLaps = 15,
                seed = 77L,
                forcedWeatherSchedule = listOf(WeatherSegment(1, 15, WeatherCondition.HEAVY_RAIN)),
                startingCompounds = state.drivers.take(4).associate { it.id to TyreCompound.SOFT }
            )
        )
        val car = engine.cars.first()
        val rainRec = SmartAutoAdvisor.evaluate(engine, car)
        assertNotNull(rainRec)
        assertTrue(rainRec.suggestedPitCompound == TyreCompound.WET, "Advisor must recommend WET when slicks on heavy rain")
        assertTrue(rainRec.urgency >= SmartAutoAdvisor.URGENCY_HIGH)

        car.frontWingDamage = 0.45
        val wingRec = SmartAutoAdvisor.evaluate(engine, car)
        assertNotNull(wingRec)
        assertTrue(wingRec.urgency == SmartAutoAdvisor.URGENCY_CRITICAL)
        assertTrue(wingRec.title.contains("Wing"), "Advisor must prioritize front wing repair")
    }
}
