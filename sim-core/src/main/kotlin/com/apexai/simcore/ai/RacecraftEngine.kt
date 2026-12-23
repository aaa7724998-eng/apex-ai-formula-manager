package com.apexai.simcore.ai

import com.apexai.simcore.model.CarStatus
import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.TeamOrderType
import com.apexai.simcore.physics.CarSimState
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.physics.RaceStepHooks
import com.apexai.simcore.strategy.SmartAutoAdvisor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-agent wheel-to-wheel racecraft solver running inside RaceEngine's 60Hz loop.
 * Handles side-by-side spacing, divebomb overtakes, defensive blocking, contact/wing damage,
 * Double-DNF teammate clashes, steward penalties, and team order obedience checks.
 */
class RacecraftEngine(
    private val enableIncidents: Boolean = true,
    private val enableAdvisorForAutoCars: Boolean = true
) : RaceStepHooks {

    // Cached teammate rivalry deltas accumulated during the race (teamId -> delta)
    val rivalryDeltas: MutableMap<String, Double> = LinkedHashMap()

    override fun isCustomRacecraftActive(): Boolean = true

    override fun onStrategyTick(engine: RaceEngine, car: CarSimState) {
        if (!enableAdvisorForAutoCars || !car.autoStrategyEnabled) return
        if (car.status != CarStatus.RACING || car.inPitLane || car.pitRequested) return
        val rec = SmartAutoAdvisor.evaluate(engine, car)
        if (rec != null && rec.urgency >= SmartAutoAdvisor.URGENCY_HIGH && rec.suggestedPitCompound != null) {
            engine.requestPitStop(car.driver.id, rec.suggestedPitCompound)
        }
    }

    override fun onPostStep(engine: RaceEngine, dt: Double) {
        val cars = engine.cars
        val n = cars.size
        val len = engine.trackLut.lengthMeters
        val halfW = engine.trackLut.halfWidthMeters - 1.35

        // 1. Default racing line pull + teammate orders execution
        for (i in 0 until n) {
            val c = cars[i]
            if (c.status != CarStatus.RACING || c.inPitLane) continue

            val kappa = engine.trackLut.curvatureAt(c.s)
            val absK = abs(kappa)
            val insideDir = if (kappa >= 0.0) 1.0 else -1.0
            val cornerStrength = (absK / 0.018).coerceIn(0.0, 1.0)
            val gApex = c.genomeArr[1].toDouble()
            val apexPull = (0.35 + gApex * 0.65) * halfW * 0.80 * cornerStrength
            c.targetD = insideDir * apexPull

            // Execute active teammate orders (with obedience check!)
            if (c.teamOrder != TeamOrderType.NONE && !c.orderDisobeyed) {
                executeTeamOrder(engine, c, dt)
            }
        }

        // 2. Pairwise proximity interactions run at 30Hz (every 2nd tick) for low heat & fast headless sims
        if ((engine.tickCount and 1L) != 0L) return
        val dtPair = dt * 2.0
        for (i in 0 until n) {
            val attacker = cars[i]
            if (attacker.status != CarStatus.RACING || attacker.inPitLane) continue

            for (j in 0 until n) {
                if (i == j) continue
                val defender = cars[j]
                if (defender.status != CarStatus.RACING || defender.inPitLane) continue

                var ds = defender.s - attacker.s
                if (ds < -len * 0.5) ds += len
                if (ds > len * 0.5) ds -= len

                // Consider close battles within 18m longitudinally
                if (ds !in -3.5..18.0) continue

                val isTeammate = attacker.team.id == defender.team.id
                val sameLine = abs(defender.d - attacker.d) < 2.8
                val speedDiff = attacker.v - defender.v

                // Teammate rivalry tension builds when closely matched teammates battle
                if (isTeammate && abs(ds) < 12.0 && attacker.driver.personality.ego > 55.0) {
                    val prev = rivalryDeltas[attacker.team.id] ?: 0.0
                    rivalryDeltas[attacker.team.id] = (prev + 0.004 * dtPair).coerceAtMost(0.35)
                    // Close rivalry gives tiny adrenalin push at higher crash risk
                    if (engine.flagStatus == FlagStatus.GREEN) {
                        attacker.v = min(102.0, attacker.v + 0.14 * dtPair)
                    }
                }

                // Side-by-side collision avoidance padding
                if (abs(ds) < 5.2 && abs(defender.d - attacker.d) < 2.2) {
                    val pushDir = if (attacker.d <= defender.d) -1.0 else 1.0
                    attacker.targetD = (attacker.d + pushDir * 2.5).coerceIn(-halfW, halfW)
                    defender.targetD = (defender.d - pushDir * 1.4).coerceIn(-halfW, halfW)
                }

                if (engine.flagStatus != FlagStatus.GREEN) continue

                // Blue flag yielding for lapped backmarkers
                if (defender.blueFlagActive && ds in 2.0..15.0) {
                    val yieldSide = if (attacker.d >= 0.0) -halfW * 0.80 else halfW * 0.80
                    defender.targetD = yieldSide
                    defender.v = max(25.0, defender.v - 4.0 * dtPair)
                    continue
                }

                // Attacker lunge / divebomb decision driven by overtakeRiskThreshold gene + overtaking DNA
                val gOvertake = attacker.genomeArr[4].toDouble()
                val gDefend = defender.genomeArr[5].toDouble()
                val overtakeThreshold = 1.6 - gOvertake * 1.45 - (attacker.driver.dna.overtaking / 100.0) * 0.55

                if (ds in 2.5..14.5 && speedDiff > overtakeThreshold) {
                    // Pick inside or open side
                    val passSide = if (defender.d > 0.0) -1.0 else 1.0
                    val desiredD = (defender.d + passSide * 3.1).coerceIn(-halfW, halfW)
                    attacker.targetD = desiredD

                    // Defender weaving/blocking driven by defendWeaveBias gene
                    val defendAgg = gDefend * (defender.driver.dna.defending / 100.0)
                    if (sameLine && defendAgg > 0.36 && ds in 3.0..12.5) {
                        val blockDir = if (attacker.d >= defender.d) 1.0 else -1.0
                        defender.targetD = (defender.d + blockDir * (0.9 + gDefend * 1.5)).coerceIn(-halfW, halfW)
                    }

                    // Successful pass detection
                    if (abs(ds) < 4.5 && !sameLine && attacker.lastPassedCarCooldown <= 0.0 && speedDiff > 0.8) {
                        attacker.overtakesMade++
                        attacker.lastPassedCarCooldown = 2.5
                    }

                    // Contact / collision probability when diving closely or aggressively blocking
                    if (enableIncidents &&
                        attacker.contactCooldown <= 0.0 &&
                        defender.contactCooldown <= 0.0 &&
                        ds in 0.0..6.2 &&
                        abs(attacker.d - defender.d) < 2.6
                    ) {
                        val atkRisk = (attacker.driver.personality.aggression * 0.5 + attacker.driver.personality.risk * 0.5) / 100.0
                        val defRisk = (defender.driver.personality.aggression * 0.5 + defender.driver.personality.ego * 0.5) / 100.0
                        val composureProtect = 1.0 - (attacker.driver.personality.composure + defender.driver.personality.composure) / 260.0
                        val rivalryMult = if (isTeammate) 1.0 + attacker.team.rivalryLevel * 1.6 else 1.0
                        val wetMult = 1.0 + engine.weather.trackWetness * 0.65

                        val contactProb = (0.0022 + (gOvertake * atkRisk + gDefend * defRisk) * 0.009) *
                            composureProtect.coerceIn(0.30, 1.15) *
                            rivalryMult *
                            wetMult *
                            dtPair

                        if (engine.rng.nextDouble() < contactProb) {
                            resolveContact(engine, attacker, defender, isTeammate)
                        }
                    }
                }
            }
        }
    }

    private fun executeTeamOrder(engine: RaceEngine, car: CarSimState, dt: Double) {
        val mate = findTeammate(engine, car) ?: return
        if (mate.status != CarStatus.RACING || mate.inPitLane) return

        val obedience = car.driver.personality.obedience
        val ego = car.driver.personality.ego
        val rivalry = car.team.rivalryLevel
        val principalBonus = if (car.team.isPlayerTeam) (engine.config.principalImpactMultiplier - 1.0) * 18.0 else 0.0

        val obeyChance = checkObeyProbability(
            obedience = obedience,
            ego = ego,
            rivalry = rivalry,
            positionDelta = mate.position - car.position,
            principalBonus = principalBonus
        )

        val len = engine.trackLut.lengthMeters
        when (car.teamOrder) {
            TeamOrderType.SWAP_POSITIONS -> {
                if (mate.position == car.position + 1) {
                    var gapM = car.s - mate.s
                    if (gapM < -len * 0.5) gapM += len
                    if (gapM in 0.0..45.0) {
                        if (obeyChance < 0.45 && engine.rng.nextDouble() > obeyChance) {
                            car.orderDisobeyed = true
                            engine.logEvent(car.lap, "${car.driver.code} REFUSES team order to let ${mate.driver.code} through!", "WARN")
                            val prev = rivalryDeltas[car.team.id] ?: 0.0
                            rivalryDeltas[car.team.id] = (prev + 0.12).coerceAtMost(0.6)
                        } else {
                            car.targetD = if (mate.d >= 0.0) -3.5 else 3.5
                            car.v = max(25.0, car.v - 7.5 * dt)
                        }
                    }
                } else if (mate.position < car.position) {
                    car.teamOrder = TeamOrderType.NONE
                }
            }
            TeamOrderType.HOLD_UP_RIVALS -> {
                // Slow slightly in corners when leading rivals behind teammate
                if (car.position < mate.position && abs(engine.trackLut.curvatureAt(car.s)) > 0.008) {
                    car.v = max(24.0, car.v - 2.6 * dt)
                }
            }
            TeamOrderType.SLIPSTREAM_TOW -> {
                // Stay on line slightly ahead of teammate on straights for draft boost
                var gapM = car.s - mate.s
                if (gapM < -len * 0.5) gapM += len
                if (gapM in 10.0..42.0 && abs(engine.trackLut.curvatureAt(car.s)) < 0.004) {
                    car.targetD = mate.d
                    mate.slipstreamFactor = max(mate.slipstreamFactor, 0.85)
                }
            }
            TeamOrderType.NONE -> Unit
        }
    }

    private fun resolveContact(
        engine: RaceEngine,
        attacker: CarSimState,
        defender: CarSimState,
        isTeammate: Boolean
    ) {
        attacker.contactCooldown = 8.0
        defender.contactCooldown = 8.0
        attacker.incidents++
        defender.incidents++

        val roll = engine.rng.nextDouble()
        when {
            // Double DNF or severe crash (elevated risk during high teammate rivalry)
            roll < (if (isTeammate && attacker.team.rivalryLevel > 0.55) 0.18 else 0.07) -> {
                if (isTeammate) {
                    engine.logEvent(attacker.lap, "TEAMMATE CLASH! ${attacker.driver.code} & ${defender.driver.code} collide!", "INCIDENT")
                    engine.triggerDnf(attacker, "Teammate Collision", deploySc = true)
                    if (engine.rng.nextBoolean(0.65)) {
                        engine.triggerDnf(defender, "Teammate Collision", deploySc = false)
                    } else {
                        defender.frontWingDamage = (defender.frontWingDamage + 0.55).coerceAtMost(1.0)
                        defender.wingDamageEvents++
                    }
                    val prev = rivalryDeltas[attacker.team.id] ?: 0.0
                    rivalryDeltas[attacker.team.id] = (prev + 0.25).coerceAtMost(0.8)
                } else {
                    engine.triggerDnf(attacker, "Collision Damage", deploySc = true)
                    defender.frontWingDamage = (defender.frontWingDamage + 0.45).coerceAtMost(1.0)
                    defender.wingDamageEvents++
                    engine.addPenalty(attacker, 10, "Causing Collision")
                }
            }
            // Front wing damage requiring pit repair
            roll < 0.52 -> {
                attacker.frontWingDamage = (attacker.frontWingDamage + engine.rng.nextDouble(0.28, 0.55)).coerceAtMost(1.0)
                attacker.wingDamageEvents++
                attacker.v *= 0.78
                defender.v *= 0.88
                engine.logEvent(attacker.lap, "Contact: ${attacker.driver.code} vs ${defender.driver.code} (front wing damage)", "INCIDENT")
                if (engine.rng.nextBoolean(0.55)) {
                    engine.addPenalty(attacker, 5, "Causing Collision")
                }
            }
            // Minor wheel bang + possible +5s penalty
            else -> {
                attacker.v *= 0.88
                defender.v *= 0.90
                if (engine.rng.nextBoolean(0.32)) {
                    engine.addPenalty(attacker, 5, "Forcing Off Track")
                }
            }
        }
    }

    private fun findTeammate(engine: RaceEngine, car: CarSimState): CarSimState? {
        for (other in engine.cars) {
            if (other.index != car.index && other.team.id == car.team.id) return other
        }
        return null
    }

    companion object {
        fun checkObeyProbability(
            obedience: Double,
            ego: Double,
            rivalry: Double,
            positionDelta: Int,
            principalBonus: Double = 0.0
        ): Double {
            val base = (obedience * 0.75 - ego * 0.42 + principalBonus) / 100.0 + 0.48
            val rivalryPenalty = rivalry * 0.36
            val fightingAheadPenalty = if (positionDelta > 0) 0.05 else 0.12
            return (base - rivalryPenalty - fightingAheadPenalty).coerceIn(0.10, 0.98)
        }
    }
}
