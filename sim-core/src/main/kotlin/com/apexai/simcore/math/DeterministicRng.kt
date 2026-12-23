package com.apexai.simcore.math

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Deterministic Xoshiro256** PRNG seeded via SplitMix64.
 * Bit-identical across JVMs, threads, and operating systems.
 */
class DeterministicRng(seed: Long) {
    private var s0: Long
    private var s1: Long
    private var s2: Long
    private var s3: Long
    private var hasSpareGaussian: Boolean = false
    private var spareGaussian: Double = 0.0

    init {
        var z = seed
        s0 = splitMix64Next(z).also { z += SPLITMIX_GAMMA }
        s1 = splitMix64Next(z).also { z += SPLITMIX_GAMMA }
        s2 = splitMix64Next(z).also { z += SPLITMIX_GAMMA }
        s3 = splitMix64Next(z)
        if ((s0 or s1 or s2 or s3) == 0L) {
            s0 = -7046029254386353131L
            s1 = 1013904242L
        }
    }

    fun nextLong(): Long {
        val result = java.lang.Long.rotateLeft(s1 * 5L, 7) * 9L
        val t = s1 shl 17
        s2 = s2 xor s0
        s3 = s3 xor s1
        s1 = s1 xor s2
        s0 = s0 xor s3
        s2 = s2 xor t
        s3 = java.lang.Long.rotateLeft(s3, 45)
        return result
    }

    /** Returns a double uniformly distributed in [0.0, 1.0). */
    fun nextDouble(): Double {
        return (nextLong() ushr 11) * (1.0 / (1L shl 53).toDouble())
    }

    /** Returns a float uniformly distributed in [0.0f, 1.0f). */
    fun nextFloat(): Float {
        return (nextLong() ushr 40) * (1.0f / (1 shl 24).toFloat())
    }

    fun nextDouble(min: Double, max: Double): Double = min + nextDouble() * (max - min)

    fun nextFloat(min: Float, max: Float): Float = min + nextFloat() * (max - min)

    /** Returns an int in [0, bound). */
    fun nextInt(bound: Int): Int {
        require(bound > 0) { "bound must be positive: $bound" }
        val b = bound.toLong()
        val threshold = (-(b)) % b
        var r: Long
        do {
            r = nextLong() and Long.MAX_VALUE
        } while (r < threshold)
        return (r % b).toInt()
    }

    fun nextInt(minInclusive: Int, maxExclusive: Int): Int {
        require(maxExclusive > minInclusive) { "invalid range [$minInclusive, $maxExclusive)" }
        return minInclusive + nextInt(maxExclusive - minInclusive)
    }

    fun nextBoolean(probability: Double = 0.5): Boolean = nextDouble() < probability

    /** Box-Muller transform for standard normal N(0, 1). */
    fun nextGaussian(): Double {
        if (hasSpareGaussian) {
            hasSpareGaussian = false
            return spareGaussian
        }
        var u1 = nextDouble()
        if (u1 < 1e-12) u1 = 1e-12
        val u2 = nextDouble()
        val mag = sqrt(-2.0 * ln(u1))
        val angle = 2.0 * Math.PI * u2
        spareGaussian = mag * kotlin.math.sin(angle)
        hasSpareGaussian = true
        return mag * cos(angle)
    }

    /** Derives a new independent deterministic generator from the current seed stream. */
    fun fork(salt: Long): DeterministicRng {
        val mixed = splitMix64Next(nextLong() xor (salt * -7046029254386353131L))
        return DeterministicRng(mixed)
    }

    fun snapshotState(): LongArray = longArrayOf(s0, s1, s2, s3)

    companion object {
        private const val SPLITMIX_GAMMA = -7046029254386353131L // 0x9E3779B97F4A7C15

        private fun splitMix64Next(input: Long): Long {
            var z = input + SPLITMIX_GAMMA
            z = (z xor (z ushr 30)) * -4658895280553007687L
            z = (z xor (z ushr 27)) * -7723592293110705685L
            return z xor (z ushr 31)
        }
    }
}
