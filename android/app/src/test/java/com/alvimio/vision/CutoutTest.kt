package com.alvimio.vision

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.min

/** Cuts a painted hand out of a painted room and compares the edge with the true one. */
class CutoutTest {
    private val W = 640; private val H = 480
    private val hand = SimHand().run { val e = Eye().apply { aspect = 4f / 3; M4.perspective(proj, .62f, .465f, Eye.NEAR, Eye.FAR); update() }; pose(SimHand.Pose.OPEN); raw(.05f, -.05f, .42f, e) }
    private val xy = FloatArray(42) { if (it % 2 == 0) (hand.nx[it / 2] + 1) / 2 else (1 - hand.ny[it / 2]) / 2 }
    private val palm = Cutout.palm(xy, hand.world, W, H)
    private val wide = mapOf(1 to .16f, 2 to .135f, 3 to .105f)

    /** How far inside the painted hand a pixel is, in finger widths. */
    private fun inside(x: Int, y: Int, grow: Float): Boolean { val b = Hand.BONES
        for (i in b.indices step 2) { val r = (if (i / 2 >= Hand.PALM_FROM || i == 0) .2f else if (i / 2 < 4) wide[i / 2] ?: .16f else .1f) * palm * grow
            val ax = xy[2 * b[i]] * W; val ay = xy[2 * b[i] + 1] * H; val bx = xy[2 * b[i + 1]] * W; val by = xy[2 * b[i + 1] + 1] * H
            val t = (((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / ((bx - ax) * (bx - ax) + (by - ay) * (by - ay))).coerceIn(0f, 1f)
            if (hypot(x - ax - t * (bx - ax), y - ay - t * (by - ay)) < r) return true }
        return false }

    private fun run(skin: Int, room: (Int, Int) -> Int): FloatArray {
        val pic = IntArray(W * H) { val x = it % W; val y = it / W; val c = if (inside(x, y, 1f)) skin else room(x, y); -0x1000000 or (c and 255 shl 16) or (c and 0xFF00) or (c shr 16 and 255) }
        val c = Cutout().make(pic, W, H, xy, palm, Cut())!!
        val a = FloatArray(W * H)
        for (y in 0 until c.h) for (x in 0 until c.w) { // what the GPU does
            val gx = (x + .5f) / c.cell - .5f; val gy = (y + .5f) / c.cell - .5f
            val x0 = gx.toInt().coerceIn(0, c.gw - 1); val y0 = gy.toInt().coerceIn(0, c.gh - 1); val x1 = min(x0 + 1, c.gw - 1); val y1 = min(y0 + 1, c.gh - 1); val fx = (gx - x0).coerceIn(0f, 1f); val fy = (gy - y0).coerceIn(0f, 1f)
            fun e(k: Int) = (c.edge.get((y0 * c.gw + x0) * 4 + k) * (1 - fx) + c.edge.get((y0 * c.gw + x1) * 4 + k) * fx) * (1 - fy) + (c.edge.get((y1 * c.gw + x0) * 4 + k) * (1 - fx) + c.edge.get((y1 * c.gw + x1) * 4 + k) * fx) * fy
            val v = pic[(c.y + y) * W + c.x + x]
            val t = ((e(0) * (v and 255) / 255f + e(1) * (v shr 8 and 255) / 255f + e(2) * (v shr 16 and 255) / 255f + e(3) - .32f) / .4f).coerceIn(0f, 1f)
            a[(c.y + y) * W + c.x + x] = t * t * (3 - 2 * t)
        }
        return a
    }

    private fun check(name: String, a: FloatArray, halo: Float, holes: Float) {
        var inA = 0f; var inN = 0; var outA = 0f
        val low = ((xy[1] - .02f) * H).toInt() // above the wrist: below it the arm may be cut out as well
        for (y in 0 until low) for (x in 0 until W) if (inside(x, y, .8f)) { inN++; inA += a[y * W + x] } else if (!inside(x, y, 1.25f)) outA += a[y * W + x]
        assertTrue("$name: hand only ${inA / inN}", inA / inN > 1 - holes); assertTrue("$name: room around the hand ${outA / inN}", outA / inN < halo)
    }

    @Test fun darkSkinBrightWall() = check("wall", run(0x8A5A44) { x, y -> val v = 200 + x * 20 / W; v * 0x10101 }, .02f, .03f)
    @Test fun roomWithManyColours() = check("room", run(0xC08A6A) { x, y -> if ((x / 40 + y / 40) % 3 == 0) 0x2D4F6E else if ((x / 40 + y / 40) % 3 == 1) 0x6E7466 else 0x24262B }, .03f, .05f)
    @Test fun roomWithTheColourOfTheSkin() = check("same colour", run(0xC29A7C) { _, _ -> 0xC8A488 }, .08f, .12f)
}
