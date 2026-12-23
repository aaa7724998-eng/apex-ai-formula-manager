package com.apexai.formulamanager

import com.apexai.formulamanager.engine.RenderSnapshot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RenderSnapshotInterpolationTest {

    @Test
    fun linearCoordinateAndWrapAroundAngleInterpolationAreAccurate() {
        val x = RenderSnapshot.interpolateCoord(10f, 30f, 0.25f)
        assertEquals(15f, x, 1e-4f)

        // Wrap-around across +PI / -PI boundary must take the shortest arc
        val a = (PI - 0.1).toFloat()
        val b = (-PI + 0.1).toFloat()
        val mid = RenderSnapshot.interpolateAngle(a, b, 0.5f)
        assertTrue(abs(abs(mid) - PI.toFloat()) < 0.05f, "Expected angle near ±PI, got $mid")
    }
}
