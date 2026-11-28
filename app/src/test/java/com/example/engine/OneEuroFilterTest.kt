package com.example.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OneEuroFilterTest {

    @Test
    fun smoothsHighFrequencyJitterWhileTrackingFastMovement() {
        val filter = OneEuroFilter2D(minCutoff = 1.25f, beta = 0.55f, microDeadzonePx = 1.5f)
        var t = 1000L

        // Feed noisy stationary coordinates around (500, 500)
        val jitterOutputs = mutableListOf<Float>()
        for (i in 0 until 20) {
            val noise = if (i % 2 == 0) 6f else -6f
            val (fx, _) = filter.filter(500f + noise, 500f - noise, t)
            jitterOutputs += fx
            t += 33L
        }
        val maxJitterFromCenter = jitterOutputs.drop(4).maxOf { abs(it - 500f) }
        assertTrue("Jitter should be damped below 4.5px, got $maxJitterFromCenter", maxJitterFromCenter < 4.5f)

        // Rapid sweep to (950, 900) should converge quickly thanks to beta
        var lastX = 500f
        for (step in 1..6) {
            val (fx, _) = filter.filter(950f, 900f, t)
            lastX = fx
            t += 33L
        }
        assertTrue("Fast sweep should track closely, got $lastX", lastX > 880f)
    }

    @Test
    fun ergonomicMapperMirrorsAndClampsInnerBox() {
        val mapper = ErgonomicCoordinateMapper(insetX = 0.20f, insetY = 0.20f, mirrorX = true)

        // Center stays center
        val (cx, cy) = mapper.mapToScreen(0.5f, 0.5f, 1080, 2400)
        assertEquals(540f, cx, 0.5f)
        assertEquals(1200f, cy, 0.5f)

        // Hand at raw x=0.20 (mirrored 0.80 -> right edge of inner box) maps to full right edge 1080
        val (rx, ty) = mapper.mapToScreen(0.20f, 0.20f, 1080, 2400)
        assertEquals(1080f, rx, 0.5f)
        assertEquals(0f, ty, 0.5f)

        // Hand at raw x=0.80 (mirrored 0.20 -> left edge of inner box) maps to x=0
        val (lx, by) = mapper.mapToScreen(0.80f, 0.80f, 1080, 2400)
        assertEquals(0f, lx, 0.5f)
        assertEquals(2400f, by, 0.5f)
    }
}
