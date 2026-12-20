package com.alvimio.vision

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.TextView
import kotlin.math.sqrt

/** Tag for our own buttons. The hand cursor snaps to these and highlights them. */
const val SNAP = "snap"

const val ACCENT = 0xFF38E1FF.toInt()
const val ACCENT2 = 0xFF8B5CFF.toInt()

fun Context.dp(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun glass(ctx: Context, radiusDp: Float, fill: Int = 0xE00C111D.toInt(), stroke: Int = 0x40FFFFFF): GradientDrawable =
    GradientDrawable().apply {
        cornerRadius = ctx.dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(ctx.dp(1), stroke)
    }

/** Big, hand-friendly button. */
fun pill(ctx: Context, label: String, sizeSp: Float = 15f, onClick: () -> Unit): TextView =
    TextView(ctx).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(ctx.dp(14), 0, ctx.dp(14), 0)
        minHeight = ctx.dp(44)
        minWidth = ctx.dp(44)
        background = glass(ctx, 14f, 0x2EFFFFFF, 0x26FFFFFF)
        isClickable = true
        tag = SNAP
        setOnClickListener { v ->
            v.animate().alpha(0.55f).setDuration(70).withEndAction {
                v.animate().alpha(1f).setDuration(140).start()
            }.start()
            onClick()
        }
    }

fun setActive(v: View, on: Boolean, ctx: Context) {
    v.background = if (on) glass(ctx, 14f, 0x6638E1FF, ACCENT) else glass(ctx, 14f, 0x2EFFFFFF, 0x26FFFFFF)
}

// ---- small vector math (doubles) ----
fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

fun cross(a: DoubleArray, b: DoubleArray, out: DoubleArray): DoubleArray {
    val x = a[1] * b[2] - a[2] * b[1]
    val y = a[2] * b[0] - a[0] * b[2]
    val z = a[0] * b[1] - a[1] * b[0]
    out[0] = x; out[1] = y; out[2] = z
    return out
}

fun normalize(a: DoubleArray): Double {
    val n = sqrt(dot(a, a))
    if (n > 1e-9) { a[0] /= n; a[1] /= n; a[2] /= n }
    return n
}

/** out = M * v for a row-major 3x3 matrix. */
fun mul(m: FloatArray, v: DoubleArray, out: DoubleArray) {
    for (i in 0..2) out[i] = m[3 * i] * v[0] + m[3 * i + 1] * v[1] + m[3 * i + 2] * v[2]
}

/** Round, colored button (SK Vision style). */
fun round(ctx: Context, label: String, color: Int, sizeSp: Float = 18f, onClick: () -> Unit): TextView =
    TextView(ctx).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = sizeSp
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = roundBg(ctx, color, false)
        isClickable = true
        tag = SNAP
        setOnClickListener { v ->
            v.animate().alpha(0.55f).setDuration(70).withEndAction { v.animate().alpha(1f).setDuration(140).start() }.start()
            onClick()
        }
    }

fun roundBg(ctx: Context, color: Int, selected: Boolean): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    setStroke(ctx.dp(if (selected) 3 else 2), if (selected) Color.WHITE else 0x4DFFFFFF)
}
