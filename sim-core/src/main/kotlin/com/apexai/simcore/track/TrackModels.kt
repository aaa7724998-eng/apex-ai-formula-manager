package com.apexai.simcore.track

import kotlinx.serialization.Serializable

@Serializable
data class TrackPoint(
    val x: Double,
    val y: Double
)

@Serializable
data class DrsZoneDef(
    val detectionFrac: Double,
    val startFrac: Double,
    val endFrac: Double
)

@Serializable
data class BrakingZoneDef(
    val startFrac: Double,
    val endFrac: Double,
    val severity: Double // 0.3..1.0
)

@Serializable
enum class TrackStyle(val label: String) {
    STREET_TECHNICAL("Street Technical"),
    POWER_LOW_DRAG("High-Speed Power"),
    SWEEPING_ESSES("Sweeping S-Curves"),
    MIXED_GRAND_PRIX("Mixed Grand Prix"),
    COMPACT_BULLRING("Compact Bullring")
}

@Serializable
data class TrackDefinition(
    val id: String,
    val name: String,
    val country: String,
    val style: TrackStyle,
    val widthMeters: Double,
    val asphaltRoughness: Double, // 0.72..1.42 wear multiplier
    val gripMultiplier: Double = 1.0,
    val downforceImportance: Double = 0.5, // 0=low drag, 1=high downforce
    val pitEntryFrac: Double,
    val pitExitFrac: Double,
    val pitLossSeconds: Double,
    val pitSide: Int = 1, // +1 right of tangent, -1 left
    val drsZones: List<DrsZoneDef>,
    val brakingZones: List<BrakingZoneDef> = emptyList(),
    val baseTrackTempC: Double = 32.0,
    val rainProbability: Double = 0.25,
    val controlPoints: List<TrackPoint>
)

@Serializable
data class TrackCatalog(
    val version: Int = 1,
    val tracks: List<TrackDefinition>
)
