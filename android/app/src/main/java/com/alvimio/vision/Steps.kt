package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Counts your steps with the motion sensor. Only used while the camera cannot tell where the phone is:
 * then a walk of three steps moves you about as far as three steps, instead of the windows walking with you.
 *
 * While ARCore works, the length of your own steps is learnt from it.
 * No Android classes here: it is tested on a computer.
 */
class Steps {
    companion object {
        private const val LEAST = 1.0f      // smallest up and down of a step, m/s²
        private const val FAST = 280_000_000L
        private const val SLOW = 1_150_000_000L
        private const val USUAL = 0.36f
    }

    private var gx = 0f; private var gy = 0f; private var gz = 0f; private var ready = false
    private var s1 = 0f; private var s2 = 0f; private var last = 0L
    private var up = true; private var top = -99f; private var low = 99f; private var turnNs = 0L
    private var prevNs = 0L; private var row = 0
    private var k = USUAL
    private var learnt = 0

    /** Length of all steps so far, in metres. Steps count from the second one in a row: a single bump is no walk. */
    @Volatile var way = 0f; private set
    @Volatile var count = 0; private set
    /** When the phone last went up and down as in a step, or was pushed hard. */
    @Volatile var stirNs = 0L; private set
    /** You stand or sit: no step for a while. [t] on the sensor's clock. */
    fun quiet(t: Long) = stirNs != 0L && t - stirNs > 900_000_000L
    @Volatile var lastNs = 0L; private set
    private var waiting = 0f

    /** Every value of the acceleration sensor, with gravity. */
    fun feed(x: Float, y: Float, z: Float, t: Long) {
        if (!ready || t - last > 500_000_000L) { gx = x; gy = y; gz = z; s1 = 0f; s2 = 0f; ready = true; last = t; row = 0; return }
        val dt = ((t - last) / 1e9f).coerceIn(0.0005f, 0.1f); last = t
        val a = 1f - exp(-1.1f * dt); gx += (x - gx) * a; gy += (y - gy) * a; gz += (z - gz) * a
        val g = sqrt(gx * gx + gy * gy + gz * gz); if (g < 5f) return
        val v = (x * gx + y * gy + z * gz) / g - g // up and down only
        val b = 1f - exp(-19f * dt); s1 += (v - s1) * b; s2 += (s1 - s2) * b
        val s = s2; lastNs = t; if (abs(s) > 0.55f || stirNs == 0L) stirNs = t
        if (up) { if (s > top) { top = s; turnNs = t } else if (s < top - LEAST * 0.45f) { up = false; low = s; peak(turnNs) } }
        else if (s < low) low = s else if (s > low + LEAST * 0.45f) { up = true; swing = top - low; top = s; turnNs = t }
    }
    private var swing = 0f

    private fun peak(t: Long) {
        val d = t - prevNs
        if (swing < LEAST || swing > 22f) { if (d > SLOW) row = 0; return }
        if (d < FAST) return
        prevNs = t
        if (d > SLOW) { row = 1; waiting = length(swing); return }
        row++
        val l = length(swing)
        if (row == 2) { way += waiting; count++ }
        way += l; count++
    }

    private fun length(s: Float) = (k * s.pow(0.25f) * 1.15f).coerceIn(0.2f, 0.85f)

    /** ARCore says that [steps] metres of counted steps were really [real] metres. */
    fun learn(real: Float, steps: Float) {
        if (steps < 0.8f || real < 0.3f) return
        val r = (real / steps).coerceIn(0.5f, 1.6f)
        k = (k * (1f + (r - 1f) * 0.25f)).coerceIn(0.22f, 0.6f); learnt++
    }

    fun about() = "%d steps, %.2f m each%s".format(count, length(3f), if (learnt > 0) " (learnt)" else "")
}

/** Turns counted steps into a movement of the eye, while the camera is no help. */
class Walk(private val steps: Steps) {
    private var from = 0f
    private var owed = 0f
    private var side = 0f // direction of the walk against the view, in rad
    private var on = false
    private var lastNs = 0L

    /** [turned]: which way you walked just before, against where you looked, or null when you stood. */
    fun start(turned: Float?) { from = steps.way; owed = 0f; side = turned ?: 0f; on = true; lastNs = 0L }
    fun stop() { on = false }

    /** The movement since the last call. [yaw]: where you look, [spin]: how fast you turn, in rad/s. */
    fun move(tNs: Long, yaw: Float, spin: Float): V3 {
        if (!on) return V3()
        val dt = if (lastNs == 0L) 0.016f else ((tNs - lastNs) / 1e9f).coerceIn(0f, 0.1f); lastNs = tNs
        val w = steps.way; var d = w - from; from = w
        // turning on the spot also takes steps, but goes nowhere
        if (d > 0f) { if (abs(spin) > 1.1f) d *= 0.15f; owed += d }
        if (owed <= 0f) return V3()
        val m = (owed * (1f - exp(-5f * dt))).coerceAtMost(1.6f * dt); owed -= m; if (owed < 0.004f) owed = 0f
        val a = yaw + side
        return V3(-kotlin.math.sin(a) * m, 0f, -kotlin.math.cos(a) * m)
    }
}
