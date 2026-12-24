package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

enum class Zone { CONTENT, BAR, MOVE, RESIZE }

/** Where a ray meets a window. [lx]/[ly] are metres from the window centre, [sx]/[sy] tell which edge or corner. */
class Hit(val win: Win, val zone: Zone, val lx: Float, val ly: Float, val t: Float, val p: V3, val sx: Int = 0, val sy: Int = 0) {
    val px: Float get() = (lx / win.w + 0.5f) * win.pxW
    val py: Float get() = (0.5f - ly / win.h) * win.pxH
}

/**
 * A floating window that stays where you put it in the room.
 * Position and size glide to their targets, so every movement looks smooth.
 * No Android classes here, so the whole hand control can be unit tested on a computer.
 */
abstract class Win(val id: String, var title: String, width: Float, val pxW: Int, val pxH: Int) {
    val pos = V3(0f, 0f, -1.3f)
    var b = Basis(V3(1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, 0f, 1f))
    var w = width
    val tPos = pos.copy()
    var tB = b
    var tW = width
    val vel = V3()
    val h: Float get() = w * pxH / pxW

    var appear = 0f
    var closing = false
    open val hasBar = true
    open val movable = true
    open val holdToGrab = false
    /** Tap by bending the pointing finger. */
    open val poke = false
    /** Second hand on the content starts a two-hand resize. */
    open val twoHand = true
    open val minW = 0.22f
    open val maxW = 3.2f
    open val deadZone = 0.06f
    open val dwell = 0.9f

    // drawn state
    var hot: Zone? = null
    var hotX = 0
    var hotY = 0
    var held = false
    var glow = 0f

    private val refW: Float get() = max(w, h * 0.8f)
    val barH: Float get() = refW * 0.085f
    val barW: Float get() = barH * 10f
    val gap: Float get() = barH * 0.14f

    fun place(p: V3, eye: V3, instant: Boolean = false) {
        tPos.set(p); tB = Basis.facing(p, eye, tB); vel.set(V3())
        if (instant) { pos.set(tPos); b = tB; w = tW }
    }

    open fun step(dt: Float, eye: V3) {
        val v = vel.len
        if (v > 0.002f) {
            tPos.set(tPos + vel * dt)
            keepInReach(eye)
            tB = Basis.facing(tPos, eye, tB)
            vel.set(vel * kotlin.math.exp(-5f * dt))
        }
        val k = approach(22f, dt)
        pos.set(pos.lerp(tPos, k))
        b = b.blend(tB, k)
        w += (tW - w) * k
        appear += ((if (closing) 0f else 1f) - appear) * approach(if (closing) 16f else 11f, dt)
        glow = max(0f, glow - dt * 2.5f)
    }

    fun keepInReach(eye: V3) {
        val d = tPos - eye
        val l = d.len
        if (l < 0.3f) tPos.set(eye + d.norm() * 0.3f) else if (l > 8f) tPos.set(eye + d.norm() * 8f)
    }

    /** Which part of the window a ray hits. [d] has a view depth of 1, so t is the distance in metres. */
    open fun hit(o: V3, d: V3): Hit? {
        val den = d dot b.n
        if (abs(den) < 1e-4f) return null
        val t = ((pos - o) dot b.n) / den
        if (t < 0.05f) return null
        val p = o + d * t
        val rel = p - pos
        val lx = rel dot b.r
        val ly = rel dot b.u
        val hw = w / 2; val hh = h / 2
        val m = (0.055f * t).coerceIn(0.02f, 0.14f)
        val sx = if (lx > 0) 1 else -1
        val sy = if (ly > 0) 1 else -1
        if (hasBar && ly > hh && ly <= hh + gap + barH && abs(lx) <= barW / 2) return Hit(this, Zone.BAR, lx, ly, t, p)
        if (movable) {
            val c = hypot(abs(lx) - hw, abs(ly) - hh)
            val inside = abs(lx) < hw && abs(ly) < hh
            if (c < (if (inside) m * 0.45f else m * 1.25f)) return Hit(this, Zone.RESIZE, lx, ly, t, p, sx, sy)
        }
        if (abs(lx) <= hw && abs(ly) <= hh) return Hit(this, Zone.CONTENT, lx, ly, t, p)
        if (movable) {
            if (abs(ly) <= hh && abs(lx) <= hw + m) return Hit(this, Zone.RESIZE, lx, ly, t, p, sx, 0)
            if (abs(lx) <= hw && ly < -hh && ly >= -hh - m * 1.2f) return Hit(this, Zone.MOVE, lx, ly, t, p)
            if (!hasBar && abs(lx) <= hw && ly > hh && ly <= hh + m * 1.2f) return Hit(this, Zone.MOVE, lx, ly, t, p)
        }
        return null
    }

    /** Nearest thing to press around a content point, in pixels; null = press exactly there. */
    open fun snap(px: Float, py: Float): FloatArray? = null
    open fun clickable(px: Float, py: Float): Boolean = true
    open fun hover(pid: Int, px: Float, py: Float) {}
    open fun unhover(pid: Int) {}
    open fun press(pid: Int, px: Float, py: Float) {}
    open fun drag(pid: Int, px: Float, py: Float) {}
    open fun release(pid: Int, px: Float, py: Float, cancel: Boolean) {}
    /** The fingers already began to open [s] seconds ago: what was dragged since then does not count. */
    open fun undo(pid: Int, s: Float) {}

    /** Bar button under a point, or -1. [u] runs 0..10 along the bar. */
    open fun barButton(u: Float): Int = -1
    open fun barPress(i: Int) {}
    open fun barHover(i: Int) {}
}
