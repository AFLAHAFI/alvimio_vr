package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The app's own map of your room. It remembers a few thousand small marks (corners of furniture, tiles, pictures) with their
 * place in space and what they look like. When enough of them are seen again, it is clear where the phone is, whatever ARCore says.
 *
 * What a mark looks like is written as 256 yes-or-no answers ("is this spot brighter than that one?"), always seen upright.
 * Marks get their place from ARCore's measured points, or from being seen from two different places.
 *
 * Works on 320 x 240 grey pictures. No Android classes here: it is tested on a computer.
 */
class Atlas {
    companion object {
        const val W = 320
        const val H = 240
        private const val LV = 3
        private const val MAX = 420          // marks looked at in one picture
        private const val R = 13             // half of the patch that is described, in points of its level
        private const val BITS = 256
        private const val MARKS = 6000
        private const val SHOTS = 14
        /** Pairs of spots that are compared: always the same ones, more of them near the middle. */
        private val PAIRS = FloatArray(BITS * 4).also { p ->
            val r = java.util.Random(20261225)
            for (i in p.indices step 2) { var x: Float; var y: Float; do { x = (r.nextGaussian() * R * 0.42).toFloat(); y = (r.nextGaussian() * R * 0.42).toFloat() } while (hypot(x, y) > R - 2.5f); p[i] = x; p[i + 1] = y }
        }
    }

    /** What is seen in one picture. */
    private class Seen {
        val u = FloatArray(MAX); val v = FloatArray(MAX); val lv = IntArray(MAX); val d = LongArray(MAX * 4); var n = 0
        val mark = IntArray(MAX) // index of the known mark, or -1
        fun copy() = Seen().also { o -> o.n = n; System.arraycopy(u, 0, o.u, 0, n); System.arraycopy(v, 0, o.v, 0, n); System.arraycopy(lv, 0, o.lv, 0, n); System.arraycopy(d, 0, o.d, 0, n * 4); System.arraycopy(mark, 0, o.mark, 0, n) }
    }

    /** A mark in the room. Its place is the best meeting point of all the directions it was seen in. */
    private class Mark {
        val x = V3(); var size = 1f          // how uncertain the place is, in metres
        val a = FloatArray(6); val b = FloatArray(3)
        val co = FloatArray(6)               // the same, for every direction (xx xy xz yy yz zz)
        /** How uncertain the mark is when seen along [r]: r * co * r. */
        fun spread(x: Float, y: Float, z: Float) = co[0] * x * x + co[3] * y * y + co[5] * z * z + 2 * (co[1] * x * y + co[2] * x * z + co[4] * y * z)
        val d = LongArray(12); var nd = 0; var next = 0
        val from = V3()                      // from where it was seen last when it was described
        var good = 0; var bad = 0; var views = 0; var used = 0L; var born = 0L
    }

    /** A picture that is kept to find new marks: seen from [p], looking at [q]. */
    private class Shot(val s: Seen, val p: V3, val q: Quat, val t: Long)

    /** Where the camera is. [n]: marks that agree, [error]: how well, in points, [sigma]: how exact, in metres. */
    class Fix(val pos: V3, val q: Quat, val n: Int, val error: Float, val sigma: Float)

    private val marks = ArrayList<Mark>()
    private val shots = ArrayDeque<Shot>()
    val size: Int get() = marks.size
    var fx = 258f; var fy = 258f; var cx = 160f; var cy = 120f
    private var clock = 0L
    // for the report
    var tries = 0; private set
    var hits = 0; private set
    var lastSeen = 0; private set
    var lastMatched = 0; private set
    var why = ""; private set

    fun forget() { marks.clear(); shots.clear() }

    // ---- the picture

    private val lw = IntArray(LV); private val lh = IntArray(LV)
    private val img = arrayOfNulls<IntArray>(LV); private val soft = arrayOfNulls<IntArray>(LV)
    private val scale = floatArrayOf(1f, 1.5f, 2.25f)
    private var hide: ByteArray? = null
    private var boxes: List<FloatArray> = emptyList()
    private val now = Seen()
    init { for (l in 0 until LV) { lw[l] = (W / scale[l]).toInt(); lh[l] = (H / scale[l]).toInt(); img[l] = IntArray(lw[l] * lh[l]); soft[l] = IntArray(lw[l] * lh[l]) } }

    /** Reads the brightness out of a camera picture. The lens belongs to the full picture. */
    fun picture(y: ByteArray, w: Int, h: Int, stride: Int, lx: Float, ly: Float, px: Float, py: Float) {
        val s = max(1, min(w / W, h / H)); val x0 = (w - W * s) / 2; val y0 = (h - H * s) / 2
        val o = img[0]!!; val b = s - 1
        for (r in 0 until H) {
            var i = (y0 + r * s) * stride + x0; var j = (y0 + r * s + b) * stride + x0; var k = r * W
            for (c in 0 until W) { o[k++] = (y[i].toInt() and 255) + (y[i + b].toInt() and 255) + (y[j].toInt() and 255) + (y[j + b].toInt() and 255); i += s; j += s }
        }
        fx = lx / s; fy = ly / s; cx = (px - x0) / s; cy = (py - y0) / s
        for (l in 1 until LV) smaller(img[l - 1]!!, lw[l - 1], lh[l - 1], img[l]!!, lw[l], lh[l])
        for (l in 0 until LV) blur(img[l]!!, soft[l]!!, lw[l], lh[l])
    }

    /** Three points become two. */
    private fun smaller(a: IntArray, aw: Int, ah: Int, o: IntArray, w: Int, h: Int) {
        for (r in 0 until h) {
            val y = r * 3 / 2; val wy = if (r % 2 == 0) 2 else 1; val y2 = min(ah - 1, y + 1)
            for (c in 0 until w) {
                val x = c * 3 / 2; val wx = if (c % 2 == 0) 2 else 1; val x2 = min(aw - 1, x + 1)
                o[r * w + c] = (wy * (wx * a[y * aw + x] + (3 - wx) * a[y * aw + x2]) + (3 - wy) * (wx * a[y2 * aw + x] + (3 - wx) * a[y2 * aw + x2])) / 9
            }
        }
    }

    private val rowSum = IntArray(W * H)
    /** 5 x 5 mean (times 25), so that single noisy points do not decide. */
    private fun blur(a: IntArray, o: IntArray, w: Int, h: Int) {
        val t = rowSum
        for (r in 0 until h) { val k = r * w; var s = a[k] * 3 + a[k + 1] + a[k + 2]; t[k] = s; for (c in 1 until w) { s += a[k + min(w - 1, c + 2)] - a[k + max(0, c - 3)]; t[k + c] = s } }
        for (c in 0 until w) { var s = t[c] * 3 + t[w + c] + t[2 * w + c]; o[c] = s; for (r in 1 until h) { s += t[min(h - 1, r + 2) * w + c] - t[max(0, r - 3) * w + c]; o[r * w + c] = s } }
    }

    private val gxx = FloatArray(W * H); private val gyy = FloatArray(W * H); private val gxy = FloatArray(W * H); private val sc = FloatArray(W * H)
    private val off = IntArray(BITS * 4)

    /**
     * Finds the marks in the picture. [q]: about where the camera looks; only its tilt is used here.
     * [hidden]: parts of the picture (0..1) with hands. [mask]: for tests, 0 where nothing may be used.
     */
    fun look(q: Quat, hidden: List<FloatArray>, mask: ByteArray? = null): Int {
        boxes = hidden; hide = mask; now.n = 0
        val up = q.inv().rot(UP); val l = hypot(up.x, up.y); val co = if (l < 0.2f) 1f else up.y / l; val si = if (l < 0.2f) 0f else up.x / l
        for (lv in 0 until LV) corners(lv, if (lv == 0) 220 else if (lv == 1) 130 else 70, co, si)
        lastSeen = now.n
        return now.n
    }

    private fun free(u: Float, v: Float): Boolean {
        val m = hide; if (m != null && (u < 0 || v < 0 || u >= W || v >= H || m[v.toInt() * W + u.toInt()].toInt() == 0)) return false
        for (b in boxes) if (u / W > b[0] && u / W < b[2] && v / H > b[1] && v / H < b[3]) return false
        return true
    }

    private val best = IntArray(1200); private val bestS = FloatArray(1200); private val order = arrayOfNulls<Int>(1200)
    private fun corners(lv: Int, most: Int, co: Float, si: Float) {
        val a = img[lv]!!; val w = lw[lv]; val h = lh[lv]; val e = R + 3
        // how much the brightness changes in both directions, summed over 5 x 5 points
        for (r in 1 until h - 1) { var k = r * w + 1; for (c in 1 until w - 1) { val x = (a[k + 1] - a[k - 1]) * 0.125f; val y = (a[k + w] - a[k - w]) * 0.125f; gxx[k] = x * x; gyy[k] = y * y; gxy[k] = x * y; k++ } }
        box(gxx, w, h); box(gyy, w, h); box(gxy, w, h)
        for (r in 3 until h - 3) { var k = r * w + 3; for (c in 3 until w - 3) { val p = gxx[k]; val q = gyy[k]; val m = gxy[k]; val d = p - q; sc[k] = 0.5f * (p + q - sqrt(d * d + 4 * m * m)); k++ } }
        // the best corner of every small field
        val f = if (lv == 0) 14 else 12; val fw = (w - 2 * e) / f + 1; val fh = (h - 2 * e) / f + 1; var n = 0
        for (fy0 in 0 until fh) for (fx0 in 0 until fw) {
            var bs = 14f; var bk = -1
            for (r in e + fy0 * f until min(h - e, e + (fy0 + 1) * f)) { var k = r * w + e + fx0 * f; for (c in e + fx0 * f until min(w - e, e + (fx0 + 1) * f)) { val s = sc[k]
                if (s > bs && s >= sc[k - 1] && s >= sc[k + 1] && s >= sc[k - w] && s >= sc[k + w] && s >= sc[k - w - 1] && s >= sc[k + w + 1] && s >= sc[k - w + 1] && s >= sc[k + w - 1] && free((c + 0.5f) * scale[lv], (r + 0.5f) * scale[lv])) { bs = s; bk = k }; k++ } }
            if (bk >= 0 && n < 1200) { best[n] = bk; bestS[n] = bs; order[n] = n; n++ }
        }
        if (n > most) java.util.Arrays.sort(order, 0, n) { x, y -> bestS[y!!].compareTo(bestS[x!!]) }
        for (i in 0 until BITS * 2) { val x = PAIRS[2 * i]; val y = PAIRS[2 * i + 1]; off[i] = Math.round(co * x - si * y) + w * Math.round(si * x + co * y) }
        val s = soft[lv]!!
        for (i in 0 until min(n, most)) {
            if (now.n >= MAX) return
            val k = best[order[i]!!]; val j = now.n++
            fun top(l: Float, m: Float, r: Float): Float { val d = l - 2 * m + r; return if (d > -1e-6f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f) }
            now.u[j] = (k % w + 0.5f + top(sc[k - 1], sc[k], sc[k + 1])) * scale[lv]; now.v[j] = (k / w + 0.5f + top(sc[k - w], sc[k], sc[k + w])) * scale[lv]; now.lv[j] = lv; now.mark[j] = -1
            var b = 0
            for (g in 0..3) { var x = 0L; for (t in 0..63) { x = (x shl 1) or (if (s[k + off[b]] < s[k + off[b + 1]]) 1L else 0L); b += 2 }; now.d[4 * j + g] = x }
        }
    }

    private val line = FloatArray(W + H)
    private fun box(a: FloatArray, w: Int, h: Int) {
        for (r in 1 until h - 1) { val k = r * w; for (c in 3 until w - 3) line[c] = a[k + c - 2] + a[k + c - 1] + a[k + c] + a[k + c + 1] + a[k + c + 2]; for (c in 3 until w - 3) a[k + c] = line[c] }
        val t = col; if (t.size < w * 5) col = FloatArray(W * 5)
        // running over the rows with the five newest kept
        for (r in 1 until min(5, h)) System.arraycopy(a, r * w, col, (r % 5) * w, w)
        for (r in 3 until h - 3) { System.arraycopy(a, (r + 2) * w, col, ((r + 2) % 5) * w, w); val k = r * w; for (c in 3 until w - 3) a[k + c] = col[c] + col[w + c] + col[2 * w + c] + col[3 * w + c] + col[4 * w + c] }
    }
    private var col = FloatArray(W * 5)

    private fun far(a: LongArray, i: Int, b: LongArray, j: Int) = java.lang.Long.bitCount(a[i] xor b[j]) + java.lang.Long.bitCount(a[i + 1] xor b[j + 1]) + java.lang.Long.bitCount(a[i + 2] xor b[j + 2]) + java.lang.Long.bitCount(a[i + 3] xor b[j + 3])

    /** Uses what another map has just seen. */
    fun copyPicture(o: Atlas) { val a = o.now; now.n = a.n; System.arraycopy(a.u, 0, now.u, 0, a.n); System.arraycopy(a.v, 0, now.v, 0, a.n); System.arraycopy(a.lv, 0, now.lv, 0, a.n); System.arraycopy(a.d, 0, now.d, 0, a.n * 4); java.util.Arrays.fill(now.mark, -1); fx = o.fx; fy = o.fy; cx = o.cx; cy = o.cy }

    // ---- where are we?

    private val mi = IntArray(1500); private val mf = IntArray(1500); private val md = IntArray(1500); private var mn = 0
    private val ray = Array(1500) { V3() }
    private val bd = IntArray(MAX); private val bd2 = IntArray(MAX); private val bm = IntArray(MAX)
    private val rnd = java.util.Random(7)

    /**
     * Where is the phone, after [look]? [p], [q]: where we think it is and where it looks.
     * [near]: how wrong [p] can be, in metres; 0 = no idea about the place, only about the direction.
     * [anyWay]: not even the direction is known, only up and down.
     */
    fun find(p: V3, q: Quat, near: Float, anyWay: Boolean = false): Fix? {
        if (marks.size < 12 || now.n < 10) { why = if (marks.size < 12) "no marks" else "nothing to see"; return null }
        tries++; clock++
        match(p, q, near, anyWay)
        lastMatched = mn
        val r = solve(p, q, anyWay, if (near > 0f) 10 else 14)
        if (r != null) hits++
        return r
    }

    private fun match(p: V3, q: Quat, near: Float, anyWay: Boolean) {
        val iq = q.inv(); val n = now.n; val f = q.rot(V3(0f, 0f, -1f))
        java.util.Arrays.fill(bd, 0, n, 999); java.util.Arrays.fill(bd2, 0, n, 999); java.util.Arrays.fill(bm, 0, n, -1)
        for (m in marks.indices) {
            val k = marks[m]
            var u = 0f; var v = 0f; var reach = 1e9f
            if (near > 0f) {
                val c = iq.rot(k.x - p)
                if (-c.z < 0.15f) { if (-c.z < -near) continue } else {
                    u = cx - fx * c.x / c.z; v = cy + fy * c.y / c.z
                    reach = 14f + fx * (near + k.size) / max(0.3f, -c.z - near * 0.5f)
                    if (u < -reach || v < -reach || u > W + reach || v > H + reach) continue
                }
            } else if (!anyWay) { val d = (k.x - k.from); if ((d dot f) < d.len * 0.55f) continue } // it was seen in quite another direction
            for (i in 0 until n) {
                if (reach < 1e8f && (abs(now.u[i] - u) > reach || abs(now.v[i] - v) > reach)) continue
                var d = 999; for (g in 0 until k.nd) d = min(d, far(now.d, 4 * i, k.d, 4 * g))
                if (d < bd[i]) { if (bm[i] >= 0 && (marks[bm[i]].x - k.x).len > 0.06f) bd2[i] = bd[i]; bd[i] = d; bm[i] = m } else if (d < bd2[i] && (marks[bm[i]].x - k.x).len > 0.06f) bd2[i] = d
            }
        }
        mn = 0
        for (i in 0 until n) if (bd[i] < 72 && (bd[i] < bd2[i] * 0.86f || bd[i] < 26 && bd[i] < bd2[i] * 0.93f)) { mi[mn] = bm[i]; mf[mn] = i; md[mn] = bd[i]; mn++ }
    }

    private fun bearing(i: Int) = V3((now.u[i] - cx) / fx, -(now.v[i] - cy) / fy, -1f)

    private fun solve(p0: V3, q0: Quat, anyWay: Boolean, least: Int): Fix? {
        if (mn < least) { why = "$mn matches"; return null }
        for (i in 0 until mn) ray[i] = q0.rot(bearing(mf[i])).norm()
        var most = 0f; var bp = p0; var by = 0f; val cand = arrayOf(V3(), V3()); val cy_ = FloatArray(2)
        val gate = if (anyWay) 0.035f else 0.045f
        for (t in 0 until (if (anyWay) 700 else 260)) {
            val i = rnd.nextInt(mn); val j = rnd.nextInt(mn); if (i == j || mi[i] == mi[j]) continue
            val a = marks[mi[i]].x; val b = marks[mi[j]].x; var nc = 0
            if (!anyWay) {
                // the direction is known: the place is where the two lines back from the marks meet
                val c = ray[i] dot ray[j]; val den = 1f - c * c; if (den < 0.004f) continue
                val w = a - b; val d = -(ray[i] dot w); val e = -(ray[j] dot w)
                val s = -(d - c * e) / den; val r = -(c * d - e) / den
                if (s < 0.2f || r < 0.2f || s > 14f || r > 14f) continue
                val pa = a - ray[i] * s; val pb = b - ray[j] * r
                if ((pa - pb).len > 0.05f * (s + r) + 0.02f) continue
                cand[0] = (pa + pb) * 0.5f; cy_[0] = 0f; nc = 1
            } else nc = upright(a, b, ray[i], ray[j], cand, cy_)
            for (h in 0 until nc) {
                val c = cos(cy_[h]); val s = sin(cy_[h]); val o = cand[h]; var score = 0f
                for (k in 0 until mn) {
                    val x = marks[mi[k]].x; val dx = x.x - o.x; val dy = x.y - o.y; val dz = x.z - o.z; val r = ray[k]
                    val rx = c * r.x + s * r.z; val rz = -s * r.x + c * r.z
                    val z = dx * rx + dy * r.y + dz * rz; if (z < 0.15f) continue
                    val ex = dx - rx * z; val ey = dy - r.y * z; val ez = dz - rz * z; val e = sqrt(ex * ex + ey * ey + ez * ez) / z
                    if (e < gate) score += 1f - 0.5f * e / gate
                }
                if (score > most) { most = score; bp = o; by = cy_[h] }
            }
        }
        if (most < least * 0.6f) { why = "%d matches, %.0f agree".format(mn, most); return null }
        return refine(bp, (Quat.axis(UP, by) * q0).norm(), least, anyWay)
    }

    /** Only up and down are known: two marks give two possible places. */
    private fun upright(a: V3, b: V3, r1: V3, r2: V3, o: Array<V3>, yaw: FloatArray): Int {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z; val dh = dx * dx + dz * dz
        // s * r1 - t * r2 has the height dy and the length dh on the floor
        val swap = abs(r1.y) < abs(r2.y); val m = if (swap) r2 else r1; val n = if (swap) r1 else r2; val h = if (swap) -dy else dy
        if (abs(m.y) < 0.03f) return 0
        // s = (h + t * n.y) / m.y
        val k0 = h / m.y; val k1 = n.y / m.y
        val ax = m.x * k0; val az = m.z * k0; val bx = m.x * k1 - n.x; val bz = m.z * k1 - n.z
        val aa = bx * bx + bz * bz; val bb = 2 * (ax * bx + az * bz); val cc = ax * ax + az * az - dh
        val disc = bb * bb - 4 * aa * cc; if (disc < 0 || aa < 1e-6f) return 0
        var c = 0
        for (sg in -1..1 step 2) {
            val t = (-bb + sg * sqrt(disc)) / (2 * aa); val s = k0 + t * k1
            if (t < 0.2f || s < 0.2f || t > 14f || s > 14f) continue
            val l1 = if (swap) t else s; val l2 = if (swap) s else t
            val ex = l1 * r1.x - l2 * r2.x; val ez = l1 * r1.z - l2 * r2.z
            val w = atan2(dx, dz) - atan2(ex, ez); yaw[c] = w; o[c] = a - Quat.axis(UP, w).rot(r1) * l1; c++
        }
        return c
    }

    private val ja = DoubleArray(36); private val jb = DoubleArray(6)
    private fun refine(p0: V3, q0: Quat, least: Int, anyWay: Boolean): Fix? {
        var p = p0; var q = q0; var tx = 0f; var ty = 0f; var tz = 0f; var n = 0; var err = 0f; var sigma = 1f
        val r1 = FloatArray(6); val r2 = FloatArray(6); val e = arrayOf(V3(1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, 0f, 1f))
        var u0 = 1e9f; var u1 = 0f; var v0 = 1e9f; var v1 = 0f
        for (it in 0 until 10) {
            ja.fill(0.0); jb.fill(0.0); n = 0; err = 0f; u0 = 1e9f; u1 = 0f; v0 = 1e9f; v1 = 0f
            val lim = if (it < 3) 11f else if (it < 6) 6f else 3.5f
            val iq = q.inv()
            for (i in 0 until mn) {
                val k = marks[mi[i]]; val d = k.x - p; val c = iq.rot(d); if (-c.z < 0.15f) continue
                val u = now.u[mf[i]]; val v = now.v[mf[i]]
                val eu = cx - fx * c.x / c.z - u; val ev = cy + fy * c.y / c.z - v; val l = hypot(eu, ev); if (l > lim) continue
                n++; err += l; u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
                // an uncertain distance matters only when the mark is now seen from the side
                val ru = q.rot(V3(-fx / c.z, 0f, fx * c.x / (c.z * c.z))); val rv = q.rot(V3(0f, fy / c.z, -fy * c.y / (c.z * c.z)))
                val sp = scale[now.lv[mf[i]]]; val s2 = sp * sp + 0.5f * (k.spread(ru.x, ru.y, ru.z) + k.spread(rv.x, rv.y, rv.z))
                val w = 1f / (s2 * (1f + l * l / (4f * s2)))
                for (g in 0..5) {
                    val dc = if (g < 3) iq.rot(e[g]) * -1f else iq.rot(d cross e[g - 3])
                    r1[g] = -fx / c.z * dc.x + fx * c.x / (c.z * c.z) * dc.z; r2[g] = fy / c.z * dc.y - fy * c.y / (c.z * c.z) * dc.z
                }
                for (s in 0..5) { jb[s] -= (w * (r1[s] * eu + r2[s] * ev)).toDouble(); for (t in 0..5) ja[s * 6 + t] += (w * (r1[s] * r1[t] + r2[s] * r2[t])).toDouble() }
            }
            if (n < least) { why = "$mn matches, $n fit"; return null }
            // the motion sensors know up and down well
            val g = 1.0 / (0.012 * 0.012); val gy = if (anyWay) 1.0 else 1.0 / (0.05 * 0.05)
            ja[21] += g; jb[3] -= g * tx; ja[28] += gy; jb[4] -= gy * ty; ja[35] += g; jb[5] -= g * tz
            val keep = if (it == 9) ja.copyOf() else null
            if (!RoomMap.solve(ja, jb, 6)) return null
            val m = V3(jb[0].toFloat(), jb[1].toFloat(), jb[2].toFloat()); val t = V3(jb[3].toFloat(), jb[4].toFloat(), jb[5].toFloat())
            p = p + m; tx += t.x; ty += t.y; tz += t.z; if (t.len > 1e-7f) q = (Quat.axis(t, t.len) * q).norm()
            if (keep != null) { sigma = 0f; for (s in 0..2) { val x = DoubleArray(6); x[s] = 1.0; if (!RoomMap.solve(keep.copyOf(), x, 6)) return null; sigma = max(sigma, sqrt(max(0.0, x[s])).toFloat()) } }
        }
        err /= n
        // most of what was recognised must agree, all over the picture
        val wide = (u1 - u0) / W + (v1 - v0) / H
        if (n < least || n < least * 0.6f + mn * 0.07f || err > 2.15f || wide < 0.38f || sigma > 0.09f || (!anyWay && (abs(ty) > 0.14f)) || hypot(tx, tz) > 0.07f) { why = "%d matches, %d fit, error %.1f, width %.2f, sigma %.2f".format(mn, n, err, wide, sigma); return null }
        // remember which marks were right
        val iq = q.inv()
        for (i in 0 until mn) { val k = marks[mi[i]]; val c = iq.rot(k.x - p); val l = if (-c.z < 0.15f) 99f else hypot(cx - fx * c.x / c.z - now.u[mf[i]], cy + fy * c.y / c.z - now.v[mf[i]])
            if (l < 3.5f) { k.good++; k.used = clock; now.mark[mf[i]] = mi[i] } else if (l > 9f && md[i] < 40) k.bad++ }
        why = "ok"
        return Fix(p, q, n, err, sigma)
    }

    // ---- learning the room

    /** How many known marks should be seen from here, if they look as they did. */
    fun expect(p: V3, q: Quat): Int {
        val iq = q.inv(); var n = 0
        for (k in marks) {
            if (k.bad > k.good) continue
            val c = iq.rot(k.x - p); if (-c.z < 0.3f) continue
            val u = cx - fx * c.x / c.z; val v = cy + fy * c.y / c.z; if (u < 15 || v < 15 || u > W - 15 || v > H - 15) continue
            val a = k.x - p; val b = k.x - k.from; val l = a.len; val m = b.len; if (l > 2f * m || m > 2f * l || (a dot b) < 0.85f * l * m) continue
            n++
        }
        return n
    }

    /** Is the view from here new enough to learn from it? */
    fun wants(p: V3, q: Quat): Boolean {
        val f = q.rot(V3(0f, 0f, -1f))
        return shots.none { (it.p - p).len < 0.12f && (it.q.rot(V3(0f, 0f, -1f)) dot f) > 0.985f }
    }

    /**
     * Learns from the present picture, after [look]. [p], [q]: where the camera surely is. [pts]: places that ARCore has measured, x y z each, [n] of them.
     * Returns the number of new marks.
     */
    fun learn(p: V3, q: Quat, t: Long, pts: FloatArray, n: Int): Int {
        clock++; time = t
        val s = now; val iq = q.inv(); var fresh = 0
        known(p, q, iq)
        val dir = Array(s.n) { q.rot(bearing(it)).norm() }
        // 1. corners at places that ARCore has measured
        if (n > 0) {
            val pu = FloatArray(n); val pv = FloatArray(n); val pz = FloatArray(n)
            for (i in 0 until n) { val c = iq.rot(V3(pts[3 * i], pts[3 * i + 1], pts[3 * i + 2]) - p); pz[i] = if (-c.z < 0.25f || -c.z > 9f) 0f else (V3(pts[3 * i], pts[3 * i + 1], pts[3 * i + 2]) - p).len; if (pz[i] > 0f) { pu[i] = cx - fx * c.x / c.z; pv[i] = cy + fy * c.y / c.z } }
            for (j in 0 until s.n) if (s.mark[j] < 0) {
                var b = -1; var bl = 2.2f * scale[s.lv[j]]
                for (i in 0 until n) if (pz[i] > 0f) { val l = hypot(pu[i] - s.u[j], pv[i] - s.v[j]); if (l < bl) { bl = l; b = i } }
                if (b >= 0) { val m = Mark(); see(m, p, dir[j], pz[b]); depth(m, p, dir[j], pz[b], 0.05f * pz[b]); if (place(m)) { describe(m, s, j, p); add(m, s, j); fresh++ } }
            }
        }
        // 2. corners that an earlier picture saw from another place
        for (o in shots) {
            val base = p - o.p; val bl = base.len; if (bl < 0.09f) continue
            if ((o.q.rot(V3(0f, 0f, -1f)) dot q.rot(V3(0f, 0f, -1f))) < 0.5f) continue
            val oi = o.q.inv()
            for (j in 0 until s.n) {
                if (s.mark[j] >= 0) continue
                val pl = base cross dir[j]; val pn = pl.len; if (pn < bl * 0.05f) continue
                var b = -1; var b1 = 60; var b2 = 999
                for (i in 0 until o.s.n) {
                    if (o.s.mark[i] >= 0) continue
                    val e = odir(o, i); if (abs(pl dot e) / pn > 0.014f) continue // not on the line where it must be
                    val d = far(s.d, 4 * j, o.s.d, 4 * i); if (d < b1) { b2 = b1; b1 = d; b = i } else if (d < b2) b2 = d
                }
                if (b < 0 || b1 > b2 * 0.85f) continue
                val e = odir(o, b); val c = dir[j] dot e; val ang = sqrt(max(0f, 1f - c * c)); if (ang < 0.035f) continue
                val den = 1f - c * c; val w = p - o.p; val d1 = dir[j] dot w; val d2 = e dot w
                val r1 = (c * d2 - d1) / den; val r2 = (d2 - c * d1) / den
                if (r1 < 0.3f || r2 < 0.3f || r1 > 9f || r2 > 9f) continue
                val m = Mark(); see(m, p, dir[j], r1); see(m, o.p, e, r2)
                if (!place(m) || off(m.x, p, iq, s, j) > 2f * scale[s.lv[j]] || off(m.x, o.p, oi, o.s, b) > 2f * scale[o.s.lv[b]]) continue
                describe(m, o.s, b, o.p); describe(m, s, j, p); o.s.mark[b] = marks.size; add(m, s, j); fresh++
            }
        }
        shots.addLast(Shot(s.copy(), p.copy(), q, t)); if (shots.size > SHOTS) shots.removeFirst()
        if (marks.size > MARKS) tidy()
        return fresh
    }
    private fun odir(o: Shot, i: Int) = o.q.rot(V3((o.s.u[i] - cx) / fx, -(o.s.v[i] - cy) / fy, -1f)).norm()
    private fun off(x: V3, p: V3, iq: Quat, s: Seen, j: Int): Float { val c = iq.rot(x - p); return if (-c.z < 0.2f) 99f else hypot(cx - fx * c.x / c.z - s.u[j], cy + fy * c.y / c.z - s.v[j]) }
    private var time = 0L
    private fun add(m: Mark, s: Seen, j: Int) { m.used = clock; m.born = time; s.mark[j] = marks.size; marks.add(m) }

    /** Marks that are known already and are seen now: their place becomes more exact, and their look from here is remembered. */
    private fun known(p: V3, q: Quat, iq: Quat) {
        for (mm in marks.indices) {
            val k = marks[mm]; val c = iq.rot(k.x - p); if (-c.z < 0.2f) continue
            val u = cx - fx * c.x / c.z; val v = cy + fy * c.y / c.z; if (u < 0 || v < 0 || u > W || v > H) continue
            var b = -1; var bs = 66
            val reach = 4f + min(8f, fx * k.size / -c.z)
            for (j in 0 until now.n) {
                if (now.mark[j] >= 0 && now.mark[j] != mm || abs(now.u[j] - u) > reach || abs(now.v[j] - v) > reach) continue
                var d = 999; for (g in 0 until k.nd) d = min(d, far(now.d, 4 * j, k.d, 4 * g)); if (d < bs) { bs = d; b = j }
            }
            if (b < 0) continue
            now.mark[b] = mm; k.good++; k.used = clock
            val ox = k.x.copy(); see(k, p, q.rot(bearing(b)).norm(), (k.x - p).len)
            if (!place(k) || (k.x - ox).len > 0.25f) k.bad += 2
            if (bs > 34 || (k.from - p).len > 0.35f * (k.x - p).len) describe(k, now, b, p)
        }
    }

    /** The mark lies on the line from [p] in the direction [d], about [z] away. */
    private fun see(m: Mark, p: V3, d: V3, z: Float) {
        val s = 0.0055f * z + 0.008f; val w = 1f / (s * s)
        val x = w * (1 - d.x * d.x); val y = w * (1 - d.y * d.y); val zz = w * (1 - d.z * d.z); val xy = -w * d.x * d.y; val xz = -w * d.x * d.z; val yz = -w * d.y * d.z
        m.a[0] += x; m.a[1] += xy; m.a[2] += xz; m.a[3] += y; m.a[4] += yz; m.a[5] += zz
        m.b[0] += x * p.x + xy * p.y + xz * p.z; m.b[1] += xy * p.x + y * p.y + yz * p.z; m.b[2] += xz * p.x + yz * p.y + zz * p.z
        m.views++
        if (m.views > 40) { for (i in 0..5) m.a[i] *= 0.8f; for (i in 0..2) m.b[i] *= 0.8f; m.views = 32 }
    }
    /** It is [z] away along [d], give or take [s]. */
    private fun depth(m: Mark, p: V3, d: V3, z: Float, s: Float) {
        val w = 1f / (s * s); val r = (p dot d) + z
        m.a[0] += w * d.x * d.x; m.a[1] += w * d.x * d.y; m.a[2] += w * d.x * d.z; m.a[3] += w * d.y * d.y; m.a[4] += w * d.y * d.z; m.a[5] += w * d.z * d.z
        m.b[0] += w * r * d.x; m.b[1] += w * r * d.y; m.b[2] += w * r * d.z
    }
    private fun place(m: Mark): Boolean {
        val a = m.a; val c0 = (a[3] * a[5] - a[4] * a[4]).toDouble(); val c1 = (a[2] * a[4] - a[1] * a[5]).toDouble(); val c2 = (a[1] * a[4] - a[2] * a[3]).toDouble()
        val det = a[0] * c0 + a[1] * c1 + a[2] * c2; if (det < 1e-3) return false
        val c3 = (a[0] * a[5] - a[2] * a[2]).toDouble(); val c4 = (a[1] * a[2] - a[0] * a[4]).toDouble(); val c5 = (a[0] * a[3] - a[1] * a[1]).toDouble()
        m.x.x = ((c0 * m.b[0] + c1 * m.b[1] + c2 * m.b[2]) / det).toFloat(); m.x.y = ((c1 * m.b[0] + c3 * m.b[1] + c4 * m.b[2]) / det).toFloat(); m.x.z = ((c2 * m.b[0] + c4 * m.b[1] + c5 * m.b[2]) / det).toFloat()
        m.size = sqrt((c0 + c3 + c5) / det).toFloat()
        m.co[0] = (c0 / det).toFloat(); m.co[1] = (c1 / det).toFloat(); m.co[2] = (c2 / det).toFloat(); m.co[3] = (c3 / det).toFloat(); m.co[4] = (c4 / det).toFloat(); m.co[5] = (c5 / det).toFloat()
        return m.size < 0.6f
    }

    private fun describe(m: Mark, s: Seen, j: Int, p: V3) {
        val g = if (m.nd < 3) m.nd++ else { m.next = 1 + m.next % 2; m.next } // the first look is kept for ever
        for (i in 0..3) m.d[4 * g + i] = s.d[4 * j + i]
        m.from.set(p)
    }

    /** Throws away marks that were wrong, or not seen for long. */
    private fun tidy() {
        marks.sortByDescending { (if (it.bad > 4 && it.bad > it.good) 0L else 1L shl 40) + it.used + 6L * min(it.good, 50) }
        while (marks.size > MARKS * 4 / 5) marks.removeAt(marks.size - 1)
        shots.clear() // they point at the old order
    }

    /** What was learnt after [t] is wrong: the place was lost without anybody noticing. */
    fun forgetSince(t: Long) { val n = marks.size; marks.removeAll { it.born > t }; if (marks.size != n) shots.clear() }

    /** Good marks for drawing: x y z each. */
    fun points(): FloatArray { val o = FloatArray(marks.size * 3); var n = 0; for (m in marks) if (m.size < 0.35f && m.bad <= m.good + 2) { o[n++] = m.x.x; o[n++] = m.x.y; o[n++] = m.x.z }; return o.copyOf(n) }

    /** Moves the whole map: turned by [yaw] around the upright, then moved by [by]. */
    fun move(yaw: Float, by: V3) {
        val t = Quat.axis(UP, yaw)
        for (m in marks) {
            m.x.set(t.rot(m.x) + by); m.from.set(t.rot(m.from) + by)
            // the uncertainty turns too: R a R'
            val a = m.a; val c = cos(yaw); val s = sin(yaw)
            val xx = a[0]; val xy = a[1]; val xz = a[2]; val yy = a[3]; val yz = a[4]; val zz = a[5]
            a[0] = c * c * xx + 2 * c * s * xz + s * s * zz; a[2] = c * s * (zz - xx) + (c * c - s * s) * xz; a[5] = s * s * xx - 2 * c * s * xz + c * c * zz
            a[1] = c * xy + s * yz; a[4] = c * yz - s * xy; a[3] = yy
            m.b[0] = a[0] * m.x.x + a[1] * m.x.y + a[2] * m.x.z; m.b[1] = a[1] * m.x.x + a[3] * m.x.y + a[4] * m.x.z; m.b[2] = a[2] * m.x.x + a[4] * m.x.y + a[5] * m.x.z
            place(m)
        }
        shots.clear()
    }
    /** Adds the marks of another map of the same room, in the same coordinates. */
    fun join(o: Atlas) { for (m in o.marks) { m.used = 0L; m.born = 0L; marks.add(m) }; shots.clear(); if (marks.size > MARKS) tidy() }

    fun save(): ByteArray {
        val b = java.io.ByteArrayOutputStream(); val d = java.io.DataOutputStream(b); d.writeInt(1)
        val l = marks.filter { it.bad <= it.good + 2 && it.size < 0.5f }.sortedByDescending { it.good }.take(4500); d.writeInt(l.size)
        for (m in l) { for (f in floatArrayOf(m.x.x, m.x.y, m.x.z, m.from.x, m.from.y, m.from.z)) d.writeFloat(f); for (f in m.a) d.writeFloat(f); d.writeByte(m.nd); for (i in 0 until m.nd * 4) d.writeLong(m.d[i]); d.writeShort(min(m.good, 30000)); d.writeShort(min(m.views, 1000)) }
        return b.toByteArray()
    }
    fun load(x: ByteArray): Boolean = try {
        val d = java.io.DataInputStream(x.inputStream()); marks.clear(); shots.clear()
        if (d.readInt() != 1) false else {
            for (i in 0 until d.readInt()) { val m = Mark(); m.x.set(V3(d.readFloat(), d.readFloat(), d.readFloat())); m.from.set(V3(d.readFloat(), d.readFloat(), d.readFloat())); for (g in 0..5) m.a[g] = d.readFloat(); m.nd = d.readByte().toInt(); for (g in 0 until m.nd * 4) m.d[g] = d.readLong(); m.good = d.readShort().toInt(); m.views = d.readShort().toInt()
                val a = m.a; m.b[0] = a[0] * m.x.x + a[1] * m.x.y + a[2] * m.x.z; m.b[1] = a[1] * m.x.x + a[3] * m.x.y + a[4] * m.x.z; m.b[2] = a[2] * m.x.x + a[4] * m.x.y + a[5] * m.x.z
                if (place(m)) marks.add(m) }
            true }
    } catch (_: Exception) { marks.clear(); false }

    fun about() = "$size marks, sees $lastSeen, knows $lastMatched ($why)"
}
