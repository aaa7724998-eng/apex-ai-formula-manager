package com.apexai.simcore.career

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.DriverDna
import com.apexai.simcore.model.DriverPersonality
import com.apexai.simcore.model.NamingOverridePack
import com.apexai.simcore.model.StrategyGenome
import com.apexai.simcore.model.Team
import com.apexai.simcore.model.TrainingFocus
import com.apexai.simcore.track.TrackRepository

/**
 * Generates realistic original default teams (10), active drivers (20),
 * youth academy prospects (10), and free agents (6).
 * Option B: Supports clean NamingOverridePack overlay without touching simulation logic.
 */
object DefaultRosterFactory {

    private data class TeamSeed(
        val id: String,
        val name: String,
        val short: String,
        val primary: String,
        val secondary: String,
        val accent: String,
        val baseRating: Double
    )

    private val teamSeeds = listOf(
        TeamSeed("team_apex", "Apex Horizon Racing", "APX", "#00E5FF", "#0B1622", "#FFB300", 78.5),
        TeamSeed("team_scuderia", "Scuderia Valenza", "VLZ", "#FF2A44", "#1A0B0E", "#FFE066", 81.0),
        TeamSeed("team_cobalt", "Cobalt Works GP", "CBL", "#2979FF", "#0C152B", "#00E5FF", 81.8),
        TeamSeed("team_solaris", "Solaris Motorsport", "SLR", "#FF8F00", "#1E1406", "#29B6F6", 80.2),
        TeamSeed("team_silver", "Stahl Silber Racing", "SSR", "#90A4AE", "#10161A", "#00E676", 79.4),
        TeamSeed("team_verdant", "Verdant British GP", "VRD", "#00BFA5", "#071D1A", "#CDDC39", 77.2),
        TeamSeed("team_azure", "Azurite Factory", "AZR", "#26C6DA", "#101A26", "#FF4081", 75.5),
        TeamSeed("team_toro", "Vento Junior Team", "VNT", "#5C6BC0", "#0D1022", "#FFFFFF", 74.6),
        TeamSeed("team_nordic", "Nordic Pulse F1", "NRD", "#66BB6A", "#0B190C", "#263238", 73.2),
        TeamSeed("team_atlas", "Atlas American GP", "ATL", "#ECEFF1", "#1B1E24", "#FF3D00", 72.4)
    )

    private val driverNames = listOf(
        "Lukas Lindqvist" to "LIN", "Mateo Navarro" to "NAV",
        "Marco Bellini" to "BEL", "Charles Laurent" to "LAU",
        "Max Vermeer" to "VER", "Liam Hartley" to "HAR",
        "Lando Bennett" to "BEN", "Oscar Reid" to "REI",
        "George Whitaker" to "WHI", "Kimi Virtanen" to "VIR",
        "Fernando Alvarez" to "ALV", "Lance Mercer" to "MER",
        "Pierre Moreau" to "MOR", "Esteban Vidal" to "VID",
        "Yuki Takahashi" to "TAK", "Isack Durand" to "DUR",
        "Alex Soraya" to "SOR", "Carlos Mendoza" to "MEN",
        "Nico Hofmann" to "HOF", "Oliver Brooks" to "BRK"
    )

    private val rookieFirstNames = listOf(
        "Kenji", "Soren", "Thiago", "Enzo", "Rafael", "Hugo", "Callum", "Arjun",
        "Theo", "Victor", "Gabriel", "Tomas", "Noah", "Lucas", "Daniel", "Diego",
        "Matteo", "Jules", "Anton", "Sebastian", "Riku", "Mikkel", "Owen", "Elias"
    )
    private val rookieLastNames = listOf(
        "Sato", "Bergstrom", "Costa", "Moretti", "Pereira", "Dupont", "Fraser", "Patel",
        "Vance", "Kovacs", "Silva", "Nowak", "Richter", "Lindholm", "Keller", "Herrera",
        "Conti", "Lefevre", "Sokolov", "Bauer", "Nakamura", "Hansen", "Clarke", "Weber"
    )
    private val nationalities = listOf("GBR", "JPN", "FRA", "ESP", "ITA", "NED", "AUS", "BRA", "GER", "FIN", "SWE", "CAN", "MEX", "USA", "AUT")

    fun createNewCareer(
        seed: Long = 20260001L,
        playerTeamId: String = "team_apex",
        defaultRaceLaps: Int = 15,
        principalImpactMultiplier: Float = 1.5f
    ): CareerState {
        val rng = DeterministicRng(seed)
        val tracks = TrackRepository.loadDefaultTracks()
        val calendarIds = tracks.map { it.id }

        val teams = teamSeeds.mapIndexed { idx, ts ->
            val j = { rng.nextDouble(-2.8, 2.8) }
            val b = ts.baseRating
            val specs = CarSpecs(
                horsepower = b + j(),
                ersEfficiency = b + j(),
                reliability = b + j(),
                lowSpeedDownforce = b + j(),
                highSpeedDownforce = b + j(),
                dragEfficiency = b + j(),
                mechanicalGrip = b + j(),
                tyrePreservation = b + j(),
                weightOptimization = b + j()
            ).clamped(62.0, 90.0)
            Team(
                id = ts.id,
                name = ts.name,
                shortName = ts.short,
                primaryColorHex = ts.primary,
                secondaryColorHex = ts.secondary,
                accentColorHex = ts.accent,
                specs = specs,
                conceptCeiling = rng.nextDouble(101.0, 108.0),
                budgetMillions = 135.0,
                costCapSpentMillions = 0.0,
                atrEfficiency = RdEngine.computeAtrEfficiency(idx + 1, teamSeeds.size),
                windTunnelCalibration = rng.nextDouble(0.68, 0.84),
                rivalryLevel = rng.nextDouble(0.10, 0.35),
                isPlayerTeam = ts.id == playerTeamId,
                ratingHistory = listOf(specs.overallRating())
            )
        }

        val drivers = mutableListOf<Driver>()
        val focuses = TrainingFocus.entries
        for (i in 0 until 20) {
            val teamIdx = i / 2
            val team = teams[teamIdx]
            val (rawName, code) = driverNames[i]
            val cleanName = if (rawName.contains("-")) rawName.substringBefore("-") + " " + code.lowercase().replaceFirstChar { it.uppercase() } else rawName
            val age = rng.nextInt(20, 36)
            val baseSkill = (team.specs.overallRating() * 0.60 + 28.0 + rng.nextDouble(-4.5, 6.5)).coerceIn(66.0, 92.0)
            drivers += Driver(
                id = "drv_${i + 1}",
                code = code,
                name = cleanName,
                nationality = nationalities[rng.nextInt(nationalities.size)],
                age = age,
                peakAge = rng.nextInt(26, 31),
                retireAge = rng.nextInt(36, 41),
                teamId = team.id,
                carNumber = (i % 2) + 1,
                dna = DriverDna(
                    pace = (baseSkill + rng.nextDouble(-6.0, 7.0)).coerceIn(58.0, 96.0),
                    smoothness = (baseSkill + rng.nextDouble(-9.0, 9.0)).coerceIn(54.0, 95.0),
                    overtaking = (baseSkill + rng.nextDouble(-8.0, 8.0)).coerceIn(55.0, 95.0),
                    defending = (baseSkill + rng.nextDouble(-8.0, 8.0)).coerceIn(55.0, 94.0),
                    consistency = (baseSkill + rng.nextDouble(-8.0, 8.0)).coerceIn(55.0, 95.0),
                    wet = (baseSkill + rng.nextDouble(-12.0, 12.0)).coerceIn(50.0, 96.0),
                    feedback = (baseSkill + rng.nextDouble(-10.0, 10.0)).coerceIn(52.0, 94.0)
                ).clamped(),
                personality = DriverPersonality(
                    aggression = rng.nextDouble(28.0, 92.0),
                    composure = rng.nextDouble(34.0, 92.0),
                    ego = rng.nextDouble(25.0, 92.0),
                    obedience = rng.nextDouble(28.0, 92.0),
                    risk = rng.nextDouble(26.0, 90.0)
                ).clamped(),
                genome = StrategyGenome.baseline(),
                trainingFocus = focuses[i % focuses.size],
                salaryMillions = (4.0 + (baseSkill - 68.0) * 0.65).coerceIn(2.0, 24.0),
                ratingHistory = listOf(baseSkill)
            )
        }

        val youthAcademy = (0 until 10).map { idx ->
            generateRookie(id = "acad_1_${idx + 1}", rng = rng, isProspect = true)
        }
        val freeAgents = (0 until 6).map { idx ->
            generateRookie(id = "fa_1_${idx + 1}", rng = rng, isProspect = false, minAge = 22, maxAge = 30)
        }

        return CareerState(
            season = 1,
            currentRoundIndex = 0,
            calendarTrackIds = calendarIds,
            teams = teams,
            drivers = drivers,
            youthAcademy = youthAcademy,
            freeAgents = freeAgents,
            playerTeamId = playerTeamId,
            principalImpactMultiplier = principalImpactMultiplier,
            defaultRaceLaps = defaultRaceLaps,
            nextRegulationResetSeason = 3,
            masterSeed = seed
        )
    }

    fun generateRookie(
        id: String,
        rng: DeterministicRng,
        isProspect: Boolean = true,
        minAge: Int = 18,
        maxAge: Int = 22
    ): Driver {
        val first = rookieFirstNames[rng.nextInt(rookieFirstNames.size)]
        val last = rookieLastNames[rng.nextInt(rookieLastNames.size)]
        val code = last.take(3).uppercase()
        val age = rng.nextInt(minAge, maxAge + 1)
        val base = if (isProspect) rng.nextDouble(58.0, 74.0) else rng.nextDouble(65.0, 78.0)
        val dna = DriverDna(
            pace = base + rng.nextDouble(-6.0, 10.0),
            smoothness = base + rng.nextDouble(-8.0, 8.0),
            overtaking = base + rng.nextDouble(-7.0, 9.0),
            defending = base + rng.nextDouble(-8.0, 8.0),
            consistency = base + rng.nextDouble(-10.0, 6.0),
            wet = base + rng.nextDouble(-10.0, 12.0),
            feedback = base + rng.nextDouble(-8.0, 8.0)
        ).clamped()
        return Driver(
            id = id,
            code = code,
            name = "$first $last",
            nationality = nationalities[rng.nextInt(nationalities.size)],
            age = age,
            peakAge = rng.nextInt(26, 31),
            retireAge = rng.nextInt(36, 41),
            teamId = null,
            carNumber = 1,
            dna = dna,
            personality = DriverPersonality(
                aggression = rng.nextDouble(30.0, 92.0),
                composure = rng.nextDouble(28.0, 88.0),
                ego = rng.nextDouble(25.0, 90.0),
                obedience = rng.nextDouble(32.0, 92.0),
                risk = rng.nextDouble(30.0, 90.0)
            ).clamped(),
            genome = StrategyGenome.baseline(),
            trainingFocus = TrainingFocus.entries[rng.nextInt(TrainingFocus.entries.size)],
            salaryMillions = if (isProspect) rng.nextDouble(1.2, 3.2) else rng.nextDouble(2.5, 6.5),
            isYouthProspect = isProspect,
            ratingHistory = listOf(dna.overall())
        )
    }

    /** Applies a NamingOverridePack to teams and drivers cleanly (display-only overlay). */
    fun applyNamingPack(state: CareerState, pack: NamingOverridePack): CareerState {
        return state.copy(
            activeNamingPackId = pack.packId,
            teams = state.teams.map { t ->
                t.copy(
                    name = pack.teamNames[t.id] ?: t.name,
                    shortName = pack.teamShortNames[t.id] ?: t.shortName,
                    primaryColorHex = pack.teamColors[t.id] ?: t.primaryColorHex
                )
            },
            drivers = state.drivers.map { d ->
                d.copy(
                    name = pack.driverNames[d.id] ?: d.name,
                    code = pack.driverCodes[d.id] ?: d.code
                )
            }
        )
    }
}
