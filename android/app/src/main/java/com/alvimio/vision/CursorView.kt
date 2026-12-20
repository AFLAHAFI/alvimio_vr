package com.alvimio.vision

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Draws the hand skeleton and the cursor ring. Never takes touches. */
class CursorView(ctx: Context, private val p: PointerController) : View(ctx) {

    var showSkeleton = true

    private val bone = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(2.5f).toFloat()
        color = 0xB3FFFFFF.toInt(); strokeCap = Paint.Cap.ROUND
    }
    private val tip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(3f).toFloat(); color = 0xFFFFFFFF.toInt()
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(8f).toFloat(); color = 0x5538E1FF
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = ctx.dp(4f).toFloat(); color = ACCENT2; strokeCap = Paint.Cap.ROUND
    }
    private val r0 = ctx.dp(17f).toFloat()
    private val r1 = ctx.dp(10f).toFloat()
    private val oval = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        if (showSkeleton && p.skeletonValid) {
            val s = p.skeleton
            val b = PointerController.BONES
            var i = 0
            while (i < b.size) {
                val a = b[i]; val z = b[i + 1]
                c.drawLine(s[2 * a], s[2 * a + 1], s[2 * z], s[2 * z + 1], bone)
                i += 2
            }
            c.drawCircle(s[8], s[9], r1 * 0.5f, tip)
            c.drawCircle(s[16], s[17], r1 * 0.5f, tip)
        }
        if (!p.visible) return
        val x = p.x; val y = p.y
        if (p.palmProgress > 0f) {
            oval.set(x - r0 * 1.8f, y - r0 * 1.8f, x + r0 * 1.8f, y + r0 * 1.8f)
            c.drawArc(oval, -90f, 360f * p.palmProgress, false, arc)
        }
        if (p.pinching) {
            c.drawCircle(x, y, r1 + glow.strokeWidth / 2, glow)
            c.drawCircle(x, y, r1, fill)
        } else {
            ring.color = if (p.hovering) ACCENT else 0xFFFFFFFF.toInt()
            c.drawCircle(x, y, r0, glow)
            c.drawCircle(x, y, r0, ring)
            c.drawCircle(x, y, r1 * 0.35f, dot)
        }
    }
}
