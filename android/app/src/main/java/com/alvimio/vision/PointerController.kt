package com.alvimio.vision

import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.hypot
import kotlin.math.max

/** A floating thing placed in the room: the screen or the keyboard. */
class WorldPanel(val view: View, val fitW: Float, val fitH: Float) {
    var yaw = 0.0
    var pitch = 0.0
    var user = 1f
    var shown = true
    var placed = false
    var seeThrough = 0f
}

/**
 * Hand input, modelled on SK Vision (MIT, Sudhakaran7) and ported to native:
 *  - cursor: fingertip when pointing, pinch point otherwise; One Euro smoothing + prediction
 *  - point and hold still = click (dwell)
 *  - pinch = touch: tap, or pinch-and-move = scroll/drag
 *  - pinch and hold still on a screen = grab it, then move your hand to move it
 *  - while grabbing, pinch with the other hand and pull apart / push together = resize
 *  - open palm held still = app ring around your hand; fist = close it
 */
class PointerController(private val root: ViewGroup, private val l: Listener) {

    interface Listener {
        fun snapTarget(x: Float, y: Float): PointF?
        fun isOnSnap(x: Float, y: Float): Boolean
        fun panelAt(x: Float, y: Float): WorldPanel?
        fun grab(p: WorldPanel, on: Boolean)
        fun grabMove(p: WorldPanel, dx: Float, dy: Float)
        fun resize(p: WorldPanel, k: Float, start: Boolean)
        fun fist()
        fun feedback(ms: Long)
    }

    class Hand {
        val p = FloatArray(42)
        var side = "?"
        var valid = false
        fun x(i: Int) = p[2 * i]
        fun y(i: Int) = p[2 * i + 1]
        fun d(a: Int, b: Int) = hypot(x(a) - x(b), y(a) - y(b))
        fun size() = max(d(0, 9), 1f)
        fun pd() = d(4, 8) / size()
        fun ext(t: Int, j: Int) = d(0, t) > d(0, j) * 1.12f
        fun open() = pd() > 0.6f && ext(8, 6) && ext(12, 10) && ext(16, 14) && ext(20, 18)
        fun fist() = d(0, 8) < d(0, 6) && d(0, 12) < d(0, 10) && d(0, 16) < d(0, 14) && d(0, 20) < d(0, 18)
        fun pointing() = ext(8, 6) && !ext(12, 10) && !ext(16, 14) && pd() > 0.42f
    }

    enum class Mode { IDLE, PRESS, DRAG, GRAB }

    var reach = 1.3f
    val hands = arrayOf(Hand(), Hand())
    var primary = -1
        private set

    var visible = false
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    var pinching = false
        private set
    var pointing = false
        private set
    var hovering = false
    var mode = Mode.IDLE
        private set
    var dwellProgress = 0f
        private set

    var palmOpen = false
        private set
    var palmX = 0f
        private set
    var palmY = 0f
        private set
    var palmSize = 0f
        private set

    private val fx = OneEuro(1.0, 0.007)
    private val fy = OneEuro(1.0, 0.007)
    private var filtX = 0f
    private var filtY = 0f
    private var rawX = 0f
    private var rawY = 0f
    private var lastUpdateNs = 0L
    private var lastSeenNs = 0L
    private var lastFrameNs = 0L

    private val histT = LongArray(24)
    private val histX = FloatArray(24)
    private val histY = FloatArray(24)
    private var histN = 0
    private var histI = 0

    private var downTime = 0L
    private var pressNs = 0L
    private var lockX = 0f
    private var lockY = 0f
    private var lockSnapped = false
    private var onsetX = 0f
    private var onsetY = 0f
    private var target: WorldPanel? = null
    private var lastSentX = -1f
    private var lastSentY = -1f
    private var grabLastX = 0f
    private var grabLastY = 0f

    private var pinch2 = false
    private var p2x = 0f
    private var p2y = 0f
    private var resizing = false
    private var span0 = 1f

    private var dwellAnchorX = 0f
    private var dwellAnchorY = 0f
    private var dwellT = 0f
    private var dwellDone = false
    private var fistT = 0

    private val density = root.resources.displayMetrics.density
    private val deadZone = 12f * density

    /** Main thread, once per analyzed camera frame. */
    fun onHands(lms: List<List<FloatArray>>, labels: List<String>, iw: Int, ih: Int) {
        val now = System.nanoTime()
        val w = root.width.toFloat()
        val h = root.height.toFloat()
        if (w <= 0f || h <= 0f || iw <= 0 || ih <= 0) return
        val s = max(w / iw, h / ih)
        val ox = (w - iw * s) / 2f
        val oy = (h - ih * s) / 2f
        for (k in 0..1) {
            val hd = hands[k]
            val lm = lms.getOrNull(k)
            if (lm == null || lm.size < 21) { hd.valid = false; continue }
            hd.valid = true
            for (i in 0 until 21) {
                hd.p[2 * i] = ox + lm[i][0] * iw * s
                hd.p[2 * i + 1] = oy + lm[i][1] * ih * s
            }
            hd.side = labels.getOrNull(k) ?: "?"
        }
        val count = hands.count { it.valid }
        if (count == 0) {
            if (now - lastSeenNs > 220_000_000L) lose()
            primary = -1
            palmOpen = false
            return
        }
        lastSeenNs = now

        // primary hand: nearest the cursor, else the right-most on screen
        primary = if (count == 1) {
            if (hands[0].valid) 0 else 1
        } else if (visible) {
            val d0 = hypot(aimX(hands[0]) - rawX, aimY(hands[0]) - rawY)
            val d1 = hypot(aimX(hands[1]) - rawX, aimY(hands[1]) - rawY)
            if (d0 <= d1) 0 else 1
        } else {
            if (hands[0].x(0) >= hands[1].x(0)) 0 else 1
        }
        val pH = hands[primary]
        val other = hands[1 - primary].takeIf { it.valid }

        pointing = !pinching && pH.pointing()
        val ax = if (pointing) pH.x(8) else aimX(pH)
        val ay = if (pointing) pH.y(8) else aimY(pH)
        rawX = ax; rawY = ay
        val sx = (w / 2 + (ax - w / 2) * reach).coerceIn(0f, w)
        val sy = (h / 2 + (ay - h / 2) * reach).coerceIn(0f, h)
        val t = now / 1e9
        filtX = fx.filter(sx.toDouble(), t).toFloat()
        filtY = fy.filter(sy.toDouble(), t).toFloat()
        lastUpdateNs = now
        histT[histI] = now; histX[histI] = filtX; histY[histI] = filtY
        histI = (histI + 1) % histT.size
        if (histN < histT.size) histN++
        if (!visible) { visible = true; x = filtX; y = filtY }

        val pd = pH.pd()
        if (!pinching && pd < 0.33f) startPinch(now)
        else if (pinching && pd > 0.5f) endPinch()

        if (other != null) {
            val pd2 = other.pd()
            pinch2 = if (pinch2) pd2 < 0.5f else pd2 < 0.36f
            p2x = (other.x(4) + other.x(8)) / 2
            p2y = (other.y(4) + other.y(8)) / 2
        } else pinch2 = false

        val ph = when {
            other != null && other.open() -> other
            !pinching && pH.open() -> pH
            else -> null
        }
        palmOpen = ph != null
        if (ph != null) { palmSize = ph.size(); palmX = ph.x(9); palmY = ph.y(9) - palmSize * 0.3f }

        if (hands.any { it.valid && it.fist() }) fistT++ else fistT = 0
        if (fistT == 6) l.fist()
    }

    private fun aimX(hd: Hand) = hd.x(5) * 0.5f + (hd.x(4) + hd.x(8)) * 0.25f
    private fun aimY(hd: Hand) = hd.y(5) * 0.5f + (hd.y(4) + hd.y(8)) * 0.25f

    private fun historyAt(tNs: Long): PointF? {
        for (k in 0 until histN) {
            val i = (histI - 1 - k + histT.size * 2) % histT.size
            if (histT[i] <= tNs) return PointF(histX[i], histY[i])
        }
        return null
    }

    private fun startPinch(now: Long) {
        val pre = historyAt(now - 90_000_000L) ?: PointF(filtX, filtY)
        val snap = l.snapTarget(pre.x, pre.y)
        lockSnapped = snap != null
        lockX = snap?.x ?: pre.x
        lockY = snap?.y ?: pre.y
        onsetX = filtX; onsetY = filtY
        pinching = true
        pointing = false
        dwellT = 0f
        target = if (lockSnapped) null else l.panelAt(lockX, lockY)
        pressNs = now
        downTime = SystemClock.uptimeMillis()
        x = lockX; y = lockY
        mode = Mode.PRESS
        send(MotionEvent.ACTION_DOWN, lockX, lockY)
        l.feedback(14)
    }

    private fun endPinch() {
        if (!pinching) return
        pinching = false
        when (mode) {
            Mode.PRESS, Mode.DRAG -> send(MotionEvent.ACTION_UP, x, y)
            Mode.GRAB -> target?.let { l.grab(it, false) }
            Mode.IDLE -> {}
        }
        mode = Mode.IDLE
        resizing = false
        target = null
        l.feedback(6)
    }

    private fun startGrab() {
        val p = target ?: return
        send(MotionEvent.ACTION_CANCEL, x, y)
        mode = Mode.GRAB
        grabLastX = x; grabLastY = y
        l.grab(p, true)
        l.feedback(28)
    }

    private fun lose() {
        if (!visible) return
        if (pinching) endPinch()
        visible = false
        hovering = false
        hands[0].valid = false
        hands[1].valid = false
        fx.reset(); fy.reset()
        histN = 0
        dwellT = 0f
        dwellProgress = 0f
        palmOpen = false
    }

    /** Main thread, every display frame. */
    fun onFrame(nowNs: Long) {
        val dt = if (lastFrameNs == 0L) 0f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = nowNs
        if (!visible) { dwellProgress = 0f; return }
        val ahead = ((System.nanoTime() - lastUpdateNs) / 1e9).coerceIn(0.0, 0.033)
        val px = filtX + (fx.speed * ahead).toFloat()
        val py = filtY + (fy.speed * ahead).toFloat()

        if (!pinching) {
            x = px; y = py
            dwell(dt)
            return
        }
        dwellProgress = 0f
        val ox = px - onsetX
        val oy = py - onsetY
        val d = hypot(ox, oy)
        if (d < deadZone) { x = lockX; y = lockY } else {
            val k = 1f - deadZone / d
            x = lockX + ox * k; y = lockY + oy * k
        }

        when (mode) {
            Mode.PRESS -> {
                if (target != null && pinch2) startGrab()
                else if (d >= deadZone) mode = Mode.DRAG
                else if (target != null && System.nanoTime() - pressNs > 520_000_000L) startGrab()
            }
            Mode.DRAG -> {
                if (target != null && pinch2) startGrab()
                else if (hypot(x - lastSentX, y - lastSentY) > 0.5f) send(MotionEvent.ACTION_MOVE, x, y)
            }
            Mode.GRAB -> {
                val p = target
                if (p != null) {
                    if (pinch2) {
                        val span = max(30f, hypot(rawX - p2x, rawY - p2y))
                        if (!resizing) { resizing = true; span0 = span; l.resize(p, 1f, true) }
                        else l.resize(p, span / span0, false)
                    } else resizing = false
                    l.grabMove(p, x - grabLastX, y - grabLastY)
                }
                grabLastX = x; grabLastY = y
            }
            Mode.IDLE -> {}
        }
    }

    private fun dwell(dt: Float) {
        if (!pointing) { dwellT = 0f; dwellProgress = 0f; dwellDone = false; return }
        val moved = hypot(x - dwellAnchorX, y - dwellAnchorY)
        if (moved > 16f * density) {
            dwellAnchorX = x; dwellAnchorY = y; dwellT = 0f
            if (moved > 24f * density) dwellDone = false
        }
        if (dwellDone) { dwellProgress = 0f; return }
        dwellT += dt
        val need = if (l.isOnSnap(x, y)) 0.45f else 0.8f
        dwellProgress = (dwellT / need).coerceIn(0f, 1f)
        if (dwellT >= need) {
            val snap = l.snapTarget(dwellAnchorX, dwellAnchorY)
            val tx = snap?.x ?: dwellAnchorX
            val ty = snap?.y ?: dwellAnchorY
            downTime = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, tx, ty)
            send(MotionEvent.ACTION_UP, tx, ty)
            l.feedback(16)
            dwellDone = true
            dwellT = 0f
            dwellProgress = 0f
        }
    }

    private fun send(action: Int, ex: Float, ey: Float) {
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, ex, ey, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(ev)
        ev.recycle()
        lastSentX = ex; lastSentY = ey
    }

    companion object {
        val BONES = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11, 11, 12,
            9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 0, 17, 17, 18, 18, 19, 19, 20
        )
        val PALM = intArrayOf(0, 1, 5, 9, 13, 17)
    }
}
