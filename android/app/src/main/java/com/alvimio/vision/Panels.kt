package com.alvimio.vision

import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Round app buttons around your open hand. */
class RingWin(world: World, private val pages: List<List<Btn>>) : CanvasWin(world, "ring", "Apps", "🖐", 0.335f, 1000, 1000, gpu = false) {
    override val hasBar = false
    override val movable = false
    override val ownAlpha = true
    override val poke = true
    override val saved = false
    override val dwell = 0.5f
    override val slop = 26f
    private var page = 0

    init { show(0) }

    fun show(p: Int) { page = p; btns = pages[p]; hov.fill(null); downOn.fill(null); dirty = true }

    override fun paint(c: Canvas) {
        Ui.fill.color = 0xD0080C18.toInt(); c.drawCircle(500f, 500f, 498f, Ui.fill)
        Ui.fill.color = 0x66000000; c.drawCircle(500f, 500f, 215f, Ui.fill)
        for (b in btns) {
            val hot = b in hov || b in downOn
            val x = b.r.centerX(); val y = b.r.centerY()
            val rad = 84f * (if (b in downOn) 1.08f else if (hot) 1.04f else 0.94f)
            Ui.ball(c, x, y - 14, rad, if (hot) Ui.mix(b.color, 0xFFFFFFFF.toInt(), 0.25f) else b.color, hot || b.on())
            Ui.center(c, b.icon, x, y - 14, 76f)
            Ui.center(c, b.label, x, y + 94, 40f, 0xFFFFFFFF.toInt(), 214f)
        }
        val h = hov.firstOrNull { it != null }
        Ui.center(c, h?.label?.ifEmpty { "Close" } ?: "ALVIMIO", 500f, 640f, 46f, if (h != null) 0xFF38E1FF.toInt() else Ui.MUTED, 330f)
    }

    companion object {
        /** Places [items] on a circle, with ✕ in the middle. */
        fun circle(items: List<Btn>, close: () -> Unit): List<Btn> {
            val n = items.size
            return items.mapIndexed { i, b ->
                val a = -PI / 2 + i * 2 * PI / n
                val x = 500 + cos(a).toFloat() * 370f; val y = 500 + sin(a).toFloat() * 370f
                Btn(RectF(x - 92, y - 104, x + 92, y + 104), b.icon, b.label, b.color, true, b.on, null, b.act)
            } + Btn(RectF(415f, 415f, 585f, 585f), "✕", "", 0xFF3A2433.toInt(), true) { close() }
        }
    }
}

/** Tools and colours of the 3D Studio. */
class StudioWin(world: World, private val st: Studio) : CanvasWin(world, "studio", "3D Studio", "🧊", 0.62f, 1240, 640) {
    override val poke = true
    override val twoHand = false
    override val dwell = 0.55f
    private var sure = 0L

    init {
        bars = listOf(BarBtn(0, "?") { world.toast("Pinch in the air and pull = new shape. Pinch a shape = move it. Both hands = size and turn.", 7000) }, closeBtn())
        val l = ArrayList<Btn>()
        val tools = listOf(Triple(Tool.HAND, "✋", "Move"), Triple(Tool.CUBE, "⬛", "Cube"), Triple(Tool.SPHERE, "⚫", "Ball"), Triple(Tool.CYLINDER, "🥫", "Cylinder"),
            Triple(Tool.CONE, "🔺", "Cone"), Triple(Tool.RING, "⭕", "Ring"), Triple(Tool.PEN, "✏", "Draw"), Triple(Tool.ERASE, "🧽", "Erase"))
        tools.forEachIndexed { i, (t, ic, n) -> l.add(Btn(RectF(i * 152f + 17, 14f, i * 152f + 157, 154f), ic, n, on = { st.tool == t }) { st.tool = t }) }
        val models = listOf(Triple(Tool.STAR, "⭐", "Star"), Triple(Tool.HEART, "❤", "Heart"), Triple(Tool.GEM, "💎", "Diamond"), Triple(Tool.VASE, "🏺", "Vase"), Triple(Tool.TREE, "🎄", "Tree"), Triple(Tool.ROCKET, "🚀", "Rocket"))
        models.forEachIndexed { i, (t, ic, n) -> l.add(Btn(RectF(i * 203f + 17, 168f, i * 203f + 208, 318f), ic, n, 0xFF2B2150.toInt(), on = { st.tool == t }) { st.tool = t }) }
        COLORS.forEachIndexed { i, c -> l.add(Btn(RectF(i * 122f + 17, 336f, i * 122f + 125, 444f), "", "", c, true, { st.color == c }) { st.paint(c) }) }
        val acts = listOf(
            Btn(RectF(), "↶", "Undo") { st.undo() }, Btn(RectF(), "⧉", "Copy") { st.duplicate() },
            Btn(RectF(), "📏", "Snap 1 cm", on = { st.snap }) { st.snap = !st.snap },
            Btn(RectF(), "〰", "Line size") { st.penR = when { st.penR < 0.005f -> 0.006f; st.penR < 0.01f -> 0.014f; else -> 0.003f }; world.toast("Line: %.0f mm".format(st.penR * 2000)) },
            Btn(RectF(), "📦", "Save GLB", 0xFF1B4D3A.toInt()) { world.exportStudio(false) },
            Btn(RectF(), "🖨", "Save STL", 0xFF1B4D3A.toInt()) { world.exportStudio(true) },
            Btn(RectF(), "🗑", "Clear all", 0xFF5A2233.toInt()) { val n = System.currentTimeMillis(); if (n - sure < 4000) { st.clear(); sure = 0 } else { sure = n; world.toast("Press Clear all again to delete everything") } })
        acts.forEachIndexed { i, b -> l.add(Btn(RectF(i * 174f + 17, 464f, i * 174f + 179, 624f), b.icon, b.label, b.color, false, b.on, null, b.act)) }
        btns = l
    }

    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) { super.release(pid, px, py, cancel); dirty = true }

    override fun paint(c: Canvas) {
        c.drawColor(Ui.BG)
        for (b in btns) {
            paintBtn(c, b)
            if (b.round && b.on()) { Ui.line.color = 0xFFFFFFFF.toInt(); Ui.line.strokeWidth = 9f; c.drawCircle(b.r.centerX(), b.r.centerY(), 51f, Ui.line) }
        }
    }

    companion object {
        val COLORS = intArrayOf(0xFF38E1FF.toInt(), 0xFF3D7CFF.toInt(), 0xFF8B5CFF.toInt(), 0xFFFF5FD2.toInt(), 0xFFFF4D4D.toInt(), 0xFFFF9B2F.toInt(), 0xFFFFD23F.toInt(), 0xFF3DFFA8.toInt(), 0xFFF2F5FA.toInt(), 0xFF3A4152.toInt())
    }
}

/** Gesture guide, opened on the first start and from the app ring. */
class HelpWin(world: World) : CanvasWin(world, "help", "How to use your hands", "👋", 0.72f, 1000, 760) {
    private val rows = listOf(
        Triple("🤏", "Pinch", "Click. Move while pinching to scroll."),
        Triple("☝", "Point and hold still", "Click without pinching."),
        Triple("↔", "Pinch a corner or side", "Pull to change the size."),
        Triple("✊", "Pinch the top bar", "Move it. Reach out for more distance."),
        Triple("🙌", "Pinch with both hands", "Pull apart: bigger. Together: smaller."),
        Triple("✋", "Open hand, push forward", "The window slides away from you."),
        Triple("🖐", "Open hand, hold still", "Your apps appear. A fist closes them."),
        Triple("✌", "Two fingers, hold still", "Take a photo."))

    init { bars = listOf(closeBtn()); btns = listOf(Btn(RectF(340f, 672f, 660f, 750f), "", "Got it", 0xFF1E7FA6.toInt()) { world.close(this) }) }

    override fun paint(c: Canvas) {
        c.drawColor(Ui.BG)
        rows.forEachIndexed { i, (a, b, d) ->
            val y = 48f + i * 80
            Ui.center(c, a, 70f, y, 54f)
            Ui.left(c, b, 135f, y - 18, 39f, 0xFF38E1FF.toInt()); Ui.left(c, d, 135f, y + 21, 34f, Ui.INK)
        }
        for (b in btns) paintBtn(c, b, 38f)
    }
}
