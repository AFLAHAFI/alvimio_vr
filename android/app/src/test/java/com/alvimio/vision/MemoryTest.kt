package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** A drawn room: the app looks around in it once and must then know where it is. */
class MemoryTest {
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

    private fun learnt(rnd: Random): Memory {
        val m = Memory()
        for (s in 0 until 14) for (at in listOf(V3(0f, 0f, 0f), V3(.5f, 0f, -.4f))) {
            val q = dir(s * .45f, if (s % 2 == 0) -.35f else -.1f)
            m.picture(render(at, q, rnd), 320, 240, 320, 160 / tx, 120 / ty, 160f, 120f)
            // ARCore measures some points, not quite exactly
            val pts = FloatArray(3 * 400); val w = IntArray(1)
            for (i in 0 until 400) { val d = ray(q, 15 + rnd.nextFloat() * 290, 15 + rnd.nextFloat() * 210); val p = at + (cast(at, d, w) - at) * (1 + rnd.nextGaussian().toFloat() * .015f); pts[3 * i] = p.x; pts[3 * i + 1] = p.y; pts[3 * i + 2] = p.z }
            if (m.wants(at, q)) m.keep(at, q, pts, 400, none)
        }
        return m
    }

    @Test fun findsItsPlaceAgain() {
        val rnd = Random(4); val m = learnt(rnd); var right = 0; var wrong = 0; var all = 0; var worst = 0f
        for (i in 0 until 60) {
            val at = V3((rnd.nextFloat() - .3f) * 1.1f, (rnd.nextFloat() - .5f) * .3f, (rnd.nextFloat() - .7f) * 1.1f); val q = dir(rnd.nextFloat() * 6.28f, -.45f + rnd.nextFloat() * .45f)
            m.picture(render(at, q, rnd, .8f), 320, 240, 320, 160 / tx, 120 / ty, 160f, 120f)
            val g = (Quat.axis(V3(.3f, 1f, .2f), .03f * rnd.nextGaussian().toFloat()) * q).norm() // the motion sensors are a little off
            val guess = at + V3((rnd.nextFloat() - .5f) * .8f, 0f, (rnd.nextFloat() - .5f) * .8f)
            all++; var f: Memory.Fix? = null
            for (k in 0 until 8) { f = m.find(guess, g, none, .6f); if (f != null) break }
            if (f != null) { val e = (f.pos - at).len; worst = max(worst, e); if (e < .12f) right++ else wrong++ }
        }
        println("  keys ${m.size} right $right wrong $wrong of $all worst $worst")
        assertTrue("right $right wrong $wrong of $all", right > 24 && wrong == 0)
    }

    @Test fun aPlainWallSaysNothing() {
        val rnd = Random(5); val m = learnt(rnd)
        for (i in 0 until 6) { val at = V3(1.2f, 0f, 0f); val q = dir(-1.57f + .1f * i, 0f); m.picture(render(at, q, rnd), 320, 240, 320, 160 / tx, 120 / ty, 160f, 120f); assertTrue("found $i", m.find(at, q, none, .6f) == null) }
    }

    @Test fun anotherRoomIsNotThisRoom() {
        val rnd = Random(6); val m = learnt(rnd); var n = 0
        for (i in 0 until 40) { val o = ByteArray(320 * 240) { k -> (125 + 120 * (noise(k % 320 * .06f + i * 40, k / 320 * .06f, 91) - .5f)).toInt().toByte() }
            m.picture(o, 320, 240, 320, 160 / tx, 120 / ty, 160f, 120f); if (m.find(V3(), dir(i * .3f, -.2f), none, .6f) != null) n++ }
        assertTrue("found $n times", n == 0)
    }
}
