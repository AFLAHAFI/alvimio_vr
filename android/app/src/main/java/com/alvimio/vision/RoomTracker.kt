package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Finds out how the phone moves through the room by watching the camera picture, for phones without ARCore.
 *
 * It picks small spots with good contrast and remembers how each one looked. In every new picture it finds the spots
 * again and works out from where they must have been seen. When the phone has moved far enough, it remembers the picture,
 * picks new spots, and works out how far away they all are, see [RoomMap].
 * The gyro, when there is one, tells the turning; the picture then only corrects its slow drift.
 *
 * When the picture can be explained by turning alone, the phone stands still and its place does not change at all. So
 * windows do not creep away while you stand or sit, and small swaying always ends at exactly the same place.
 *
 * One camera cannot measure real metres, so distances are a good guess: the room is taken to be about 2 m away.
 * No Android classes here: it is tested on a computer with a drawn room.
 */
class RoomTracker {
    companion object {
        const val W = 320
        const val H = 240
        private const val LV = Spot.LV
        private const val R = Spot.R     // a spot is 9 x 9 points
        private const val N = Spot.N
        private const val CX = 8
        private const val CY = 6
        private const val CELL = 40
        private const val MIN_SPOTS = 10
        private const val MAX = 260
        private const val FAR = 0.5f     // first guess: 1 / 2 m
        private const val TURN = 0.0006f // how much the gyro can be wrong from one picture to the next, in rad
    }

    // ---- result
    val pos = V3()
    var q = Quat.ID
        private set
    /** Enough spots are found, so [pos] can be trusted. */
    var ok = false
        private set
    var spots = 0
        private set
    /** How often the room was lost and learned again. */
    var restarts = 0
        private set
    var speed = V3()
        private set
    val standing: Boolean get() = resting

    /** Turns the gyro's direction into the one the picture shows. */
    var corr = Quat.ID
        private set
    private val list = ArrayList<Spot>()
    private val map = RoomMap()
    private var restKey: Key? = null; private var restOff = V3()
    private val img = Array(LV) { FloatArray((W shr it) * (H shr it)) }
    private var fx = 1f; private var fy = 1f
    private var lastT = 0L
    private var first = true
    private var weak = 0
    private val mask = FloatArray(24)
    private var masks = 0
    private var small = FloatArray(40 * 30); private var smallOld = FloatArray(40 * 30)
    /** The place where the phone stands still, or stood last. */
    private val rest = V3()
    private var resting = true
    private var pushed = 0
    // a place where it may be standing now, and since when
    private val maybe = V3()
    private var maybeT = 0L
    private var lastGyro: Quat? = null

    /** Without a gyro: where up is, at the start. */
    fun level(up: Quat) { if (first) q = up }

    /** Turns the picture for a sensor that is mounted the other way round and makes it 320 points wide. */
    fun picture(y: ByteArray, w: Int, h: Int, stride: Int, flip: Boolean) {
        val o = img[0]; val s = max(1, w / W); val x0 = (w - W * s) / 2; val y0 = (h - H * s) / 2
        val two = s >= 2
        for (r in 0 until H) {
            var i = (if (flip) H - 1 - r else r) * W + (if (flip) W - 1 else 0); val di = if (flip) -1 else 1
            var a = (y0 + r * s) * stride + x0
            for (c in 0 until W) {
                o[i] = if (two) ((y[a].toInt() and 255) + (y[a + 1].toInt() and 255) + (y[a + stride].toInt() and 255) + (y[a + stride + 1].toInt() and 255)) * 0.25f else (y[a].toInt() and 255).toFloat()
                i += di; a += s
            }
        }
        for (l in 1 until LV) {
            val a = img[l - 1]; val b = img[l]; val pw = W shr (l - 1); val nw = W shr l; val nh = H shr l
            for (r in 0 until nh) { var k = r * 2 * pw; var i = r * nw; for (c in 0 until nw) { b[i++] = (a[k] + a[k + 1] + a[k + pw] + a[k + pw + 1]) * 0.25f; k += 2 } }
        }
    }

    /** Counted steps move the place while the picture says nothing. */
    fun carry(by: V3) { if (ok || first) return; pos.set(pos + by); rest.set(rest + by); maybe.set(maybe + by) }

    /** Debug: the picture as it is used. */
    fun gray() = IntArray(W * H) { val v = img[0][it].toInt().coerceIn(0, 255); -0x1000000 or v * 0x10101 }

    /** Areas (left, top, right, bottom in 0..1) that do not belong to the room, such as your hands. At most 6. */
    fun ignore(boxes: List<FloatArray>) {
        masks = min(6, boxes.size)
        for (i in 0 until masks) { mask[i * 4] = boxes[i][0] * W; mask[i * 4 + 1] = boxes[i][1] * H; mask[i * 4 + 2] = boxes[i][2] * W; mask[i * 4 + 3] = boxes[i][3] * H }
    }

    private fun hidden(x: Float, y: Float): Boolean { for (i in 0 until masks) if (x > mask[i * 4] - 6 && x < mask[i * 4 + 2] + 6 && y > mask[i * 4 + 1] - 6 && y < mask[i * 4 + 3] + 6) return true; return false }

    /**
     * Looks at the picture given with [picture]. [tanX], [tanY]: half the view of the whole picture.
     * [gyro]: where the phone looked when the picture was taken, or null without a gyro.
     */
    fun track(tanX: Float, tanY: Float, gyro: Quat?, tNs: Long) {
        fx = W / 2 / tanX; fy = H / 2 / tanY
        val dt = if (lastT == 0L) 0.033f else ((tNs - lastT) / 1e9f).coerceIn(0.005f, 0.3f)
        lastT = tNs
        if (first) { first = false; if (gyro == null) shrink() else q = gyro; remember(gyro, tNs); return }

        // 1. guess
        val guess: Quat = if (gyro != null) (corr * gyro).norm() else { shrink(); q * turnGuess() }
        val q0 = guess
        var c = pos + speed * dt
        val from = pos.copy()

        // 2. find the spots again
        val ri = q0.inv()
        var n = 0
        for (s in list) {
            s.seen = false
            val y = ri.rot((s.o - c) * s.rho + s.d)
            if (y.z > -0.05f) continue // behind: it will be seen again when you turn back
            val u = W / 2 + fx * y.x / -y.z; val v = H / 2 - fy * y.y / -y.z
            if (u < 8 || v < 8 || u > W - 9 || v > H - 9) continue
            if (hidden(u, v)) continue
            if (find(s, u, v, q0, 1f / max(0.2f, -y.z))) { if (hidden(s.u, s.v)) { s.bad += 3; continue }; s.seen = true; n++ } else s.bad++
        }

        // 3. from where must they have been seen?
        val spin = if (gyro != null) (lastGyro?.let { val d = it.inv() * gyro; 2 * sqrt(d.x * d.x + d.y * d.y + d.z * d.z) } ?: 0f) else 0f
        lastGyro = gyro
        // how far the turn may differ from the gyro, in rad: a little, and more in a fast turn, when the times of picture and gyro matter
        val sg = if (gyro != null) TURN + 0.25f * spin else 0.2f
        var rot = q0
        var good = 0
        var still = false
        var sharp = true // the spots fit well enough to add new ones
        if (n >= MIN_SPOTS) {
            val r = pose(rest, q0, sg, false)
            if (resting) {
                sharp = r.half < 0.5f
                var off = r.half > 1.3f
                if (!off && r.half > 0.5f) { val m = pose(rest, q0, sg, true); off = m.half < r.half * 0.5f && (m.c - rest).len > 0.02f }
                pushed = if (off) pushed + 1 else 0
                // Without a gyro a step looks almost like a turn, and a wrong step would make the windows fly away. So then
                // the windows only keep their direction; after a real walk the room is learned again.
                still = pushed < 3 || gyro == null
                if (gyro == null && pushed > 25) { pushed = 0; list.clear() }
                if (!still) { resting = false; pushed = 0; maybe.set(pos); maybeT = tNs }
            } else if (r.half < 0.7f && r.good > n * 0.6f) { still = true; resting = true; pushed = 0 } // back where it stood
            if (still) { c = rest.copy(); rot = if (pushed == 0 || gyro == null) r.q else q0; good = if (pushed == 0) r.good else max(r.good, MIN_SPOTS) } else {
                val m = pose(c, q0, sg, true)
                c = m.c; rot = m.q; good = m.good
                // the spots do not move against a fixed place any more: this is where it stands now
                if (pose(maybe, q0, sg, false).half > 0.6f) { maybe.set(c); maybeT = tNs }
                else if (tNs - maybeT > 450_000_000L) { stand(maybe); c = maybe.copy() }
            }
        }
        if (good < MIN_SPOTS || good < n / 3 || (c - from).len > 0.35f) {
            // too little to see (dark, a white wall, a hand in front): keep the place, trust the gyro
            weak++
            speed = V3()
            q = q0
            ok = weak < 6 && ok
            if (weak > 8 || list.isEmpty()) { if (list.isNotEmpty()) restarts++; list.clear(); map.clear(); weak = 0; stand(pos); remember(gyro, tNs) }
            return
        }
        weak = 0
        val v = (c - from) * (1f / dt)
        speed = if (resting) V3() else speed.lerp(v, 0.5f).let { if (it.len > 2.5f) it * (2.5f / it.len) else it }
        pos.set(c); q = rot
        // While standing, the gyro is corrected only very slowly. Otherwise a slow step to the side would pass as a turn.
        if (gyro != null) { val now = (rot * gyro.inv()).norm(); corr = if (!resting) now else if (sharp) Quat.slerp(corr, now, 0.05f).norm() else corr }
        ok = true

        // 4. forget spots that do not fit: they are on something that moves, or were mistaken for something else
        val inv = rot.inv()
        var moved = 0; var had = 0
        val i = list.iterator()
        while (i.hasNext()) {
            val s = i.next()
            if (s.seen) {
                val y = inv.rot((s.o - c) * s.rho + s.d); val iz = 1f / -y.z
                val eu = s.u - (W / 2 + fx * y.x * iz); val ev = s.v - (H / 2 - fy * y.y * iz)
                if (eu * eu + ev * ev > 12f + 9f * s.p * fx * fx * (s.o - c).len.let { it * it }) { if (!resting || sharp) s.bad++ } else s.bad = max(0, s.bad - 1)
                if (s.key === map.keys.lastOrNull()) shift[min(had++, shift.size - 1)] = abs(s.u - s.ku) + abs(s.v - s.kv)
            }
            if (s.bad > 4) i.remove()
        }
        spots = good
        had = min(had, shift.size); java.util.Arrays.sort(shift, 0, had)
        // 5. a new point of view, or too few of the old spots left: remember this picture
        if ((!resting && had > 0 && shift[had / 2] > 13f) || had < 14 && (sharp || !resting) || (resting && sharp && n < 24 && tNs - (map.keys.lastOrNull()?.tNs ?: 0L) > 500_000_000L)) remember(gyro, tNs)
    }
    private val shift = FloatArray(200)

    private fun stand(p: V3) { rest.set(p); resting = true; pushed = 0; restKey = map.keys.lastOrNull(); restOff = restKey?.let { rest - it.c } ?: V3() }

    private fun remember(gyro: Quat?, tNs: Long) {
        val k = Key(pos.copy(), q, gyro, tNs)
        for (s in list) if (s.seen) k.add(s, s.u, s.v)
        map.add(k)
        val sure = list.filter { it.p < 0.01f }.map { it.rho }.sorted()
        if (!resting) { // while the phone stands still there is nothing new to learn, and nothing may move
            map.adjust(fx, fy, W / 2f, H / 2f, if (sure.size > 8) sure[sure.size / 2] else FAR)
            for (s in list) s.fresh()
            pos.set(k.c); q = k.q; if (gyro != null) corr = (q * gyro.inv()).norm(); maybe.set(pos); maybeT = tNs }
        restKey?.let { rest.set(it.c + restOff) }
        fill(k)
        // too many to remember: forget the youngest that are out of view
        if (list.size > MAX) { var i = list.size - 1; while (i >= 0 && list.size > MAX) { if (!list[i].seen && list[i].host !== k) list.removeAt(i); i-- } }
    }

    private class Pose(val c: V3, val q: Quat, val good: Int, val half: Float)
    private var miss = FloatArray(128)

    /**
     * The place and direction from which the seen spots fit best, starting at [c0] and [q0]. With [move] false the place stays [c0].
     * The answer also tells how many spots fit, and the middle one of all distances between a spot and its expected point, in pixels.
     */
    private fun pose(c0: V3, q0: Quat, sg: Float, move: Boolean): Pose {
        var c = c0.copy(); var rot = q0; var good = 0
        var dx = V3() // total turn so far, for the prior
        val dim = if (move) 6 else 3
        for (it in 0 until (if (move) 7 else 4)) {
            val a = DoubleArray(36); val b = DoubleArray(6)
            val inv = rot.inv()
            val cut = if (it < 2) 8f else 3f
            for (s in list) if (s.seen) {
                val y = inv.rot((s.o - c) * s.rho + s.d)
                if (y.z > -0.05f) continue
                val iz = 1f / -y.z
                val eu = s.u - (W / 2 + fx * y.x * iz); val ev = s.v - (H / 2 - fy * y.y * iz)
                val e = sqrt(eu * eu + ev * ev)
                // a spot with unknown distance says little about how far we moved
                val base = inv.rot(s.o - c); val du = fx * (base.x + base.z * y.x * iz) * iz; val dv = -fy * (base.y + base.z * y.y * iz) * iz
                val sig = 0.6f + (du * du + dv * dv) * s.p
                val w = (if (e < 1.5f) 1f else 1.5f / e) / sig * (if (e > cut * sqrt(sig)) 0.02f else 1f)
                // change of y for a turn (camera axes) and a move (camera axes): y' = y - turn x y - rho * move
                jx[1] = -y.z; jx[2] = y.y; jx[3] = -s.rho; jy[0] = y.z; jy[2] = -y.x; jy[4] = -s.rho; jz[0] = -y.y; jz[1] = y.x; jz[5] = -s.rho
                for (k in 0 until dim) { ju[k] = fx * iz * (jx[k] + y.x * iz * jz[k]); jv[k] = -fy * iz * (jy[k] + y.y * iz * jz[k]) }
                for (r in 0 until dim) { b[r] += (w * (ju[r] * eu + jv[r] * ev)).toDouble(); for (k in r until dim) a[r * 6 + k] += (w * (ju[r] * ju[k] + jv[r] * jv[k])).toDouble() }
            }
            for (r in 0..5) for (k in 0 until r) a[r * 6 + k] = a[k * 6 + r]
            val pg = 1.0 / (sg * sg)
            a[0] += pg; a[7] += pg; a[14] += pg; b[0] -= pg * dx.x; b[1] -= pg * dx.y; b[2] -= pg * dx.z
            val pm = 1.0 / (0.5 * 0.5); a[21] += pm; a[28] += pm; a[35] += pm // nobody moves half a metre between two pictures
            if (!RoomMap.solve(a, b, 6)) break
            val x = b
            val turn = V3(x[0].toFloat(), x[1].toFloat(), x[2].toFloat()); val go = if (move) V3(x[3].toFloat(), x[4].toFloat(), x[5].toFloat()) else V3()
            dx = dx + turn
            c = c + rot.rot(go)
            val l = turn.len
            if (l > 1e-7f) rot = (rot * Quat.axis(turn, l)).norm()
            if (l < 1e-5f && go.len < 1e-5f) break
        }
        val inv = rot.inv(); var n = 0
        if (miss.size < list.size) miss = FloatArray(list.size + 64)
        for (s in list) if (s.seen) {
            val y = inv.rot((s.o - c) * s.rho + s.d)
            if (y.z > -0.05f) { miss[n++] = 99f; continue }
            val iz = 1f / -y.z; val eu = s.u - (W / 2 + fx * y.x * iz); val ev = s.v - (H / 2 - fy * y.y * iz); val e = sqrt(eu * eu + ev * ev)
            val base = inv.rot(s.o - c); val du = fx * (base.x + base.z * y.x * iz) * iz; val dv = -fy * (base.y + base.z * y.y * iz) * iz
            if (e < 3f * sqrt(0.6f + (du * du + dv * dv) * s.p)) good++
            miss[n++] = e
        }
        java.util.Arrays.sort(miss, 0, n)
        return Pose(c, rot, good, if (n > 0) miss[n / 2] else 99f)
    }
    private val jx = FloatArray(6); private val jy = FloatArray(6); private val jz = FloatArray(6); private val ju = FloatArray(6); private val jv = FloatArray(6)

    // ------------------------------------------------------------------ spots

    /** Finds new spots where the picture has none yet. */
    private fun fill(key: Key) {
        val used = BooleanArray(CX * CY)
        val inv = q.inv()
        val rhos = ArrayList<Float>()
        for (s in list) {
            val y = inv.rot((s.o - pos) * s.rho + s.d)
            if (y.z < -0.05f) { val a = ((W / 2 + fx * y.x / -y.z) / CELL).toInt(); val b = ((H / 2 - fy * y.y / -y.z) / CELL).toInt(); if (a in 0 until CX && b in 0 until CY) used[b * CX + a] = true }
            if (s.p < 0.01f) rhos.add(s.rho)
        }
        rhos.sort()
        val known = rhos.size > 8
        val rho = if (known) rhos[rhos.size / 2] else FAR
        var budget = 48
        val a = img[0]
        for (k in 0 until CX * CY) {
            if (used[k] || budget == 0) continue
            val x0 = (k % CX) * CELL; val y0 = (k / CX) * CELL
            var best = 0f; var bx = 0; var by = 0
            var y = max(y0, 12)
            while (y < min(y0 + CELL, H - 12)) {
                var x = max(x0, 12)
                while (x < min(x0 + CELL, W - 12)) {
                    var xx = 0f; var yy = 0f; var xy = 0f
                    var j = -3
                    while (j <= 3) { var i = -3; while (i <= 3) { val p = (y + j) * W + x + i; val gx = a[p + 1] - a[p - 1]; val gy = a[p + W] - a[p - W]; xx += gx * gx; yy += gy * gy; xy += gx * gy; i += 2 }; j += 2 }
                    val m = (xx + yy) / 2 - sqrt((xx - yy) * (xx - yy) / 4 + xy * xy)
                    if (m > best) { best = m; bx = x; by = y }
                    x += 3
                }
                y += 3
            }
            if (best < 700f || hidden(bx.toFloat(), by.toFloat())) continue
            budget--
            val s = Spot(key, V3((bx - W / 2) / fx, -(by - H / 2) / fy, -1f), rho, if (known) 0.03f else 0.06f)
            s.u = bx.toFloat(); s.v = by.toFloat()
            for (l in 0 until LV) learn(s, l)
            s.seen = true; s.key = key; s.ku = s.u; s.kv = s.v
            list.add(s)
        }
    }

    private fun learn(s: Spot, l: Int) {
        val im = img[l]; val w = W shr l; val h = H shr l
        val k = 1f / (1 shl l); val cx = (s.u + 0.5f) * k - 0.5f; val cy = (s.v + 0.5f) * k - 0.5f
        val t = s.t[l]; val gx = s.gx[l]; val gy = s.gy[l]
        var i = 0; var m = 0f
        for (y in -R..R) for (x in -R..R) {
            val a = cx + x; val b = cy + y
            t[i] = at(im, w, h, a, b); m += t[i]
            gx[i] = (at(im, w, h, a + 1, b) - at(im, w, h, a - 1, b)) / 2; gy[i] = (at(im, w, h, a, b + 1) - at(im, w, h, a, b - 1)) / 2
            i++
        }
        m /= N
        var gmx = 0f; var gmy = 0f
        for (j in 0 until N) { t[j] -= m; gmx += gx[j]; gmy += gy[j] }
        gmx /= N; gmy /= N
        var xx = 0f; var yy = 0f; var xy = 0f
        for (j in 0 until N) { gx[j] -= gmx; gy[j] -= gmy; xx += gx[j] * gx[j]; yy += gy[j] * gy[j]; xy += gx[j] * gy[j] }
        s.h[l][0] = xx + 5f; s.h[l][1] = xy; s.h[l][2] = yy + 5f
    }

    private fun at(a: FloatArray, w: Int, h: Int, x0: Float, y0: Float): Float {
        val x = x0.coerceIn(0f, w - 1.001f); val y = y0.coerceIn(0f, h - 1.001f)
        val i = x.toInt(); val j = y.toInt(); val f = x - i; val g = y - j; val p = j * w + i
        return (a[p] * (1 - f) + a[p + 1] * f) * (1 - g) + (a[p + w] * (1 - f) + a[p + w + 1] * f) * g
    }

    private val now = FloatArray(N)

    /** Looks for a spot near ([u], [v]), from coarse to fine. The remembered patch is turned and scaled as it must look now. */
    private fun find(s: Spot, u: Float, v: Float, qn: Quat, zoom: Float): Boolean {
        // how the phone rolled since the spot was first seen
        val rr = qn.inv().rot(s.q0.rot(V3(1f, 0f, 0f)))
        val n = sqrt(rr.x * rr.x + rr.y * rr.y).let { if (it < 0.3f) return false else it }
        val z = zoom.coerceIn(0.4f, 2.5f)
        if (zoom < 0.55f || zoom > 1.9f) return false // looks too different by now: learn it again
        val c = rr.x / n * z; val sn = -rr.y / n * z
        var x = u; var y = v
        var err = 0f; var pow = 0f
        for (l in LV - 1 downTo 0) {
            val im = img[l]; val w = W shr l; val h = H shr l; val k = 1f / (1 shl l)
            var cx = (x + 0.5f) * k - 0.5f; var cy = (y + 0.5f) * k - 0.5f
            val t = s.t[l]; val gx = s.gx[l]; val gy = s.gy[l]; val hh = s.h[l]
            val det = hh[0] * hh[2] - hh[1] * hh[1]
            if (det < 1f) continue
            for (it in 0 until (if (l == 0) 6 else 5)) {
                if (cx < 1 || cy < 1 || cx > w - 2 || cy > h - 2) return false
                var m = 0f; var i = 0
                for (b in -R..R) for (a in -R..R) { val p = at(im, w, h, cx + c * a - sn * b, cy + sn * a + c * b); now[i++] = p; m += p }
                m /= N
                var ex = 0f; var ey = 0f; err = 0f; pow = 0f
                for (j in 0 until N) { val e = now[j] - m - t[j]; ex += e * gx[j]; ey += e * gy[j]; err += e * e; pow += t[j] * t[j] }
                val px = (hh[2] * ex - hh[1] * ey) / det; val py = (hh[0] * ey - hh[1] * ex) / det
                cx -= c * px - sn * py; cy -= sn * px + c * py
                if (px * px + py * py < 0.0004f) break
            }
            x = (cx + 0.5f) / k - 0.5f; y = (cy + 0.5f) / k - 0.5f
        }
        if (err > pow * 0.45f + 81f * 12f || abs(x - u) > 45 || abs(y - v) > 45 || x < 5 || y < 5 || x > W - 6 || y > H - 6) return false
        s.u = x; s.v = y
        return true
    }

    // ------------------------------------------------------------------ without a gyro

    private fun shrink() {
        val t = smallOld; smallOld = small; small = t
        val a = img[2] // 80 x 60
        for (r in 0 until 30) for (c in 0 until 40) { val p = r * 2 * 80 + c * 2; t[r * 40 + c] = (a[p] + a[p + 1] + a[p + 80] + a[p + 81]) * 0.25f }
    }

    /** How much the whole picture shifted since the last one, as a turn. */
    private fun turnGuess(): Quat {
        var best = 1e12f; var bx = 0; var by = 0
        for (sy in -6..6) for (sx in -10..10) {
            var e = 0f; var n = 0; var r = max(0, sy)
            while (r < min(30, 30 + sy)) { var c = max(0, sx); while (c < min(40, 40 + sx)) { val d = small[r * 40 + c] - smallOld[(r - sy) * 40 + c - sx]; e += min(d * d, 900f); n++; c += 2 }; r += 2 }
            e = e / n + (sx * sx + sy * sy) * 0.02f
            if (e < best) { best = e; bx = sx; by = sy }
        }
        val f = 8f
        val yaw = bx * f / fx; val pitch = by * f / fy
        return Quat.axis(V3(0f, 1f, 0f), yaw) * Quat.axis(V3(1f, 0f, 0f), pitch)
    }
}
