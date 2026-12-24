package com.alvimio.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class Shape { CUBE, SPHERE, CYLINDER, CONE, RING, STROKE, STAR, HEART, GEM, VASE, TREE, ROCKET, HOUSE, ROBOT, MUSHROOM, CAKE, CAR, AUTO, BOAT, PALM, LAMP }
enum class Tool { HAND, CUBE, SPHERE, CYLINDER, CONE, RING, PEN, ERASE, STAR, HEART, GEM, VASE, TREE, ROCKET, HOUSE, ROBOT, MUSHROOM, CAKE, CAR, AUTO, BOAT, PALM, LAMP }

/** Triangles with a position and a normal per corner: x, y, z, nx, ny, nz. [c] is a colour per corner, 0 where the object's own colour counts. */
class Mesh(val v: FloatArray, val i: ShortArray, val c: IntArray? = null)

class Obj(val shape: Shape, var pos: V3, var q: Quat, var s: V3, var color: Int, val pts: List<V3>? = null, val r: Float = 0f) {
    /** Changes when a stroke gets a new mesh. */
    var mesh: Mesh? = null
    var gl: Any? = null
    fun copy() = Obj(shape, pos.copy(), q, s.copy(), color, pts, r).also { it.mesh = mesh }
}

object Shapes {
    private class B { val v = ArrayList<Float>(); val i = ArrayList<Short>()
        fun p(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float): Int { v.add(x); v.add(y); v.add(z); v.add(nx); v.add(ny); v.add(nz); return v.size / 6 - 1 }
        fun t(a: Int, b: Int, c: Int) { i.add(a.toShort()); i.add(b.toShort()); i.add(c.toShort()) }
        fun mesh() = Mesh(v.toFloatArray(), i.toShortArray()) }

    private const val T = (2 * PI).toFloat()

    val cube: Mesh by lazy { val b = B()
        for (a in 0..2) for (sg in intArrayOf(-1, 1)) {
            val n = FloatArray(3); n[a] = sg.toFloat()
            val u = FloatArray(3); u[(a + 1) % 3] = 0.5f
            val w = FloatArray(3); w[(a + 2) % 3] = 0.5f
            fun q(x: Int, y: Int) = b.p(n[0] / 2 + u[0] * x + w[0] * y, n[1] / 2 + u[1] * x + w[1] * y, n[2] / 2 + u[2] * x + w[2] * y, n[0], n[1], n[2])
            val c0 = q(-1, -1); val c1 = q(1, -1); val c2 = q(1, 1); val c3 = q(-1, 1)
            if (sg > 0) { b.t(c0, c1, c2); b.t(c0, c2, c3) } else { b.t(c0, c2, c1); b.t(c0, c3, c2) }
        }
        b.mesh() }

    val sphere: Mesh by lazy { globe(16, 28) }
    /** A small ball with few triangles. */
    val bead: Mesh by lazy { globe(8, 12) }
    private fun globe(la: Int, lo: Int): Mesh { val b = B()
        for (i in 0..la) for (j in 0..lo) {
            val t = PI.toFloat() * i / la; val f = T * (j % lo) / lo
            val st = if (i == 0 || i == la) 0f else sin(t); val x = st * cos(f); val y = cos(t); val z = -st * sin(f)
            b.p(x / 2, y / 2, z / 2, x, y, z)
        }
        for (i in 0 until la) for (j in 0 until lo) { val a = i * (lo + 1) + j; val c = a + lo + 1
            if (i > 0) b.t(a, c, a + 1)
            if (i < la - 1) b.t(a + 1, c, c + 1) }
        return b.mesh() }

    val cylinder: Mesh by lazy { val b = B(); val n = 32
        val s0 = 0
        for (j in 0..n) { val f = T * (j % n) / n; val x = cos(f); val z = -sin(f); b.p(x / 2, -.5f, z / 2, x, 0f, z); b.p(x / 2, .5f, z / 2, x, 0f, z) }
        for (j in 0 until n) { val a = s0 + 2 * j; b.t(a, a + 2, a + 1); b.t(a + 1, a + 2, a + 3) }
        cap(b, n, .5f, 1f); cap(b, n, -.5f, -1f)
        b.mesh() }

    val cone: Mesh by lazy { val b = B(); val n = 32; val k = 1f / sqrt(1.25f)
        for (j in 0..n) { val f = T * (j % n) / n; val x = cos(f); val z = -sin(f); b.p(x / 2, -.5f, z / 2, x * k, .5f * k, z * k)
            val g = f + T / n / 2; b.p(0f, .5f, 0f, cos(g) * k, .5f * k, -sin(g) * k) }
        for (j in 0 until n) { val a = 2 * j; b.t(a, a + 2, a + 1) }
        cap(b, n, -.5f, -1f)
        b.mesh() }

    private fun cap(b: B, n: Int, y: Float, ny: Float) {
        val c = b.p(0f, y, 0f, 0f, ny, 0f)
        for (j in 0..n) { val f = T * (j % n) / n; b.p(cos(f) / 2, y, -sin(f) / 2, 0f, ny, 0f) }
        for (j in 0 until n) if (ny > 0) b.t(c, c + 1 + j, c + 2 + j) else b.t(c, c + 2 + j, c + 1 + j)
    }

    /** Ring lying flat, outer diameter 1, height 0.3. */
    val ring: Mesh by lazy { val b = B(); val n = 36; val m = 14; val rr = .15f; val rc = .35f
        for (i in 0..n) for (j in 0..m) { val f = T * (i % n) / n; val g = T * (j % m) / m
            val nx = cos(g) * cos(f); val ny = sin(g); val nz = -cos(g) * sin(f)
            b.p((rc + rr * cos(g)) * cos(f), rr * sin(g), -(rc + rr * cos(g)) * sin(f), nx, ny, nz) }
        for (i in 0 until n) for (j in 0 until m) { val a = i * (m + 1) + j; val c = a + m + 1; b.t(a, c, a + 1); b.t(a + 1, c, c + 1) }
        b.mesh() }

    fun of(s: Shape): Mesh = when (s) { Shape.CUBE -> cube; Shape.SPHERE -> sphere; Shape.CYLINDER -> cylinder; Shape.CONE -> cone; Shape.RING -> ring; Shape.STROKE -> cube
        Shape.STAR -> star; Shape.HEART -> heart; Shape.GEM -> gem; Shape.VASE -> vase; Shape.TREE -> tree; Shape.ROCKET -> rocket
        Shape.HOUSE -> Models.house; Shape.ROBOT -> Models.robot; Shape.MUSHROOM -> Models.mushroom; Shape.CAKE -> Models.cake; Shape.CAR -> Models.car; Shape.AUTO -> Models.auto; Shape.BOAT -> Models.boat; Shape.PALM -> Models.palm; Shape.LAMP -> Models.lamp }

    // ---- ready-made models. Each one fills a box of 1 x 1 x 1 and is closed, so it can be 3D printed.

    val star: Mesh by lazy { B().also { extrude(it, List(10) { i -> val a = PI.toFloat() / 2 + i * PI.toFloat() / 5; val r = if (i % 2 == 0) 0.5f else 0.21f; floatArrayOf(r * cos(a), r * sin(a)) }, 0f, 0f, 0.3f) }.mesh() }
    val heart: Mesh by lazy { val n = 40
        val p = List(n) { i -> val t = T * i / n; val s = sin(t); floatArrayOf(-16 * s * s * s, 13 * cos(t) - 5 * cos(2 * t) - 2 * cos(3 * t) - cos(4 * t)) }
        val x = p.maxOf { it[0] }; val y0 = p.minOf { it[1] }; val y1 = p.maxOf { it[1] }
        B().also { extrude(it, p.map { q -> floatArrayOf(q[0] / x / 2, (q[1] - y0) / (y1 - y0) - 0.5f) }, 0f, 0.08f, 0.36f) }.mesh() }
    val gem: Mesh by lazy { B().also { lathe(it, listOf(0f to -.5f, .5f to .2f, .3f to .5f, 0f to .5f), 8, false) }.mesh() }
    val vase: Mesh by lazy { B().also { lathe(it, listOf(0f to -.5f, .24f to -.5f, .36f to -.38f, .44f to -.2f, .45f to -.05f, .36f to .14f, .22f to .28f, .19f to .36f, .24f to .44f, .32f to .5f, .27f to .5f, .19f to .43f, .14f to .36f, .17f to .27f, .3f to .13f, .39f to -.05f, .38f to -.2f, .3f to -.35f, .18f to -.44f, 0f to -.44f).let { p -> val m = .5f / .45f; p.map { it.first * m to it.second } }, 32, true) }.mesh() }
    val tree: Mesh by lazy { Parts().apply {
        turned(listOf(0f to -.5f, .09f to -.5f, .08f to -.25f, 0f to -.25f), 0xFF7A4A28.toInt())
        for ((y, r) in listOf(-.3f to .5f, -.06f to .4f, .17f to .28f)) turned(listOf(0f to y, r - .03f to y, r to y + .03f, r * .55f to y + .16f, .05f to y + .3f, 0f to y + .32f))
        for (k in 0 until 9) { val f = k * 2.4f; val r = .47f - k * .034f; ball(V3(cos(f) * r, -.26f + (if (k > 6) .47f else if (k > 3) .24f else 0f), sin(f) * r * 1f).let { p -> val rr = if (k > 6) .27f else if (k > 3) .385f else .48f; V3(cos(f) * rr * .96f, p.y, sin(f) * rr * .96f) }, .06f, intArrayOf(0xFFFFD23F.toInt(), 0xFFFF4D4D.toInt(), 0xFF6FD8FF.toInt())[k % 3]) }
        add(star, V3(0f, .435f, 0f), V3(.13f, .13f, .13f), 0xFFFFD23F.toInt())
    }.mesh() }
    val rocket: Mesh by lazy { val fins = B().also { for (k in 0..3) fin(it, k * T / 4) }.mesh()
        Parts().apply {
            turned(listOf(0f to -.4f, .13f to -.4f, .19f to -.28f, .22f to -.05f, .2f to .15f, 0f to .15f))
            turned(listOf(0f to .14f, .203f to .14f, .14f to .33f, .07f to .44f, 0f to .5f), 0xFFE5483A.toInt())
            turned(listOf(0f to -.47f, .13f to -.47f, .08f to -.38f, 0f to -.38f), 0xFF3A3F4C.toInt())
            add(fins, V3(), V3(1f, 1f, 1f), 0xFFE5483A.toInt())
            add(cylinder, V3(0f, .03f, .19f), V3(.17f, .07f, .17f), 0xFFE9ECF2.toInt(), Quat.axis(V3(1f, 0f, 0f), PI.toFloat() / 2)); add(sphere, V3(0f, .03f, .2f), V3(.12f, .12f, .07f), 0xFF58C7F2.toInt())
        }.mesh() }

    /** A turned part, see [lathe]. */
    fun turned(l: List<Pair<Float, Float>>, n: Int): Mesh = B().also { lathe(it, l, n, true) }.mesh()

    /** An outline (counter-clockwise) with thickness 1 and flat sides. */
    fun slab(o: List<Pair<Float, Float>>): Mesh = B().also { b ->
        val n = o.size
        fun at(i: Int, z: Float) = V3(o[i % n].first, o[i % n].second, z)
        for (i in 0 until n) { b.flat(at(i, .5f), at(i, -.5f), at(i + 1, -.5f)); b.flat(at(i, .5f), at(i + 1, -.5f), at(i + 1, .5f)) }
        for ((x, y, z) in ears(o)) { b.flat(at(x, .5f), at(y, .5f), at(z, .5f)); b.flat(at(x, -.5f), at(z, -.5f), at(y, -.5f)) }
    }.mesh()

    /** Cuts an outline into triangles, one corner after the other. */
    private fun ears(o: List<Pair<Float, Float>>): List<Triple<Int, Int, Int>> {
        val l = o.indices.toMutableList(); val out = ArrayList<Triple<Int, Int, Int>>()
        fun side(a: Int, b: Int, c: Int) = (o[b].first - o[a].first) * (o[c].second - o[a].second) - (o[b].second - o[a].second) * (o[c].first - o[a].first)
        var guard = 0
        while (l.size > 3 && guard++ < 500) for (k in l.indices) {
            val a = l[(k + l.size - 1) % l.size]; val b = l[k]; val c = l[(k + 1) % l.size]
            if (side(a, b, c) <= 1e-7f || l.any { it != a && it != b && it != c && side(a, b, it) >= 0 && side(b, c, it) >= 0 && side(c, a, it) >= 0 }) continue
            out.add(Triple(a, b, c)); l.removeAt(k); break
        }
        if (l.size == 3) out.add(Triple(l[0], l[1], l[2]))
        return out
    }

    /** A roof: a triangle in front, 1 wide, 1 high, 1 deep. */
    val wedge: Mesh by lazy { slab(listOf(-.5f to -.5f, .5f to -.5f, 0f to .5f)) }

    private fun B.flat(a: V3, c: V3, d: V3) { val n = ((c - a) cross (d - a)).norm(); t(p(a.x, a.y, a.z, n.x, n.y, n.z), p(c.x, c.y, c.z, n.x, n.y, n.z), p(d.x, d.y, d.z, n.x, n.y, n.z)) }

    private fun fin(b: B, a: Float) {
        val o = V3(cos(a), 0f, -sin(a)); val s = V3(sin(a), 0f, cos(a)) * 0.02f
        val l = listOf(.12f to -.1f, .12f to -.36f, .5f to -.5f, .5f to -.36f)
        val f = l.map { o * it.first + V3(0f, it.second, 0f) + s }; val g = l.map { o * it.first + V3(0f, it.second, 0f) - s }
        b.flat(f[0], f[1], f[2]); b.flat(f[0], f[2], f[3]); b.flat(g[0], g[2], g[1]); b.flat(g[0], g[3], g[2])
        for (i in 0..3) { val j = (i + 1) % 4; b.flat(f[i], g[i], g[j]); b.flat(f[i], g[j], f[j]) }
    }

    /** An outline (counter-clockwise, seen from the front) with thickness [d]. The middle bulges out a little. */
    private fun extrude(b: B, o: List<FloatArray>, cx: Float, cy: Float, d: Float) {
        val n = o.size
        for (s in intArrayOf(1, -1)) for (i in 0 until n) { val p = o[i]; val q = o[(i + 1) % n]
            val c = V3(cx, cy, s * 0.5f); val u = V3(p[0], p[1], s * d / 2); val w = V3(q[0], q[1], s * d / 2)
            if (s > 0) b.flat(c, u, w) else b.flat(c, w, u) }
        for (i in 0 until n) { val p = o[i]; val q = o[(i + 1) % n]
            val a = V3(p[0], p[1], d / 2); val c = V3(q[0], q[1], d / 2); val e = V3(p[0], p[1], -d / 2); val f = V3(q[0], q[1], -d / 2)
            b.flat(a, e, f); b.flat(a, f, c) }
    }

    /** Turns a line (radius to height, from the bottom up) around the middle. The first and last radius are 0. */
    private fun lathe(b: B, p: List<Pair<Float, Float>>, n: Int, soft: Boolean) {
        fun at(i: Int, j: Int): V3 { val f = T * (j % n) / n; return V3(p[i].first * cos(f), p[i].second, -p[i].first * sin(f)) }
        // normals of the line itself
        val face = List(p.size - 1) { i -> val dx = p[i + 1].first - p[i].first; val dy = p[i + 1].second - p[i].second; V3(dy, -dx, 0f).norm() }
        for (i in 0 until p.size - 1) for (j in 0 until n) {
            val a = at(i, j); val c = at(i, j + 1); val e = at(i + 1, j); val g = at(i + 1, j + 1)
            if (!soft) { if (p[i].first > 0f) b.flat(a, c, e); if (p[i + 1].first > 0f) b.flat(c, g, e); continue }
            fun nrm(k: Int, jj: Int): V3 { // round where the line bends softly, sharp at real edges
                val m = face[i]; val o = if (k == i) face.getOrNull(i - 1) else face.getOrNull(i + 1)
                val r = if (o != null && (o dot m) > 0.5f) (o + m).norm() else m
                val f = T * (jj % n) / n; return V3(r.x * cos(f), r.y, -r.x * sin(f)) }
            fun v(x: V3, k: Int, jj: Int): Int { val q = nrm(k, jj); return b.p(x.x, x.y, x.z, q.x, q.y, q.z) }
            if (p[i].first > 0f) b.t(v(a, i, j), v(c, i, j + 1), v(e, i + 1, j))
            if (p[i + 1].first > 0f) b.t(v(c, i, j + 1), v(g, i + 1, j + 1), v(e, i + 1, j))
        }
    }

    /** Closed tube along a line of points. */
    fun tube(p: List<V3>, r: Float): Mesh {
        val b = B(); val m = 8
        val pts = if (p.size == 1) listOf(p[0], p[0] + V3(0f, r, 0f)) else p
        var side = V3(1f, 0f, 0f)
        for (i in pts.indices) {
            val d = (pts[min(i + 1, pts.size - 1)] - pts[max(i - 1, 0)]).norm().let { if (it.len < .5f) V3(0f, 1f, 0f) else it }
            side = (side - d * (side dot d)).norm()
            if (side.len < .5f) side = (d cross V3(0.3f, 1f, 0.2f)).norm()
            val up = d cross side
            for (j in 0..m) { val f = T * (j % m) / m; val n = side * cos(f) + up * sin(f); val q = pts[i] + n * r; b.p(q.x, q.y, q.z, n.x, n.y, n.z) }
        }
        for (i in 0 until pts.size - 1) for (j in 0 until m) { val a = i * (m + 1) + j; val c = a + m + 1; b.t(a, a + 1, c); b.t(a + 1, c + 1, c) }
        // flat ends
        for (e in 0..1) {
            val i = if (e == 0) 0 else pts.size - 1
            val d = (if (e == 0) pts[0] - pts[1] else pts[i] - pts[i - 1]).norm()
            val c = b.p(pts[i].x, pts[i].y, pts[i].z, d.x, d.y, d.z)
            val base = i * (m + 1)
            for (j in 0..m) b.p(b.v[(base + j) * 6], b.v[(base + j) * 6 + 1], b.v[(base + j) * 6 + 2], d.x, d.y, d.z)
            for (j in 0 until m) if (e == 0) b.t(c, c + 2 + j, c + 1 + j) else b.t(c, c + 1 + j, c + 2 + j)
        }
        return b.mesh()
    }
}

/**
 * 3D Studio: pinch in the air and drag to pull out a shape, draw lines in space,
 * grab with one hand to move, use both hands to scale and turn.
 * No Android classes here, so it can be unit tested on a computer.
 */
class Studio(private val eye: () -> Eye, private val say: (String) -> Unit) : AirTool {
    override var active = false
    val objs = ArrayList<Obj>()
    var tool = Tool.CUBE
    var color = 0xFF38E1FF.toInt()
    var snap = true
    var penR = 0.006f
    var hover: Obj? = null
    var brush: V3? = null
    /** Size text while you build, for the message line. */
    var info: String? = null

    private val undo = ArrayList<List<Obj>>()

    private class Grab(val pid: Int, val o: Obj, var off: V3)
    private var grab: Grab? = null
    private var two = -1
    private var twoP = V3(); private var oneP = V3()
    private var two0 = V3(); private var s0 = V3(); private var q0 = Quat.ID
    private var draw: Obj? = null
    private var drawPid = -1
    private var start = V3(); private var frame = Quat.ID
    private var line = ArrayList<V3>()

    private fun keep() { undo.add(objs.map { it.copy() }); if (undo.size > 40) undo.removeAt(0) }
    fun undo() { val l = undo.removeLastOrNull(); if (l == null) { say("Nothing to undo"); return }; objs.clear(); objs.addAll(l); hover = null }
    fun clear() { if (objs.isEmpty()) return; keep(); objs.clear(); hover = null }
    /** Turns the shape that was touched last by 45 degrees. */
    fun turn() { val o = lastTouched?.takeIf { it in objs } ?: objs.lastOrNull() ?: return; keep(); o.q = (Quat.axis(UP, (PI / 4).toFloat()) * o.q).norm(); lastTouched = o }
    fun duplicate() {
        val o = lastTouched?.takeIf { it in objs } ?: objs.lastOrNull() ?: return
        keep(); val e = eye(); val c = o.copy(); c.pos = o.pos + e.r * (max(o.s.x, 0.05f) + 0.03f); objs.add(c); lastTouched = c
    }
    fun paint(c: Int) { color = c; val o = lastTouched; if (o != null && o in objs && tool == Tool.HAND) { keep(); o.color = c } }
    var lastTouched: Obj? = null

    override fun pick(o: V3, d: V3): Float? {
        if (tool == Tool.PEN) return null
        return find(o, d)?.second
    }

    fun find(o: V3, d: V3): Pair<Obj, Float>? {
        var best: Pair<Obj, Float>? = null
        for (b in objs) { val t = rayHit(b, o, d) ?: continue; if (best == null || t < best.second) best = b to t }
        return best
    }

    private fun rayHit(b: Obj, o: V3, d: V3): Float? {
        val qi = b.q.inv()
        val lo = qi.rot(o - b.pos); val ld = qi.rot(d)
        if (b.shape == Shape.STROKE) {
            val dd = ld dot ld
            for (p0 in b.pts!!) {
                val p = V3(p0.x * b.s.x, p0.y * b.s.y, p0.z * b.s.z)
                val t = ((p - lo) dot ld) / dd
                if (t > 0.05f && (lo + ld * t - p).len < b.r * b.s.x + 0.018f) return t
            }
            return null
        }
        // unit box around the shape, a little bigger so small objects are easy to grab
        val gx = 0.5f + 0.012f / b.s.x; val gy = (if (b.shape == Shape.RING) 0.15f else 0.5f) + 0.012f / b.s.y; val gz = 0.5f + 0.012f / b.s.z
        var t0 = 0.03f; var t1 = 100f
        fun slab(p: Float, v: Float, g: Float): Boolean {
            if (abs(v) < 1e-7f) return abs(p) <= g
            val a = (-g - p) / v; val c = (g - p) / v
            t0 = max(t0, min(a, c)); t1 = min(t1, max(a, c)); return t0 <= t1
        }
        if (!slab(lo.x / b.s.x, ld.x / b.s.x, gx) || !slab(lo.y / b.s.y, ld.y / b.s.y, gy) || !slab(lo.z / b.s.z, ld.z / b.s.z, gz)) return null
        return t0
    }

    override fun hoverAt(pid: Int, p: V3?, o: V3, d: V3) {
        if (!active) { hover = null; brush = null; return }
        if (p == null) { if (pid == hoverPid) { hover = null; brush = null }; return }
        hoverPid = pid
        hover = if (tool == Tool.PEN) null else find(o, d)?.first
        brush = p
    }
    private var hoverPid = -1

    override fun press(pid: Int, p: V3, o: V3, d: V3) {
        val g = grab
        if (g != null && g.pid != pid && two < 0) {
            two = pid; twoP = p; two0 = p - oneP; s0 = g.o.s.copy(); q0 = g.o.q
            return
        }
        if (draw != null) return
        val hit = if (tool == Tool.PEN) null else find(o, d)
        if (hit != null) {
            keep()
            if (tool == Tool.ERASE) { objs.remove(hit.first); hover = null; return }
            grab = Grab(pid, hit.first, hit.first.pos - p); oneP = p; lastTouched = hit.first
            return
        }
        if (tool == Tool.HAND || tool == Tool.ERASE) return
        keep()
        drawPid = pid
        start = round(p)
        frame = Quat.axis(UP, eye().yaw)
        if (tool == Tool.PEN) {
            line = arrayListOf(V3())
            draw = Obj(Shape.STROKE, p.copy(), Quat.ID, V3(1f, 1f, 1f), color, line, penR).also { it.mesh = Shapes.tube(line, penR) }
        } else draw = Obj(Shape.valueOf(tool.name), start.copy(), frame, V3(.02f, .02f, .02f), color)
        objs.add(draw!!); lastTouched = draw
    }

    override fun move(pid: Int, p: V3) {
        val g = grab
        if (g != null) {
            if (pid == g.pid) oneP = p else if (pid == two) twoP = p else return
            if (two >= 0) {
                val v = twoP - oneP
                val k = (v.len / max(two0.len, 0.03f)).coerceIn(0.1f, 10f)
                g.o.s = V3(clampS(s0.x * k), clampS(s0.y * k), clampS(s0.z * k))
                // turn with the line between the two hands
                val e = eye()
                val a0 = atan2(two0 dot e.u, two0 dot e.r); val a1 = atan2(v dot e.u, v dot e.r)
                val y0 = atan2(two0 dot e.f, two0 dot e.r); val y1 = atan2(v dot e.f, v dot e.r)
                g.o.q = (Quat.axis(-e.f, wrapPi(a1 - a0)) * Quat.axis(e.u, -wrapPi(y1 - y0)) * q0).norm()
                g.off = g.off // the grabbed point stays the anchor
                info = sizeText(g.o)
            }
            g.o.pos = oneP + g.off
            if (two < 0) g.o.pos = round(g.o.pos)
            return
        }
        val o = draw ?: return
        if (pid != drawPid) return
        if (o.shape == Shape.STROKE) {
            val q = p - o.pos
            if ((q - line.last()).len > 0.006f && line.size < 1500) {
                line.add(if (line.size > 1) line.last().lerp(q, 0.6f) else q)
                o.mesh = Shapes.tube(line, o.r); o.gl = null
            }
            return
        }
        val l = frame.inv().rot(p - start)
        var sx = abs(l.x); var sy = abs(l.y); var sz = abs(l.z)
        // a flat drag still makes a solid: depth copies the smaller side until you clearly pull in depth
        val flat = sz < 0.35f * max(sx, sy) || sz < 0.03f
        if (flat) sz = min(max(sx, 0.02f), max(sy, 0.02f)).let { if (o.shape == Shape.CYLINDER || o.shape == Shape.CONE) sx else it }
        if (o.shape == Shape.SPHERE || o.shape >= Shape.STAR) { sx = max(sx, sy); sy = sx; sz = sx }
        if (o.shape == Shape.RING) { sx = max(sx, max(sz, sy)); sz = sx; sy = sx }
        o.s = V3(step(sx), step(sy), step(sz))
        val c = V3(sg(l.x) * o.s.x / 2, sg(l.y) * o.s.y / 2, if (flat) 0f else sg(l.z) * o.s.z / 2)
        o.pos = start + frame.rot(c)
        info = sizeText(o)
    }

    override fun release(pid: Int) {
        val g = grab
        if (g != null) {
            if (pid == two) { two = -1; g.off = g.o.pos - oneP } else if (pid == g.pid) { grab = null; two = -1 }
            info = null
            return
        }
        if (pid != drawPid) return
        val o = draw
        draw = null; drawPid = -1; info = null
        if (o != null && o.shape != Shape.STROKE && max(o.s.x, max(o.s.y, o.s.z)) <= 0.021f) o.s = V3(.1f, .1f, .1f) // a quick pinch drops a 10 cm shape
    }

    private fun sg(v: Float) = if (v < 0) -1f else 1f
    private fun clampS(v: Float) = v.coerceIn(0.008f, 6f)
    private fun step(v: Float): Float = if (snap) max(0.01f, (v * 100).roundToInt() / 100f) else max(0.01f, v)
    private fun round(p: V3) = if (snap) V3((p.x * 100).roundToInt() / 100f, (p.y * 100).roundToInt() / 100f, (p.z * 100).roundToInt() / 100f) else p.copy()
    private fun sizeText(o: Obj) = if (o.shape == Shape.STROKE) "× %.1f".format(o.s.x) else "%.0f × %.0f × %.0f cm".format(o.s.x * 100, o.s.y * 100, o.s.z * 100)

    // ------------------------------------------------------------------ save and load

    fun save(): String = objs.joinToString("\n") { o ->
        val b = StringBuilder(o.shape.name)
        for (f in floatArrayOf(o.pos.x, o.pos.y, o.pos.z, o.q.x, o.q.y, o.q.z, o.q.w, o.s.x, o.s.y, o.s.z, o.r)) b.append(' ').append("%.4f".format(java.util.Locale.US, f))
        b.append(' ').append(o.color)
        o.pts?.forEach { b.append(' ').append("%.3f %.3f %.3f".format(java.util.Locale.US, it.x, it.y, it.z)) }
        b.toString()
    }

    fun load(t: String) {
        objs.clear()
        for (l in t.lines()) try {
            val a = l.trim().split(' '); if (a.size < 13) continue
            val f = FloatArray(11) { a[it + 1].toFloat() }
            val sh = Shape.valueOf(a[0])
            val pts = if (sh == Shape.STROKE) (13 until a.size - 2 step 3).map { V3(a[it].toFloat(), a[it + 1].toFloat(), a[it + 2].toFloat()) } else null
            if (sh == Shape.STROKE && pts.isNullOrEmpty()) continue
            objs.add(Obj(sh, V3(f[0], f[1], f[2]), Quat(f[3], f[4], f[5], f[6]).norm(), V3(f[7], f[8], f[9]), a[12].toInt(), pts, f[10])
                .also { if (pts != null) it.mesh = Shapes.tube(pts, f[10]) })
        } catch (_: Exception) {}
    }
}
