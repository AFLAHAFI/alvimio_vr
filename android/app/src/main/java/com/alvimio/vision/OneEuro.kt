package com.alvimio.vision

import kotlin.math.PI
import kotlin.math.abs

/**
 * One Euro filter (Casiez et al. 2012).
 * Slow movement: strong smoothing, no jitter. Fast movement: little smoothing, no lag.
 */
class OneEuro(
    private val minCutoff: Double,
    private val beta: Double,
    private val dCutoff: Double = 1.0
) {
    private var xPrev = 0.0
    private var dxPrev = 0.0
    private var tPrev = -1.0

    /** Smoothed speed in units per second from the last sample. */
    val speed: Double get() = dxPrev

    fun reset() { tPrev = -1.0; dxPrev = 0.0 }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    fun filter(x: Double, t: Double): Double {
        if (tPrev < 0) { tPrev = t; xPrev = x; dxPrev = 0.0; return x }
        val dt = (t - tPrev).coerceAtLeast(1e-4)
        tPrev = t
        val dx = (x - xPrev) / dt
        dxPrev += alpha(dCutoff, dt) * (dx - dxPrev)
        val cutoff = minCutoff + beta * abs(dxPrev)
        xPrev += alpha(cutoff, dt) * (x - xPrev)
        return xPrev
    }
}
