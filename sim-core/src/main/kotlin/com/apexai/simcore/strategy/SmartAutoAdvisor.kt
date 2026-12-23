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
                title = "進站：更換前翼 + ${comp.shortCode}",
                reason = "前翼受損 ${(car.frontWingDamage * 100).toInt()}%，過彎速度嚴重流失",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = comp
            )
        }

        // 2. Weather mismatch: slicks on wet track or wets on drying track
        if (!car.compound.isWetTyre && wet >= 0.25) {
            val target = if (wet >= 0.60 || forecast1 == WeatherCondition.HEAVY_RAIN) TyreCompound.WET else TyreCompound.INTER
            return AdvisorRecommendation(
                title = "進站：換裝 ${target.shortCode}",
                reason = "賽道濕度 ${(wet * 100).toInt()}%，乾胎出現嚴重水漂打滑",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = target
            )
        }
        if (car.compound == TyreCompound.INTER && wet >= 0.68 && forecast1 == WeatherCondition.HEAVY_RAIN) {
            return AdvisorRecommendation(
                title = "進站：換裝全雨胎 W",
                reason = "雨勢加劇（濕度 ${(wet * 100).toInt()}%）",
                urgency = URGENCY_HIGH,
                suggestedPitCompound = TyreCompound.WET
            )
        }
        if (car.compound.isWetTyre && wet <= 0.14 && forecast1 == WeatherCondition.DRY) {
            val target = pickDryCompound(car.compound, remaining)
            return AdvisorRecommendation(
                title = "進站：換回乾胎 ${target.shortCode}",
                reason = "賽道轉乾（濕度 ${(wet * 100).toInt()}%），雨胎快速過熱退化",
                urgency = URGENCY_CRITICAL,
                suggestedPitCompound = target
            )
        }

        // 3. Proactive rain warning (pre-cliff or incoming shower)
        if (!car.compound.isWetTyre && wet < 0.25 && (forecast1 == WeatherCondition.HEAVY_RAIN || forecast1 == WeatherCondition.LIGHT_RAIN) && remaining >= 3) {
            return AdvisorRecommendation(
                title = "即將降雨（${forecast1.displayName}）",
                reason = "建議延後 1 圈或準備 ${if (forecast1 == WeatherCondition.HEAVY_RAIN) "全雨胎 W" else "半雨胎 I"}",
                urgency = URGENCY_MEDIUM,
                suggestedPitCompound = if (forecast1 == WeatherCondition.HEAVY_RAIN) TyreCompound.WET else TyreCompound.INTER
            )
        }

        // 4. Tyre cliff imminent or breached
        val cliffDelta = car.tyreWear - car.compound.cliffThreshold
        if (cliffDelta >= 0.06 && remaining >= 2) {
            val target = bestDryOrWetCompound(wet, forecast2, car.compound, remaining)
            return AdvisorRecommendation(
                title = "進站：輪胎懸崖 (${target.shortCode})",
                reason = "${car.compound.shortCode} 胎磨耗 ${(car.tyreWear * 100).toInt()}%，已跌破性能懸崖",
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
                title = "進站：趁 ${engine.flagStatus.name} 低損耗進站",
                reason = "${engine.flagStatus.name} 期間可大幅節省進站時間損失，換裝 ${target.shortCode}",
                urgency = URGENCY_HIGH,
                suggestedPitCompound = target
            )
        }

        // 6. Mandatory 2-dry-compound deadline
        if (needSecondDry && remaining <= 3) {
            val target = pickDryCompound(car.compound, remaining)
            return AdvisorRecommendation(
                title = "進站：強制雙乾胎 (${target.shortCode})",
                reason = "乾地賽須使用兩種乾胎配方，否則賽後罰加 20 秒",
                urgency = if (remaining <= 2) URGENCY_CRITICAL else URGENCY_HIGH,
                suggestedPitCompound = target
            )
        }

        // 7. Standard planned pit window
        if (car.lap >= car.plannedPitLap && remaining >= 2 && (needSecondDry || car.tyreWear >= 0.44)) {
            val target = bestDryOrWetCompound(wet, forecast1, car.compound, remaining)
            return AdvisorRecommendation(
                title = "建議進站視窗：${target.shortCode}",
                reason = "已達最佳進站圈數（磨耗 ${(car.tyreWear * 100).toInt()}%）",
                urgency = URGENCY_MEDIUM,
                suggestedPitCompound = target
            )
        }

        // 8. Push / Tyre Save pace advice
        if (car.tyreTempC > car.compound.optimalTempC + car.compound.tempWindowHalfWidthC + 4.0) {
            return AdvisorRecommendation(
                title = "指令：降溫保胎",
                reason = "胎溫偏高（${car.tyreTempC.toInt()}°C），建議降速保護抓地力",
                urgency = URGENCY_MEDIUM,
                suggestedPushMode = PushMode.CONSERVE
            )
        }

        if (remaining <= 3 && car.tyreWear < 0.48 && engine.flagStatus == FlagStatus.GREEN && car.pushMode != PushMode.OVERDRIVE) {
            return AdvisorRecommendation(
                title = "指令：全力推進",
                reason = "尾聲輪胎狀態良好（磨耗 ${(car.tyreWear * 100).toInt()}%），全力衝刺！",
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
