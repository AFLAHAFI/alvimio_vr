package com.alvimio.vision

import kotlin.math.max
import kotlin.math.sqrt

/** A picture that is worth remembering: from where it was taken, and where every spot was in it. */
internal class Key(var c: V3, var q: Quat, val gyro: Quat?, val tNs: Long) {
    val spots = ArrayList<Spot>()
    private var uv = FloatArray(128)
    fun u(i: Int) = uv[2 * i]
    fun v(i: Int) = uv[2 * i + 1]
    fun add(s: Spot, u: Float, v: Float) { val i = spots.size; if (2 * i + 2 > uv.size) uv = uv.copyOf(uv.size * 2); uv[2 * i] = u; uv[2 * i + 1] = v; spots.add(s); s.key = this; s.ku = u; s.kv = v }
    var at = -1 // place in the list of unknowns, -1 when it does not change any more
}

/** A spot in the room: first seen in the picture [host] in direction [m] (camera axes, view depth 1), at distance 1/[rho]. [p] is how unsure that is. */
internal class Spot(val host: Key, val m: V3, var rho: Float, var p: Float) {
    companion object { const val LV = 3; const val R = 4; const val N = (2 * R + 1) * (2 * R + 1) }
    val t = Array(LV) { FloatArray(N) }; val gx = Array(LV) { FloatArray(N) }; val gy = Array(LV) { FloatArray(N) }
    val h = Array(LV) { FloatArray(3) }
    var u = 0f; var v = 0f
    var seen = false
    var bad = 0
    // where it was in the last remembered picture
    var key: Key? = null; var ku = 0f; var kv = 0f
    // the same in the room: seen from o in direction d
    var o = host.c; var d = host.q.rot(m); var q0 = host.q
    fun fresh() { o = host.c; d = host.q.rot(m); q0 = host.q }
    internal var row = -1
}

/**
 * Puts the last few remembered pictures and the spots seen in them together so that everything fits at once
 * (bundle adjustment with a sliding window). This keeps the room from slowly bending while you walk.
 */
internal class RoomMap {
    val keys = ArrayList<Key>()

    fun add(k: Key) { keys.add(k); if (keys.size > WINDOW) keys.removeAt(0).at = -1 }
    fun clear() = keys.clear()

    private var h = DoubleArray(0); private var b = DoubleArray(0)
    private val jk = DoubleArray(12); private val jh = DoubleArray(12); private val jr = DoubleArray(2)

    /** [usual]: the middle of all distances so far, as 1/m. */
    fun adjust(fx: Float, fy: Float, cx: Float, cy: Float, usual: Float) {
        if (keys.size < 2) return
        for ((i, k) in keys.withIndex()) k.at = i - 1
        val np = 6 * (keys.size - 1)
        val act = ArrayList<Spot>()
        for (k in keys) for (s in k.spots) if (s.host !== k) { if (s.row < 0) { s.row = act.size; act.add(s) } }
        if (act.size < 8) { for (s in act) s.row = -1; return }
        val w = DoubleArray(act.size * np); val hr = DoubleArray(act.size); val br = DoubleArray(act.size)
        val old = keys.map { it.c to it.q }; val oldR = FloatArray(act.size) { act[it].rho }
        val before = cost(fx, fy, cx, cy)
        for (it in 0 until 6) {
            if (h.size != np * np) { h = DoubleArray(np * np); b = DoubleArray(np) } else { h.fill(0.0); b.fill(0.0) }
            w.fill(0.0)
            for (i in act.indices) { hr[i] = PR; br[i] = PR * (usual - act[i].rho) }
            for (k in keys) {
                val inv = k.q.inv()
                for (j in k.spots.indices) {
                    val s = k.spots[j]; val g = s.host
                    if (g === k || s.row < 0) continue
                    val ab = inv * g.q; val base = inv.rot(g.c - k.c); val y = base * s.rho + ab.rot(s.m)
                    if (y.z > -0.05f) continue
                    val iz = 1.0 / -y.z
                    val eu = (k.u(j) - (cx + fx * y.x * iz)); val ev = (k.v(j) - (cy - fy * y.y * iz)); val e = sqrt(eu * eu + ev * ev)
                    val wt = (if (e < 1.5) 1.0 else 1.5 / e) / 0.4 * (if (it > 1 && e > 7) 0.02 else 1.0)
                    fun put(o: DoubleArray, c: Int, x: Double, yy: Double, z: Double) { o[c] = fx * iz * (x + y.x * iz * z); o[6 + c] = -fy * iz * (yy + y.y * iz * z) }
                    jr[0] = fx * iz * (base.x + y.x * iz * base.z); jr[1] = -fy * iz * (base.y + y.y * iz * base.z)
                    if (k.at >= 0) { val r = s.rho.toDouble()
                        put(jk, 0, 0.0, y.z.toDouble(), -y.y.toDouble()); put(jk, 1, -y.z.toDouble(), 0.0, y.x.toDouble()); put(jk, 2, y.y.toDouble(), -y.x.toDouble(), 0.0)
                        put(jk, 3, -r, 0.0, 0.0); put(jk, 4, 0.0, -r, 0.0); put(jk, 5, 0.0, 0.0, -r) }
                    if (g.at >= 0) for (a in 0..2) { val ax = V3(if (a == 0) 1f else 0f, if (a == 1) 1f else 0f, if (a == 2) 1f else 0f)
                        val t = ab.rot(ax cross s.m); val mv = ab.rot(ax) * s.rho
                        put(jh, a, t.x.toDouble(), t.y.toDouble(), t.z.toDouble()); put(jh, 3 + a, mv.x.toDouble(), mv.y.toDouble(), mv.z.toDouble()) }
                    val row = s.row
                    hr[row] += wt * (jr[0] * jr[0] + jr[1] * jr[1]); br[row] += wt * (jr[0] * eu + jr[1] * ev)
                    if (k.at >= 0) one(jk, 6 * k.at, row, wt, eu, ev, np, w)
                    if (g.at >= 0) one(jh, 6 * g.at, row, wt, eu, ev, np, w)
                    if (k.at >= 0 && g.at >= 0) for (r in 0..5) for (c in 0..5) { val x = wt * (jk[r] * jh[c] + jk[6 + r] * jh[6 + c]); h[(6 * k.at + r) * np + 6 * g.at + c] += x; h[(6 * g.at + c) * np + 6 * k.at + r] += x }
                }
            }
            // the gyro knows the turn between two pictures
            for (i in 1 until keys.size) { val a = keys[i - 1]; val k = keys[i]; if (a.gyro == null || k.gyro == null) continue
                val m = (a.gyro.inv() * k.gyro).norm(); val r = (a.q.inv() * k.q).norm(); var e = (m.inv() * r).norm(); if (e.w < 0) e = Quat(-e.x, -e.y, -e.z, -e.w)
                val dt = (k.tNs - a.tNs) / 1e9; val sg = 0.0015 + 0.0006 * dt; val wt = 1 / (sg * sg); val v = doubleArrayOf(2.0 * e.x, 2.0 * e.y, 2.0 * e.z)
                val ri = r.inv() // a turn of the first picture, seen from the second
                val col = Array(3) { c -> ri.rot(V3(if (c == 0) 1f else 0f, if (c == 1) 1f else 0f, if (c == 2) 1f else 0f)) }
                fun ja(r0: Int, c: Int) = -(if (r0 == 0) col[c].x else if (r0 == 1) col[c].y else col[c].z).toDouble()
                val pk = 6 * k.at
                for (r0 in 0..2) { h[(pk + r0) * np + pk + r0] += wt; b[pk + r0] -= wt * v[r0] }
                if (a.at >= 0) { val pa = 6 * a.at
                    for (c in 0..2) { for (r0 in 0..2) { b[pa + c] -= wt * ja(r0, c) * v[r0]; h[(pk + r0) * np + pa + c] += wt * ja(r0, c); h[(pa + c) * np + pk + r0] += wt * ja(r0, c); for (d in 0..2) h[(pa + c) * np + pa + d] += wt * ja(r0, c) * ja(r0, d) } } }
            }
            for (i in 0 until np) h[i * np + i] += h[i * np + i] * 1e-3 + (if (i % 6 < 3) 10.0 else 4.0)
            for (i in act.indices) { // take the distances out of the equations
                val iv = 1 / hr[i]; val o = i * np
                for (r in 0 until np) { val x = w[o + r]; if (x == 0.0) continue; val f = x * iv; b[r] -= f * br[i]; for (c in 0 until np) h[r * np + c] -= f * w[o + c] }
            }
            if (!solve(h, b, np)) break
            var big = 0.0
            for (k in keys) if (k.at >= 0) { val o = 6 * k.at
                val t = V3(b[o].toFloat(), b[o + 1].toFloat(), b[o + 2].toFloat()); val mv = V3(b[o + 3].toFloat(), b[o + 4].toFloat(), b[o + 5].toFloat())
                k.c = k.c + k.q.rot(mv); val l = t.len; if (l > 1e-7f) k.q = (k.q * Quat.axis(t, l)).norm(); big = max(big, (l + mv.len).toDouble()) }
            for (i in act.indices) { var x = br[i]; val o = i * np; for (r in 0 until np) x -= w[o + r] * b[r]; act[i].rho = (act[i].rho + (x / hr[i]).toFloat()).coerceIn(0.05f, 5f) }
            if (big < 2e-4) break
        }
        val after = cost(fx, fy, cx, cy)
        // worse than before, or a leap that cannot be true: leave everything as it was
        val leap = (keys.last().c - old.last().first).len > 0.15f
        if (!(after <= before) || leap) { for ((i, k) in keys.withIndex()) { k.c = old[i].first; k.q = old[i].second }; for (i in act.indices) act[i].rho = oldR[i] }
        else for (i in act.indices) act[i].p = (2.5 / hr[i]).toFloat().coerceIn(1e-5f, 0.06f)
        for (s in act) s.row = -1
    }

    private fun one(j: DoubleArray, p: Int, row: Int, wt: Double, eu: Double, ev: Double, np: Int, w: DoubleArray) {
        for (r in 0..5) {
            b[p + r] += wt * (j[r] * eu + j[6 + r] * ev); w[row * np + p + r] += wt * (j[r] * jr[0] + j[6 + r] * jr[1])
            for (c in 0..5) h[(p + r) * np + p + c] += wt * (j[r] * j[c] + j[6 + r] * j[6 + c])
        }
    }

    private fun cost(fx: Float, fy: Float, cx: Float, cy: Float): Double {
        var sum = 0.0
        for (k in keys) { val inv = k.q.inv()
            for (j in k.spots.indices) { val s = k.spots[j]; val g = s.host; if (g === k || s.row < 0) continue
                val y = inv.rot((g.c - k.c) * s.rho + g.q.rot(s.m)); if (y.z > -0.05f) { sum += 20; continue }
                val iz = 1f / -y.z; val eu = k.u(j) - (cx + fx * y.x * iz); val ev = k.v(j) - (cy - fy * y.y * iz); val e = sqrt(eu * eu + ev * ev)
                sum += if (e < 1.5f) 0.5 * e * e else 1.5 * (minOf(e, 12f) - 0.75) } }
        return sum
    }

    companion object {
        private const val WINDOW = 12
        private const val PR = 6.0 // weak: distances are near the usual one

        /** Solves a x = b for a symmetric positive matrix; the answer replaces [b]. */
        fun solve(a: DoubleArray, b: DoubleArray, n: Int): Boolean {
            for (i in 0 until n) {
                var s = a[i * n + i]
                for (k in 0 until i) s -= a[i * n + k] * a[i * n + k]
                if (s < 1e-9) return false
                val d = sqrt(s); a[i * n + i] = d
                for (j in i + 1 until n) { var x = a[j * n + i]; for (k in 0 until i) x -= a[j * n + k] * a[i * n + k]; a[j * n + i] = x / d }
            }
            for (i in 0 until n) { var s = b[i]; for (k in 0 until i) s -= a[i * n + k] * b[k]; b[i] = s / a[i * n + i] }
            for (i in n - 1 downTo 0) { var s = b[i]; for (k in i + 1 until n) s -= a[k * n + i] * b[k]; b[i] = s / a[i * n + i] }
            return true
        }
    }
}
