package com.alvimio.vision

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.atan2

/** Learning the room: you look around once, and the app sees which directions it knows. */
class Scan(private val from: V3, yaw0: Float) {
    companion object { const val N = 12; const val ENOUGH = 28; private const val LOOK = 2.4f; private const val LONG = 55f }

    private val look = FloatArray(N)
    val found = IntArray(N)
    /** 0 nothing yet, 1 known, 2 looked at but too plain. */
    val state = IntArray(N)
    private val start = yaw0
    var time = 0f; private set
    var walked = 0f; private set
    var at = 0; private set
    var ended = false; private set
    var recognised = false

    private fun part(yaw: Float): Int { val a = wrapPi(yaw - start) / (2 * Math.PI.toFloat()); return Math.floorMod(Math.round(a * N), N) }

    /** [marks]: what is known, x y z each, in the coordinates of [pos]. [calm]: this picture was good for learning. */
    fun step(dt: Float, pos: V3, yaw: Float, calm: Boolean, marks: FloatArray) {
        if (ended) return
        time += dt; at = part(yaw); val d = pos - from; walked = maxOf(walked, kotlin.math.hypot(d.x, d.z))
        found.fill(0)
        for (i in 0 until marks.size / 3) { val x = marks[3 * i] - pos.x; val z = marks[3 * i + 2] - pos.z; if (x * x + z * z < 49f) found[part(atan2(-x, -z))]++ }
        if (calm) for (k in -1..1) look[Math.floorMod(at + k, N)] += dt * (if (k == 0) 1f else 0.35f)
        for (i in 0 until N) state[i] = if (found[i] >= ENOUGH) 1 else if (look[i] >= LOOK) 2 else 0
        val done = state.count { it != 0 }
        if (recognised || done >= N - 1 && time > 6f || time > LONG && done >= N / 2 || time > LONG * 1.6f) ended = true
    }
    /** 0..1 */
    fun part(): Float { var s = 0f; for (i in 0 until N) s += if (state[i] != 0) 1f else maxOf(minOf(1f, found[i] / ENOUGH.toFloat()), minOf(1f, look[i] / LOOK)); return s / N }
    val known: Int get() = state.count { it == 1 }
    val plain: Int get() = state.count { it == 2 }

    private fun line(): String = when {
        time < 5f -> "Look around the room slowly"
        walked < 0.35f && time > 8f -> "Now take a few steps to the side"
        state[at] != 0 && state[Math.floorMod(at + 1, N)] == 0 && state[Math.floorMod(at - 1, N)] != 0 -> "Good. Turn left"
        state[at] != 0 && state[Math.floorMod(at - 1, N)] == 0 -> "Good. Turn right"
        state[at] == 2 -> "Plain wall here. A poster would help"
        else -> "Slowly. Floor and furniture too"
    }

    fun paint(c: Canvas) {
        Ui.rr(c, RectF(0f, 0f, W.toFloat(), H.toFloat()), 60f, 0xE6141A20.toInt())
        val x = 116f; val y = H / 2f; val r = 74f
        Ui.line.strokeWidth = 17f
        val cap = Ui.line.strokeCap; Ui.line.strokeCap = Paint.Cap.BUTT
        for (i in 0 until N) {
            // the direction you look in is always at the top; left is left
            Ui.line.color = when (state[i]) { 1 -> 0xFF4ADE80.toInt(); 2 -> 0xFFE0A63A.toInt(); else -> Ui.mix(0xFF3A4652.toInt(), 0xFF6FA8FF.toInt(), maxOf(minOf(1f, found[i] / ENOUGH.toFloat()), minOf(1f, look[i] / LOOK))) }
            val a = -(i - at) * 360f / N - 90f
            c.drawArc(x - r, y - r, x + r, y + r, a - 13f, 26f, false, Ui.line)
        }
        Ui.line.strokeCap = cap
        Ui.fill.color = Ui.INK; val p = android.graphics.Path().apply { moveTo(x, y - r - 6 + 30); lineTo(x - 13, y - r + 48); lineTo(x + 13, y - r + 48); close() }; c.drawPath(p, Ui.fill)
        Ui.center(c, "${(part() * 100).toInt()}%", x, y + 8, 44f)
        Ui.left(c, line(), 224f, 76f, 50f); Ui.left(c, "The dots show what I remember. Fist = skip", 224f, 140f, 33f, Ui.MUTED)
    }

    private val W get() = PIC_W; private val H get() = PIC_H
}
const val PIC_W = 1100
const val PIC_H = 214
