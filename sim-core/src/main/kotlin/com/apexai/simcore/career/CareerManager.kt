package com.apexai.simcore.career

import com.apexai.simcore.ai.EvolutionEngine
import com.apexai.simcore.ai.RacecraftEngine
import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.QualifyingResult
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.Team
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.physics.RaceConfig
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.track.TrackRepository
import com.apexai.simcore.track.TrackSplineLut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext

/**
 * Orchestrates full Formula-class weekends, R&D cycles, AI evolution, age curves,
 * retirements into Hall of Fame, regulation resets, and headless multi-season simulation.
 */
object CareerManager {

    private val trackLuts: Map<String, TrackSplineLut> by lazy { TrackRepository.buildAllLuts() }

    fun getTrackLut(trackId: String): TrackSplineLut =
        trackLuts[trackId] ?: trackLuts.values.first()

    fun runQualifyingForCurrentRound(state: CareerState): Pair<CareerState, QualifyingResult> {
        val trackId = state.currentTrackId()
        val lut = getTrackLut(trackId)
        val roundSeed = deriveRoundSeed(state)
        val teamsById = state.teams.associateBy { it.id }
        val qual = RaceEngine.runQualifying(
            trackLut = lut,
            drivers = state.drivers,
            teamsById = teamsById,
            seed = roundSeed
        )
        // Award pole position stat
        val poleId = qual.entries.firstOrNull()?.driverId
        val updatedDrivers = state.drivers.map { d ->
            if (d.id == poleId) d.copy(careerPoles = d.careerPoles + 1) else d
        }
        return state.copy(drivers = updatedDrivers, lastQualifying = qual) to qual
    }

    /** Creates a live RaceEngine wired with RacecraftEngine for either live viewing or headless completion. */
    fun buildRaceEngineForCurrentRound(
        state: CareerState,
        racecraftEngine: RacecraftEngine = RacecraftEngine(),
        forceDry: Boolean = false
    ): RaceEngine {
        val lut = getTrackLut(state.currentTrackId())
        val roundSeed = deriveRoundSeed(state) xor 0x6A09E667L
        val teamsById = state.teams.associateBy { it.id }
        val gridOrder = state.lastQualifying?.takeIf { it.trackId == lut.definition.id }
            ?.entries?.map { it.driverId }

        // Apply any pending component grid penalties to drivers of that team
        val pendingGridPens = mutableMapOf<String, Int>()
        for (team in state.teams) {
            val pen = team.componentWear.pendingGridPenalty
            if (pen > 0) {
                state.drivers.filter { it.teamId == team.id }.forEach { drv ->
                    pendingGridPens[drv.id] = pen
                }
            }
        }

        return RaceEngine(
            trackLut = lut,
            drivers = state.drivers,
            teamsById = teamsById,
            config = RaceConfig(
                totalLaps = state.defaultRaceLaps,
                seed = roundSeed,
                forceDry = forceDry,
                principalImpactMultiplier = state.principalImpactMultiplier.toDouble(),
                gridOrderDriverIds = gridOrder,
                pendingGridPenaltiesByDriver = pendingGridPens,
                hooks = racecraftEngine
            )
        )
    }

    /** Applies completed race results, awards points, evolves AI genomes, updates wear/rivalry, and runs AI R&D. */
    fun applyRaceResult(
        state: CareerState,
        raceResult: RaceResult,
        rivalryDeltas: Map<String, Double> = emptyMap(),
        runAiRd: Boolean = true
    ): CareerState {
        val rng = DeterministicRng(deriveRoundSeed(state) xor 0xBB67AE85L)
        val resByDriver = raceResult.results.associateBy { it.driverId }

        // 1. Update driver stats & points
        var updatedDrivers = state.drivers.map { drv ->
            val r = resByDriver[drv.id] ?: return@map drv
            val isWin = r.finishPosition == 1
            val isPodium = r.finishPosition in 1..3
            drv.copy(
                careerStarts = drv.careerStarts + 1,
                careerWins = drv.careerWins + if (isWin) 1 else 0,
                careerPodiums = drv.careerPodiums + if (isPodium) 1 else 0,
                careerFastestLaps = drv.careerFastestLaps + if (r.fastestLapBonus) 1 else 0,
                careerPoints = drv.careerPoints + r.pointsAwarded,
                seasonPoints = drv.seasonPoints + r.pointsAwarded,
                seasonWins = drv.seasonWins + if (isWin) 1 else 0,
                seasonPodiums = drv.seasonPodiums + if (isPodium) 1 else 0
            )
        }

        // 2. Evolve 8D strategy genomes post-race
        val trackDef = getTrackLut(raceResult.trackId).definition
        updatedDrivers = EvolutionEngine.evolveAfterRace(
            drivers = updatedDrivers,
            raceResult = raceResult,
            season = state.season,
            raceNumber = state.currentRoundIndex + 1,
            playerTeamId = state.playerTeamId,
            principalImpactMultiplier = state.principalImpactMultiplier.toDouble(),
            asphaltRoughness = trackDef.asphaltRoughness,
            rng = rng.fork(101L)
        )

        // 3. Update teams points, component wear, rivalry tension, and clear consumed grid penalties
        val rdLogs = mutableListOf<String>()
        var updatedTeams = state.teams.map { team ->
            val teamRes = raceResult.results.filter { it.teamId == team.id }
            val ptsGain = teamRes.sumOf { it.pointsAwarded }
            val winGain = teamRes.count { it.finishPosition == 1 }
            val clearedPenalty = team.componentWear.copy(pendingGridPenalty = 0)
            val wornTeam = RdEngine.applyPostRaceComponentWear(
                team.copy(componentWear = clearedPenalty),
                raceResult.totalLaps,
                rng.fork(team.id.hashCode().toLong())
            )
            val rivDelta = rivalryDeltas[team.id] ?: 0.0
            val nextRivalry = (wornTeam.rivalryLevel * 0.96 + rivDelta).coerceIn(0.05, 0.98)
            wornTeam.copy(
                seasonPoints = wornTeam.seasonPoints + ptsGain,
                seasonWins = wornTeam.seasonWins + winGain,
                rivalryLevel = nextRivalry
            )
        }

        // 4. Periodic AI team R&D development (every 3 rounds)
        if (runAiRd && (state.currentRoundIndex + 1) % 3 == 0) {
            val rdRng = rng.fork(555L)
            updatedTeams = updatedTeams.map { team ->
                if (team.isPlayerTeam) return@map team
                val remaining = RdEngine.COST_CAP_MILLIONS - team.costCapSpentMillions
                if (remaining < RdRiskLevel.CONSERVATIVE.costMillions) return@map team
                val sub = RdSubsystem.entries[rdRng.nextInt(RdSubsystem.entries.size)]
                val risk = when {
                    remaining >= RdRiskLevel.AGGRESSIVE.costMillions && rdRng.nextBoolean(0.32) -> RdRiskLevel.AGGRESSIVE
                    remaining >= RdRiskLevel.BALANCED.costMillions && rdRng.nextBoolean(0.58) -> RdRiskLevel.BALANCED
                    else -> RdRiskLevel.CONSERVATIVE
                }
                val (nextTeam, res) = RdEngine.developSubsystem(
                    team = team,
                    teamDrivers = updatedDrivers.filter { it.teamId == team.id },
                    subsystem = sub,
                    risk = risk,
                    principalImpactMultiplier = 1.0,
                    rng = rdRng
                )
                rdLogs.add("R${state.currentRoundIndex + 1}: ${res.message}")
                nextTeam
            }
        }

        val nextLog = (rdLogs + state.recentRdLog).take(30)
        return state.copy(
            currentRoundIndex = state.currentRoundIndex + 1,
            teams = updatedTeams,
            drivers = updatedDrivers,
            lastRaceResult = raceResult,
            recentRdLog = nextLog
        )
    }

    /** Executes a complete headless race weekend (Q1/Q2/Q3 + Race + evolution + wear + AI R&D). */
    fun simulateWeekendHeadless(state: CareerState, forceDry: Boolean = false): CareerState {
        if (state.isSeasonComplete()) return state
        val (afterQual, _) = runQualifyingForCurrentRound(state)
        val racecraft = RacecraftEngine(enableIncidents = true, enableAdvisorForAutoCars = true)
        val engine = buildRaceEngineForCurrentRound(afterQual, racecraft, forceDry = forceDry)
        val raceResult = engine.runToCompletion()
        return applyRaceResult(afterQual, raceResult, racecraft.rivalryDeltas, runAiRd = true)
    }

    /** Completes all remaining rounds of the current season headlessly. */
    fun simulateSeasonHeadless(state: CareerState, advanceSeason: Boolean = true): Pair<CareerState, SeasonSummary?> {
        var cur = state
        while (!cur.isSeasonComplete()) {
            cur = simulateWeekendHeadless(cur)
        }
        return if (advanceSeason) advanceToNextSeason(cur) else cur to null
    }

    /** Closes current season, awards WDC/WCC, runs aging/retirements/rookies, ATR, and reg resets. */
    fun advanceToNextSeason(state: CareerState): Pair<CareerState, SeasonSummary> {
        val rng = DeterministicRng(state.masterSeed xor (state.season * -7046029254386353131L))
        val drvStandings = state.driverStandings()
        val teamStandings = state.constructorStandings()

        val wdc = drvStandings.first()
        val wcc = teamStandings.first()
        val isRegReset = state.season >= state.nextRegulationResetSeason

        val champRecord = SeasonChampionRecord(
            season = state.season,
            wdcDriverId = wdc.id,
            wdcDriverName = wdc.name,
            wdcTeamName = state.teams.firstOrNull { it.id == wdc.teamId }?.name ?: "",
            wdcPoints = wdc.seasonPoints,
            wccTeamId = wcc.id,
            wccTeamName = wcc.name,
            wccPoints = wcc.seasonPoints,
            regulationResetOccurred = isRegReset
        )

        // Update titles on WDC/WCC
        val newHallOfFame = state.hallOfFame.toMutableList()
        val retiredNames = mutableListOf<String>()
        val promotedNames = mutableListOf<String>()
        val updatedYouth = state.youthAcademy.toMutableList()
        val updatedFree = state.freeAgents.toMutableList()

        // Age curve: rookie growth -> peak stability -> veteran decline -> retirement
        val survivingDrivers = mutableListOf<Driver>()
        val openSeats = mutableListOf<Pair<String, Int>>() // (teamId, carNumber)

        for (rawDrv in state.drivers) {
            val isChamp = rawDrv.id == wdc.id
            val drv = rawDrv.copy(careerTitles = rawDrv.careerTitles + if (isChamp) 1 else 0)
            val newAge = drv.age + 1
            val agedDna = applyAgeCurve(drv, newAge, state.principalImpactMultiplier.toDouble(), state.playerTeamId, rng)
            val retireProb = when {
                newAge >= drv.retireAge + 2 -> 0.95
                newAge >= drv.retireAge -> 0.55
                newAge >= 36 && drv.seasonPoints < 15 -> 0.35
                else -> 0.0
            }
            if (rng.nextDouble() < retireProb) {
                retiredNames.add(drv.name)
                newHallOfFame.add(
                    HallOfFameEntry(
                        driverId = drv.id,
                        name = drv.name,
                        code = drv.code,
                        nationality = drv.nationality,
                        retiredSeason = state.season,
                        ageAtRetirement = newAge,
                        careerStarts = drv.careerStarts,
                        careerWins = drv.careerWins,
                        careerPodiums = drv.careerPodiums,
                        careerPoints = drv.careerPoints,
                        careerTitles = drv.careerTitles
                    )
                )
                drv.teamId?.let { openSeats.add(it to drv.carNumber) }
            } else {
                survivingDrivers.add(
                    drv.copy(
                        age = newAge,
                        dna = agedDna,
                        seasonPoints = 0,
                        seasonWins = 0,
                        seasonPodiums = 0,
                        ratingHistory = (drv.ratingHistory + agedDna.overall()).takeLast(15)
                    )
                )
            }
        }

        // Fill open seats from youth academy / free agents / newly scouted rookies
        for ((teamId, carNo) in openSeats) {
            val candidate = when {
                updatedYouth.isNotEmpty() -> updatedYouth.removeAt(0)
                updatedFree.isNotEmpty() -> updatedFree.removeAt(0)
                else -> DefaultRosterFactory.generateRookie("rk_${state.season + 1}_${rng.nextInt(9999)}", rng)
            }
            promotedNames.add(candidate.name)
            survivingDrivers.add(
                candidate.copy(
                    teamId = teamId,
                    carNumber = carNo,
                    isYouthProspect = false,
                    seasonPoints = 0,
                    seasonWins = 0,
                    seasonPodiums = 0
                )
            )
        }

        // Replenish youth academy back to 10 prospects
        var rookieSeq = 1
        while (updatedYouth.size < 10) {
            updatedYouth.add(
                DefaultRosterFactory.generateRookie("acad_${state.season + 1}_${rookieSeq++}", rng, isProspect = true)
            )
        }
        // Replenish free agents back to 6
        while (updatedFree.size < 6) {
            updatedFree.add(
                DefaultRosterFactory.generateRookie("fa_${state.season + 1}_${rookieSeq++}", rng, isProspect = false, minAge = 22, maxAge = 30)
            )
        }

        // Reset team season counters, assign reverse-standings ATR multipliers & reset Cost Cap
        val rankByTeamId = teamStandings.mapIndexed { idx, t -> t.id to (idx + 1) }.toMap()
        var nextTeams = state.teams.map { t ->
            val rank = rankByTeamId[t.id] ?: 5
            t.copy(
                seasonPoints = 0,
                seasonWins = 0,
                totalTitles = t.totalTitles + if (t.id == wcc.id) 1 else 0,
                budgetMillions = RdEngine.COST_CAP_MILLIONS,
                costCapSpentMillions = 0.0,
                atrEfficiency = RdEngine.computeAtrEfficiency(rank, state.teams.size),
                rivalryLevel = (t.rivalryLevel * 0.70).coerceAtLeast(0.10),
                componentWear = t.componentWear.copy(
                    powerUnitWear = 0.0,
                    gearboxWear = 0.0,
                    batteryWear = 0.0,
                    puUsedCount = 1,
                    gearboxUsedCount = 1,
                    batteryUsedCount = 1,
                    pendingGridPenalty = 0
                )
            )
        }

        // Apply Major Regulation Reset every 3-4 seasons
        val regLog = mutableListOf<String>()
        val nextRegSeason: Int
        val regSeasons: List<Int>
        if (isRegReset) {
            nextTeams = RdEngine.applyRegulationReset(nextTeams, rng.fork(9090L))
            nextRegSeason = state.season + rng.nextInt(3, 5)
            regSeasons = state.regulationResetSeasons + state.season
            regLog.add("Season ${state.season + 1}: MAJOR REGULATION RESET! Grid parity shuffled.")
        } else {
            nextRegSeason = state.nextRegulationResetSeason
            regSeasons = state.regulationResetSeasons
        }

        nextTeams = nextTeams.map { t ->
            t.copy(ratingHistory = (t.ratingHistory + t.specs.overallRating()).takeLast(15))
        }

        val summary = SeasonSummary(
            season = state.season,
            wdcDriverName = wdc.name,
            wdcPoints = wdc.seasonPoints,
            wccTeamName = wcc.name,
            wccPoints = wcc.seasonPoints,
            regulationReset = isRegReset,
            retiredDrivers = retiredNames,
            promotedRookies = promotedNames
        )

        val nextState = state.copy(
            season = state.season + 1,
            currentRoundIndex = 0,
            teams = nextTeams,
            drivers = survivingDrivers,
            youthAcademy = updatedYouth,
            freeAgents = updatedFree,
            nextRegulationResetSeason = nextRegSeason,
            regulationResetSeasons = regSeasons,
            championHistory = state.championHistory + champRecord,
            hallOfFame = newHallOfFame.sortedByDescending { it.careerTitles * 1000 + it.careerWins * 20 + it.careerPoints },
            lastQualifying = null,
            lastRaceResult = null,
            recentRdLog = (regLog + state.recentRdLog).take(30)
        )
        return nextState to summary
    }

    private fun applyAgeCurve(
        drv: Driver,
        newAge: Int,
        principalImpactMultiplier: Double,
        playerTeamId: String,
        rng: DeterministicRng
    ): com.apexai.simcore.model.DriverDna {
        val playerBonus = if (drv.teamId == playerTeamId) (principalImpactMultiplier - 1.0) * 0.85 else 0.0
        val baseDelta = when {
            newAge <= 23 -> rng.nextDouble(0.9, 2.4) + playerBonus
            newAge <= drv.peakAge -> rng.nextDouble(0.1, 1.1) + playerBonus * 0.6
            newAge <= 32 -> rng.nextDouble(-0.7, 0.5)
            else -> rng.nextDouble(-2.3, -0.4)
        }
        val d = drv.dna
        return d.copy(
            pace = d.pace + baseDelta,
            smoothness = d.smoothness + baseDelta * 0.75 + (if (newAge <= 30) 0.35 else -0.25),
            overtaking = d.overtaking + baseDelta * 0.85,
            defending = d.defending + baseDelta * 0.7,
            consistency = d.consistency + (if (newAge <= 32) 0.75 else -0.55),
            wet = d.wet + baseDelta * 0.6 + 0.25,
            feedback = d.feedback + (if (newAge <= 34) 0.6 else -0.2)
        ).clamped(35.0, 99.0)
    }

    /** Player action: promote a youth academy or free agent into a seat on the player's team. */
    fun signDriverToPlayerTeam(state: CareerState, incomingDriverId: String, replaceDriverId: String): CareerState {
        val replacing = state.drivers.firstOrNull { it.id == replaceDriverId && it.teamId == state.playerTeamId } ?: return state
        val fromYouth = state.youthAcademy.firstOrNull { it.id == incomingDriverId }
        val fromFree = state.freeAgents.firstOrNull { it.id == incomingDriverId }
        val incoming = fromYouth ?: fromFree ?: return state

        val updatedDrivers = state.drivers.map { d ->
            if (d.id == replaceDriverId) {
                incoming.copy(teamId = state.playerTeamId, carNumber = replacing.carNumber, isYouthProspect = false, seasonPoints = 0, seasonWins = 0, seasonPodiums = 0)
            } else d
        }
        val updatedYouth = state.youthAcademy.filterNot { it.id == incomingDriverId }
        val updatedFree = (state.freeAgents.filterNot { it.id == incomingDriverId } + replacing.copy(teamId = null, seasonPoints = 0, seasonWins = 0, seasonPodiums = 0)).take(10)
        return state.copy(drivers = updatedDrivers, youthAcademy = updatedYouth, freeAgents = updatedFree)
    }

    /** Player action: set training focus for a driver. */
    fun setDriverTrainingFocus(state: CareerState, driverId: String, focus: TrainingFocus): CareerState {
        return state.copy(
            drivers = state.drivers.map { if (it.id == driverId) it.copy(trainingFocus = focus) else it }
        )
    }

    /** Player action: run an R&D upgrade project for the player team. */
    fun runPlayerRdProject(state: CareerState, subsystem: RdSubsystem, risk: RdRiskLevel): Pair<CareerState, RdProjectResult> {
        val team = state.playerTeam()
        val teamDrvs = state.activeDriversForTeam(team.id)
        val rng = DeterministicRng(state.masterSeed xor (state.season * 31L + state.currentRoundIndex * 97L + state.recentRdLog.size * 131L))
        val (updatedTeam, result) = RdEngine.developSubsystem(
            team = team,
            teamDrivers = teamDrvs,
            subsystem = subsystem,
            risk = risk,
            principalImpactMultiplier = state.principalImpactMultiplier.toDouble(),
            rng = rng
        )
        return state.copy(
            teams = state.teams.map { if (it.id == updatedTeam.id) updatedTeam else it },
            recentRdLog = (listOf(result.message) + state.recentRdLog).take(30)
        ) to result
    }

    fun runPlayerConceptRedesign(state: CareerState): Pair<CareerState, String> {
        val team = state.playerTeam()
        val rng = DeterministicRng(state.masterSeed xor (state.season * 71L + state.recentRdLog.size * 17L))
        val (updatedTeam, msg) = RdEngine.performConceptRedesign(team, rng)
        return state.copy(
            teams = state.teams.map { if (it.id == updatedTeam.id) updatedTeam else it },
            recentRdLog = (listOf(msg) + state.recentRdLog).take(30)
        ) to msg
    }

    fun replacePlayerComponent(state: CareerState, component: String): Pair<CareerState, String> {
        val team = state.playerTeam()
        val (updatedTeam, msg) = RdEngine.replaceComponent(team, component)
        return state.copy(
            teams = state.teams.map { if (it.id == updatedTeam.id) updatedTeam else it },
            recentRdLog = (listOf(msg) + state.recentRdLog).take(30)
        ) to msg
    }

    /** Coroutine parallel batch simulator strictly for headless off-season / test sweeps. */
    suspend fun runParallelBatchSimulations(
        state: CareerState,
        seeds: List<Long>
    ): List<RaceResult> = withContext(Dispatchers.Default) {
        val lut = getTrackLut(state.currentTrackId())
        val teamsById = state.teams.associateBy { it.id }
        seeds.map { seed ->
            async {
                RaceEngine(
                    trackLut = lut,
                    drivers = state.drivers,
                    teamsById = teamsById,
                    config = RaceConfig(
                        totalLaps = state.defaultRaceLaps,
                        seed = seed,
                        hooks = RacecraftEngine()
                    )
                ).runToCompletion()
            }
        }.awaitAll()
    }

    private fun deriveRoundSeed(state: CareerState): Long =
        state.masterSeed xor (state.season.toLong() * 0x517CC1B727220A95L) xor (state.currentRoundIndex.toLong() * -7046029254386353131L)
}
