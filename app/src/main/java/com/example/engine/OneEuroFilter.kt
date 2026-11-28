package com.example.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Real-time One Euro Filter (Casiez et al., CHI 2012) for jitter-free yet instant air-mouse cursor smoothing.
 * Uses adaptive cutoff frequency: low cutoff when hand is still (removes tremor), high cutoff on fast sweeps (zero lag).
 */
class OneEuroFilter1D(
    var minCutoff: Float = 1.25f,
    var beta: Float = 0.55f,
    var dCutoff: Float = 1.0f,
) {
    private var prevValue: Float = 0f
    private var prevDerivative: Float = 0f
    private var lastTimestampSec: Double = Double.NaN
    private var initialized: Boolean = false

    fun filter(value: Float, timestampMs: Long): Float {
        val timestampSec = timestampMs / 1000.0
        if (!initialized || lastTimestampSec.isNaN()) {
            prevValue = value
            prevDerivative = 0f
            lastTimestampSec = timestampSec
            initialized = true
            return value
        }

        val dt = (timestampSec - lastTimestampSec).coerceIn(1.0 / 240.0, 0.25).toFloat()
        lastTimestampSec = timestampSec

        val rawDerivative = (value - prevValue) / dt
        val alphaD = smoothingAlpha(dCutoff, dt)
        val filteredDerivative = exponentialSmooth(alphaD, rawDerivative, prevDerivative)
        prevDerivative = filteredDerivative

        val dynamicCutoff = minCutoff + beta * abs(filteredDerivative)
        val alphaX = smoothingAlpha(dynamicCutoff, dt)
        val filteredValue = exponentialSmooth(alphaX, value, prevValue)
        prevValue = filteredValue
        return filteredValue
    }

    fun reset() {
        initialized = false
        prevValue = 0f
        prevDerivative = 0f
        lastTimestampSec = Double.NaN
    }

    private fun smoothingAlpha(cutoffHz: Float, dtSec: Float): Float {
        val safeCutoff = cutoffHz.coerceAtLeast(0.05f)
        val tau = (1.0 / (2.0 * PI * safeCutoff)).toFloat()
        return 1.0f / (1.0f + tau / dtSec)
    }

    private fun exponentialSmooth(alpha: Float, current: Float, previous: Float): Float {
        return alpha * current + (1f - alpha) * previous
    }
}

class OneEuroFilter2D(
    minCutoff: Float = 1.25f,
    beta: Float = 0.55f,
    dCutoff: Float = 1.0f,
    private val microDeadzonePx: Float = 2.0f,
) {
    private val filterX = OneEuroFilter1D(minCutoff, beta, dCutoff)
    private val filterY = OneEuroFilter1D(minCutoff, beta, dCutoff)
    private var lastOutX: Float = Float.NaN
    private var lastOutY: Float = Float.NaN

    fun updateParameters(minCutoff: Float, beta: Float) {
        filterX.minCutoff = minCutoff
        filterX.beta = beta
        filterY.minCutoff = minCutoff
        filterY.beta = beta
    }

    fun filter(rawX: Float, rawY: Float, timestampMs: Long): Pair<Float, Float> {
        val fx = filterX.filter(rawX, timestampMs)
        val fy = filterY.filter(rawY, timestampMs)
        if (!lastOutX.isNaN() && !lastOutY.isNaN()) {
            val dist = hypot(fx - lastOutX, fy - lastOutY)
            if (dist < microDeadzonePx) {
                return lastOutX to lastOutY
            }
        }
        lastOutX = fx
        lastOutY = fy
        return fx to fy
    }

    fun reset() {
        filterX.reset()
        filterY.reset()
        lastOutX = Float.NaN
        lastOutY = Float.NaN
    }
}
