package com.apexai.simcore.track

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TrackGeometryReport(
    val trackId: String,
    val trackName: String,
    val lengthMeters: Double,
    val widthMeters: Double,
    val closureGapMeters: Double,
    val selfIntersections: Int,
    val minClearanceMeters: Double,
    val maxAbsCurvature: Double,
    val meanAbsCurvature: Double,
    val stdAbsCurvature: Double,
    val straightFraction: Double,
    val tightCornerCount: Int,
    val isValid: Boolean,
    val issues: List<String>
)

object TrackGeometryValidator {

    fun validate(lut: TrackSplineLut): TrackGeometryReport {
        val n = lut.sampleCount
        val stride = 8 // 256-segment polygon for thorough & fast intersection/clearance checks
        val count = n / stride
        val xs = DoubleArray(count) { lut.x[it * stride] }
        val ys = DoubleArray(count) { lut.y[it * stride] }

        // Closure gap between last LUT sample and first sample should be ~sampleSpacing
        val closureGap = hypot(lut.x[n - 1] - lut.x[0], lut.y[n - 1] - lut.y[0])

        var intersections = 0
        var minClearance = Double.POSITIVE_INFINITY
        val adjSkip = max(6, count / 16) // Skip local neighboring segments around corners

        for (i in 0 until count) {
            val iNext = (i + 1) % count
            val ax = xs[i]
            val ay = ys[i]
            val bx = xs[iNext]
            val by = ys[iNext]

            for (j in i + 1 until count) {
                val cyclicDist = min(j - i, count - (j - i))
                if (cyclicDist <= 2) continue

                val jNext = (j + 1) % count
                val cx = xs[j]
                val cy = ys[j]
                val dx = xs[jNext]
                val dy = ys[jNext]

                if (segmentsIntersect(ax, ay, bx, by, cx, cy, dx, dy)) {
                    intersections++
                }
                if (cyclicDist > adjSkip) {
                    val d = hypot(ax - cx, ay - cy)
                    if (d < minClearance) minClearance = d
                }
            }
        }

        val issues = mutableListOf<String>()
        if (lut.lengthMeters < 3200.0 || lut.lengthMeters > 7200.0) {
            issues += "Length ${"%.0f".format(lut.lengthMeters)}m outside [3200, 7200]m"
        }
        if (closureGap > lut.sampleSpacing * 3.0) {
            issues += "Closure gap too large: ${"%.2f".format(closureGap)}m"
        }
        if (intersections > 0) {
            issues += "Detected $intersections self-intersection(s)"
        }
        val requiredClearance = lut.definition.widthMeters * 1.05
        if (minClearance < requiredClearance) {
            issues += "Minimum non-adjacent clearance ${"%.1f".format(minClearance)}m < ${"%.1f".format(requiredClearance)}m"
        }
        if (lut.maxAbsKappa > 0.095) {
            issues += "Excessive hairpin curvature ${"%.4f".format(lut.maxAbsKappa)} (>0.095 1/m)"
        }

        return TrackGeometryReport(
            trackId = lut.definition.id,
            trackName = lut.definition.name,
            lengthMeters = lut.lengthMeters,
            widthMeters = lut.definition.widthMeters,
            closureGapMeters = closureGap,
            selfIntersections = intersections,
            minClearanceMeters = minClearance,
            maxAbsCurvature = lut.maxAbsKappa,
            meanAbsCurvature = lut.meanAbsCurvature,
            stdAbsCurvature = lut.stdAbsCurvature,
            straightFraction = lut.straightFraction,
            tightCornerCount = lut.tightCornerCount,
            isValid = issues.isEmpty(),
            issues = issues
        )
    }

    /** Normalized signature distance between two circuits to verify no duplicate geometries. */
    fun signatureDistance(a: TrackGeometryReport, b: TrackGeometryReport): Double {
        val dl = abs(a.lengthMeters - b.lengthMeters) / 3600.0
        val dm = abs(a.meanAbsCurvature - b.meanAbsCurvature) / 0.008
        val ds = abs(a.stdAbsCurvature - b.stdAbsCurvature) / 0.008
        val df = abs(a.straightFraction - b.straightFraction) / 0.45
        val dc = abs(a.tightCornerCount - b.tightCornerCount) / 8.0
        return dl + dm + ds + df + dc
    }

    private fun segmentsIntersect(
        ax: Double, ay: Double, bx: Double, by: Double,
        cx: Double, cy: Double, dx: Double, dy: Double
    ): Boolean {
        val o1 = orient(ax, ay, bx, by, cx, cy)
        val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay)
        val o4 = orient(cx, cy, dx, dy, bx, by)
        if (o1 * o2 < 0.0 && o3 * o4 < 0.0) return true
        if (o1 == 0.0 && onSegment(ax, ay, bx, by, cx, cy)) return true
        if (o2 == 0.0 && onSegment(ax, ay, bx, by, dx, dy)) return true
        if (o3 == 0.0 && onSegment(cx, cy, dx, dy, ax, ay)) return true
        if (o4 == 0.0 && onSegment(cx, cy, dx, dy, bx, by)) return true
        return false
    }

    private fun orient(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    private fun onSegment(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double): Boolean =
        px <= max(ax, bx) + 1e-6 && px >= min(ax, bx) - 1e-6 &&
            py <= max(ay, by) + 1e-6 && py >= min(ay, by) - 1e-6
}
