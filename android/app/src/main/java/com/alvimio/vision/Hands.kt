package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One detected hand: 21 points on the screen (-1..1) and the same points in metres around the hand's centre. */
class RawHand(val nx: FloatArray, val ny: FloatArray, val world: FloatArray, val cut: Cut? = null)

/**
 * Decides when thumb and index finger touch. Tuned on videos of real hands:
 *  - people open the fingers only a little between two quick pinches, so the limits follow the hand
 *  - the hand AI sometimes loses a finger tip for a moment; a pinch that is already held does not let go for that
 *  - an open hand that turns sideways looks closed for a moment, and that is not a pinch
 */
class Pinch {
    var on = false
        private set
    /** When the fingers began to close: the place where the user aimed. */
    var fromNs = 0L
        private set
    private var last = 0L
    private var hi = 0.6f
    private var lo = 0f
    private var before = 1f
    private var closed = 0f
    private var opened = 0f

    fun reset() { on = false; hi = 0.6f; before = 1f; closed = 0f; opened = 0f; last = 0L }

    /**
     * [gap] and [gap3] are the distance of the finger tips in palm lengths on the screen and in space.
     * [firm] is 1 while the hand carries something: then it takes longer until an opening is believed.
     */
    fun step(t: Long, gap: Float, gap3: Float, inPalm: Float, side: Float, folded: Int, straight: Int, ready: Boolean, firm: Float = 0f): Boolean {
        val dt = if (last == 0L) 0.033f else ((t - last) / 1e9f).coerceIn(0.001f, 0.12f)
        last = t
        if (!on) {
            hi = max(gap, hi - (hi - gap) * dt * 1.5f)
            if (gap > hi * 0.75f) fromNs = t
            val limit = min(0.30f, max(0.24f, hi * 0.405f))
            if (gap < limit && gap3 < 0.68f && !(inPalm < 1.05f && folded >= 2)) {
                val need = if (abs(side) < 0.6f && straight >= 2 && inPalm > 1.2f) 0.127f else if (before - gap > 0.25f) 0.03f else 0f
                if (closed >= need - 1e-4f && ready) { on = true; lo = gap; opened = 0f }
                closed += dt
            } else closed = 0f
        } else {
            lo = if (gap > lo) min(lo + dt * 0.05f, gap) else gap
            val limit = (lo + 0.25f).coerceIn(0.31f, 0.56f)
            if (gap > limit) {
                opened += dt * (if (gap > 1.05f) 1.6f else 1f)
                if (opened > 0.05f + 0.27f * firm) { on = false; hi = gap; closed = 0f }
            } else { opened = max(0f, opened - dt * 2f); fromNs = t }
        }
        before = gap
        return on
    }
}

/** A quick bend of the pointing finger, like on a real key. */
class Tap {
    var fromNs = 0L
        private set
    private val t = LongArray(16); private val v = FloatArray(16); private var n = 0
    private var armed = false

    fun reset() { n = 0; armed = false }

    /** [len] is the length of the index finger on the screen, in palm lengths. True at the moment of the tap. */
    fun step(now: Long, len: Float, folded: Boolean): Boolean {
        if (len > 0.42f && folded) { t[n % 16] = now; v[n % 16] = len; n++; armed = true }
        if (!armed) return false
        var m = 0f; var at = 0L
        for (i in max(0, n - 16) until n) if (now - t[i % 16] <= 240_000_000L) { if (v[i % 16] > m) m = v[i % 16]; if (v[i % 16] > m * 0.85f) at = t[i % 16] }
        if (m == 0f) { armed = false; return false }
        if (len < 0.27f && len < m * 0.55f) { armed = false; n = 0; fromNs = at; return true }
        return false
    }
}

/**
 * A tracked hand. Smooths the points, estimates how far the hand is, and recognises poses.
 * No Android classes here, so it can be unit tested on a computer.
 */
class Hand(val id: Int) {
    var valid = false
        private set
    private var lastNs = 0L
    /** Time of the newest camera picture with this hand. */
    val seenNs: Long get() = lastNs
    private var missNs = 0L

    // smoothed and predicted points, screen units (-1..1)
    val x = FloatArray(21)
    val y = FloatArray(21)
    /** Depth of each point along the view axis, metres. */
    val pz = FloatArray(21)
    /** Depth of the palm, metres. */
    var z = 0.45f
        private set
    /** Palm length (wrist to middle knuckle) on the screen, in units of half the screen height. */
    var size = 0.3f
        private set

    var pinch = false
        private set
    var pinchAmount = 1f
        private set
    /** How far the index tip is from the wrist, compared with its knuckle. Below 1: folded into the palm. */
    var inPalm = 2f
        private set
    var pointing = false
        private set
    var open = false
        private set
    var fist = false
        private set
    var victory = false
        private set

    // cursor point
    var aimX = 0f
        private set
    var aimY = 0f
        private set

    private val fx = Array(21) { OneEuro(1.6, 4.5) }
    private val fy = Array(21) { OneEuro(1.6, 4.5) }
    private val ax = OneEuro(1.0, 3.8)
    private val ay = OneEuro(1.0, 3.8)
    private val fz = OneEuro(1.2, 3.0)
    private val sx = FloatArray(21)
    private val sy = FloatArray(21)
    private val wz = FloatArray(21)
    private var aX = 0f
    private var aY = 0f
    private val pin = Pinch()
    private val tap = Tap()
    /** Counts finger taps. */
    var taps = 0
        private set
    /** When the fingers began to close for the last pinch or tap, and when they began to open again. */
    private var fromNs = 0L
    var openNs = 0L
        private set
    /** Set by the hand control: 1 while this hand carries something. */
    var firm = 0f
    private var seen = 0
    private var point = 0f // 0: the cursor is between the fingers, 1: at the finger tip
    private var pointSince = 0L
    // from the knuckle to the finger tip while the finger is straight
    private var reachX = 0f; private var reachY = 0f; private var straightest = 0f
    /** The camera picture of this hand, and where its points were on the screen. */
    var cut: Cut? = null
        private set
    val cx = FloatArray(21); val cy = FloatArray(21)
    private var aspect = 1.8f

    private val hT = LongArray(24)
    private val hX = FloatArray(24)
    private val hY = FloatArray(24)
    private var hN = 0
    private var hI = 0

    fun distanceTo(r: RawHand): Float = hypot((r.nx[0] - sx[0]) * aspect, r.ny[0] - sy[0])

    fun feed(r: RawHand, tNs: Long, eye: Eye) {
        if (!valid) reset()
        valid = true
        seen++
        val dt = if (seen == 1) 0.033f else ((tNs - lastNs) / 1e9f).coerceIn(0.001f, 0.12f)
        lastNs = tNs
        cut = r.cut; r.nx.copyInto(cx); r.ny.copyInto(cy)
        missNs = tNs
        aspect = eye.aspect
        val t = tNs / 1e9
        val w = r.world
        val p = eye.proj

        // depth: compare the size on screen with the real size of the hand (works at any hand angle)
        var ma = 0f; var mb = 0f; var mx = 0f; var my = 0f
        for (i in 0..20) {
            ma += (r.nx[i] + p[8]) / p[0]; mb += (r.ny[i] + p[9]) / p[5]
            mx += w[3 * i]; my += w[3 * i + 1]
        }
        ma /= 21; mb /= 21; mx /= 21; my /= 21
        var num = 0f; var den = 0f
        for (i in 0..20) {
            val dx = w[3 * i] - mx; val dy = w[3 * i + 1] - my
            num += ((r.nx[i] + p[8]) / p[0] - ma) * dx - ((r.ny[i] + p[9]) / p[5] - mb) * dy
            den += dx * dx + dy * dy
        }
        val s = if (den > 1e-8f) num / den else 0f
        if (s > 0.4f) z = exp(fz.filter(ln((1f / s).coerceIn(0.12f, 1.6f)).toDouble(), t)).toFloat()

        for (i in 0..20) {
            sx[i] = (fx[i].filter((r.nx[i] * aspect).toDouble(), t) / aspect).toFloat()
            sy[i] = fy[i].filter(r.ny[i].toDouble(), t).toFloat()
            wz[i] = w[3 * i + 2]
        }

        fun d(a: Int, b: Int): Float {
            val dx = w[3 * a] - w[3 * b]; val dy = w[3 * a + 1] - w[3 * b + 1]; val dz = w[3 * a + 2] - w[3 * b + 2]
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        val palm = max(d(0, 9), 0.03f)
        size = palm / z * p[5]
        fun ext(tip: Int, mid: Int) = d(0, tip) > d(0, mid) * 1.1f
        val i1 = ext(8, 6); val i2 = ext(12, 10); val i3 = ext(16, 14); val i4 = ext(20, 18)
        fun fold(tip: Int, mid: Int) = d(0, tip) < d(0, mid)
        val f2 = fold(12, 10); val f3 = fold(16, 14); val f4 = fold(20, 18)
        fun n(b: Boolean) = if (b) 1 else 0

        // everything on the screen in palm lengths, so that it is the same near and far
        val k = z / palm
        fun sx(a: Int, b: Int) = (r.nx[a] - r.nx[b]) / p[0] * k
        fun sy(a: Int, b: Int) = (r.ny[a] - r.ny[b]) / p[5] * k
        val gap = hypot(sx(4, 8), sy(4, 8))
        pinchAmount = gap
        inPalm = d(0, 8) / max(d(0, 5), 0.02f)
        val side = sx(5, 0) * sy(17, 0) - sy(5, 0) * sx(17, 0) // small when the hand is seen from its edge
        val len = hypot(sx(8, 5), sy(8, 5))

        val was = pinch
        pinch = pin.step(tNs, gap, d(4, 8) / palm, inPalm, side, n(f2) + n(f3) + n(f4), n(i2) + n(i3) + n(i4), seen >= 3, firm)
        if (pinch && !was) fromNs = pin.fromNs
        if (!pinch && was) openNs = pin.fromNs
        if (tap.step(tNs, len, n(i2) + n(i3) + n(i4) <= 1) && seen >= 3) { taps++; fromNs = tap.fromNs }

        val straight = len > (if (pointing) 0.28f else 0.36f) && inPalm > 1.2f
        val pt = !pinch && straight && !i2 && !i3 && gap > 0.28f
        if (pt != pointing) {
            if (pointSince == 0L) pointSince = tNs
            // a finger that only bends for a key goes on pointing at it
            if (tNs - pointSince > (if (pointing && !i2 && !i3) 320_000_000L else 40_000_000L)) { pointing = pt; pointSince = 0L }
        } else pointSince = 0L
        straightest = max(len, straightest - straightest * dt * 1.2f)
        if (pt && len > straightest * 0.8f) {
            val f = if (point < 0.05f) 1f else approach(16f, dt)
            reachX += ((r.nx[8] - r.nx[5]) - reachX) * f; reachY += ((r.ny[8] - r.ny[5]) - reachY) * f
        }
        open = !pinch && gap > 0.5f && i1 && i2 && i3 && i4
        fist = !pinch && fold(8, 6) && f2 && f3 && f4
        victory = !pinch && d(0, 8) > d(0, 6) * 1.22f && d(0, 12) > d(0, 10) * 1.22f && d(0, 16) < d(0, 14) * 0.85f &&
            d(0, 20) < d(0, 18) * 0.85f && d(8, 12) / palm > 0.3f

        // cursor: finger tip when pointing; otherwise a steady point that barely moves while you pinch
        // it slides from one to the other, so a change of the pose never makes it jump, and bending the finger does not move it
        point = if (seen == 1) (if (pointing) 1f else 0f) else point + ((if (pointing) 1f else 0f) - point) * approach(12f, dt)
        val rx = (r.nx[5] * 0.5f + (r.nx[4] + r.nx[8]) * 0.25f) * (1 - point) + (r.nx[5] + reachX) * point
        val ry = (r.ny[5] * 0.5f + (r.ny[4] + r.ny[8]) * 0.25f) * (1 - point) + (r.ny[5] + reachY) * point
        aX = (ax.filter((rx * aspect).toDouble(), t) / aspect).toFloat()
        aY = ay.filter(ry.toDouble(), t).toFloat()
        hT[hI] = tNs; hX[hI] = aX; hY[hI] = aY
        hI = (hI + 1) % hT.size
        if (hN < hT.size) hN++
    }

    /** Called for a camera frame in which this hand was not found. */
    fun miss(nowNs: Long) {
        if (valid && nowNs - missNs > (if (pinch) 420_000_000L else 260_000_000L)) { valid = false; pinch = false; clearPoses() }
    }

    /** Every display frame: predicts a little ahead, to hide the camera and AI delay. */
    fun predict(nowNs: Long) {
        if (!valid) return
        val age = (nowNs - lastNs) / 1e9
        val k = if (age > 0.12) 0.0 else age.coerceIn(0.0, 0.07) * 0.6
        for (i in 0..20) {
            x[i] = sx[i] + (fx[i].speed * k / aspect).toFloat()
            y[i] = sy[i] + (fy[i].speed * k).toFloat()
            pz[i] = max(0.08f, z + wz[i])
        }
        var v = 0.0
        for (i in intArrayOf(0, 4, 8, 12, 20)) v = max(v, hypot(fx[i].speed, fy[i].speed))
        rest += ((if (v < 0.12) 1f else 0f) - rest) * (if (v < 0.12) 0.12f else 0.4f)
        fade = (1f - (age.toFloat() - 0.13f) / 0.14f).coerceIn(0f, 1f)
        aimX = aX + (ax.speed * k / aspect).toFloat()
        aimY = aY + (ay.speed * k).toFloat()
    }

    /** 1 when the hand rests, 0 when it moves. */
    var rest = 0f
        private set
    /** 1 while the hand is seen, fading to 0 when it was not found for a moment. */
    var fade = 1f
        private set

    /** Turns, moves and scales the corners of the cut-out picture to where the hand is now. Result: x, y on the screen. */
    fun carry(from: FloatArray, to: FloatArray) {
        var ax = 0f; var ay = 0f; var bx = 0f; var by = 0f
        for (i in 0..20) { ax += cx[i] * aspect; ay += cy[i]; bx += x[i] * aspect; by += y[i] }
        ax /= 21; ay /= 21; bx /= 21; by /= 21
        var c = 0f; var s = 0f; var d = 1e-6f
        for (i in 0..20) {
            val px = cx[i] * aspect - ax; val py = cy[i] - ay; val qx = x[i] * aspect - bx; val qy = y[i] - by
            c += px * qx + py * qy; s += px * qy - py * qx; d += px * px + py * py
        }
        c /= d; s /= d
        for (i in 0..3) {
            val px = from[2 * i] * aspect - ax; val py = from[2 * i + 1] - ay
            to[2 * i] = (bx + c * px - s * py) / aspect; to[2 * i + 1] = by + s * px + c * py
        }
    }

    /** Where the cursor was when the fingers began to close: that is what the user aimed at. */
    fun aimed(): FloatArray = aimAt(fromNs.coerceIn(lastNs - 190_000_000L, lastNs - 40_000_000L))

    /** Where the cursor was at time [tNs]. */
    fun aimAt(tNs: Long): FloatArray {
        for (k in 0 until hN) {
            val i = (hI - 1 - k + hT.size * 2) % hT.size
            if (hT[i] <= tNs) return floatArrayOf(hX[i], hY[i])
        }
        return floatArrayOf(aX, aY)
    }

    private fun clearPoses() { pointing = false; open = false; fist = false; victory = false }

    private fun reset() {
        for (i in 0..20) { fx[i].reset(); fy[i].reset() }
        ax.reset(); ay.reset(); fz.reset()
        hN = 0; pinch = false; pin.reset(); tap.reset(); seen = 0; pointSince = 0L; point = 0f; straightest = 0f; cut = null
        clearPoses()
    }

    companion object {
        val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4, 5, 6, 6, 7, 7, 8, 9, 10, 10, 11, 11, 12,
            13, 14, 14, 15, 15, 16, 17, 18, 18, 19, 19, 20,
            0, 5, 0, 9, 0, 13, 0, 17, 5, 9, 9, 13, 13, 17
        )
        /** Bones from this index on belong to the palm and are drawn thicker. */
        const val PALM_FROM = 16
    }
}

/** Keeps each detected hand in the same slot from frame to frame. */
class HandSet {
    val hands = arrayOf(Hand(0), Hand(1))

    fun feed(raw: List<RawHand>, tNs: Long, eye: Eye) {
        val a = hands[0]; val b = hands[1]
        when (raw.size) {
            0 -> { a.miss(tNs); b.miss(tNs) }
            1 -> {
                val r = raw[0]
                val useA = when {
                    a.valid && b.valid -> a.distanceTo(r) <= b.distanceTo(r)
                    b.valid -> b.distanceTo(r) > 0.6f
                    else -> true
                }
                if (useA) { a.feed(r, tNs, eye); b.miss(tNs) } else { b.feed(r, tNs, eye); a.miss(tNs) }
            }
            else -> {
                val r0 = raw[0]; val r1 = raw[1]
                if (same(r0, r1, eye)) { // the AI sometimes finds one hand twice
                    val h = if (b.valid && !a.valid) b else a
                    feed(listOf(if (h.valid && h.distanceTo(r1) < h.distanceTo(r0)) r1 else r0), tNs, eye); return
                }
                val straight = when {
                    a.valid && b.valid -> a.distanceTo(r0) + b.distanceTo(r1) <= a.distanceTo(r1) + b.distanceTo(r0)
                    a.valid -> a.distanceTo(r0) <= a.distanceTo(r1)
                    b.valid -> b.distanceTo(r1) <= b.distanceTo(r0)
                    else -> true
                }
                a.feed(if (straight) r0 else r1, tNs, eye)
                b.feed(if (straight) r1 else r0, tNs, eye)
            }
        }
    }

    private fun same(a: RawHand, b: RawHand, eye: Eye): Boolean {
        val palm = hypot((a.nx[9] - a.nx[0]) * eye.aspect, a.ny[9] - a.ny[0])
        return hypot((a.nx[9] - b.nx[9]) * eye.aspect, a.ny[9] - b.ny[9]) < palm * 0.45f
    }

    fun predict(nowNs: Long) { for (h in hands) h.predict(nowNs) }
    val count: Int get() = hands.count { it.valid }
}

