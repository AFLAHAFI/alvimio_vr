package com.alvimio.vision

import com.alvimio.vision.SimHand.Pose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays made-up hands, with camera delay and shaking, through the real hand control. */
class GestureTest {
    private class W(id: String, w: Float, pw: Int, ph: Int, val kb: Boolean = false) : Win(id, id, w, pw, ph) {
        val log = ArrayList<String>()
        var drags = 0
        val at = ArrayList<Pair<Float, Float>>()
        override val poke get() = kb
        override val twoHand get() = !kb
        override val holdToGrab get() = !kb
        override fun press(pid: Int, px: Float, py: Float) { log.add("press"); at.add(px to py) }
        override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) { log.add(if (cancel) "cancel" else "release") }
        override fun drag(pid: Int, px: Float, py: Float) { drags++ }
    }

    private class Sim : Host {
        override val eye = Eye().apply { aspect = 20f / 9; M4.perspective(proj, 0.62f, 0.279f, Eye.NEAR, Eye.FAR); update() }
        override val wins = ArrayList<Win>()
        override val front = ArrayList<Win>()
        override val only = false
        val ev = ArrayList<String>()
        val studio = Studio({ eye }, {})
        override val air: AirTool get() = studio
        override fun haptic(ms: Long) {}
        override fun click() {}
        override fun focus(w: Win) {}
        override fun palmMenu(at: V3, pid: Int) { ev.add("menu") }
        override fun palmFollow(at: V3, pid: Int) {}
        override fun fist() { ev.add("fist") }
        override fun victory() { ev.add("victory") }

        val set = HandSet()
        val ia = Interaction(this)
        private val sh = arrayOf(SimHand(3).also { it.noise = 0.02f }, SimHand(9).also { it.noise = 0.02f })
        val at = arrayOf(floatArrayOf(0f, 0f, .45f), floatArrayOf(0f, 0f, .45f))
        val pose = arrayOf<Pose?>(Pose.RELAX, null)
        private var t = 1f
        private var n = 0
        private val q = ArrayDeque<Pair<Long, List<RawHand>>>()

        fun run(sec: Float, f: (Float) -> Unit = {}) {
            val c = (sec * 60).toInt()
            for (i in 0 until c) {
                f((i + 1f) / c)
                val ns = (t * 1e9).toLong()
                for (k in 0..1) pose[k]?.let { sh[k].pose(it, .35f) }
                if (n % 2 == 0) q.add(ns to (0..1).filter { pose[it] != null }.map { sh[it].raw(at[it][0], at[it][1], at[it][2], eye, 9) })
                if (q.isNotEmpty() && ns - q.first().first >= 45_000_000L) q.removeFirst().let { set.feed(it.second, it.first, eye) }
                set.predict(ns)
                ia.update(1f / 60, ns, set.hands)
                for (w in wins) w.step(1f / 60, eye.pos)
                t += 1f / 60; n++
            }
        }
    }

    private fun sim(f: Sim.(W) -> Unit) { val s = Sim(); val w = W("web", .8f, 1280, 760); w.place(V3(0f, 0f, -1.3f), s.eye.pos, true); s.wins.add(w); s.f(w) }

    @Test fun pinchClicks() = sim { w -> run(.6f); pose[0] = Pose.PINCH; run(.2f); pose[0] = Pose.RELAX; run(.4f); assertEquals(listOf("press", "release"), w.log); assertEquals(0, w.drags) }

    @Test fun pinchAndMoveScrolls() = sim { w -> run(.6f); pose[0] = Pose.PINCH; run(.15f); run(.4f) { at[0][1] = .5f * it }; pose[0] = Pose.RELAX; run(.3f); assertTrue(w.drags > 5); assertEquals(-1.3f, w.pos.z, 0.01f) }

    @Test fun holdGrabsAndMoves() = sim { w ->
        run(.4f); pose[0] = Pose.PINCH; run(.9f); run(.5f) { at[0][0] = .4f * it }; run(.3f)
        assertTrue(w.pos.x > .2f)
        val z = w.pos.z; run(.5f) { at[0][2] = .45f + .12f * it }; run(.3f); assertTrue("hand out moves it away", w.pos.z < z - .3f)
        run(.5f) { at[0][2] = .57f - .2f * it }; run(.3f); assertTrue("hand in brings it closer", w.pos.z > z)
    }

    @Test fun cornerResizesAndOppositeCornerStays() = sim { w ->
        val c = eye.project(V3(.415f, -w.outBot - .015f, -1.3f))!!
        at[0][0] = c[0]; at[0][1] = c[1]; run(.6f)
        val p = ia.pointers[0]; at[0][0] += c[0] - p.nx; at[0][1] += c[1] - p.ny; run(.6f)
        assertEquals(Zone.RESIZE, p.hit?.zone)
        pose[0] = Pose.PINCH; run(.2f); val x = at[0][0]; val y = at[0][1]
        run(.5f) { at[0][0] = x + .25f * it; at[0][1] = y - .25f * it }; run(.3f)
        assertTrue(w.w > .95f)
        val tl = w.pos + w.b.off(-w.w / 2, w.h / 2)
        assertEquals(-.4f, tl.x, .02f); assertEquals(.2375f, tl.y, .02f)
    }

    @Test fun openPalmPushes() = sim { w -> ia.pushOn = true; pose[0] = Pose.OPEN; run(.3f); run(.35f) { at[0][2] = .4f + .18f * it }; pose[0] = Pose.RELAX; run(1f); assertTrue("now at ${w.pos}", w.pos.z < -1.5f); assertTrue(ev.isEmpty()) }

    @Test fun openPalmDoesNotMoveWindowsUnlessSwitchedOn() = sim { w -> pose[0] = Pose.OPEN; run(.3f); run(.35f) { at[0][2] = .4f + .18f * it }; run(1.6f); pose[0] = Pose.RELAX; run(1f); assertEquals(0f, (w.pos - V3(0f, 0f, -1.3f)).len, 1e-4f) }

    @Test fun aWindowStaysWhereItIsLetGo() = sim { w ->
        run(.4f); pose[0] = Pose.PINCH; run(.9f); run(.5f) { at[0][0] = .4f * it }; run(.4f); val p = w.pos.copy()
        pose[0] = Pose.RELAX; run(1f); assertTrue("slipped ${(w.pos - p).len} m", (w.pos - p).len < .02f)
    }

    @Test fun stillPalmOpensMenuAndDoesNotPush() = sim { w -> pose[0] = Pose.OPEN; run(1.6f); assertEquals(listOf("menu"), ev); assertEquals(-1.3f, w.pos.z, .02f) }

    @Test fun twoHandsResize() = sim { w ->
        at[0][0] = -.25f; at[1][0] = .25f; pose[1] = Pose.RELAX; run(.6f); pose[0] = Pose.PINCH; run(.2f); pose[1] = Pose.PINCH; run(.3f)
        run(.5f) { at[0][0] = -.25f - .2f * it; at[1][0] = .25f + .2f * it }; run(.3f); assertTrue(w.w > 1.2f)
        run(.5f) { at[0][0] = -.45f + .3f * it; at[1][0] = .45f - .3f * it }; run(.3f); assertTrue(w.w < .6f)
        assertEquals("the first press was cancelled", "cancel", w.log.last())
    }

    @Test fun bendingTheFingerTypesOnceAndOnTheRightKey() = sim { _ ->
        val k = W("kb", .62f, 1500, 640, true); k.place(V3(0f, -.12f, -.62f), eye.pos, true); wins.add(k)
        pose[0] = Pose.POINT; at[0][1] = -1.05f; run(.4f)
        val x = ia.pointers[0].hit!!.px; val y = ia.pointers[0].hit!!.py
        repeat(4) { pose[0] = Pose.BEND; run(.15f); pose[0] = Pose.POINT; run(.3f) }
        assertEquals(4, k.log.count { it == "press" })
        for ((px, py) in k.at) assertTrue("pressed $px $py, pointed at $x $y", kotlin.math.abs(px - x) < 45 && kotlin.math.abs(py - y) < 45)
        run(.4f); k.log.clear(); run(3f) { at[0][0] = .3f * it }; assertEquals("moving is not typing", 0, k.log.size)
    }

    @Test fun quickSmallPinchesAllCount() = sim { w ->
        run(.5f); repeat(8) { pose[0] = Pose.PINCH; run(.13f); pose[0] = Pose.HALF; run(.17f) }
        assertEquals(8, w.log.count { it == "press" }); assertEquals(0, w.drags)
    }

    @Test fun fastTypingWithPinchesLosesNoKey() = sim { _ ->
        val k = W("kb", .62f, 1500, 640, true); k.place(V3(0f, -.12f, -.62f), eye.pos, true); wins.add(k); at[0][1] = -1.05f
        run(.5f); repeat(8) { pose[0] = Pose.PINCH; run(.13f); pose[0] = Pose.HALF; run(.17f) }
        assertEquals(8, k.log.count { it == "press" }); assertEquals(0, k.log.count { it == "cancel" })
    }

    @Test fun aHeldWindowSurvivesAShortMistakeOfTheHandAi() = sim { w ->
        run(.4f); pose[0] = Pose.PINCH; run(1f); run(.3f) { at[0][0] = .2f * it }
        pose[0] = Pose.HALF; run(.12f); pose[0] = Pose.PINCH; run(.3f) { at[0][0] = .2f + .2f * it }; run(.3f)
        assertEquals(Mode.MOVE, ia.pointers[0].mode); assertTrue(w.pos.x > .2f)
    }

    @Test fun pointAndHoldClicksOnce() = sim { w -> pose[0] = Pose.POINT; at[0][1] = -.6f; run(3f); assertEquals(listOf("press", "release"), w.log) }

    @Test fun relaxedHandDoesNothing() = sim { w ->
        run(8f) { at[0][0] = .4f * kotlin.math.sin(it * 20); at[0][1] = .3f * kotlin.math.cos(it * 13); at[0][2] = .45f + .05f * kotlin.math.sin(it * 9) }
        assertTrue(w.log.isEmpty()); assertTrue(ev.isEmpty()); assertEquals(-1.3f, w.pos.z, .001f)
    }

    @Test fun airPinchMakesACube() = sim { w ->
        wins.clear(); studio.active = true; studio.tool = Tool.CUBE
        run(.4f); pose[0] = Pose.PINCH; run(.2f); run(.5f) { at[0][0] = .3f * it; at[0][1] = -.4f * it }; pose[0] = Pose.RELAX; run(.3f)
        assertEquals(1, studio.objs.size); assertTrue(studio.objs[0].s.x > .05f)
    }
}
