package com.alvimio.vision

/**
 * Decides what to do with each picture: find out where it was taken, learn from it, or see whether this is the room of the last time.
 * No Android classes here: the real walk of a real phone is replayed through it on a computer.
 */
class RoomMind(private val log: WalkLog) {
    var atlas = Atlas(); private set
    /** The map knows enough to judge ARCore. */
    @Volatile var usable = false; private set
    @Volatile var marks = FloatArray(0); private set
    var learnt = 0; private set
    private var learnNs = 0L

    // the map of the last time
    private var old: Atlas? = null; private var found: ((Float, V3) -> Unit)? = null; private var oldNs = 0L
    private var lastYaw = 0f; private var lastBy: V3? = null

    /**
     * After [Atlas.picture]. We think that it was taken at [p], looking at [q]. [hide]: parts with hands, 0..1. [doubt]: the place may be wrong.
     * [may]: the place is sure and the picture calm enough to learn. [pts]: [n] places measured by ARCore.
     */
    fun work(p: V3, q: Quat, now: Long, hide: List<FloatArray>, doubt: Boolean, may: Boolean, scanning: Boolean, pts: FloatArray, n: Int, mask: ByteArray? = null): Atlas.Fix? {
        val a = atlas
        a.look(q, hide, mask)
        // near where we think we are; when that fails and we are not sure, anywhere in the room
        var x = a.find(p, q, if (doubt) 0.9f else 0.5f)
        if (x == null && doubt && a.size > 60) x = a.find(p, q, 0f)
        // learn only when this picture fits the map, or shows something new
        val fits = if (x == null) !usable || a.expect(p, q) < 40 else (x.pos - p).len < 0.1f
        if (may && fits && (a.wants(p, q) || now - learnNs > 700_000_000L && (scanning || a.expect(p, q) < 80))) {
            learnNs = now
            // ARCore's own place and not the one just found: small errors of that one would add up while the map grows
            learnt += a.learn(p, q, now, pts, n); marks = a.points()
            if (!usable && a.size >= 90) { usable = true; log.add(now, "map can be used, ${a.size} marks") }
        }
        old?.let { again(it, p, q, now) }
        return if (usable || doubt) x else null // a map of a few marks must not correct a tracker that runs well
    }

    private fun yaw(q: Quat): Float { val f = q.rot(V3(0f, 0f, -1f)); return kotlin.math.atan2(-f.x, -f.z) }

    /** Is this the room of the last time? Two pictures must say the same. */
    private fun again(o: Atlas, p: V3, q: Quat, now: Long) {
        if (oldNs == 0L) oldNs = now
        if (now - oldNs > 60_000_000_000L) { old = null; log.add(now, "not the room of last time"); return }
        o.copyPicture(atlas)
        val f = o.find(V3(), q, 0f, true) ?: return
        val y = wrapPi(yaw(q) - yaw(f.q)); val by = p - Quat.axis(UP, y).rot(f.pos)
        val b = lastBy; val same = b != null && kotlin.math.abs(wrapPi(lastYaw - y)) < 0.06f && (b - by).len < 0.25f
        lastYaw = y; lastBy = by
        if (!same) return
        old = null; o.move(y, by); o.join(atlas); atlas = o; usable = o.size >= 90; marks = o.points()
        log.add(now, "ROOM RECOGNISED, %d marks".format(o.size)); found?.invoke(y, by)
    }

    /** [b]: the saved map. [f] gets how the old coordinates turn and move into the present ones. */
    fun know(b: ByteArray, f: (Float, V3) -> Unit) { val o = Atlas(); if (o.load(b) && o.size > 150) { found = f; oldNs = 0L; lastBy = null; old = o } }
    fun save(): ByteArray? = if (old == null && atlas.size > 200) atlas.save() else null
    fun forget() { atlas.forget(); old = null; usable = false; marks = FloatArray(0) }
}
