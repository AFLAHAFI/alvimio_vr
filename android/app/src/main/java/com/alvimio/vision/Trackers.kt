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
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Gives the camera picture and tells where the phone is. */
abstract class Tracker(protected val head: HeadTracker) {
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

    protected fun degrees(sensor: Int): Int {
        val d = when (rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        return (sensor - d + 360) % 360
    }
}

fun backCamera(ctx: Context): CameraCharacteristics? = try {
    val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    cm.cameraIdList.map { cm.getCameraCharacteristics(it) }.firstOrNull { it.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
} catch (_: Exception) { null }

/** Google ARCore: knows position and rotation, so windows stay put when you walk. */
class ArTracker(ctx: Context, head: HeadTracker, val session: Session) : Tracker(head) {
    private val tex = newOes()
    private val sensor = backCamera(ctx)?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    private var stamp = 0L
    private var align: Quat? = null
    private val joint = Joint()
    private var fresh = true
    private var lastP: V3? = null
    private var lastPT = 0L
    private var lost = false
    var jumps = 0
        private set
    private val m = FloatArray(16)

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
        if (cam.trackingState == TrackingState.TRACKING) {
            val p = cam.displayOrientedPose
            val ap = V3(p.tx(), p.ty(), p.tz()); val aq = Quat(p.qx(), p.qy(), p.qz(), p.qw())
            if (!joint.joined) joint.join(eye.pos.copy(), eye.yaw, ap, aq)
            else if (isNew) lastP?.let { l ->
                // a hand close to the camera can confuse ARCore; its position then leaps and windows would rush at you
                val step = ap - l
                if (lost || step.len > maxOf(0.04f, 2.2f * (stamp - lastPT) / 1e9f)) { joint.absorb(step); jumps++ }
            }
            if (isNew || lastP == null) { lastP = ap; lastPT = stamp }
            lost = false
            eye.pos.set(joint.pos(ap))
            eye.q = joint.rot(aq)
            cam.getProjectionMatrix(m, 0, Eye.NEAR, Eye.FAR)
            System.arraycopy(m, 0, eye.proj, 0, 16)
            if (g != null) align = eye.q * g.inv()
            where = "AR"
        } else {
            // dark room or covered lens: keep the last place and turn with the motion sensors
            if (g != null) eye.q = ((align ?: Quat.ID) * g).norm()
            where = "gyro"
            if (joint.joined) lost = true
        }
        eye.update()
        if (isNew && engine.wants(now)) try {
            val im = f.acquireCameraImage()
            val p = im.planes
            engine.submit(im.width, im.height, p[0].buffer, p[0].rowStride, p[1].buffer, p[2].buffer, p[1].rowStride, p[1].pixelStride, degrees(sensor), now) { im.close() }
        } catch (_: NotYetAvailableException) {} catch (e: Exception) { Log.w("ArTracker", "image: ${e.message}") }
    }

    override fun free() { android.opengl.GLES30.glDeleteTextures(1, intArrayOf(tex), 0) }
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
            val d = (p - eye.pos).len
            eye.pos.set(eye.pos.lerp(p, (0.35f + d * 25f).coerceAtMost(1f))) // tiny shaking is smoothed, real steps are not
            where = if (s.ok) "camera" else "gyro only"
        }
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
            room.ignore(if (f == null || now - f.tNs > 300_000_000L) emptyList() else f.hands.map { h ->
                var l = 1f; var t = 1f; var r = 0f; var d = 0f
                var i = 0
                while (i + 1 < h.xy.size) { l = minOf(l, h.xy[i]); r = maxOf(r, h.xy[i]); t = minOf(t, h.xy[i + 1]); d = maxOf(d, h.xy[i + 1]); i += 2 }
                val m = 0.15f * maxOf(r - l, d - t)
                floatArrayOf(l - m, t - m, r + m, d + m)
            })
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

    fun about() = ", ${if (room.standing) "standing" else "moving"}, ${room.spots} spots, lost ${room.restarts} times, %.0f ms%s".format(cost, if (head.hasGyro) "" else ", phone has no gyro")

    override fun free() { try { provider?.unbindAll() } catch (_: Exception) {}; ex.shutdown(); tex.free() }
}
