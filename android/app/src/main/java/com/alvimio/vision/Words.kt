package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/**
 * Word suggestions and swipe typing. Words come in order of how common they are.
 * No Android classes here, so it can be unit tested on a computer.
 */
class Words(list: List<String>) {
    private val words: Array<String> = list.filter { it.isNotEmpty() }.toTypedArray()
    private val byFirst: Array<IntArray> = Array(26) { c -> words.indices.filter { words[it][0] - 'a' == c }.toIntArray() }

    /** Most common words that start with [prefix]. */
    fun complete(prefix: String, max: Int = 4): List<String> {
        val p = prefix.lowercase()
        if (p.isEmpty() || p[0] !in 'a'..'z') return emptyList()
        val out = ArrayList<String>(max)
        for (i in byFirst[p[0] - 'a']) {
            val w = words[i]
            if (w.length > p.length && w.startsWith(p)) { out.add(w); if (out.size == max) break }
        }
        return out
    }

    private var nextOf = ""
    private val nextP = FloatArray(26)

    /** How well each letter continues [prefix], 0..1. The most likely one gets 1. */
    fun next(prefix: String): FloatArray {
        val p = prefix.lowercase()
        if (p == nextOf) return nextP
        nextOf = p
        nextP.fill(0f)
        if (p.isNotEmpty() && p[0] in 'a'..'z') for (i in byFirst[p[0] - 'a']) {
            val w = words[i]
            if (w.length > p.length && w.startsWith(p)) { val c = w[p.length] - 'a'; if (c in 0..25) nextP[c] += 1f / (20 + i) }
        }
        val m = nextP.max()
        if (m > 0f) for (i in 0..25) nextP[i] = kotlin.math.sqrt(nextP[i] / m) else nextP.fill(1f)
        return nextP
    }

    /**
     * Finds the words whose key-to-key path looks most like the drawn path.
     * [xs]/[ys] is the drawn path, [kx]/[ky] the centre of each letter key, [unit] one key width.
     */
    fun swipe(xs: FloatArray, ys: FloatArray, n: Int, kx: FloatArray, ky: FloatArray, unit: Float, max: Int = 4): List<String> {
        if (n < 2) return emptyList()
        val px = FloatArray(N); val py = FloatArray(N)
        val drawn = resample(xs, ys, n, px, py)
        val sx = px[0]; val sy = py[0]; val ex = px[N - 1]; val ey = py[N - 1]
        val near = 1.45f * unit
        val endOk = BooleanArray(26) { hypot(kx[it] - ex, ky[it] - ey) < near }
        val tx = FloatArray(32); val ty = FloatArray(32)
        val qx = FloatArray(N); val qy = FloatArray(N)
        val best = ArrayList<Pair<Float, String>>()
        for (c in 0..25) {
            if (hypot(kx[c] - sx, ky[c] - sy) >= near) continue
            for (i in byFirst[c]) {
                val w = words[i]
                if (w.length < 2 || w.length > 30) continue
                val last = w[w.length - 1] - 'a'
                if (last !in 0..25 || !endOk[last]) continue
                var m = 0
                var ok = true
                for (ch in w) {
                    val k = ch - 'a'
                    if (k !in 0..25) { ok = false; break }
                    if (m > 0 && tx[m - 1] == kx[k] && ty[m - 1] == ky[k]) continue
                    tx[m] = kx[k]; ty[m] = ky[k]; m++
                }
                if (!ok || m < 2) continue
                val ideal = resample(tx, ty, m, qx, qy)
                if (abs(ideal - drawn) > 0.45f * maxOf(ideal, drawn) + unit) continue
                var sum = 0f
                for (j in 0 until N) sum += hypot(px[j] - qx[j], py[j] - qy[j])
                val ends = hypot(tx[0] - sx, ty[0] - sy) + hypot(tx[m - 1] - ex, ty[m - 1] - ey)
                val score = sum / N / unit + 0.12f * ends / unit + 0.045f * ln(1f + i)
                best.add(score to w)
            }
        }
        best.sortBy { it.first }
        return best.take(max).map { it.second }
    }

    /** Spreads [N] points evenly along a path. Returns the path length. */
    private fun resample(x: FloatArray, y: FloatArray, n: Int, ox: FloatArray, oy: FloatArray): Float {
        var total = 0f
        for (i in 1 until n) total += hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        ox[0] = x[0]; oy[0] = y[0]
        val step = total / (N - 1)
        var seg = 1
        var walked = 0f
        for (j in 1 until N - 1) {
            val want = step * j
            while (seg < n - 1 && walked + hypot(x[seg] - x[seg - 1], y[seg] - y[seg - 1]) < want) {
                walked += hypot(x[seg] - x[seg - 1], y[seg] - y[seg - 1]); seg++
            }
            val l = hypot(x[seg] - x[seg - 1], y[seg] - y[seg - 1])
            val k = if (l > 1e-6f) ((want - walked) / l).coerceIn(0f, 1f) else 0f
            ox[j] = x[seg - 1] + (x[seg] - x[seg - 1]) * k
            oy[j] = y[seg - 1] + (y[seg] - y[seg - 1]) * k
        }
        ox[N - 1] = x[n - 1]; oy[N - 1] = y[n - 1]
        return total
    }

    companion object { private const val N = 36 }
}
