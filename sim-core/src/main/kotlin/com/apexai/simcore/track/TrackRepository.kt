package com.apexai.simcore.track

import com.apexai.simcore.model.NamingOverridePack
import kotlinx.serialization.json.Json

object TrackRepository {
    private val json = Json { ignoreUnknownKeys = true }

    private val cachedCatalog: TrackCatalog by lazy {
        val stream = TrackRepository::class.java.getResourceAsStream("/tracks/tracks_default.json")
            ?: error("Missing bundled resource /tracks/tracks_default.json")
        val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        json.decodeFromString(TrackCatalog.serializer(), text)
    }

    fun loadDefaultTracks(): List<TrackDefinition> = cachedCatalog.tracks

    fun loadTracks(overridePack: NamingOverridePack? = null): List<TrackDefinition> {
        val base = loadDefaultTracks()
        if (overridePack == null) return base
        return base.map { track ->
            track.copy(
                name = overridePack.trackNames[track.id] ?: track.name,
                country = overridePack.trackCountries[track.id] ?: track.country
            )
        }
    }

    fun buildLut(track: TrackDefinition): TrackSplineLut = TrackSplineLut(track)

    fun buildAllLuts(overridePack: NamingOverridePack? = null): Map<String, TrackSplineLut> =
        loadTracks(overridePack).associate { it.id to TrackSplineLut(it) }
}
