package com.alvimio.vision

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One hand cut out of the camera picture that the hand AI looked at: a small colour picture and, in a coarser grid,
 * four numbers per cell. The GPU turns them into the edge of the hand: alpha = rgb · (a,b,c) + d.
 */
class Cut {
    /** Place in the upright picture, in pixels. */
    var x = 0; var y = 0; var w = 0; var h = 0
    /** Size of the whole upright picture. */
    var picW = 1; var picH = 1
    /** The four corners (left top, right top, left bottom, right bottom) in the camera's own picture 0..1, then on the screen. */
    val corner = FloatArray(8)
    /** Grid cells, and picture pixels per cell. */
    var gw = 0; var gh = 0; var cell = 4
    val color: IntBuffer = ByteBuffer.allocateDirect(MAX_W * MAX_H * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    val edge: FloatBuffer = ByteBuffer.allocateDirect(GRID * GRID * 16).order(ByteOrder.nativeOrder()).asFloatBuffer()

    companion object { const val MAX_W = 640; const val MAX_H = 480; const val GRID = 128 }
}

/**
 * Finds the clean edge of a hand. Works on the same picture as the hand AI, so the hand and its edge always fit together.
 *  1. a soft shape around the finger bones, with real finger widths
 *  2. colours: is this spot more like the skin or more like the room around the hand?
 *  3. a guided filter (He, Sun, Tang 2010) that pulls the edge of the shape onto the edge in the picture
 * No Android classes here, so it can be tested on a computer. One object per thread: the buffers are reused.
 */
class Cutout {
    private val n = Cut.GRID * Cut.GRID
    private val dist = FloatArray(n)
    private val arm = FloatArray(n)
    private val ev = FloatArray(n)
    private val img = Array(3) { FloatArray(n) }
    private val a = FloatArray(n)
    private val mean = Array(3) { FloatArray(n) }
    private val cov = Array(3) { FloatArray(n) }
    private val vars = Array(6) { FloatArray(n) }
    private val ma = FloatArray(n)
    private val out = Array(4) { FloatArray(n) }
    private val t1 = FloatArray(n)
    private val t2 = FloatArray(n)
    private val row = IntArray(Cut.MAX_W)
    private val px = FloatArray(21); private val py = FloatArray(21)
    private val skin = Colours(2)
    private val room = Colours(4)
    private var gw = 0; private var gh = 0

    /** [xy] are the 21 points in the upright picture (0..1), [palm] is the length of the palm in pixels. Null when it makes no sense. */
    fun make(pic: IntArray, w: Int, h: Int, xy: FloatArray, palm: Float, cut: Cut): Cut? {
        if (palm < 14f) return null
        for (i in 0..20) { px[i] = xy[2 * i] * w; py[i] = xy[2 * i + 1] * h }

        // the part of the picture that is needed
        var bx = px[0] - (px[5] + px[9] + px[13] + px[17]) / 4; var by = py[0] - (py[5] + py[9] + py[13] + py[17]) / 4
        val bl = max(1f, hypot(bx, by)); bx /= bl; by /= bl
        var l = 1e9f; var t = 1e9f; var r = -1e9f; var b = -1e9f
        for (i in 0..20) { l = min(l, px[i]); r = max(r, px[i]); t = min(t, py[i]); b = max(b, py[i]) }
        val m = palm * 0.5f
        l -= m; t -= m; r += m; b += m
        val ex = px[0] + bx * palm * ARM; val ey = py[0] + by * palm * ARM; val em = palm * 1.5f
        l = min(l, ex - em); r = max(r, ex + em); t = min(t, ey - em); b = max(b, ey + em)
        l = max(l, 0f); t = max(t, 0f); r = min(r, w.toFloat()); b = min(b, h.toFloat())
        val q = max(Math.round(palm / 30f), (max(r - l, b - t) / (Cut.GRID - 2)).toInt() + 1).coerceIn(1, 10)
        val x0 = l.toInt().coerceIn(0, w - 1) / q * q; val y0 = t.toInt().coerceIn(0, h - 1) / q * q
        gw = min((min(r.toInt() + 1, w) - x0) / q, min(Cut.GRID, Cut.MAX_W / q)); gh = min((min(b.toInt() + 1, h) - y0) / q, min(Cut.GRID, Cut.MAX_H / q))
        if (gw < 12 || gh < 12) return null
        val c = gw * gh
        for (i in 0..20) { px[i] = (px[i] - x0) / q - 0.5f; py[i] = (py[i] - y0) / q - 0.5f }
        val u = palm / q

        shrink(pic, w, x0, y0, q)
        java.util.Arrays.fill(dist, 0, c, FAR); java.util.Arrays.fill(arm, 0, c, FAR)
        var i = 0
        while (i < BONES.size) { stick(dist, px[BONES[i]], py[BONES[i]], px[BONES[i + 1]], py[BONES[i + 1]], WIDE[i / 2] * u, 6f); i += 2 }

        // colours of the skin, and of the room close to the hand but not where the arm probably is
        stick(arm, px[0], py[0], px[0] + bx * u * ARM, py[0] + by * u * ARM, 0.45f * u, 1.5f)
        skin.clear(); room.clear()
        val step = max(1, c / 3000)
        i = 0
        while (i < c) {
            if (dist[i] < 0.6f) skin.add(img[0][i], img[1][i], img[2][i]) else if (dist[i] > 1.9f && dist[i] < 6f && arm[i] > 1f) room.add(img[0][i], img[1][i], img[2][i])
            i += step
        }
        var sure = 0f
        if (skin.count > 10 && room.count > 10) {
            skin.group(); room.group()
            sure = ((skin.apart(room) - 7f) / 14f).coerceIn(0f, 1f)
            for (k in 0 until c) ev[k] = ((room.near(img[0][k], img[1][k], img[2][k]) - skin.near(img[0][k], img[1][k], img[2][k])) / 8f).coerceIn(-1f, 1f)
        } else java.util.Arrays.fill(ev, 0, c, 0f)

        // the arm: turn a stick around the wrist until it lies on skin
        var best = -9f; var ax = bx; var ay = by
        if (sure > 0.05f) for (k in -5..5) {
            val an = k * 0.27f; val dx = bx * cos(an) - by * sin(an); val dy = bx * sin(an) + by * cos(an)
            var sum = 0f; var cnt = 0
            var s = 0.3f
            while (s < 1.75f) { for (o in -1..1) {
                val gx = (px[0] + (dx * s - dy * o * 0.15f) * u).toInt(); val gy = (py[0] + (dy * s + dx * o * 0.15f) * u).toInt()
                if (gx in 0 until gw && gy in 0 until gh) { sum += ev[gy * gw + gx]; cnt++ }
            }; s += 0.12f }
            val v = (if (cnt > 5) sum / cnt else 0f) - abs(k) * 0.02f
            if (v > best) { best = v; ax = dx; ay = dy }
        }
        val long = if (best > 0.3f && sure > 0.1f) ARM else 0.35f
        java.util.Arrays.fill(arm, 0, c, FAR)
        stick(arm, px[0], py[0], px[0] + ax * u * long, py[0] + ay * u * long, 0.3f * u, 2.4f)

        for (k in 0 until c) {
            val d = min(dist[k], arm[k] + 0.25f)
            dist[k] = d
            a[k] = if (d > 2.1f) 0f else ((((1.02f - d) * 3f).coerceIn(-3f, 2f) + ev[k] * 1.6f * sure) * 0.55f + 0.5f).coerceIn(0f, 1f)
        }
        guide(c, 4)

        // to the GPU, for colours 0..1 in red, green, blue
        cut.x = x0; cut.y = y0; cut.w = gw * q; cut.h = gh * q; cut.picW = w; cut.picH = h; cut.gw = gw; cut.gh = gh; cut.cell = q
        val e = cut.edge; e.clear()
        for (k in 0 until c) {
            val lim = ((2f - dist[k]) / 0.3f).coerceIn(0f, 1f) * 255f
            val y1 = out[0][k]; val r1 = out[1][k]; val b1 = out[2][k]
            e.put((KY * .299f * y1 + .5f * r1 - .1687f * b1) * lim); e.put((KY * .587f * y1 - .4187f * r1 - .3313f * b1) * lim); e.put((KY * .114f * y1 - .0813f * r1 + .5f * b1) * lim)
            e.put(out[3][k] * lim / 255f)
        }
        e.flip()
        val co = cut.color; co.clear()
        for (yy in 0 until cut.h) { System.arraycopy(pic, (y0 + yy) * w + x0, row, 0, cut.w); co.put(row, 0, cut.w) }
        co.flip()
        return cut
    }

    /** Average colour of every cell, as brightness (weighted less, because of shadows), red and blue difference. */
    private fun shrink(pic: IntArray, w: Int, x0: Int, y0: Int, q: Int) {
        val s = max(1, q / 2)
        for (gy in 0 until gh) for (gx in 0 until gw) {
            var r = 0; var g = 0; var b = 0; var c = 0
            var yy = y0 + gy * q + (s shr 1)
            val ye = y0 + gy * q + q
            while (yy < ye) {
                var p = yy * w + x0 + gx * q + (s shr 1); val pe = yy * w + x0 + gx * q + q
                while (p < pe) { val v = pic[p]; r += v and 255; g += v shr 8 and 255; b += v shr 16 and 255; c++; p += s }
                yy += s
            }
            if (c == 0) { val v = pic[(y0 + gy * q) * w + x0 + gx * q]; r = v and 255; g = v shr 8 and 255; b = v shr 16 and 255; c = 1 }
            val k = gy * gw + gx; val fr = r.toFloat() / c; val fg = g.toFloat() / c; val fb = b.toFloat() / c
            img[0][k] = KY * (.299f * fr + .587f * fg + .114f * fb); img[1][k] = .5f * fr - .4187f * fg - .0813f * fb; img[2][k] = -.1687f * fr - .3313f * fg + .5f * fb
        }
    }

    /** Distance to a bone, in finger widths, up to [reach] widths away. */
    private fun stick(d: FloatArray, ax: Float, ay: Float, bx: Float, by: Float, r: Float, reach: Float) {
        val m = r * reach
        val xa = max(0, (min(ax, bx) - m).toInt()); val xb = min(gw - 1, (max(ax, bx) + m).toInt() + 1)
        val ya = max(0, (min(ay, by) - m).toInt()); val yb = min(gh - 1, (max(ay, by) + m).toInt() + 1)
        val dx = bx - ax; val dy = by - ay; val il = 1f / max(1e-3f, dx * dx + dy * dy); val ir = 1f / r
        for (y in ya..yb) {
            var k = y * gw + xa
            for (x in xa..xb) {
                val vx = x - ax; val vy = y - ay
                var t = (vx * dx + vy * dy) * il
                if (t < 0f) t = 0f else if (t > 1f) t = 1f
                val ex = vx - t * dx; val ey = vy - t * dy
                val e = sqrt(ex * ex + ey * ey) * ir
                if (e < d[k]) d[k] = e
                k++
            }
        }
    }

    private fun guide(c: Int, r: Int) {
        for (i in 0..2) box(img[i], mean[i], r)
        box(a, ma, r)
        for (i in 0..2) { val s = img[i]; for (k in 0 until c) t2[k] = s[k] * a[k]; box(t2, cov[i], r) }
        var v = 0
        for (i in 0..2) for (j in i..2) { val s = img[i]; val z = img[j]; for (k in 0 until c) t2[k] = s[k] * z[k]; box(t2, vars[v++], r) }
        val (m0, m1, m2) = mean
        for (k in 0 until c) {
            val x = m0[k]; val y = m1[k]; val z = m2[k]; val p = ma[k]
            val aa = vars[0][k] - x * x + EPS; val ab = vars[1][k] - x * y; val ac = vars[2][k] - x * z
            val bb = vars[3][k] - y * y + EPS; val bc = vars[4][k] - y * z; val cc = vars[5][k] - z * z + EPS
            val c0 = cov[0][k] - x * p; val c1 = cov[1][k] - y * p; val c2 = cov[2][k] - z * p
            val i00 = bb * cc - bc * bc; val i01 = ac * bc - ab * cc; val i02 = ab * bc - ac * bb
            val id = 1f / (aa * i00 + ab * i01 + ac * i02)
            val i11 = aa * cc - ac * ac; val i12 = ab * ac - aa * bc; val i22 = aa * bb - ab * ab
            val a0 = (i00 * c0 + i01 * c1 + i02 * c2) * id; val a1 = (i01 * c0 + i11 * c1 + i12 * c2) * id; val a2 = (i02 * c0 + i12 * c1 + i22 * c2) * id
            cov[0][k] = a0; cov[1][k] = a1; cov[2][k] = a2; vars[0][k] = p - a0 * x - a1 * y - a2 * z
        }
        for (i in 0..2) box(cov[i], out[i], r)
        box(vars[0], out[3], r)
    }

    /** Average of a square around every cell; the time does not depend on its size. */
    private fun box(s: FloatArray, d: FloatArray, r: Int) {
        val w = gw; val h = gh; val t = t1; val iv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val o = y * w
            var sum = s[o] * (r + 1)
            for (i in 1..r) sum += s[o + min(i, w - 1)]
            for (x in 0 until w) { t[o + x] = sum * iv; sum += s[o + min(x + r + 1, w - 1)] - s[o + max(x - r, 0)] }
        }
        for (x in 0 until w) t2x[x] = t[x] * (r + 1)
        for (i in 1..r) { val o = min(i, h - 1) * w; for (x in 0 until w) t2x[x] += t[o + x] }
        for (y in 0 until h) {
            val o = y * w; val add = min(y + r + 1, h - 1) * w; val sub = max(y - r, 0) * w
            for (x in 0 until w) { d[o + x] = t2x[x] * iv; t2x[x] += t[add + x] - t[sub + x] }
        }
    }
    private val t2x = FloatArray(Cut.GRID)

    /** A few typical colours of some spots. */
    private class Colours(val k: Int) {
        private val s = FloatArray(1200)
        var count = 0; private set
        private val c = FloatArray(k * 3)
        private val sum = FloatArray(k * 4)
        private var used = 0
        fun clear() { count = 0; seen = 0 }
        private var seen = 0
        fun add(a: Float, b: Float, d: Float) {
            // keeps an even spread when there are more spots than places
            val at = if (count < 400) count++ else { seen++; if (seen % 3 != 0) return; (seen * 7) % 400 }
            s[3 * at] = a; s[3 * at + 1] = b; s[3 * at + 2] = d
        }
        fun group() {
            used = 1
            c[0] = s[0]; c[1] = s[1]; c[2] = s[2]
            while (used < k) { // start with the spot that is farthest from all others so far
                var far = 9f; var fi = -1
                for (i in 0 until count) { val d = near2(s[3 * i], s[3 * i + 1], s[3 * i + 2]); if (d > far) { far = d; fi = i } }
                if (fi < 0) break
                for (j in 0..2) c[3 * used + j] = s[3 * fi + j]
                used++
            }
            repeat(5) {
                java.util.Arrays.fill(sum, 0f)
                for (i in 0 until count) {
                    var b = 0; var bd = 1e18f
                    for (j in 0 until used) { val d = d2(i, j); if (d < bd) { bd = d; b = j } }
                    sum[4 * b] += s[3 * i]; sum[4 * b + 1] += s[3 * i + 1]; sum[4 * b + 2] += s[3 * i + 2]; sum[4 * b + 3] += 1f
                }
                for (j in 0 until used) if (sum[4 * j + 3] > 0f) for (m in 0..2) c[3 * j + m] = sum[4 * j + m] / sum[4 * j + 3]
            }
        }
        private fun d2(i: Int, j: Int): Float { val x = s[3 * i] - c[3 * j]; val y = s[3 * i + 1] - c[3 * j + 1]; val z = s[3 * i + 2] - c[3 * j + 2]; return x * x + y * y + z * z }
        private fun near2(a: Float, b: Float, d: Float): Float {
            var m = 1e18f
            for (j in 0 until used) { val x = a - c[3 * j]; val y = b - c[3 * j + 1]; val z = d - c[3 * j + 2]; val e = x * x + y * y + z * z; if (e < m) m = e }
            return m
        }
        fun near(a: Float, b: Float, d: Float) = sqrt(near2(a, b, d))
        /** Middle distance of these spots from the colours of [o]. */
        fun apart(o: Colours): Float {
            val d = FloatArray(count) { o.near(s[3 * it], s[3 * it + 1], s[3 * it + 2]) }
            d.sort(); return d[count / 2]
        }
    }

    companion object {
        /** Length of the palm in the picture, in pixels, from the points and their real size in metres. */
        fun palm(xy: FloatArray, world: FloatArray, w: Int, h: Int): Float {
            var ax = 0f; var ay = 0f; var bx = 0f; var by = 0f
            for (i in 0..20) { ax += xy[2 * i] * w; ay += xy[2 * i + 1] * h; bx += world[3 * i]; by += world[3 * i + 1] }
            ax /= 21; ay /= 21; bx /= 21; by /= 21
            var n = 0f; var d = 0f
            for (i in 0..20) { val x = world[3 * i] - bx; val y = world[3 * i + 1] - by; n += (xy[2 * i] * w - ax) * x + (xy[2 * i + 1] * h - ay) * y; d += x * x + y * y }
            val x = world[0] - world[27]; val y = world[1] - world[28]; val z = world[2] - world[29]
            return if (d > 1e-8f) n / d * max(0.03f, sqrt(x * x + y * y + z * z)) else 0f
        }

        private const val FAR = 9f
        private const val EPS = 60f
        private const val KY = .45f
        /** Length of the arm that is cut out too, in palm lengths. */
        private const val ARM = 3f
        private val BONES = intArrayOf(1, 2, 2, 3, 3, 4, 5, 6, 6, 7, 7, 8, 9, 10, 10, 11, 11, 12, 13, 14, 14, 15, 15, 16, 17, 18, 18, 19, 19, 20,
            0, 1, 0, 5, 0, 9, 0, 13, 0, 17, 5, 9, 9, 13, 13, 17, 1, 5)
        /** Half widths in palm lengths, measured on real hands. */
        private val WIDE = floatArrayOf(.16f, .135f, .105f, .115f, .108f, .102f, .115f, .108f, .102f, .11f, .102f, .096f, .1f, .092f, .09f,
            .2f, .2f, .2f, .2f, .2f, .13f, .13f, .13f, .16f)
    }
}
