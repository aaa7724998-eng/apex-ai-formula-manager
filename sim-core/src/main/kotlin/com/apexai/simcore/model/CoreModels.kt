package com.apexai.simcore.model

import kotlinx.serialization.Serializable

@Serializable
enum class TyreCompound(
    val shortCode: String,
    val isWetTyre: Boolean,
    val bitMask: Int,
    val optimalTempC: Double,
    val tempWindowHalfWidthC: Double,
    val baseGrip: Double,
    val wearRatePerKm: Double,
    val cliffThreshold: Double
) {
    SOFT("S", false, 1 shl 0, 100.0, 12.0, 1.075, 0.0255, 0.62),
    MEDIUM("M", false, 1 shl 1, 95.0, 13.0, 1.025, 0.0175, 0.68),
    HARD("H", false, 1 shl 2, 92.0, 14.0, 0.985, 0.0122, 0.74),
    INTER("I", true, 1 shl 3, 72.0, 14.0, 0.945, 0.0165, 0.70),
    WET("W", true, 1 shl 4, 62.0, 15.0, 0.905, 0.0145, 0.72);

    companion object {
        val DRY_COMPOUNDS = listOf(SOFT, MEDIUM, HARD)
        val ALL = entries
    }
}

@Serializable
enum class WeatherCondition(val displayName: String, val targetWetness: Double, val rainIntensity: Double) {
    DRY("Dry", 0.0, 0.0),
    LIGHT_RAIN("Light Rain", 0.48, 0.0095),
    HEAVY_RAIN("Heavy Rain", 0.94, 0.0220)
}

@Serializable
enum class FlagStatus {
    GREEN,
    YELLOW,
    VSC,
    SC
}

@Serializable
enum class PushMode(
    val label: String,
    val paceFactor: Double,
    val tyreWearFactor: Double,
    val tyreHeatFactor: Double,
    val fuelBurnFactor: Double,
    val ersDeployRate: Double
) {
    OVERDRIVE("Overdrive", 1.026, 1.38, 1.28, 1.18, 0.110),
    PUSH("Push", 1.012, 1.16, 1.12, 1.07, 0.075),
    STANDARD("Balanced", 1.000, 1.00, 1.00, 1.00, 0.045),
    CONSERVE("Conserve", 0.986, 0.79, 0.84, 0.90, 0.015),
    SUPER_SAVE("Tyre Save", 0.972, 0.62, 0.70, 0.82, -0.020)
}

@Serializable
enum class CarStatus {
    RACING,
    FINISHED,
    DNF
}

@Serializable
enum class TeamOrderType(val label: String) {
    NONE("Free Race"),
    SWAP_POSITIONS("Swap Positions"),
    HOLD_UP_RIVALS("Hold Up Rivals"),
    SLIPSTREAM_TOW("Slipstream Tow")
}

@Serializable
enum class TrainingFocus(val label: String) {
    BALANCED("Balanced"),
    ONE_LAP_PACE("Quali / Pace"),
    TYRE_MASTERY("Tyre Mastery"),
    RACECRAFT("Overtake & Defense"),
    WET_SPECIALIST("Wet Specialist")
}

@Serializable
data class CarSpecs(
    // Power Unit
    val horsepower: Double = 75.0,
    val ersEfficiency: Double = 75.0,
    val reliability: Double = 75.0,
    // Aerodynamics
    val lowSpeedDownforce: Double = 75.0,
    val highSpeedDownforce: Double = 75.0,
    val dragEfficiency: Double = 75.0,
    // Chassis & Suspension
    val mechanicalGrip: Double = 75.0,
    val tyrePreservation: Double = 75.0,
    val weightOptimization: Double = 75.0
) {
    fun overallRating(): Double = (
        horsepower * 0.15 +
            ersEfficiency * 0.08 +
            reliability * 0.07 +
            lowSpeedDownforce * 0.13 +
            highSpeedDownforce * 0.14 +
            dragEfficiency * 0.10 +
            mechanicalGrip * 0.13 +
            tyrePreservation * 0.11 +
            weightOptimization * 0.09
        )

    fun powerUnitRating(): Double = (horsepower * 0.55 + ersEfficiency * 0.25 + reliability * 0.20)
    fun aeroRating(): Double = (lowSpeedDownforce * 0.35 + highSpeedDownforce * 0.38 + dragEfficiency * 0.27)
    fun chassisRating(): Double = (mechanicalGrip * 0.40 + tyrePreservation * 0.35 + weightOptimization * 0.25)

    fun clamped(minVal: Double = 35.0, maxVal: Double = 115.0): CarSpecs = copy(
        horsepower = horsepower.coerceIn(minVal, maxVal),
        ersEfficiency = ersEfficiency.coerceIn(minVal, maxVal),
        reliability = reliability.coerceIn(minVal, maxVal),
        lowSpeedDownforce = lowSpeedDownforce.coerceIn(minVal, maxVal),
        highSpeedDownforce = highSpeedDownforce.coerceIn(minVal, maxVal),
        dragEfficiency = dragEfficiency.coerceIn(minVal, maxVal),
        mechanicalGrip = mechanicalGrip.coerceIn(minVal, maxVal),
        tyrePreservation = tyrePreservation.coerceIn(minVal, maxVal),
        weightOptimization = weightOptimization.coerceIn(minVal, maxVal)
    )

    fun hasNonFinite(): Boolean = listOf(
        horsepower, ersEfficiency, reliability,
        lowSpeedDownforce, highSpeedDownforce, dragEfficiency,
        mechanicalGrip, tyrePreservation, weightOptimization
    ).any { !it.isFinite() }

    companion object {
        fun uniform(value: Double = 75.0) = CarSpecs(
            value, value, value, value, value, value, value, value, value
        )
    }
}

@Serializable
data class DriverDna(
    val pace: Double,
    val smoothness: Double,
    val overtaking: Double,
    val defending: Double,
    val consistency: Double,
    val wet: Double,
    val feedback: Double
) {
    fun overall(): Double = (
        pace * 0.26 +
            smoothness * 0.14 +
            overtaking * 0.13 +
            defending * 0.11 +
            consistency * 0.15 +
            wet * 0.11 +
            feedback * 0.10
        )

    fun clamped(minVal: Double = 30.0, maxVal: Double = 100.0): DriverDna = copy(
        pace = pace.coerceIn(minVal, maxVal),
        smoothness = smoothness.coerceIn(minVal, maxVal),
        overtaking = overtaking.coerceIn(minVal, maxVal),
        defending = defending.coerceIn(minVal, maxVal),
        consistency = consistency.coerceIn(minVal, maxVal),
        wet = wet.coerceIn(minVal, maxVal),
        feedback = feedback.coerceIn(minVal, maxVal)
    )

    fun hasNonFinite(): Boolean = listOf(
        pace, smoothness, overtaking, defending, consistency, wet, feedback
    ).any { !it.isFinite() }
}

@Serializable
data class DriverPersonality(
    val aggression: Double,
    val composure: Double,
    val ego: Double,
    val obedience: Double,
    val risk: Double
) {
    fun clamped(): DriverPersonality = copy(
        aggression = aggression.coerceIn(5.0, 100.0),
        composure = composure.coerceIn(5.0, 100.0),
        ego = ego.coerceIn(5.0, 100.0),
        obedience = obedience.coerceIn(5.0, 100.0),
        risk = risk.coerceIn(5.0, 100.0)
    )
}

/**
 * 8-dimensional continuous evolvable driving strategy genome directly bound to physics.
 * Every dimension lies in [0.0f, 1.0f].
 */
@Serializable
data class StrategyGenome(
    val brakingPointOffset: Float = 0.5f,
    val apexCutBias: Float = 0.5f,
    val exitThrottleAggression: Float = 0.5f,
    val liftAndCoastRatio: Float = 0.5f,
    val overtakeRiskThreshold: Float = 0.5f,
    val defendWeaveBias: Float = 0.5f,
    val pitWindowBias: Float = 0.5f,
    val wetWeatherCaution: Float = 0.5f
) {
    fun toFloatArray(): FloatArray = floatArrayOf(
        brakingPointOffset,
        apexCutBias,
        exitThrottleAggression,
        liftAndCoastRatio,
        overtakeRiskThreshold,
        defendWeaveBias,
        pitWindowBias,
        wetWeatherCaution
    )

    fun clamped(): StrategyGenome = StrategyGenome(
        brakingPointOffset = brakingPointOffset.coerceIn(0.02f, 0.98f),
        apexCutBias = apexCutBias.coerceIn(0.02f, 0.98f),
        exitThrottleAggression = exitThrottleAggression.coerceIn(0.02f, 0.98f),
        liftAndCoastRatio = liftAndCoastRatio.coerceIn(0.02f, 0.98f),
        overtakeRiskThreshold = overtakeRiskThreshold.coerceIn(0.02f, 0.98f),
        defendWeaveBias = defendWeaveBias.coerceIn(0.02f, 0.98f),
        pitWindowBias = pitWindowBias.coerceIn(0.02f, 0.98f),
        wetWeatherCaution = wetWeatherCaution.coerceIn(0.02f, 0.98f)
    )

    fun hasNonFinite(): Boolean = toFloatArray().any { !it.isFinite() }

    companion object {
        const val DIMENSIONS = 8
        val DIMENSION_NAMES = listOf(
            "Braking",
            "Apex Cut",
            "Exit Throttle",
            "Lift & Coast",
            "Overtake Risk",
            "Defense Weave",
            "Pit Window",
            "Wet Caution"
        )

        fun baseline(): StrategyGenome = StrategyGenome()

        fun fromArray(a: FloatArray): StrategyGenome = StrategyGenome(
            brakingPointOffset = a[0],
            apexCutBias = a[1],
            exitThrottleAggression = a[2],
            liftAndCoastRatio = a[3],
            overtakeRiskThreshold = a[4],
            defendWeaveBias = a[5],
            pitWindowBias = a[6],
            wetWeatherCaution = a[7]
        ).clamped()
    }
}

@Serializable
data class GenomeSnapshot(
    val season: Int,
    val raceNumber: Int,
    val genome: StrategyGenome,
    val avgLapSeconds: Double,
    val reward: Double
)

@Serializable
data class Driver(
    val id: String,
    val code: String,
    val name: String,
    val nationality: String,
    val age: Int,
    val peakAge: Int = 28,
    val retireAge: Int = 38,
    val teamId: String? = null,
    val carNumber: Int = 1,
    val dna: DriverDna,
    val personality: DriverPersonality,
    val genome: StrategyGenome = StrategyGenome.baseline(),
    val trainingFocus: TrainingFocus = TrainingFocus.BALANCED,
    val evolutionMomentum: List<Float> = List(StrategyGenome.DIMENSIONS) { 0f },
    val bestGenome: StrategyGenome = StrategyGenome.baseline(),
    val bestReward: Double = Double.NEGATIVE_INFINITY,
    val careerStarts: Int = 0,
    val careerWins: Int = 0,
    val careerPodiums: Int = 0,
    val careerPoles: Int = 0,
    val careerFastestLaps: Int = 0,
    val careerPoints: Int = 0,
    val careerTitles: Int = 0,
    val seasonPoints: Int = 0,
    val seasonWins: Int = 0,
    val seasonPodiums: Int = 0,
    val salaryMillions: Double = 6.0,
    val isYouthProspect: Boolean = false,
    val genomeHistory: List<GenomeSnapshot> = emptyList(),
    val ratingHistory: List<Double> = emptyList()
)

@Serializable
data class ComponentWear(
    val powerUnitWear: Double = 0.0,
    val gearboxWear: Double = 0.0,
    val batteryWear: Double = 0.0,
    val puUsedCount: Int = 1,
    val gearboxUsedCount: Int = 1,
    val batteryUsedCount: Int = 1,
    val pendingGridPenalty: Int = 0
)

@Serializable
data class Team(
    val id: String,
    val name: String,
    val shortName: String,
    val primaryColorHex: String,
    val secondaryColorHex: String,
    val accentColorHex: String,
    val specs: CarSpecs,
    val conceptCeiling: Double = 104.0,
    val budgetMillions: Double = 135.0,
    val costCapSpentMillions: Double = 0.0,
    val atrEfficiency: Double = 1.0,
    val windTunnelCalibration: Double = 0.72,
    val rivalryLevel: Double = 0.15,
    val componentWear: ComponentWear = ComponentWear(),
    val seasonPoints: Int = 0,
    val seasonWins: Int = 0,
    val totalTitles: Int = 0,
    val isPlayerTeam: Boolean = false,
    val ratingHistory: List<Double> = emptyList()
)

@Serializable
data class NamingOverridePack(
    val packId: String,
    val displayName: String,
    val description: String = "",
    val trackNames: Map<String, String> = emptyMap(),
    val trackCountries: Map<String, String> = emptyMap(),
    val teamNames: Map<String, String> = emptyMap(),
    val teamShortNames: Map<String, String> = emptyMap(),
    val teamColors: Map<String, String> = emptyMap(),
    val driverNames: Map<String, String> = emptyMap(),
    val driverCodes: Map<String, String> = emptyMap()
)

@Serializable
data class QualifyingEntry(
    val driverId: String,
    val driverCode: String,
    val teamId: String,
    val gridPosition: Int,
    val bestLapSeconds: Double,
    val q1LapSeconds: Double,
    val q2LapSeconds: Double? = null,
    val q3LapSeconds: Double? = null,
    val knockedOutIn: String = "Q3",
    val compoundUsed: TyreCompound = TyreCompound.SOFT
)

@Serializable
data class QualifyingResult(
    val trackId: String,
    val weather: WeatherCondition,
    val entries: List<QualifyingEntry>
)

@Serializable
data class RaceLapRecord(
    val lap: Int,
    val lapTimeSeconds: Double,
    val tyreCompound: TyreCompound,
    val tyreWearEnd: Double,
    val tyreTempEndC: Double,
    val avgTrackWetness: Double
)

@Serializable
data class DriverRaceResult(
    val driverId: String,
    val driverCode: String,
    val teamId: String,
    val startPosition: Int,
    val finishPosition: Int,
    val status: CarStatus,
    val dnfReason: String? = null,
    val lapsCompleted: Int,
    val totalTimeSeconds: Double,
    val gapToLeaderSeconds: Double,
    val bestLapSeconds: Double,
    val avgLapSeconds: Double,
    val pitStops: Int,
    val penaltiesSeconds: Int,
    val penaltyReasons: List<String> = emptyList(),
    val usedCompounds: List<TyreCompound>,
    val wetRuleExempt: Boolean,
    val twoCompoundRuleViolated: Boolean,
    val remainingTyreWear: Double,
    val remainingFuelKg: Double,
    val pointsAwarded: Int,
    val fastestLapBonus: Boolean,
    val overtakesMade: Int,
    val incidents: Int,
    val mistakes: Int,
    val wingDamageEvents: Int,
    val lapHistory: List<RaceLapRecord> = emptyList()
)

@Serializable
data class RaceEventLog(
    val lap: Int,
    val timeSeconds: Double,
    val message: String,
    val severity: String = "INFO" // INFO, WARN, INCIDENT, STRATEGY, WEATHER
)

@Serializable
data class RaceResult(
    val trackId: String,
    val trackName: String,
    val seed: Long,
    val totalLaps: Int,
    val declaredWetRace: Boolean,
    val maxTrackWetness: Double,
    val safetyCarDeployments: Int,
    val vscDeployments: Int,
    val fastestLapDriverId: String?,
    val fastestLapSeconds: Double,
    val results: List<DriverRaceResult>,
    val events: List<RaceEventLog>
)
