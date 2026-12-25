package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** ARCore that drifts, leaps and gets lost in a drawn room: the window must stay where it is. */
class PlaceTest {
    private fun hash(x: Int, y: Int, s: Int): Float { var h = x * 374761393 + y * 668265263 + s * 1442695041; h = (h xor (h ushr 13)) * 1274126177; return ((h xor (h ushr 16)) and 0xffff) / 65535f }
    private fun noise(x: Float, y: Float, s: Int): Float { val i = floor(x).toInt(); val j = floor(y).toInt(); val f = x - i; val g = y - j; val a = f * f * (3 - 2 * f); val b = g * g * (3 - 2 * g); return (hash(i, j, s) * (1 - a) + hash(i + 1, j, s) * a) * (1 - b) + (hash(i, j + 1, s) * (1 - a) + hash(i + 1, j + 1, s) * a) * b }
    /** Tiles with thin dark lines on the floor, plain walls with a few things on them. */
    private fun look(k: Int, a: Float, b: Float): Float {
        if (k == 2) { val u = a / .6f; val v = b / .6f; val l = min(abs(u - round(u)), abs(v - round(v))); return 150 + 14 * noise(a * 3, b * 3, 9) - (if (l < .012f) 45f else 0f) }
        val big = noise(a * 1.1f, b * 1.1f, k * 7); return 125 + (if (big > .55f) 110 * (noise(a * 7, b * 7, k * 7 + 1) - .5f) else 4 * noise(a * 7, b * 7, 3))
    }
    private val tx = .62f; private val ty = .465f
    private fun render(c: V3, q: Quat, out: ByteArray, rnd: Random, hand: FloatArray?) {
        for (j in 0 until 120) for (i in 0 until 160) {
            val d = q.rot(V3((i + .5f - 80) / 80f * tx, -(j + .5f - 60) / 60f * ty, -1f)); var t = 1e9f; var k = 0
            fun hit(n: Float, o: Float, lo: Float, hi: Float, w: Int) { val l = if (n > 0) (hi - o) / n else if (n < 0) (lo - o) / n else 1e9f; if (l < t) { t = l; k = w } }
            hit(d.x, c.x, -2.2f, 2.2f, 1); hit(d.y, c.y, -1.4f, 1.3f, 2); hit(d.z, c.z, -2.6f, 2.6f, 3)
            val p = c + d * t; var v = when (k) { 1 -> look(1, p.z, p.y); 2 -> look(2, p.x, p.z); else -> look(3, p.x, p.y) }
            if (hand != null) { val hx = (i - hand[0]) / 22; val hy = (j - hand[1]) / 27; if (hx * hx + hy * hy < 1) v = 150 + 40 * noise(hx * 4, hy * 4, 77) }
            out[j * 160 + i] = (v + rnd.nextGaussian().toFloat() * 2f).coerceIn(0f, 255f).toInt().toByte()
        }
    }

    private class Out(val most: Float, val end: Float, val held: Float)

    /** [ar]: what ARCore says instead of the true place. [mark]: ARCore's correction of its marker. Returns metres that the window is off. */
    private fun run(sec: Float, at: (Float) -> V3, dir: (Float) -> Quat, ar: (Float, V3) -> V3, seen: (Float) -> Boolean = { true }, hand: Boolean = false, from: Float = 0f, drop: (Float) -> Boolean = { false }): Out {
        val rnd = Random(3); val b = ByteArray(160 * 120); val s = Still(); val k = Place(); var most = 0f; var e = 0f; var held = 0; var n = 0
        for (f in 0 until (sec * 30).toInt()) {
            val t = f / 30f; if (drop(t)) continue; val p = at(t); val q = dir(t); val ns = (f + 1) * 33_333_333L
            val h = if (hand) floatArrayOf(80 + 45 * sin(t * 2.2f), 65 + 20 * cos(t * 1.7f)) else null
            if (f % 2 == 0) {
                render(p, q, b, rnd, h); s.picture(b, 160, 120, 160)
                s.ignore(if (h == null) emptyList() else listOf(floatArrayOf((h[0] - 23) / 160, (h[1] - 28) / 120, (h[0] + 23) / 160, (h[1] + 28) / 120)))
                val g = (Quat.axis(V3(.3f, 1f, .1f), .0006f * t + .001f * sin(t * 5)) * q).norm()
                s.look(g, ar(t, p), 80 / tx, 60 / ty, 80f, 60f, ns)
            }
            if (!seen(t)) { k.lost(ns, q, q, V3()); continue }
            k.frame(ns, ar(t, p), q, V3(), Quat.ID, q, s.says, s.fromNs, s.goodNs, s.error, s.claim, s.way, if (hand) .15f else 0f)
            if (f == 0) k.mark(V3(), Quat.ID)
            if (t > from) { e = (k.pos - p).len; most = max(most, e); n++; if (k.holding) held++ }
        }
        return Out(most, e, held.toFloat() / max(1, n))
    }
    private fun up(t: Float, a: Float, b: Float): Float { val k = ((t - a) / (b - a)).coerceIn(0f, 1f); return k * k * (3 - 2 * k) }
    private val shake = { t: Float -> Quat.axis(V3(1f, 0f, 0f), -.45f) * Quat.axis(V3(0f, 1f, 0f), .02f * sin(t * 1.3f)) }

    @Test fun slidingAwayWhileStandingIsStopped() {
        for (h in listOf(false, true)) {
            val o = run(6f, { t -> V3(.002f * sin(t * 2), 0f, 0f) }, shake, { t, p -> p + V3(.1f, .1f, .9f) * max(0f, t - 1.5f) * .6f }, hand = h)
            assertTrue("hand=$h off by ${o.most}, held ${o.held}", o.most < .05f)
        }
    }
    @Test fun comesBackAfterACorrection() { // slides away, then ARCore corrects itself at once
        val o = run(6f, { V3() }, shake, { t, p -> if (t in 1.5f..3.5f) p + V3(0f, 0f, .8f) * (t - 1.5f) else p })
        assertTrue("off by ${o.most} ${o.end}", o.most < .06f && o.end < .02f)
    }
    @Test fun aRealWalkIsFollowed() {
        val w = { t: Float -> V3(.7f * (up(t, 1f, 2.6f) - up(t, 3.4f, 5f)), 0f, -.9f * (up(t, 1.4f, 3f) - up(t, 3.6f, 5.4f))) }
        val o = run(7f, w, { t -> Quat.axis(V3(0f, 1f, 0f), .5f * up(t, 1f, 3f)) * shake(t) }, { _, p -> p })
        assertTrue("off by ${o.most} ${o.end} held ${o.held}", o.most < .06f && o.end < .02f)
    }
    @Test fun lostWhileWalkingThenFound() { // the camera sees nothing for a second while you walk a metre
        val o = run(6f, { t -> V3(up(t, 1.5f, 3f), 0f, 0f) }, shake, { _, p -> p }, seen = { it !in 1.6f..2.8f }, from = 4f)
        assertTrue("off by ${o.most}", o.most < .03f)
    }
    @Test fun wrongWhileWalkingThenCorrected() { // the old mistake: the correction was thrown away
        val o = run(7f, { t -> V3(up(t, 1f, 3f), 0f, 0f) }, shake, { t, p -> if (t in 1f..3.2f) p + V3(0f, .2f, 1.2f) * up(t, 1f, 3f) else p }, from = 4f)
        assertTrue("off by ${o.most}", o.most < .03f)
    }
    @Test fun aLeapBecauseOfAHandDoesNotCount() {
        val o = run(6f, { V3() }, shake, { t, p -> if (t > 2.5f) p + V3(.3f, 0f, -.5f) else p }, hand = true)
        assertTrue("off by ${o.most}", o.most < .05f)
    }
    @Test fun slowSwayingAddsNothing() {
        val o = run(12f, { t -> V3(.03f * sin(t * 1.1f), .01f * sin(t * .7f), .03f * sin(t * .8f)) }, shake, { _, p -> p })
        assertTrue("off by ${o.most}", o.most < .05f)
    }
    @Test fun aSlowWalkIsFollowedToo() {
        for ((v, d) in listOf(.05f to V3(1f, 0f, 0f), .12f to V3(.3f, 0f, -1f), .12f to V3(1f, 0f, 0f), .25f to V3(0f, 0f, -1f), .25f to V3(.7f, .2f, .7f))) {
            val o = run(6f, { t -> d.norm() * (v * (t - 1f).coerceIn(0f, 4f)) }, shake, { _, p -> p })
            assertTrue("$v m/s off by ${o.most} ${o.end}", o.most < .06f && o.end < .045f)
        }
    }
    @Test fun slowSlidingWithARestlessHandIsStopped() { // like the round menu on the first phone: it crept away at 10 cm a second
        val sway = { t: Float -> V3(.012f * sin(t * 1.7f), .006f * sin(t * 1.1f), .01f * sin(t * 1.3f)) }
        val o = run(10f, sway, shake, { t, p -> p + V3(-.07f, .06f, .05f) * max(0f, t - 1f) }, hand = true)
        assertTrue("off by ${o.most} ${o.end}, held ${o.held}", o.most < .12f)
    }
    @Test fun aSlowPhoneWithHitchesStopsSlidingToo() { // few pictures, and now and then none for most of a second
        val o = run(8f, { V3() }, shake, { t, p -> p + V3(.5f, 0f, .4f) * (t - 2f).coerceIn(0f, 2f) * (if (t > 6f) 0f else 1f) }, drop = { t -> (t * 30).roundToInt() % 4 != 0 || t % 1.7f > 1f })
        assertTrue("off by ${o.most} ${o.end}", o.most < .06f && o.end < .02f)
    }

    /** Walks 3 m away and back while ARCore sees nothing for some of the time. ARCore's world is moved by [slip] afterwards and does not say so. */
    private fun lostWalk(slip: V3, turnBy: Float, marker: Boolean, steps: Float, memory: Boolean): Out {
        val k = Place(); var most = 0f; var e = 0f; var last = V3(); var cut = false
        val at = { t: Float -> V3(0f, 0f, -3f * (up(t, 1f, 4f) - up(t, 6f, 9f))) }
        val dir = { t: Float -> Quat.axis(V3(0f, 1f, 0f), 3f * (up(t, 4.2f, 5.6f)) + .02f * sin(t)) }
        for (f in 0 until 390) {
            val t = f / 30f; val ns = (f + 1) * 33_333_333L; val p = at(t); val q = dir(t)
            val g = Quat.axis(V3(0f, 1f, 0f), .0004f * t) * q
            if (t in 2f..3.6f || t in 7f..8f) { cut = true; k.lost(ns, k.lostView(g), g, (p - last) * steps) }
            else {
                val s = if (cut) slip else V3(); val r = Quat.axis(V3(0f, 1f, 0f), if (cut) turnBy else 0f)
                k.frame(ns, r.rot(p) + s, r * q, if (marker || !cut) V3() else null, if (marker || !cut) Quat.ID else null, g, if (t < 1f || t > 9.2f) Still.Says.STILL else Still.Says.MOVES, 0L, ns, .1f, 0f, 0f, 0f)
                if (f == 0) k.mark(V3(), Quat.ID)
                k.view(k.q, g)
            }
            // a known place is recognised now and then
            if (memory && t > 3.2f && f % 12 == 0) { val h = k.here(); val a = k.shown(); k.fix(ns, p + V3(.01f * sin(t * 9), 0f, .01f * cos(t * 7)), q, h, a, k.version, true) }
            last = p
            if (t > 9.5f) { e = (k.pos - p).len + abs(wrapPi(yawOf(k.q) - yawOf(q))); most = max(most, e) }
        }
        return Out(most, e, 0f)
    }
    private fun yawOf(q: Quat): Float { val f = q.rot(V3(0f, 0f, -1f)); return atan2(-f.x, -f.z) }

    @Test fun lostOnAWalkStepsHelp() {
        val without = lostWalk(V3(0f, 0f, 1.6f), .2f, false, 0f, false); val with = lostWalk(V3(0f, 0f, 1.6f), .2f, false, .85f, false)
        println("  no steps ${without.most}, steps ${with.most}")
        assertTrue("steps ${with.most}", with.most < .5f)
    }
    @Test fun knownPlacePutsItRight() {
        for (m in listOf(false, true)) for (s in listOf(0f, .8f)) { val o = lostWalk(V3(.4f, 0f, 1.6f), .3f, m, s, true); assertTrue("marker $m steps $s: ${o.most} ${o.end}", o.most < .08f) }
    }
    @Test fun rightArcoreIsTrusted() { val o = lostWalk(V3(), 0f, true, .7f, false); assertTrue("${o.most}", o.most < .03f) }

    /** With a map of the room, ARCore's leaps and slides are not believed; the map decides. Measured on the first phone: 1.3 m in 0.3 s while standing. */
    @Test fun theMapJudgesArcore() {
        for (real in listOf(false, true)) for (sec in listOf(.03f, .4f, 1.5f)) { // was ARCore right after all?
            val k = Place(); var slip = V3(); val way = V3(.4f, -.2f, 1.2f); var e = 0f; var most = 0f; var next = 0f
            for (f in 0 until 240) {
                val t = f / 30f; val ns = (f + 1) * 33_333_333L; val q = Quat.axis(UP, .1f * sin(t)); slip = way * ((t - 3f) / sec).coerceIn(0f, 1f)
                k.frame(ns, slip, q, V3(), Quat.ID, q, Still.Says.UNSURE, 0L, ns, .3f, 1f, 0f, .2f, true, true); if (f == 0) k.mark(V3(), Quat.ID); k.view(k.q, q)
                val truth = if (real) slip else V3()
                if (t > next) { next = t + (if (k.doubt(ns)) .1f else .3f); k.fix(ns, truth + V3(.01f, 0f, .02f * sin(t * 9)), q, k.here(), k.shown(), k.version, true) }
                if (!real) most = max(most, (k.pos - truth).len); e = (k.pos - truth).len
            }
            assertTrue("right=$real in $sec s: at most $most, at the end $e", most < .4f && e < .06f)
        }
    }
}
