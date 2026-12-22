package com.alvimio.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SteadyTest {
    private val up = V3(0f, 0f, 1f)
    private val hold = Quat.axis(V3(1f, 0f, 0f), 1.4f)
    private fun yaw(q: Quat): Float { val r = q * hold.inv(); return 2 * kotlin.math.atan2(r.z, r.w) }

    @Test fun realTurnsPassAndFalseJumpsAreUndone() {
        val s = Steady(); var t = 0L; var y = 0f; var jump = 0f; var out = 0f
        fun run(sec: Float, speed: Float) { for (i in 0 until (sec * 120).toInt()) { t += 8_333_333L; y += speed / 120; s.gyro(0f, speed, 0f, t); out = yaw(s.turn(Quat.axis(up, y + jump) * hold)) } }
        run(1f, 0.5f); run(0.2f, 9f); assertEquals(0, s.fixes); assertEquals(y, out, 0.01f)
        val a = out; jump = 1.34f; run(0.5f, 0f)
        assertEquals(1, s.fixes); assertTrue("jump of ${out - a}", abs(out - a) < 0.02f)
        run(0.5f, 1f); assertEquals(a + 0.5f, out, 0.03f)
        s.resume = true; jump = -2f; run(0.1f, 0f); assertEquals(a + 0.5f, out, 0.03f)
    }

    @Test fun aFistIsNotAPinch() {
        val eye = Eye().apply { aspect = 20f / 9; M4.perspective(proj, 0.62f, 0.279f, Eye.NEAR, Eye.FAR); update() }
        for ((p, want) in listOf(SimHand.Pose.FIST to false, SimHand.Pose.PINCH to true)) {
            val h = HandSet(); val sim = SimHand(1); sim.pose(p)
            for (i in 1..5) h.feed(listOf(sim.raw(0f, 0f, .45f, eye)), i * 33_000_000L, eye)
            val x = h.hands.first { it.valid }
            assertEquals("$p pinch, palm=${x.inPalm}", want, x.pinch); assertEquals("$p fist", !want, x.fist)
        }
    }
}
