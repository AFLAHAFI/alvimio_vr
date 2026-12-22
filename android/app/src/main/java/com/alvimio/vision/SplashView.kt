package com.alvimio.vision

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** ALVIMIO intro shown while the camera and hand model start. */
class SplashView(ctx: Context) : FrameLayout(ctx) {

    private val msg: TextView
    private val spin: ObjectAnimator

    init {
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF071226.toInt(), 0xFF03050B.toInt(), 0xFF140B2A.toInt())
        )
        isClickable = true

        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        addView(col, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        val ring = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.SWEEP_GRADIENT
                colors = intArrayOf(ACCENT, ACCENT2, 0xFFFF5FD2.toInt(), ACCENT)
            }
        }
        val eye = TextView(ctx).apply {
            text = "👁"; textSize = 34f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF05070D.toInt()) }
        }
        val rs = ctx.dp(96)
        ring.addView(eye, LayoutParams(ctx.dp(80), ctx.dp(80), Gravity.CENTER))
        col.addView(ring, LinearLayout.LayoutParams(rs, rs))
        spin = ObjectAnimator.ofFloat(ring, View.ROTATION, 0f, 360f).apply {
            duration = 5000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator(); start()
        }
        spin.addUpdateListener { eye.rotation = -ring.rotation }

        val title = TextView(ctx).apply {
            text = "ALVIMIO Vision"; textSize = 34f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt()); setPadding(0, ctx.dp(18), 0, ctx.dp(4))
        }
        col.addView(title)
        title.post {
            title.paint.shader = LinearGradient(0f, 0f, title.width.toFloat(), 0f,
                intArrayOf(0xFFFFFFFF.toInt(), ACCENT, ACCENT2), null, Shader.TileMode.CLAMP)
            title.invalidate()
        }
        col.addView(TextView(ctx).apply {
            text = "Mixed reality · Hand control"; textSize = 15f; setTextColor(0xB3FFFFFF.toInt()); gravity = Gravity.CENTER
        })
        msg = TextView(ctx).apply {
            text = "Starting camera…"; textSize = 14f; setTextColor(ACCENT); gravity = Gravity.CENTER
            setPadding(0, ctx.dp(22), 0, 0)
        }
        col.addView(msg)
        col.addView(TextView(ctx).apply {
            text = "🤏 Pinch = click   ·   Pinch a corner = resize   ·   ✋ Push = move away   ·   🖐 Hold = apps"
            textSize = 12f; setTextColor(0x80FFFFFF.toInt()); gravity = Gravity.CENTER; setPadding(0, ctx.dp(10), 0, 0)
        })

        col.alpha = 0f; col.scaleX = 0.85f; col.scaleY = 0.85f
        col.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(700).setInterpolator(OvershootInterpolator(1.4f)).start()
    }

    fun setMessage(s: String) { msg.text = s }

    fun finish() {
        animate().alpha(0f).scaleX(1.06f).scaleY(1.06f).setDuration(450).withEndAction {
            spin.cancel()
            visibility = View.GONE
        }.start()
    }
}
