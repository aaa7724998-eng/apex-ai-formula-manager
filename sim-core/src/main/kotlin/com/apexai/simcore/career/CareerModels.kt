package com.apexai.simcore.career

import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.QualifyingResult
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.Team
import kotlinx.serialization.Serializable

@Serializable
enum class RdSubsystem(val label: String) {
    POWER_UNIT("Power Unit"),
    AERO("Aerodynamics"),
    CHASSIS("Chassis & Susp.")
}

@Serializable
enum class RdRiskLevel(
    val label: String,
    val costMillions: Double,
    val baseGain: Double,
    val correlationErrorProb: Double
) {
    CONSERVATIVE("Conservative", 6.5, 1.45, 0.03),
    BALANCED("Balanced", 10.5, 2.55, 0.09),
    AGGRESSIVE("Aggressive", 15.0, 4.10, 0.22)
}

@Serializable
data class RdProjectResult(
    val teamId: String,
    val subsystem: RdSubsystem,
    val risk: RdRiskLevel,
    val costMillions: Double,
    val deltaRating: Double,
    val negativeUpgrade: Boolean,
    val message: String
)

@Serializable
data class SeasonChampionRecord(
    val season: Int,
    val wdcDriverId: String,
    val wdcDriverName: String,
    val wdcTeamName: String,
    val wdcPoints: Int,
    val wccTeamId: String,
    val wccTeamName: String,
    val wccPoints: Int,
    val regulationResetOccurred: Boolean
)

@Serializable
data class HallOfFameEntry(
    val driverId: String,
    val name: String,
    val code: String,
    val nationality: String,
    val retiredSeason: Int,
    val ageAtRetirement: Int,
    val careerStarts: Int,
    val careerWins: Int,
    val careerPodiums: Int,
    val careerPoints: Int,
    val careerTitles: Int
)

@Serializable
data class SeasonSummary(
    val season: Int,
    val wdcDriverName: String,
    val wdcPoints: Int,
    val wccTeamName: String,
    val wccPoints: Int,
    val regulationReset: Boolean,
    val retiredDrivers: List<String>,
    val promotedRookies: List<String>
)

@Serializable
data class CareerState(
    val saveVersion: Int = 1,
    val season: Int = 1,
    val currentRoundIndex: Int = 0,
    val calendarTrackIds: List<String>,
    val teams: List<Team>,
    val drivers: List<Driver>,
    val youthAcademy: List<Driver>,
    val freeAgents: List<Driver>,
    val playerTeamId: String,
    val principalImpactMultiplier: Float = 1.5f,
    val defaultRaceLaps: Int = 15,
    val nextRegulationResetSeason: Int = 4,
    val regulationResetSeasons: List<Int> = emptyList(),
    val championHistory: List<SeasonChampionRecord> = emptyList(),
    val hallOfFame: List<HallOfFameEntry> = emptyList(),
    val lastQualifying: QualifyingResult? = null,
    val lastRaceResult: RaceResult? = null,
    val recentRdLog: List<String> = emptyList(),
    val masterSeed: Long = 20260001L,
    val activeNamingPackId: String = "default"
) {
    fun playerTeam(): Team = teams.firstOrNull { it.id == playerTeamId } ?: teams.first()

    fun activeDriversForTeam(teamId: String): List<Driver> =
        drivers.filter { it.teamId == teamId }.sortedBy { it.carNumber }

    fun currentTrackId(): String =
        calendarTrackIds.getOrElse(currentRoundIndex) { calendarTrackIds.last() }

    fun isSeasonComplete(): Boolean = currentRoundIndex >= calendarTrackIds.size

    fun driverStandings(): List<Driver> =
        drivers.sortedWith(
            compareByDescending<Driver> { it.seasonPoints }
                .thenByDescending { it.seasonWins }
                .thenByDescending { it.seasonPodiums }
                .thenByDescending { it.dna.overall() }
        )

    fun constructorStandings(): List<Team> =
        teams.sortedWith(
            compareByDescending<Team> { it.seasonPoints }
                .thenByDescending { it.seasonWins }
                .thenByDescending { it.specs.overallRating() }
        )

    fun hasNonFiniteValues(): Boolean {
        if (!principalImpactMultiplier.isFinite()) return true
        for (t in teams) {
            if (t.specs.hasNonFinite() || !t.budgetMillions.isFinite() || !t.atrEfficiency.isFinite() || !t.rivalryLevel.isFinite()) return true
        }
        for (d in drivers) {
            if (d.dna.hasNonFinite() || d.genome.hasNonFinite()) return true
        }
        for (d in youthAcademy) {
            if (d.dna.hasNonFinite() || d.genome.hasNonFinite()) return true
        }
        return false
    }
}
