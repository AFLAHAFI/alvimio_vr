package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.max

/**
 * Turns what ARCore says into the place that is used for drawing, so that windows stay where they are in the room.
 *
 *  - ARCore's own marker in the room ([anchor]) tells how ARCore has corrected its map; our world follows that correction.
 *  - While the picture says that the phone stands still, the place does not change at all.
 *  - ARCore finds its way again after it was lost: then it is right, and the windows go back to where they belong.
 *  - A leap with a hand in front of the camera while you stand still is a mistake of ARCore and does not count.
 *
 * No Android classes here: it is tested on a computer.
 */
class Place {
    val pos = V3()
    var q = Quat.ID
        private set
    /** For the report. */
    var held = 0; private set
    var found = 0; private set
    var refused = 0; private set
    var holding = false; private set

    // our world = turn(aYaw) * ARCore's world + aPos
    private var joined = false
    private var aYaw = 0f; private var aPos = V3()
    // where the marker is in our world
    private var markP: V3? = null; private var markQ = Quat.ID
    // what we hold against ARCore: turn(cYaw) * p + cPos
    private var cYaw = 0f; private var cPos = V3()
    // a change that is still being smoothed out
    private var gapP = V3(); private var gapYaw = 0f; private var gapS = 0.1f

    private var lastP: V3? = null; private var lastYaw = 0f; private var lastTurn = 0f; private var lastNs = 0L
    private var wasLost = false
    private var blind = false // the place was only guessed after ARCore was lost
    // standing
    private var stillNs = 0L
    private var restP = V3(); private var restRaw = V3(); private var restC = V3(); private var restCYaw = 0f
    private var homeNs = -1L; private var homeP = V3()
    private var restTurn = 0f; private var turnNow = 0f; private var strayed = 0f; private var moved = false
    // the last moments of ARCore's place
    private val hp = Array(32) { V3() }; private val ht = LongArray(32); private var hn = 0

    private fun turn(y: Float, v: V3) = Quat.axis(UP, y).rot(v)
    private fun yaw(q: Quat): Float { val f = q.rot(V3(0f, 0f, -1f)); return kotlin.math.atan2(-f.x, -f.z) }

    /** ARCore's coordinates to ours, before [hold]. */
    private fun raw(p: V3) = turn(aYaw, p) + aPos

    /** The first picture with a known place: [at] and [yaw0] are where we already were. */
    private fun join(at: V3, yaw0: Float, p: V3, q: Quat) {
        aYaw = wrapPi(yaw0 - yaw(q)); aPos = at - turn(aYaw, p); joined = true
        cYaw = 0f; cPos = V3(); lastP = null; stillNs = 0L; homeNs = -1L; holding = false; gapP = V3(); gapYaw = 0f
    }

    /** Where we look before the first picture. */
    fun begin(d: Quat) { q = d }

    /** The marker in the room was made, at [p], [q] in ARCore's world. */
    fun mark(p: V3, q: Quat) { markP = raw(p); markQ = Quat.axis(UP, aYaw) * q }

    /** No place known now (dark, a covered lens). [g]: direction of the motion sensors in our world. */
    fun lost(g: Quat?) { if (g != null) q = g; if (joined) wasLost = true; stillNs = 0L; holding = false }

    /**
     * A new picture. [p], [d]: ARCore's place and direction. [anchorP], [anchorQ]: the marker now, or null when ARCore does not see it.
     * [gyro]: direction of the motion sensors, or null. [still]: what the picture says, since when ([sinceNs]), when it last fitted well ([goodNs]) and how well it fits ([error]). [hand]: how much of the picture hands cover, 0..1.
     */
    fun frame(tNs: Long, p: V3, d: Quat, anchorP: V3?, anchorQ: Quat?, gyro: Quat?, still: Still.Says, sinceNs: Long, goodNs: Long, error: Float, hand: Float) {
        if (!joined) join(pos.copy(), yaw(q), p, d)
        val dt = if (lastNs == 0L) 0.033f else ((tNs - lastNs) / 1e9f).coerceIn(0.001f, 0.2f)
        lastNs = tNs
        // 1. follow ARCore's corrections of its map
        val m = markP
        if (m != null && anchorP != null && anchorQ != null) { aYaw = yaw(markQ * anchorQ.inv()); aPos = m - turn(aYaw, anchorP) }
        val rp = raw(p); val ry = wrapPi(yaw(d) + aYaw)
        // how the direction differs from the motion sensors: this changes only when ARCore turns its world
        val tn = if (gyro == null) 0f else yaw(d * gyro.inv()).let { wrapPi(it + aYaw) }
        val before = lastP
        val outBefore = pos.copy(); val was = turn(cYaw, before ?: rp) + cPos
        // 2. did ARCore leap?
        if (before != null) {
            val step = rp - before
            val twist = if (gyro == null) 0f else wrapPi(tn - lastTurn)
            val spin = abs(wrapPi(ry - lastYaw))
            val leap = step.len > max(0.05f, 2.4f * dt) || abs(twist) > 0.05f + 0.6f * spin
            val seen = m != null && anchorP != null
            if (leap || wasLost || (blind && seen)) {
                val off0 = (was - before).len + abs(cYaw) // how much we held against ARCore before
                // the place that keeps everything where it is now
                val kYaw = wrapPi(cYaw - twist); val kPos = was - turn(kYaw, rp)
                val off1 = (turn(kYaw, rp) + kPos - rp).len + abs(kYaw)
                val standing = holding || still == Still.Says.STILL
                val trust = if (wasLost || blind) seen else if (standing && hand > 0.12f && off1 > off0) false else off0 < 0.05f || off1 < off0 * 0.8f || step.len > off0 * 0.5f
                blind = (wasLost || blind) && !seen
                if (trust) { change(0f, V3(), rp, 0.12f, kYaw, was); found++ } else { change(kYaw, kPos, rp, 0.12f, kYaw, was); refused++ }
                wasLost = false; stillNs = 0L; holding = false; hn = 0; turnNow = tn; homeNs = -1L
            }
        } else { turnNow = tn }
        wasLost = false
        lastP = rp; lastYaw = ry; lastTurn = tn
        turnNow += wrapPi(tn - turnNow) * approach(5f, dt)
        hp[hn % 32].set(rp); ht[hn % 32] = tNs; hn++

        // 3. standing still: nothing moves
        // you begin to move and ARCore says the same: let go at once
        val leaving = error > (if (holding) 0.3f else 0.22f) && (!holding || (rp - restRaw).len < 0.06f && strayed < 0.06f && !moved)
        val quiet = still == Still.Says.STILL && !leaving || (still == Still.Says.UNSURE && holding && hand > 0.12f && tNs - stillNs < 2_500_000_000L)
        if (quiet) {
            if (!holding) {
                holding = true; restRaw = rp; restC = cPos.copy(); restCYaw = cYaw; restTurn = turnNow; strayed = 0f; moved = false
                val here = turn(cYaw, rp) + cPos
                // the picture is the same as it was then, so this is the same place, and what ARCore moved since then is wrong
                val home = if (sinceNs == homeNs) homeP else turn(cYaw, ago(sinceNs)) + cPos
                if ((home - here).len > 0.035f) { restP = home; gapP = gapP + (here - home); gapS = 0.12f; moved = true } else restP = here
                if (sinceNs != homeNs) { homeNs = sinceNs; homeP = restP.copy() }
            }
            if (still == Still.Says.STILL) stillNs = tNs
            strayed = max(strayed, (rp - restRaw).len)
            // ARCore's world turns although we stand: hold that too, but let small differences pass
            val t = wrapPi(turnNow - restTurn); val over = if (abs(t) > 0.02f) t - (if (t > 0) 0.02f else -0.02f) else 0f
            cYaw = wrapPi(restCYaw - over)
            cPos = restP - turn(cYaw, rp)
        } else if (holding) {
            holding = false
            val a = ago(goodNs)
            if (!moved && (a - restRaw).len < 0.045f) change(restCYaw, restC, rp, 0.15f) // ARCore was right all the time
            else { held++; change(cYaw, restP - turn(cYaw, a), rp, 0.15f) }
        }
        // a small difference to ARCore goes away while you move, too slowly to be seen
        if (!holding && before != null && cYaw == 0f) {
            val l = cPos.len
            if (l > 1e-4f && l < 0.08f) cPos = cPos * (1f - (0.3f * (rp - before).len / l).coerceAtMost(1f))
        }
        // 4. what is shown
        val k = approach(1f / gapS, dt)
        gapP = gapP * (1f - k); gapYaw *= 1f - k
        pos.set(turn(cYaw, rp) + cPos + gapP)
        q = (Quat.axis(UP, wrapPi(aYaw + cYaw + gapYaw)) * d).norm()
        if ((pos - outBefore).len > 1e4f) pos.set(rp)
    }

    /** Takes a new way to hold against ARCore; the difference to what was shown ([y0], [at]) fades within about [s] seconds instead of a jerk. */
    private fun change(y: Float, p: V3, rp: V3, s: Float, y0: Float = cYaw, at: V3 = turn(cYaw, rp) + cPos) {
        gapYaw = wrapPi(gapYaw + y0 - y); cYaw = y; cPos = p
        gapP = at + gapP - (turn(cYaw, rp) + cPos); gapS = s
    }

    private fun ago(t: Long): V3 { for (k in 1..minOf(hn, 32)) { val i = (hn - k) % 32; if (ht[i] <= t || k == minOf(hn, 32)) return hp[i] }; return lastP ?: V3() }
}
