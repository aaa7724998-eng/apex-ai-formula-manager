package com.apexai.simcore

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.physics.RaceConfig
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.physics.TyreModel
import com.apexai.simcore.track.TrackRepository
import com.apexai.simcore.weather.WeatherEngine
import com.apexai.simcore.weather.WeatherSegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TyreWeatherRulesTest {

    @Test
    fun tyreCliffProducesSteeperNonLinearGripLossAfterThreshold() {
        val c = TyreCompound.SOFT
        val temp = c.optimalTempC
        val g0 = TyreModel.computeGrip(c, 0.0, temp, 0.0)
        val gMid = TyreModel.computeGrip(c, c.cliffThreshold * 0.5, temp, 0.0)
        val gPreCliff = TyreModel.computeGrip(c, c.cliffThreshold, temp, 0.0)
        val gPostCliff = TyreModel.computeGrip(c, 0.95, temp, 0.0)

        val slopeBefore = (g0 - gPreCliff) / c.cliffThreshold
        val slopeAfter = (gPreCliff - gPostCliff) / (0.95 - c.cliffThreshold)

        assertTrue(g0 > gMid && gMid > gPreCliff && gPreCliff > gPostCliff, "Grip must decrease monotonically with wear")
        assertTrue(
            slopeAfter > slopeBefore * 2.5,
            "Expected post-cliff slope ($slopeAfter) > 2.5x pre-cliff slope ($slopeBefore)"
        )
        println("Tyre cliff OK: slopeBefore=${"%.3f".format(slopeBefore)}/wear, slopeAfter=${"%.3f".format(slopeAfter)}/wear (${"%.1f".format(slopeAfter / slopeBefore)}x steeper)")
    }

    @Test
    fun weatherLineDryingAndWrongTyrePenaltiesWorkCorrectly() {
        val rng = DeterministicRng(777L)
        val weather = WeatherEngine(
            totalLaps = 15,
            baseTrackTempC = 28.0,
            rainProbability = 0.0,
            rng = rng,
            forcedSchedule = listOf(
                WeatherSegment(1, 3, WeatherCondition.HEAVY_RAIN),
                WeatherSegment(4, 15, WeatherCondition.DRY)
            )
        )

        // Rain increases wetness
        val wStart = weather.trackWetness
        repeat(600) { weather.step(RaceEngine.FIXED_DT, 2.0, 20) }
        assertTrue(weather.trackWetness >= wStart && weather.trackWetness > 0.85, "Heavy rain should saturate track")

        // Drying phase: racing line dries faster than off-line
        repeat(2400) { weather.step(RaceEngine.FIXED_DT, 5.0, 20) }
        val wetOnLine = weather.effectiveWetnessAt(0.0)
        val wetOffLine = weather.effectiveWetnessAt(4.2)
        assertTrue(weather.racingLineDryness > 0.35, "Cars should dry the racing line")
        assertTrue(wetOnLine < wetOffLine, "Racing line wetness ($wetOnLine) must be lower than off-line ($wetOffLine)")

        // Wrong tyre penalties: slicks on wet & wets on dry
        val slickDryGrip = TyreModel.computeGrip(TyreCompound.SOFT, 0.1, 100.0, 0.0)
        val slickWetGrip = TyreModel.computeGrip(TyreCompound.SOFT, 0.1, 70.0, 0.85)
        val wetWetGrip = TyreModel.computeGrip(TyreCompound.WET, 0.1, 62.0, 0.85)
        val wetDryGrip = TyreModel.computeGrip(TyreCompound.WET, 0.1, 118.0, 0.0)

        assertTrue(slickWetGrip < slickDryGrip * 0.55, "Slicks on wet must suffer severe grip drop")
        assertTrue(wetWetGrip > slickWetGrip * 1.4, "Wets must vastly outperform slicks in heavy rain")
        assertTrue(wetDryGrip < slickDryGrip * 0.72, "Wets on dry must suffer grip drop")

        // Wet tyre shreds massively faster on dry asphalt
        val wearWetOnDry = TyreModel.computeWearDelta(TyreCompound.WET, 1000.0, 1.0, 2.0, 1.0, 75.0, 70.0, 120.0, 0.0, 0.0)
        val wearWetOnWet = TyreModel.computeWearDelta(TyreCompound.WET, 1000.0, 1.0, 2.0, 1.0, 75.0, 70.0, 62.0, 0.8, 0.0)
        assertTrue(wearWetOnDry > wearWetOnWet * 4.0, "Wet tyre on dry asphalt should wear >4x faster ($wearWetOnDry vs $wearWetOnWet)")

        // Dry running overheats wet tyre
        var wetTemp = 62.0
        repeat(600) {
            wetTemp = TyreModel.updateTemperature(TyreCompound.WET, wetTemp, 32.0, 65.0, 2.2, 0.8, 0.0, 1.0, 0.0, 0.0, RaceEngine.FIXED_DT)
        }
        assertTrue(wetTemp > 115.0, "Wet tyre on dry track should severely overheat (got $wetTemp°C)")
        println("Weather/mismatch OK: lineWet=${"%.2f".format(wetOnLine)} < offLine=${"%.2f".format(wetOffLine)}, wetTempOnDry=${"%.1f".format(wetTemp)}°C")
    }

    @Test
    fun mandatoryTwoDryCompoundRulePenalizesDryNoStopAndExemptsWetRace() {
        val lut = TrackRepository.buildLut(TrackRepository.loadDefaultTracks().first())
        val (teams, drivers) = DeterminismTest.createTestGrid()
        val subset = drivers.take(4)

        // 1. Dry race with auto-pit disabled -> only 1 dry compound used -> MUST be penalized
        val dryRes = RaceEngine(
            trackLut = lut,
            drivers = subset,
            teamsById = teams,
            config = RaceConfig(
                totalLaps = 8,
                seed = 101L,
                forceDry = true,
                disableAutoPit = true,
                disableIncidents = true,
                disableReliabilityDnf = true,
                startingCompounds = subset.associate { it.id to TyreCompound.MEDIUM }
            )
        ).runToCompletion()

        assertFalse(dryRes.declaredWetRace)
        for (r in dryRes.results) {
            assertEquals(CarStatus.FINISHED, r.status)
            assertFalse(r.wetRuleExempt, "Dry race without wet tyres cannot be exempt")
            assertTrue(r.twoCompoundRuleViolated, "Single dry compound must trigger rule violation for ${r.driverCode}")
            assertTrue(r.penaltiesSeconds >= 20, "Violation must add >=20s penalty")
        }

        // 2. Wet race with single compound (no pit) -> MUST be exempt (no 2-compound violation)
        val wetRes = RaceEngine(
            trackLut = lut,
            drivers = subset,
            teamsById = teams,
            config = RaceConfig(
                totalLaps = 8,
                seed = 101L,
                forcedWeatherSchedule = listOf(WeatherSegment(1, 8, WeatherCondition.HEAVY_RAIN)),
                disableAutoPit = true,
                disableIncidents = true,
                disableReliabilityDnf = true,
                startingCompounds = subset.associate { it.id to TyreCompound.WET }
            )
        ).runToCompletion()

        assertTrue(wetRes.declaredWetRace)
        for (r in wetRes.results) {
            assertTrue(r.wetRuleExempt, "Wet race must exempt mandatory 2-dry-compound rule")
            assertFalse(r.twoCompoundRuleViolated, "No violation allowed in wet race")
            assertEquals(0, r.penaltiesSeconds)
        }
        println("2-Compound Rule OK: dry violated=true (+20s), wet exempt=true (0s)")
    }
}
