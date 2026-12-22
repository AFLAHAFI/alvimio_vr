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
    class Found(val xy: FloatArray, val world: FloatArray)
    class Result(val hands: List<Found>, val tNs: Long, val ms: Float)

    @Volatile var latest: Result? = null
    @Volatile var minGapNs = 0L
    /** Look for the second hand more often, because one hand is holding a window. */
    @Volatile var eager = false
    @Volatile var ms = 0f
        private set
    @Volatile var mode = "…"
        private set

    private val thread = HandlerThread("hands", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val hd = Handler(thread.looper)
    private val busy = AtomicBoolean(true)
    private val prefs = ctx.getSharedPreferences("vision", Context.MODE_PRIVATE)
    private var one: HandLandmarker? = null
    private var two: HandLandmarker? = null
    private var delegate = Delegate.GPU
    private val avg = HashMap<Delegate, Float>()
    private var runs = 0
    private var decided = false
    private var ts = 0L
    private var lastRun = 0L
    private var lastSeen = 0L
    private var lastProbe = 0L
    private var twoUntil = 0L
    private val yuv = Yuv()
    private var bmp: Bitmap? = null

    init {
        hd.post {
            val saved = prefs.getString("delegate", null)
            if (saved != null) { decided = true; delegate = Delegate.valueOf(saved) }
            if (!open(delegate) && !open(if (delegate == Delegate.GPU) Delegate.CPU else Delegate.GPU)) { mode = "touch only"; status("FAIL") }
            else { status(mode); busy.set(false) }
        }
    }

    private fun build(d: Delegate, n: Int): HandLandmarker = HandLandmarker.createFromOptions(ctx,
        HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").setDelegate(d).build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(n)
            .setMinHandDetectionConfidence(0.5f).setMinHandPresenceConfidence(0.5f).setMinTrackingConfidence(0.5f)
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
                    returned = true; done()
                    detect(now, rot, t0)
                } catch (e: Throwable) { Log.e(TAG, "detect", e) } finally { if (!returned) done(); busy.set(false) }
            }) { done(); busy.set(false) }
    }

    private fun detect(now: Long, rot: Int, t0: Long) {
        var b = bmp
        if (b == null || b.width != yuv.w || b.height != yuv.h) { b = Bitmap.createBitmap(yuv.w, yuv.h, Bitmap.Config.ARGB_8888); bmp = b }
        b!!.copyPixelsFromBuffer(IntBuffer.wrap(yuv.out))
        val probe = now - lastProbe > (if (eager) 160_000_000L else 480_000_000L)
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
                Yuv.back(lm[i][k].x(), lm[i][k].y(), rot, xy, 2 * k)
                w[3 * k] = wl[i][k].x(); w[3 * k + 1] = wl[i][k].y(); w[3 * k + 2] = wl[i][k].z()
            }
            out.add(Found(xy, w))
        }
        if (useTwo) { lastProbe = now; if (out.size == 2) twoUntil = now + 1_300_000_000L }
        if (out.isNotEmpty()) lastSeen = now
        val took = (System.nanoTime() - t0) / 1e6f
        ms += (took - ms) * 0.1f
        latest = Result(out, now, took)
        if (!decided && !useTwo && out.isNotEmpty()) judge(took)
    }

    /** Tries GPU first; if it is slow, tries CPU too and keeps the winner. */
    private fun judge(took: Float) {
        runs++
        if (runs < 10) return // warm up
        avg[delegate] = (avg[delegate] ?: took).let { it + (took - it) * 0.12f }
        if (runs < 55) return
        val here = avg[delegate]!!
        val other = if (delegate == Delegate.GPU) Delegate.CPU else Delegate.GPU
        val there = avg[other]
        if (there == null && here > 30f) { val back = delegate; if (!open(other)) { open(back); decided = true }; return }
        decided = true
        if (there != null && there < here) open(other)
        prefs.edit().putString("delegate", delegate.name).apply()
        status(mode)
    }

    /** Debug: looks at one photo. */
    fun testPhoto(p: Bitmap, f: (Result) -> Unit) = hd.post {
        val t0 = System.nanoTime(); val l = build(delegate, 2)
        val r = l.detectForVideo(BitmapImageBuilder(p.copy(Bitmap.Config.ARGB_8888, false)).build(), 1); l.close()
        f(Result(r.landmarks().mapIndexed { i, a -> Found(FloatArray(42) { if (it % 2 == 0) a[it / 2].x() else a[it / 2].y() }, FloatArray(63) { val q = r.worldLandmarks()[i][it / 3]; when (it % 3) { 0 -> q.x(); 1 -> q.y(); else -> q.z() } }) }, t0, (System.nanoTime() - t0) / 1e6f))
    }

    fun close() { hd.post { shut() }; thread.quitSafely() }

    companion object { private const val TAG = "HandEngine" }
}
