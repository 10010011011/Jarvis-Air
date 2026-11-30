package com.example.engine

import kotlin.math.hypot

/**
 * "Leash" dead-zone that removes residual hand shake without grid snapping.
 *
 * The output (anchor) only moves when the input drifts further than [radiusPx] away from it, and then
 * it is dragged along so the input stays exactly [radiusPx] behind. Properties:
 *  - Hand at rest: output is perfectly still (jitter smaller than the radius is invisible).
 *  - Slow deliberate moves: output follows with a small, bounded lag (<= radius), so precision is
 *    never lost the way it is with coarse grids - there is no snapping, only a soft leash.
 *  - Fast sweeps: the radius shrinks with speed so there is no added lag at all.
 */
class StickyLeash2D {
    private var anchorX = Float.NaN
    private var anchorY = Float.NaN
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimestampMs = 0L
    private var velocityX = 0f
    private var velocityY = 0f

    fun reset() {
        anchorX = Float.NaN
        anchorY = Float.NaN
        velocityX = 0f
        velocityY = 0f
    }

    fun apply(x: Float, y: Float, timestampMs: Long, radiusPx: Float): Pair<Float, Float> {
        if (anchorX.isNaN() || radiusPx <= 0.01f) {
            anchorX = x
            anchorY = y
            lastX = x
            lastY = y
            lastTimestampMs = timestampMs
            velocityX = 0f
            velocityY = 0f
            return x to y
        }
        val dtSec = ((timestampMs - lastTimestampMs).coerceIn(4L, 250L)) / 1000f
        // Smoothed *signed* velocity: back-and-forth jitter cancels out, real movement builds up
        velocityX += VELOCITY_SMOOTHING * ((x - lastX) / dtSec - velocityX)
        velocityY += VELOCITY_SMOOTHING * ((y - lastY) / dtSec - velocityY)
        val speed = hypot(velocityX, velocityY)
        lastX = x
        lastY = y
        lastTimestampMs = timestampMs

        val shrink = 1f - (speed / (radiusPx * SPEED_RADII_FOR_FULL_SHRINK)).coerceIn(0f, 1f)
        val r = radiusPx * shrink

        val dx = x - anchorX
        val dy = y - anchorY
        val d = hypot(dx, dy)
        if (d > r) {
            val k = (d - r) / d
            anchorX += dx * k
            anchorY += dy * k
        }
        return anchorX to anchorY
    }

    private companion object {
        const val SPEED_RADII_FOR_FULL_SHRINK = 30f
        const val VELOCITY_SMOOTHING = 0.35f
    }
}
