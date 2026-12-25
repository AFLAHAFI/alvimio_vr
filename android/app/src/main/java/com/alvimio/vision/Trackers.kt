package com.alvimio.vision

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.Anchor
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Gives the camera picture and tells where the phone is. */
abstract class Tracker(protected val head: HeadTracker) {
    /** What happened while you walked, for the report. */
    val log = WalkLog()
    /** Screen (-1..1) to camera texture. */
    val a0 = floatArrayOf(.5f, 0f, .5f); val a1 = floatArrayOf(0f, .5f, .5f)
    /** Camera picture (0..1) to screen (-1..1). */
    val i0 = floatArrayOf(2f, 0f, -1f); val i1 = floatArrayOf(0f, -2f, 1f)
    val texM = FloatArray(16).also { M4.id(it) }
    var haveImage = false
        protected set
    var where = ""
        protected set

    abstract fun bind()
    abstract fun resize(w: Int, h: Int, rotation: Int)
    /** Draw the windows for the moment when the camera picture was taken, so that they stick to it. */
    @Volatile var sync = true
    /** GL thread, every frame. */
    abstract fun frame(eye: Eye, engine: HandEngine, now: Long)
    open fun free() {}
    /** For the report. */
    open fun about() = ""
    /** What the app knows of the room, x y z of each mark in the coordinates of [Eye.at], or null without a map. */
    @Volatile var marks: FloatArray? = null; protected set
    /** The room is being learnt: look more often. */
    @Volatile var scanning = false
    /** The last picture was good for learning: calm, and the place is sure. */
    @Volatile var learning = false; protected set
    open fun forgetRoom() {}
    /** The map as bytes, or null when there is none worth keeping. Any thread. */
    open fun saveRoom(done: (ByteArray?) -> Unit) = done(null)
    /** A map of the last time. When the room is recognised, [found] gets how the old coordinates turn and move into ours. GL thread. */
    open fun knowRoom(b: ByteArray, found: (Float, V3) -> Unit) {}
    /** Sitting: the place does not matter, the hands do. */
    open fun sit(on: Boolean) {}
    /** What to tell somebody whose windows cannot stay in place right now, or null. */
    open val hint: String? get() = null

    private val rm = FloatArray(9)
    protected var rotation = Surface.ROTATION_90

    /** Where the phone looks according to the motion sensors, in a y-up world. */
    protected fun gyro(): Quat? { if (!head.ready) return null; head.matrix(rm); return upright(rm) }

    /** The same, [ageNs] ago. Any thread. */
    protected fun gyroAgo(ageNs: Long): Quat? { if (!head.ready) return null; val m = FloatArray(9); head.matrixAgo(m, ageNs); return upright(m) }

    private fun upright(rm: FloatArray): Quat {
        val ux: Float; val uy: Float
        when (rotation) {
            Surface.ROTATION_90 -> { ux = 1f; uy = 0f }
            Surface.ROTATION_270 -> { ux = -1f; uy = 0f }
            Surface.ROTATION_180 -> { ux = 0f; uy = -1f }
            else -> { ux = 0f; uy = 1f }
        }
        fun w(x: Float, y: Float, z: Float): V3 {
            val e = rm[0] * x + rm[1] * y + rm[2] * z; val n = rm[3] * x + rm[4] * y + rm[5] * z; val u = rm[6] * x + rm[7] * y + rm[8] * z
            return V3(e, u, -n)
        }
        val up = w(ux, uy, 0f); val back = w(0f, 0f, 1f)
        return Quat.fromBasis(up cross back, up, back)
    }

    protected val walk = Walk(head.steps)
    protected fun yaw(q: Quat): Float { val f = q.rot(V3(0f, 0f, -1f)); return kotlin.math.atan2(-f.x, -f.z) }

    protected fun box(xy: FloatArray): FloatArray {
        val b = floatArrayOf(1f, 1f, 0f, 0f); var i = 0
        while (i + 1 < xy.size) { b[0] = minOf(b[0], xy[i]); b[1] = minOf(b[1], xy[i + 1]); b[2] = maxOf(b[2], xy[i]); b[3] = maxOf(b[3], xy[i + 1]); i += 2 }
        val e = 0.12f * maxOf(b[2] - b[0], b[3] - b[1]); b[0] -= e; b[1] -= e; b[2] += e; b[3] += e
        return b
    }

    /** Two areas of the picture (0..1) that do not belong to the room: the hand, and the arm behind it. */
    protected fun roomless(xy: FloatArray): List<FloatArray> {
        val b = box(xy)
        val dx = xy[0] - xy[18]; val dy = xy[1] - xy[19]; val r = 0.35f * maxOf(b[2] - b[0], b[3] - b[1]) // from the middle knuckle to the wrist, and on
        val ex = xy[0] + dx * 2f; val ey = xy[1] + dy * 2f
        return listOf(b, floatArrayOf(minOf(xy[0], ex) - r, minOf(xy[1], ey) - r, maxOf(xy[0], ex) + r, maxOf(xy[1], ey) + r))
    }

    protected fun degrees(sensor: Int): Int {
        val d = when (rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        return (sensor - d + 360) % 360
    }
}

fun backCamera(ctx: Context): CameraCharacteristics? = try {
    val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    cm.cameraIdList.map { cm.getCameraCharacteristics(it) }.firstOrNull { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
} catch (_: Exception) { null }

/** Google ARCore: knows position and rotation, so windows stay put when you walk. [Place] and [Still] catch its mistakes. */
class ArTracker(ctx: Context, head: HeadTracker, val session: Session) : Tracker(head) {
    private val tex = newOes()
    private val sensor = backCamera(ctx)?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private var stamp = 0L
    private var atlas = Atlas()
    private var old: Atlas? = null; private var oldFound: ((Float, V3) -> Unit)? = null; private var oldFrom = 0L; private var oldFix: Memo? = null
    private class Memo(val yaw: Float, val by: V3)
    @Volatile private var usable = false // the map can judge ARCore
    private var goodNs = 0L
    private var cloudMost = 0; private var cloudLast = 0; private var learnt = 0; private var lookedNs = 0L
    private var backPicture = Quat.ID // from the direction on the screen to the direction of the camera picture
    private var memNs = 0L
    private var gyroBefore: Quat? = null; private var gyroNs = 0L; private var fast = 0f
    @Volatile private var answer: Answer? = null
    private class Answer(val fix: Atlas.Fix, val p: V3, val q: Quat, val version: Int)
    // how you walked in the last second: for the length of your steps, and for the direction when ARCore is lost
    private var wayP = V3(); private var wayNs = 0L; private var wayV = V3(); private var wayLen = 0f; private var waySteps = 0f
    private val place = Place()
    private val still = Still()
    private var fresh = true
    private var known = false // a place was found at least once
    private var marker: Anchor? = null
    private var markNs = 0L
    private var lookNs = 0L
    private var lostNs = 0L
    private var losses = 0
    private var why = TrackingFailureReason.NONE
    private val m = FloatArray(16)

    private val ex = Executors.newSingleThreadExecutor { r -> Thread(r, "still").apply { priority = Thread.NORM_PRIORITY - 1 } }
    @Volatile private var busy = false
    private var yBuf = ByteArray(0)
    @Volatile private var cost = 0f

    init { session.setCameraTextureName(tex); where = "AR" }

    override fun bind() {
        android.opengl.GLES30.glActiveTexture(android.opengl.GLES30.GL_TEXTURE0)
        android.opengl.GLES30.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
    }

    override fun resize(w: Int, h: Int, rotation: Int) { this.rotation = rotation; session.setDisplayGeometry(rotation, w, h); fresh = true }

    override fun frame(eye: Eye, engine: HandEngine, now: Long) {
        val f = try { session.update() } catch (e: Exception) { Log.w("ArTracker", "update: ${e.message}"); return }
        if (f.timestamp == 0L) return
        val isNew = f.timestamp != stamp
        stamp = f.timestamp
        haveImage = true
        if (fresh || f.hasDisplayGeometryChanged()) {
            fresh = false
            val i = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f); val o = FloatArray(6)
            f.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, i, Coordinates2d.TEXTURE_NORMALIZED, o)
            a0[0] = o[2] - o[0]; a0[1] = o[4] - o[0]; a0[2] = o[0]; a1[0] = o[3] - o[1]; a1[1] = o[5] - o[1]; a1[2] = o[1]
            f.transformCoordinates2d(Coordinates2d.IMAGE_NORMALIZED, i, Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, o)
            i0[0] = o[2] - o[0]; i0[1] = o[4] - o[0]; i0[2] = o[0]; i1[0] = o[3] - o[1]; i1[1] = o[5] - o[1]; i1[2] = o[1]
        }
        val cam = f.camera
        val g = gyro()
        // debug: the emulator is too slow for ARCore, so a made-up place takes its part
        val made = if (BuildConfig.DEBUG && slide && g != null) slid(Pose(floatArrayOf(0f, 0f, 0f), floatArrayOf(g.x, g.y, g.z, g.w)), now) else null
        val tracked = made != null || cam.trackingState == TrackingState.TRACKING
        val hands = engine.latest?.takeIf { now - it.tNs < 400_000_000L }?.hands ?: emptyList()
        if (tracked) {
            if (isNew || !known) {
                val p = made ?: cam.displayOrientedPose
                if (!known) { place.pos.set(eye.at); place.begin(eye.q) }
                walk.stop()
                val a = marker?.takeIf { it.trackingState == TrackingState.TRACKING }?.pose
                place.frame(now, v(p), q(p), a?.let { v(it) }, a?.let { q(it) }, g, still.says, still.fromNs, still.goodNs, still.error, still.claim, still.way, cover(hands), head.steps.quiet(head.steps.lastNs) && fast < 0.45f, usable)
                if (made == null && (marker == null && now - markNs > 1_000_000_000L || marker?.trackingState == TrackingState.STOPPED)) { markNs = now; mark(cam.pose) }
                if (lostNs != 0L && known) log.add(now, "ARCore back")
                known = true; lostNs = 0L
                backPicture = (q(cam.displayOrientedPose).inv() * q(cam.pose)).norm()
                eye.at.set(place.pos)
                eye.q = place.q
                cam.getProjectionMatrix(m, 0, Eye.NEAR, Eye.FAR)
                System.arraycopy(m, 0, eye.proj, 0, 16)
                if (g != null) place.view(place.shown(), g)
                learnWalk(now, place.here())
            }
            where = "AR"
        } else {
            // dark room or covered lens: keep the last place and turn with the motion sensors
            if (lostNs == 0L) { if (known) { lostNs = now; losses++; log.add(now, "ARCore LOST: ${cam.trackingFailureReason}") } else lostNs = now + 5_000_000_000L } // at the start it needs a moment
            why = cam.trackingFailureReason
            if (known) {
                if (now == lostNs) walk.start(if (now - wayNs < 1_000_000_000L && wayV.len > 0.45f) wrapPi(kotlin.math.atan2(-wayV.x, -wayV.z) - yaw(eye.q)) else null)
                place.lost(now, g?.let { place.lostView(it) }, g, walk.move(now, yaw(eye.q), head.spin))
                eye.at.set(place.pos); eye.q = place.q; wayNs = 0L
            } else if (g != null) eye.q = g
            where = "steps"
        }
        eye.update()
        answer?.let { a -> answer = null
            if (known) {
                val by = place.fix(now, a.fix.pos, a.fix.q, a.p, a.q, a.version, a.fix.n >= 24 && a.fix.sigma < 0.04f && a.fix.error < 2f)
                if (by > 0f) { log.add(now, "PUT RIGHT by %.2f m, %d marks agree".format(by, a.fix.n)); val t = goodNs; if (by > 0.25f && t > 0L) ex.execute { atlas.forgetSince(t) } }
                if (place.fixedNs == now) goodNs = now
            }
        }
        val at = System.nanoTime(); log.tick(at) { "%s %s, %s%s, steps %d, marks %d, sees %d knows %d, cloud %d".format(where, place.here(), if (place.holding) "standing" else "moving", if (place.doubt(at)) ", UNSURE" else "", head.steps.count, atlas.size, atlas.lastSeen, atlas.lastMatched, cloudLast) }
        if (isNew && g != null) { // how fast the picture turns
            val b = gyroBefore; if (b != null && now > gyroNs) { val d = b.inv() * g; fast = 2 * kotlin.math.sqrt(d.x * d.x + d.y * d.y + d.z * d.z) * 1e9f / (now - gyroNs) }
            gyroBefore = g; gyroNs = now
        }
        if (!isNew) return
        // The picture that the hand AI takes also tells whether the phone stands still. Taking more pictures from ARCore than that
        // can stop the camera.
        val alone = engine.off && tracked && !busy && now - lookNs > 100_000_000L
        if (alone || engine.wants(now)) try {
            lookNs = now
            val im = f.acquireCameraImage()
            val look = !busy && (tracked || known)
            val p = im.planes
            if (look) {
                val b = p[0].buffer.duplicate(); b.rewind()
                if (yBuf.size != b.remaining()) yBuf = ByteArray(b.remaining())
                b.get(yBuf)
                val n = cam.imageIntrinsics; val fl = n.focalLength; val pp = n.principalPoint
                val w = im.width; val h = im.height; val st = p[0].rowStride; val pose = q(made ?: cam.pose); val spot = v(made ?: cam.pose)
                val boxes = hands.flatMap { roomless(it.xy) }
                // our own map of the room: where is this, and what else is there to learn?
                val calm = known && made == null && fast < 1.1f && !sitting
                val every = if (!tracked || place.doubt(now)) 0L else if (scanning) 200_000_000L else if (usable && place.holding) 900_000_000L else 300_000_000L
                val ask = calm && now - memNs > every
                val cp = place.here(); val version = place.version
                val cq = if (tracked) place.ours(q(cam.pose)) else ((gyroAgo(40_000_000L)?.let { place.lostView(it) } ?: eye.q) * backPicture).norm()
                val may = tracked && calm && fast < (if (scanning) 0.8f else 0.5f) && cover(hands) < 0.3f && place.sure(now, usable)
                learning = may
                val doubt = !tracked || place.doubt(now)
                var pts = FloatArray(0); var np = 0; var all = 0
                if (may && ask) try {
                    f.acquirePointCloud().use { c ->
                        val b = c.points; b.rewind(); all = b.remaining() / 4; pts = FloatArray(minOf(all, 800) * 3)
                        for (i in 0 until pts.size / 3) { val x = b.get(4 * i); val y = b.get(4 * i + 1); val z = b.get(4 * i + 2); if (b.get(4 * i + 3) < 0.1f) continue; val o = place.ours(V3(x, y, z)); pts[3 * np] = o.x; pts[3 * np + 1] = o.y; pts[3 * np + 2] = o.z; np++ }
                    }
                    cloudLast = np; cloudMost = maxOf(cloudMost, np)
                } catch (e: Exception) { np = 0; log.add(now, "cloud: ${e.message}") }
                if (ask) memNs = now
                val sure0 = place.fixedNs
                busy = true
                ex.execute {
                    if (alone) im.close()
                    val from = System.nanoTime()
                    try {
                        val s = maxOf(1, minOf(w / Still.W, h / Still.H)).toFloat(); val x0 = (w - Still.W * s) / 2; val y0 = (h - Still.H * s) / 2
                        if (ask) {
                            atlas.picture(yBuf, w, h, st, fl[0], fl[1], pp[0], pp[1])
                            val ms = maxOf(1, minOf(w / Atlas.W, h / Atlas.H)).toFloat(); val mx = (w - Atlas.W * ms) / 2; val my = (h - Atlas.H * ms) / 2
                            val hide = boxes.map { floatArrayOf((it[0] * w - mx) / (Atlas.W * ms), (it[1] * h - my) / (Atlas.H * ms), (it[2] * w - mx) / (Atlas.W * ms), (it[3] * h - my) / (Atlas.H * ms)) }
                            atlas.look(cq, hide)
                            // near where we think we are; when that fails and we are not sure, anywhere in the room
                            var x = atlas.find(cp, cq, if (doubt) 0.9f else 0.5f)
                            if (x == null && doubt && atlas.size > 60) x = atlas.find(cp, cq, 0f)
                            if (x != null) answer = Answer(x, cp, cq, version)
                            // learn only when this picture fits the map, or shows something new while nothing went wrong
                            val fits = if (x == null) !usable || atlas.expect(cp, cq) < 40 else (x.pos - cp).len < 0.1f
                            if (may && fits && (atlas.wants(cp, cq) || now - lookedNs > 700_000_000L && (scanning || atlas.expect(cp, cq) < 80))) { lookedNs = now; learnt += atlas.learn(cp, cq, now, pts, np); marks = atlas.points(); usable = atlas.size >= 90 }
                            old?.let { recognise(it, cp, cq, now) }
                        }
                        if (!tracked) return@execute
                        still.picture(yBuf, w, h, st)
                        still.ignore(boxes.map { floatArrayOf((it[0] * w - x0) / (Still.W * s), (it[1] * h - y0) / (Still.H * s), (it[2] * w - x0) / (Still.W * s), (it[3] * h - y0) / (Still.H * s)) })
                        still.look(pose, spot, fl[0] / s, fl[1] / s, (pp[0] - x0) / s, (pp[1] - y0) / s, now) // our own clock: some cameras give useless times
                    } catch (e: Exception) { Log.w("ArTracker", "still", e) } finally {
                        cost += ((System.nanoTime() - from) / 1e6f - cost) * 0.05f
                        busy = false
                    }
                }
            }
            if (!alone) engine.submit(im.width, im.height, p[0].buffer, p[0].rowStride, p[1].buffer, p[2].buffer, p[1].rowStride, p[1].pixelStride, degrees(sensor), now) { im.close() }
        } catch (_: NotYetAvailableException) {} catch (e: Exception) { Log.w("ArTracker", "image: ${e.message}") }
    }

    // the map of the last time: is this the same room?
    private fun recognise(o: Atlas, p: V3, q: Quat, now: Long) {
        if (oldFrom == 0L) oldFrom = now
        if (now - oldFrom > 60_000_000_000L) { old = null; log.add(now, "another room than last time"); return }
        o.copyPicture(atlas)
        val f = o.find(V3(), q, 0f, true) ?: return
        val y = wrapPi(yaw(q) - yaw(f.q)); val by = p - Quat.axis(UP, y).rot(f.pos)
        val b = oldFix; oldFix = Memo(y, by)
        if (b == null || kotlin.math.abs(wrapPi(b.yaw - y)) > 0.06f || (b.by - by).len > 0.25f) return
        old = null; o.move(y, by); o.join(atlas); atlas = o; usable = atlas.size >= 90; marks = atlas.points()
        log.add(now, "ROOM RECOGNISED, %d marks".format(atlas.size)); oldFound?.invoke(y, by)
    }

    override fun knowRoom(b: ByteArray, found: (Float, V3) -> Unit) { ex.execute { val o = Atlas(); if (o.load(b) && o.size > 150) { oldFound = found; oldFrom = 0L; oldFix = null; old = o } } }
    override fun saveRoom(done: (ByteArray?) -> Unit) { try { ex.execute { done(if (old == null && atlas.size > 200) atlas.save() else null) } } catch (_: Exception) {} }
    override fun forgetRoom() { ex.execute { atlas.forget(); old = null; usable = false; marks = FloatArray(0) }; goodNs = 0L }
    /** The camera focuses on the hand only while you sit: a focus that moves makes ARCore slide. */
    override fun sit(on: Boolean) { sitting = on; try { session.configure(session.config.apply { focusMode = if (on) com.google.ar.core.Config.FocusMode.AUTO else roomFocus }) } catch (e: Exception) { Log.w("ArTracker", "focus: ${e.message}") } }
    private var sitting = false
    private val roomFocus = com.google.ar.core.Config(session).focusMode

    /** Watches how you walk while ARCore knows it. */
    private fun learnWalk(now: Long, p: V3) {
        if (wayNs == 0L || now - wayNs > 1_000_000_000L) { wayP = p; wayNs = now; wayV = V3(); wayLen = 0f; waySteps = head.steps.way; return }
        val dt = (now - wayNs) / 1e9f
        if (dt < 0.4f) return
        val d = p - wayP; d.y = 0f; wayP = p; wayNs = now; wayV = d * (1f / dt)
        val s = head.steps.way - waySteps
        if (wayV.len < 0.25f || place.doubt(now)) { wayLen = 0f; waySteps = head.steps.way; return }
        wayLen += d.len
        if (s > 2f) { head.steps.learn(wayLen, s); wayLen = 0f; waySteps = head.steps.way }
    }

    // debug: a place that slides away for two seconds and then corrects itself, as seen on a real phone
    private var slide0 = 0L
    private fun slid(p: Pose, now: Long): Pose {
        if (slide0 == 0L) slide0 = now
        val t = (now - slide0) / 1e9f - 2.5f // the emulator camera stops soon after
        return if (t < 0f || t > 4f) p else Pose(floatArrayOf(p.tx() + 0.5f * minOf(t, 2f), p.ty(), p.tz() + 0.4f * minOf(t, 2f)), floatArrayOf(p.qx(), p.qy(), p.qz(), p.qw()))
    }

    /** A marker in the room that ARCore keeps in place when it corrects its map. */
    private fun mark(at: Pose) {
        try { marker?.detach(); marker = session.createAnchor(at); place.mark(v(at), q(at)) } catch (e: Exception) { marker = null; Log.w("ArTracker", "marker: ${e.message}") }
    }

    private fun v(p: Pose) = V3(p.tx(), p.ty(), p.tz())
    private fun q(p: Pose) = Quat(p.qx(), p.qy(), p.qz(), p.qw())

    private fun cover(l: List<HandEngine.Found>): Float { var a = 0f; for (h in l) { val b = box(h.xy); a += (minOf(1f, b[2]) - maxOf(0f, b[0])).coerceAtLeast(0f) * (minOf(1f, b[3]) - maxOf(0f, b[1])).coerceAtLeast(0f) }; return a }

    override val hint: String? get() {
        val l = lostNs
        if (l == 0L || System.nanoTime() - l < 2_500_000_000L) return null
        return when (why) {
            TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark to keep the windows in place. Turn on a light"
            TrackingFailureReason.EXCESSIVE_MOTION -> "Too fast. Move the phone slowly for a moment"
            TrackingFailureReason.INSUFFICIENT_FEATURES -> "Plain wall: counting your steps. Look at furniture or the floor"
            else -> "Looking for your room. Move the phone slowly"
        }
    }

    override fun about() = ", ${if (place.holding) "standing" else "moving"} (${still.says.name.lowercase()} %.2f, claim %.1f, ${still.points} points, %.1f ms), slides stopped ${place.held}, believed ${place.found}, refused ${place.refused}, lost $losses times, room map ${atlas.about()}, recognised ${atlas.hits} of ${atlas.tries}, put right ${place.fixes} times, learnt $learnt, ARCore points up to $cloudMost, ${head.steps.about()}".format(still.error, still.claim, cost)

    override fun free() { try { marker?.detach() } catch (_: Exception) {}; ex.shutdown(); android.opengl.GLES30.glDeleteTextures(1, intArrayOf(tex), 0) }

    companion object { var slide = false }
}

/** Phones without ARCore: CameraX picture and rotation only. Windows stay in their direction, walking changes nothing. */
class GyroTracker(private val ctx: Context, owner: LifecycleOwner, head: HeadTracker, main: Handler, private val fail: (String) -> Unit) : Tracker(head) {
    private val tex = ExtTex(1440, 1080, main)
    private val ex = Executors.newSingleThreadExecutor()
    private val chars = backCamera(ctx)
    private val sensor = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private var tanX = 0.62f
    @Volatile private var engine: HandEngine? = null
    private var provider: ProcessCameraProvider? = null
    private var w = 16; private var h = 9

    init {
        where = "gyro only"
        val f = chars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val s = chars?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (f != null && s != null && f > 0.1f) tanX = (s.width / (2 * f)).coerceIn(0.4f, 1f)
        main.post { bindCamera(owner) }
    }

    private fun bindCamera(owner: LifecycleOwner) {
        val fut = ProcessCameraProvider.getInstance(ctx)
        val me: Executor = ContextCompat.getMainExecutor(ctx)
        fut.addListener({
            try {
                val pv = fut.get(); provider = pv
                fun size(a: Int, b: Int) = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(a, b), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
                val p = Preview.Builder().setResolutionSelector(size(1440, 1080)).build()
                p.setSurfaceProvider(me) { r ->
                    tex.st.setDefaultBufferSize(r.resolution.width, r.resolution.height)
                    r.provideSurface(tex.surface, me) {}
                }
                val a = ImageAnalysis.Builder().setResolutionSelector(size(640, 480)).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                a.setAnalyzer(ex) { im ->
                    val e = engine; val now = System.nanoTime()
                    look(im, now)
                    if (e == null || !e.wants(now)) im.close() else {
                        val q = im.planes
                        e.submit(im.width, im.height, q[0].buffer, q[0].rowStride, q[1].buffer, q[2].buffer, q[1].rowStride, q[1].pixelStride, degrees(sensor), now) { im.close() }
                    }
                }
                pv.unbindAll()
                pv.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, p, a)
            } catch (e: Exception) { Log.e("GyroTracker", "camera", e); fail(e.message ?: "camera error") }
        }, me)
    }

    override fun bind() = tex.bind()

    override fun resize(w: Int, h: Int, rotation: Int) {
        this.w = w; this.h = h; this.rotation = rotation
        val a = w.toFloat() / h
        val cx = if (a > 4f / 3) 1f else a / (4f / 3)
        val cy = if (a > 4f / 3) (4f / 3) / a else 1f
        // the texture matrix turns the picture upright for a phone held in portrait; turn it to match the screen
        val s = if (rotation == Surface.ROTATION_270) -1f else 1f
        a0[0] = 0f; a0[1] = s * .5f * cy; a0[2] = .5f
        a1[0] = -s * .5f * cx; a1[1] = 0f; a1[2] = .5f
        val k = if (degrees(sensor) == 180) -1f else 1f
        i0[0] = k * 2 / cx; i0[1] = 0f; i0[2] = -k / cx
        i1[0] = 0f; i1[1] = -k * 2 / cy; i1[2] = k / cy
    }

    override fun frame(eye: Eye, engine: HandEngine, now: Long) {
        this.engine = engine
        if (tex.update()) { haveImage = true; System.arraycopy(tex.m, 0, texM, 0, 16); shotNs = now - age(tex.st.timestamp) }
        val a = w.toFloat() / h
        val tx = if (a > 4f / 3) tanX else tanX * a / (4f / 3)
        M4.perspective(eye.proj, tx, tx / a, Eye.NEAR, Eye.FAR)
        val live = !sync || now - shotNs > 250_000_000L
        val s = seen
        val g = if (live) gyro() else gyroAgo(now - shotNs)
        if (s == null) { if (g != null) eye.q = g } else {
            eye.q = if (g != null && head.hasGyro) (s.corr * g).norm() else s.q
            // the last known place, carried on for the moment between two pictures
            val on = if (s.ok) (((if (live) now else shotNs) - s.tNs) / 1e9f).coerceIn(0f, 0.06f) else 0f
            val p = s.pos + s.speed * on
            val d = (p - eye.at).len
            eye.at.set(eye.at.lerp(p, (0.35f + d * 25f).coerceAtMost(1f))) // tiny shaking is smoothed, real steps are not
            where = if (s.ok) "camera" else "gyro only"
        }
        log.tick(now) { "$where ${eye.at}${about()}" }
        eye.update()
    }

    // ---- where the phone is, from the picture itself

    private class Seen(val pos: V3, val q: Quat, val corr: Quat, val speed: V3, val ok: Boolean, val tNs: Long)
    @Volatile private var seen: Seen? = null
    private val room = RoomTracker()
    private var yBuf = ByteArray(0)
    private var shotNs = 0L
    private var cost = 0f
    private var skip = 0
    private var walking = false
    private val rec = if (BuildConfig.DEBUG && ctx.getFileStreamPath("rec").exists()) java.io.DataOutputStream(ctx.openFileOutput("rec.bin", 0).buffered()) else null
    @Volatile var rest = false
    private val realClock = chars?.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME

    /** How old a camera picture is. Some phones give a useless time; then a usual delay is taken. */
    private fun age(t: Long): Long {
        val a = (if (realClock) SystemClock.elapsedRealtimeNanos() else System.nanoTime()) - t
        return if (a in 1_000_000L..250_000_000L) a else 70_000_000L
    }

    /** Camera thread, every picture. */
    private fun look(im: ImageProxy, now: Long) {
        val turn = degrees(sensor)
        if ((turn != 0 && turn != 180) || im.width < RoomTracker.W || im.height < RoomTracker.H || (rest && skip++ % 2 == 0)) return
        try {
            val p = im.planes[0]; val b = p.buffer.duplicate(); b.rewind()
            if (yBuf.size != b.remaining()) yBuf = ByteArray(b.remaining())
            b.get(yBuf)
            val shot = now - age(im.imageInfo.timestamp)
            val g = gyroAgo(now - shot)
            if (seen == null && !head.hasGyro && g != null) room.level(g)
            room.picture(yBuf, im.width, im.height, p.rowStride, turn == 180)
            val f = engine?.latest
            room.ignore(if (f == null || now - f.tNs > 300_000_000L) emptyList() else f.hands.flatMap { roomless(it.xy) })
            // nothing to see: steps carry you on
            if (room.ok) { walk.stop(); walking = false } else if (seen != null) {
                val v = room.q
                if (!walking) { walking = true; walk.start(null) }
                room.carry(walk.move(now, yaw(v), head.spin))
            }
            room.track(tanX, tanX * 0.75f, if (head.hasGyro) g else null, shot)
            rec?.let { r -> // debug: keeps what the tracker saw, to look into it on a computer
                val bm = android.graphics.Bitmap.createBitmap(room.gray(), RoomTracker.W, RoomTracker.H, android.graphics.Bitmap.Config.ARGB_8888)
                val o = java.io.ByteArrayOutputStream(); bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, o)
                val q = g ?: Quat(0f, 0f, 0f, 0f)
                r.writeLong(System.currentTimeMillis()); r.writeLong(shot); for (f in floatArrayOf(q.x, q.y, q.z, q.w, room.pos.x, room.pos.y, room.pos.z)) r.writeFloat(f); r.writeInt(o.size()); r.write(o.toByteArray()); r.flush()
            }
            seen = Seen(room.pos.copy(), room.q, room.corr, room.speed, room.ok, shot)
            cost += ((System.nanoTime() - now) / 1e6f - cost) * 0.05f
        } catch (e: Exception) { Log.w("GyroTracker", "room", e) }
    }

    override fun about() = ", ${if (room.standing) "standing" else "moving"}, ${room.spots} spots, lost ${room.restarts} times, %.0f ms%s".format(cost, if (head.hasGyro) "" else ", phone has no gyro")

    override fun free() { try { provider?.unbindAll() } catch (_: Exception) {}; ex.shutdown(); tex.free() }
}
