package com.alvimio.vision

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Head-locked menu opened by an open palm (or the ☰ orb). Replaces the old bottom bar. */
class HandMenu(act: MainActivity, items: List<Triple<String, String, () -> Unit>>) {

    val view = FrameLayout(act)
    var isOpen = false
        private set

    init {
        view.setBackgroundColor(0x99000000.toInt())
        view.visibility = View.GONE
        view.isClickable = true
        view.setOnClickListener { hide() }

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = glass(act, 26f, 0xF00B101C.toInt(), 0x55FFFFFF)
            setPadding(act.dp(18), act.dp(14), act.dp(18), act.dp(18))
            isClickable = true // taps on the card do not close the menu
        }
        view.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        card.addView(TextView(act).apply {
            text = "ALVIMIO Vision"
            setTextColor(ACCENT); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, act.dp(10))
        })

        var row: LinearLayout? = null
        items.forEachIndexed { i, (icon, label, fn) ->
            if (i % 4 == 0) {
                row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
                card.addView(row)
            }
            val b = pill(act, "$icon\n$label", 13f) { fn() }
            b.setLineSpacing(0f, 1.1f)
            b.setTextColor(Color.WHITE)
            row?.addView(b, LinearLayout.LayoutParams(act.dp(112), act.dp(66)).apply { setMargins(act.dp(5), act.dp(5), act.dp(5), act.dp(5)) })
        }
    }

    fun show() {
        if (isOpen) return
        isOpen = true
        view.alpha = 0f; view.scaleX = 0.94f; view.scaleY = 0.94f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        view.animate().alpha(0f).setDuration(150).withEndAction { view.visibility = View.GONE }.start()
    }

    fun toggle() = if (isOpen) hide() else show()
}
