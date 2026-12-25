package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** Walking, standing and waving, as the motion sensor feels it. */
class StepsTest {
    /** [f] steps a second, [a] up and down. The phone hangs a little askew. */
    private fun run(s: Steps, sec: Float, f: Float, a: Float, from: Float = 0f, seed: Int = 1): Float {
        val r = Random(seed.toLong()); var t = 0f
        val g = V3(9.6f, 1.2f, 1.5f).norm()
        while (t < sec) {
            val p = 2 * PI.toFloat() * f * t
            val v = if (f > 0) a / 2 * (sin(p) + .35f * sin(2 * p + .6f)) else 0f
            val x = g * (9.81f + v)
            s.feed(x.x + r.nextGaussian().toFloat() * .12f, x.y + r.nextGaussian().toFloat() * .12f + (if (f > 0) .5f * sin(p / 2) else 0f), x.z + r.nextGaussian().toFloat() * .12f, ((from + t) * 1e9f).toLong() + 1)
            t += .0083f
        }
        return from + sec
    }

    @Test fun countsSteps() {
        for ((f, a) in listOf(1.4f to 2f, 1.8f to 3f, 2f to 5f)) {
            val s = Steps(); val t = run(s, 1f, 0f, 0f); run(s, 6f, f, a, t)
            assertTrue("$f a second, $a: ${s.count} of ${6 * f}", abs(s.count - 6 * f) <= 2f)
        }
    }
    @Test fun standingAndWavingIsNoWalk() {
        val s = Steps(); var t = run(s, 5f, 0f, 0f); t = run(s, 5f, .5f, 1.6f, t); t = run(s, 4f, 1.6f, .5f, t); run(s, 4f, 6f, 2f, t)
        assertTrue("${s.count}", s.count <= 2)
    }
    @Test fun learnsYourSteps() {
        val s = Steps(); var t = run(s, 1f, 0f, 0f)
        for (i in 0 until 12) { val w = s.way; t = run(s, 3f, 1.7f, 3f, t); s.learn((s.way - w) * 0.45f / ((s.way - w) / 5.1f).coerceAtLeast(.01f) * 1f, s.way - w); t = run(s, 1.5f, 0f, 0f, t) }
        val w = s.way; val n = s.count; run(s, 3f, 1.7f, 3f, t); assertTrue("${(s.way - w) / (s.count - n)}", abs((s.way - w) / (s.count - n) - .45f) < .06f)
    }
    @Test fun walkGoesWhereYouLook() {
        val s = Steps(); val w = Walk(s); w.start(null); val t = run(s, 1f, 0f, 0f); run(s, 3f, 1.8f, 3f, t)
        var p = V3(); for (i in 0..400) p = p + w.move((i * 16_600_000L) + 1, 1.57f, 0f)
        assertTrue("$p of ${s.way}", abs(p.x + s.way) < .02f && abs(p.z) < .02f)
    }
}
