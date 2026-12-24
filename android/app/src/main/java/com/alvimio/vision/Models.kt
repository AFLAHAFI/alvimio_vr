package com.alvimio.vision

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Ready-made models with more than one part and colour. Each part is closed, so the models can be 3D printed.
 * A part with the colour 0 takes the colour that the user picks. Every model fills a box of 1 x 1 x 1 and looks to +z.
 */
class Parts {
    private var v = FloatArray(6000); private var vn = 0
    private var i = ShortArray(3000); private var n = 0
    private var c = IntArray(1000)

    private fun p(x: V3, m: V3, col: Int): Int {
        if (vn * 6 + 6 > v.size) v = v.copyOf(v.size * 2)
        if (vn + 1 > c.size) c = c.copyOf(c.size * 2)
        val o = vn * 6
        v[o] = x.x; v[o + 1] = x.y; v[o + 2] = x.z; v[o + 3] = m.x; v[o + 4] = m.y; v[o + 5] = m.z; c[vn] = col
        return vn++
    }

    private fun t(a: Int, b: Int, d: Int) { if (n + 3 > i.size) i = i.copyOf(i.size * 2); i[n++] = a.toShort(); i[n++] = b.toShort(); i[n++] = d.toShort() }

    fun mesh() = Mesh(v.copyOf(vn * 6), i.copyOf(n), c.copyOf(vn))

    /** Puts a finished shape at [at] with the size [s]. */
    fun add(m: Mesh, at: V3, s: V3, col: Int = 0, q: Quat = Quat.ID): Parts {
        val o = vn
        for (k in 0 until m.v.size / 6) {
            val a = V3(m.v[6 * k] * s.x, m.v[6 * k + 1] * s.y, m.v[6 * k + 2] * s.z); val b = V3(m.v[6 * k + 3] / s.x, m.v[6 * k + 4] / s.y, m.v[6 * k + 5] / s.z)
            p(q.rot(a) + at, q.rot(b).norm(), col)
        }
        for (k in m.i.indices step 3) t(o + (m.i[k].toInt() and 0xFFFF), o + (m.i[k + 1].toInt() and 0xFFFF), o + (m.i[k + 2].toInt() and 0xFFFF))
        return this
    }

    fun ball(at: V3, d: Float, col: Int = 0) = add(if (d < 0.13f) Shapes.bead else Shapes.sphere, at, V3(d, d, d), col)
    fun turned(l: List<Pair<Float, Float>>, col: Int = 0, at: V3 = V3(), s: Float = 1f, q: Quat = Quat.ID, n: Int = 28) = add(Shapes.turned(l, n), at, V3(s, s, s), col, q)

    /** A box with round edges. */
    fun box(at: V3, s: V3, r: Float, col: Int = 0, q: Quat = Quat.ID): Parts {
        val h = V3(max(0f, s.x / 2 - r), max(0f, s.y / 2 - r), max(0f, s.z / 2 - r)); val o = vn
        // angles of a quarter circle; the four quarters are pulled apart, and so are the upper and the lower half
        for (row in 0..7) { val up = row > 3; val la = (if (up) row - 4 else row - 3) * PI.toFloat() / 6
            for (k in 0..15) { val f = (k / 4 * 3 + k % 4) * PI.toFloat() / 6; val sx = if (k / 4 == 0 || k / 4 == 3) 1f else -1f; val sz = if (k / 4 < 2) -1f else 1f
                val m = V3(cos(la) * cos(f), sin(la), -cos(la) * sin(f))
                p(q.rot(V3(m.x * r + sx * h.x, m.y * r + (if (up) h.y else -h.y), m.z * r + sz * h.z)) + at, q.rot(m), col) } }
        for (row in 0..6) for (k in 0..15) { val a = o + row * 16 + k; val b = o + row * 16 + (k + 1) % 16; t(a, b, a + 16); t(b, b + 16, a + 16) }
        for (k in 1..14) { t(o + 112, o + 112 + k, o + 112 + k + 1); t(o, o + k + 1, o + k) }
        return this
    }

    /** A skin over rings of points. Every ring has the same number of points and runs the same way round. */
    fun skin(r: List<List<V3>>, col: Int = 0): Parts {
        val m = r[0].size
        fun at(a: Int, b: Int) = r[a][(b + m) % m]
        // direction of every strip at every ring, from the faces before and after it
        val nor = List(m) { b -> val f = List(r.size - 1) { a -> ((at(a, b + 1) - at(a, b)) cross (at(a + 1, b) - at(a, b))) + ((at(a + 1, b) - at(a + 1, b + 1)) cross (at(a, b + 1) - at(a + 1, b + 1))) }
            List(r.size) { a -> ((f.getOrNull(a - 1) ?: V3()) + (f.getOrNull(a) ?: V3())).norm() } }
        // round where two strips meet softly, sharp at real edges
        fun mix(a: Int, b: Int, side: Int): V3 { val x = nor[b][a]; val y = nor[(b + side + m) % m][a]; return if ((x dot y) > 0.6f) (x + y).norm() else x }
        for (b in 0 until m) { val o = vn
            for (a in r.indices) { p(at(a, b), mix(a, b, -1), col); p(at(a, b + 1), mix(a, b, 1), col) }
            for (a in 0 until r.size - 1) { val x = o + 2 * a; t(x, x + 1, x + 2); t(x + 1, x + 3, x + 2) } }
        for (e in 0..1) {
            val q = if (e == 0) r.first() else r.last()
            var mid = V3(); for (z in q) mid = mid + z * (1f / m)
            for (b in 0 until m) { val a1 = q[b]; val a2 = q[(b + 1) % m]; val x = if (e == 0) a2 else a1; val y = if (e == 0) a1 else a2
                val f = ((x - mid) cross (y - mid)).norm(); t(p(mid, f, col), p(x, f, col), p(y, f, col)) }
        }
        return this
    }
}

object Models {
    private const val WOOD = 0xFF7A4A28.toInt(); private const val DARK = 0xFF23262E.toInt(); private const val WHITE = 0xFFF4F1EA.toInt(); private const val GLASS = 0xFF9ADCF5.toInt()
    private const val RED = 0xFFD8432F.toInt(); private const val GREEN = 0xFF2FA24A.toInt(); private const val GOLD = 0xFFF2B632.toInt(); private const val FIRE = 0xFFFF8A1E.toInt(); private const val CREAM = 0xFFFBEBD2.toInt()
    private fun turnX(d: Float) = Quat.axis(V3(1f, 0f, 0f), d * PI.toFloat() / 180); private fun turnZ(d: Float) = Quat.axis(V3(0f, 0f, 1f), d * PI.toFloat() / 180); private fun turnY(d: Float) = Quat.axis(V3(0f, 1f, 0f), d * PI.toFloat() / 180)
    private val FLAME = listOf(0f to -.5f, .2f to -.4f, .29f to -.2f, .24f to .05f, .1f to .32f, 0f to .5f)

    val house: Mesh by lazy { Parts().apply {
        box(V3(0f, -.2f, 0f), V3(.76f, .58f, .6f), .02f)
        box(V3(0f, -.475f, 0f), V3(.9f, .05f, .76f), .015f, 0xFFB9B2A6.toInt())
        add(Shapes.wedge, V3(0f, .22f, 0f), V3(1f, .3f, .8f), RED)
        box(V3(.24f, .32f, -.12f), V3(.1f, .3f, .1f), .012f, 0xFF9C5B45.toInt())
        box(V3(0f, -.28f, .3f), V3(.17f, .36f, .04f), .012f, WOOD); ball(V3(.055f, -.28f, .325f), .025f, GOLD)
        for (s in intArrayOf(-1, 1)) { box(V3(s * .25f, -.18f, .3f), V3(.18f, .18f, .03f), .01f, WHITE); box(V3(s * .25f, -.18f, .312f), V3(.14f, .14f, .025f), .008f, GLASS)
            box(V3(s * .38f, -.18f, 0f), V3(.03f, .18f, .22f), .01f, WHITE); box(V3(s * .388f, -.18f, 0f), V3(.025f, .14f, .18f), .008f, GLASS) }
    }.mesh() }

    val robot: Mesh by lazy { Parts().apply {
        box(V3(0f, .23f, 0f), V3(.46f, .34f, .36f), .07f)
        box(V3(0f, .235f, .165f), V3(.36f, .2f, .05f), .024f, DARK)
        for (s in intArrayOf(-1, 1)) { ball(V3(s * .085f, .25f, .185f), .075f, 0xFF4FE6FF.toInt()); add(Shapes.cylinder, V3(s * .245f, .23f, 0f), V3(.13f, .05f, .13f), DARK, turnZ(90f))
            box(V3(s * .28f, -.12f, .02f), V3(.1f, .3f, .12f), .045f, 0, turnZ(s * 10f)); ball(V3(s * .315f, -.3f, .04f), .12f, DARK)
            add(Shapes.cylinder, V3(s * .11f, -.38f, 0f), V3(.1f, .14f, .1f), DARK); box(V3(s * .11f, -.455f, .03f), V3(.16f, .09f, .24f), .035f) }
        box(V3(0f, -.13f, 0f), V3(.4f, .36f, .28f), .06f, WHITE)
        box(V3(0f, -.1f, .135f), V3(.2f, .14f, .03f), .013f, DARK); for (k in -1..1) ball(V3(k * .055f, -.1f, .15f), .036f, intArrayOf(RED, GOLD, GREEN)[k + 1])
        add(Shapes.cylinder, V3(0f, .43f, 0f), V3(.025f, .08f, .025f), DARK); ball(V3(0f, .46f, 0f), .07f, RED)
    }.mesh() }

    val mushroom: Mesh by lazy { Parts().apply {
        turned(listOf(0f to -.5f, .17f to -.5f, .2f to -.44f, .15f to -.25f, .13f to 0f, .16f to .12f, 0f to .12f), CREAM)
        turned(listOf(0f to .06f, .3f to .05f, .44f to .0f, .5f to .04f, .47f to .17f, .37f to .33f, .2f to .45f, 0f to .5f))
        for ((a, h, d) in listOf(Triple(20f, .2f, .15f), Triple(95f, .3f, .12f), Triple(160f, .15f, .13f), Triple(230f, .28f, .14f), Triple(300f, .17f, .16f), Triple(265f, .43f, .1f), Triple(60f, .42f, .1f))) {
            val r = when { h < .18f -> .455f; h < .24f -> .43f; h < .32f -> .375f; else -> .21f }; val f = a * PI.toFloat() / 180; val o = V3(cos(f), 0f, -sin(f))
            add(Shapes.sphere, o * r + V3(0f, h, 0f), V3(d, d * .35f, d), WHITE, turnTo((o * (if (h > .4f) .35f else 1f) + V3(0f, if (h > .4f) 1f else .7f, 0f)).norm())) }
    }.mesh() }

    /** Turns "up" to [d]. */
    private fun turnTo(d: V3): Quat { val u = V3(0f, 1f, 0f); val x = u cross d; val l = x.len; return if (l < 1e-4f) Quat.ID else Quat.axis(x * (1f / l), kotlin.math.atan2(l, u dot d)) }

    val cake: Mesh by lazy { Parts().apply {
        turned(listOf(0f to -.5f, .49f to -.5f, .5f to -.485f, .49f to -.47f, 0f to -.47f), 0xFFD9DEE8.toInt())
        turned(listOf(0f to -.47f, .4f to -.47f, .42f to -.45f, .42f to -.2f, .4f to -.17f, 0f to -.17f))
        turned(listOf(0f to -.17f, .26f to -.17f, .28f to -.15f, .28f to .07f, .26f to .1f, 0f to .1f), CREAM)
        for (k in 0 until 14) { val f = k * PI.toFloat() / 7; ball(V3(cos(f) * .4f, -.17f, sin(f) * .4f), .1f, WHITE) }
        for (k in 0 until 10) { val f = k * PI.toFloat() / 5; ball(V3(cos(f) * .26f, .1f, sin(f) * .26f), .085f, if (k % 2 == 0) RED else WHITE) }
        for (k in 0..2) { val f = k * PI.toFloat() * 2 / 3; val x = cos(f) * .11f; val z = sin(f) * .11f
            add(Shapes.cylinder, V3(x, .21f, z), V3(.045f, .24f, .045f), intArrayOf(0xFF4FB6FF.toInt(), 0xFFFF6FB5.toInt(), 0xFF7BE07B.toInt())[k]); turned(FLAME, FIRE, V3(x, .41f, z), .16f, n = 14) }
    }.mesh() }

    val auto: Mesh by lazy { Parts().apply {
        // side view first: an outline that is pushed through the whole width
        add(Shapes.slab(listOf(-.44f to -.34f, .3f to -.34f, .42f to -.3f, .46f to -.2f, .4f to -.06f, .3f to -.06f, .12f to -.2f, -.06f to -.22f, -.12f to -.02f, -.44f to -.02f)), V3(), V3(.62f, 1f, 1f), 0, turnY(-90f))
        add(Shapes.slab(listOf(-.46f to -.02f, -.42f to -.02f, -.4f to .26f, .16f to .26f, .33f to -.06f, .37f to -.06f, .22f to .3f, .16f to .34f, -.36f to .34f, -.44f to .28f)), V3(), V3(.62f, 1f, 1f), GOLD, turnY(-90f))
        box(V3(0f, .1f, -.41f), V3(.6f, .3f, .03f), .01f, GOLD)
        box(V3(0f, .09f, .255f), V3(.52f, .3f, .015f), .006f, GLASS, turnX(-27f))
        box(V3(0f, -.1f, -.22f), V3(.52f, .1f, .24f), .035f, 0xFF5B3A2A.toInt()); box(V3(0f, .04f, -.33f), V3(.52f, .24f, .07f), .03f, 0xFF5B3A2A.toInt())
        ball(V3(0f, -.14f, .445f), .11f, 0xFFFFF6C8.toInt()); for (s in intArrayOf(-1, 1)) { ball(V3(s * .22f, -.17f, .4f), .055f, FIRE); ball(V3(s * .24f, -.12f, -.44f), .06f, RED)
            wheel(V3(s * .27f, -.38f, -.26f), .24f, .09f) }
        box(V3(0f, -.27f, .39f), V3(.16f, .06f, .22f), .025f); wheel(V3(0f, -.38f, .36f), .24f, .08f)
    }.mesh() }

    private fun Parts.wheel(at: V3, d: Float, w: Float) { add(Shapes.cylinder, at, V3(d, w, d), DARK, turnZ(90f)); add(Shapes.cylinder, at, V3(d * .5f, w * 1.15f, d * .5f), 0xFFC9CED8.toInt(), turnZ(90f)) }

    /** Kettuvallam, the house boat of the backwaters. */
    val boat: Mesh by lazy { Parts().apply {
        val n = 18
        skin(List(n + 1) { k -> val t = k / n.toFloat() * 2 - 1; val a = abs(t); val w = max(.004f, .17f * (1 - a * a * a).coerceAtLeast(0f).let { sqrt(it) }); val lift = .3f * a * a * a * a; val y = -.26f + lift
            val d = .13f * (1 - a * a * .75f)
            listOf(V3(t * .5f, y, w), V3(t * .5f, y - d * .7f, w * .8f), V3(t * .5f, y - d, w * .3f), V3(t * .5f, y - d, -w * .3f), V3(t * .5f, y - d * .7f, -w * .8f), V3(t * .5f, y, -w)) })
        box(V3(0f, -.2f, 0f), V3(.56f, .14f, .27f), .02f, 0xFFC79A5B.toInt())
        for (s in intArrayOf(-1, 1)) for (k in -2..2) box(V3(k * .105f, -.19f, s * .134f), V3(.065f, .08f, .015f), .006f, if (k % 2 == 0) DARK else GLASS)
        // the round roof of coir, with ribs
        for (k in 0..6) { val x = -.27f + k * .09f; val r = .165f + .012f * (k % 2)
            skin(listOf(x - .048f, x + .048f).map { e -> List(13) { j -> if (j < 11) { val f = PI.toFloat() * j / 10; V3(e, -.15f + sin(f) * r * 1.15f, cos(f) * r) } else V3(e, -.165f, if (j == 11) -r else r) } }.map { it.reversed() }, if (k % 2 == 0) 0xFFA97B45.toInt() else 0xFF8E6436.toInt()) }
        turned(listOf(0f to -.5f, .5f to -.5f, .35f to -.1f, .12f to .2f, 0f to .5f), GOLD, V3(-.474f, .09f, 0f), .05f, n = 12); turned(listOf(0f to -.5f, .5f to -.5f, .35f to -.1f, .12f to .2f, 0f to .5f), GOLD, V3(.474f, .09f, 0f), .05f, n = 12)
    }.mesh() }

    val palm: Mesh by lazy { Parts().apply {
        // trunk: bends a little and gets thinner
        fun mid(t: Float) = V3(-.16f + .2f * t * t, -.46f + .72f * t, 0f)
        skin(List(15) { k -> val t = k / 14f; val r = .052f * (1 - .45f * t) * (if (k % 2 == 0) 1.08f else .95f) + (if (k == 0) .018f else 0f); val c = mid(t); List(10) { j -> val f = j * PI.toFloat() / 5; c + V3(cos(f) * r, 0f, -sin(f) * r) } }, 0xFF9A7348.toInt())
        turned(listOf(0f to -.5f, .5f to -.5f, .42f to -.2f, .22f to .2f, 0f to .3f), 0xFFD9B36C.toInt(), V3(-.15f, -.342f, 0f), .312f)
        val top = mid(1f)
        for (k in 0..8) { val f = k * PI.toFloat() * 2 / 9 + .2f; val o = V3(cos(f), 0f, -sin(f)); val sd = V3(sin(f), 0f, cos(f)); val up = .15f + .07f * (k % 3); val len = .4f + .03f * (k % 2)
            skin(List(9) { j -> val t = j / 8f; val c = top + o * (len * t) + V3(0f, up * 4 * t * (1 - t) * .8f - .2f * t * t, 0f); val w = max(.004f, .062f * sin(PI.toFloat() * (.12f + .88f * t)).coerceAtLeast(0f)); val h = max(.003f, w * .16f); val dr = w * .5f
                listOf(c + sd * w - V3(0f, dr, 0f), c + V3(0f, h, 0f), c - sd * w - V3(0f, dr, 0f), c - V3(0f, h, 0f)) }, if (k % 2 == 0) 0 else 0xFF1E7F3A.toInt()) }
        for (k in 0..3) { val f = k * PI.toFloat() / 2 + .5f; ball(top + V3(cos(f) * .055f, -.045f, sin(f) * .055f), .085f, if (k % 2 == 0) 0xFF7FA83A.toInt() else 0xFFC98E3A.toInt()) }
    }.mesh() }

    /** Nilavilakku, the brass lamp. */
    val lamp: Mesh by lazy { Parts().apply {
        turned(listOf(0f to -.5f, .27f to -.5f, .28f to -.47f, .25f to -.44f, .13f to -.41f, .06f to -.36f, .045f to -.3f, .075f to -.27f, .075f to -.25f, .04f to -.22f, .033f to -.08f, .065f to -.05f, .065f to -.03f, .035f to 0f, .033f to .09f, .07f to .13f, .2f to .17f, .235f to .215f, .22f to .215f, .1f to .185f, .035f to .19f, .03f to .28f, .055f to .3f, .055f to .315f, .025f to .34f, .035f to .39f, .02f to .43f, .008f to .47f, 0f to .5f), 0, n = 32)
        for (k in 0..4) { val f = (k * 72f + 90f) * PI.toFloat() / 180; val o = V3(cos(f), 0f, sin(f)); ball(o * .2f + V3(0f, .22f, 0f), .035f, WHITE); turned(FLAME, FIRE, o * .215f + V3(0f, .285f, 0f), .13f, n = 14); turned(FLAME, 0xFFFFE27A.toInt(), o * .245f + V3(0f, .27f, 0f), .065f, n = 10) }
    }.mesh() }

    val car: Mesh by lazy { Parts().apply {
        box(V3(0f, -.13f, 0f), V3(.5f, .19f, .98f), .07f); box(V3(0f, -.06f, -.07f), V3(.47f, .12f, .74f), .055f)
        box(V3(0f, .04f, -.09f), V3(.42f, .24f, .5f), .08f, GLASS); box(V3(0f, .14f, -.09f), V3(.39f, .06f, .4f), .028f)
        for (s in intArrayOf(-1, 1)) { box(V3(s * .195f, .04f, -.09f), V3(.04f, .2f, .035f), .012f); ball(V3(s * .165f, -.11f, .465f), .068f, 0xFFFFF6C8.toInt()); box(V3(s * .17f, -.1f, -.478f), V3(.1f, .05f, .03f), .012f, RED); box(V3(s * .255f, -.02f, .17f), V3(.06f, .05f, .05f), .02f)
            for (z in floatArrayOf(-.28f, .29f)) wheel(V3(s * .22f, -.22f, z), .22f, .1f) }
        box(V3(0f, -.18f, .478f), V3(.3f, .05f, .03f), .012f, DARK); box(V3(0f, -.11f, .482f), V3(.16f, .045f, .02f), .008f, 0xFFC9CED8.toInt())
    }.mesh() }

    val balloon: Mesh by lazy { Parts().apply {
        turned(listOf(0f to -.5f, .06f to -.47f, .05f to -.43f, .16f to -.33f, .29f to -.16f, .37f to .03f, .39f to .17f, .355f to .32f, .25f to .44f, .12f to .49f, 0f to .5f), n = 22)
    }.mesh() }
    val string: Mesh by lazy { Shapes.tube(List(9) { V3(.035f * sin(it * .9f), -.5f + it / 8f, .02f * cos(it * 1.1f)) }, .004f) }
    val bomb: Mesh by lazy { Parts().apply { ball(V3(0f, -.06f, 0f), .8f, DARK); add(Shapes.cylinder, V3(0f, .36f, 0f), V3(.22f, .1f, .22f), 0xFF5A5F6B.toInt()); add(Shapes.tube(List(6) { V3(.03f * it * it * .25f, it * .02f, 0f) }, .015f), V3(0f, .4f, 0f), V3(1f, 1f, 1f), CREAM); turned(FLAME, FIRE, V3(.19f, .55f, 0f), .16f, n = 12)
        for (s in intArrayOf(-1, 1)) box(V3(s * .12f, .02f, .355f), V3(.13f, .04f, .03f), .012f, RED, turnZ(-s * 24f)) }.mesh() }

    /** The colour that looks right when the user has not picked one for this model. */
    fun usual(s: Shape): Int? = when (s) {
        Shape.STAR -> 0xFFFFD23F.toInt(); Shape.HEART -> 0xFFFF4D6A.toInt(); Shape.GEM -> 0xFF38E1FF.toInt(); Shape.VASE -> 0xFFD9774A.toInt(); Shape.TREE -> 0xFF2A9A50.toInt(); Shape.ROCKET -> 0xFFF2F5FA.toInt(); Shape.HOUSE -> 0xFFF3E4C4.toInt()
        Shape.ROBOT -> 0xFF3D7CFF.toInt(); Shape.MUSHROOM -> 0xFFE0382E.toInt(); Shape.CAKE -> 0xFFFF8CC0.toInt(); Shape.CAR -> 0xFFFF4D4D.toInt(); Shape.AUTO -> 0xFF2A2D35.toInt(); Shape.BOAT -> 0xFF6A3E22.toInt(); Shape.PALM -> 0xFF35A84F.toInt(); Shape.LAMP -> 0xFFF2B632.toInt()
        else -> null
    }
}
