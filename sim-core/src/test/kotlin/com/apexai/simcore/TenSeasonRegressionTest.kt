package com.apexai.simcore

import com.apexai.simcore.career.CareerManager
import com.apexai.simcore.career.CareerState
import com.apexai.simcore.career.DefaultRosterFactory
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TenSeasonRegressionTest {

    @Test
    fun tenSeasonMarathonCompletesWithZeroNaNRegResetsGenerationTurnoverAndJsonRoundTrip() {
        val json = Json { prettyPrint = false; ignoreUnknownKeys = false }
        var state = DefaultRosterFactory.createNewCareer(
            seed = 20261231L,
            defaultRaceLaps = 12,
            principalImpactMultiplier = 1.5f
        )

        var totalRetired = 0
        var totalPromoted = 0
        val wccTitles = mutableMapOf<String, Int>()

        println("=== 10-SEASON MARATHON REGRESSION REPORT ===")
        for (s in 1..10) {
            val (nextState, summary) = CareerManager.simulateSeasonHeadless(state, advanceSeason = true)
            checkNotNull(summary)
            state = nextState

            assertFalse(state.hasNonFiniteValues(), "Non-finite value detected after season $s")
            assertEquals(20, state.drivers.size, "Must always keep 20 active drivers after season $s")
            assertEquals(10, state.teams.size, "Must always keep 10 teams after season $s")
            assertEquals(10, state.youthAcademy.size, "Must replenish youth academy to 10")

            totalRetired += summary.retiredDrivers.size
            totalPromoted += summary.promotedRookies.size
            wccTitles[summary.wccTeamName] = (wccTitles[summary.wccTeamName] ?: 0) + 1

            println(
                "S%02d | WDC: %-18s (%3d) | WCC: %-20s (%3d) | RegReset=%-5s | Ret=%d | Rookies=%d"
                    .format(
                        summary.season,
                        summary.wdcDriverName,
                        summary.wdcPoints,
                        summary.wccTeamName,
                        summary.wccPoints,
                        summary.regulationReset,
                        summary.retiredDrivers.size,
                        summary.promotedRookies.size
                    )
            )

            // Verify full kotlinx.serialization JSON round-trip at seasons 2, 5, 8, and 10
            if (s == 2 || s == 5 || s == 8 || s == 10) {
                val encoded = json.encodeToString(CareerState.serializer(), state)
                val decoded = json.decodeFromString(CareerState.serializer(), encoded)
                assertEquals(state.season, decoded.season, "Season mismatch after JSON round-trip")
                assertEquals(state.championHistory.size, decoded.championHistory.size)
                assertEquals(state.hallOfFame.size, decoded.hallOfFame.size)
                assertEquals(state.teams.map { it.specs }, decoded.teams.map { it.specs })
                assertEquals(state.drivers.map { it.genome }, decoded.drivers.map { it.genome })
                println("  -> JSON round-trip OK at S%02d (payload=${encoded.length / 1024} KB)".format(s))
            }
        }

        val maxWccBySingleTeam = wccTitles.values.maxOrNull() ?: 0
        println("Summary: RegResets=${state.regulationResetSeasons}, TotalRetired=$totalRetired, TotalPromoted=$totalPromoted, HoF=${state.hallOfFame.size}, DistinctWCC=${wccTitles.size}, MaxWCCByOneTeam=$maxWccBySingleTeam/10")

        assertTrue(state.regulationResetSeasons.size >= 2, "Expected >=2 regulation resets in 10 seasons, got ${state.regulationResetSeasons}")
        assertTrue(totalRetired >= 1 && state.hallOfFame.size == totalRetired, "Expected retirees inducted into Hall of Fame (retired=$totalRetired, hof=${state.hallOfFame.size})")
        assertTrue(totalPromoted == totalRetired, "Expected rookies promoted to fill every retired seat")
        assertTrue(maxWccBySingleTeam <= 6, "Single team monopolized too many titles: $maxWccBySingleTeam/10 ($wccTitles)")
    }
}
