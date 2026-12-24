package com.alvimio.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SteadyTest {
    private val up = V3(0f, 0f, 1f)

    /** A phone held at a slant. [y] is where it really looks, [lie] is what the sensor adds by mistake. */
    private class Phone(slant: Float) {
        val hold = Quat.axis(V3(1f, 0f, 0f), slant) * Quat.axis(V3(0f, 0f, 1f), 0.3f)
        val s = Steady(); var t = 0L; var y = 0f; var lie = 0f; var out = 0f
        fun run(sec: Float, speed: Float, slide: Float = 0f) {
            for (i in 0 until (sec * 120).toInt()) {
                t += 8_333_333L; y += speed / 120; lie += slide / 120
                val raw = Quat.axis(V3(0f, 0f, 1f), y + lie) * hold
                val w = raw.inv().rot(V3(0f, 0f, speed)) // the same turn, seen from the phone's own axes
                s.gyro(w.x, w.y, w.z, t)
                val r = s.turn(raw, t) * hold.inv(); out = wrapPi(2 * kotlin.math.atan2(r.z, r.w))
            }
        }
        fun off() = abs(wrapPi(out - y))
    }

    @Test fun realTurnsPassAndFalseOnesAreUndone() {
        for (slant in listOf(1.4f, 0.9f, 2f)) {
            val p = Phone(slant)
            p.run(1f, 0.5f); p.run(0.3f, 9f); p.run(1f, -3f)
            assertEquals(0, p.s.fixes); assertTrue("real turns, off by ${p.off()}", p.off() < 0.01f)
            p.lie += 1.34f; p.run(0.5f, 0f)
            assertEquals(1, p.s.fixes); assertTrue("jump, off by ${p.off()}", p.off() < 0.02f)
            p.run(5f, 0.4f); assertTrue("after it, off by ${p.off()}", p.off() < 0.03f)
            p.run(1.2f, 0f, 0.75f); p.run(0.5f, 0f); assertTrue("slide, off by ${p.off()}", p.off() < 0.03f)
            p.run(5f, 0.4f); val a = p.out
            p.s.resume = true; p.lie -= 2f; p.run(0.05f, 0f); assertTrue("pause moved it by ${p.out - a}", abs(wrapPi(p.out - a)) < 0.03f)
        }
    }

    private var last = V3(); private var lastQ = Quat.ID

    /** ARCore locks on after the windows were placed; then you walk. A window must stay at its spot in the room. */
    @Test fun windowsStayWhereTheyAreWhenArStartsLateAndYouWalk() {
        val eye = Eye().apply { aspect = 20f / 9; M4.perspective(proj, 0.62f, 0.279f, Eye.NEAR, Eye.FAR) }
        val y = V3(0f, 1f, 0f)
        eye.q = Quat.axis(y, -1.56f) * Quat.axis(V3(1f, 0f, 0f), -0.1f); eye.update()
        val win = eye.pos + eye.f * 1.25f
        // ARCore has its own north: it says we look along 0.4 rad and stand somewhere else
        val tilt = Quat.axis(V3(1f, 0f, 0f), -0.1f); val at = V3(0.3f, 0.1f, -0.2f); val q0 = Quat.axis(y, 0.4f) * tilt
        val j = Place(); j.pos.set(eye.pos); j.begin(eye.q); var n = 0L
        fun look(p: V3, q: Quat): FloatArray { // the phone moves there within a second
            val p0 = if (n == 0L) p else last; val qs = if (n == 0L) q else lastQ
            for (i in 1..30) j.frame(++n * 33_333_333L, p0.lerp(p, i / 30f), Quat.slerp(qs, q, i / 30f), null, null, null, Still.Says.MOVES, 0L, 0L, 9f, 1f, 0f, 0f)
            last = p; lastQ = q; eye.pos.set(j.pos); eye.q = j.q; eye.update(); return eye.project(win)!!
        }
        val a = look(at, q0)
        assertEquals(0f, a[0], 0.01f); assertEquals(0f, a[1], 0.01f)
        val real = at + q0.rot(V3(0f, 0f, -1f)) * 1.25f // the same spot, in ARCore's world
        for ((dx, dz, turn) in listOf(Triple(0.4f, 0f, 0.2f), Triple(0f, -0.5f, -0.1f), Triple(-0.3f, 0.6f, 0f))) {
            val p = at + V3(dx, 0f, dz); val q = Quat.axis(y, 0.4f + turn) * tilt
            val s = look(p, q); val c = q.inv().rot(real - p) // seen by ARCore's camera: x right, y up, -z forward
            assertEquals(eye.proj[0] * c.x / -c.z, s[0], 0.01f); assertEquals(eye.proj[5] * c.y / -c.z, s[1], 0.01f)
        }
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
