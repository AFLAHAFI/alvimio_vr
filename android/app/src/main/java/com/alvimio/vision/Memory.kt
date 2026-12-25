package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Remembers your room, so that the app finds its place again by itself.
 *
 * While ARCore knows where the phone is, pictures of the room are kept together with places in space that ARCore has measured.
 * When ARCore is lost, or comes back in the wrong place, the camera picture is compared with those pictures. If enough of the
 * known places are seen again, it is clear where the phone is.
 *
 * Works on 320 x 240 grey pictures. No Android classes here: it is tested on a computer.
 */
class Memory {
    companion object {
        const val W = 320
        const val H = 240
        private const val W2 = W / 2
        private const val H2 = H / 2
        private const val KEYS = 90
        private const val POINTS = 64
        private const val P = 4        // half of a patch
        private const val REACH = 26   // how far a point is looked for, in points of the small picture
    }

    /** A place that was found: where the camera is and where it looks, in our world. */
    class Fix(val pos: V3, val q: Quat, val n: Int, val error: Float)

    private class Key(val small: FloatArray, val big: FloatArray, val pos: V3, val q: Quat, val x: Array<V3>, val u: FloatArray, val v: FloatArray, var used: Long)

    private val keys = ArrayList<Key>()
    val size: Int get() = keys.size
    private var big = FloatArray(W * H)
    private var small = FloatArray(W2 * H2)
    private var fx = 258f; private var fy = 258f; private var cx = 160f; private var cy = 120f
    private var clock = 0L
    private var next = 0
    private var far: V3? = null // a place far from the expected one must be seen twice

    // for the report
    var tries = 0; private set
    var hits = 0; private set

    /** Reads the brightness out of a camera picture. The lens belongs to the full picture. */
    fun picture(y: ByteArray, w: Int, h: Int, stride: Int, lx: Float, ly: Float, px: Float, py: Float) {
        val s = max(1, min(w / W, h / H)); val x0 = (w - W * s) / 2; val y0 = (h - H * s) / 2
        val b = s - 1
        for (r in 0 until H) {
            val p = (y0 + r * s) * stride + x0; val q = (y0 + r * s + b) * stride + x0
            for (c in 0 until W) { val i = p + c * s; val j = q + c * s; big[r * W + c] = ((y[i].toInt() and 255) + (y[i + b].toInt() and 255) + (y[j].toInt() and 255) + (y[j + b].toInt() and 255)) * 0.25f }
        }
        for (r in 0 until H2) for (c in 0 until W2) { val i = 2 * r * W + 2 * c; small[r * W2 + c] = (big[i] + big[i + 1] + big[i + W] + big[i + W + 1]) * 0.25f }
        fx = lx / s; fy = ly / s; cx = (px - x0) / s; cy = (py - y0) / s
    }

    /** Is it worth to remember the view from [p], [q]? */
    fun wants(p: V3, q: Quat): Boolean {
        val f = q.rot(V3(0f, 0f, -1f))
        return keys.none { (it.pos - p).len < 0.35f && (it.q.rot(V3(0f, 0f, -1f)) dot f) > 0.955f }
    }

    /** Keeps the present picture. [pts]: places in our world that are seen in it, x y z each, [n] of them. */
    fun keep(p: V3, q: Quat, pts: FloatArray, n: Int, hidden: List<FloatArray>): Boolean {
        val xs = ArrayList<V3>(); val us = ArrayList<Float>(); val vs = ArrayList<Float>()
        val iq = q.inv()
        val taken = BooleanArray(16 * 12)
        for (i in 0 until n) {
            if (xs.size >= POINTS) break
            val w = V3(pts[3 * i], pts[3 * i + 1], pts[3 * i + 2]); val c = iq.rot(w - p)
            if (-c.z < 0.25f || -c.z > 8f) continue
            val u = cx - fx * c.x / c.z; val v = cy + fy * c.y / c.z
            if (u < 14 || v < 14 || u > W - 15 || v > H - 15) continue
            if (hidden.any { u / W > it[0] && u / W < it[2] && v / H > it[1] && v / H < it[3] }) continue
            val cell = (u / 20).toInt() + 16 * (v / 20).toInt()
            if (taken[cell] || contrast(u / 2, v / 2) < 3.2f) continue
            taken[cell] = true; xs.add(w); us.add(u); vs.add(v)
        }
        if (xs.size < 12) return false
        if (keys.size >= KEYS) keys.remove(keys.minByOrNull { it.used }!!)
        keys.add(Key(small.copyOf(), big.copyOf(), p.copy(), q, xs.toTypedArray(), us.toFloatArray(), vs.toFloatArray(), ++clock))
        return true
    }

    fun forget() { keys.clear(); far = null }

    /** The whole world was moved: places are measured anew from here on. */
    fun isEmpty() = keys.isEmpty()

    private fun contrast(u: Float, v: Float): Float {
        val x = u.toInt(); val y = v.toInt(); var s = 0f; var t = 0f
        for (j in -P until P) for (i in -P until P) { val a = small[(y + j) * W2 + x + i]; s += a; t += a * a }
        val n = 4f * P * P; return sqrt(max(0f, t / n - (s / n) * (s / n)))
    }

    // the points that were found: where they are in the room and where they are seen
    private val mx = Array(200) { V3() }; private val mu = FloatArray(200); private val mv = FloatArray(200); private var mn = 0
    private val patch = FloatArray(4 * P * P)

    /**
     * Where is the phone? [p]: where it probably is, [q]: where it looks according to the motion sensors.
     * [hidden]: parts of the picture (0..1) with hands. [near]: how far from [p] an answer is believed at once, in metres.
     */
    fun find(p: V3, q: Quat, hidden: List<FloatArray>, near: Float): Fix? {
        if (keys.isEmpty()) return null
        tries++
        val f = q.rot(V3(0f, 0f, -1f))
        fun cost(k: Key, at: V3) = (k.pos - at).len + 1.6f * (1f - (k.q.rot(V3(0f, 0f, -1f)) dot f)) / 0.2f
        // first from where we think we are, then from the places where a picture was taken in this direction
        var r = attempt(p, q, keys.sortedBy { cost(it, p) }.take(3).filter { cost(it, p) < 3.2f }, hidden)
        if (r == null) {
            val l = keys.filter { (it.q.rot(V3(0f, 0f, -1f)) dot f) > 0.8f && (it.pos - p).len > 0.3f }
            if (l.isNotEmpty()) { val k = l[next++ % l.size]; r = attempt(k.pos, q, keys.sortedBy { cost(it, k.pos) }.take(3), hidden) }
        }
        if (r == null) return null
        if ((r.pos - p).len > near) { val o = far; far = r.pos; if (o == null || (o - r.pos).len > 0.12f) return null }
        far = null; hits++
        return r
    }

    private fun attempt(p: V3, q: Quat, from: List<Key>, hidden: List<FloatArray>): Fix? {
        mn = 0
        for (k in from) { val was = mn; match(k, p, q, hidden); if (mn - was > 6) k.used = ++clock }
        return solve(p, q)
    }

    /** Looks for the points of [k] in the present picture, seen from about [p], [q]. */
    private fun match(k: Key, p: V3, q: Quat, hidden: List<FloatArray>) {
        val iq = q.inv(); val ik = k.q.inv()
        // how the picture is rolled against the earlier one
        val rel = (iq * k.q).rot(V3(1f, 0f, 0f)); val rl = hypot(rel.x, rel.y).coerceAtLeast(1e-3f); val co = rel.x / rl; val si = rel.y / rl
        for (i in k.x.indices) {
            if (mn >= 200) return
            val c = iq.rot(k.x[i] - p); val o = ik.rot(k.x[i] - k.pos)
            if (-c.z < 0.2f) continue
            val sc = o.z / c.z // bigger than 1: seen from nearer now
            if (sc < 0.45f || sc > 2.2f) continue
            val u = (cx - fx * c.x / c.z) / 2; val v = (cy + fy * c.y / c.z) / 2
            if (u < -REACH / 2 || v < -REACH / 2 || u > W2 + REACH / 2 || v > H2 + REACH / 2) continue
            val g = seek(k.small, W2, H2, k.u[i] / 2, k.v[i] / 2, co, si, sc, small, u, v, REACH, 2, true) ?: continue
            val g2 = seek(k.big, W, H, k.u[i], k.v[i], co, si, sc, big, g[0] * 2 + 0.5f, g[1] * 2 + 0.5f, 3, 1, false) ?: continue
            if (hidden.any { g2[0] / W > it[0] && g2[0] / W < it[2] && g2[1] / H > it[1] && g2[1] / H < it[3] }) continue
            mx[mn].set(k.x[i]); mu[mn] = g2[0]; mv[mn] = g2[1]; mn++
        }
    }

    private fun pick(a: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val i = x.toInt(); val j = y.toInt(); if (x < 0 || y < 0 || i >= w - 1 || j >= h - 1) return -1f
        val f = x - i; val g = y - j; val k = j * w + i
        return (a[k] * (1 - f) + a[k + 1] * f) * (1 - g) + (a[k + w] * (1 - f) + a[k + w + 1] * f) * g
    }

    /** Finds the patch around [u], [v] of picture [a] in picture [b] near [x], [y]. Null when it is not there or there twice. */
    private fun seek(a: FloatArray, w: Int, h: Int, u: Float, v: Float, co: Float, si: Float, sc: Float, b: FloatArray, x: Float, y: Float, reach: Int, step: Int, alone: Boolean): FloatArray? {
        var m = 0f; var q = 0f; var n = 0
        for (j in -P until P) for (i in -P until P) {
            // turned and scaled the way it looks now
            val dx = (i + 0.5f) / sc; val dy = (j + 0.5f) / sc
            val s = pick(a, w, h, u - 0.5f + co * dx - si * dy + 0.0f, v - 0.5f + si * dx + co * dy); if (s < 0f) return null
            patch[n++] = s; m += s
        }
        m /= n; for (i in 0 until n) { patch[i] -= m; q += patch[i] * patch[i] }
        if (q < 4f * n) return null
        val x0 = max(P, (x - reach).toInt()); val x1 = min(w - P - 1, (x + reach).toInt()); val y0 = max(P, (y - reach).toInt()); val y1 = min(h - P - 1, (y + reach).toInt())
        if (x1 <= x0 || y1 <= y0) return null
        var best = -2f; var bx = 0; var by = 0
        val nx = (x1 - x0) / step + 1; val ny = (y1 - y0) / step + 1
        if (score.size < nx * ny) score = FloatArray(nx * ny)
        for (r in 0 until ny) for (c in 0 until nx) { val s = same(b, w, x0 + c * step, y0 + r * step, q); score[r * nx + c] = s; if (s > best) { best = s; bx = x0 + c * step; by = y0 + r * step } }
        val least = if (step > 1) 0.55f else 0.7f
        if (best < least) return null
        if (alone) { // a second place that looks as good: rows of tiles, blinds
            var second = -2f
            for (r in 0 until ny) for (c in 0 until nx) if (abs(x0 + c * step - bx) > 5 || abs(y0 + r * step - by) > 5) second = max(second, score[r * nx + c])
            if (second > best - 0.06f && second > 0.6f) return null
        }
        if (step > 1) { val sx = bx; val sy = by; for (r in -1..1) for (c in -1..1) { val xx = sx + c; val yy = sy + r; if (xx < P || yy < P || xx > w - P - 1 || yy > h - P - 1) continue; val s = same(b, w, xx, yy, q); if (s > best) { best = s; bx = xx; by = yy } } }
        if (best < 0.8f) return null
        if (bx <= P || by <= P || bx >= w - P - 1 || by >= h - P - 1) return null
        fun top(l: Float, r: Float): Float { val d = l - 2 * best + r; return if (d > -1e-6f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f) }
        out[0] = bx + top(same(b, w, bx - 1, by, q), same(b, w, bx + 1, by, q)); out[1] = by + top(same(b, w, bx, by - 1, q), same(b, w, bx, by + 1, q))
        return out
    }
    private var score = FloatArray(900)
    private val out = FloatArray(2)

    /** How alike the patch and the picture at [x], [y] are, -1..1. */
    private fun same(b: FloatArray, w: Int, x: Int, y: Int, q: Float): Float {
        var s = 0f; var t = 0f; var d = 0f; var n = 0
        for (j in -P until P) { var i = (y + j) * w + x - P; for (k in 0 until 2 * P) { val a = b[i++]; s += a; t += a * a; d += a * patch[n++] } }
        val z = t - s * s / n
        return if (z < 2f * n) -1f else d / sqrt(z * q)
    }

    private val ray = Array(200) { V3() }
    private val rnd = java.util.Random(5)

    /** The place from which the found points look as they do. */
    private fun solve(p0: V3, q0: Quat): Fix? {
        if (mn < 9) return null
        for (i in 0 until mn) ray[i] = q0.rot(V3((mu[i] - cx) / fx, -(mv[i] - cy) / fy, -1f)).norm()
        fun off(i: Int, p: V3): Float { val d = mx[i] - p; val a = d dot ray[i]; if (a < 0.15f) return 1f; return (d - ray[i] * a).len / a } // rad
        var best = 0; var bp = p0
        // two points and the direction give a place; the place that explains most points is right
        for (t in 0 until 90) {
            val i = rnd.nextInt(mn); val j = rnd.nextInt(mn); if (i == j) continue
            val c = ray[i] dot ray[j]; val den = 1f - c * c
            if (den < 0.006f) continue
            // the point nearest to both lines that run back from the two places
            val w = mx[i] - mx[j]; val d = -(ray[i] dot w); val e = -(ray[j] dot w)
            val a = (d - c * e) / -den; val b = (c * d - e) / -den
            val pa = mx[i] - ray[i] * a; val pb = mx[j] - ray[j] * b
            if (a < 0.2f || b < 0.2f || (pa - pb).len > 0.12f * (a + b)) continue
            val p = (pa + pb) * 0.5f
            var n = 0; for (k in 0 until mn) if (off(k, p) < 0.04f) n++
            if (n > best) { best = n; bp = p }
        }
        if (best < 9 || best < mn * 0.4f) return null
        // all points together, now also the direction
        var p = bp; var q = q0; val ja = DoubleArray(36); val b = DoubleArray(6); val r1 = FloatArray(6); val r2 = FloatArray(6)
        var err = 0f; var n = 0; var tx = 0f; var ty = 0f; var tz = 0f
        for (it in 0 until 9) {
            ja.fill(0.0); b.fill(0.0); n = 0; err = 0f
            val lim = if (it < 3) 12f else if (it < 6) 5f else 2.6f
            val iq = q.inv()
            for (i in 0 until mn) {
                val c = iq.rot(mx[i] - p); val z = -c.z; if (z < 0.15f) continue
                val eu = cx + fx * c.x / z - mu[i]; val ev = cy - fy * c.y / z - mv[i]; val e = hypot(eu, ev)
                if (e > lim) continue
                n++; err += e
                val w = 1f / (1f + e * e / 2f)
                val xx = c.x / z; val yy = c.y / z
                // moving the camera by m (in its own axes): c -= m; turning it by t: c -= t x c
                r1[0] = -fx / z; r1[1] = 0f; r1[2] = -fx * xx / z
                r2[0] = 0f; r2[1] = fy / z; r2[2] = fy * yy / z
                r1[3] = -fx * xx * yy; r1[4] = fx * (1 + xx * xx); r1[5] = fx * yy
                r2[3] = fy * (1 + yy * yy); r2[4] = -fy * xx * yy; r2[5] = fy * xx
                for (s in 0..5) { b[s] -= (w * (r1[s] * eu + r2[s] * ev)).toDouble(); for (t in 0..5) ja[s * 6 + t] += (w * (r1[s] * r1[t] + r2[s] * r2[t])).toDouble() }
            }
            if (n < 9) return null
            // the motion sensors know up and down well and the direction a little less
            val g = 1.0 / (0.02 * 0.02); for (s in 0..2) { ja[s * 7 + 21] += g; b[s + 3] -= g * (if (s == 0) tx else if (s == 1) ty else tz) }
            val keep = if (it == 8) ja.copyOf() else null
            if (!RoomMap.solve(ja, b, 6)) return null
            val m = V3(b[0].toFloat(), b[1].toFloat(), b[2].toFloat()); val t = V3(b[3].toFloat(), b[4].toFloat(), b[5].toFloat())
            p = p + q.rot(m); tx += t.x; ty += t.y; tz += t.z
            if (t.len > 1e-7f) q = (q * Quat.axis(t, t.len)).norm()
            if (keep != null) { // is the place really held by these points in every direction?
                for (s in 0..2) { val u = DoubleArray(6); u[s] = 1.0; if (!RoomMap.solve(keep.copyOf(), u, 6) || u[s] > 0.03 * 0.03 * 2) return null }
            }
        }
        if (n < 9 || n < mn * 0.4f || err / n > 1.6f || sqrt(tx * tx + ty * ty + tz * tz) > 0.12f) return null
        // they must not all sit in one corner
        var x0 = 1e9f; var x1 = 0f; var y0 = 1e9f; var y1 = 0f; val iq = q.inv()
        for (i in 0 until mn) { val c = iq.rot(mx[i] - p); val z = -c.z; if (z < 0.15f || hypot(cx + fx * c.x / z - mu[i], cy - fy * c.y / z - mv[i]) > 2.6f) continue; x0 = min(x0, mu[i]); x1 = max(x1, mu[i]); y0 = min(y0, mv[i]); y1 = max(y1, mv[i]) }
        if ((x1 - x0) / W + (y1 - y0) / H < 0.35f) return null
        return Fix(p, q, n, err / n)
    }
}
