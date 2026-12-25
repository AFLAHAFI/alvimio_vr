package com.alvimio.vision

import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Floating keyboard with large keys. Four ways to type:
 * pinch on a key, point at it and bend the finger, point and hold, or pinch and slide over the letters of a word.
 * The lit key is always the one that will be typed.
 */
class KeyboardWin(world: World, private val words: () -> Words?) : CanvasWin(world, "keyboard", "Keyboard", "@keys", 0.68f, 1500, TOP + 4 * ROW + 16) {
    override val upright = false
    override val canHide = false
    override val glass = true
    override val poke = true
    override val twoHand = false
    override val saved = false
    override val deadZone = 0.035f
    override val dwell = 1.1f
    override val slop = 30f
    override val minW = 0.3f
    override val maxW = 1.4f

    private enum class K { CHAR, SHIFT, BACK, SPACE, ENTER, LAYER, LANG, MIC, WORD }
    private inner class Key(val r: RectF, val s: String, val k: K, val color: Int = 0xFF3A4652.toInt()) { var flash = 0f }

    private var keys: List<Key> = emptyList()
    private var layer = 0 // 0 letters, 1 numbers, 2 Malayalam, 3 Malayalam shift
    private var shift = 0 // 0 off, 1 next letter, 2 locked
    private var composing = ""
    private var swiped = ""
    private var sugg: List<String> = emptyList()
    private val hovK = arrayOfNulls<Key>(3)
    private val downK = arrayOfNulls<Key>(3)

    // swipe
    private val sx = FloatArray(400); private val sy = FloatArray(400); private val st = LongArray(400); private var sn = 0
    private var swipePid = -1
    private var swiping = false
    private val kx = FloatArray(26); private val ky = FloatArray(26)

    /** The last typed letters, shown above the keys, because the text box can be out of view. */
    private var line = ""
    private var holdT = 0f
    private var repeated = false

    var target: GlWin? = null
        set(v) { if (field !== v) { field = v; line = ""; composing = ""; swiped = ""; suggest() }; title = if (v == null) "Keyboard" else "Typing in: ${v.title}"; barDirty = true }

    init { bars = listOf(BarBtn("@big") { tW = if (tW < 0.8f) 0.92f else 0.68f }); layout() }

    private val typist = object : Typing {
        override fun typeText(s: String) { (target as? Typing)?.typeText(s); line = (line + s).takeLast(80) }
        override fun backspace(n: Int) { (target as? Typing)?.backspace(n); line = line.dropLast(n) }
        override fun enter() { (target as? Typing)?.enter(); line = "" }
    }
    private fun out(): Typing? = if (target is Typing) typist else null

    private fun layout() {
        val l = ArrayList<Key>()
        val top = TOP.toFloat(); val rh = ROW.toFloat(); val g = 6f
        fun row(i: Int, items: List<Triple<String, K, Float>>) {
            val total = items.sumOf { it.third.toDouble() }.toFloat()
            val unit = if (total > 10.01f) 1486f / total else 148.6f
            var x = (1500 - unit * total) / 2
            for ((s, k, w) in items) {
                val c = when (k) { K.CHAR, K.SPACE -> 0xFF3A4652.toInt(); K.ENTER -> Ui.BLUE; K.MIC -> 0xFF6A4A8F.toInt(); else -> 0xFF28323C.toInt() }
                l.add(Key(RectF(x + g, top + i * rh + g, x + unit * w - g, top + (i + 1) * rh - g), s, k, c)); x += unit * w
            }
        }
        fun ch(s: String) = s.split(' ').map { Triple(it, K.CHAR, 1f) }
        when (layer) {
            0 -> {
                row(0, ch("q w e r t y u i o p")); row(1, ch("a s d f g h j k l"))
                row(2, listOf(Triple(if (shift == 2) "@caps" else "@shift", K.SHIFT, 1.5f)) + ch("z x c v b n m") + Triple("@erase", K.BACK, 1.5f))
            }
            1 -> {
                row(0, ch("1 2 3 4 5 6 7 8 9 0")); row(1, ch("@ # ₹ _ & - + ( ) /"))
                row(2, ch("* \" ' : ; ! ? = %") + Triple("@erase", K.BACK, 1.4f))
            }
            2 -> { // Malayalam, Inscript order
                row(0, ch("ൌ ൈ ാ ീ ൂ ബ ഹ ഗ ദ ജ ഡ")); row(1, ch("ോ േ ് ി ു പ ര ക ത ച ട"))
                row(2, listOf(Triple("@shift", K.SHIFT, 1.2f)) + ch("െ ം മ ന വ ല സ യ") + Triple("@erase", K.BACK, 1.2f))
            }
            else -> {
                row(0, ch("ഔ ഐ ആ ഈ ഊ ഭ ങ ഘ ധ ഝ ഢ")); row(1, ch("ഓ ഏ അ ഇ ഉ ഫ റ ഖ ഥ ഛ ഠ"))
                row(2, listOf(Triple("@shift", K.SHIFT, 1.2f)) + ch("എ ൊ ൃ ണ ഴ ള ശ ഷ ഞ") + Triple("@erase", K.BACK, 1.2f))
            }
        }
        row(3, listOf(Triple(if (layer == 1) "ABC" else "123", K.LAYER, 1.3f), Triple(if (layer >= 2) "EN" else "മല", K.LANG, 1.1f), Triple("@mic", K.MIC, 1.1f),
            Triple(",", K.CHAR, .8f), Triple(if (layer >= 2) "മലയാളം" else "space", K.SPACE, 3.4f), Triple(".", K.CHAR, .8f), Triple("@enter", K.ENTER, 1.5f)))
        for (k in l) if (layer == 0 && k.k == K.CHAR && k.s.length == 1 && k.s[0] in 'a'..'z') { kx[k.s[0] - 'a'] = k.r.centerX(); ky[k.s[0] - 'a'] = k.r.centerY() }
        keys = l
        suggest()
    }

    private fun suggest() {
        if (swiped.isEmpty()) sugg = if (composing.isEmpty()) emptyList() else words()?.complete(composing, 4) ?: emptyList()
        val n = 4; val w = 1500f / n
        keys = keys.filter { it.k != K.WORD } + sugg.take(n).mapIndexed { i, s -> Key(RectF(i * w + 8, SUG.toFloat(), (i + 1) * w - 8, SUG + 90f), s, K.WORD, 0xFF2A3E55.toInt()) }
        dirty = true
    }

    private fun find(x: Float, y: Float, s: Float): Key? {
        var b: Key? = null; var bd = 1e9f
        for (k in keys) {
            val r = k.r
            val dx = maxOf(r.left - x, 0f, x - r.right); val dy = maxOf(r.top - y, 0f, y - r.bottom)
            val d = hypot(dx, dy)
            if (d <= s && d < bd) { bd = d; b = k }
        }
        return b
    }

    override fun snap(px: Float, py: Float): FloatArray? = null // keep the exact point: a swipe starts there
    override fun clickable(px: Float, py: Float) = find(px, py, 12f) != null

    /**
     * The key that is meant. In the middle of a key it is always that key. Near an edge the lit key stays lit a little
     * longer, so it does not flicker, and a letter that fits the word so far wins against one that does not.
     */
    private fun meant(pid: Int, x: Float, y: Float, s: Float): Key? {
        val k = find(x, y, s) ?: return null
        val old = hovK[pid]
        if (k.k == K.WORD || (abs(x - k.r.centerX()) < k.r.width() * 0.3f && abs(y - k.r.centerY()) < k.r.height() * 0.3f)) return k
        val next = if (layer == 0 && composing.isNotEmpty()) words()?.next(composing) else null
        var best = k; var bc = 1e9f
        for (c in keys) {
            if (c.k == K.WORD) continue
            val r = c.r
            val dx = maxOf(r.left - x, 0f, x - r.right); val dy = maxOf(r.top - y, 0f, y - r.bottom)
            if (dx > 34f || dy > 34f) continue
            var cost = hypot(dx, dy)
            if (c === old) cost -= 16f
            if (next != null && c.k == K.CHAR && c.s.length == 1 && c.s[0] in 'a'..'z') cost += 20f * (1f - next[c.s[0] - 'a'])
            if (cost < bc) { bc = cost; best = c }
        }
        return best
    }

    override fun hover(pid: Int, px: Float, py: Float) { val k = meant(pid, px, py, 12f); if (k !== hovK[pid]) { hovK[pid] = k; dirty = true; if (k != null) world.haptic(3) } }
    override fun unhover(pid: Int) { if (hovK[pid] != null) { hovK[pid] = null; dirty = true } }

    override fun press(pid: Int, px: Float, py: Float) {
        val k = meant(pid, px, py, slop)
        downK[pid] = k; dirty = true; holdT = 0f; repeated = false
        if (k != null && layer == 0 && k.k == K.CHAR && k.s[0] in 'a'..'z' && swipePid < 0) { swipePid = pid; swiping = false; sn = 0; add(px, py) }
    }

    private fun add(x: Float, y: Float) { if (sn < sx.size) { sx[sn] = x; sy[sn] = y; st[sn] = System.nanoTime(); sn++ } }

    override fun undo(pid: Int, s: Float) { if (pid == swipePid) { val t = System.nanoTime() - (s * 1e9f).toLong(); while (sn > 2 && st[sn - 1] > t) sn-- } }

    override fun drag(pid: Int, px: Float, py: Float) {
        if (pid != swipePid) return
        if (hypot(px - sx[sn - 1], py - sy[sn - 1]) < 9f) return
        add(px, py)
        if (!swiping) { var l = 0f; for (i in 1 until sn) l += hypot(sx[i] - sx[i - 1], sy[i] - sy[i - 1]); if (l > 210f && System.nanoTime() - st[0] > 250_000_000L) swiping = true }
        if (swiping) { val k = find(px, py, 40f); if (k !== hovK[pid]) { hovK[pid] = k; world.haptic(3) } }
        dirty = true
    }

    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) {
        val k = downK[pid]; downK[pid] = null; dirty = true
        val was = swiping && pid == swipePid
        if (pid == swipePid) { swipePid = -1; swiping = false }
        if (cancel || k == null) return
        if (was) {
            val r = words()?.swipe(sx, sy, sn, kx, ky, 148.6f, 4) ?: emptyList()
            sn = 0
            if (r.isEmpty()) { world.toast("No word found. Slide a little slower."); return }
            commitSwipe(r)
            return
        }
        k.flash = 1f
        if (k.k == K.BACK && repeated) return
        type(k)
    }

    private fun cased(w: String): String { val s = if (shift == 2) w.uppercase() else if (shift == 1) w.replaceFirstChar { it.uppercase() } else w; if (shift == 1) { shift = 0; layout() }; return s }

    private fun commitSwipe(r: List<String>) {
        val o = out() ?: return noTarget()
        val w = cased(r[0])
        o.typeText((if (swiped.isNotEmpty() || composing.isNotEmpty()) " " else "") + w)
        composing = ""; swiped = w; sugg = r.drop(1)
        suggest()
    }

    private fun noTarget() = world.toast("Open a window with a text box first")

    private fun type(k: Key) {
        val o = out()
        when (k.k) {
            K.SHIFT -> { if (layer >= 2) layer = if (layer == 2) 3 else 2 else shift = (shift + 1) % 3; layout(); return }
            K.LAYER -> { layer = if (layer == 1) 0 else 1; layout(); return }
            K.LANG -> { layer = if (layer >= 2) 0 else 2; layout(); return }
            K.MIC -> { if (o == null) noTarget() else world.voice(if (layer >= 2) "ml-IN" else "en-IN"); return }
            else -> {}
        }
        if (o == null) return noTarget()
        when (k.k) {
            K.CHAR -> {
                val letter = k.s.length == 1 && k.s[0] in 'a'..'z'
                if (letter) {
                    if (swiped.isNotEmpty()) { o.typeText(" "); swiped = "" }
                    composing += k.s
                    o.typeText(cased(k.s))
                } else { composing = ""; swiped = ""; o.typeText(k.s); if (layer == 3) { layer = 2; layout() } }
            }
            K.SPACE -> { composing = ""; swiped = ""; o.typeText(" ") }
            K.BACK -> if (swiped.isNotEmpty()) { o.backspace(swiped.length); swiped = "" } else { o.backspace(1); composing = composing.dropLast(1) }
            K.ENTER -> { composing = ""; swiped = ""; o.enter() }
            K.WORD -> {
                if (swiped.isNotEmpty()) { o.backspace(swiped.length); val old = swiped; swiped = k.s; sugg = listOf(old) + sugg.filter { it != k.s }; o.typeText(k.s); suggest(); return }
                o.backspace(composing.length); o.typeText(k.s + " "); composing = ""
            }
            else -> {}
        }
        sugg = emptyList()
        suggest()
    }

    /** Debug: presses keys by name ("k e r #0" = letters and the first suggestion), or slides over a word ("~video"). */
    fun play(t: String) {
        if (t.startsWith("~")) {
            val w = t.drop(1)
            press(0, kx[w[0] - 'a'], ky[w[0] - 'a']); st[0] -= 1_000_000_000L
            for (i in 1 until w.length) for (k in 1..8) { val a = w[i - 1] - 'a'; val b = w[i] - 'a'; drag(0, kx[a] + (kx[b] - kx[a]) * k / 8f, ky[a] + (ky[b] - ky[a]) * k / 8f) }
            release(0, kx[w.last() - 'a'], ky[w.last() - 'a'], false)
        } else for (n in t.split(' ')) { if (n.isEmpty()) continue
            val k = (if (n.startsWith("#")) keys.filter { it.k == K.WORD }.getOrNull(n.drop(1).toInt()) else keys.firstOrNull { if (n == "enter") it.k == K.ENTER else if (n == "⌫") it.k == K.BACK else it.s == n && it.k != K.WORD }) ?: continue
            press(0, k.r.centerX(), k.r.centerY()); release(0, k.r.centerX(), k.r.centerY(), false)
        }
    }

    override fun refresh(dt: Float) {
        // hold the delete key to delete more
        val del = downK.any { it?.k == K.BACK }
        if (del) { holdT += dt; if (holdT > 0.5f) { holdT -= 0.09f; repeated = true; val o = out(); if (o != null) { swiped = ""; composing = composing.dropLast(1); o.backspace(1); world.haptic(4); if (sugg.isNotEmpty()) suggest(); dirty = true } } }
        for (k in keys) if (k.flash > 0f) { k.flash -= dt * 6f; dirty = true }
        super.refresh(dt)
    }

    override fun paint(c: Canvas) {
        Ui.glass(c, pxW.toFloat(), pxH.toFloat(), 0xF6)
        if (sugg.isEmpty()) Ui.center(c, if (layer == 0) "Pinch on a key  ·  or point and bend your finger  ·  pinch and slide = whole word" else "Pinch on a key, or point and bend your finger", 750f, SUG + 46f, 32f, Ui.MUTED)
        Ui.rr(c, RectF(8f, 8f, 1492f, SUG - 6f), 18f, 0x99070A0E.toInt())
        Ui.center(c, if (line.isEmpty()) (if (target == null) "Open a window with a text box" else "Typing in ${target!!.title}") else line.takeLast(44) + "|", 750f, SUG / 2f + 1f, 40f, if (line.isEmpty()) Ui.MUTED else Ui.INK, 1440f)
        for (k in keys) {
            val down = k in downK && !swiping; val hot = k in hovK
            var col = if (k.k == K.SHIFT && shift > 0 && layer == 0) Ui.BLUE else k.color
            if (hot) col = Ui.mix(col, 0xFF38E1FF.toInt(), 0.45f)
            if (down || k.flash > 0f) col = Ui.mix(col, 0xFFFFFFFF.toInt(), if (down) 0.5f else 0.5f * k.flash)
            Ui.rr(c, k.r, 24f, col)
            val up = shift > 0 && k.k == K.CHAR && layer == 0
            if (Icons.has(k.s)) Icons.draw(c, k.s, k.r.centerX(), k.r.centerY(), 70f) else Ui.center(c, if (up) k.s.uppercase() else k.s, k.r.centerX(), k.r.centerY(), when (k.k) { K.CHAR -> 62f; K.WORD -> 46f; K.SPACE -> 36f; else -> 46f }, Ui.INK, k.r.width() - 20)
        }
        if (swiping && sn > 1) {
            Ui.line.color = 0xCC38E1FF.toInt(); Ui.line.strokeWidth = 14f
            for (i in 1 until sn) c.drawLine(sx[i - 1], sy[i - 1], sx[i], sy[i], Ui.line)
        }
    }

    companion object {
        private const val SUG = 70
        private const val TOP = 168
        private const val ROW = 140
    }
}
