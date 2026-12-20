package com.alvimio.vision

import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns hand landmarks into a smooth cursor and real touch events.
 *
 * - Aim point sits between the index knuckle and the pinch point, so closing the
 *   pinch barely moves the cursor.
 * - One Euro filter + short prediction: steady when still, no lag when moving.
 * - On pinch start the touch lands where the cursor was ~90 ms BEFORE the pinch
 *   (the pinch motion itself drags the hand), and snaps to a nearby button.
 * - A dead zone while holding keeps taps as taps; past it, moves become drags/scrolls.
 * - Open palm held for 0.7 s toggles the hand menu.
 */
class PointerController(private val root: ViewGroup, private val listener: Listener) {

    interface Listener {
        fun onPalmMenu()
        fun snapTarget(x: Float, y: Float): PointF?
        fun onPinch(down: Boolean)
    }

    var reach = 1.35f

    // state read by CursorView
    var visible = false
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    var pinching = false
        private set
    var hovering = false
    var palmProgress = 0f
        private set
    val skeleton = FloatArray(42)
    var skeletonValid = false
        private set

    private val fx = OneEuro(1.0, 0.007)
    private val fy = OneEuro(1.0, 0.007)
    private var filtX = 0f
    private var filtY = 0f
    private var lastUpdateNs = 0L
    private var lastSeenNs = 0L

    private val histT = LongArray(24)
    private val histX = FloatArray(24)
    private val histY = FloatArray(24)
    private var histN = 0
    private var histI = 0

    private var ratioF = 1f
    private var downTime = 0L
    private var lockX = 0f
    private var lockY = 0f
    private var onsetX = 0f
    private var onsetY = 0f
    private var lastSentX = -1f
    private var lastSentY = -1f
    private var palmStartNs = 0L
    private var palmCooldownNs = 0L

    private val density = root.resources.displayMetrics.density
    private val deadZone = 12f * density

    /** Called on the main thread for every analyzed camera frame. */
    fun onHand(lm: List<FloatArray>?, iw: Int, ih: Int) {
        val now = System.nanoTime()
        if (lm == null || lm.size < 21) {
            if (now - lastSeenNs > 220_000_000L) lose()
            return
        }
        lastSeenNs = now
        val w = root.width.toFloat()
        val h = root.height.toFloat()
        if (w <= 0f || h <= 0f || iw <= 0 || ih <= 0) return

        // same crop as PreviewView FILL_CENTER
        val s = max(w / iw, h / ih)
        val ox = (w - iw * s) / 2f
        val oy = (h - ih * s) / 2f
        for (i in 0 until 21) {
            skeleton[2 * i] = ox + lm[i][0] * iw * s
            skeleton[2 * i + 1] = oy + lm[i][1] * ih * s
        }
        skeletonValid = true

        fun d3(a: Int, b: Int): Float {
            val dx = (lm[a][0] - lm[b][0]) * iw
            val dy = (lm[a][1] - lm[b][1]) * ih
            val dz = (lm[a][2] - lm[b][2]) * iw
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        val size = max(d3(0, 9), 1e-3f)
        val ratio = d3(4, 8) / size
        ratioF += (ratio - ratioF) * 0.6f

        // aim point (normalized), then to screen, then reach gain around the centre
        val ax = lm[5][0] * 0.55f + (lm[4][0] + lm[8][0]) * 0.5f * 0.45f
        val ay = lm[5][1] * 0.55f + (lm[4][1] + lm[8][1]) * 0.5f * 0.45f
        var sx = ox + ax * iw * s
        var sy = oy + ay * ih * s
        sx = (w / 2 + (sx - w / 2) * reach).coerceIn(0f, w)
        sy = (h / 2 + (sy - h / 2) * reach).coerceIn(0f, h)

        val t = now / 1e9
        filtX = fx.filter(sx.toDouble(), t).toFloat()
        filtY = fy.filter(sy.toDouble(), t).toFloat()
        lastUpdateNs = now
        histT[histI] = now; histX[histI] = filtX; histY[histI] = filtY
        histI = (histI + 1) % histT.size
        if (histN < histT.size) histN++
        if (!visible) { visible = true; x = filtX; y = filtY }

        // pinch with hysteresis
        if (!pinching && ratioF < 0.32f) startPinch(now)
        else if (pinching && ratioF > 0.48f) endPinch()

        // open palm = all four fingers straight and thumb away from index
        val open = !pinching && ratioF > 0.9f &&
            d3(0, 8) > d3(0, 6) * 1.15f && d3(0, 12) > d3(0, 10) * 1.15f &&
            d3(0, 16) > d3(0, 14) * 1.15f && d3(0, 20) > d3(0, 18) * 1.15f
        if (open && now > palmCooldownNs) {
            if (palmStartNs == 0L) palmStartNs = now
            palmProgress = ((now - palmStartNs) / 700_000_000f).coerceIn(0f, 1f)
            if (palmProgress >= 1f) {
                palmStartNs = 0L; palmProgress = 0f
                palmCooldownNs = now + 1_500_000_000L
                listener.onPalmMenu()
            }
        } else { palmStartNs = 0L; palmProgress = 0f }
    }

    private fun historyAt(tNs: Long): PointF? {
        var best: PointF? = null
        for (k in 0 until histN) {
            val i = (histI - 1 - k + histT.size * 2) % histT.size
            if (histT[i] <= tNs) { best = PointF(histX[i], histY[i]); break }
        }
        return best
    }

    private fun startPinch(now: Long) {
        val pre = historyAt(now - 90_000_000L) ?: PointF(filtX, filtY)
        val snap = listener.snapTarget(pre.x, pre.y)
        lockX = snap?.x ?: pre.x
        lockY = snap?.y ?: pre.y
        onsetX = filtX; onsetY = filtY
        pinching = true
        downTime = SystemClock.uptimeMillis()
        x = lockX; y = lockY
        send(MotionEvent.ACTION_DOWN, lockX, lockY)
        listener.onPinch(true)
    }

    private fun endPinch() {
        if (!pinching) return
        pinching = false
        send(MotionEvent.ACTION_UP, x, y)
        listener.onPinch(false)
    }

    private fun lose() {
        if (!visible) return
        if (pinching) endPinch()
        visible = false
        skeletonValid = false
        hovering = false
        fx.reset(); fy.reset()
        histN = 0
        ratioF = 1f
        palmStartNs = 0L; palmProgress = 0f
    }

    /** Called every display frame: predicts between camera frames and drives drags. */
    fun onFrame(nowNs: Long) {
        if (!visible) return
        val ahead = ((System.nanoTime() - lastUpdateNs) / 1e9).coerceIn(0.0, 0.033)
        val px = filtX + (fx.speed * ahead).toFloat()
        val py = filtY + (fy.speed * ahead).toFloat()
        if (pinching) {
            val ox = px - onsetX
            val oy = py - onsetY
            val d = hypot(ox, oy)
            if (d < deadZone) { x = lockX; y = lockY } else {
                val k = 1f - deadZone / d
                x = lockX + ox * k
                y = lockY + oy * k
            }
            if (hypot(x - lastSentX, y - lastSentY) > 0.5f) send(MotionEvent.ACTION_MOVE, x, y)
        } else {
            x = px; y = py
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
    }
}
