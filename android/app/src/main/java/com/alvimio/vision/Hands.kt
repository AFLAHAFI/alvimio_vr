package com.alvimio.vision

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** One detected hand: 21 points on the screen (-1..1) and the same points in metres around the hand's centre. */
class RawHand(val nx: FloatArray, val ny: FloatArray, val world: FloatArray)

/**
 * A tracked hand. Smooths the points, estimates how far the hand is, and recognises poses.
 * No Android classes here, so it can be unit tested on a computer.
 */
class Hand(val id: Int) {
    var valid = false
        private set
    private var lastNs = 0L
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
    private var releaseFrames = 0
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
        lastNs = tNs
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

        // pinch: thumb tip to index tip, in palm lengths, seen from the camera; the 3D distance is a guard
        val gap = hypot((r.nx[4] - r.nx[8]) / p[0], (r.ny[4] - r.ny[8]) / p[5]) * z / palm
        pinchAmount = gap
        val gap3 = d(4, 8) / palm
        // in a fist the thumb also lies on the index finger, but there the finger tip is down in the palm
        inPalm = d(0, 8) / max(d(0, 5), 0.02f)
        val closed = inPalm < 1.04f && d(0, 12) < d(0, 10) && d(0, 16) < d(0, 14) && d(0, 20) < d(0, 18)
        if (!pinch) {
            if (gap < 0.33f && gap3 < 0.62f && !closed) { pinch = true; releaseFrames = 0 }
        } else if (gap > 0.5f) {
            releaseFrames++
            if (releaseFrames >= 2 || gap > 0.8f) pinch = false
        } else releaseFrames = 0

        pointing = !pinch && i1 && !i2 && !i3 && gap > 0.42f
        open = !pinch && gap > 0.55f && i1 && i2 && i3 && i4
        fist = !pinch && d(0, 8) < d(0, 6) && d(0, 12) < d(0, 10) && d(0, 16) < d(0, 14) && d(0, 20) < d(0, 18)
        victory = !pinch && d(0, 8) > d(0, 6) * 1.22f && d(0, 12) > d(0, 10) * 1.22f && d(0, 16) < d(0, 14) * 0.85f &&
            d(0, 20) < d(0, 18) * 0.85f && d(8, 12) / palm > 0.3f

        // cursor: finger tip when pointing; otherwise a steady point that barely moves while you pinch
        val rx = if (pointing) r.nx[8] else r.nx[5] * 0.5f + (r.nx[4] + r.nx[8]) * 0.25f
        val ry = if (pointing) r.ny[8] else r.ny[5] * 0.5f + (r.ny[4] + r.ny[8]) * 0.25f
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
        aimX = aX + (ax.speed * k / aspect).toFloat()
        aimY = aY + (ay.speed * k).toFloat()
    }

    /** Where the cursor was at time [tNs]. Used to undo the small jerk that a pinch causes. */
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
        hN = 0; pinch = false; releaseFrames = 0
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

    fun predict(nowNs: Long) { for (h in hands) h.predict(nowNs) }
    val count: Int get() = hands.count { it.valid }
}

