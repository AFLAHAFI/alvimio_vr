package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Tells from the camera picture whether the phone stands still.
 *
 * ARCore sometimes believes that you glide away although you do not move: in front of a plain wall, on a shiny floor, or
 * with a hand close to the camera. Everything in the room then slides. The picture knows better. When it can be laid over
 * an earlier picture by turning alone, the phone has not changed its place, whatever ARCore says.
 *
 * Works on a tiny picture and only on points with contrast, so it costs about a millisecond.
 * No Android classes here: it is tested on a computer.
 */
class Still {
    enum class Says { UNSURE, STILL, MOVES }

    companion object {
        const val W = 160
        const val H = 120
        private const val CX = 16
        private const val CY = 12
        private const val PER = 16         // points of one 10 x 10 cell
        private const val ENOUGH = 260     // fewer points than this tell nothing
        private const val STILL = 0.42f    // middle error in picture points
        private const val MOVES = 0.62f
        private const val AGE = 220_000_000L // still means: the same as this long ago
        /** One over the distances that are tried, in metres. */
        private val NEAR = floatArrayOf(1.6f, 0.9f, 0.55f, 0.35f, 0.2f)
        private const val GYRO = 0.0045f   // how much the gyro may be wrong, in rad
    }

    @Volatile var says = Says.UNSURE
        private set
    /** When the picture was taken that [says] is about. */
    @Volatile var atNs = 0L
        private set
    /** When the earlier picture was taken that this one was compared with. */
    @Volatile var fromNs = 0L
        private set
    /** When a picture last matched really well. */
    @Volatile var goodNs = 0L
        private set
    /** Middle error of the last comparison in picture points, and how many points took part. */
    @Volatile var error = 0f
        private set
    var points = 0
        private set

    /**
     * Does the way that was claimed for the phone (by ARCore) explain the picture better than standing still?
     * Well below 1: yes, it is a real step. Well above 1: no, that way is not true. 1: cannot tell.
     */
    @Volatile var claim = 1f
        private set
    /** Length of that way, in metres. */
    @Volatile var way = 0f
        private set

    private val raw = FloatArray(W * H)
    private val img = FloatArray(W * H)
    private val tmp = FloatArray(W * H)
    // the earlier picture: only its points with contrast
    private val n0 = CX * CY * PER
    private val px = FloatArray(n0); private val py = FloatArray(n0); private val pv = FloatArray(n0)
    private val gx = FloatArray(n0); private val gy = FloatArray(n0)
    private var n = 0
    private var refQ = Quat.ID
    private var refNs = 0L
    private var refP = V3()
    private val sum0 = FloatArray(12); private val sum1 = FloatArray(12 * NEAR.size); private val cnt = IntArray(12)
    private var bad = 0
    private val err = FloatArray(n0)
    private val mask = FloatArray(24)
    private var masks = 0

    /** Reads the brightness out of a camera picture that is a multiple of 160 x 120 (or wider: then its middle). */
    fun picture(y: ByteArray, w: Int, h: Int, stride: Int) {
        val s = max(1, min(w / W, h / H)); val x0 = (w - W * s) / 2; val y0 = (h - H * s) / 2
        val a = s / 4; val b = s - 1 - a
        for (r in 0 until H) {
            val p = (y0 + r * s + a) * stride + x0; val q = (y0 + r * s + b) * stride + x0
            for (c in 0 until W) {
                val i = p + c * s; val j = q + c * s
                raw[r * W + c] = ((y[i + a].toInt() and 255) + (y[i + b].toInt() and 255) + (y[j + a].toInt() and 255) + (y[j + b].toInt() and 255)) * 0.25f
            }
        }
        // a soft picture is easier to lay over another one
        for (r in 0 until H) for (c in 0 until W) { val i = r * W + c; tmp[i] = raw[i] * 0.4f + (raw[if (c > 0) i - 1 else i] + raw[if (c < W - 1) i + 1 else i]) * 0.3f }
        for (r in 0 until H) for (c in 0 until W) { val i = r * W + c; img[i] = tmp[i] * 0.4f + (tmp[if (r > 0) i - W else i] + tmp[if (r < H - 1) i + W else i]) * 0.3f }
    }

    /** Areas (left, top, right, bottom in 0..1 of the used picture) that do not belong to the room: hands and arms. */
    fun ignore(boxes: List<FloatArray>) {
        masks = min(6, boxes.size)
        for (i in 0 until masks) { val b = boxes[i]; mask[i * 4] = b[0] * W - 2; mask[i * 4 + 1] = b[1] * H - 2; mask[i * 4 + 2] = b[2] * W + 2; mask[i * 4 + 3] = b[3] * H + 2 }
    }

    private fun hidden(x: Float, y: Float): Boolean { for (i in 0 until masks) if (x > mask[i * 4] && x < mask[i * 4 + 2] && y > mask[i * 4 + 1] && y < mask[i * 4 + 3]) return true; return false }

    /** Compares the picture. [q], [p]: where the camera looks (x right, y up in the picture) and where it is, as ARCore says. [fx], [fy], [cx], [cy]: its lens, for 160 x 120. */
    fun look(q: Quat, p: V3, fx: Float, fy: Float, cx: Float, cy: Float, tNs: Long) {
        atNs = tNs
        if (n < ENOUGH || tNs - refNs > 20_000_000_000L) { says = if (n == 0) Says.UNSURE else says; keep(q, p, tNs); if (n < ENOUGH) says = Says.UNSURE; return }
        // turn from the earlier picture into this one
        val r0 = (q.inv() * refQ).norm()
        var rot = r0
        var gain = 1f; var bias = 0f
        var used = 0
        val turned = 2 * sqrt(r0.x * r0.x + r0.y * r0.y + r0.z * r0.z)
        // a longer turn may be more wrong
        val sg = GYRO + 0.012f * turned
        var tx = 0f; var ty = 0f; var tz = 0f
        val own = if (abs(r0.z) > 0.08f) 0.5f else 0.25f // rolled far: the earlier slopes point elsewhere
        val a = DoubleArray(36); val b = DoubleArray(6)
        for (it in 0..6) {
            val last = it == 6
            val m00: Float; val m01: Float; val m02: Float; val m10: Float; val m11: Float; val m12: Float; val m20: Float; val m21: Float; val m22: Float
            run { val x = rot.rot(V3(1f, 0f, 0f)); val y = rot.rot(V3(0f, 1f, 0f)); val z = rot.rot(V3(0f, 0f, 1f)); m00 = x.x; m10 = x.y; m20 = x.z; m01 = y.x; m11 = y.y; m21 = y.z; m02 = z.x; m12 = z.y; m22 = z.z }
            a.fill(0.0); b.fill(0.0); used = 0
            val cut = if (it < 2) 4f else if (it < 4) 2f else 1.2f
            for (i in 0 until n) {
                val rx = (px[i] - cx) / fx; val ry = -(py[i] - cy) / fy
                val x = m00 * rx + m01 * ry - m02; val y = m10 * rx + m11 * ry - m12; val z = -(m20 * rx + m21 * ry - m22)
                if (z < 0.2f) continue
                val u = cx + fx * x / z; val v = cy - fy * y / z
                if (u < 1.5f || v < 1.5f || u > W - 2.5f || v > H - 2.5f || hidden(u, v)) continue
                val c = u.toInt(); val r = v.toInt(); val f = u - c; val g = v - r; val k = r * W + c
                val p = (img[k] * (1 - f) + img[k + 1] * f) * (1 - g) + (img[k + W] * (1 - f) + img[k + W + 1] * f) * g
                val e = p - (pv[i] * gain + bias)
                val gg = sqrt(gx[i] * gx[i] + gy[i] * gy[i])
                val d = abs(e) / (gg + 1f) // how many points it is off, across the edge
                if (last) { err[used++] = d; continue }
                used++
                val w = (if (d < cut) 1f else (cut / d) * (cut / d)) / (gg + 4f)
                // the slope of the picture here, from both pictures
                val ix = (img[k + 1] - img[k - 1]) * own + gx[i] * (1f - 2 * own); val iy = (img[k + W] - img[k - W]) * own + gy[i] * (1f - 2 * own)
                // moving the point by a small turn around the camera's axes
                val xx = x / z; val yy = y / z
                val j0 = ix * (fx * xx * yy) + iy * (-fy * (1 + yy * yy))
                val j1 = ix * (-fx * (1 + xx * xx)) + iy * (fy * xx * yy)
                val j2 = ix * (-fx * yy) + iy * (-fy * xx)
                // names: j[0..2] turn, j[3] gain, j[4] bias
                jj[0] = j0; jj[1] = j1; jj[2] = j2; jj[3] = -pv[i] * 0.01f; jj[4] = -1f
                for (s in 0..4) { b[s] -= (w * jj[s] * e).toDouble(); for (t in s..4) a[s * 6 + t] += (w * jj[s] * jj[t]).toDouble() }
            }
            if (used < ENOUGH) break
            if (last) break
            for (s in 0..4) for (t in 0 until s) a[s * 6 + t] = a[t * 6 + s]
            // the gyro's opinion, as strong as a typical point field
            var tr = 0.0; for (s in 0..2) tr += a[s * 7]
            val pg = tr / 3 * 0.35 * (0.0045f / sg) * (0.0045f / sg)
            a[0] += pg; a[7] += pg; a[14] += pg; b[0] -= pg * tx; b[1] -= pg * ty; b[2] -= pg * tz
            a[21] += 1.0; b[3] -= (gain - 1f) * 100.0; a[28] += 0.01; a[35] = 1.0
            if (!RoomMap.solve(a, b, 6)) break
            val wx = b[0].toFloat(); val wy = b[1].toFloat(); val wz = b[2].toFloat()
            gain = (gain + b[3].toFloat() * 0.01f).coerceIn(0.4f, 2.5f); bias += b[4].toFloat()
            tx += wx; ty += wy; tz += wz
            val l = sqrt(wx * wx + wy * wy + wz * wz)
            if (l > 1e-7f) rot = (Quat.axis(V3(wx, wy, wz), l) * rot).norm()
        }
        points = used
        fromNs = refNs
        if (used >= ENOUGH) check(rot, r0, q.inv().rot(refP - p), gain, bias, fx, fy, cx, cy)
        if (used < ENOUGH) { claim = 1f // looks somewhere else, or a hand hides the room: start again from here, the phone has not said that it moved
            keep(q, p, tNs); if (n < ENOUGH) says = Says.UNSURE
            return
        }
        java.util.Arrays.sort(err, 0, used)
        val off = sqrt(tx * tx + ty * ty + tz * tz)
        // a step to the side looks like a turn that the gyro has not felt
        error = err[used / 2] + max(0f, off - 2f * sg) * fx * 0.5f
        val wide = err[(used * 3) / 4]
        if (error < STILL && wide < 1.1f) { bad = 0; if (error < 0.28f) goodNs = tNs; if (says != Says.STILL && tNs - refNs > AGE) { says = Says.STILL; keep(q, p, tNs); goodNs = tNs; if (n < ENOUGH) says = Says.UNSURE; return } }
        else if (error > MOVES || wide > 1.6f) { if (++bad >= 2 || error > 1.1f || says != Says.STILL) { says = Says.MOVES; keep(q, p, tNs) } }
        // turned far: go on with a newer picture
        if (says == Says.STILL && bad == 0 && used < n * 0.6f) { keep(q, p, tNs); if (n < ENOUGH) says = Says.UNSURE }
    }
    private val jj = FloatArray(5)

    /** Lays the earlier picture over this one twice: once only turned, once also moved by [d], and compares. */
    private fun check(rot: Quat, r0: Quat, d: V3, gain: Float, bias: Float, fx: Float, fy: Float, cx: Float, cy: Float) {
        way = d.len
        if (way < 0.012f) { claim = 1f; return }
        sum0.fill(0f); sum1.fill(0f); cnt.fill(0)
        fun at(x: Float, y: Float, z: Float, i: Int): Float { // error in picture points, or -1
            if (z < 0.2f) return -1f
            val u = cx + fx * x / z; val v = cy - fy * y / z
            if (u < 1.5f || v < 1.5f || u > W - 2.5f || v > H - 2.5f || hidden(u, v)) return -1f
            val c = u.toInt(); val r = v.toInt(); val f = u - c; val g = v - r; val k = r * W + c
            val e = (img[k] * (1 - f) + img[k + 1] * f) * (1 - g) + (img[k + W] * (1 - f) + img[k + W + 1] * f) * g - (pv[i] * gain + bias)
            return min(abs(e) / (sqrt(gx[i] * gx[i] + gy[i] * gy[i]) + 1f), 2.5f)
        }
        val a = arrayOf(rot.rot(V3(1f, 0f, 0f)), rot.rot(V3(0f, 1f, 0f)), rot.rot(V3(0f, 0f, 1f)))
        val b = arrayOf(r0.rot(V3(1f, 0f, 0f)), r0.rot(V3(0f, 1f, 0f)), r0.rot(V3(0f, 0f, 1f)))
        var i = 0
        while (i < n) {
            val x = (px[i] - cx) / fx; val y = -(py[i] - cy) / fy; val m = a[0]; val o = a[1]; val q = a[2]
            val e = at(m.x * x + o.x * y - q.x, m.y * x + o.y * y - q.y, -(m.z * x + o.z * y - q.z), i)
            if (e >= 0f) {
                val s = min(3, px[i].toInt() / 40) + 4 * min(2, py[i].toInt() / 40)
                sum0[s] += e; cnt[s]++
                val g = b[0]; val h = b[1]; val l = b[2]
                val x1 = g.x * x + h.x * y - l.x; val y1 = g.y * x + h.y * y - l.y; val z1 = -(g.z * x + h.z * y - l.z)
                for (t in NEAR.indices) { val r = NEAR[t]; val w = at(x1 + d.x * r, y1 + d.y * r, z1 - d.z * r, i); sum1[s * NEAR.size + t] += if (w >= 0f) w else 1f }
            }
            i += 2
        }
        var s0 = 0f; var s1 = 0f; var c = 0
        for (s in 0 until 12) if (cnt[s] > 12) { s0 += sum0[s]; c += cnt[s]; var m = 1e9f; for (t in NEAR.indices) m = min(m, sum1[s * NEAR.size + t]); s1 += m }
        claim = if (c < 100) 1f else (s1 / c + 0.05f) / (s0 / c + 0.05f)
    }

    fun forget() { n = 0; claim = 1f; says = Says.UNSURE; bad = 0 }

    /** Remembers this picture: in every cell the points with the most contrast. */
    private fun keep(q: Quat, p: V3, tNs: Long) {
        refQ = q; refP = p.copy(); refNs = tNs; bad = 0; n = 0
        val ch = W / CX; val cv = H / CY
        for (r in 0 until CY) for (c in 0 until CX) {
            var m = 0f
            for (y in max(2, r * cv) until min(H - 2, (r + 1) * cv)) for (x in max(2, c * ch) until min(W - 2, (c + 1) * ch)) {
                val i = y * W + x; val a = img[i + 1] - img[i - 1]; val b = img[i + W] - img[i - W]; tmp[i] = a * a + b * b; if (tmp[i] > m) m = tmp[i]
            }
            if (m < 4 * 1.6f * 1.6f) continue
            val lim = max(m * 0.16f, 4 * 1.2f * 1.2f); var k = 0
            var y = max(2, r * cv)
            while (y < min(H - 2, (r + 1) * cv) && k < PER) {
                var x = max(2, c * ch) + (y and 1)
                while (x < min(W - 2, (c + 1) * ch) && k < PER) {
                    val i = y * W + x
                    if (tmp[i] >= lim && !hidden(x.toFloat(), y.toFloat())) {
                        px[n] = x.toFloat(); py[n] = y.toFloat(); pv[n] = img[i]; gx[n] = (img[i + 1] - img[i - 1]) / 2; gy[n] = (img[i + W] - img[i - W]) / 2; n++; k++
                    }
                    x += 2
                }
                y++
            }
        }
    }
}
