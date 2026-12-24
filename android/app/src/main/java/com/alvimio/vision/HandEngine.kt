package com.alvimio.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MediaPipe hand tracking on its own thread.
 *  - one hand visible: a one-hand tracker runs, which skips the slow search for a second hand
 *  - a quick look for the second hand twice a second; when found, the two-hand tracker takes over
 *  - no hands: it slows down to save battery
 *  - it measures GPU and CPU once and keeps the faster one
 */
class HandEngine(private val ctx: Context, private val status: (String) -> Unit) {

    /** Points are in the camera's own picture, 0..1. */
    class Found(val xy: FloatArray, val world: FloatArray, val cut: Cut? = null)
    class Result(val hands: List<Found>, val tNs: Long, val ms: Float)

    @Volatile var latest: Result? = null
    @Volatile var minGapNs = 0L
    /** Look for the second hand more often, because one hand is holding a window. */
    @Volatile var eager = false
    /** Weak phone: look for the second hand less often. */
    @Volatile var calm = false
    /** Brightness of the camera picture, or -1 before the first one. */
    @Volatile var luma = -1f
        private set
    /** Pictures looked at, and pictures with a hand. */
    @Volatile var looked = 0
        private set
    @Volatile var found = 0
        private set
    @Volatile var ms = 0f
        private set
    /** Time for cutting the hand out of the picture. */
    @Volatile var cutMs = 0f
        private set
    @Volatile var mode = "…"
        private set

    /** The hand AI does not run on this phone. */
    val off: Boolean get() = mode == "touch only"

    private val thread = HandlerThread("hands", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val hd = Handler(thread.looper)
    private val busy = AtomicBoolean(true)
    private val prefs = ctx.getSharedPreferences("vision", Context.MODE_PRIVATE)
    private var one: HandLandmarker? = null
    private var two: HandLandmarker? = null
    private var delegate = Delegate.GPU
    private val avg = HashMap<Delegate, Float>()
    private var runs = 0
    private var blind = 0
    private var errors = 0
    private var flips = 0
    private var decided = false
    private var ts = 0L
    private var lastRun = 0L
    private var lastSeen = 0L
    private var lastProbe = 0L
    private var twoUntil = 0L
    private val yuv = Yuv()
    private var bmp: Bitmap? = null
    private val cutout = Cutout()
    // a cut is used again only after several more pictures, when the screen has long taken its own copy
    private val cuts by lazy { Array(8) { Cut() } }
    private var cutN = 0

    init {
        hd.post {
            val saved = prefs.getString("delegate21", null)
            if (saved != null) { decided = true; delegate = Delegate.valueOf(saved) }
            if (!open(delegate) && !open(if (delegate == Delegate.GPU) Delegate.CPU else Delegate.GPU)) { mode = "touch only"; status("FAIL") }
            else { status(mode); busy.set(false) }
        }
    }

    private fun build(d: Delegate, n: Int): HandLandmarker = HandLandmarker.createFromOptions(ctx,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").setDelegate(d).build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(n)
            .setMinHandDetectionConfidence(0.4f).setMinHandPresenceConfidence(0.3f).setMinTrackingConfidence(0.3f)
            .build())

    private fun open(d: Delegate): Boolean = try {
        shut()
        one = build(d, 1); two = build(d, 2)
        delegate = d; runs = 0; mode = d.name
        true
    } catch (e: Throwable) { Log.w(TAG, "$d not available", e); shut(); false }

    private fun shut() { try { one?.close(); two?.close() } catch (_: Throwable) {}; one = null; two = null }

    fun wants(now: Long): Boolean {
        if (busy.get()) return false
        val gap = if (now - lastSeen > 2_000_000_000L) maxOf(minGapNs, 90_000_000L) else minGapNs
        return now - lastRun >= gap
    }

    /** Takes one camera picture. [done] gives the picture back to the camera. */
    fun submit(w: Int, h: Int, y: ByteBuffer, ys: Int, u: ByteBuffer, v: ByteBuffer, uvs: Int, uvp: Int, rot: Int, now: Long, done: () -> Unit) {
        if (!busy.compareAndSet(false, true)) { done(); return }
        lastRun = now
        if (!hd.post {
                var returned = false
                try {
                    val t0 = System.nanoTime()
                    yuv.read(w, h, y, ys, u, v, uvs, uvp, rot)
                    luma = yuv.luma
                    returned = true; done()
                    detect(now, rot, t0)
                } catch (e: Throwable) { Log.e(TAG, "detect", e); if (++errors >= 3) flip() } finally { if (!returned) done(); busy.set(false) }
            }) { done(); busy.set(false) }
    }

    private fun detect(now: Long, rot: Int, t0: Long) {
        var b = bmp
        if (b == null || b.width != yuv.w || b.height != yuv.h) { b = Bitmap.createBitmap(yuv.w, yuv.h, Bitmap.Config.ARGB_8888); bmp = b }
        b!!.copyPixelsFromBuffer(IntBuffer.wrap(yuv.out))
        val probe = now - lastProbe > (if (eager) 200_000_000L else 700_000_000L) * (if (calm) 2 else 1)
        val useTwo = now < twoUntil || probe
        val l = (if (useTwo) two else one) ?: return
        ts = maxOf(ts + 1, now / 1_000_000L)
        val r = l.detectForVideo(BitmapImageBuilder(b).build(), ts)
        val out = ArrayList<Found>(2)
        val lm = r.landmarks(); val wl = r.worldLandmarks()
        for (i in lm.indices) {
            if (lm[i].size < 21 || i >= wl.size || wl[i].size < 21) continue
            val xy = FloatArray(42); val w = FloatArray(63)
            for (k in 0..20) {
                up[2 * k] = lm[i][k].x(); up[2 * k + 1] = lm[i][k].y()
                Yuv.back(lm[i][k].x(), lm[i][k].y(), rot, xy, 2 * k)
                w[3 * k] = wl[i][k].x(); w[3 * k + 1] = wl[i][k].y(); w[3 * k + 2] = wl[i][k].z()
            }
            out.add(Found(xy, w, cut(w, rot)))
        }
        if (useTwo) { lastProbe = now; if (out.size == 2) twoUntil = now + 1_300_000_000L }
        looked++; errors = 0
        if (out.isNotEmpty()) { lastSeen = now; found++; blind = 0 }
        // some phones run the GPU version without an error but never find a hand: try the other one
        else if (found == 0 && luma > 30f && ++blind > 45) flip()
        val took = (System.nanoTime() - t0) / 1e6f
        ms += (took - ms) * 0.1f
        latest = Result(out, now, took)
        if (!decided && !useTwo && out.isNotEmpty()) judge(took)
    }

    private val up = FloatArray(42)
    private fun cut(world: FloatArray, rot: Int, pic: IntArray = yuv.out, w: Int = yuv.w, h: Int = yuv.h): Cut? {
        val t = System.nanoTime()
        val c = cutout.make(pic, w, h, up, Cutout.palm(up, world, w, h), cuts[cutN]) ?: return null
        cutN = (cutN + 1) % cuts.size
        for (i in 0..3) Yuv.back((c.x + (i and 1) * c.w).toFloat() / c.picW, (c.y + (i shr 1) * c.h).toFloat() / c.picH, rot, c.corner, 2 * i)
        cutMs += ((System.nanoTime() - t) / 1e6f - cutMs) * 0.1f
        return c
    }

    /** Changes between GPU and CPU when one of them does not work. */
    private fun flip() {
        errors = 0; blind = 0
        if (flips >= 4) return
        flips++; decided = false
        val back = delegate
        if (!open(if (back == Delegate.GPU) Delegate.CPU else Delegate.GPU)) open(back)
    }

    /** Measures GPU and CPU while the app really runs, and keeps the faster one. */
    private fun judge(took: Float) {
        runs++
        if (runs < 6) return // warm up
        avg[delegate] = (avg[delegate] ?: took).let { it + (took - it) * 0.2f }
        if (runs < 24) return
        val here = avg[delegate]!!
        val other = if (delegate == Delegate.GPU) Delegate.CPU else Delegate.GPU
        val there = avg[other]
        if (there == null && here > 18f) { val back = delegate; if (!open(other)) { open(back); decided = true }; return }
        decided = true
        if (there != null && there < here) open(other)
        prefs.edit().putString("delegate21", delegate.name).apply()
        status(mode)
    }

    /** What was measured, for the report. */
    fun tried(): String = avg.entries.toList().joinToString(", ") { "${it.key.name} ${it.value.toInt()} ms" }

    /** Debug: looks at one photo, not wider than 640 and not higher than 480. */
    fun testPhoto(p: Bitmap, f: (Result) -> Unit) = hd.post {
        val b = p.copy(Bitmap.Config.ARGB_8888, false)
        val pic = IntArray(b.width * b.height).also { b.copyPixelsToBuffer(IntBuffer.wrap(it)) }
        val t0 = System.nanoTime(); val l = build(delegate, 2)
        val r = l.detectForVideo(BitmapImageBuilder(b).build(), 1); l.close()
        f(Result(r.landmarks().mapIndexed { i, a ->
            for (k in 0..20) { up[2 * k] = a[k].x(); up[2 * k + 1] = a[k].y() }
            val w = FloatArray(63) { val q = r.worldLandmarks()[i][it / 3]; when (it % 3) { 0 -> q.x(); 1 -> q.y(); else -> q.z() } }
            Found(up.copyOf(), w, cut(w, 0, pic, b.width, b.height))
        }, t0, (System.nanoTime() - t0) / 1e6f))
    }

    fun close() { hd.post { shut() }; thread.quitSafely() }

    companion object { private const val TAG = "HandEngine" }
}
