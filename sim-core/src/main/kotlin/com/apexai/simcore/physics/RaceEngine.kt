package com.apexai.simcore.physics

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.DriverRaceResult
import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.PushMode
import com.apexai.simcore.model.QualifyingEntry
import com.apexai.simcore.model.QualifyingResult
import com.apexai.simcore.model.RaceEventLog
import com.apexai.simcore.model.RaceLapRecord
import com.apexai.simcore.model.RaceResult
import com.apexai.simcore.model.Team
import com.apexai.simcore.model.TeamOrderType
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.track.TrackSample
import com.apexai.simcore.track.TrackSplineLut
import com.apexai.simcore.track.WorldPoint
import com.apexai.simcore.weather.WeatherEngine
import com.apexai.simcore.weather.WeatherSegment
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Optional extension hook allowing Stage 2 AI, racecraft, and advisor modules
 * to plug cleanly into the 60Hz loop without heap allocations.
 */
interface RaceStepHooks {
    fun onPreStep(engine: RaceEngine, dt: Double) {}
    fun onPostStep(engine: RaceEngine, dt: Double) {}
    fun onStrategyTick(engine: RaceEngine, car: CarSimState) {}
    fun isCustomRacecraftActive(): Boolean = false
}

data class RaceConfig(
    val totalLaps: Int = 15,
    val seed: Long = 42L,
    val forceDry: Boolean = false,
    val forcedWeatherSchedule: List<WeatherSegment>? = null,
    val disableIncidents: Boolean = false,
    val disableAutoPit: Boolean = false,
    val disableReliabilityDnf: Boolean = false,
    val useIdenticalSpecs: Boolean = false,
    val principalImpactMultiplier: Double = 1.5,
    val gridOrderDriverIds: List<String>? = null,
    val startingCompounds: Map<String, TyreCompound> = emptyMap(),
    val pendingGridPenaltiesByDriver: Map<String, Int> = emptyMap(),
    val useGenomePhysics: Boolean = true,
    val hooks: RaceStepHooks? = null
)

/**
 * Fixed-timestep 60Hz (dt = 1/60s) deterministic Formula-class race & qualifying simulator.
 * Single-threaded with pre-allocated scratch buffers so the inner loop triggers zero GC.
 */
class RaceEngine(
    val trackLut: TrackSplineLut,
    drivers: List<Driver>,
    teamsById: Map<String, Team>,
    val config: RaceConfig = RaceConfig()
) {
    val rng: DeterministicRng = DeterministicRng(config.seed)
    val weather: WeatherEngine = WeatherEngine.fromTrack(
        track = trackLut.definition,
        totalLaps = config.totalLaps,
        rng = rng.fork(WEATHER_SALT),
        forceDry = config.forceDry,
        forcedSchedule = config.forcedWeatherSchedule
    )

    val cars: Array<CarSimState>
    val orderIndices: IntArray // Sorted car indices by race standing (insertion sort, zero alloc)
    val events: MutableList<RaceEventLog> = ArrayList(64)

    var elapsedTime: Double = 0.0
        private set
    var tickCount: Long = 0L
        private set
    var flagStatus: FlagStatus = FlagStatus.GREEN
        private set
    var flagTimerRemaining: Double = 0.0
        private set
    var safetyCarDeployments: Int = 0
        private set
    var vscDeployments: Int = 0
        private set
    var raceFinished: Boolean = false
        private set
    var leaderLap: Int = 1
        private set
    var fastestLapDriverId: String? = null
        private set
    var fastestLapSeconds: Double = Double.POSITIVE_INFINITY
        private set

    // Zero-allocation scratch buffers reused every physics step
    private val sampleBuf = TrackSample()
    private val worldBuf = WorldPoint()
    private var strategyCheckAccum = 0.0
    private var drsCheckAccum = 0.0

    // Pre-computed per-car gap array
    private val carCount: Int

    init {
        val orderedDrivers = orderDriversForGrid(drivers, config)
        carCount = orderedDrivers.size
        val startFuel = config.totalLaps * (1.85 + trackLut.lengthMeters / 5000.0 * 0.45)

        val initWet = weather.trackWetness
        cars = Array(carCount) { i ->
            val drv = orderedDrivers[i]
            val team = teamsById[drv.teamId] ?: error("Missing team ${drv.teamId} for driver ${drv.id}")
            val specs = if (config.useIdenticalSpecs) CarSpecs.uniform(75.0) else team.specs
            val chosenCompound = config.startingCompounds[drv.id] ?: chooseStartCompound(initWet, i, config)
            CarSimState(
                index = i,
                driver = drv,
                team = team,
                effectiveSpecs = specs,
                startPosition = i + 1,
                initialCompound = chosenCompound,
                initialFuelKg = startFuel
            )
        }
        orderIndices = IntArray(carCount) { it }

        // Place cars staggered on the starting grid behind the finish line
        val len = trackLut.lengthMeters
        for (i in 0 until carCount) {
            val c = cars[i]
            val backOffset = 10.0 + i * 7.5
            c.s = trackLut.normalizeS(len - backOffset)
            c.d = if (i % 2 == 0) -2.4 else 2.4
            c.targetD = c.d
            c.totalDistance = -backOffset
            c.v = 0.0
            c.tyreTempC = chosenInitTemp(c.compound, weather.trackTempC)
            c.plannedPitLap = computeInitialPitLap(c.compound, c.driver, config.totalLaps)
            c.plannedNextCompound = pickNextDryCompound(c.compound, config.totalLaps - c.plannedPitLap)
            // Initial world pos
            trackLut.sampleInto(c.s, sampleBuf)
            trackLut.worldPositionInto(c.s, c.d, worldBuf)
            c.worldX = worldBuf.x
            c.worldY = worldBuf.y
            c.heading = sampleBuf.theta
            c.prevWorldX = c.worldX
            c.prevWorldY = c.worldY
            c.prevHeading = c.heading
        }

        // Log initial weather
        if (weather.currentCondition != WeatherCondition.DRY) {
            logEvent(1, "Wet start declared: ${weather.currentCondition.displayName}", "WEATHER")
        }
    }

    private fun chosenInitTemp(c: TyreCompound, trackTemp: Double): Double =
        (c.optimalTempC - 6.0).coerceAtLeast(trackTemp + 15.0)

    private fun chooseStartCompound(wetness: Double, gridIdx: Int, cfg: RaceConfig): TyreCompound {
        return when {
            wetness >= 0.62 -> TyreCompound.WET
            wetness >= 0.24 -> TyreCompound.INTER
            cfg.totalLaps <= 12 -> if (gridIdx < 6) TyreCompound.SOFT else TyreCompound.MEDIUM
            gridIdx < 8 -> TyreCompound.SOFT
            gridIdx < 16 -> TyreCompound.MEDIUM
            else -> TyreCompound.HARD
        }
    }

    private fun computeInitialPitLap(comp: TyreCompound, drv: Driver, totalLaps: Int): Int {
        val baseFrac = when (comp) {
            TyreCompound.SOFT -> 0.36
            TyreCompound.MEDIUM -> 0.50
            TyreCompound.HARD -> 0.63
            TyreCompound.INTER -> 0.50
            TyreCompound.WET -> 0.50
        }
        val pitBias = drv.genome.pitWindowBias // 0=early undercut, 1=late overcut
        val shiftedFrac = baseFrac + (pitBias - 0.5) * 0.14
        return (totalLaps * shiftedFrac).toInt().coerceIn(3, (totalLaps - 2).coerceAtLeast(3))
    }

    private fun pickNextDryCompound(current: TyreCompound, remainingLaps: Int): TyreCompound {
        return when {
            current == TyreCompound.SOFT -> if (remainingLaps >= 8) TyreCompound.HARD else TyreCompound.MEDIUM
            current == TyreCompound.MEDIUM -> if (remainingLaps >= 7) TyreCompound.HARD else TyreCompound.SOFT
            current == TyreCompound.HARD -> if (remainingLaps <= 8) TyreCompound.SOFT else TyreCompound.MEDIUM
            else -> if (remainingLaps <= 7) TyreCompound.SOFT else TyreCompound.MEDIUM
        }
    }

    /** Advance the entire simulation by exactly one fixed 60Hz tick (1/60s). */
    fun step(dt: Double = FIXED_DT) {
        if (raceFinished) return

        config.hooks?.onPreStep(this, dt)

        elapsedTime += dt
        tickCount++

        // Snapshot previous world poses for 120fps Draw-Phase interpolation
        for (i in 0 until carCount) {
            val c = cars[i]
            c.prevWorldX = c.worldX
            c.prevWorldY = c.worldY
            c.prevHeading = c.heading
            if (c.contactCooldown > 0.0) c.contactCooldown = max(0.0, c.contactCooldown - dt)
            if (c.mistakeTimer > 0.0) c.mistakeTimer = max(0.0, c.mistakeTimer - dt)
            if (c.lastPassedCarCooldown > 0.0) c.lastPassedCarCooldown = max(0.0, c.lastPassedCarCooldown - dt)
        }

        // Update dynamic weather & racing line drying
        var activeCount = 0
        for (i in 0 until carCount) if (cars[i].status == CarStatus.RACING && !cars[i].inPitLane) activeCount++
        val prevCond = weather.currentCondition
        val leaderProgressLap = cars[orderIndices[0]].lap.toDouble()
        weather.step(dt, leaderProgressLap, activeCount)
        if (weather.currentCondition != prevCond) {
            logEvent(leaderLap, "Weather changed to ${weather.currentCondition.displayName}", "WEATHER")
        }

        // Update flag status timers
        if (flagTimerRemaining > 0.0) {
            flagTimerRemaining -= dt
            if (flagTimerRemaining <= 0.0) {
                if (flagStatus == FlagStatus.SC || flagStatus == FlagStatus.VSC) {
                    logEvent(leaderLap, "${flagStatus.name} ending — Green Flag!", "INFO")
                }
                flagStatus = FlagStatus.GREEN
                flagTimerRemaining = 0.0
            }
        }

        // Periodic DRS eligibility, blue flag & aero draft update (~10Hz)
        drsCheckAccum += dt
        if (drsCheckAccum >= 0.10) {
            drsCheckAccum = 0.0
            updateAeroAndFlags()
        }

        // Periodic AI/advisor pit strategy check (~2Hz)
        strategyCheckAccum += dt
        if (strategyCheckAccum >= 0.50) {
            strategyCheckAccum = 0.0
            for (i in 0 until carCount) {
                val c = cars[i]
                if (c.status != CarStatus.RACING) continue
                val hook = config.hooks
                if (hook != null) {
                    hook.onStrategyTick(this, c)
                }
                if (!config.disableAutoPit && c.autoStrategyEnabled && !c.inPitLane && !c.pitRequested) {
                    evaluateDefaultAiPitStrategy(c)
                }
            }
        }

        // Integrate kinematics for each car
        val trackLen = trackLut.lengthMeters
        val halfW = trackLut.halfWidthMeters - 1.25
        val roughness = trackLut.definition.asphaltRoughness
        val gripMult = trackLut.definition.gripMultiplier
        val dfImp = trackLut.definition.downforceImportance

        for (i in 0 until carCount) {
            val c = cars[i]
            if (c.status != CarStatus.RACING) continue

            if (c.inPitLane) {
                updatePitLaneCar(c, dt)
                continue
            }

            // Sample track geometry at car's current s
            trackLut.sampleInto(c.s, sampleBuf)
            val kappa = sampleBuf.kappa
            val absK = abs(kappa)

            // 8D StrategyGenome modifiers (directly coupled to physics)
            val gBrake = if (config.useGenomePhysics) c.genomeArr[0].toDouble() else 0.5
            val gApex = if (config.useGenomePhysics) c.genomeArr[1].toDouble() else 0.5
            val gExit = if (config.useGenomePhysics) c.genomeArr[2].toDouble() else 0.5
            val gLift = if (config.useGenomePhysics) c.genomeArr[3].toDouble() else 0.5
            val gWetCaution = if (config.useGenomePhysics) c.genomeArr[7].toDouble() else 0.5

            val dna = c.driver.dna
            val specs = c.effectiveSpecs
            val localWet = weather.effectiveWetnessAt(c.d)

            // Desired lateral racing line: apex cut bias pulls car toward inside of corners
            val insideDir = if (kappa >= 0.0) 1.0 else -1.0
            val cornerStrength = (absK / 0.018).coerceIn(0.0, 1.0)
            if (c.pitRequested && isApproachingPit(c.s, trackLen)) {
                c.targetD = trackLut.definition.pitSide * halfW * 0.92
            } else {
                val apexPull = (0.35 + gApex * 0.65) * halfW * 0.80 * cornerStrength
                // Slight natural line drift when not controlled by racecraft hook
                if (config.hooks?.isCustomRacecraftActive() != true) {
                    c.targetD = insideDir * apexPull
                }
            }
            val latRate = 4.2 + (dna.consistency / 100.0) * 1.4
            val dErr = (c.targetD - c.d).coerceIn(-latRate * dt, latRate * dt)
            c.d = (c.d + dErr).coerceIn(-halfW, halfW)

            // Tyre grip (including cliff, temperature window, and wet/dry mismatch)
            val tyreGrip = TyreModel.computeGrip(c.compound, c.tyreWear, c.tyreTempC, localWet)

            // Compute effective cornering grip & speed limit
            val driverPaceSkill = 0.92 + (dna.pace / 100.0) * 0.145
            val driverWetSkill = if (localWet > 0.08) {
                val wBonus = ((dna.wet - 62.0) / 100.0) * 0.16 * localWet
                val cautionDiff = abs(gWetCaution - computeIdealWetCaution(dna.wet))
                val cautionPenalty = cautionDiff * 0.085 * localWet
                1.0 + wBonus - cautionPenalty
            } else {
                1.0
            }

            // Optimal genome alignment bonus / over-limit mistake penalty (smooth continuous physics!)
            val brakeOpt = computeIdealBrakingOffset(dna.consistency, dna.pace)
            val apexOpt = computeIdealApexBias(dna.consistency, dna.smoothness)
            val exitOpt = computeIdealExitThrottle(dna.smoothness, dna.pace)
            val liftOpt = computeIdealLiftAndCoast(dna.smoothness, roughness)

            // Continuous driving-style synergy: drivers uncalibrated from their DNA sweet spot
            // lose braking/corner/exit rhythm (up to ~2.4%), unlocking real lap time as their genome evolves.
            val brakeDiff = gBrake - brakeOpt
            val apexDiff = gApex - apexOpt
            val exitDiff = gExit - exitOpt
            val liftDiff = gLift - liftOpt
            val styleMismatchSq = brakeDiff * brakeDiff + apexDiff * apexDiff + exitDiff * exitDiff + liftDiff * liftDiff
            val styleRhythmFactor = (1.0 - styleMismatchSq * 0.075).coerceIn(0.92, 1.0)

            val wingDamagePenalty = 1.0 - c.frontWingDamage * 0.14
            val dirtyAirGrip = 1.0 - c.dirtyAirFactor * 0.135
            val pushPace = if (c.team.isPlayerTeam) {
                1.0 + (c.pushMode.paceFactor - 1.0) * config.principalImpactMultiplier.coerceIn(1.0, 2.5)
            } else {
                c.pushMode.paceFactor
            }

            // Aero & Chassis cornering grip
            val dfMix = specs.lowSpeedDownforce * dfImp + specs.highSpeedDownforce * (1.0 - dfImp * 0.55)
            val chassisGrip = 0.88 + (specs.mechanicalGrip * 0.48 + dfMix * 0.52) / 100.0 * 0.24
            // Cutting apex widens effective turn radius slightly (+corner speed) if within driver control
            val effectiveKappa = absK * (1.0 - (gApex - 0.5) * 0.13 * cornerStrength)
            val apexExcess = (gApex - apexOpt).coerceAtLeast(0.0)
            val apexOverdriveLoss = apexExcess * apexExcess * 0.14

            // Wet surface baseline grip reduction even with right tyres
            val wetBaseGrip = 1.0 - localWet * 0.22
            val maxLatAccel = (
                (30.5 + (c.v * c.v) * 0.0028 * (0.75 + dfMix / 160.0)) *
                    gripMult *
                    tyreGrip *
                    chassisGrip *
                    dirtyAirGrip *
                    wingDamagePenalty *
                    wetBaseGrip *
                    driverWetSkill *
                    styleRhythmFactor *
                    (1.0 - apexOverdriveLoss)
                ).coerceIn(11.0, 56.0)

            // Lookahead braking curve (single tight loop, zero alloc)
            var targetSpeed = 104.0
            // 1. Current corner limit
            if (effectiveKappa > 0.0012) {
                val curLimit = sqrt(maxLatAccel / effectiveKappa)
                if (curLimit < targetSpeed) targetSpeed = curLimit
            }

            // Brake point offset controls lookahead aggressiveness
            val brakeDecelBase = (27.0 + tyreGrip * 14.0) * (0.86 + (gBrake * 0.24)) * wetBaseGrip
            val brakeExcess = (gBrake - brakeOpt).coerceAtLeast(0.0)
            val lockupDrag = if (absK > 0.008) brakeExcess * brakeExcess * 4.2 else 0.0
            val lookaheadEffDecel = (brakeDecelBase - lockupDrag).coerceAtLeast(16.0)

            for (stepAhead in 1..10) {
                val dist = stepAhead * 24.0
                val ak = abs(trackLut.curvatureAt(c.s + dist))
                if (ak > 0.0025) {
                    val latLim = maxLatAccel * (if (ak > 0.015) 0.94 else 1.03)
                    val cornerV = sqrt(latLim / ak)
                    val allowedV = sqrt(cornerV * cornerV + 2.0 * lookaheadEffDecel * dist)
                    if (allowedV < targetSpeed) targetSpeed = allowedV
                }
            }

            // Lift-and-coast trims peak straight-line speed slightly while saving fuel/tyres
            val liftCoastSpeedFactor = 1.0 - gLift * 0.022
            val liftMismatch = abs(liftDiff) * 0.028
            targetSpeed *= (driverPaceSkill * pushPace * styleRhythmFactor * (1.0 - liftMismatch)).coerceIn(0.75, 1.15)

            // Respect SC / VSC speed caps
            when (flagStatus) {
                FlagStatus.SC -> targetSpeed = min(targetSpeed, 42.0)
                FlagStatus.VSC -> targetSpeed = min(targetSpeed, targetSpeed * 0.68)
                FlagStatus.YELLOW -> targetSpeed = min(targetSpeed, targetSpeed * 0.86)
                FlagStatus.GREEN -> Unit
            }

            // Apply brief driver mistake wobble if active
            if (c.mistakeTimer > 0.0) {
                targetSpeed *= (1.0 - c.mistakeSeverity).coerceIn(0.55, 0.95)
            }

            // Longitudinal acceleration: Power Unit + ERS + DRS + Slipstream - Drag - Weight
            val fuelWeightPenalty = 1.0 - (c.fuelKg / 120.0) * 0.065
            val weightOptBonus = 1.0 + ((specs.weightOptimization - 75.0) / 100.0) * 0.045
            val puFactor = 0.86 + (specs.horsepower / 100.0) * 0.27
            val dragFactor = 1.0 - ((specs.dragEfficiency - 75.0) / 100.0) * 0.16
            val drsBoost = if (c.drsActive && flagStatus == FlagStatus.GREEN) 1.105 else 1.0
            val slipstreamBoost = 1.0 + c.slipstreamFactor * 0.075

            // ERS deploy on straights, harvest on braking
            val ersPower = if (c.ersCharge > 0.08 && c.v > 38.0 && absK < 0.008 && flagStatus == FlagStatus.GREEN) {
                val deploy = (c.pushMode.ersDeployRate * (0.85 + specs.ersEfficiency / 220.0)).coerceAtLeast(0.0)
                c.ersCharge = (c.ersCharge - deploy * dt * 0.65).coerceIn(0.0, 1.0)
                1.0 + deploy * 0.45
            } else {
                1.0
            }

            val exitAggGain = 1.0 + (gExit - 0.5) * 0.10
            val exitExcess = (gExit - exitOpt).coerceAtLeast(0.0)
            val wheelspinPenalty = 1.0 - exitExcess * exitExcess * 0.16

            val vRatio = (c.v / 98.0).coerceIn(0.0, 1.2)
            val driveAccel = (
                15.6 *
                    puFactor *
                    fuelWeightPenalty *
                    weightOptBonus *
                    ersPower *
                    exitAggGain *
                    wheelspinPenalty *
                    liftCoastSpeedFactor *
                    tyreGrip.coerceIn(0.65, 1.08) *
                    (1.0 - vRatio * vRatio * 0.62 * dragFactor / (drsBoost * slipstreamBoost))
                ).coerceAtLeast(1.8)

            // Apply longitudinal control
            val speedError = targetSpeed - c.v
            if (speedError >= 0.0) {
                val accel = min(driveAccel, speedError / dt * 0.55 + driveAccel * 0.45)
                c.ax = accel.coerceIn(0.0, 18.0)
                c.throttle = (speedError / 12.0).coerceIn(0.25, 1.0)
                c.brake = 0.0
            } else {
                val decel = min(lookaheadEffDecel, -speedError / dt * 0.72 + 4.0)
                c.ax = -decel
                c.throttle = 0.0
                c.brake = (-speedError / 16.0).coerceIn(0.15, 1.0)
                // Harvest ERS under braking
                c.ersCharge = (c.ersCharge + (decel / 40.0) * 0.08 * dt).coerceIn(0.0, 1.0)
            }

            c.v = (c.v + c.ax * dt).coerceIn(14.0, 102.0)
            val ds = c.v * dt
            val prevS = c.s
            c.s = trackLut.normalizeS(c.s + ds)
            c.totalDistance += ds

            // Update lateral acceleration & G-load
            c.ay = c.v * c.v * absK
            c.lateralG = (c.ay / 9.81).coerceIn(0.0, 6.2)

            // Update tyre temp & wear
            val exitHeatBias = (gExit - 0.5).coerceAtLeast(0.0)
            val pushWearEff = if (c.team.isPlayerTeam && c.pushMode.tyreWearFactor < 1.0) {
                1.0 - (1.0 - c.pushMode.tyreWearFactor) * (0.85 + 0.25 * (config.principalImpactMultiplier - 1.0))
            } else {
                c.pushMode.tyreWearFactor
            }

            c.tyreTempC = TyreModel.updateTemperature(
                compound = c.compound,
                currentTempC = c.tyreTempC,
                trackTempC = weather.trackTempC,
                speedMs = c.v,
                lateralG = c.lateralG,
                throttle = c.throttle,
                dirtyAirFactor = c.dirtyAirFactor,
                pushHeatFactor = c.pushMode.tyreHeatFactor,
                localWetness = localWet,
                exitHeatBias = exitHeatBias,
                dt = dt
            )
            val wearDelta = TyreModel.computeWearDelta(
                compound = c.compound,
                distanceMeters = ds,
                asphaltRoughness = roughness,
                lateralG = c.lateralG,
                pushWearFactor = pushWearEff,
                chassisTyrePreservation = specs.tyrePreservation,
                driverSmoothness = dna.smoothness,
                tempC = c.tyreTempC,
                localWetness = localWet,
                exitHeatBias = exitHeatBias
            ) * (1.0 - gLift * 0.20)
            c.tyreWear = (c.tyreWear + wearDelta).coerceIn(0.0, 1.0)

            // Fuel burn
            val fuelBurnPerM = 0.00037 * c.pushMode.fuelBurnFactor * (1.0 - gLift * 0.16)
            c.fuelKg = (c.fuelKg - ds * fuelBurnPerM).coerceAtLeast(0.2)

            // Subtle over-limit mistake chance (brake lockup / apex hop / exit snap)
            if (!config.disableIncidents && flagStatus == FlagStatus.GREEN && c.mistakeTimer <= 0.0) {
                val excessRisk = max(0.0, gBrake - brakeOpt) * 0.8 +
                    max(0.0, gExit - exitOpt) * 0.7 +
                    max(0.0, gApex - apexOpt) * 0.6
                if (excessRisk > 0.08 && absK > 0.011) {
                    val consistencyProtect = 0.55 + (1.0 - dna.consistency / 100.0) * 0.9
                    val mistakeProb = excessRisk * 0.018 * consistencyProtect * dt
                    if (rng.nextDouble() < mistakeProb) {
                        c.mistakes++
                        c.mistakeTimer = rng.nextDouble(0.9, 1.8)
                        c.mistakeSeverity = rng.nextDouble(0.14, 0.28)
                    }
                }
            }

            // Track wet average for lap history
            c.lapAvgWetnessAccum += localWet
            c.lapAvgWetnessSamples++

            // Pit lane entry trigger
            if (c.pitRequested && trackLut.isInPitWindow(c.s)) {
                enterPitLane(c)
            }

            // Lap line crossing detection (only once car has started past 0)
            if (c.totalDistance > trackLen * 0.25 && prevS > trackLen * 0.80 && c.s < trackLen * 0.20) {
                onLapCompleted(c)
            }

            // Cache world coordinates & heading for rendering
            trackLut.sampleInto(c.s, sampleBuf)
            trackLut.worldPositionInto(c.s, c.d, worldBuf)
            c.worldX = worldBuf.x
            c.worldY = worldBuf.y
            c.heading = sampleBuf.theta

            c.pushTelemetrySample(dt, trackLen)
        }

        // Optional Stage 2 racecraft / rivalry solver
        config.hooks?.onPostStep(this, dt)

        // Update race standings order via zero-allocation insertion sort
        sortStandings()
        updateGaps()

        // Mid-race reliability DNF check (once per car at lap 3..totalLaps-1)
        if (!config.disableReliabilityDnf && leaderLap >= 3) {
            checkReliabilityFailures()
        }

        // Check if race is completely finished
        checkRaceFinished()
    }

    private fun isApproachingPit(s: Double, trackLen: Double): Boolean {
        val entryS = trackLut.definition.pitEntryFrac * trackLen
        var delta = entryS - s
        if (delta < -trackLen * 0.5) delta += trackLen
        return delta in 0.0..180.0
    }

    private fun enterPitLane(c: CarSimState) {
        c.inPitLane = true
        c.pitRequested = false
        val basePitTime = trackLut.definition.pitLossSeconds
        val wingRepair = if (c.frontWingDamage > 0.15) 6.5 else 0.0
        val crewJitter = rng.nextDouble(-0.7, 1.3)
        c.pitTotalDuration = (basePitTime + wingRepair + crewJitter).coerceAtLeast(15.0)
        c.pitTimerRemaining = c.pitTotalDuration
        c.drsActive = false
        c.targetD = trackLut.definition.pitSide * (trackLut.halfWidthMeters + 4.5)
        c.d = c.targetD
        val newComp = c.requestedCompound ?: chooseBestPitCompound(c)
        c.requestedCompound = newComp
        logEvent(
            c.lap,
            "${c.driver.code} pits for ${newComp.shortCode}${if (wingRepair > 0) " + Wing" else ""}",
            "STRATEGY"
        )
    }

    private fun updatePitLaneCar(c: CarSimState, dt: Double) {
        c.pitTimerRemaining -= dt
        c.v = 22.0 // Pit speed limit ~80 km/h
        c.throttle = 0.25
        c.brake = 0.0
        c.ay = 0.0
        c.lateralG = 0.0

        // Progress visually along the pit lane
        val entryFrac = trackLut.definition.pitEntryFrac
        val exitFrac = trackLut.definition.pitExitFrac
        val spanFrac = if (exitFrac >= entryFrac) (exitFrac - entryFrac) else (1.0 - entryFrac + exitFrac)
        val progress = (1.0 - (c.pitTimerRemaining / c.pitTotalDuration)).coerceIn(0.0, 1.0)
        val pitFrac = (entryFrac + spanFrac * progress) % 1.0
        val prevS = c.s
        c.s = pitFrac * trackLut.lengthMeters
        c.totalDistance += (spanFrac * trackLut.lengthMeters) * (dt / c.pitTotalDuration)

        if (c.totalDistance > trackLut.lengthMeters * 0.25 &&
            prevS > trackLut.lengthMeters * 0.80 &&
            c.s < trackLut.lengthMeters * 0.20
        ) {
            onLapCompleted(c)
        }

        trackLut.sampleInto(c.s, sampleBuf)
        trackLut.worldPositionInto(c.s, c.d, worldBuf)
        c.worldX = worldBuf.x
        c.worldY = worldBuf.y
        c.heading = sampleBuf.theta

        if (c.pitTimerRemaining <= 0.0) {
            val newComp = c.requestedCompound ?: chooseBestPitCompound(c)
            c.compound = newComp
            c.requestedCompound = null
            c.tyreWear = 0.0
            c.tyreAgeLaps = 0
            c.tyreTempC = (newComp.optimalTempC - 10.0).coerceAtLeast(weather.trackTempC + 10.0)
            c.frontWingDamage = 0.0
            c.pitStops++
            c.inPitLane = false
            c.recordCompoundUsed(newComp)
            val remaining = (config.totalLaps - c.lap).coerceAtLeast(1)
            c.plannedPitLap = c.lap + max(4, remaining + 2) // Usually done unless wet/cliff forces another
            c.d = trackLut.definition.pitSide * (trackLut.halfWidthMeters - 2.0)
            c.targetD = 0.0
        }
    }

    private fun onLapCompleted(c: CarSimState) {
        c.lapsCompleted++
        c.tyreAgeLaps++
        val lapTime = elapsedTime - c.currentLapStartTime
        c.currentLapStartTime = elapsedTime
        c.lastLapSeconds = lapTime
        c.sumCompletedLapSeconds += lapTime

        val avgWet = if (c.lapAvgWetnessSamples > 0) c.lapAvgWetnessAccum / c.lapAvgWetnessSamples else weather.trackWetness
        c.lapAvgWetnessAccum = 0.0
        c.lapAvgWetnessSamples = 0

        if (lapTime < c.bestLapSeconds && c.lapsCompleted >= 1) {
            c.bestLapSeconds = lapTime
        }
        if (lapTime < fastestLapSeconds && c.lapsCompleted >= 2) {
            fastestLapSeconds = lapTime
            fastestLapDriverId = c.driver.id
        }

        c.lapHistory.add(
            RaceLapRecord(
                lap = c.lapsCompleted,
                lapTimeSeconds = lapTime,
                tyreCompound = c.compound,
                tyreWearEnd = c.tyreWear,
                tyreTempEndC = c.tyreTempC,
                avgTrackWetness = avgWet
            )
        )

        if (c.lapsCompleted >= config.totalLaps) {
            c.status = CarStatus.FINISHED
            c.finishTimeSeconds = elapsedTime
            if (leaderLap < config.totalLaps) leaderLap = config.totalLaps
        } else {
            c.lap = c.lapsCompleted + 1
            if (c.lap > leaderLap) leaderLap = c.lap
        }
    }

    private fun updateAeroAndFlags() {
        val len = trackLut.lengthMeters
        for (i in 0 until carCount) {
            val c = cars[i]
            c.dirtyAirFactor = 0.0
            c.slipstreamFactor = 0.0
            c.drsEligible = false
            c.drsActive = false
            c.blueFlagActive = false
        }

        val leaderDist = cars[orderIndices[0]].totalDistance

        for (i in 0 until carCount) {
            val car = cars[i]
            if (car.status != CarStatus.RACING || car.inPitLane) continue

            // Check cars ahead for slipstream, dirty air, and DRS
            for (j in 0 until carCount) {
                if (i == j) continue
                val other = cars[j]
                if (other.status != CarStatus.RACING || other.inPitLane) continue

                var distAhead = other.s - car.s
                if (distAhead < -len * 0.5) distAhead += len
                if (distAhead > len * 0.5) distAhead -= len

                if (distAhead in 4.0..48.0) {
                    val latDiff = abs(other.d - car.d)
                    if (latDiff < 3.4) {
                        val slip = ((48.0 - distAhead) / 42.0).coerceIn(0.0, 1.0)
                        if (slip > car.slipstreamFactor) car.slipstreamFactor = slip
                        if (distAhead <= 32.0) {
                            val dirty = ((32.0 - distAhead) / 28.0).coerceIn(0.0, 1.0)
                            if (dirty > car.dirtyAirFactor) car.dirtyAirFactor = dirty
                        }
                    }
                    // DRS eligible after lap 2 when within ~1.0s (~55m or less)
                    if (car.lap >= 3 && flagStatus == FlagStatus.GREEN && distAhead <= 55.0) {
                        car.drsEligible = true
                    }
                }
            }

            if (car.drsEligible && trackLut.drsZoneAt(car.s) >= 0) {
                car.drsActive = true
            }

            // Blue flag if lapped more than 80% of a lap behind leader
            if (leaderDist - car.totalDistance > len * 0.85) {
                car.blueFlagActive = true
            }
        }
    }

    private fun evaluateDefaultAiPitStrategy(c: CarSimState) {
        val remaining = config.totalLaps - c.lap
        if (remaining <= 1) return

        // 1. Front wing damage must pit immediately
        if (c.frontWingDamage > 0.30) {
            requestPitStop(c.driver.id, chooseBestPitCompound(c))
            return
        }

        // 2. Urgent wet/dry compound mismatch
        val wetNow = weather.trackWetness
        val forecastSoon = weather.forecastCondition(c.lap, 1)
        if (!c.compound.isWetTyre && wetNow >= 0.28) {
            requestPitStop(c.driver.id, if (wetNow >= 0.60) TyreCompound.WET else TyreCompound.INTER)
            return
        }
        if (c.compound == TyreCompound.INTER && wetNow >= 0.68 && forecastSoon == WeatherCondition.HEAVY_RAIN) {
            requestPitStop(c.driver.id, TyreCompound.WET)
            return
        }
        if (c.compound.isWetTyre && wetNow <= 0.14 && forecastSoon == WeatherCondition.DRY) {
            requestPitStop(c.driver.id, pickNextDryCompound(c.compound, remaining))
            return
        }

        // 3. Tyre cliff emergency
        if (c.tyreWear >= c.compound.cliffThreshold + 0.08) {
            requestPitStop(c.driver.id, chooseBestPitCompound(c))
            return
        }

        // 4. Planned stop (slightly earlier under SC/VSC for cheap pit loss!)
        val scCheapWindow = (flagStatus == FlagStatus.SC || flagStatus == FlagStatus.VSC) && c.lap >= 3 && c.tyreWear >= 0.28
        val needSecondDryCompound = !weather.isDeclaredWetRace() && !c.usedWetCompound && c.distinctDryCompoundsUsed() < 2
        if ((c.lap >= c.plannedPitLap && (needSecondDryCompound || c.tyreWear >= 0.42)) || (scCheapWindow && needSecondDryCompound)) {
            requestPitStop(c.driver.id, chooseBestPitCompound(c))
            return
        }

        // 5. Last-chance dry compound compliance stop
        if (needSecondDryCompound && remaining == 2) {
            requestPitStop(c.driver.id, pickNextDryCompound(c.compound, remaining))
        }
    }

    fun chooseBestPitCompound(c: CarSimState): TyreCompound {
        val wet = weather.trackWetness
        val remaining = (config.totalLaps - c.lap).coerceAtLeast(1)
        return when {
            wet >= 0.62 -> TyreCompound.WET
            wet >= 0.24 -> TyreCompound.INTER
            else -> pickNextDryCompound(c.compound, remaining)
        }
    }

    private fun sortStandings() {
        // Insertion sort on 20 elements is O(N) nearly-sorted and zero allocation
        for (i in 1 until carCount) {
            val key = orderIndices[i]
            val keyScore = standingScore(cars[key])
            var j = i - 1
            while (j >= 0 && standingScore(cars[orderIndices[j]]) < keyScore) {
                orderIndices[j + 1] = orderIndices[j]
                j--
            }
            orderIndices[j + 1] = key
        }
        for (pos in 0 until carCount) {
            cars[orderIndices[pos]].position = pos + 1
        }
    }

    private fun standingScore(c: CarSimState): Double {
        return when (c.status) {
            CarStatus.FINISHED -> 1_000_000.0 - c.finishTimeSeconds
            CarStatus.RACING -> c.totalDistance
            CarStatus.DNF -> -1_000_000.0 + c.totalDistance
        }
    }

    private fun updateGaps() {
        val leader = cars[orderIndices[0]]
        leader.gapToLeaderSeconds = 0.0
        leader.intervalSeconds = 0.0
        for (pos in 1 until carCount) {
            val c = cars[orderIndices[pos]]
            val ahead = cars[orderIndices[pos - 1]]
            val gap = when {
                c.status == CarStatus.FINISHED && leader.status == CarStatus.FINISHED ->
                    (c.finishTimeSeconds - leader.finishTimeSeconds).coerceAtLeast(0.0)
                else -> ((leader.totalDistance - c.totalDistance) / max(32.0, c.v)).coerceAtLeast(0.0)
            }
            val interval = when {
                c.status == CarStatus.FINISHED && ahead.status == CarStatus.FINISHED ->
                    (c.finishTimeSeconds - ahead.finishTimeSeconds).coerceAtLeast(0.0)
                else -> ((ahead.totalDistance - c.totalDistance) / max(32.0, c.v)).coerceAtLeast(0.0)
            }
            c.gapToLeaderSeconds = gap
            c.intervalSeconds = interval
        }
    }

    private fun checkReliabilityFailures() {
        val raceFrac = leaderLap.toDouble() / config.totalLaps.toDouble()
        if (raceFrac < 0.35) return
        for (i in 0 until carCount) {
            val c = cars[i]
            if (c.status != CarStatus.RACING || c.reliabilityRollDone) continue
            c.reliabilityRollDone = true
            val rel = c.effectiveSpecs.reliability.coerceIn(35.0, 110.0)
            val failProb = ((100.0 - rel) / 100.0).coerceAtLeast(0.02) * 0.028
            if (rng.nextDouble() < failProb) {
                triggerDnf(c, "Power Unit Failure", deploySc = true)
            }
        }
    }

    fun triggerDnf(c: CarSimState, reason: String, deploySc: Boolean) {
        if (c.status != CarStatus.RACING) return
        c.status = CarStatus.DNF
        c.dnfReason = reason
        c.v = 0.0
        c.drsActive = false
        c.incidents++
        logEvent(c.lap, "DNF: ${c.driver.code} ($reason)", "INCIDENT")
        if (deploySc && leaderLap < config.totalLaps - 1 && flagStatus == FlagStatus.GREEN) {
            if (rng.nextBoolean(0.45)) {
                deploySafetyCar(durationSeconds = rng.nextDouble(28.0, 44.0))
            } else {
                deployVsc(durationSeconds = rng.nextDouble(18.0, 28.0))
            }
        }
    }

    fun deploySafetyCar(durationSeconds: Double = 36.0) {
        if (flagStatus == FlagStatus.SC) return
        flagStatus = FlagStatus.SC
        flagTimerRemaining = durationSeconds
        safetyCarDeployments++
        logEvent(leaderLap, "SAFETY CAR deployed!", "WARN")
    }

    fun deployVsc(durationSeconds: Double = 22.0) {
        if (flagStatus == FlagStatus.SC) return
        flagStatus = FlagStatus.VSC
        flagTimerRemaining = durationSeconds
        vscDeployments++
        logEvent(leaderLap, "VIRTUAL SAFETY CAR deployed", "WARN")
    }

    fun addPenalty(c: CarSimState, seconds: Int, reason: String) {
        c.penaltiesSeconds += seconds
        c.penaltyReasons.add("+${seconds}s $reason")
        logEvent(c.lap, "PENALTY: ${c.driver.code} +${seconds}s ($reason)", "WARN")
    }

    fun logEvent(lap: Int, message: String, severity: String = "INFO") {
        if (events.size < 160) {
            events.add(RaceEventLog(lap = lap, timeSeconds = elapsedTime, message = message, severity = severity))
        }
    }

    // ---- Player / Principal Command API ----
    fun setPushMode(driverId: String, mode: PushMode) {
        findCar(driverId)?.pushMode = mode
    }

    fun requestPitStop(driverId: String, compound: TyreCompound) {
        val c = findCar(driverId) ?: return
        if (c.status != CarStatus.RACING || c.inPitLane) return
        c.pitRequested = true
        c.requestedCompound = compound
    }

    fun cancelPitStop(driverId: String) {
        val c = findCar(driverId) ?: return
        c.pitRequested = false
        c.requestedCompound = null
    }

    fun setTeamOrder(driverId: String, order: TeamOrderType) {
        val c = findCar(driverId) ?: return
        c.teamOrder = order
        c.orderDisobeyed = false
    }

    fun setAutoStrategy(driverId: String, enabled: Boolean) {
        findCar(driverId)?.autoStrategyEnabled = enabled
    }

    fun findCar(driverId: String): CarSimState? {
        for (i in 0 until carCount) {
            if (cars[i].driver.id == driverId) return cars[i]
        }
        return null
    }

    private fun checkRaceFinished() {
        var anyRacing = false
        var finishedCount = 0
        for (i in 0 until carCount) {
            when (cars[i].status) {
                CarStatus.RACING -> anyRacing = true
                CarStatus.FINISHED -> finishedCount++
                CarStatus.DNF -> Unit
            }
        }
        if (!anyRacing) {
            raceFinished = true
            return
        }
        // Finish lapped cars safely if leader finished and 75 seconds elapsed past checkered flag
        if (finishedCount > 0) {
            val leaderFinish = cars[orderIndices[0]].finishTimeSeconds
            if (elapsedTime - leaderFinish > 85.0) {
                for (i in 0 until carCount) {
                    if (cars[i].status == CarStatus.RACING) {
                        cars[i].status = CarStatus.FINISHED
                        cars[i].finishTimeSeconds = elapsedTime
                    }
                }
                raceFinished = true
            }
        }
    }

    /** Runs the entire race headlessly to completion and returns full results with F1 points & penalties. */
    fun runToCompletion(maxTicks: Long = 260_000L): RaceResult {
        while (!raceFinished && tickCount < maxTicks) {
            step(FIXED_DT)
        }
        return buildResult()
    }

    fun buildResult(): RaceResult {
        val declaredWet = weather.isDeclaredWetRace()

        // Evaluate mandatory 2-dry-compound rule and compute final penalized times
        val adjustedTimes = DoubleArray(carCount)
        val violatedRule = BooleanArray(carCount)
        val wetExempt = BooleanArray(carCount)

        for (i in 0 until carCount) {
            val c = cars[i]
            val exempt = declaredWet || c.usedWetCompound
            wetExempt[i] = exempt
            if (!exempt && c.status == CarStatus.FINISHED && c.distinctDryCompoundsUsed() < 2) {
                violatedRule[i] = true
                addPenalty(c, 20, "2-Compound Rule")
            }
            adjustedTimes[i] = c.finishTimeSeconds + c.penaltiesSeconds.toDouble()
        }

        // Final classification: FINISHED sorted by (lapsCompleted desc, adjustedTime asc), then DNF by distance
        val classified = (0 until carCount).sortedWith(
            compareByDescending<Int> { if (cars[it].status == CarStatus.FINISHED) 1 else 0 }
                .thenByDescending { cars[it].lapsCompleted }
                .thenBy { adjustedTimes[it] }
                .thenByDescending { cars[it].totalDistance }
        )

        val leaderAdjustedTime = adjustedTimes[classified.first()]
        val flDriverId = fastestLapDriverId

        val driverResults = classified.mapIndexed { posIdx, carIdx ->
            val c = cars[carIdx]
            val pos = posIdx + 1
            val basePts = if (c.status == CarStatus.FINISHED && pos in 1..F1_POINTS.size) {
                F1_POINTS[pos - 1]
            } else 0
            val flBonus = (c.driver.id == flDriverId && c.status == CarStatus.FINISHED && pos <= 10)
            val totalPts = basePts + if (flBonus) 1 else 0
            val avgLap = if (c.lapsCompleted > 0) c.sumCompletedLapSeconds / c.lapsCompleted else 0.0
            val bestLap = if (c.bestLapSeconds.isFinite()) c.bestLapSeconds else avgLap

            DriverRaceResult(
                driverId = c.driver.id,
                driverCode = c.driver.code,
                teamId = c.team.id,
                startPosition = c.startPosition,
                finishPosition = pos,
                status = c.status,
                dnfReason = c.dnfReason,
                lapsCompleted = c.lapsCompleted,
                totalTimeSeconds = adjustedTimes[carIdx],
                gapToLeaderSeconds = (adjustedTimes[carIdx] - leaderAdjustedTime).coerceAtLeast(0.0),
                bestLapSeconds = bestLap,
                avgLapSeconds = avgLap,
                pitStops = c.pitStops,
                penaltiesSeconds = c.penaltiesSeconds,
                penaltyReasons = c.penaltyReasons.toList(),
                usedCompounds = c.usedCompoundsOrder.toList(),
                wetRuleExempt = wetExempt[carIdx],
                twoCompoundRuleViolated = violatedRule[carIdx],
                remainingTyreWear = c.tyreWear,
                remainingFuelKg = c.fuelKg,
                pointsAwarded = totalPts,
                fastestLapBonus = flBonus,
                overtakesMade = c.overtakesMade,
                incidents = c.incidents,
                mistakes = c.mistakes,
                wingDamageEvents = c.wingDamageEvents,
                lapHistory = c.lapHistory.toList()
            )
        }

        return RaceResult(
            trackId = trackLut.definition.id,
            trackName = trackLut.definition.name,
            seed = config.seed,
            totalLaps = config.totalLaps,
            declaredWetRace = declaredWet,
            maxTrackWetness = weather.maxTrackWetnessSeen,
            safetyCarDeployments = safetyCarDeployments,
            vscDeployments = vscDeployments,
            fastestLapDriverId = flDriverId,
            fastestLapSeconds = if (fastestLapSeconds.isFinite()) fastestLapSeconds else 0.0,
            results = driverResults,
            events = events.toList()
        )
    }

    companion object {
        const val FIXED_DT = 1.0 / 60.0
        private const val WEATHER_SALT = 0x51A7F3C9L
        val F1_POINTS = intArrayOf(25, 18, 15, 12, 10, 8, 6, 4, 2, 1)

        /** Ideal continuous gene values induced by each driver's unique DNA (used by physics curves). */
        fun computeIdealBrakingOffset(consistency: Double, pace: Double): Double =
            (0.24 + (consistency / 100.0) * 0.36 + (pace / 100.0) * 0.30).coerceIn(0.12, 0.90)

        fun computeIdealApexBias(consistency: Double, smoothness: Double): Double =
            (0.22 + (consistency / 100.0) * 0.34 + (smoothness / 100.0) * 0.34).coerceIn(0.14, 0.90)

        fun computeIdealExitThrottle(smoothness: Double, pace: Double): Double =
            (0.20 + (smoothness / 100.0) * 0.42 + (pace / 100.0) * 0.28).coerceIn(0.12, 0.90)

        fun computeIdealLiftAndCoast(smoothness: Double, asphaltRoughness: Double): Double =
            (0.18 + ((100.0 - smoothness) / 100.0) * 0.32 + ((asphaltRoughness - 0.72) / 0.70) * 0.28).coerceIn(0.08, 0.88)

        fun computeIdealWetCaution(wetSkill: Double): Double =
            (0.88 - (wetSkill / 100.0) * 0.68).coerceIn(0.12, 0.90)

        private fun orderDriversForGrid(drivers: List<Driver>, cfg: RaceConfig): List<Driver> {
            val baseOrder = if (!cfg.gridOrderDriverIds.isNullOrEmpty()) {
                val map = drivers.associateBy { it.id }
                val ordered = cfg.gridOrderDriverIds.mapNotNull { map[it] }.toMutableList()
                val seen = ordered.map { it.id }.toHashSet()
                drivers.forEach { if (it.id !in seen) ordered.add(it) }
                ordered
            } else {
                drivers
            }

            if (cfg.pendingGridPenaltiesByDriver.isEmpty()) return baseOrder

            val mutable = baseOrder.toMutableList()
            val sortedPenalties = cfg.pendingGridPenaltiesByDriver.entries
                .filter { it.value > 0 }
                .sortedBy { entry -> mutable.indexOfFirst { it.id == entry.key } }
            for ((drvId, drop) in sortedPenalties) {
                val idx = mutable.indexOfFirst { it.id == drvId }
                if (idx >= 0) {
                    val item = mutable.removeAt(idx)
                    val targetIdx = (idx + drop).coerceAtMost(mutable.size)
                    mutable.add(targetIdx, item)
                }
            }
            return mutable
        }

        /**
         * Q1 / Q2 / Q3 knockout qualifying simulation using the exact same car/track/tyre/weather physics model.
         */
        fun runQualifying(
            trackLut: TrackSplineLut,
            drivers: List<Driver>,
            teamsById: Map<String, Team>,
            seed: Long,
            forceDry: Boolean = false
        ): QualifyingResult {
            val rng = DeterministicRng(seed xor 0x3F8A2B11L)
            val weather = WeatherEngine.fromTrack(trackLut.definition, totalLaps = 3, rng = rng.fork(99L), forceDry = forceDry)
            val cond = weather.currentCondition
            val qualCompound = when (cond) {
                WeatherCondition.DRY -> TyreCompound.SOFT
                WeatherCondition.LIGHT_RAIN -> TyreCompound.INTER
                WeatherCondition.HEAVY_RAIN -> TyreCompound.WET
            }

            fun simFlyingLap(drv: Driver, sessionSalt: Long): Double {
                val team = teamsById[drv.teamId] ?: return 120.0
                val lapRng = rng.fork(drv.id.hashCode().toLong() xor sessionSalt)
                val singleLapEngine = RaceEngine(
                    trackLut = trackLut,
                    drivers = listOf(drv),
                    teamsById = mapOf(team.id to team),
                    config = RaceConfig(
                        totalLaps = 2,
                        seed = lapRng.nextLong(),
                        forceDry = cond == WeatherCondition.DRY,
                        forcedWeatherSchedule = listOf(WeatherSegment(1, 2, cond)),
                        disableIncidents = true,
                        disableAutoPit = true,
                        disableReliabilityDnf = true,
                        startingCompounds = mapOf(drv.id to qualCompound)
                    )
                )
                val res = singleLapEngine.runToCompletion(maxTicks = 40_000L)
                val rawLap = res.results.first().bestLapSeconds
                // Small quali execution variance inversely proportional to consistency
                val sigma = 0.0045 * (1.15 - drv.dna.consistency / 120.0)
                return (rawLap * (1.0 + lapRng.nextGaussian() * sigma)).coerceAtLeast(42.0)
            }

            // Compute each driver's real 60Hz physics flying lap once for accuracy & fast headless speed
            val basePhysicsLap = drivers.associate { drv ->
                drv.id to simFlyingLap(drv, 1001L)
            }
            fun sessionLap(drv: Driver, trackEvoGain: Double, salt: Long): Double {
                val r = rng.fork(drv.id.hashCode().toLong() xor salt)
                val sigma = 0.0042 * (1.15 - drv.dna.consistency / 120.0)
                return ((basePhysicsLap[drv.id] ?: 120.0) * trackEvoGain * (1.0 + r.nextGaussian() * sigma)).coerceAtLeast(42.0)
            }

            // Q1: all 20 drivers, bottom 5 eliminated (16-20)
            val q1Times = drivers.associate { it.id to sessionLap(it, 1.000, 1101L) }
            val q1Order = drivers.sortedBy { q1Times[it.id] ?: 999.0 }
            val q1Elim = q1Order.drop(15)
            val q2Field = q1Order.take(15)

            // Q2: 15 drivers (rubbered-in track ~0.25% faster), bottom 5 eliminated (11-15)
            val q2Times = q2Field.associate { it.id to sessionLap(it, 0.9975, 2202L) }
            val q2Order = q2Field.sortedBy { q2Times[it.id] ?: 999.0 }
            val q2Elim = q2Order.drop(10)
            val q3Field = q2Order.take(10)

            // Q3: top 10 shootout (~0.45% faster peak grip)
            val q3Times = q3Field.associate { it.id to sessionLap(it, 0.9955, 3303L) }
            val q3Order = q3Field.sortedBy { q3Times[it.id] ?: 999.0 }

            val entries = mutableListOf<QualifyingEntry>()
            var grid = 1
            for (d in q3Order) {
                entries += QualifyingEntry(
                    driverId = d.id,
                    driverCode = d.code,
                    teamId = d.teamId ?: "",
                    gridPosition = grid++,
                    bestLapSeconds = q3Times[d.id]!!,
                    q1LapSeconds = q1Times[d.id]!!,
                    q2LapSeconds = q2Times[d.id],
                    q3LapSeconds = q3Times[d.id],
                    knockedOutIn = "Q3",
                    compoundUsed = qualCompound
                )
            }
            for (d in q2Elim) {
                entries += QualifyingEntry(
                    driverId = d.id,
                    driverCode = d.code,
                    teamId = d.teamId ?: "",
                    gridPosition = grid++,
                    bestLapSeconds = q2Times[d.id]!!,
                    q1LapSeconds = q1Times[d.id]!!,
                    q2LapSeconds = q2Times[d.id],
                    knockedOutIn = "Q2",
                    compoundUsed = qualCompound
                )
            }
            for (d in q1Elim) {
                entries += QualifyingEntry(
                    driverId = d.id,
                    driverCode = d.code,
                    teamId = d.teamId ?: "",
                    gridPosition = grid++,
                    bestLapSeconds = q1Times[d.id]!!,
                    q1LapSeconds = q1Times[d.id]!!,
                    knockedOutIn = "Q1",
                    compoundUsed = qualCompound
                )
            }

            return QualifyingResult(
                trackId = trackLut.definition.id,
                weather = cond,
                entries = entries
            )
        }
    }
}
