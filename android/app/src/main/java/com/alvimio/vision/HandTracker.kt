package com.alvimio.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker

/**
 * Runs MediaPipe Hand Landmarker on camera frames, on the analysis thread.
 * Results: 21 landmarks (x, y normalized to the upright frame, z relative depth).
 */
class HandTracker(
    private val ctx: Context,
    private val onResult: (hands: List<List<FloatArray>>, labels: List<String>, imgW: Int, imgH: Int) -> Unit,
    private val onStatus: (String) -> Unit
) : ImageAnalysis.Analyzer {

    private var landmarker: HandLandmarker? = null
    private var failed = false
    private var lastTs = 0L

    private fun build(d: Delegate): HandLandmarker {
        val base = BaseOptions.builder()
            .setModelAssetPath("hand_landmarker.task")
            .setDelegate(d)
            .build()
        val opts = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.VIDEO)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        return HandLandmarker.createFromOptions(ctx, opts)
    }

    private fun create() {
        try {
            landmarker = build(Delegate.GPU)
            onStatus("GPU")
        } catch (e: Throwable) {
            Log.w(TAG, "GPU delegate failed, trying CPU", e)
            try {
                landmarker = build(Delegate.CPU)
                onStatus("CPU")
            } catch (e2: Throwable) {
                Log.e(TAG, "Hand tracking unavailable", e2)
                failed = true
                onStatus("FAIL")
            }
        }
    }

    override fun analyze(image: ImageProxy) {
        try {
            if (landmarker == null && !failed) create()
            val lm = landmarker ?: return
            var bmp: Bitmap = image.toBitmap()
            val rot = image.imageInfo.rotationDegrees
            if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            var ts = image.imageInfo.timestamp / 1_000_000L
            if (ts <= lastTs) ts = lastTs + 1
            lastTs = ts
            val res = lm.detectForVideo(BitmapImageBuilder(bmp).build(), ts)
            val hands = res.landmarks().map { h -> h.map { floatArrayOf(it.x(), it.y(), it.z()) } }
            val labels = res.handedness().map { c -> if (c.isEmpty()) "?" else c[0].categoryName() }
            onResult(hands, labels, bmp.width, bmp.height)
        } catch (e: Throwable) {
            Log.e(TAG, "analyze failed", e)
        } finally {
            image.close()
        }
    }

    fun close() {
        try { landmarker?.close() } catch (_: Throwable) {}
        landmarker = null
    }

    companion object { private const val TAG = "HandTracker" }
}
