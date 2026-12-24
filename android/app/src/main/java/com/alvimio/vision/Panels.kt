package com.alvimio.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import kotlin.concurrent.thread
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

    /** No gaps to miss: the middle is ✕, and around it counts the button in that direction, also a little outside the circle. */
    override fun near(px: Float, py: Float, s: Float): Btn? {
        val x = px - 500; val y = py - 500; val r = kotlin.math.hypot(x, y)
        if (r < 150f) return btns.lastOrNull()
        if (r < 190f || r > 720f) return null
        return btns.dropLast(1).maxByOrNull { val a = it.r.centerX() - 500; val b = it.r.centerY() - 500; (a * x + b * y) / kotlin.math.hypot(a, b) }
    }

    override fun hit(o: V3, d: V3): Hit? {
        super.hit(o, d)?.let { return it }
        val den = d dot b.n
        if (kotlin.math.abs(den) < 1e-4f) return null
        val t = ((pos - o) dot b.n) / den
        if (t < 0.05f) return null
        val p = o + d * t; val rel = p - pos; val x = rel dot b.r; val y = rel dot b.u
        return if (kotlin.math.hypot(x, y) < w * 0.72f) Hit(this, Zone.CONTENT, x, y, t, p) else null
    }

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

/** Small pictures of the shapes, drawn once from the real models. */
object Thumbs {
    private const val S = 150
    @Volatile private var pics: Map<Shape, Bitmap> = emptyMap()
    fun of(s: Shape) = pics[s]

    fun make(done: () -> Unit) {
        if (pics.isNotEmpty()) return
        thread(isDaemon = true) {
            try { pics = Shape.values().filter { it != Shape.STROKE }.associateWith { draw(Shapes.of(it), Models.usual(it) ?: 0xFF6FC7F2.toInt()) }; done() } catch (e: Throwable) { android.util.Log.w("Thumbs", "draw", e) }
        }
    }

    private fun draw(m: Mesh, color: Int): Bitmap {
        val b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        val q = Quat.axis(V3(1f, 0f, 0f), 0.35f) * Quat.axis(V3(0f, 1f, 0f), -0.6f)
        val n = m.v.size / 6
        val p = Array(n) { q.rot(V3(m.v[6 * it], m.v[6 * it + 1], m.v[6 * it + 2])) }
        val light = V3(0.35f, 0.75f, 0.6f).norm()
        val col = IntArray(n) { i ->
            val d = q.rot(V3(m.v[6 * i + 3], m.v[6 * i + 4], m.v[6 * i + 5])); val own = m.c?.get(i) ?: 0
            val k = 0.42f + 0.62f * maxOf(0f, d dot light)
            val c = if (own != 0) own else color
            if (k <= 1f) Ui.mix(0xFF000000.toInt(), c, k) else Ui.mix(c, 0xFFFFFFFF.toInt(), (k - 1f) * 2.5f)
        }
        var r = 0.01f; for (x in p) r = maxOf(r, kotlin.math.abs(x.x), kotlin.math.abs(x.y))
        val k = S * 0.47f / r
        // far triangles first
        val order = (0 until m.i.size / 3).filter { t -> val a = p[m.i[3 * t].toInt() and 0xFFFF]; val c = p[m.i[3 * t + 1].toInt() and 0xFFFF]; val d = p[m.i[3 * t + 2].toInt() and 0xFFFF]; (c.x - a.x) * (d.y - a.y) - (c.y - a.y) * (d.x - a.x) > 0f }
            .sortedBy { t -> p[m.i[3 * t].toInt() and 0xFFFF].z + p[m.i[3 * t + 1].toInt() and 0xFFFF].z + p[m.i[3 * t + 2].toInt() and 0xFFFF].z }
        val v = FloatArray(order.size * 6); val cs = IntArray(order.size * 3)
        order.forEachIndexed { i, t -> for (e in 0..2) { val x = m.i[3 * t + e].toInt() and 0xFFFF; v[6 * i + 2 * e] = S / 2f + p[x].x * k; v[6 * i + 2 * e + 1] = S / 2f - p[x].y * k; cs[3 * i + e] = col[x] } }
        Canvas(b).drawVertices(Canvas.VertexMode.TRIANGLES, v.size, v, 0, null, 0, cs, 0, null, 0, 0, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG))
        return b
    }
}

/** Tools and colours of the 3D Studio. */
class StudioWin(world: World, private val st: Studio) : CanvasWin(world, "studio", "3D Studio", "🧊", 0.66f, 1240, 706) {
    override val poke = true
    override val twoHand = false
    override val dwell = 0.8f
    private var sure = 0L
    private val pics = HashMap<Btn, Shape>()

    init {
        bars = listOf(BarBtn(0, "?") { world.toast("Pinch in the air and pull = new shape. Pinch a shape = move it. Both hands = size and turn.", 7000) }, closeBtn())
        val l = ArrayList<Btn>()
        val tools = listOf(Triple(Tool.HAND, "✋", "Move"), Triple(Tool.PEN, "✏", "Draw"), Triple(Tool.ERASE, "🧽", "Erase"), Triple(Tool.CUBE, " ", "Cube"), Triple(Tool.SPHERE, " ", "Ball"), Triple(Tool.CYLINDER, " ", "Cylinder"), Triple(Tool.CONE, " ", "Cone"), Triple(Tool.RING, " ", "Ring"))
        val models = listOf(Tool.STAR to "Star", Tool.HEART to "Heart", Tool.GEM to "Diamond", Tool.VASE to "Vase", Tool.TREE to "Tree", Tool.ROCKET to "Rocket", Tool.HOUSE to "House", Tool.ROBOT to "Robot",
            Tool.MUSHROOM to "Mushroom", Tool.CAKE to "Cake", Tool.CAR to "Car", Tool.AUTO to "Auto", Tool.BOAT to "House boat", Tool.PALM to "Coconut tree", Tool.LAMP to "Nilavilakku")
        fun add(r: RectF, t: Tool, icon: String, name: String, c: Int) {
            val b = Btn(r, icon, name, c, on = { st.tool == t }) { st.tool = t; Shape.values().firstOrNull { it.name == t.name }?.let { s -> Models.usual(s)?.let { st.color = it } } }
            l.add(b); if (icon.isBlank()) pics[b] = Shape.valueOf(t.name)
        }
        tools.forEachIndexed { i, (t, ic, n) -> add(RectF(i * 152f + 17, 12f, i * 152f + 159, 142f), t, ic, n, Ui.CARD) }
        models.forEachIndexed { i, (t, n) -> val w = if (i < 8) 152f else 173.7f; val x = (if (i < 8) i else i - 8) * w + 17; val y = if (i < 8) 153f else 294f; add(RectF(x, y, x + w - 10, y + 130f), t, " ", n, 0xFF241C44.toInt()) }
        COLORS.forEachIndexed { i, c -> l.add(Btn(RectF(i * 122f + 24, 440f, i * 122f + 120, 536f), "", "", c, true, { st.color == c }) { st.paint(c) }) }
        val acts = listOf(
            Btn(RectF(), "↶", "Undo") { st.undo() }, Btn(RectF(), "⧉", "Copy") { st.duplicate() }, Btn(RectF(), "⟳", "Turn") { st.turn() },
            Btn(RectF(), "📏", "Snap 1 cm", on = { st.snap }) { st.snap = !st.snap },
            Btn(RectF(), "〰", "Line size") { st.penR = when { st.penR < 0.005f -> 0.006f; st.penR < 0.01f -> 0.014f; else -> 0.003f }; world.toast("Line: %.0f mm".format(st.penR * 2000)) },
            Btn(RectF(), "📦", "Save GLB", 0xFF1B4D3A.toInt()) { world.exportStudio(false) },
            Btn(RectF(), "🖨", "Save STL", 0xFF1B4D3A.toInt()) { world.exportStudio(true) },
            Btn(RectF(), "🗑", "Clear all", 0xFF5A2233.toInt()) { val n = System.currentTimeMillis(); if (n - sure < 4000) { st.clear(); sure = 0 } else { sure = n; world.toast("Press Clear all again to delete everything") } })
        acts.forEachIndexed { i, b -> l.add(Btn(RectF(i * 152f + 17, 552f, i * 152f + 159, 692f), b.icon, b.label, b.color, false, b.on, null, b.act)) }
        btns = l
        Thumbs.make { world.gl { dirty = true } }
    }

    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) { super.release(pid, px, py, cancel); dirty = true }

    override fun paint(c: Canvas) {
        c.drawColor(Ui.BG)
        for (b in btns) {
            paintBtn(c, b)
            pics[b]?.let { Thumbs.of(it) }?.let { p -> val s = 88f; c.drawBitmap(p, null, RectF(b.r.centerX() - s / 2, b.r.top + 6, b.r.centerX() + s / 2, b.r.top + 6 + s), Ui.pic) }
            if (b.round && b.on()) { Ui.line.color = 0xFFFFFFFF.toInt(); Ui.line.strokeWidth = 9f; c.drawCircle(b.r.centerX(), b.r.centerY(), 46f, Ui.line) }
        }
    }

    companion object {
        val COLORS = intArrayOf(0xFF38E1FF.toInt(), 0xFF3D7CFF.toInt(), 0xFF8B5CFF.toInt(), 0xFFFF5FD2.toInt(), 0xFFFF4D4D.toInt(), 0xFFFF9B2F.toInt(), 0xFFFFD23F.toInt(), 0xFF3DFFA8.toInt(), 0xFFF2F5FA.toInt(), 0xFF3A4152.toInt())
    }
}

/** Gesture guide, opened on the first start and from the app ring. */
class HelpWin(world: World) : CanvasWin(world, "help", "How to use your hands", "👋", 0.72f, 1000, 760) {
    private val rows = listOf(
        Triple("🤏", "Pinch", "Click and type. Move while pinching: scroll."),
        Triple("☝", "Point at a key, bend the finger", "Types it. Point and hold still: click."),
        Triple("↔", "Pinch a corner or side", "Pull to change the size."),
        Triple("✊", "Pinch the top bar", "Move it. Reach out for more distance."),
        Triple("🙌", "Pinch with both hands", "Pull apart: bigger. Together: smaller."),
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

/** Score and buttons of the balloon game. */
class GameWin(world: World, private val g: Balloons) : CanvasWin(world, "game", "Balloons", "🎈", 0.62f, 900, 520) {
    override val saved = false
    override val dwell = 0.8f
    override val twoHand = false
    private var shown = ""
    private var note = ""

    init { bars = listOf(closeBtn()); buttons() }

    private fun buttons() {
        btns = if (g.running) listOf(Btn(RectF(660f, 190f, 880f, 330f), "■", "Stop", 0xFF5A2233.toInt()) { g.stop(); note = ""; world.gameBoard(this, false); buttons() })
        else listOf(Btn(RectF(250f, 368f, 650f, 500f), "", if (note.isEmpty()) "Start" else "Play again", 0xFF1E7FA6.toInt()) { begin() })
        hov.fill(null); downOn.fill(null); dirty = true
    }

    fun begin() { note = ""; g.start(world.eye.pos, world.eye.yaw); world.gameBoard(this, true); buttons() }

    /** The time is over. */
    fun over() {
        val best = world.best
        note = if (g.score > best) "New record!" else if (g.score >= best * 0.8f && best > 0) "So close!" else "Well played!"
        if (g.score > best) world.best = g.score
        world.gameBoard(this, false); buttons()
    }

    override fun refresh(dt: Float) {
        val s = "${g.running} ${g.score} ${g.left.toInt()} ${g.row}"
        if (s != shown) { shown = s; dirty = true }
        super.refresh(dt)
    }

    override fun paint(c: Canvas) {
        c.drawColor(Ui.BG)
        if (g.running) {
            Ui.center(c, "${g.score}", 330f, 230f, 240f, 0xFFFFD23F.toInt(), 560f)
            Ui.center(c, if (g.row >= 3) "${g.row} in a row" else "points", 330f, 392f, 52f, if (g.row >= 3) 0xFF3DFFA8.toInt() else Ui.MUTED)
            Ui.center(c, "${g.left.toInt() + 1} s", 770f, 100f, 92f, if (g.left < 10f) 0xFFFF6B6B.toInt() else Ui.INK)
            Ui.rr(c, RectF(30f, 470f, 870f, 492f), 11f, 0xFF1A2238.toInt()); Ui.rr(c, RectF(30f, 470f, 30f + 840f * (g.left / Balloons.TIME), 492f), 11f, 0xFF38E1FF.toInt())
        } else {
            Ui.center(c, if (note.isEmpty()) "🎈 Pop the balloons" else note, 450f, 80f, 72f)
            if (note.isEmpty()) { Ui.center(c, "Touch a balloon with your finger tip.", 450f, 175f, 44f, Ui.INK, 860f); Ui.center(c, "⭐ gold = 5     💣 bomb = −3     60 seconds", 450f, 245f, 44f, Ui.INK, 860f) }
            else Ui.center(c, "${g.score}", 450f, 210f, 160f, 0xFFFFD23F.toInt())
            Ui.center(c, "Best: ${world.best}", 450f, 322f, 44f, Ui.MUTED)
        }
        for (b in btns) paintBtn(c, b, 54f)
    }

}
