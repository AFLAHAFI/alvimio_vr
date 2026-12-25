package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

enum class Zone { CONTENT, BAR, MOVE, RESIZE }

/**
 * Where a ray meets a window. [lx]/[ly] are metres from the centre of the content, [sx]/[sy] tell which edge or corner;
 * on a bar, [sy] is 1 for the tools above the content and -1 for the strip below it.
 */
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
    /** Put away into the dock: it goes on running, but is not drawn and cannot be touched. */
    var hidden = false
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

    /** Height of the tools above the content, in pixels of the content. */
    open val topPx = 0
    val topH: Float get() = w * topPx / pxW
    /** The strip below the content: close, put away, title. */
    val barH: Float get() = if (hasBar) max(w, h) * BAR else 0f
    /** Width of the strip in heights of the strip. */
    val barLong: Float get() { val a = pxH.toFloat() / pxW; return 1f / (max(1f, a) * BAR) }
    /** The upper and lower edge of everything, measured from the middle of the content. */
    val outTop: Float get() = h / 2 + topH
    val outBot: Float get() = h / 2 + barH
    /** Stands straight like a wall screen. Otherwise it leans towards your eyes. */
    open val upright = true

    fun look(p: V3, eye: V3, prev: Basis?) = Basis.facing(p, if (upright) V3(eye.x, p.y, eye.z) else eye, prev)

    fun place(p: V3, eye: V3, instant: Boolean = false) {
        tPos.set(p); tB = look(p, eye, tB); vel.set(V3())
        if (instant) { pos.set(tPos); b = tB; w = tW }
    }

    /** Puts the window at [p], turned by [yaw], as it stood before. */
    fun put(p: V3, yaw: Float) { tPos.set(p); val n = V3(kotlin.math.sin(yaw), 0f, kotlin.math.cos(yaw)); tB = Basis.facing(p, p + n, tB); vel.set(V3()) }
    val yaw: Float get() = kotlin.math.atan2(tB.n.x, tB.n.z)

    open fun step(dt: Float, eye: V3) {
        val v = vel.len
        if (v > 0.002f) {
            tPos.set(tPos + vel * dt)
            keepInReach(eye)
            tB = look(tPos, eye, tB)
            vel.set(vel * kotlin.math.exp(-5f * dt))
        }
        val k = approach(22f, dt)
        pos.set(pos.lerp(tPos, k))
        b = b.blend(tB, k)
        w += (tW - w) * k
        appear += ((if (closing || hidden) 0f else 1f) - appear) * approach(if (closing || hidden) 16f else 11f, dt)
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
        val top = outTop; val bot = outBot
        val sy = if (ly > (top - bot) / 2) 1 else -1
        if (abs(lx) <= hw && topPx > 0 && ly > hh && ly <= top) return Hit(this, Zone.BAR, lx, ly, t, p, 0, 1)
        if (abs(lx) <= hw && hasBar && ly < -hh && ly >= -bot) return Hit(this, Zone.BAR, lx, ly, t, p, 0, -1)
        if (movable) {
            val c = hypot(abs(lx) - hw, if (sy > 0) ly - top else ly + bot)
            val inside = abs(lx) < hw && ly < top && ly > -bot
            if (c < (if (inside) m * 0.45f else m * 1.25f)) return Hit(this, Zone.RESIZE, lx, ly, t, p, sx, sy)
        }
        if (abs(lx) <= hw && abs(ly) <= hh) return Hit(this, Zone.CONTENT, lx, ly, t, p)
        if (movable) {
            if (ly <= top && ly >= -bot && abs(lx) <= hw + m) return Hit(this, Zone.RESIZE, lx, ly, t, p, sx, 0)
            if (abs(lx) <= hw && ly < -bot && ly >= -bot - m * 1.3f) return Hit(this, Zone.MOVE, lx, ly, t, p)
            if (abs(lx) <= hw && ly > top && ly <= top + m * 0.8f) return Hit(this, Zone.MOVE, lx, ly, t, p)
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

    /** Button of a bar under [x], or -1: then the bar moves the window. */
    open fun barButton(x: Hit): Int = -1
    open fun barPress(i: Int) {}
    open fun barHover(i: Int) {}

    companion object { const val BAR = 0.066f }
}
