package com.alvimio.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/** Something you can do in empty air, such as building in the 3D Studio. */
interface AirTool {
    val active: Boolean
    /** Distance to the object under the ray, or null. */
    fun pick(o: V3, d: V3): Float?
    fun press(pid: Int, p: V3, o: V3, d: V3)
    fun move(pid: Int, p: V3)
    fun release(pid: Int)
    fun hoverAt(pid: Int, p: V3?, o: V3, d: V3)
}

interface Host {
    val eye: Eye
    val wins: List<Win>
    /** Always in front of everything else: the dock and the app library. */
    val front: List<Win>
    /** Only [front] reacts. */
    val only: Boolean
    val air: AirTool
    fun haptic(ms: Long)
    fun click()
    fun focus(w: Win)
    fun palmMenu(at: V3, pid: Int)
    fun palmFollow(at: V3, pid: Int)
    fun fist()
    fun victory()
}

enum class Mode { IDLE, PRESS, DRAG, MOVE, RESIZE, TWO, AIR, DONE }

/** One cursor: a hand or a finger on the glass. */
class Pointer(val id: Int) {
    // the last places and sizes of the window that this hand holds
    private val kept = Array(40) { V3() }; private val keptW = FloatArray(40); private val keptT = LongArray(40)
    internal var keepN = 0
    internal fun keep(p: V3, w: Float, t: Long) { val i = keepN % 40; kept[i].set(p); keptW[i] = w; keptT[i] = t; keepN++ }
    /** Index of the place at time [t], or -1. */
    internal fun before(t: Long): Int { for (k in 1..minOf(keepN, 40)) { val i = (keepN - k) % 40; if (keptT[i] <= t) return i }; return -1 }
    internal fun place(i: Int) = kept[i].copy()
    internal fun width(i: Int) = keptW[i]

    var on = false
    var nx = 0f; var ny = 0f
    var down = false
    var wasDown = false
    var pointing = false
    var z = 0.45f
    var ray = V3()
    var mode = Mode.IDLE
    var win: Win? = null
    var hit: Hit? = null

    // drawn state
    val cursor = V3()
    var cursorOn = false
    var hot = false
    var progress = 0f

    // press
    internal var pressT = 0f
    internal var lockX = 0f; internal var lockY = 0f
    internal var onX = 0f; internal var onY = 0f
    internal var lastPx = 0f; internal var lastPy = 0f
    internal var dead = 0f
    // move and resize
    internal var z0 = 0f
    internal var d0 = 0f
    internal var offX = 0f; internal var offY = 0f
    internal var planeP = V3(); internal var planeB: Basis? = null
    internal var anchor = V3(); internal var g0X = 0f; internal var g0Y = 0f
    internal var aX = 0f; internal var aY = 0f
    internal var w0 = 0f
    internal val vel = V3()
    internal val lastPos = V3()
    // dwell
    internal var dwX = 0f; internal var dwY = 0f; internal var dwT = 0f; internal var dwDone = false
    // poke
    internal var taps = -1
    internal var quiet = 0f; internal var bent = 0f
    // palm
    internal var palmX = 0f; internal var palmY = 0f; internal var palmZ = 0f; internal var palmT = 0f
    internal var palmUsed = false
    internal var pushWin: Win? = null
    internal var pushPrev = 0f; internal var pushV = 0f
    var pushing = false
    var palmHold = 0f
    internal var fistT = 0f
    internal var vicT = 0f; internal var vicDone = false
}

/**
 * All hand control.
 *  pinch on content = press, then drag to scroll        pinch on the bar = move (pull or push the hand for depth)
 *  pinch on a corner or side = resize                   both hands pinching one window = resize and move
 *  open palm moving forward = push the window away      open palm held still = app ring
 *  point and hold still = click                         pointing finger bent quickly = tap (keyboard)
 */
class Interaction(private val h: Host) {
    val pointers = arrayOf(Pointer(0), Pointer(1), Pointer(2))
    /** Open palm pushes windows away. Off: it is the same hand as the menu, so windows moved when nobody wanted it. */
    var pushOn = false
    private var twoSpan = 1f
    private var twoW = 1f
    private var twoWin: Win? = null
    private val twoOff = V3()
    private var twoD = 1f
    private var twoZ = 1f

    fun update(dt: Float, nowNs: Long, hands: Array<Hand>) {
        for (i in 0..1) {
            val p = pointers[i]; val a = hands[i]
            p.on = a.valid
            a.firm = when (p.mode) { Mode.MOVE, Mode.RESIZE, Mode.TWO, Mode.AIR -> 1f; Mode.DRAG -> if (p.win?.poke == true) 0.35f else 0f; else -> 0f }
            if (a.valid) { p.nx = a.aimX; p.ny = a.aimY; p.down = a.pinch; p.pointing = a.pointing; p.z = a.z } else p.down = false
        }
        for (w in h.wins) { w.hot = null; w.held = false }
        now = nowNs
        for (p in pointers) one(p, dt, if (p.id < 2) hands[p.id] else null)
        twoHands()
    }

    private var now = 0L

    private fun one(p: Pointer, dt: Float, hand: Hand?) {
        if (!p.on) {
            if (p.mode != Mode.IDLE) end(p, true)
            p.wasDown = false; p.cursorOn = false; p.hit = null; p.progress = 0f
            p.dwT = 0f; p.palmT = 0f; p.palmHold = 0f; p.pushing = false; p.pushWin = null; p.palmUsed = false
            p.taps = -1
            h.air.hoverAt(p.id, null, h.eye.pos, h.eye.f)
            for (w in h.wins) w.unhover(p.id)
            for (w in h.front) w.unhover(p.id)
            return
        }
        val e = h.eye
        p.ray = e.ray(p.nx, p.ny)
        p.quiet = max(0f, p.quiet - dt); p.bent = max(0f, p.bent - dt)
        if (p.down && !p.wasDown) begin(p, hand)
        else if (!p.down && p.wasDown) end(p, false, hand)
        p.wasDown = p.down

        if (p.mode == Mode.IDLE || p.mode == Mode.DONE) {
            p.hit = pick(p.ray)
            val hit = p.hit
            for (w in h.wins) if (w !== hit?.win) w.unhover(p.id)
            for (w in h.front) if (w !== hit?.win) w.unhover(p.id)
            hover(p, hit)
            if (hand != null && p.mode == Mode.IDLE) {
                dwell(p, dt, hit)
                poke(p, hand)
                palm(p, dt, hand)
            }
            p.hot = hit != null
            val at = hit?.t ?: if (h.air.active) reachDepth(p.z) else 1.3f
            p.cursor.set(e.pos + p.ray * at)
            h.air.hoverAt(p.id, if (h.air.active && hit == null && !h.only) p.cursor else null, e.pos, p.ray)
        } else {
            p.progress = 0f; p.dwT = 0f; p.palmHold = 0f
            if (hand != null) p.taps = hand.taps
            hold(p, dt)
        }
        // the cursor hides while the open palm is a menu or a push
        p.cursorOn = !(hand != null && hand.open && p.mode == Mode.IDLE && h.front.isEmpty())
    }

    private fun pick(d: V3): Hit? {
        val o = h.eye.pos
        var best: Hit? = null
        for (w in h.front) { val x = w.hit(o, d) ?: continue; if (best == null || x.t < best.t) best = x }
        if (best != null || h.only) return best
        for (w in h.wins) {
            if (w.closing || w.hidden) continue
            val x = w.hit(o, d) ?: continue
            if (best == null || x.t < best.t) best = x
        }
        if (h.air.active) { val t = h.air.pick(o, d); if (t != null && (best == null || t < best.t)) return null }
        return best
    }

    private fun hover(p: Pointer, hit: Hit?) {
        if (hit == null) return
        val w = hit.win
        if (w.hot == null) { w.hot = hit.zone; w.hotX = hit.sx; w.hotY = hit.sy }
        if (hit.zone == Zone.CONTENT) w.hover(p.id, hit.px, hit.py) else w.unhover(p.id)
        w.barHover(if (hit.zone == Zone.BAR) w.barButton(hit) else -1)
    }

    // ------------------------------------------------------------------ pinch

    private fun begin(p: Pointer, hand: Hand?) {
        // aim with the position from just before the pinch, because closing the fingers drags the hand
        val pre = hand?.aimed() ?: floatArrayOf(p.nx, p.ny)
        p.lockX = pre[0]; p.lockY = pre[1]
        p.onX = p.nx; p.onY = p.ny
        p.pressT = 0f
        val ray = h.eye.ray(pre[0], pre[1])
        val hit = pick(ray)
        p.hit = hit
        h.haptic(14)
        if (hit == null) {
            p.win = null
            if (h.air.active && !h.only) {
                p.mode = Mode.AIR
                h.air.press(p.id, h.eye.pos + p.ray * reachDepth(p.z), h.eye.pos, ray)
            } else p.mode = Mode.DONE
            return
        }
        val w = hit.win
        p.win = w
        // bending the finger on a key can end in a pinch: that is still the same press
        if (p.bent > 0f && w.poke && hit.zone == Zone.CONTENT) { p.mode = Mode.DONE; return }
        h.focus(w)
        val other = pointers.firstOrNull { it !== p && it.win === w && (it.mode == Mode.MOVE || it.mode == Mode.RESIZE || (w.twoHand && (it.mode == Mode.PRESS || it.mode == Mode.DRAG))) }
        if (other != null && w.movable) { startTwo(other, p, w); return }
        when (hit.zone) {
            Zone.CONTENT -> {
                val s = w.snap(hit.px, hit.py)
                p.lastPx = s?.get(0) ?: hit.px; p.lastPy = s?.get(1) ?: hit.py
                p.mode = Mode.PRESS
                w.press(p.id, p.lastPx, p.lastPy)
            }
            Zone.BAR -> {
                val i = w.barButton(hit)
                if (i >= 0) { p.mode = Mode.DONE; h.click(); w.barPress(i) } else startMove(p, w, hit)
            }
            Zone.MOVE -> startMove(p, w, hit)
            Zone.RESIZE -> startResize(p, w, hit)
        }
    }

    private fun hold(p: Pointer, dt: Float) {
        val e = h.eye
        val w = p.win
        p.pressT += dt
        when (p.mode) {
            Mode.PRESS, Mode.DRAG -> if (w != null) {
                // the fingers are still closing in the first moment: that is not a drag
                if (p.mode == Mode.PRESS && p.pressT < 0.14f && hypot((p.nx - p.onX) * e.aspect, p.ny - p.onY) < 0.2f) {
                    val k = approach(25f, dt); p.onX += (p.nx - p.onX) * k; p.onY += (p.ny - p.onY) * k
                }
                val dx = (p.nx - p.onX) * e.aspect; val dy = p.ny - p.onY
                val dist = hypot(dx, dy)
                // a hand is never quite still during a click: in the first moment only a clear movement is a drag
                if (p.mode == Mode.PRESS) p.dead = w.deadZone + max(0f, 0.15f - w.deadZone) * ((0.55f - p.pressT) / 0.25f).coerceIn(0f, 1f)
                val dz = p.dead
                var x = p.lockX; var y = p.lockY
                if (dist > dz) { val k = 1f - dz / dist; x += dx * k / e.aspect; y += dy * k; if (p.mode == Mode.PRESS) p.mode = Mode.DRAG }
                val d = e.ray(x, y)
                val den = d dot w.b.n
                if (abs(den) > 1e-4f) {
                    val t = ((w.pos - e.pos) dot w.b.n) / den
                    if (t > 0.05f) {
                        val c = e.pos + d * t
                        p.cursor.set(c)
                        if (p.mode == Mode.DRAG) {
                            val rel = c - w.pos
                            p.lastPx = (((rel dot w.b.r) / w.w + 0.5f) * w.pxW).coerceIn(0f, w.pxW - 1f)
                            p.lastPy = ((0.5f - (rel dot w.b.u) / w.h) * w.pxH).coerceIn(0f, w.pxH - 1f)
                            w.drag(p.id, p.lastPx, p.lastPy)
                        }
                    }
                }
                if (p.mode == Mode.PRESS && w.holdToGrab && w.movable) {
                    p.progress = ((p.pressT - 0.35f) / 0.5f).coerceIn(0f, 1f)
                    if (p.pressT > 0.85f) {
                        w.release(p.id, p.lastPx, p.lastPy, true)
                        p.progress = 0f
                        h.haptic(30)
                        p.hit?.let { startMove(p, w, it) }
                    }
                }
            }
            Mode.MOVE -> if (w != null) {
                w.held = true
                val c = e.pos + p.ray * (p.d0 * depthGain(p.z, p.z0))
                val before = w.tPos.copy()
                w.tPos.set(c - w.tB.off(p.offX, p.offY))
                w.tB = w.look(w.tPos, e.pos, w.tB)
                w.tPos.set(c - w.tB.off(p.offX, p.offY))
                w.keepInReach(e.pos)
                if (dt > 1e-4f) p.vel.set(p.vel.lerp((w.tPos - before) * (1f / dt), approach(14f, dt)))
                p.keep(w.tPos, w.tW, now)
                p.cursor.set(c)
            }
            Mode.RESIZE -> if (w != null) {
                w.held = true; w.hot = Zone.RESIZE; w.hotX = p.hit?.sx ?: 1; w.hotY = p.hit?.sy ?: 1
                val pb = p.planeB
                if (pb != null) {
                    val den = p.ray dot pb.n
                    if (abs(den) > 1e-4f) {
                        val t = ((p.planeP - e.pos) dot pb.n) / den
                        if (t > 0.05f) {
                            val c = e.pos + p.ray * t
                            val rel = c - p.anchor
                            val gx = p.g0X; val gy = p.g0Y
                            val k = ((rel dot pb.r) * gx + (rel dot pb.u) * gy) / (gx * gx + gy * gy)
                            w.tW = (p.w0 * k).coerceIn(w.minW, w.maxW)
                            val kk = w.tW / p.w0
                            w.tPos.set(p.anchor - pb.off(p.aX * kk, p.aY * kk))
                            p.keep(w.tPos, w.tW, now)
                            p.cursor.set(c)
                        }
                    }
                }
            }
            Mode.AIR -> {
                val c = e.pos + p.ray * reachDepth(p.z)
                p.cursor.set(c)
                h.air.move(p.id, c)
            }
            else -> {}
        }
        p.hot = true
    }

    private fun end(p: Pointer, lost: Boolean, hand: Hand? = null) {
        val w = p.win
        when (p.mode) {
            Mode.PRESS, Mode.DRAG -> { if (hand != null && !lost && p.mode == Mode.DRAG) w?.undo(p.id, (now - hand.openNs) / 1e9f); p.quiet = 0.15f; w?.release(p.id, p.lastPx, p.lastPy, lost && p.mode == Mode.PRESS); if (p.mode == Mode.PRESS && !lost) h.click() }
            Mode.MOVE, Mode.RESIZE -> if (w != null) {
                // opening the fingers pulls the window along a little: take the place from just before
                val i = if (hand != null && !lost) p.before(hand.openNs + 40_000_000L) else -1
                if (i >= 0 && (p.place(i) - w.tPos).len < 0.35f) { w.tPos.set(p.place(i)); w.tW = p.width(i); if (p.mode == Mode.MOVE) w.tB = w.look(w.tPos, h.eye.pos, w.tB) }
                w.vel.set(V3()) // it stays exactly where you let go
                h.haptic(8)
            }
            Mode.TWO -> {
                twoWin = null
                val o = pointers.firstOrNull { it !== p && it.mode == Mode.TWO }
                if (o != null && w != null) startMoveAt(o, w)
            }
            Mode.AIR -> h.air.release(p.id)
            else -> {}
        }
        p.mode = Mode.IDLE
        p.win = null
        p.progress = 0f
    }

    // ------------------------------------------------------------------ move, resize

    private fun startMove(p: Pointer, w: Win, hit: Hit) {
        if (!w.movable) { p.mode = Mode.DONE; return }
        p.mode = Mode.MOVE
        w.vel.set(V3()); p.vel.set(V3()); p.keepN = 0
        p.offX = hit.lx; p.offY = hit.ly
        // start from the ray as it is now, so the window does not jump
        p.d0 = hit.t
        p.z0 = p.z
        val now = h.eye.pos + p.ray * p.d0
        val rel = now - w.pos
        p.offX = rel dot w.b.r; p.offY = rel dot w.b.u
        w.glow = 1f
    }

    private fun startMoveAt(p: Pointer, w: Win) {
        val den = p.ray dot w.b.n
        val t = if (abs(den) > 1e-4f) ((w.pos - h.eye.pos) dot w.b.n) / den else 1f
        val c = h.eye.pos + p.ray * max(t, 0.2f)
        val rel = c - w.pos
        startMove(p, w, Hit(w, Zone.MOVE, rel dot w.b.r, rel dot w.b.u, max(t, 0.2f), c))
    }

    private fun startResize(p: Pointer, w: Win, hit: Hit) {
        p.mode = Mode.RESIZE
        w.vel.set(V3()); p.keepN = 0
        p.planeP = w.pos.copy(); p.planeB = w.b
        p.w0 = w.w
        // the opposite side stays in place while you pull; aX/aY is that side measured from the centre
        p.aX = -hit.sx * w.w / 2; p.aY = if (hit.sy > 0) -w.outBot else if (hit.sy < 0) w.outTop else 0f
        p.anchor = w.pos + w.b.off(p.aX, p.aY)
        val den = p.ray dot w.b.n
        val t = if (abs(den) > 1e-4f) ((w.pos - h.eye.pos) dot w.b.n) / den else hit.t
        val rel = h.eye.pos + p.ray * t - p.anchor
        p.g0X = if (hit.sx == 0) 0f else rel dot w.b.r
        p.g0Y = if (hit.sy == 0) 0f else rel dot w.b.u
        if (hypot(p.g0X, p.g0Y) < 0.02f) { p.g0X = -2 * p.aX; p.g0Y = -2 * p.aY }
        w.glow = 1f
    }

    private fun startTwo(a: Pointer, b: Pointer, w: Win) {
        if (a.mode == Mode.PRESS || a.mode == Mode.DRAG) w.release(a.id, a.lastPx, a.lastPy, true)
        a.mode = Mode.TWO; b.mode = Mode.TWO
        a.win = w; b.win = w
        a.progress = 0f
        twoWin = w
        twoSpan = max(span(a, b), 0.05f)
        twoW = w.w
        twoZ = (a.z + b.z) / 2
        val d = h.eye.ray((a.nx + b.nx) / 2, (a.ny + b.ny) / 2)
        val den = d dot w.b.n
        twoD = if (abs(den) > 1e-4f) max(0.2f, ((w.pos - h.eye.pos) dot w.b.n) / den) else 1f
        val rel = h.eye.pos + d * twoD - w.pos
        twoOff.set(V3((rel dot w.b.r) / w.w, (rel dot w.b.u) / w.w, 0f))
        w.vel.set(V3()); w.glow = 1f
        h.haptic(28)
    }

    private fun span(a: Pointer, b: Pointer) = hypot((a.nx - b.nx) * h.eye.aspect, a.ny - b.ny)

    private fun twoHands() {
        val w = twoWin ?: return
        val l = pointers.filter { it.mode == Mode.TWO }
        if (l.size < 2) { twoWin = null; return }
        val a = l[0]; val b = l[1]
        w.held = true; w.hot = Zone.RESIZE; w.hotX = 0; w.hotY = 0
        w.tW = (twoW * span(a, b) / twoSpan).coerceIn(w.minW, w.maxW)
        val e = h.eye
        val c = e.pos + e.ray((a.nx + b.nx) / 2, (a.ny + b.ny) / 2) * (twoD * depthGain((a.z + b.z) / 2, twoZ))
        w.tPos.set(c - w.tB.off(twoOff.x * w.tW, twoOff.y * w.tW))
        w.tB = w.look(w.tPos, e.pos, w.tB)
        w.tPos.set(c - w.tB.off(twoOff.x * w.tW, twoOff.y * w.tW))
        w.keepInReach(e.pos)
        a.cursor.set(e.pos + a.ray * twoD); b.cursor.set(e.pos + b.ray * twoD)
    }

    /** Pull the hand in or push it out while holding: the window follows, amplified. Small shakes do nothing. */
    private fun depthGain(z: Float, z0: Float): Float {
        val r = z / max(z0, 0.05f)
        val x = when { r > 1.07f -> r - 0.07f; r < 0.93f -> r + 0.07f; else -> 1f }
        return x.pow(1.9f).coerceIn(0.2f, 6f)
    }

    // ------------------------------------------------------------------ point and hold, poke

    private fun dwell(p: Pointer, dt: Float, hit: Hit?) {
        val w = hit?.win
        val bar = if (hit != null && hit.zone == Zone.BAR && w != null) w.barButton(hit) else -1
        val content = hit != null && hit.zone == Zone.CONTENT && w != null && w.clickable(hit.px, hit.py)
        if (!p.pointing || hit == null || w == null || (!content && bar < 0)) {
            p.dwT = 0f; p.progress = 0f
            if (!p.pointing) p.dwDone = false
            p.dwX = p.nx; p.dwY = p.ny
            return
        }
        val moved = hypot((p.nx - p.dwX) * h.eye.aspect, p.ny - p.dwY)
        if (moved > 0.075f) { p.dwX = p.nx; p.dwY = p.ny; p.dwT = 0f; p.dwDone = false }
        p.dwT += dt
        val need = if (p.dwDone) w.dwell * 2.2f else w.dwell
        p.progress = if (p.dwDone && !w.poke) 0f else ((p.dwT - 0.12f) / (need - 0.12f)).coerceIn(0f, 1f)
        if (p.dwDone && !w.poke) return
        if (p.dwT >= need) {
            p.dwT = 0f; p.dwDone = true; p.progress = 0f
            if (bar >= 0) { h.click(); h.haptic(16); w.barPress(bar) } else tap(p, w, hit.px, hit.py)
        }
    }

    private fun tap(p: Pointer, w: Win, px: Float, py: Float) {
        val s = w.snap(px, py)
        val x = s?.get(0) ?: px; val y = s?.get(1) ?: py
        h.focus(w)
        w.press(p.id, x, y)
        w.release(p.id, x, y, false)
        h.click(); h.haptic(16)
    }

    /** The pointing finger bends quickly, like on a real key. The key is the one it pointed at before it bent. */
    private fun poke(p: Pointer, hand: Hand) {
        val n = hand.taps
        if (n == p.taps) return
        val first = p.taps < 0
        p.taps = n
        if (first || p.quiet > 0f) return
        val a = hand.aimed()
        val hit = pick(h.eye.ray(a[0], a[1])) ?: return
        if (!hit.win.poke || hit.zone != Zone.CONTENT) return
        p.quiet = 0.3f; p.bent = 0.3f; p.dwT = 0f; p.dwDone = true
        tap(p, hit.win, hit.px, hit.py)
    }

    // ------------------------------------------------------------------ open palm, fist, victory

    private fun palm(p: Pointer, dt: Float, a: Hand) {
        if (a.fist) { p.fistT += dt; if (p.fistT > 0.25f && p.fistT - dt <= 0.25f) h.fist() } else p.fistT = 0f
        if (a.victory) {
            p.vicT += dt
            if (p.vicT > 0.9f && !p.vicDone) { p.vicDone = true; h.victory() }
        } else { p.vicT = 0f; p.vicDone = false }

        if (!a.open) { p.palmT = 0f; p.palmHold = 0f; p.pushWin = null; p.pushing = false; p.palmUsed = false; return }
        val e = h.eye
        val cx = (a.x[0] + a.x[9]) / 2; val cy = (a.y[0] + a.y[9]) / 2
        val ray = e.ray(cx, cy)
        val at = e.pos + ray * a.z
        if (h.only || h.front.isNotEmpty()) { h.palmFollow(at, p.id); p.palmT = 0f; p.palmHold = 0f; p.palmUsed = true; return }

        val w = pick(ray)?.win
        if (pushOn && w != null && w.movable) {
            val s = (at - w.pos) dot w.b.n
            if (p.pushWin !== w) { p.pushWin = w; p.pushPrev = s; p.pushV = 0f } else if (dt > 1e-4f) {
                val v = (p.pushPrev - s) / dt
                p.pushPrev = s
                p.pushV += (v - p.pushV) * approach(16f, dt)
                val was = p.pushing
                p.pushing = if (was) p.pushV > 0.05f else p.pushV > 0.16f
                if (p.pushing) {
                    if (!was) h.haptic(18)
                    p.palmUsed = true
                    val dir = (w.tPos - e.pos).norm()
                    w.vel.set(dir * (p.pushV * PUSH_GAIN).coerceAtMost(4f))
                    w.glow = 1f
                }
            }
        } else { p.pushWin = null; p.pushing = false }

        if (p.palmUsed) { p.palmT = 0f; p.palmHold = 0f; return }
        val still = hypot((cx - p.palmX) * e.aspect, cy - p.palmY) < a.size * 0.35f && abs(a.z - p.palmZ) < 0.05f
        if (still) p.palmT += dt else { p.palmT = 0f; p.palmX = cx; p.palmY = cy; p.palmZ = a.z }
        val need = if (w != null) 0.95f else 0.6f
        p.palmHold = ((p.palmT - 0.15f) / (need - 0.15f)).coerceIn(0f, 1f)
        if (p.palmT >= need) { p.palmT = 0f; p.palmHold = 0f; p.palmUsed = true; h.haptic(25); h.palmMenu(at, p.id) }
    }

    companion object {
        private const val PUSH_GAIN = 7f

        /** Hand distance to working distance for building in the air: your arm feels about twice as long. */
        fun reachDepth(z: Float): Float { val s = max(z, 0.15f); return s * 1.35f + 1.6f * max(0f, s - 0.32f) }
    }
}
