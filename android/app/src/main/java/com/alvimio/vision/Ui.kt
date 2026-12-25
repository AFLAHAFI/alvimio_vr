package com.alvimio.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface

/** Shared drawing helpers for everything we paint ourselves. GL thread only. */
object Ui {
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // dark slate glass
    const val BG = 0xFF1E262F.toInt()
    const val CARD = 0xFF2E3945.toInt()
    const val INK = 0xFFF4F7FA.toInt()
    const val MUTED = 0xFFA3B0BD.toInt()
    const val BLUE = 0xFF2F6BFF.toInt()
    const val STRIP = 0xF50A0D11.toInt()

    /** The see-through ground of a window: lighter above. */
    fun glass(c: Canvas, w: Float, h: Float, a: Int = 0xF9) {
        fill.color = 0xFF000000.toInt()
        fill.shader = android.graphics.LinearGradient(0f, 0f, w * 0.3f, h, intArrayOf((a shl 24) or 0x34424F, (a shl 24) or 0x222B35, (a shl 24) or 0x1A2129), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, fill); fill.shader = null
    }

    /** A colourful app tile with an icon. */
    fun tile(c: Canvas, r: RectF, icon: String, color: Int, hot: Boolean, bmp: Bitmap? = null) {
        val rad = r.width() * 0.24f
        if (hot) { fill.color = 0x66FFFFFF; c.drawRoundRect(r.left - 7, r.top - 7, r.right + 7, r.bottom + 7, rad + 7, rad + 7, fill) }
        if (bmp != null) { c.drawBitmap(bmp, null, r, pic); return }
        fill.color = 0xFF000000.toInt()
        fill.shader = android.graphics.LinearGradient(r.left, r.top, r.right, r.bottom, mix(color, 0xFFFFFFFF.toInt(), if (hot) 0.38f else 0.24f), mix(color, 0xFF000000.toInt(), 0.18f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, fill); fill.shader = null
        if (Icons.has(icon)) Icons.draw(c, icon, r.centerX(), r.centerY(), r.width() * 0.62f, 0xFFFFFFFF.toInt(), 1.8f) else center(c, icon, r.centerX(), r.centerY(), r.width() * 0.5f, 0xFFFFFFFF.toInt(), r.width() * 0.8f)
    }

    fun icon(c: Canvas, n: String, x: Float, y: Float, size: Float, color: Int = INK, max: Float = 0f) { if (Icons.has(n)) Icons.draw(c, n, x, y, size * 1.25f, color) else center(c, n, x, y, size, color, max) }

    fun rr(c: Canvas, r: RectF, rad: Float, color: Int) { fill.color = color; c.drawRoundRect(r, rad, rad, fill) }

    fun center(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = INK, max: Float = 0f) {
        text.textSize = size; text.color = color; text.textAlign = Paint.Align.CENTER
        if (max > 0f) { val w = text.measureText(s); if (w > max) text.textSize = size * max / w }
        c.drawText(s, x, y - (text.descent() + text.ascent()) / 2, text)
    }

    fun left(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = INK) {
        text.textSize = size; text.color = color; text.textAlign = Paint.Align.LEFT
        c.drawText(s, x, y - (text.descent() + text.ascent()) / 2, text)
    }

    /** A round button that looks like a glass ball: light from above, dark edge below. */
    fun ball(c: Canvas, x: Float, y: Float, r: Float, color: Int, lit: Boolean) {
        fill.color = 0xFF000000.toInt()
        fill.shader = RadialGradient(x, y - r * 0.55f, r * 1.7f, intArrayOf(mix(color, 0xFFFFFFFF.toInt(), 0.45f), color, mix(color, 0xFF000000.toInt(), 0.55f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, fill); fill.shader = null
        line.color = if (lit) 0xFFFFFFFF.toInt() else 0x55FFFFFF; line.strokeWidth = if (lit) 8f else 3f
        c.drawCircle(x, y, r - 3, line)
    }

    fun mix(a: Int, b: Int, k: Float): Int {
        fun ch(s: Int) = ((a shr s and 255) + ((b shr s and 255) - (a shr s and 255)) * k).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Something you can press on a painted window. */
class Btn(val r: RectF, val icon: String, val label: String = "", val color: Int = Ui.CARD, val round: Boolean = false, val on: () -> Boolean = { false }, val bmp: Bitmap? = null, val act: () -> Unit)

/** A button on the strip below a window. */
class BarBtn(val icon: String, val act: () -> Unit)

/** A window with a picture on the GPU and a title bar. */
abstract class GlWin(protected val world: World, id: String, title: String, val icon: String, width: Float, pxW: Int, pxH: Int) : Win(id, title, width, pxW, pxH) {
    abstract val content: ExtTex?
    /** The picture has see-through parts and no edge of its own. */
    open val ownAlpha = false
    /** The picture is dark glass: the room shines through a little. */
    open val glass = false
    open val round: Float get() = minOf(w, h) * 0.055f
    open val saved = true
    open val canHide = true
    /** Buttons on the right of the strip. */
    protected var bars: List<BarBtn> = emptyList()
        set(v) { field = v; barDirty = true }
    /** Tools above the content, in pixels of the content. */
    protected var tops: List<Btn> = emptyList()
    private var more = false
    private var left: List<BarBtn> = emptyList()
    private var right: List<BarBtn> = emptyList()
    private var barTex: CanvasTex? = null
    private var topTex: CanvasTex? = null
    private var barHot = -1
    var barDirty = true
    var topDirty = true
    val barPic: ExtTex? get() = barTex?.tex
    val topPic: ExtTex? get() = topTex?.tex

    private fun strip() {
        if (left.isNotEmpty()) return
        left = listOfNotNull(BarBtn("@close") { world.close(this) }, if (canHide) BarBtn("@min") { world.hide(this) } else null)
    }
    private fun rights(): List<BarBtn> = if (!movable || !canHide) bars else if (more) listOf(BarBtn("@small") { grow(0.8f) }, BarBtn("@big") { grow(1.25f) }, BarBtn("@aim") { world.bring(this) }, BarBtn("@close") { more = false; barDirty = true })
        else bars + BarBtn("@more") { more = true; barDirty = true }
    private fun grow(k: Float) { tW = (tW * k).coerceIn(minW, maxW); glow = 1f }

    /** 0.. = left on the strip, 20.. = right on the strip, 100.. = tools above. */
    override fun barButton(x: Hit): Int {
        if (x.sy > 0) {
            val px = x.px; val py = (outTop - x.ly) / topH * topPx
            var best = -1; var bd = 26f
            tops.forEachIndexed { i, b -> val d = maxOf(b.r.left - px, px - b.r.right, 0f) + maxOf(b.r.top - py, py - b.r.bottom, 0f); if (d < bd) { bd = d; best = 100 + i } }
            return best
        }
        val u = (x.lx / w + 0.5f) * barLong
        val i = (u / STEP).toInt(); val j = ((barLong - u) / STEP).toInt()
        return if (i < left.size) i else if (j < right.size) 20 + right.size - 1 - j else -1
    }
    override fun barPress(i: Int) { if (i >= 100) tops.getOrNull(i - 100)?.act?.invoke() else if (i >= 20) right.getOrNull(i - 20)?.act?.invoke() else left.getOrNull(i)?.act?.invoke() }
    override fun barHover(i: Int) { if (i != barHot) { if (i >= 100 || barHot >= 100) topDirty = true; if (i < 100 || barHot < 100) barDirty = true; barHot = i; if (i >= 0) world.haptic(4) } }
    protected fun topHot(b: Btn) = barHot >= 100 && tops.getOrNull(barHot - 100) === b

    /** GL thread, every frame: take new frames and repaint what changed. */
    open fun refresh(dt: Float) {
        content?.update()
        if (hasBar) {
            strip()
            if (barTex == null) barTex = CanvasTex((BAR_PX * barLong).toInt(), BAR_PX.toInt(), world.main)
            if (barDirty) { barDirty = false; right = rights(); barTex!!.draw(::paintBar) }
            barTex!!.tex.update()
        }
        if (topPx > 0) {
            if (topTex == null) topTex = CanvasTex(pxW, topPx, world.main)
            if (topDirty) { topDirty = false; topTex!!.draw(::paintTop) }
            topTex!!.tex.update()
        }
    }

    private fun paintBar(c: Canvas) {
        val wide = c.width.toFloat(); val m = BAR_PX / 2; val st = STEP * BAR_PX
        c.drawColor(Ui.STRIP)
        fun one(b: BarBtn, x: Float, hot: Boolean) {
            if (hot) Ui.rr(c, RectF(x - m * 1.05f, m * 0.14f, x + m * 1.05f, BAR_PX - m * 0.14f), m * 0.8f, if (b.icon == "@close" && x < wide / 2) 0xFFD23B4E.toInt() else 0x40FFFFFF)
            Icons.draw(c, b.icon, x, m, BAR_PX * 0.62f, Ui.INK, 2.1f)
        }
        left.forEachIndexed { i, b -> one(b, (i + 0.5f) * st, barHot == i) }
        right.forEachIndexed { i, b -> one(b, wide - (right.size - i - 0.5f) * st, barHot == 20 + i) }
        val a = left.size * st; val z = wide - right.size * st
        if (z - a > 160f) { val side = maxOf(a, wide - z); val mid = if (wide - 2 * side > 220f) wide / 2 else (a + z) / 2; Ui.center(c, title, mid, m, BAR_PX * 0.4f, Ui.MUTED, if (mid == wide / 2) wide - 2 * side - 24 else z - a - 24) }
    }

    protected open fun paintTop(c: Canvas) {}

    open fun free() { barTex?.tex?.free(); barTex = null; topTex?.tex?.free(); topTex = null }

    companion object { private const val BAR_PX = 92f; private const val STEP = 1.2f }
}

/** A window we paint ourselves. */
abstract class CanvasWin(world: World, id: String, title: String, icon: String, width: Float, pxW: Int, pxH: Int, gpu: Boolean = true) : GlWin(world, id, title, icon, width, pxW, pxH) {
    protected val canvas = CanvasTex(pxW, pxH, world.main, gpu)
    override val content: ExtTex? get() = canvas.tex
    override val twoHand = true
    protected var btns: List<Btn> = emptyList()
    var dirty = true
    protected val hov = arrayOfNulls<Btn>(3)
    protected val downOn = arrayOfNulls<Btn>(3)
    protected open val slop = 34f

    abstract fun paint(c: Canvas)

    override fun refresh(dt: Float) {
        if (dirty) { dirty = false; canvas.draw(::paint) }
        super.refresh(dt)
    }

    protected open fun near(px: Float, py: Float, s: Float): Btn? {
        var best: Btn? = null; var bd = 1e9f
        for (b in btns) {
            val r = b.r
            if (px < r.left - s || px > r.right + s || py < r.top - s || py > r.bottom + s) continue
            val dx = maxOf(r.left - px, 0f, px - r.right); val dy = maxOf(r.top - py, 0f, py - r.bottom)
            val d = kotlin.math.hypot(dx, dy) * 1000 + kotlin.math.hypot(r.centerX() - px, r.centerY() - py)
            if (d < bd) { bd = d; best = b }
        }
        return best
    }

    override fun snap(px: Float, py: Float): FloatArray? = near(px, py, slop)?.let { floatArrayOf(it.r.centerX(), it.r.centerY()) }
    override fun clickable(px: Float, py: Float) = near(px, py, slop / 2) != null
    override fun hover(pid: Int, px: Float, py: Float) { val b = near(px, py, slop / 2); if (b !== hov[pid]) { hov[pid] = b; dirty = true; if (b != null) world.haptic(4) } }
    override fun unhover(pid: Int) { if (hov[pid] != null) { hov[pid] = null; dirty = true } }
    override fun press(pid: Int, px: Float, py: Float) { downOn[pid] = near(px, py, slop); if (downOn[pid] != null) dirty = true }
    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) {
        val b = downOn[pid]; downOn[pid] = null
        if (b != null) { dirty = true; 
            // the hand moves a little while it clicks: only sliding well away from the button cancels
            val r = b.r; val s = 110f
            if (!cancel && px > r.left - s && px < r.right + s && py > r.top - s && py < r.bottom + s) b.act() }
    }

    protected fun paintBtn(c: Canvas, b: Btn, icon: Float = b.r.height() * 0.45f) {
        val hot = b in hov || b in downOn
        val base = if (b.on()) Ui.BLUE else b.color
        val col = if (b in downOn) Ui.mix(base, 0xFFFFFFFF.toInt(), 0.45f) else if (hot) Ui.mix(base, 0xFFFFFFFF.toInt(), 0.22f) else base
        val r = b.r
        val hasL = b.label.isNotEmpty()
        if (b.round) {
            Ui.fill.color = col
            val rad = r.width() / 2 * (if (hot) 1f else 0.92f)
            c.drawCircle(r.centerX(), r.centerY(), rad, Ui.fill)
            Ui.line.color = if (hot) 0xFFFFFFFF.toInt() else 0x55FFFFFF; Ui.line.strokeWidth = if (hot) 6f else 3f
            c.drawCircle(r.centerX(), r.centerY(), rad - 2, Ui.line)
        } else Ui.rr(c, r, minOf(r.width(), r.height()) * 0.22f, col)
        if (b.bmp != null) {
            val s = minOf(r.width() * 0.6f, r.height() * 0.66f)
            c.drawBitmap(b.bmp, null, RectF(r.centerX() - s / 2, r.top + r.height() * 0.1f, r.centerX() + s / 2, r.top + r.height() * 0.1f + s), Ui.pic)
        } else if (b.icon.isNotBlank()) Ui.icon(c, b.icon, r.centerX(), if (hasL) r.top + r.height() * 0.38f else r.centerY(), icon, Ui.INK, r.width() * 0.9f)
        val alone = b.icon.isEmpty() && b.bmp == null
        if (hasL) Ui.center(c, b.label, r.centerX(), if (alone) r.centerY() else r.bottom - r.height() * 0.17f, if (alone) icon else r.height() * 0.17f, Ui.INK, r.width() * 0.92f)
    }

    override fun free() { super.free(); canvas.tex.free() }
}

/** Windows that accept typing. */
interface Typing { fun typeText(s: String); fun backspace(n: Int); fun enter() }
