package com.alvimio.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Balloon game: balloons rise around you for 60 seconds. Touch them with a finger tip.
 * A golden one counts five, a bomb takes three away, and quick pops one after the other count more.
 * No Android classes here, so it can be unit tested on a computer.
 */
class Balloons(seed: Long = System.nanoTime()) {
    enum class Kind { NORMAL, GOLD, BOMB }
    class One(val kind: Kind, val color: Int, var pos: V3, val size: Float, val speed: Float, val wave: Float, val turn: Float) { var age = 0f }
    /** A small piece that flies away when something pops. */
    class Bit(var pos: V3, val v: V3, val color: Int, val size: Float) { var age = 0f }
    /** Something to tell: sound, shaking and the number that pops up. */
    class Pop(val kind: Kind, val points: Int, val pos: V3)

    private val rnd = Random(seed)
    val list = ArrayList<One>()
    val bits = ArrayList<Bit>()
    var running = false; private set
    var left = 0f; private set
    var score = 0; private set
    var popped = 0; private set
    var row = 0; private set
    private var rowT = 0f
    private var next = 0f
    private var centre = V3(); private var yaw = 0f

    fun start(eye: V3, yaw: Float) {
        list.clear(); bits.clear()
        running = true; left = TIME; score = 0; popped = 0; row = 0; rowT = 0f; next = 0.2f
        centre = eye.copy(); this.yaw = yaw
    }

    fun stop() { running = false; list.clear() }

    /** [tips] are finger tips on the screen: x, y, x, y… Returns what popped now. */
    fun step(dt: Float, eye: Eye, tips: List<Float>): List<Pop> {
        val out = ArrayList<Pop>()
        val b = bits.iterator()
        while (b.hasNext()) { val x = b.next(); x.age += dt; x.pos = x.pos + x.v * dt; x.v.y -= 1.6f * dt; if (x.age > 0.55f) b.remove() }
        if (!running) return out
        left -= dt
        if (left <= 0f) { left = 0f; running = false; for (o in list) burst(o, 3); list.clear(); return out }
        rowT -= dt; if (rowT <= 0f) row = 0
        val hard = 1f - left / TIME // 0 at the start, 1 at the end
        next -= dt
        if (next <= 0f && list.size < 9) { next = 0.85f - 0.45f * hard + rnd.nextFloat() * 0.3f; list.add(born(hard)) }

        val it = list.iterator()
        while (it.hasNext()) {
            val o = it.next()
            o.age += dt
            o.pos = V3(o.pos.x + cos(o.age * 1.7f + o.wave) * 0.05f * dt, o.pos.y + o.speed * dt, o.pos.z + sin(o.age * 1.3f + o.wave) * 0.05f * dt)
            if (o.pos.y > centre.y + 0.95f) { it.remove(); continue }
            if (o.age < 0.25f || !hit(o, eye, tips)) continue
            it.remove()
            val p = when (o.kind) {
                Kind.BOMB -> { row = 0; rowT = 0f; -3 }
                else -> { popped++; row++; rowT = 1.6f; (if (o.kind == Kind.GOLD) 5 else 1) + min(3, (row - 1) / 3) }
            }
            score = max(0, score + p)
            burst(o, 9)
            out.add(Pop(o.kind, p, o.pos))
        }
        return out
    }

    private fun hit(o: One, eye: Eye, tips: List<Float>): Boolean {
        val s = eye.project(o.pos) ?: return false
        val z = (o.pos - eye.pos) dot eye.f
        // the balloon as an ellipse on the screen, a little bigger so that a touch at the edge counts
        val ry = o.size * 0.56f / z * eye.proj[5]; val rx = o.size * 0.46f / z * eye.proj[0]
        var i = 0
        while (i + 1 < tips.size) { if (hypot((tips[i] - s[0]) / rx, (tips[i + 1] - s[1]) / ry) < 1f) return true; i += 2 }
        return false
    }

    private fun born(hard: Float): One {
        val r = rnd.nextFloat()
        val kind = if (r < 0.08f) Kind.GOLD else if (r < 0.08f + 0.06f + 0.12f * hard && popped > 1) Kind.BOMB else Kind.NORMAL
        // not where another one just started
        var a = 0f; var best = -1f
        repeat(4) { val c = (rnd.nextFloat() - 0.5f) * 1.25f; val d = list.filter { it.age < 2.2f }.minOfOrNull { abs(it.turn - c) } ?: 9f; if (d > best) { best = d; a = c } }
        val d = 0.95f + rnd.nextFloat() * 0.4f
        val y = yaw + a
        return One(kind, if (kind == Kind.GOLD) 0xFFFFC928.toInt() else if (kind == Kind.BOMB) 0xFF23262E.toInt() else COLORS[rnd.nextInt(COLORS.size)],
            V3(centre.x - sin(y) * d, centre.y - 0.62f, centre.z - cos(y) * d), if (kind == Kind.GOLD) 0.17f else if (kind == Kind.BOMB) 0.19f else 0.2f + rnd.nextFloat() * 0.06f,
            (0.2f + 0.24f * hard + rnd.nextFloat() * 0.08f) * (if (kind == Kind.GOLD) 1.35f else 1f), rnd.nextFloat() * 6.28f, a)
    }

    private fun burst(o: One, n: Int) {
        if (bits.size > 60) return
        repeat(n) { k ->
            val f = k * 2 * PI.toFloat() / n + rnd.nextFloat(); val u = rnd.nextFloat() * 1.6f - 0.6f
            bits.add(Bit(o.pos.copy(), V3(cos(f) * 0.6f, u * 0.7f, sin(f) * 0.6f), if (o.kind == Kind.BOMB) (if (k % 2 == 0) 0xFFFF8A1E.toInt() else 0xFF5A5F6B.toInt()) else o.color, 0.018f + rnd.nextFloat() * 0.016f))
        }
    }

    companion object {
        const val TIME = 60f
        val COLORS = intArrayOf(0xFFFF4D5E.toInt(), 0xFF3D8BFF.toInt(), 0xFF35C46A.toInt(), 0xFFB35CFF.toInt(), 0xFFFF8A2B.toInt(), 0xFFFF6FC4.toInt(), 0xFF25C8E6.toInt())
    }
}
