package com.alvimio.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/** Draws hands (SK Vision style: soft palm, bones, joints), the ray, cursor and progress rings. */
class CursorView(ctx: Context, private val p: PointerController) : View(ctx) {

    var showSkeleton = true
    var palmHold = 0f
    var palmHoldX = 0f
    var palmHoldY = 0f
    var palmHoldR = 0f

    private val d = ctx.resources.displayMetrics.density
    private val palmFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2ED2DCFF }
    private val boneSoft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x4DD2DCFF; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val boneLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xD9FFFFFF.toInt(); strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND
    }
    private val joint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val prog = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5f * d; color = ACCENT; strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val oval = RectF()

    init { isClickable = false; isFocusable = false }

    override fun onDraw(c: Canvas) {
        if (showSkeleton) for (h in p.hands) if (h.valid) drawHand(c, h)
        if (palmHold > 0.03f) {
            oval.set(palmHoldX - palmHoldR, palmHoldY - palmHoldR, palmHoldX + palmHoldR, palmHoldY + palmHoldR)
            prog.strokeWidth = 6f * d
            c.drawArc(oval, -90f, 360f * palmHold, false, prog)
        }
        if (!p.visible) return
        val x = p.x
        val y = p.y
        val hot = p.hovering || p.pinching || p.mode == PointerController.Mode.GRAB
        val prim = p.primary
        if (!p.pointing && prim >= 0 && p.hands[prim].valid) {
            val h = p.hands[prim]
            ray.shader = LinearGradient(h.x(0), h.y(0), x, y, 0x00FFFFFF, if (hot) 0xF25EE0FF.toInt() else 0xCCFFFFFF.toInt(), Shader.TileMode.CLAMP)
            c.drawLine(h.x(0), h.y(0), x, y, ray)
        }
        val r = when {
            p.mode == PointerController.Mode.GRAB -> 13f
            p.pinching -> 9f
            p.pointing -> 11f
            else -> 15f
        } * d
        ring.color = if (hot) 0xFF5EE0FF.toInt() else 0xFFFFFFFF.toInt()
        c.drawCircle(x, y, r, ring)
        if (p.pinching) c.drawCircle(x, y, r, fill)
        if (p.dwellProgress > 0.03f) {
            val rr = 22f * d
            oval.set(x - rr, y - rr, x + rr, y + rr)
            prog.strokeWidth = 5f * d
            c.drawArc(oval, -90f, 360f * p.dwellProgress, false, prog)
        }
    }

    private fun drawHand(c: Canvas, h: PointerController.Hand) {
        path.reset()
        PointerController.PALM.forEachIndexed { k, i -> if (k == 0) path.moveTo(h.x(i), h.y(i)) else path.lineTo(h.x(i), h.y(i)) }
        path.close()
        c.drawPath(path, palmFill)
        boneSoft.strokeWidth = h.size() * 0.2f
        val b = PointerController.BONES
        var i = 0
        while (i < b.size) {
            c.drawLine(h.x(b[i]), h.y(b[i]), h.x(b[i + 1]), h.y(b[i + 1]), boneSoft)
            i += 2
        }
        i = 0
        while (i < b.size) {
            c.drawLine(h.x(b[i]), h.y(b[i]), h.x(b[i + 1]), h.y(b[i + 1]), boneLine)
            i += 2
        }
        for (k in 0 until 21) c.drawCircle(h.x(k), h.y(k), 2.6f * d, joint)
    }
}
