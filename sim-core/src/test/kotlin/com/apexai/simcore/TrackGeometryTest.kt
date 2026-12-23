package com.apexai.simcore

import com.apexai.simcore.track.TrackGeometryValidator
import com.apexai.simcore.track.TrackRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackGeometryTest {

    @Test
    fun allTwentyTracksPassClosureClearanceIntersectionAndDiversityChecks() {
        val tracks = TrackRepository.loadDefaultTracks()
        assertTrue(tracks.size >= 20, "Expected at least 20 tracks, found ${tracks.size}")

        val ids = tracks.map { it.id }.toSet()
        assertEquals(tracks.size, ids.size, "Track IDs must be unique")

        val reports = tracks.map { def ->
            val lut = TrackRepository.buildLut(def)
            TrackGeometryValidator.validate(lut)
        }

        println("=== 20 TRACK GEOMETRY VALIDATION REPORT ===")
        for (r in reports) {
            println(
                "%-22s len=%6.1fm w=%4.1fm clr=%5.1fm int=%d maxK=%.4f meanK=%.4f stdK=%.4f str=%4.1f%% crn=%d %s"
                    .format(
                        r.trackId, r.lengthMeters, r.widthMeters, r.minClearanceMeters,
                        r.selfIntersections, r.maxAbsCurvature, r.meanAbsCurvature,
                        r.stdAbsCurvature, r.straightFraction * 100.0, r.tightCornerCount,
                        if (r.isValid) "OK" else "FAIL: ${r.issues}"
                    )
            )
            assertTrue(r.isValid, "Track ${r.trackId} invalid: ${r.issues}")
        }

        // Verify wide geometric distribution (no copy-paste identical tracks)
        val lengths = reports.map { it.lengthMeters }
        val meanKs = reports.map { it.meanAbsCurvature }
        val straights = reports.map { it.straightFraction }
        val lengthSpread = lengths.max() - lengths.min()
        val curvatureSpread = meanKs.max() - meanKs.min()
        val straightSpread = straights.max() - straights.min()

        assertTrue(lengthSpread >= 2500.0, "Expected length spread >= 2500m, got $lengthSpread")
        assertTrue(curvatureSpread >= 0.0025, "Expected mean curvature spread >= 0.0025, got $curvatureSpread")
        assertTrue(straightSpread >= 0.22, "Expected straight fraction spread >= 22%, got $straightSpread")

        // Verify every pair of tracks has non-trivial geometric difference
        var minPairDist = Double.POSITIVE_INFINITY
        var closestPair = ""
        for (i in reports.indices) {
            for (j in i + 1 until reports.size) {
                val dist = TrackGeometryValidator.signatureDistance(reports[i], reports[j])
                if (dist < minPairDist) {
                    minPairDist = dist
                    closestPair = "${reports[i].trackId} <-> ${reports[j].trackId}"
                }
            }
        }
        println("Track diversity: lengthSpread=${"%.0f".format(lengthSpread)}m, meanKSpread=${"%.4f".format(curvatureSpread)}, minPairDist=${"%.3f".format(minPairDist)} ($closestPair)")
        assertTrue(minPairDist > 0.05, "Tracks too similar: $closestPair (dist=$minPairDist)")
    }
}
