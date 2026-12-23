package com.apexai.simcore.career

import com.apexai.simcore.math.DeterministicRng
import com.apexai.simcore.model.CarSpecs
import com.apexai.simcore.model.ComponentWear
import com.apexai.simcore.model.Driver
import com.apexai.simcore.model.Team
import kotlin.math.max
import kotlin.math.pow

/**
 * Team R&D engine modeling:
 * - Power Unit, Aero, Chassis upgrades
 * - Cost Cap ($135M) & ATR reverse-standings efficiency multipliers
 * - Concept ceiling diminishing returns & concept redesign
 * - Wind tunnel correlation error (risk of negative upgrade mitigated by driver feedback)
 * - Component mileage wear & grid penalties past seasonal allocation
 * - Major regulation resets every 3-4 seasons
 */
object RdEngine {
    const val COST_CAP_MILLIONS = 135.0
    const val FREE_PU_ALLOCATION = 3
    const val FREE_GEARBOX_ALLOCATION = 4
    const val FREE_BATTERY_ALLOCATION = 3

    /** Computes ATR efficiency multiplier based on constructor championship finish (1..10). */
    fun computeAtrEfficiency(constructorRank: Int, totalTeams: Int = 10): Double {
        val rank = constructorRank.coerceIn(1, totalTeams)
        val frac = (rank - 1).toDouble() / max(1, totalTeams - 1).toDouble()
        // P1 gets 0.64x efficiency (tightest ATR), P10 gets 1.32x efficiency (strongest ATR catch-up)
        return (0.64 + frac * 0.68)
    }

    /** Executes one R&D upgrade project for a team. */
    fun developSubsystem(
        team: Team,
        teamDrivers: List<Driver>,
        subsystem: RdSubsystem,
        risk: RdRiskLevel,
        principalImpactMultiplier: Double,
        rng: DeterministicRng
    ): Pair<Team, RdProjectResult> {
        val remainingCap = (COST_CAP_MILLIONS - team.costCapSpentMillions).coerceAtLeast(0.0)
        if (team.budgetMillions < risk.costMillions || remainingCap < risk.costMillions) {
            return team to RdProjectResult(
                teamId = team.id,
                subsystem = subsystem,
                risk = risk,
                costMillions = 0.0,
                deltaRating = 0.0,
                negativeUpgrade = false,
                message = "${team.shortName}: Insufficient budget/Cost Cap for ${subsystem.label}"
            )
        }

        val currentSubRating = when (subsystem) {
            RdSubsystem.POWER_UNIT -> team.specs.powerUnitRating()
            RdSubsystem.AERO -> team.specs.aeroRating()
            RdSubsystem.CHASSIS -> team.specs.chassisRating()
        }

        // Concept ceiling diminishing returns
        val headroom = (team.conceptCeiling - currentSubRating).coerceAtLeast(0.8)
        val dimReturns = (headroom / 18.0).coerceIn(0.18, 1.05).pow(0.75)

        // Driver feedback & wind tunnel calibration mitigate correlation error risk
        val avgFeedback = if (teamDrivers.isNotEmpty()) teamDrivers.map { it.dna.feedback }.average() else 68.0
        val feedbackFactor = 0.75 + (avgFeedback / 100.0) * 0.50
        val principalMult = if (team.isPlayerTeam) {
            0.85 + principalImpactMultiplier.coerceIn(1.0, 2.5) * 0.25
        } else {
            1.0
        }

        val correlationErrProb = (
            risk.correlationErrorProb *
                (1.35 - team.windTunnelCalibration * 0.65) /
                (feedbackFactor * (if (team.isPlayerTeam) (0.9 + principalImpactMultiplier * 0.14) else 1.0))
            ).coerceIn(0.01, 0.45)

        val negativeUpgrade = rng.nextDouble() < correlationErrProb
        val rawGain = if (negativeUpgrade) {
            -risk.baseGain * rng.nextDouble(0.28, 0.65)
        } else {
            risk.baseGain *
                dimReturns *
                team.atrEfficiency *
                principalMult *
                rng.nextDouble(0.78, 1.25)
        }

        val updatedSpecs = applyDeltaToSubsystem(team.specs, subsystem, rawGain).clamped(42.0, team.conceptCeiling + 2.5)
        val calibrationGain = if (!negativeUpgrade) 0.012 else 0.005
        val updatedTeam = team.copy(
            specs = updatedSpecs,
            budgetMillions = (team.budgetMillions - risk.costMillions).coerceAtLeast(0.0),
            costCapSpentMillions = team.costCapSpentMillions + risk.costMillions,
            windTunnelCalibration = (team.windTunnelCalibration + calibrationGain).coerceIn(0.50, 0.96)
        )

        val sign = if (rawGain >= 0) "+" else ""
        val msg = if (negativeUpgrade) {
            "${team.shortName} ${subsystem.label} (${risk.label}): WIND TUNNEL CORRELATION ERROR (${sign}${"%.2f".format(rawGain)})"
        } else {
            "${team.shortName} ${subsystem.label} (${risk.label}): ${sign}${"%.2f".format(rawGain)} rating"
        }

        return updatedTeam to RdProjectResult(
            teamId = team.id,
            subsystem = subsystem,
            risk = risk,
            costMillions = risk.costMillions,
            deltaRating = rawGain,
            negativeUpgrade = negativeUpgrade,
            message = msg
        )
    }

    /** Redesigns car concept to unlock a higher ceiling at a temporary performance dip & cap cost. */
    fun performConceptRedesign(team: Team, rng: DeterministicRng): Pair<Team, String> {
        val cost = 18.0
        if (team.budgetMillions < cost || team.costCapSpentMillions + cost > COST_CAP_MILLIONS) {
            return team to "${team.shortName}: Cannot afford Concept Redesign (\$18M)"
        }
        val newCeiling = (team.conceptCeiling + rng.nextDouble(5.5, 8.5)).coerceAtMost(112.0)
        val dip = -rng.nextDouble(1.2, 2.6)
        val nextSpecs = team.specs.copy(
            lowSpeedDownforce = team.specs.lowSpeedDownforce + dip,
            highSpeedDownforce = team.specs.highSpeedDownforce + dip,
            dragEfficiency = team.specs.dragEfficiency + dip * 0.6,
            mechanicalGrip = team.specs.mechanicalGrip + dip * 0.5
        ).clamped(42.0, newCeiling)
        val nextTeam = team.copy(
            specs = nextSpecs,
            conceptCeiling = newCeiling,
            budgetMillions = team.budgetMillions - cost,
            costCapSpentMillions = team.costCapSpentMillions + cost,
            windTunnelCalibration = (team.windTunnelCalibration - 0.05).coerceAtLeast(0.55)
        )
        return nextTeam to "${team.shortName}: Concept redesigned! Ceiling → ${"%.1f".format(newCeiling)}"
    }

    /** Accumulates PU, Gearbox, and Battery mileage wear after a race. */
    fun applyPostRaceComponentWear(team: Team, raceLaps: Int, rng: DeterministicRng): Team {
        val relProtect = 0.72 + ((100.0 - team.specs.reliability) / 100.0) * 0.55
        val baseWear = (raceLaps / 15.0) * 0.14 * relProtect
        var w = team.componentWear.copy(
            powerUnitWear = (team.componentWear.powerUnitWear + baseWear * rng.nextDouble(0.85, 1.25)).coerceAtMost(1.0),
            gearboxWear = (team.componentWear.gearboxWear + baseWear * 0.90 * rng.nextDouble(0.85, 1.25)).coerceAtMost(1.0),
            batteryWear = (team.componentWear.batteryWear + baseWear * 0.78 * rng.nextDouble(0.85, 1.25)).coerceAtMost(1.0)
        )
        // Auto-swap components that are dangerously worn before next race
        var extraPenalty = 0
        if (w.powerUnitWear >= 0.88) {
            val nextCount = w.puUsedCount + 1
            if (nextCount > FREE_PU_ALLOCATION) extraPenalty += 10
            w = w.copy(powerUnitWear = 0.0, puUsedCount = nextCount)
        }
        if (w.gearboxWear >= 0.88) {
            val nextCount = w.gearboxUsedCount + 1
            if (nextCount > FREE_GEARBOX_ALLOCATION) extraPenalty += 5
            w = w.copy(gearboxWear = 0.0, gearboxUsedCount = nextCount)
        }
        if (w.batteryWear >= 0.88) {
            val nextCount = w.batteryUsedCount + 1
            if (nextCount > FREE_BATTERY_ALLOCATION) extraPenalty += 5
            w = w.copy(batteryWear = 0.0, batteryUsedCount = nextCount)
        }
        if (extraPenalty > 0) {
            w = w.copy(pendingGridPenalty = w.pendingGridPenalty + extraPenalty)
        }
        return team.copy(componentWear = w)
    }

    /** Manual fresh component replacement by the player team manager. */
    fun replaceComponent(team: Team, component: String): Pair<Team, String> {
        var w = team.componentWear
        val msg = when (component) {
            "PU" -> {
                val count = w.puUsedCount + 1
                val pen = if (count > FREE_PU_ALLOCATION) 10 else 0
                w = w.copy(powerUnitWear = 0.0, puUsedCount = count, pendingGridPenalty = w.pendingGridPenalty + pen)
                "New Power Unit fitted (#$count${if (pen > 0) ", +${pen} grid pen" else ""})"
            }
            "GBX" -> {
                val count = w.gearboxUsedCount + 1
                val pen = if (count > FREE_GEARBOX_ALLOCATION) 5 else 0
                w = w.copy(gearboxWear = 0.0, gearboxUsedCount = count, pendingGridPenalty = w.pendingGridPenalty + pen)
                "New Gearbox fitted (#$count${if (pen > 0) ", +${pen} grid pen" else ""})"
            }
            "BAT" -> {
                val count = w.batteryUsedCount + 1
                val pen = if (count > FREE_BATTERY_ALLOCATION) 5 else 0
                w = w.copy(batteryWear = 0.0, batteryUsedCount = count, pendingGridPenalty = w.pendingGridPenalty + pen)
                "New Energy Store fitted (#$count${if (pen > 0) ", +${pen} grid pen" else ""})"
            }
            else -> "Unknown component"
        }
        return team.copy(componentWear = w) to msg
    }

    /**
     * Major regulation reset every 3-4 seasons: compacts the grid toward parity
     * and rewards teams that interpret the new rules best.
     */
    fun applyRegulationReset(teams: List<Team>, rng: DeterministicRng): List<Team> {
        return teams.map { team ->
            val adaptationBonus = rng.nextGaussian() * 6.8
            val newCeiling = rng.nextDouble(98.0, 108.0)
            fun resetStat(cur: Double): Double {
                // Strong compression toward 72.0 prevents permanent single-team monopolies
                val pulled = 72.0 + (cur - 72.0) * 0.15 + adaptationBonus + rng.nextGaussian() * 2.2
                return pulled.coerceIn(58.0, 86.0)
            }
            team.copy(
                specs = CarSpecs(
                    horsepower = resetStat(team.specs.horsepower),
                    ersEfficiency = resetStat(team.specs.ersEfficiency),
                    reliability = resetStat(team.specs.reliability),
                    lowSpeedDownforce = resetStat(team.specs.lowSpeedDownforce),
                    highSpeedDownforce = resetStat(team.specs.highSpeedDownforce),
                    dragEfficiency = resetStat(team.specs.dragEfficiency),
                    mechanicalGrip = resetStat(team.specs.mechanicalGrip),
                    tyrePreservation = resetStat(team.specs.tyrePreservation),
                    weightOptimization = resetStat(team.specs.weightOptimization)
                ).clamped(55.0, 90.0),
                conceptCeiling = newCeiling,
                windTunnelCalibration = rng.nextDouble(0.62, 0.78),
                componentWear = ComponentWear()
            )
        }
    }

    private fun applyDeltaToSubsystem(s: CarSpecs, sub: RdSubsystem, d: Double): CarSpecs = when (sub) {
        RdSubsystem.POWER_UNIT -> s.copy(
            horsepower = s.horsepower + d * 1.10,
            ersEfficiency = s.ersEfficiency + d * 0.90,
            reliability = s.reliability + d * 0.85
        )
        RdSubsystem.AERO -> s.copy(
            lowSpeedDownforce = s.lowSpeedDownforce + d * 1.05,
            highSpeedDownforce = s.highSpeedDownforce + d * 1.05,
            dragEfficiency = s.dragEfficiency + d * 0.90
        )
        RdSubsystem.CHASSIS -> s.copy(
            mechanicalGrip = s.mechanicalGrip + d * 1.05,
            tyrePreservation = s.tyrePreservation + d * 1.00,
            weightOptimization = s.weightOptimization + d * 0.85
        )
    }
}
