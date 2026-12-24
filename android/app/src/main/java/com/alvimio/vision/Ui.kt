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

    const val BG = 0xFF0B1020.toInt()
    const val CARD = 0xFF1A2238.toInt()
    const val INK = 0xFFEEF7FF.toInt()
    const val MUTED = 0xFF9FB0CC.toInt()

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

class BarBtn(val slot: Int, val icon: String, val color: Int = 0xFF2A3350.toInt(), val act: () -> Unit)

/** A window with a picture on the GPU and a title bar. */
abstract class GlWin(protected val world: World, id: String, title: String, val icon: String, width: Float, pxW: Int, pxH: Int) : Win(id, title, width, pxW, pxH) {
    abstract val content: ExtTex?
    /** The picture has see-through parts. */
    open val ownAlpha = false
    open val round: Float get() = minOf(w, h) * 0.055f
    open val saved = true
    protected var bars: List<BarBtn> = emptyList()
        set(v) { field = v; barDirty = true }
    private var barTex: CanvasTex? = null
    private var barHot = -1
    var barDirty = true
    val barPic: ExtTex? get() = barTex?.tex

    protected fun closeBtn() = BarBtn(9, "✕", 0xFF8A2F45.toInt()) { world.close(this) }

    override fun barButton(u: Float): Int { val s = u.toInt().coerceIn(0, 9); return if (bars.any { it.slot == s }) s else -1 }
    override fun barPress(i: Int) { bars.firstOrNull { it.slot == i }?.act?.invoke() }
    override fun barHover(i: Int) { if (i != barHot) { barHot = i; barDirty = true } }

    /** GL thread, every frame: take new frames and repaint what changed. */
    open fun refresh(dt: Float) {
        content?.update()
        if (hasBar) {
            if (barTex == null) barTex = CanvasTex(1000, 100, world.main)
            if (barDirty) { barDirty = false; barTex!!.draw(::paintBar) }
            barTex!!.tex.update()
        }
    }

    private fun paintBar(c: android.graphics.Canvas) {
        c.drawColor(0xFF10172A.toInt())
        for (b in bars) {
            val x = b.slot * 100f + 50
            Ui.fill.color = if (b.slot == barHot) Ui.mix(b.color, 0xFFFFFFFF.toInt(), 0.35f) else b.color
            c.drawCircle(x, 50f, 40f, Ui.fill)
            Ui.center(c, b.icon, x, 50f, 40f)
        }
        val a = (bars.filter { it.slot < 5 }.maxOfOrNull { it.slot } ?: -1) + 1
        val z = bars.filter { it.slot >= 5 }.minOfOrNull { it.slot } ?: 10
        val mid = (a + z) * 50f
        Ui.center(c, "$icon  $title", mid, 40f, 32f, Ui.INK, (z - a) * 100f - 30)
        Ui.rr(c, RectF(mid - 60, 76f, mid + 60, 84f), 4f, 0x66FFFFFF)
    }

    open fun free() { barTex?.tex?.free(); barTex = null }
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
        val base = if (b.on()) 0xFF1E7FA6.toInt() else b.color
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
            val s = r.width() * 0.52f
            c.drawBitmap(b.bmp, null, RectF(r.centerX() - s / 2, r.top + r.height() * 0.1f, r.centerX() + s / 2, r.top + r.height() * 0.1f + s), Ui.pic)
        } else if (b.icon.isNotEmpty()) Ui.center(c, b.icon, r.centerX(), if (hasL) r.top + r.height() * 0.38f else r.centerY(), icon, Ui.INK, r.width() * 0.9f)
        val alone = b.icon.isEmpty() && b.bmp == null
        if (hasL) Ui.center(c, b.label, r.centerX(), if (alone) r.centerY() else r.bottom - r.height() * 0.17f, if (alone) icon else r.height() * 0.17f, Ui.INK, r.width() * 0.92f)
    }

    override fun free() { super.free(); canvas.tex.free() }
}

/** Windows that accept typing. */
interface Typing { fun typeText(s: String); fun backspace(n: Int); fun enter() }
