package com.alvimio.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BalloonTest {
    private val eye = Eye().apply { update() }

    /** Plays a whole game. [aim] gives the finger tips for the balloons that are there now. */
    private fun play(seed: Long, aim: (Balloons) -> List<Float>): Balloons { val g = Balloons(seed); g.start(eye.pos, 0f); var n = 0
        while (g.running && n++ < 5000) g.step(1f / 30, eye, aim(g)); return g }
    private fun tip(o: Balloons.One) = eye.project(o.pos)!!.let { listOf(it[0], it[1]) }

    @Test fun aGameLastsOneMinuteAndNothingPopsByItself() { val g = Balloons(1); g.start(eye.pos, 0f); var n = 0; while (g.running && n < 5000) { g.step(1f / 30, eye, emptyList()); n++ }
        assertEquals(1800f, n.toFloat(), 3f); assertEquals(0, g.score); assertEquals(0, g.list.size) }

    @Test fun poppingEverythingButBombsScores() { for (s in 1L..5L) { val g = play(s) { b -> b.list.firstOrNull { it.kind != Balloons.Kind.BOMB && it.age > .5f }?.let(::tip) ?: emptyList() }
        assertTrue("popped ${g.popped}", g.popped > 45); assertTrue(g.score > g.popped) } }

    @Test fun bombsTakePointsButNeverBelowZero() { val g = play(3) { b -> b.list.firstOrNull { it.kind == Balloons.Kind.BOMB && it.age > .5f }?.let(::tip) ?: (if (b.popped < 3) b.list.firstOrNull { it.age > .5f }?.let(::tip) else null) ?: emptyList() }
        assertTrue(g.score in 0..12) }

    @Test fun balloonsStayInReach() { val g = Balloons(8); g.start(eye.pos, 0f); repeat(1700) { g.step(1f / 30, eye, emptyList()); for (o in g.list) { val d = (o.pos - eye.pos).len; assertTrue("$d", d in .7f..1.9f); assertTrue(o.pos.z < 0f) }; assertTrue(g.list.size <= 9) } }
}
