package com.apexai.simcore.strategy

import com.apexai.simcore.model.FlagStatus
import com.apexai.simcore.model.PushMode
import com.apexai.simcore.model.TyreCompound
import com.apexai.simcore.model.WeatherCondition
import com.apexai.simcore.physics.CarSimState
import com.apexai.simcore.physics.RaceEngine
import com.apexai.simcore.physics.TyreModel

data class AdvisorRecommendation(
    val title: String,
    val reason: String,
    val urgency: Int, // 1=INFO, 2=MEDIUM, 3=HIGH, 4=CRITICAL
    val suggestedPitCompound: TyreCompound? = null,
    val suggestedPushMode: PushMode? = null
)

/**
 * Smart Race Engineer Auto-Advisor combining tyre cliff proximity, 1-3 lap weather forecast,
 * Safety Car / VSC cheap pit windows, wing damage, and mandatory 2-dry-compound rules.
 */
object SmartAutoAdvisor {
    const val URGENCY_INFO = 1
    const val URGENCY_MEDIUM = 2
    const val URGENCY_HIGH = 3
    const val URGENCY_CRITICAL = 4

    fun evaluate(engine: RaceEngine, car: CarSimState): AdvisorRecommendation? {
        val totalLaps = engine.config.totalLaps
        val remaining = (totalLaps - car.lap).coerceAtLeast(0)
        if (remaining <= 0 || car.inPitLane) return null

        val wet = engine.weather.trackWetness
        val forecast1 = engine.weather.forecastCondition(car.lap, 1)
        val forecast2 = engine.weather.forecastCondition(car.lap, 2)
        val needSecondDry = !engine.weather.isDeclaredWetRace() && !car.usedWetCompound && car.distinctDryCompoundsUsed() < 2

        // 1. Critical front wing damage
        if (car.frontWingDamage >= 0.30) {
            val comp = bestDryOrWetCompound(wet, forecast1, car.compound, remaining)
            return AdvisorRecommendation(
                title = "BOX: Wing Repair + ${comp.shortCode}",
                reason = "Front wing damaged (${(car.frontWingDamage * 100).toInt()}%) — losing heavy corner speed",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = comp
            )
        }

        // 2. Weather mismatch: slicks on wet track or wets on drying track
        if (!car.compound.isWetTyre && wet >= 0.25) {
            val target = if (wet >= 0.60 || forecast1 == WeatherCondition.HEAVY_RAIN) TyreCompound.WET else TyreCompound.INTER
            return AdvisorRecommendation(
                title = "BOX: Fit ${target.shortCode}",
                reason = "Track wetness ${(wet * 100).toInt()}% — slicks aquaplaning",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = target
            )
        }
        if (car.compound == TyreCompound.INTER && wet >= 0.68 && forecast1 == WeatherCondition.HEAVY_RAIN) {
            return AdvisorRecommendation(
                title = "BOX: Full WET",
                reason = "Heavy rain intensifying (${(wet * 100).toInt()}% wet)",
                urgency = URGENCY_HIGH,
                suggestedPitCompound = TyreCompound.WET
            )
        }
        if (car.compound.isWetTyre && wet <= 0.14 && forecast1 == WeatherCondition.DRY) {
            val target = pickDryCompound(car.compound, remaining)
            return AdvisorRecommendation(
                title = "BOX: Switch to ${target.shortCode}",
                reason = "Track drying (${(wet * 100).toInt()}% wet) — wet tyres overheating",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = target
            )
        }

        // 3. Proactive rain warning (pre-cliff or incoming shower)
        if (!car.compound.isWetTyre && wet < 0.25 && (forecast1 == WeatherCondition.HEAVY_RAIN || forecast1 == WeatherCondition.LIGHT_RAIN) && remaining >= 3) {
            return AdvisorRecommendation(
                title = "Rain Incoming (${forecast1.displayName})",
                reason = "Hold stop 1 lap or prepare ${if (forecast1 == WeatherCondition.HEAVY_RAIN) "WET" else "INTER"}",
                urgency = URGENCY_MEDIUM,
                suggestedPitCompound = if (forecast1 == WeatherCondition.HEAVY_RAIN) TyreCompound.WET else TyreCompound.INTER
            )
        }

        // 4. Tyre cliff imminent or breached
        val cliffDelta = car.tyreWear - car.compound.cliffThreshold
        if (cliffDelta >= 0.06 && remaining >= 2) {
            val target = bestDryOrWetCompound(wet, forecast2, car.compound, remaining)
            return AdvisorRecommendation(
                title = "BOX: Tyre Cliff (${target.shortCode})",
                reason = "${car.compound.shortCode} wear ${(car.tyreWear * 100).toInt()}% past cliff threshold",
                urgency = URGENCY_HIGH,
                suggestedPitCompound = target
            )
        }

        // 5. Cheap SC / VSC pit window
        if ((engine.flagStatus == FlagStatus.SC || engine.flagStatus == FlagStatus.VSC) &&
            car.lap >= 3 &&
            remaining >= 3 &&
            (car.tyreWear >= 0.30 || needSecondDry)
        ) {
            val target = bestDryOrWetCompound(wet, forecast1, car.compound, remaining)
            return AdvisorRecommendation(
                title = "BOX: Cheap ${engine.flagStatus.name} Stop",
                reason = "Save pit loss under ${engine.flagStatus.name} — fit ${target.shortCode}",
                urgency = URGENCY_HIGH,
                suggestedPitCompound = target
            )
        }

        // 6. Mandatory 2-dry-compound deadline
        if (needSecondDry && remaining <= 3) {
            val target = pickDryCompound(car.compound, remaining)
            return AdvisorRecommendation(
                title = "BOX: Mandatory ${target.shortCode}",
                reason = "Dry race rule requires 2nd dry compound (+20s penalty otherwise)",
                urgency = if (remaining <= 2) URGENCY_CRITICAL else URGENCY_HIGH,
                suggestedPitCompound = target
            )
        }

        // 7. Standard planned pit window
        if (car.lap >= car.plannedPitLap && remaining >= 2 && (needSecondDry || car.tyreWear >= 0.44)) {
            val target = bestDryOrWetCompound(wet, forecast1, car.compound, remaining)
            return AdvisorRecommendation(
                title = "Undercut Window: ${target.shortCode}",
                reason = "Optimal pit lap reached (${(car.tyreWear * 100).toInt()}% wear)",
                urgency = URGENCY_MEDIUM,
                suggestedPitCompound = target
            )
        }

        // 8. Push / Tyre Save pace advice
        if (car.tyreTempC > car.compound.optimalTempC + car.compound.tempWindowHalfWidthC + 4.0) {
            return AdvisorRecommendation(
                title = "Order: Tyre Save",
                reason = "Tyres running hot (${car.tyreTempC.toInt()}°C) — cool them to preserve grip",
                urgency = URGENCY_MEDIUM,
                suggestedPushMode = PushMode.CONSERVE
            )
        }

        if (remaining <= 3 && car.tyreWear < 0.48 && engine.flagStatus == FlagStatus.GREEN && car.pushMode != PushMode.OVERDRIVE) {
            return AdvisorRecommendation(
                title = "Order: Overdrive",
                reason = "Final stint tyres healthy (${(car.tyreWear * 100).toInt()}% wear) — attack!",
                urgency = URGENCY_INFO,
                suggestedPushMode = PushMode.OVERDRIVE
            )
        }

        return null
    }

    private fun bestDryOrWetCompound(
        wetness: Double,
        forecast: WeatherCondition,
        current: TyreCompound,
        remainingLaps: Int
    ): TyreCompound = when {
        wetness >= 0.62 || forecast == WeatherCondition.HEAVY_RAIN -> TyreCompound.WET
        wetness >= 0.24 || forecast == WeatherCondition.LIGHT_RAIN -> TyreCompound.INTER
        else -> pickDryCompound(current, remainingLaps)
    }

    private fun pickDryCompound(current: TyreCompound, remainingLaps: Int): TyreCompound = when (current) {
        TyreCompound.SOFT -> if (remainingLaps >= 8) TyreCompound.HARD else TyreCompound.MEDIUM
        TyreCompound.MEDIUM -> if (remainingLaps >= 7) TyreCompound.HARD else TyreCompound.SOFT
        TyreCompound.HARD -> if (remainingLaps <= 8) TyreCompound.SOFT else TyreCompound.MEDIUM
        TyreCompound.INTER, TyreCompound.WET -> TyreModel.idealCompoundForWetness(0.0).let {
            if (remainingLaps <= 7) TyreCompound.SOFT else TyreCompound.MEDIUM
        }
    }
}
