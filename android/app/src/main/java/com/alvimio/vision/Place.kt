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
 *  - While ARCore is lost, counted steps ([Steps]) carry the place on, and [Memory] puts it right when a known place is seen.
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
    // while ARCore is lost
    private var lostP = V3(); private var lostTurn = 0f; private var lostNs = 0L; private var walked = 0f; private var leftP = V3()
    private var turnable = false
    private var fixNs = 0L        // when a known place was last recognised
    private var backNs = 0L       // when ARCore came back
    private var clock = 0L
    /** Grows whenever our world is put right: answers that were asked before do not count any more. */
    var version = 0; private set
    var fixes = 0; private set
    private class Off(val t: Long, val p: V3, val yaw: Float, val strong: Boolean)
    private val offs = ArrayDeque<Off>()
    private var blind = false // the place was only guessed after ARCore was lost
    // standing
    private var stillNs = 0L
    private var restP = V3(); private var restRaw = V3(); private var restC = V3(); private var restCYaw = 0f
    private var restTurn = 0f; private var turnNow = 0f; private var moved = false
    // the last moments of ARCore's place
    private val hp = Array(128) { V3() }; private val ht = LongArray(128); private var hn = 0

    private fun turn(y: Float, v: V3) = Quat.axis(UP, y).rot(v)
    private fun yaw(q: Quat): Float { val f = q.rot(V3(0f, 0f, -1f)); return kotlin.math.atan2(-f.x, -f.z) }

    /** ARCore's coordinates to ours, before [hold]. */
    private fun raw(p: V3) = turn(aYaw, p) + aPos

    /** The first picture with a known place: [at] and [yaw0] are where we already were. */
    private fun join(at: V3, yaw0: Float, p: V3, q: Quat) {
        aYaw = wrapPi(yaw0 - yaw(q)); aPos = at - turn(aYaw, p); joined = true
        cYaw = 0f; cPos = V3(); lastP = null; stillNs = 0L; holding = false; gapP = V3(); gapYaw = 0f
    }

    /** Where we look before the first picture. */
    fun begin(d: Quat) { q = d }

    /** The marker in the room was made, at [p], [q] in ARCore's world. */
    fun mark(p: V3, q: Quat) { markP = raw(p); markQ = Quat.axis(UP, aYaw) * q }

    /**
     * No place known now (dark, a plain wall, a covered lens). [d]: direction carried on by the motion sensors, in our world.
     * [gyro]: what the motion sensors say. [by]: how far counted steps have moved you since the last call.
     */
    fun lost(tNs: Long, d: Quat?, gyro: Quat?, by: V3) {
        val dt = if (clock == 0L) 0.016f else ((tNs - clock) / 1e9f).coerceIn(0.001f, 0.1f); clock = tNs
        if (joined && !wasLost) { wasLost = true; lostP = pos.copy(); leftP = lostP.copy(); gapP = V3(); gapYaw = 0f; walked = 0f; lostNs = tNs; offs.clear(); version++ }
        stillNs = 0L; holding = false
        lostP = lostP + by; walked += by.len
        val k = approach(1f / gapS, dt); gapP = gapP * (1f - k); gapYaw *= 1f - k
        if (joined) pos.set(lostP + gapP)
        if (d != null) {
            q = (Quat.axis(UP, gapYaw) * d).norm()
            turnable = gyro != null
            if (gyro != null) lostTurn = yaw(d * gyro.inv())
        }
    }

    /** The place without the smoothing, to look for known places from. */
    fun here(): V3 = if (wasLost) lostP.copy() else turn(cYaw, lastP ?: V3()) + cPos
    /** Turns a direction of ARCore's world into ours. */
    fun ours(d: Quat) = (Quat.axis(UP, wrapPi(aYaw + cYaw)) * d).norm()
    /** The same for a place. */
    fun ours(p: V3) = turn(cYaw, raw(p)) + cPos
    // our direction against the motion sensors, kept from the last good picture
    private var align = Quat.ID
    /** Good picture: we look at [d] while the motion sensors say [g]. */
    fun view(d: Quat, g: Quat) { align = (d * g.inv()).norm() }
    /** Direction when only the motion sensors tell it. */
    fun lostView(g: Quat) = (align * g).norm()
    /** The present direction without the smoothing. */
    fun shown() = (Quat.axis(UP, -gapYaw) * q).norm()

    /** Something was refused or guessed, and no known place has confirmed it since. */
    private var open = false; private var openNs = 0L
    private fun unsure(t: Long) { open = true; openNs = t }
    var fixedNs = 0L; private set
    private var troubleNs = 0L // until then ARCore is watched closely: it slid a moment ago

    /**
     * Are we sure enough of the place to learn the room from here? [map]: the app's own map knows enough of the room to judge.
     * When nothing known is seen for long, this is a new part of the home: then we go on from where we think we are.
     */
    fun sure(tNs: Long, map: Boolean) = joined && !wasLost && tNs > troubleNs && offs.none { it.p.len > 0.12f || abs(it.yaw) > 0.05f } && (!open && !blind || tNs - openNs > (if (map) 12_000_000_000L else 1_500_000_000L))
    /** The place must be checked at once. */
    fun doubt(tNs: Long) = wasLost || blind || tNs < troubleNs || (open && tNs - openNs < 30_000_000_000L) || offs.any { it.p.len > 0.1f }

    /**
     * A known place was recognised: really we were at [p] looking at [d], when we thought to be at [p0], looking at [d0].
     * [asked]: the [version] at that time. [strong]: many marks agree very well.
     * [sigma]: how exact [p] is, in metres. Returns how far off we were when the place was put right, else 0.
     */
    fun fix(tNs: Long, p: V3, d: Quat, p0: V3, d0: Quat, asked: Int, strong: Boolean, sigma: Float = 0f): Float {
        if (asked != version || !joined) return 0f
        val e = p - p0; val ey = wrapPi(yaw(d) - yaw(d0))
        if (abs(ey) > 0.7f) return 0f
        while (offs.isNotEmpty() && tNs - offs.first().t > 1_600_000_000L || offs.size > 6) offs.removeFirst()
        // the same difference again, or, while ARCore slides away, one in the same direction that grows
        val same = offs.filter { abs(wrapPi(it.yaw - ey)) < 0.06f && ((it.p - e).len < 0.06f + 0.15f * e.len.coerceAtMost(1.5f) || it.strong && strong && it.p.len > 0.08f && (it.p dot e) > 0.8f * it.p.len * e.len) }
        offs.addLast(Off(tNs, e, ey, strong))
        val many = same.size + 1; val firm = same.count { it.strong } + (if (strong) 1 else 0)
        if (wasLost) { // nothing better is known: take it, but a far leap only when two agree
            if (e.len > 0.6f && many < 2) return 0f
            val to = turn(ey, lostP - p0) + p0 + e
            gapP = gapP + (lostP - to); gapYaw = wrapPi(gapYaw - ey); gapS = if (e.len > 0.5f) 0.3f else 0.18f
            lostP = to; align = (Quat.axis(UP, ey) * align).norm(); fixNs = tNs; fixedNs = tNs; fixes++; version++; offs.clear()
            return e.len
        }
        // while ARCore runs without a leap it takes more to contradict it
        val well = !open && !blind && tNs > troubleNs
        if (e.len < max(if (well) 0.14f else 0.1f, 3f * sigma) && abs(ey) < (if (well) 0.06f else 0.05f)) {
            fixNs = tNs; fixedNs = tNs; blind = false; open = false
            // so little that nobody sees it. Less than that is only the error of measuring
            if (!holding && strong && (e.len > 0.045f || abs(ey) > 0.02f)) lastP?.let { rp -> val now = turn(cYaw, rp) + cPos; cYaw = wrapPi(cYaw + ey * 0.05f); cPos = now + e * 0.08f - turn(cYaw, rp) }
            return 0f
        }
        if (!(if (well && e.len < 0.3f) firm >= 3 else firm >= 2 || many >= 3) || tNs - same.first().t < 90_000_000L) return 0f
        var m = e; var my = ey; for (o in same) { m = m + o.p; my += o.yaw }; m = m * (1f / many); my /= many
        if ((m - e).len > 0.08f) { m = e; my = ey } // it still slides: only the newest is right
        val rp = lastP ?: return 0f; val now = turn(cYaw, rp) + cPos
        val y = wrapPi(cYaw + my); change(y, turn(my, now - p0) + p0 + m - turn(y, rp), rp, if (m.len > 0.5f) 0.2f else 0.28f)
        troubleNs = tNs + 3_000_000_000L
        holding = false; stillNs = 0L; hn = 0; offs.clear(); fixNs = tNs; fixedNs = tNs; blind = false; open = false; fixes++; version++
        return max(m.len, 0.01f)
    }
    /**
     * A new picture. [p], [d]: ARCore's place and direction. [anchorP], [anchorQ]: the marker now, or null when ARCore does not see it.
     * [gyro]: direction of the motion sensors, or null. [still], [fromNs], [goodNs], [error], [claim], [way]: what the picture says, see [Still].
     * [hand]: how much of the picture hands cover, 0..1. [quiet]: the motion sensors say that you neither walk nor turn.
     * [map]: the app's own map can judge the place, so a leap of ARCore is not believed but checked.
     */
    fun frame(tNs: Long, p: V3, d: Quat, anchorP: V3?, anchorQ: Quat?, gyro: Quat?, still: Still.Says, fromNs: Long, goodNs: Long, error: Float, claim: Float, way: Float, hand: Float, quiet: Boolean = false, map: Boolean = false) {
        if (!joined) join(pos.copy(), yaw(q), p, d)
        val dt = if (lastNs == 0L) 0.033f else ((tNs - lastNs) / 1e9f).coerceIn(0.001f, 0.2f)
        // after a hitch of the phone a long way is no leap
        val gap = if (lastNs == 0L) dt else ((tNs - lastNs) / 1e9f).coerceIn(dt, 0.6f)
        lastNs = tNs; clock = tNs
        // 1. follow ARCore's corrections of its map
        val m = markP
        if (m != null && anchorP != null && anchorQ != null) { aYaw = yaw(markQ * anchorQ.inv()); aPos = m - turn(aYaw, anchorP) }
        val rp = raw(p); val ry = wrapPi(yaw(d) + aYaw)
        // how the direction differs from the motion sensors: this changes only when ARCore turns its world
        val tn = if (gyro == null) 0f else yaw(d * gyro.inv()).let { wrapPi(it + aYaw) }
        val before = lastP
        // nobody who stands moves half a metre in a second, and nobody at all goes that fast
        val then = ago(tNs - 350_000_000L); val slid = !wasLost && hn > 6 && (before == null || (rp - before).len <= max(0.05f, 2.4f * gap)) && (rp - then).len > (if (quiet) 0.2f else 0.9f)
        val outBefore = pos.copy(); val was = if (wasLost) lostP.copy() else if (holding) restP.copy() else turn(cYaw, if (slid) then else before ?: rp) + cPos
        // 2. did ARCore leap?
        if (before != null) {
            val step = rp - before
            val twist = if (gyro == null) 0f else wrapPi(tn - lastTurn)
            val spin = abs(wrapPi(ry - lastYaw))
            val leap = step.len > max(0.05f, 2.4f * gap) || abs(twist) > 0.05f + 0.6f * spin
            val seen = m != null && anchorP != null
            if (leap || slid || wasLost || (blind && seen)) {
                val off0 = (was - before).len + abs(cYaw) // how much we held against ARCore before
                // the place that keeps everything where it is now
                val kYaw = if (wasLost && turnable && gyro != null) wrapPi(lostTurn - tn) else wrapPi(cYaw - twist); val kPos = was - turn(kYaw, rp)
                val off1 = (turn(kYaw, rp) + kPos - rp).len + abs(kYaw)
                val standing = holding || still == Still.Says.STILL
                // ARCore back in the wrong place: a known place that was recognised says otherwise, or it did not notice that you walked
                val far = (rp - was).len; val known = fixNs != 0L && fixNs > lostNs && tNs - fixNs < 6_000_000_000L
                val fooled = if (known) far > 0.2f else wasLost && walked > 0.7f && (rp - leftP).len < 0.35f * walked
                val trust = if (wasLost || blind) seen && !fooled && (!map || far < 0.35f) else if (map || slid) false else if (standing && hand > 0.12f && off1 > off0) false else off0 < 0.05f || off1 < off0 * 0.8f || step.len > off0 * 0.5f
                if (wasLost) { backNs = tNs; offs.clear() }
                blind = (wasLost || blind) && !seen && !known
                if (!trust || wasLost) unsure(tNs)
                version++
                if (trust) { change(0f, V3(), rp, 0.12f, kYaw, was); found++ } else { change(kYaw, kPos, rp, 0.12f, kYaw, was); refused++ }
                wasLost = false; stillNs = 0L; holding = false; hn = 0; turnNow = tn
            }
        } else { turnNow = tn }
        wasLost = false
        lastP = rp; lastYaw = ry; lastTurn = tn
        turnNow += wrapPi(tn - turnNow) * approach(5f, dt)
        hp[hn % 128].set(rp); ht[hn % 128] = tNs; hn++

        // 3. standing still: nothing moves
        val real = claim < 0.88f && error > 0.2f   // the picture confirms the step that ARCore reports
        val wrong = claim > 1.35f && way > 0.04f   // the picture contradicts it
        val covered = still == Still.Says.UNSURE && holding && hand > 0.12f && tNs - stillNs < 2_500_000_000L
        val quiet = !real && (still == Still.Says.STILL || wrong && error < 2f || covered)
        if (quiet) {
            if (!holding) {
                holding = true; restRaw = rp; restC = cPos.copy(); restCYaw = cYaw; restP = turn(cYaw, rp) + cPos; restTurn = turnNow; moved = false
                if (wrong) { // what ARCore moved since the earlier picture never happened
                    val home = turn(cYaw, ago(fromNs)) + cPos
                    gapP = gapP + (restP - home); gapS = 0.12f; restP = home; moved = true
                }
            }
            if (!covered) stillNs = tNs
            // ARCore's world turns although we stand: hold that too, but let small differences pass
            val t = wrapPi(turnNow - restTurn); val over = if (abs(t) > 0.02f) t - (if (t > 0) 0.02f else -0.02f) else 0f
            cYaw = wrapPi(restCYaw - over)
            cPos = restP - turn(cYaw, rp)
        } else if (holding) {
            holding = false
            val a = ago(goodNs)
            if (!moved && ((a - restRaw).len < 0.045f || real && (rp - restRaw).len < way + 0.03f)) change(restCYaw, restC, rp, 0.15f) // ARCore was right all the time
            else { held++; change(cYaw, restP - turn(cYaw, a), rp, 0.15f) }
        }
        // a small difference to ARCore goes away while you move, too slowly to be seen
        if (!holding && before != null && cYaw == 0f && !map) {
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

    private fun ago(t: Long): V3 { for (k in 1..minOf(hn, 128)) { val i = (hn - k) % 128; if (ht[i] <= t || k == minOf(hn, 128)) return hp[i] }; return lastP ?: V3() }
}
