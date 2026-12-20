package com.alvimio.vision

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Floating in-VR keyboard. Grab its top bar (or pinch-hold anywhere on it) to move it. */
class KeyboardPanel(private val act: MainActivity) {

    val view = FrameLayout(act)
    private val out: TextView
    private var buf = StringBuilder()
    private var shift = false
    private val letterKeys = ArrayList<TextView>()

    init {
        view.background = glass(act, 24f, 0xEB0A0F1A.toInt(), 0x47FFFFFF)
        view.clipToOutline = true
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(act.dp(10), act.dp(4), act.dp(10), act.dp(10))
        }
        view.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // top bar: grab handle + close
        val top = FrameLayout(act)
        top.setOnTouchListener(act.dragListener { act.keyboardPanel })
        top.addView(View(act).apply { background = glass(act, 5f, 0x66FFFFFF, 0x00000000) },
            FrameLayout.LayoutParams(act.dp(130), act.dp(8), Gravity.CENTER))
        top.addView(round(act, "✕", 0x66FF4D6D, 15f) { act.closeKeyboard() },
            FrameLayout.LayoutParams(act.dp(36), act.dp(36), Gravity.END or Gravity.CENTER_VERTICAL))
        col.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(40)))

        out = TextView(act).apply {
            textSize = 20f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT
            background = glass(act, 12f, 0x73000000, 0x26FFFFFF)
            setPadding(act.dp(14), 0, act.dp(14), 0)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            hint = "Tap a text box on the screen, then type"
            setHintTextColor(0x80FFFFFF.toInt())
        }
        col.addView(out, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(44)).apply { bottomMargin = act.dp(6) })

        val rows = listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")
        rows.forEachIndexed { ri, r ->
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            if (ri == 3) row.addView(key("⇧", 1.3f) { toggleShift() })
            for (ch in r) {
                val k = key(ch.toString(), 1f) { typeChar(ch) }
                if (ch.isLetter()) letterKeys.add(k)
                row.addView(k)
            }
            if (ri == 3) row.addView(key("⌫", 1.3f) { backspace() })
            col.addView(row)
        }
        val last = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        last.addView(key("@", 1f) { typeStr("@") })
        last.addView(key(".com", 1.4f) { typeStr(".com") })
        last.addView(key("space", 4f) { typeStr(" ") })
        last.addView(key(".", 1f) { typeStr(".") })
        last.addView(key("↵ Go", 1.8f, ACCENT) { enter() })
        col.addView(last)
    }

    private fun key(label: String, weight: Float, color: Int = 0x2EFFFFFF, fn: () -> Unit): TextView {
        val k = pill(act, label, 17f, fn)
        k.background = glass(act, 12f, color, 0x26FFFFFF)
        k.setPadding(0, 0, 0, 0)
        k.minWidth = 0
        k.layoutParams = LinearLayout.LayoutParams((act.dp(48) * weight).toInt(), act.dp(46)).apply { setMargins(act.dp(3), act.dp(3), act.dp(3), act.dp(3)) }
        return k
    }

    private fun toggleShift() {
        shift = !shift
        for (k in letterKeys) k.text = if (shift) k.text.toString().uppercase() else k.text.toString().lowercase()
    }

    private fun typeChar(c: Char) {
        typeStr((if (shift) c.uppercaseChar() else c).toString())
        if (shift) toggleShift()
    }

    private fun typeStr(s: String) {
        buf.append(s)
        show()
        act.typeText(s)
    }

    private fun backspace() {
        if (buf.isNotEmpty()) buf.setLength(buf.length - 1)
        show()
        act.typeKey(KeyEvent.KEYCODE_DEL)
    }

    private fun enter() {
        buf.clear()
        show()
        act.typeKey(KeyEvent.KEYCODE_ENTER)
    }

    private fun show() { out.text = buf.takeLast(48) }
}
