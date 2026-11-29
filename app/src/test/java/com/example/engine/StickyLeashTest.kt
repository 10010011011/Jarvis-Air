package com.example.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StickyLeashTest {

    @Test
    fun jitterInsideTheRadiusIsCompletelyInvisible() {
        val leash = StickyLeash2D()
        var t = 1000L
        val outputs = mutableListOf<Float>()
        for (i in 0 until 40) {
            val noise = if (i % 2 == 0) 4f else -4f
            outputs += leash.apply(500f + noise, 800f - noise, t, radiusPx = 16f).first
            t += 33L
        }
        val spread = outputs.max() - outputs.min()
        assertEquals("Resting cursor must not move at all", 0f, spread, 0.01f)
    }

    @Test
    fun slowDeliberateMovesFollowWithBoundedLagSoPrecisionIsKept() {
        val leash = StickyLeash2D()
        var t = 1000L
        leash.apply(100f, 100f, t, radiusPx = 16f)
        var out = 100f
        // 60 px/s drift for 3 seconds
        for (i in 1..90) {
            t += 33L
            val target = 100f + 60f * (i * 0.033f)
            out = leash.apply(target, 100f, t, radiusPx = 16f).first
            assertTrue("Lag must never exceed the radius", abs(target - out) <= 16.5f)
        }
        assertTrue("Cursor must actually follow the hand, got $out", out > 100f + 150f)
    }

    @Test
    fun fastSweepsHaveNoLag() {
        val leash = StickyLeash2D()
        var t = 1000L
        leash.apply(100f, 100f, t, radiusPx = 16f)
        var out = 100f
        for (step in 1..4) {
            t += 33L
            out = leash.apply(100f + step * 300f, 100f, t, radiusPx = 16f).first
        }
        assertTrue("Fast sweep should land on the target, got $out", out > 1290f)
    }

    @Test
    fun zeroRadiusDisablesTheLeash() {
        val leash = StickyLeash2D()
        leash.apply(10f, 10f, 1000L, radiusPx = 0f)
        assertEquals(12f, leash.apply(12f, 10f, 1033L, radiusPx = 0f).first, 0.001f)
    }

    @Test
    fun screenNormalisedFilterDampsRealisticJitterAndStillTracksFastSweeps() {
        // The classifier feeds the filter screen-normalised (0..1) coordinates with these defaults.
        val filter = OneEuroFilter2D(minCutoff = 0.9f, beta = 12f, dCutoff = 2f, microDeadzonePx = 0f)
        var t = 1000L
        val outputs = mutableListOf<Float>()
        for (i in 0 until 30) {
            val noise = if (i % 2 == 0) 0.004f else -0.004f // ~10 px on a 2400 px tall screen
            outputs += filter.filter(0.5f + noise, 0.5f - noise, t).first
            t += 33L
        }
        val worst = outputs.drop(5).maxOf { abs(it - 0.5f) }
        assertTrue("Jitter must be cut to a fraction of its 0.004 amplitude, got $worst", worst < 0.0015f)

        var last = 0.5f
        for (step in 1..6) {
            last = filter.filter(0.9f, 0.9f, t).first
            t += 33L
        }
        assertTrue("A fast sweep must not lag behind, got $last", last > 0.85f)
    }
}
