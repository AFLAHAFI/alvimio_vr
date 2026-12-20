package com.alvimio.vision

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

/**
 * Palm launcher (from SK Vision): hold an open palm still and round app buttons
 * appear in a circle around your hand. It follows the hand; a fist or ✕ closes it.
 */
class AppRing(ctx: Context, items: List<Item>, private val onClose: () -> Unit) {

    class Item(val icon: String, val label: String, val color: Int, val action: () -> Unit)

    val view = FrameLayout(ctx)
    var isOpen = false
        private set
    private var keep = 0f
    private var cx = 0f
    private var cy = 0f
    private val radius = ctx.dp(150).toFloat()
    private val btn = ctx.dp(58)
    private val buttons = ArrayList<View>()

    init {
        view.visibility = View.GONE
        view.isClickable = false
        items.forEachIndexed { i, item ->
            val ang = -Math.PI / 2 + i * Math.PI * 2 / items.size
            val cell = FrameLayout(ctx)
            val b = round(ctx, item.icon, item.color, 22f) { item.action(); hide() }
            cell.addView(b, FrameLayout.LayoutParams(btn, btn, Gravity.CENTER_HORIZONTAL or Gravity.TOP))
            cell.addView(TextView(ctx).apply {
                text = item.label; textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                setShadowLayer(4f, 0f, 1f, Color.BLACK)
            }, FrameLayout.LayoutParams(ctx.dp(90), ctx.dp(18), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = btn + ctx.dp(2) })
            cell.tag = floatArrayOf((cos(ang) * radius).toFloat(), (sin(ang) * radius).toFloat())
            view.addView(cell, FrameLayout.LayoutParams(ctx.dp(90), btn + ctx.dp(22)))
            buttons.add(cell)
        }
        val close = round(ctx, "✕", 0x8C000000.toInt(), 20f) { hide() }
        val cc = FrameLayout(ctx).apply { addView(close, FrameLayout.LayoutParams(ctx.dp(52), ctx.dp(52), Gravity.CENTER)) }
        cc.tag = floatArrayOf(0f, 0f)
        view.addView(cc, FrameLayout.LayoutParams(ctx.dp(90), ctx.dp(52)))
        buttons.add(cc)
    }

    fun show(x: Float, y: Float) {
        isOpen = true
        keep = 3.5f
        cx = x; cy = y
        view.visibility = View.VISIBLE
        follow(x, y, 1f)
        buttons.forEachIndexed { i, b ->
            b.scaleX = 0f; b.scaleY = 0f; b.alpha = 0f
            b.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(i * 18L).setDuration(320)
                .setInterpolator(OvershootInterpolator(1.6f)).start()
        }
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        view.visibility = View.GONE
        onClose()
    }

    /** Keep the ring around the palm while it is visible. */
    fun follow(x: Float, y: Float, k: Float = 0.35f) {
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val r = radius + btn
        val tx = if (w > 2 * r) x.coerceIn(r, w - r) else w / 2
        val ty = if (h > 2 * r) y.coerceIn(r * 0.85f, h - r * 0.85f) else h / 2
        cx += (tx - cx) * k
        cy += (ty - cy) * k
        for (b in buttons) {
            val o = b.tag as FloatArray
            val bw = b.layoutParams.width
            b.translationX = cx + o[0] - bw / 2f
            b.translationY = cy + o[1] - btn / 2f
        }
        keep = 2.5f
    }

    /** Call every frame with the time step; closes the ring a while after the palm is gone. */
    fun tick(dt: Float, palmVisible: Boolean) {
        if (!isOpen || palmVisible) return
        keep -= dt
        if (keep <= 0f) hide()
    }
}
