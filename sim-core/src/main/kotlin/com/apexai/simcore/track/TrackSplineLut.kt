package com.apexai.simcore.track

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reusable output buffer for zero-allocation O(1) LUT sampling.
 */
class TrackSample {
    var s: Double = 0.0
    var x: Double = 0.0
    var y: Double = 0.0
    var theta: Double = 0.0
    var kappa: Double = 0.0
    var cosTheta: Double = 1.0
    var sinTheta: Double = 0.0
    var nx: Double = 0.0
    var ny: Double = 1.0
    var drsZoneIndex: Int = -1
    var brakingSeverity: Double = 0.0
}

/**
 * Reusable 2D world point buffer for zero-allocation coordinate transforms.
 */
class WorldPoint {
    var x: Double = 0.0
    var y: Double = 0.0
}

/**
 * Closed centripetal Catmull-Rom spline pre-sampled into a uniform arc-length LUT.
 * All physics and rendering lookups run in O(1) with zero allocations.
 */
class TrackSplineLut(
    val definition: TrackDefinition,
    val sampleCount: Int = DEFAULT_SAMPLE_COUNT
) {
    val lengthMeters: Double
    val halfWidthMeters: Double = definition.widthMeters * 0.5
    val sampleSpacing: Double
    val invSampleSpacing: Double

    val x: DoubleArray = DoubleArray(sampleCount)
    val y: DoubleArray = DoubleArray(sampleCount)
    val theta: DoubleArray = DoubleArray(sampleCount)
    val kappa: DoubleArray = DoubleArray(sampleCount)
    val cosTheta: DoubleArray = DoubleArray(sampleCount)
    val sinTheta: DoubleArray = DoubleArray(sampleCount)
    val nx: DoubleArray = DoubleArray(sampleCount)
    val ny: DoubleArray = DoubleArray(sampleCount)
    val drsZoneIndex: IntArray = IntArray(sampleCount) { -1 }
    val brakingSeverity: DoubleArray = DoubleArray(sampleCount)

    // Precomputed curvature envelope for fast braking lookahead
    val maxAbsKappa: Double
    val meanAbsCurvature: Double
    val stdAbsCurvature: Double
    val straightFraction: Double
    val tightCornerCount: Int
    val minX: Double
    val maxX: Double
    val minY: Double
    val maxY: Double

    init {
        val pts = definition.controlPoints
        val nPts = pts.size
        require(nPts >= 6) { "Track ${definition.id} needs at least 6 control points" }

        // Step 1: Densely evaluate closed centripetal Catmull-Rom spline
        val subPerSeg = 64
        val denseCount = nPts * subPerSeg
        val denseX = DoubleArray(denseCount)
        val denseY = DoubleArray(denseCount)
        val denseArc = DoubleArray(denseCount + 1)

        var idx = 0
        for (i in 0 until nPts) {
            val p0 = pts[(i - 1 + nPts) % nPts]
            val p1 = pts[i]
            val p2 = pts[(i + 1) % nPts]
            val p3 = pts[(i + 2) % nPts]

            val t0 = 0.0
            val t1 = t0 + centripetalKnotDelta(p0, p1)
            val t2 = t1 + centripetalKnotDelta(p1, p2)
            val t3 = t2 + centripetalKnotDelta(p2, p3)

            for (step in 0 until subPerSeg) {
                val u = step.toDouble() / subPerSeg.toDouble()
                val t = t1 + u * (t2 - t1)

                val a1x = lerpPair(p0.x, p1.x, t0, t1, t)
                val a1y = lerpPair(p0.y, p1.y, t0, t1, t)
                val a2x = lerpPair(p1.x, p2.x, t1, t2, t)
                val a2y = lerpPair(p1.y, p2.y, t1, t2, t)
                val a3x = lerpPair(p2.x, p3.x, t2, t3, t)
                val a3y = lerpPair(p2.y, p3.y, t2, t3, t)

                val b1x = lerpPair(a1x, a2x, t0, t2, t)
                val b1y = lerpPair(a1y, a2y, t0, t2, t)
                val b2x = lerpPair(a2x, a3x, t1, t3, t)
                val b2y = lerpPair(a2y, a3y, t1, t3, t)

                denseX[idx] = lerpPair(b1x, b2x, t1, t2, t)
                denseY[idx] = lerpPair(b1y, b2y, t1, t2, t)
                if (idx > 0) {
                    denseArc[idx] = denseArc[idx - 1] + hypot(
                        denseX[idx] - denseX[idx - 1],
                        denseY[idx] - denseY[idx - 1]
                    )
                }
                idx++
            }
        }
        val closeDist = hypot(denseX[0] - denseX[denseCount - 1], denseY[0] - denseY[denseCount - 1])
        denseArc[denseCount] = denseArc[denseCount - 1] + closeDist
        lengthMeters = denseArc[denseCount]
        sampleSpacing = lengthMeters / sampleCount.toDouble()
        invSampleSpacing = 1.0 / sampleSpacing

        // Step 2: Uniform arc-length resampling
        var cursor = 0
        var mnX = Double.POSITIVE_INFINITY
        var mxX = Double.NEGATIVE_INFINITY
        var mnY = Double.POSITIVE_INFINITY
        var mxY = Double.NEGATIVE_INFINITY

        for (i in 0 until sampleCount) {
            val targetS = i * sampleSpacing
            while (cursor < denseCount - 1 && denseArc[cursor + 1] < targetS) {
                cursor++
            }
            val s0 = denseArc[cursor]
            val s1 = denseArc[cursor + 1]
            val alpha = if (s1 > s0) (targetS - s0) / (s1 - s0) else 0.0
            val nextIdx = (cursor + 1) % denseCount
            val px = denseX[cursor] + (denseX[nextIdx] - denseX[cursor]) * alpha
            val py = denseY[cursor] + (denseY[nextIdx] - denseY[cursor]) * alpha
            x[i] = px
            y[i] = py
            if (px < mnX) mnX = px
            if (px > mxX) mxX = px
            if (py < mnY) mnY = py
            if (py > mxY) mxY = py
        }
        minX = mnX
        maxX = mxX
        minY = mnY
        maxY = mxY

        // Step 3: Periodic central differences for tangent angle & normals
        for (i in 0 until sampleCount) {
            val prev = (i - 1 + sampleCount) % sampleCount
            val next = (i + 1) % sampleCount
            val dx = x[next] - x[prev]
            val dy = y[next] - y[prev]
            val len = hypot(dx, dy).coerceAtLeast(1e-9)
            val ct = dx / len
            val st = dy / len
            cosTheta[i] = ct
            sinTheta[i] = st
            theta[i] = atan2(st, ct)
            // Right-hand normal vector: (-sinTheta, cosTheta)
            nx[i] = -st
            ny[i] = ct
        }

        // Step 4: Signed curvature with slight smoothing to prevent discretization jitter
        val rawKappa = DoubleArray(sampleCount)
        val ds2 = 2.0 * sampleSpacing
        for (i in 0 until sampleCount) {
            val prev = (i - 1 + sampleCount) % sampleCount
            val next = (i + 1) % sampleCount
            val dTheta = wrapAngle(theta[next] - theta[prev])
            rawKappa[i] = dTheta / ds2
        }
        for (i in 0 until sampleCount) {
            var sum = 0.0
            val wSum = 16.0
            sum += rawKappa[(i - 2 + sampleCount) % sampleCount] * 1.0
            sum += rawKappa[(i - 1 + sampleCount) % sampleCount] * 4.0
            sum += rawKappa[i] * 6.0
            sum += rawKappa[(i + 1) % sampleCount] * 4.0
            sum += rawKappa[(i + 2) % sampleCount] * 1.0
            kappa[i] = sum / wSum
        }

        // Step 5: Tag DRS zones and braking zones
        for (i in 0 until sampleCount) {
            val frac = i.toDouble() / sampleCount.toDouble()
            for (zIdx in definition.drsZones.indices) {
                val z = definition.drsZones[zIdx]
                if (isFracInRange(frac, z.startFrac, z.endFrac)) {
                    drsZoneIndex[i] = zIdx
                    break
                }
            }
            var maxBrake = 0.0
            for (b in definition.brakingZones) {
                if (isFracInRange(frac, b.startFrac, b.endFrac)) {
                    if (b.severity > maxBrake) maxBrake = b.severity
                }
            }
            // Auto-augment braking severity for sharp curvature transitions
            val absK = abs(kappa[i])
            if (absK > 0.011 && maxBrake < 0.45) {
                maxBrake = ((absK - 0.011) / 0.018).coerceIn(0.25, 0.92)
            }
            brakingSeverity[i] = maxBrake
        }

        // Step 6: Compute geometry metrics
        var maxK = 0.0
        var sumK = 0.0
        var straights = 0
        for (i in 0 until sampleCount) {
            val ak = abs(kappa[i])
            if (ak > maxK) maxK = ak
            sumK += ak
            if (ak < 0.0028) straights++
        }
        val meanK = sumK / sampleCount
        var varSum = 0.0
        for (i in 0 until sampleCount) {
            val diff = abs(kappa[i]) - meanK
            varSum += diff * diff
        }
        maxAbsKappa = maxK
        meanAbsCurvature = meanK
        stdAbsCurvature = sqrt(varSum / sampleCount)
        straightFraction = straights.toDouble() / sampleCount.toDouble()

        var corners = 0
        var inCorner = false
        for (i in 0 until sampleCount) {
            val ak = abs(kappa[i])
            if (ak > 0.0115 && !inCorner) {
                corners++
                inCorner = true
            } else if (ak < 0.0065) {
                inCorner = false
            }
        }
        tightCornerCount = corners
    }

    fun normalizeS(rawS: Double): Double {
        var s = rawS % lengthMeters
        if (s < 0.0) s += lengthMeters
        return s
    }

    /** O(1) allocation-free lookup with linear interpolation between LUT entries. */
    fun sampleInto(rawS: Double, out: TrackSample) {
        val s = normalizeS(rawS)
        val f = s * invSampleSpacing
        val i0 = f.toInt() % sampleCount
        val i1 = (i0 + 1) % sampleCount
        val t = f - f.toInt()

        val px = x[i0] + (x[i1] - x[i0]) * t
        val py = y[i0] + (y[i1] - y[i0]) * t
        val k = kappa[i0] + (kappa[i1] - kappa[i0]) * t
        val th0 = theta[i0]
        val dTh = wrapAngle(theta[i1] - th0)
        val th = th0 + dTh * t
        val ct = cos(th)
        val st = sin(th)

        out.s = s
        out.x = px
        out.y = py
        out.theta = th
        out.kappa = k
        out.cosTheta = ct
        out.sinTheta = st
        out.nx = -st
        out.ny = ct
        out.drsZoneIndex = drsZoneIndex[i0]
        out.brakingSeverity = brakingSeverity[i0] + (brakingSeverity[i1] - brakingSeverity[i0]) * t
    }

    /** Fast O(1) curvature lookup for lookahead braking loops (zero allocation). */
    fun curvatureAt(rawS: Double): Double {
        val s = normalizeS(rawS)
        val i0 = (s * invSampleSpacing).toInt() % sampleCount
        return kappa[i0]
    }

    fun drsZoneAt(rawS: Double): Int {
        val s = normalizeS(rawS)
        val i0 = (s * invSampleSpacing).toInt() % sampleCount
        return drsZoneIndex[i0]
    }

    fun worldPositionInto(rawS: Double, d: Double, out: WorldPoint) {
        val s = normalizeS(rawS)
        val f = s * invSampleSpacing
        val i0 = f.toInt() % sampleCount
        val i1 = (i0 + 1) % sampleCount
        val t = f - f.toInt()
        val px = x[i0] + (x[i1] - x[i0]) * t
        val py = y[i0] + (y[i1] - y[i0]) * t
        val nxInterp = nx[i0] + (nx[i1] - nx[i0]) * t
        val nyInterp = ny[i0] + (ny[i1] - ny[i0]) * t
        val nLen = hypot(nxInterp, nyInterp).coerceAtLeast(1e-9)
        out.x = px + (nxInterp / nLen) * d
        out.y = py + (nyInterp / nLen) * d
    }

    fun isFracInRange(frac: Double, startFrac: Double, endFrac: Double): Boolean {
        val f = ((frac % 1.0) + 1.0) % 1.0
        val st = ((startFrac % 1.0) + 1.0) % 1.0
        val en = ((endFrac % 1.0) + 1.0) % 1.0
        return if (st <= en) f in st..en else (f >= st || f <= en)
    }

    fun isInPitWindow(rawS: Double): Boolean {
        val frac = normalizeS(rawS) / lengthMeters
        return isFracInRange(frac, definition.pitEntryFrac, definition.pitExitFrac)
    }

    companion object {
        const val DEFAULT_SAMPLE_COUNT = 2048

        fun wrapAngle(angle: Double): Double {
            var a = angle
            while (a > PI) a -= 2.0 * PI
            while (a < -PI) a += 2.0 * PI
            return a
        }

        private fun centripetalKnotDelta(p0: TrackPoint, p1: TrackPoint): Double {
            val d = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1e-3)
            return d.pow(0.5)
        }

        private fun lerpPair(v0: Double, v1: Double, t0: Double, t1: Double, t: Double): Double {
            val denom = t1 - t0
            if (abs(denom) < 1e-9) return v0
            return ((t1 - t) / denom) * v0 + ((t - t0) / denom) * v1
        }
    }
}
