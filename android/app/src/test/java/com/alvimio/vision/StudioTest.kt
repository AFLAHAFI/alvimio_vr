package com.alvimio.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StudioTest {
    private val eye = Eye().apply { update() }
    private fun make(): Studio { val s = Studio({ eye }, {}); s.active = true
        for ((i, t) in listOf(Tool.CUBE, Tool.SPHERE, Tool.CYLINDER, Tool.CONE, Tool.RING, Tool.PEN).withIndex()) {
            s.tool = t; val a = V3(-1f + i * .4f, 0f, -1f); s.press(0, a, V3(), a)
            for (k in 1..10) s.move(0, a + V3(.02f * k, .02f * k, 0f)); s.release(0) }
        return s }

    @Test fun shapesSaveAndLoad() { val s = make(); assertEquals(6, s.objs.size); assertEquals(.2f, s.objs[0].s.x, .001f)
        val t = Studio({ eye }, {}); t.load(s.save()); assertEquals(6, t.objs.size); assertEquals(s.objs[5].pts!!.size, t.objs[5].pts!!.size) }

    @Test fun undoBringsBack() { val s = make(); s.clear(); assertEquals(0, s.objs.size); s.undo(); assertEquals(6, s.objs.size) }

    /** Every edge must be shared by exactly two triangles, or a 3D printer cannot use the model. */
    @Test fun stlIsClosed() { val b = ByteBuffer.wrap(StudioExport.stl(make().objs)).order(ByteOrder.LITTLE_ENDIAN); b.position(80); val n = b.int
        val edges = HashMap<String, Int>()
        repeat(n) { b.position(b.position() + 12); val p = List(3) { "%.3f %.3f %.3f".format(b.float + 0f, b.float + 0f, b.float + 0f).replace("-0.000", "0.000") }; b.short
            for (i in 0..2) { val e = listOf(p[i], p[(i + 1) % 3]).sorted().joinToString("|"); edges[e] = (edges[e] ?: 0) + 1 } }
        assertTrue("open edges: ${edges.count { it.value % 2 != 0 }}", edges.values.all { it % 2 == 0 }) }

    @Test fun glbHeader() { val d = StudioExport.glb(make().objs); val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN); assertEquals(0x46546C67, b.int); assertEquals(2, b.int); assertEquals(d.size, b.int) }

    @Test fun swipeFindsWords() { val w = Words(File("src/main/assets/words.txt").readLines()); val kx = FloatArray(26); val ky = FloatArray(26)
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { r, s -> s.forEachIndexed { i, c -> kx[c - 'a'] = (i + .5f + floatArrayOf(0f, .5f, 1.5f)[r]) * 150; ky[c - 'a'] = r * 136f } }
        for (t in listOf("hello", "world", "kerala", "phone", "video", "thanks")) { val x = t.map { kx[it - 'a'] + 18 }.toFloatArray(); val y = t.map { ky[it - 'a'] - 15 }.toFloatArray()
            assertEquals(t, w.swipe(x, y, t.length, kx, ky, 150f).first()) }
        assertTrue("video" in w.complete("vid")) }

    /** Every edge of a closed model is used once in each direction, and every triangle faces outward. */
    @Test fun readyMadeModelsAreClosed() {
        for (sh in Shape.values()) {
            val m = Shapes.of(sh); val edges = HashMap<String, Int>(); var vol = 0f; var wrong = 0
            fun at(i: Int) = V3(m.v[i * 6], m.v[i * 6 + 1], m.v[i * 6 + 2])
            fun key(p: V3) = "%.4f,%.4f,%.4f".format(p.x + 0f, p.y + 0f, p.z + 0f).replace("-0.0000", "0.0000")
            for (t in m.i.indices step 3) {
                val q = List(3) { at(m.i[t + it].toInt() and 0xFFFF) }
                vol += (q[0] dot (q[1] cross q[2])) / 6
                val n = (q[1] - q[0]) cross (q[2] - q[0]); val k = (m.i[t].toInt() and 0xFFFF) * 6
                if ((n dot V3(m.v[k + 3], m.v[k + 4], m.v[k + 5])) < -1e-7f) wrong++
                for (e in 0..2) { val a = key(q[e]); val b = key(q[(e + 1) % 3]); edges.merge("$a>$b", 1, Int::plus); edges.merge("$b>$a", -1, Int::plus) }
            }
            assertTrue("$sh open edges: ${edges.count { it.value != 0 }}", edges.values.all { it == 0 })
            assertTrue("$sh volume $vol", vol > 0.01f); assertTrue("$sh wrong normals $wrong", wrong == 0)
            for (c in 0..2) for (i in m.v.indices step 6) assertTrue("$sh outside its box", kotlin.math.abs(m.v[i + c]) <= 0.501f)
        }
    }

    @Test fun paceGivesUpPixelsSlowlyAndNeverBelow720Lines() {
        val p = Pace()
        fun n(k: Int, fps: Int, t: Int) = List(k) { p.judge(fps, t, false, false) }
        assertTrue(Pace.Act.HALF_RATE in n(2, 40, 60))
        assertTrue(n(20, 30, 30).none { it == Pace.Act.LESS_PIXELS })
        assertTrue(p.level == 0)
        assertTrue(Pace.Act.LITE in n(12, 15, 30)); assertTrue(p.level == Pace.LAST)
        assertTrue(1080 * Pace.scale(3, 1080) > 719f); assertTrue(Pace.scale(3, 720) == 1f)
    }
}
