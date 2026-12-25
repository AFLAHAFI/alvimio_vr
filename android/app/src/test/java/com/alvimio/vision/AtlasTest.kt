package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** A drawn room: the app looks around in it once and must then know where it is. */
class AtlasTest {
    private fun hash(x: Int, y: Int, s: Int): Float { var h = x * 374761393 + y * 668265263 + s * 1442695041; h = (h xor (h ushr 13)) * 1274126177; return ((h xor (h ushr 16)) and 0xffff) / 65535f }
    private fun noise(x: Float, y: Float, s: Int): Float { val i = floor(x).toInt(); val j = floor(y).toInt(); val f = x - i; val g = y - j; val a = f * f * (3 - 2 * f); val b = g * g * (3 - 2 * g); return (hash(i, j, s) * (1 - a) + hash(i + 1, j, s) * a) * (1 - b) + (hash(i, j + 1, s) * (1 - a) + hash(i + 1, j + 1, s) * a) * b }
    /** Tiles that all look the same on the floor, one plain wall, and walls with things on them. */
    private fun look(k: Int, a: Float, b: Float): Float {
        if (k == 2) { val u = a / .6f; val v = b / .6f; val l = min(abs(u - round(u)), abs(v - round(v))); return 150 + 6 * noise(a * 3, b * 3, 9) - (if (l < .012f) 45f else 0f) }
        if (k == 4) return 170 + 2 * noise(a * 2, b * 2, 4)
        val big = noise(a * 1.6f, b * 1.6f, k * 7); return 125 + (if (big > .45f) 120 * (noise(a * 9, b * 9, k * 7 + 1) - .5f) else 4 * noise(a * 7, b * 7, 3))
    }
    private val tx = .62f; private val ty = .465f
    private fun cast(c: V3, d: V3, w: IntArray): V3 {
        var t = 1e9f; var k = 0
        fun hit(n: Float, o: Float, lo: Float, hi: Float, a: Int, b: Int) { val l = if (n > 0) (hi - o) / n else if (n < 0) (lo - o) / n else 1e9f; if (l < t) { t = l; k = if (n > 0) b else a } }
        hit(d.x, c.x, -2.2f, 2.2f, 1, 4); hit(d.y, c.y, -1.4f, 1.3f, 2, 4); hit(d.z, c.z, -2.6f, 2.6f, 3, 5)
        w[0] = k; return c + d * t
    }
    private fun ray(q: Quat, u: Float, v: Float) = q.rot(V3((u - 160) / 160f * tx, -(v - 120) / 120f * ty, -1f))
    private fun render(c: V3, q: Quat, rnd: Random, light: Float = 1f): ByteArray {
        val o = ByteArray(320 * 240); val w = IntArray(1)
        for (j in 0 until 240) for (i in 0 until 320) { val p = cast(c, ray(q, i + .5f, j + .5f), w); val v = when (w[0]) { 1 -> look(1, p.z, p.y); 2 -> look(2, p.x, p.z); 4 -> look(4, p.z, p.y + p.x); else -> look(w[0], p.x, p.y) }; o[j * 320 + i] = (v * light + rnd.nextGaussian().toFloat() * 2.5f).coerceIn(0f, 255f).toInt().toByte() }
        return o
    }
    private fun dir(yaw: Float, pitch: Float) = Quat.axis(V3(0f, 1f, 0f), yaw) * Quat.axis(V3(1f, 0f, 0f), pitch)
    private val none = emptyList<FloatArray>()

    private val fx = 160 / tx; private val fy = 120 / ty
    private fun see(m: Atlas, at: V3, q: Quat, rnd: Random, light: Float = 1f, tilt: Quat = q) { m.picture(render(at, q, rnd, light), 320, 240, 320, fx, fy, 160f, 120f); m.look(tilt, none) }

    /** Turns around twice at two places, as in the room scan. [cloud]: ARCore's measured points are there too. */
    private fun learnt(rnd: Random, cloud: Boolean): Atlas {
        val m = Atlas()
        for (at in listOf(V3(0f, 0f, 0f), V3(.45f, .03f, -.35f), V3(.1f, 0f, -.6f))) for (s in 0 until 15) {
            val q = dir(s * .42f, if (s % 2 == 0) -.35f else -.1f); see(m, at, q, rnd)
            val n = if (cloud) 150 else 0; val pts = FloatArray(3 * n); val w = IntArray(1)
            for (i in 0 until n) { val d = ray(q, 15 + rnd.nextFloat() * 290, 15 + rnd.nextFloat() * 210); val p = at + (cast(at, d, w) - at) * (1 + rnd.nextGaussian().toFloat() * .02f); pts[3 * i] = p.x; pts[3 * i + 1] = p.y; pts[3 * i + 2] = p.z }
            m.learn(at, q, 1L + s, pts, n)
        }
        return m
    }

    private fun count(m: Atlas, rnd: Random, near: Float, any: Boolean, turn: Quat = Quat.ID, by: V3 = V3()): Triple<Int, Int, Float> {
        var right = 0; var wrong = 0; var worst = 0f
        for (i in 0 until 40) {
            val at = V3((rnd.nextFloat() - .3f) * 1f, (rnd.nextFloat() - .5f) * .3f, (rnd.nextFloat() - .7f) * 1f); val q = dir(rnd.nextFloat() * 6.28f, -.45f + rnd.nextFloat() * .45f)
            val g = (Quat.axis(V3(.3f, 1f, .2f), .02f * rnd.nextGaussian().toFloat()) * (if (any) Quat.axis(UP, rnd.nextFloat() * 6f) else turn) * q).norm() // the motion sensors are a little off
            see(m, at, q, rnd, .8f, g)
            val f = m.find(if (near > 0f) turn.rot(at) + by + V3((rnd.nextFloat() - .5f) * .8f, 0f, (rnd.nextFloat() - .5f) * .8f) else V3(9f, 9f, 9f), g, near, any) ?: continue
            val e = (f.pos - (turn.rot(at) + by)).len; worst = max(worst, e); if (e < .12f) right++ else wrong++
        }
        return Triple(right, wrong, worst)
    }

    @Test fun findsItsPlaceAgain() {
        for (cloud in listOf(true, false)) {
            val rnd = Random(4); val m = learnt(rnd, cloud)
            val a = count(m, rnd, .6f, false); val b = count(m, rnd, 0f, false); val c = count(m, rnd, 0f, true)
            println("  measured points $cloud: ${m.size} marks, near $a, anywhere $b, any direction $c")
            assertTrue("$a $b $c", a.first > 24 && b.first > 20 && c.first > 16 && a.second + b.second <= 1 && c.second <= 4 && maxOf(a.third, b.third, c.third) < .35f)
        }
    }

    @Test fun theRoomIsKnownNextTime() {
        val rnd = Random(8); val m = learnt(rnd, true); val b = m.save(); val o = Atlas(); assertTrue("load", o.load(b)); assertTrue("size ${o.size} of ${m.size}", o.size > m.size * .8f)
        o.move(1.1f, V3(2f, .1f, -1f)); val n = count(o, rnd, 0f, true, Quat.axis(UP, 1.1f), V3(2f, .1f, -1f)); println("  next time $n, ${b.size / 1024} KB"); assertTrue("$n", n.first > 14 && n.second <= 1)
        assertTrue("rubbish", !Atlas().load(ByteArray(40) { 7 }))
    }

    @Test fun aPlainWallSaysNothing() {
        val rnd = Random(5); val m = learnt(rnd, true)
        for (i in 0 until 6) { val at = V3(1.2f, 0f, 0f); val q = dir(-1.57f + .1f * i, 0f); see(m, at, q, rnd); assertTrue("found $i", m.find(at, q, .6f) == null && m.find(at, q, 0f) == null) }
    }

    @Test fun anotherRoomIsNotThisRoom() {
        val rnd = Random(6); val m = learnt(rnd, true); var n = 0
        for (i in 0 until 40) { val o = ByteArray(320 * 240) { k -> (125 + 120 * (noise(k % 320 * .06f + i * 40, k / 320 * .06f, 91) - .5f)).toInt().toByte() }
            m.picture(o, 320, 240, 320, fx, fy, 160f, 120f); m.look(dir(i * .3f, -.2f), none); if (m.find(V3(), dir(i * .3f, -.2f), .6f) != null || m.find(V3(), dir(i * .3f, -.2f), 0f, true) != null) n++ }
        assertTrue("found $n times", n == 0)
    }

    @Test fun wrongLearningIsForgotten() { val m = learnt(Random(7), true); val n = m.size; m.forgetSince(5L); assertTrue("${m.size} of $n", m.size in 1 until n); m.forgetSince(0L); assertTrue("${m.size}", m.size == 0) }

    /** Scan the room, then walk while ARCore gets lost, leaps and slides: the whole chain as on the phone. */
    @Test fun scanThenWalk() {
        val rnd = Random(12); val room = RoomMind(WalkLog()); val k = Place(); var slip = V3(); var turn = 0f; var worst = 0f; var end = 0f; var next = 0f
        val answers = ArrayDeque<Pair<Long, () -> Unit>>(); val cloud = FloatArray(3 * 120); val w = IntArray(1); var lostOn = false
        fun up(t: Float, a: Float, b: Float): Float { val x = ((t - a) / (b - a)).coerceIn(0f, 1f); return x * x * (3 - 2 * x) }
        for (f in 0 until 30 * 46) {
            val t = f / 30f; val ns = (f + 1) * 33_333_333L
            val at = if (t < 24f) V3(.45f * sin(t * .5f), 0f, -.35f + .35f * cos(t * .5f)) else V3(.45f * sin(12f) * (1 - up(t, 24f, 26f)) + .5f * (up(t, 28f, 30f) - up(t, 34f, 36f)), 0f, (-.35f + .35f * cos(12f)) * (1 - up(t, 24f, 26f)) - .9f * (up(t, 26f, 28f) - up(t, 36f, 38f)))
            val q = if (t < 24f) dir(t * .3f, -.25f + .15f * sin(t)) else dir(7.2f + 1.5f * sin((t - 24f) * .4f), -.25f)
            val g = (Quat.axis(UP, .0005f * t) * q).norm()
            val lost = t in 29f..31f; if (!lost && lostOn) { slip = slip + V3(.7f, .1f, -.5f); turn += .1f }; lostOn = lost
            if (t in 33f..33.3f) slip = slip + V3(.4f, -.3f, 1.2f) * .1f; if (t in 40f..41.5f) slip = slip + V3(-.5f, 0f, .6f) * (1 / 30f)
            while (answers.isNotEmpty() && answers.first().first <= ns) answers.removeFirst().second()
            val r = Quat.axis(UP, turn)
            if (lost) k.lost(ns, k.lostView(g), g, V3()) else { k.frame(ns, r.rot(at) + slip, (r * q).norm(), null, null, g, Still.Says.UNSURE, 0L, ns, .3f, 1f, 0f, .05f, false, room.usable); k.view(k.shown(), g) }
            if (t >= next) {
                val doubt = lost || k.doubt(ns); next = t + (if (doubt) .1f else .3f)
                val p0 = k.here(); val q0 = k.shown(); val v = k.version; val y = render(at, q, rnd); room.atlas.picture(y, 320, 240, 320, fx, fy, 160f, 120f)
                val turn0 = (q0 * q.inv()).norm()
                for (i in 0 until 120) { val d = ray(q, 15 + rnd.nextFloat() * 290, 15 + rnd.nextFloat() * 210); val p = p0 + turn0.rot(cast(at, d, w) - at) * (1 + rnd.nextGaussian().toFloat() * .03f); cloud[3 * i] = p.x; cloud[3 * i + 1] = p.y; cloud[3 * i + 2] = p.z }
                room.work(p0, q0, ns, none, doubt, !lost && k.sure(ns, room.usable), t < 24f, cloud, if (t % 2f < 1f) 120 else 0)?.let { x -> answers.addLast(ns + 80_000_000L to { k.fix(ns + 80_000_000L, x.pos, x.q, p0, q0, v, x.n >= 24 && x.sigma < .04f && x.error < 2f, x.sigma) }) }
            }
            if (t < .1f) { k.pos.set(k.pos) }
            // our world starts at the first picture
            val e = (Quat.axis(UP, 0f).rot(k.pos) - at + V3(0f, 0f, 0f)).len
            if (t > 24f) { worst = max(worst, e); end = e }
        }
        println("  scan and walk: ${room.atlas.size} marks, worst %.2f m, end %.2f m, put right ${k.fixes} times".format(worst, end))
        assertTrue("worst $worst end $end", room.atlas.size > 300 && worst < .65f && end < .1f)
    }
}
