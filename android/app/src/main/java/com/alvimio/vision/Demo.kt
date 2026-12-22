package com.alvimio.vision

import android.util.Log
import kotlin.math.max

/** Debug only: plays made-up hands so every gesture can be tested without a real hand. Started with an intent extra. */
class Demo(private val what: String) {
    private class S(val t: Float, val p: SimHand.Pose, val x: Float, val y: Float, val z: Float, val p2: SimHand.Pose? = null, val x2: Float = 0f, val y2: Float = 0f)
    private val a = SimHand(5).apply { noise = 0.008f }
    private val b = SimHand(6).apply { noise = 0.008f }
    private var t0 = 0L
    private var offX = 0f; private var offY = 0f
    private var lastFeed = 0L
    private var lastLog = 0L
    private val P = SimHand.Pose.PINCH; private val R = SimHand.Pose.RELAX; private val O = SimHand.Pose.OPEN; private val I = SimHand.Pose.POINT

    private val script: List<S> = when (what) {
        "push" -> listOf(S(0f, O, 0f, 0f, .38f), S(.5f, O, 0f, 0f, .38f), S(.9f, O, 0f, 0f, .56f), S(1.0f, R, 0f, 0f, .56f), S(3f, R, 0f, 0f, .5f))
        "ring" -> listOf(S(0f, O, .1f, 0f, .45f), S(30f, O, .1f, 0f, .45f))
        "resize" -> listOf(S(0f, R, .52f, -.62f, .45f), S(1f, R, .52f, -.62f, .45f), S(1.2f, P, .52f, -.62f, .45f), S(2.4f, P, .7f, -.8f, .45f), S(30f, P, .7f, -.8f, .45f))
        "move" -> listOf(S(0f, R, 0f, 0f, .45f), S(.6f, P, 0f, 0f, .45f), S(1.6f, P, 0f, 0f, .45f), S(2.6f, P, -.45f, .1f, .5f), S(30f, P, -.45f, .1f, .5f))
        "two" -> listOf(S(0f, R, -.2f, 0f, .45f, R, .2f, 0f), S(.6f, P, -.2f, 0f, .45f, R, .2f, 0f), S(1f, P, -.2f, 0f, .45f, P, .2f, 0f), S(2f, P, -.35f, 0f, .45f, P, .35f, 0f), S(30f, P, -.35f, 0f, .45f, P, .35f, 0f))
        "cube" -> listOf(S(0f, R, -.72f, .3f, .4f), S(.8f, P, -.72f, .3f, .4f), S(1.8f, P, -.45f, -.25f, .4f), S(2.2f, R, -.45f, -.25f, .4f), S(5f, R, -.3f, -.4f, .4f), S(5.1f, R, -.3f, -.4f, .4f))
        "point" -> listOf(S(0f, I, 0f, 0f, .45f), S(30f, I, 0f, 0f, .45f))
        else -> emptyList()
    }

    private var photos: List<java.io.File>? = null
    private var shown = 0

    /** Runs real hand photos through the real hand AI and logs which poses it sees. */
    private fun photo(now: Long, eye: Eye, w: World) {
        val l = photos ?: (java.io.File(what.removePrefix("img:")).listFiles()?.sorted() ?: emptyList()).also { photos = it; Log.i("AVDEMO", "photos ${it.size}") }
        if (shown >= l.size || now - lastFeed < 300_000_000L) return
        lastFeed = now
        val f = l[shown++]
        val b = android.graphics.BitmapFactory.decodeFile(f.path) ?: return
        w.testPhoto(b) { r ->
            val k = b.width.toFloat() / b.height / eye.aspect
            val hs = HandSet()
            repeat(3) { i -> hs.feed(r.hands.map { h -> RawHand(FloatArray(21) { (h.xy[2 * it] * 2 - 1) * k }, FloatArray(21) { 1 - h.xy[2 * it + 1] * 2 }, h.world) }, now + i * 33_000_000L, eye) }
            Log.i("AVDEMO", "PHOTO ${f.name} ${r.ms.toInt()}ms " + hs.hands.filter { it.valid }.joinToString(" & ") { "gap=%.2f z=%.2f palm=%.2f pinch=${it.pinch} point=${it.pointing} open=${it.open} fist=${it.fist} victory=${it.victory}".format(it.pinchAmount, it.z, it.inPalm) }.ifEmpty { "no hand" })
        }
    }

    fun step(now: Long, eye: Eye, set: HandSet, w: World) {
        if (what.startsWith("img:")) { photo(now, eye, w); return }
        if (!w.ready) return
        if (t0 == 0L) t0 = now + 1_500_000_000L
        if (now < t0) return
        val t = (now - t0) / 1e9f
        if (now - lastLog > 500_000_000L) { lastLog = now; Log.i("AVDEMO", "$what t=%.1f ".format(t) + w.describe()) }
        if (now - lastFeed < 32_000_000L || script.isEmpty()) return
        val step = ((now - lastFeed) / 1e9f).coerceAtMost(0.2f)
        lastFeed = now
        val i = script.indexOfLast { it.t <= t }.coerceAtLeast(0)
        val s = script[i]; val n = script.getOrElse(i + 1) { s }
        val k = if (n === s) 0f else ((t - s.t) / max(n.t - s.t, 1e-3f)).coerceIn(0f, 1f)
        fun m(p: Float, q: Float) = p + (q - p) * k
        val ease = approach(20f, step)
        a.pose(if (k > 0f && n.p != s.p) n.p else s.p, ease)
        // the resize demo aims at the real corner of the first window
        if (what == "resize" && t < 0.9f) w.corner(1, -1)?.let { val p = set.hands[0]; offX += (it[0] - (if (p.valid) p.aimX else s.x)) * 0.25f; offY += (it[1] - (if (p.valid) p.aimY else s.y)) * 0.25f }
        val l = arrayListOf(a.raw(m(s.x, n.x) + offX, m(s.y, n.y) + offY, m(s.z, n.z), eye, if (s.p == I) 8 else 9))
        if (s.p2 != null) { b.pose(if (k > 0f && n.p2 != null && n.p2 != s.p2) n.p2 else s.p2, ease); l.add(b.raw(m(s.x2, n.x2), m(s.y2, n.y2), m(s.z, n.z), eye)) }
        if (t > script.last().t) l.clear()
        set.feed(l, now - 40_000_000L, eye)
    }
}
