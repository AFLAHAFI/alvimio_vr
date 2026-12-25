package com.alvimio.vision

import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Something that can be started from the dock or the library. */
class AppItem(val name: String, val icon: String, val color: Int, val ids: (GlWin) -> Boolean = { false }, val act: () -> Unit)

/** The bar with your apps: opens with your open hand, closes with a fist. */
class DockWin(world: World, private val apps: List<AppItem>, private val lib: () -> Int) : CanvasWin(world, "dock", "Dock", "", 0.8f, W, H, gpu = false) {
    override val hasBar = false
    override val movable = false
    override val ownAlpha = true
    override val poke = true
    override val saved = false
    override val upright = false
    override val dwell = 0.5f
    override val slop = 60f
    private class Tile(val b: Btn, val item: AppItem?, val win: GlWin?, val name: String)
    private var tiles: List<Tile> = emptyList()
    private var x0 = 0f; private var x1 = W.toFloat(); private var seps = emptyList<Float>()
    private var shown = ""
    private var time = ""; private var battery = 1f; private var charging = false; private var net = 0
    private var look = 0f

    /** The nearest tile to the left or right counts, so that no gap swallows a pinch. */
    override fun near(px: Float, py: Float, s: Float): Btn? = if (py < TOP - s || py > H + s * 0.4f) null else btns.minByOrNull { kotlin.math.abs(it.r.centerX() - px) }?.takeIf { kotlin.math.abs(it.r.centerX() - px) < PITCH * 0.75f }

    override fun hit(o: V3, d: V3): Hit? {
        val x = super.hit(o, d)
        if (x != null) return if (x.py > TOP - 40 && x.px > x0 - 30 && x.px < x1 + 30) x else null
        // a little above and below counts too
        val den = d dot b.n; if (kotlin.math.abs(den) < 1e-4f) return null
        val t = ((pos - o) dot b.n) / den; if (t < 0.05f) return null
        val p = o + d * t; val rel = p - pos; val lx = rel dot b.r; val ly = rel dot b.u
        val px = (lx / w + 0.5f) * pxW
        return if (px > x0 && px < x1 && ly < 0 && ly > -h / 2 - 0.03f * t) Hit(this, Zone.CONTENT, lx, -h / 2 + 0.001f, t, p) else null
    }

    private fun status() {
        time = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(world.act)) "HH:mm" else "h:mm", Locale.getDefault()).format(Date())
        try {
            val i = world.act.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (i != null) { battery = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1).toFloat(); charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 }
            val c = world.act.getSystemService(ConnectivityManager::class.java); val n = c?.getNetworkCapabilities(c.activeNetwork)
            net = if (n == null) 0 else if (n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) 2 else 1
        } catch (_: Exception) {}
    }

    private fun build() {
        val open = world.openWindows()
        val pinned = apps.take(6)
        // windows that do not belong to one of the pinned apps, and second browsers
        val used = HashSet<GlWin>()
        val first = pinned.map { a -> a to open.firstOrNull { a.ids(it) }?.also { used.add(it) } }
        val rest = open.filter { it !in used }.takeLast(3)
        val n = first.size + rest.size + 2
        val wide = STATUS + n * PITCH + (if (rest.isEmpty()) 1 else 2) * SEP + 30
        x0 = (W - wide) / 2; x1 = x0 + wide
        var x = x0 + STATUS; val l = ArrayList<Tile>(); val s = ArrayList<Float>()
        fun add(name: String, item: AppItem?, w: GlWin?, on: () -> Boolean = { false }, f: () -> Unit) {
            l.add(Tile(Btn(RectF(x + (PITCH - SIZE) / 2, TOP + 26f, x + (PITCH + SIZE) / 2, TOP + 26f + SIZE), item?.icon ?: w?.icon ?: "", name, item?.color ?: 0xFF55657A.toInt(), on = on, act = f), item, w, name)); x += PITCH
        }
        for ((a, w) in first) add(a.name, a, w) { if (w == null) { world.closeDock(); a.act() } else world.toggle(w) }
        if (rest.isNotEmpty()) { s.add(x + SEP / 2); x += SEP; for (w in rest) { val a = apps.firstOrNull { it.ids(w) }; add(w.title, a ?: AppItem(w.title, w.icon, 0xFF55657A.toInt()) {}, w) { world.toggle(w) } } }
        s.add(x + SEP / 2); x += SEP
        add("Settings", AppItem("Settings", "@gear", 0) {}, null, { lib() == 1 }) { world.library(1) }
        add("All apps", AppItem("All apps", "@grid", 0) {}, null, { lib() == 0 }) { world.library(0) }
        tiles = l; seps = s; btns = l.map { it.b }
        hov.fill(null); downOn.fill(null); dirty = true
    }

    override fun refresh(dt: Float) {
        look -= dt
        if (look <= 0f) { look = 2f; val o = "$time $battery $charging $net"; status(); if (o != "$time $battery $charging $net") dirty = true }
        val s = world.openWindows().joinToString { it.id + it.hidden + it.title } + lib()
        if (s != shown && downOn.all { it == null }) { shown = s; build() }
        super.refresh(dt)
    }

    override fun paint(c: Canvas) {
        val t = TOP.toFloat(); val b = t + BODY
        Ui.fill.color = 0xFF000000.toInt()
        Ui.fill.shader = android.graphics.LinearGradient(0f, t, 0f, b, 0xF036434F.toInt(), 0xF01D252E.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(x0, t, x1, b, 46f, 46f, Ui.fill); Ui.fill.shader = null
        Ui.line.color = 0x40FFFFFF; Ui.line.strokeWidth = 2.5f; c.drawRoundRect(x0 + 1, t + 1, x1 - 1, b - 1, 45f, 45f, Ui.line)
        val cx = x0 + STATUS / 2 + 8
        Ui.center(c, time, cx, t + 56, 52f, Ui.INK, STATUS - 40)
        Ui.center(c, "${(battery * 100).toInt()}%", cx + 6, t + 113, 30f, Ui.MUTED)
        Icons.battery(c, cx - 58, t + 113, 36f, battery, charging)
        if (net == 2) Icons.draw(c, "wifi", cx + 64, t + 111, 38f, Ui.INK, 2.2f) else if (net == 1) for (i in 0..3) { Ui.fill.color = Ui.INK; c.drawRoundRect(cx + 48 + i * 9, t + 122 - i * 6, cx + 54 + i * 9, t + 128, 2f, 2f, Ui.fill) }
        for (s in seps) { Ui.fill.color = 0x33FFFFFF; c.drawRoundRect(s - 1.5f, t + 34, s + 1.5f, b - 34, 2f, 2f, Ui.fill) }
        for (k in tiles) {
            val hot = k.b in hov || k.b in downOn; val r = k.b.r
            val q = if (k.b in downOn) RectF(r.left + 5, r.top + 5, r.right - 5, r.bottom - 5) else r
            if (k.item != null && k.item.color != 0) Ui.tile(c, q, k.item.icon, k.item.color, hot)
            else { Ui.rr(c, q, SIZE * 0.24f, if (k.b.on()) Ui.BLUE else if (hot) 0x55FFFFFF else 0x22FFFFFF); Icons.draw(c, k.b.icon, q.centerX(), q.centerY(), SIZE * 0.6f) }
            // running apps have a line below, put away ones a dot
            if (k.win != null) { Ui.fill.color = if (k.win.hidden) Ui.MUTED else Ui.INK; val hw = if (k.win.hidden) 4f else 17f; c.drawRoundRect(r.centerX() - hw, b - 14, r.centerX() + hw, b - 6, 4f, 4f, Ui.fill) }
        }
        tiles.firstOrNull { it.b in hov }?.let { k ->
            Ui.text.textSize = 34f; val s = if (k.name.length > 26) k.name.take(25) + "…" else k.name; val hw = Ui.text.measureText(s) / 2 + 26
            val x = k.b.r.centerX().coerceIn(hw + 4, W - hw - 4)
            Ui.rr(c, RectF(x - hw, 6f, x + hw, 62f), 28f, 0xF00A0D11.toInt()); Ui.center(c, s, x, 34f, 34f)
        }
        Ui.rr(c, RectF(W / 2f - 80, b + 14, W / 2f + 80, b + 24), 5f, 0xCCFFFFFF.toInt())
    }

    companion object {
        const val W = 1880; private const val TOP = 74; private const val BODY = 164f; const val H = 274
        private const val PITCH = 134f; private const val SIZE = 112f; private const val STATUS = 206f; private const val SEP = 26f
    }
}

/** All apps as floating tiles, and the settings, in front of the dimmed room. */
class LibWin(world: World, private val apps: List<AppItem>, private val sets: List<Set>, var page: Int) : CanvasWin(world, "library", "Apps", "", 1.0f, 1600, 900, gpu = false) {
    /** A tile of the settings. [wide]: one of three that belong together. */
    class Set(val icon: String, val name: () -> String, val on: () -> Boolean = { false }, val wide: Boolean = false, val stay: Boolean = false, val act: () -> Unit)
    override val hasBar = false
    override val movable = false
    override val ownAlpha = true
    override val poke = true
    override val saved = false
    override val upright = false
    override val dwell = 0.6f
    override val slop = 46f
    private var born = 0f

    init { build() }

    private val rail = listOf("@grid" to "Apps", "@gear" to "Settings")
    private fun build() {
        val l = ArrayList<Btn>()
        for (i in 0..1) l.add(Btn(RectF(30f, 300f + i * 150, 150f, 420f + i * 150), if (i == 0) "@grid" else "@gear", "", 0, on = { page == i }) { page = i; hov.fill(null); build() })
        l.add(Btn(RectF(30f, 600f, 150f, 720f), "@close", "", 0) { world.library(-1) })
        if (page == 0) {
            // 5, 4 and 5 in a row, like stones in a wall
            var i = 0; var row = 0
            while (i < apps.size) {
                val n = minOf(if (row % 2 == 0) 5 else 4, apps.size - i); val y = 34f + row * 288
                for (k in 0 until n) { val a = apps[i++]; val x = 890f + (k - (n - 1) / 2f) * 264; l.add(Btn(RectF(x - 86, y, x + 86, y + 172), a.icon, a.name, a.color) { world.closeDock(); a.act() }) }
                row++
            }
        } else {
            val seg = sets.filter { it.wide }; val rest = sets.filter { !it.wide }
            seg.forEachIndexed { i, s -> l.add(Btn(RectF(244f + i * 432, 130f, 660f + i * 432, 250f), s.icon, s.name(), Ui.CARD, on = s.on) { s.act(); build() }) }
            rest.forEachIndexed { i, s -> val x = 244f + (i % 5) * 259.5f; val y = 282f + (i / 5) * 190; l.add(Btn(RectF(x, y, x + 238, y + 170), s.icon, s.name(), Ui.CARD, on = s.on) { if (!s.stay) world.closeDock(); s.act(); if (s.stay) world.gl { build() } }) }
        }
        btns = l; dirty = true
    }

    override fun paint(c: Canvas) {
        if (page == 1) {
            Ui.rr(c, RectF(200f, 20f, 1590f, 880f), 48f, 0xF0222B35.toInt())
            Ui.line.color = 0x33FFFFFF; Ui.line.strokeWidth = 2.5f; c.drawRoundRect(201f, 21f, 1589f, 879f, 47f, 47f, Ui.line)
            Ui.left(c, "Settings", 250f, 78f, 50f); Ui.text.textAlign = android.graphics.Paint.Align.RIGHT; Ui.text.textSize = 30f; Ui.text.color = Ui.MUTED; c.drawText("ALVIMIO Vision ${BuildConfig.VERSION_NAME}", 1536f, 90f, Ui.text)
        }
        btns.forEachIndexed { i, b ->
            val hot = b in hov || b in downOn; val r = b.r; val p = if (b in downOn) 6f else 0f
            if (i < 3) { // rail
                Ui.rr(c, RectF(r.left + 12, r.top + 12, r.right - 12, r.bottom - 12), 34f, if (b.on()) Ui.BLUE else if (hot) 0xE05A6B7D.toInt() else 0xC0222B35.toInt()); Icons.draw(c, b.icon, r.centerX(), r.centerY(), 60f)
            } else if (page == 0) {
                Ui.tile(c, RectF(r.left + p, r.top + p, r.right - p, r.bottom - p), b.icon, b.color, hot)
                Ui.text.setShadowLayer(8f, 0f, 2f, 0xFF000000.toInt()); Ui.center(c, b.label, r.centerX(), r.bottom + 36, 38f, Ui.INK, 250f); Ui.text.clearShadowLayer()
            } else {
                val on = b.on(); val seg = i < 6
                Ui.rr(c, RectF(r.left + p, r.top + p, r.right - p, r.bottom - p), 30f, if (on) Ui.BLUE else if (hot) 0xFF465564.toInt() else 0xFF303B47.toInt())
                if (seg) { Icons.draw(c, b.icon, r.left + 66, r.centerY(), 58f); Ui.center(c, b.label, r.centerX() + 34, r.centerY(), 38f, Ui.INK, r.width() - 150) }
                else { Icons.draw(c, b.icon, r.centerX(), r.top + 64, 66f); Ui.center(c, b.label, r.centerX(), r.bottom - 34, 32f, if (on) Ui.INK else 0xFFDCE4EC.toInt(), r.width() - 24) }
            }
        }
    }
}
