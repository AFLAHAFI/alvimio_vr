package com.alvimio.vision

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Size
import android.view.Choreographer
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.net.URLEncoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class MainActivity : ComponentActivity(), PointerController.Listener {

    private lateinit var root: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var dimView: View
    private lateinit var worldLayer: FrameLayout
    private lateinit var panel: ScreenPanel
    private lateinit var menu: HandMenu
    private lateinit var cursor: CursorView
    private lateinit var splash: SplashView
    private lateinit var statusView: TextView
    private lateinit var toastView: TextView

    private lateinit var head: HeadTracker
    private lateinit var hands: HandTracker
    private lateinit var pointer: PointerController

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("vision", MODE_PRIVATE) }
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var recognizer: SpeechRecognizer? = null
    private var pendingVoiceLang: String? = null

    // head pose
    private val rm = FloatArray(9)
    private val fwd = DoubleArray(3)
    private val up = DoubleArray(3)
    private val right = DoubleArray(3)
    private val tmpA = DoubleArray(3)
    private val tmpB = DoubleArray(3)
    private val fwdDev = doubleArrayOf(0.0, 0.0, -1.0)
    private val upDev = DoubleArray(3)
    private val rightDev = DoubleArray(3)
    private var rollRad = 0.0
    private var headYaw = 0.0
    private var headPitch = 0.0

    // floating screen pose (world)
    private var screenYaw = 0.0
    private var screenPitch = 0.0
    private var placed = false
    private var baseScale = 1f

    private var handMode = "…"
    private var lastHandNs = 0L
    private var hoverView: View? = null
    private val snapList = ArrayList<View>()
    private val rect = Rect()
    private var running = false

    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else splash.setMessage("Camera permission is needed. Allow it in the prompt and reopen the app.")
    }
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val lang = pendingVoiceLang
        pendingVoiceLang = null
        if (ok && lang != null) listen(lang) else toast("Microphone permission is needed for voice search")
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!running) return
            onFrame(t)
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        baseScale = prefs.getFloat("scale", 1f)
        head = HeadTracker(this)
        buildUi()

        hands = HandTracker(this,
            onResult = { lm, w, h -> main.post { onHand(lm, w, h) } },
            onStatus = { s -> main.post { onHandStatus(s) } })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    menu.isOpen -> menu.hide()
                    panel.goBack() -> {}
                    else -> finish()
                }
            }
        })

        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) {
                val r = currentRotation()
                preview?.targetRotation = r
                analysis?.targetRotation = r
            }
        }, main)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else camPerm.launch(Manifest.permission.CAMERA)

        main.postDelayed(object : Runnable {
            override fun run() { updateStatus(); main.postDelayed(this, 500) }
        }, 500)
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); clipChildren = false }
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        root.addView(previewView, FrameLayout.LayoutParams(match))

        dimView = View(this).apply { setBackgroundColor(Color.BLACK); alpha = if (prefs.getBoolean("dim", false)) 0.65f else 0f }
        root.addView(dimView, FrameLayout.LayoutParams(match))

        worldLayer = FrameLayout(this).apply { clipChildren = false }
        root.addView(worldLayer, FrameLayout.LayoutParams(match))
        panel = ScreenPanel(this)
        worldLayer.addView(panel.view, FrameLayout.LayoutParams(dp(620), dp(390), Gravity.TOP or Gravity.START))

        // head-locked HUD
        val orb = pill(this, "☰", 20f) { menu.toggle() }.apply {
            background = glass(this@MainActivity, 26f, 0xCC0B101C.toInt(), 0x55FFFFFF)
        }
        root.addView(orb, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.TOP or Gravity.START).apply { setMargins(dp(14), dp(12), 0, 0) })

        statusView = TextView(this).apply {
            textSize = 12f; setTextColor(0xD9FFFFFF.toInt()); gravity = Gravity.CENTER
            background = glass(this@MainActivity, 16f, 0xB30B101C.toInt(), 0x33FFFFFF)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        root.addView(statusView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(10) })

        toastView = TextView(this).apply {
            textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; alpha = 0f
            background = glass(this@MainActivity, 18f, 0xE60B101C.toInt(), 0x5538E1FF)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        root.addView(toastView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(48) })

        menu = HandMenu(this, listOf(
            item("🎯", "Recenter") { recenter(); menu.hide() },
            item("🌐", "Browser") { panel.showTab(0); menu.hide() },
            item("▶", "YouTube") { panel.showTab(1); menu.hide() },
            item("💻", "Laptop Cast") { panel.showTab(2); menu.hide() },
            item("◀", "Back") { panel.goBack() },
            item("⟳", "Reload") { panel.reload() },
            item("＋", "Bigger") { scaleBy(1.12f) },
            item("－", "Smaller") { scaleBy(1f / 1.12f) },
            item("✋", "Hand lines") { toggleSkeleton() },
            item("🌗", "Dim room") { toggleDim() },
            item("ℹ", "Help") { showHelp() },
            item("✕", "Exit") { finish() }
        ))
        root.addView(menu.view, FrameLayout.LayoutParams(match))

        pointer = PointerController(root, this)
        cursor = CursorView(this, pointer).apply { showSkeleton = prefs.getBoolean("skeleton", true) }
        root.addView(cursor, FrameLayout.LayoutParams(match))

        splash = SplashView(this)
        root.addView(splash, FrameLayout.LayoutParams(match))

        setContentView(root)
    }

    private fun item(icon: String, label: String, fn: () -> Unit) = Triple(icon, label, fn)

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    fun toast(s: String, ms: Long = 2200) {
        toastView.text = s
        toastView.animate().cancel()
        toastView.animate().alpha(1f).setDuration(150).start()
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, ms)
    }
    private val hideToast = Runnable { toastView.animate().alpha(0f).setDuration(300).start() }

    private fun updateStatus() {
        val seen = System.nanoTime() - lastHandNs < 500_000_000L
        val hand = if (seen) "✋ Hand" else "· No hand"
        statusView.text = "ALVIMIO Vision   $hand   ·   $handMode"
    }

    private fun showHelp() {
        menu.hide()
        toast("Pinch = click · Pinch + move = scroll · Pinch header = move screen · Open palm 1s = menu", 5000)
    }

    private fun toggleSkeleton() {
        cursor.showSkeleton = !cursor.showSkeleton
        prefs.edit().putBoolean("skeleton", cursor.showSkeleton).apply()
    }

    private fun toggleDim() {
        val on = dimView.alpha < 0.1f
        dimView.animate().alpha(if (on) 0.65f else 0f).setDuration(250).start()
        prefs.edit().putBoolean("dim", on).apply()
    }

    fun scaleBy(f: Float) {
        baseScale = (baseScale * f).coerceIn(0.5f, 1.8f)
        prefs.edit().putFloat("scale", baseScale).apply()
    }

    // ------------------------------------------------------------------ camera

    private fun startCamera() {
        splash.setMessage("Starting camera…")
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val rot = currentRotation()
                val p = Preview.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build())
                    .setTargetRotation(rot)
                    .build()
                p.setSurfaceProvider(previewView.surfaceProvider)
                val a = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy(Size(640, 360), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setTargetRotation(rot)
                    .build()
                a.setAnalyzer(analysisExecutor, hands)
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, p, a)
                preview = p; analysis = a
                splash.setMessage("Loading hand tracking…")
                main.postDelayed({
                    splash.finish()
                    toast("✋ Show your hand · Pinch to click · Open palm = menu", 4000)
                }, 1600)
            } catch (e: Exception) {
                splash.setMessage("Camera error: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onHandStatus(s: String) {
        handMode = when (s) { "GPU" -> "GPU"; "CPU" -> "CPU"; else -> "touch only" }
        if (s == "FAIL") toast("Hand tracking could not start. Touch still works.", 4000)
    }

    private fun onHand(lm: List<FloatArray>?, w: Int, h: Int) {
        if (lm != null) lastHandNs = System.nanoTime()
        pointer.onHand(lm, w, h)
    }

    // ------------------------------------------------------------------ frame loop

    private fun onFrame(nowNs: Long) {
        if (head.ready && root.width > 0) {
            head.matrix(rm)
            computeBasis()
            if (!placed) { recenter(false); placed = true }
            layoutPanel()
        } else if (!head.available && root.width > 0) {
            layoutFlat()
        }
        pointer.onFrame(nowNs)
        updateHover()
        cursor.invalidate()
    }

    @Suppress("DEPRECATION")
    private fun currentRotation(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) (display?.rotation ?: Surface.ROTATION_90)
        else windowManager.defaultDisplay.rotation

    private fun computeBasis() {
        when (currentRotation()) {
            Surface.ROTATION_90 -> { upDev[0] = 1.0; upDev[1] = 0.0 }
            Surface.ROTATION_270 -> { upDev[0] = -1.0; upDev[1] = 0.0 }
            Surface.ROTATION_180 -> { upDev[0] = 0.0; upDev[1] = -1.0 }
            else -> { upDev[0] = 0.0; upDev[1] = 1.0 }
        }
        upDev[2] = 0.0
        cross(fwdDev, upDev, rightDev)
        mul(rm, fwdDev, fwd)
        mul(rm, upDev, up)
        mul(rm, rightDev, right)

        headYaw = atan2(fwd[0], fwd[1])
        headPitch = asin(fwd[2].coerceIn(-1.0, 1.0))

        // roll: angle from the gravity-aligned "up" to the camera up, around forward
        tmpA[0] = -fwd[0] * fwd[2]; tmpA[1] = -fwd[1] * fwd[2]; tmpA[2] = 1.0 - fwd[2] * fwd[2]
        rollRad = if (normalize(tmpA) < 1e-3) 0.0 else {
            cross(tmpA, up, tmpB)
            atan2(dot(tmpB, fwd), dot(tmpA, up))
        }
    }

    private fun focal(): Double = (root.width / 2.0) / tan(Math.toRadians(HFOV_DEG / 2.0))

    private fun layoutPanel() {
        val v = panel.view
        if (v.width == 0) return
        val cp = cos(screenPitch)
        tmpA[0] = sin(screenYaw) * cp; tmpA[1] = cos(screenYaw) * cp; tmpA[2] = sin(screenPitch)
        val cx = dot(tmpA, right)
        val cy = dot(tmpA, up)
        val cz = dot(tmpA, fwd)
        if (cz < 0.25) { if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE; return }
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        val f = focal()
        val sx = root.width / 2.0 + f * cx / cz
        val sy = root.height / 2.0 - f * cy / cz
        val s = (baseScale / cz).toFloat()
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 2f
        v.translationX = (sx - v.width / 2.0).toFloat()
        v.translationY = (sy - v.height / 2.0).toFloat()
        v.scaleX = s
        v.scaleY = s
        v.rotation = Math.toDegrees(-rollRad).toFloat()
    }

    /** No rotation sensor: keep the screen centred. */
    private fun layoutFlat() {
        val v = panel.view
        if (v.width == 0) return
        v.pivotX = v.width / 2f; v.pivotY = v.height / 2f
        v.translationX = (root.width - v.width) / 2f + panelOffsetX
        v.translationY = (root.height - v.height) / 2f + panelOffsetY
        v.scaleX = baseScale; v.scaleY = baseScale
    }
    private var panelOffsetX = 0f
    private var panelOffsetY = 0f

    fun recenter(showToast: Boolean = true) {
        screenYaw = headYaw
        screenPitch = headPitch.coerceIn(-0.7, 0.9)
        panelOffsetX = 0f; panelOffsetY = 0f
        if (showToast) { toast("🎯 Screen moved in front of you"); vibrate(15) }
    }

    fun onPanelGrab(down: Boolean) { if (down) vibrate(12) }

    fun onPanelDrag(dx: Float, dy: Float) {
        if (!head.available) { panelOffsetX += dx; panelOffsetY += dy; return }
        val f = focal()
        // undo roll so dragging follows the hand on screen
        val c = cos(rollRad); val s = sin(rollRad)
        val ux = dx * c - dy * s
        val uy = dx * s + dy * c
        screenYaw += ux / f / max(cos(screenPitch), 0.3)
        screenPitch = (screenPitch - uy / f).coerceIn(-1.2, 1.2)
    }

    /** Maps a point in a view's local coordinates to root coordinates (handles scale/rotation). */
    fun toRoot(v: View, x: Float, y: Float): FloatArray {
        val p = floatArrayOf(x, y)
        var c: View = v
        while (c !== root) {
            if (!c.matrix.isIdentity) c.matrix.mapPoints(p)
            p[0] += c.left.toFloat(); p[1] += c.top.toFloat()
            val par = c.parent as? View ?: break
            p[0] -= par.scrollX.toFloat(); p[1] -= par.scrollY.toFloat()
            c = par
        }
        return p
    }

    // ------------------------------------------------------------------ hover + snap

    private fun collectSnap(v: View) {
        if (v.visibility != View.VISIBLE || v.alpha < 0.05f) return
        if (v.tag == SNAP) snapList.add(v)
        if (v is ViewGroup && v !is WebView) for (i in 0 until v.childCount) collectSnap(v.getChildAt(i))
    }

    private fun nearestSnap(x: Float, y: Float, slop: Int): View? {
        snapList.clear()
        collectSnap(menu.view.takeIf { menu.isOpen } ?: root)
        var best: View? = null
        var bestD = Float.MAX_VALUE
        for (v in snapList) {
            if (!v.getGlobalVisibleRect(rect)) continue
            rect.inset(-slop, -slop)
            if (!rect.contains(x.toInt(), y.toInt())) continue
            val d = hypot(rect.exactCenterX() - x, rect.exactCenterY() - y)
            if (d < bestD) { bestD = d; best = v }
        }
        return best
    }

    private fun updateHover() {
        val v = if (pointer.visible && !pointer.pinching) nearestSnap(pointer.x, pointer.y, 0) else if (pointer.pinching) hoverView else null
        if (v !== hoverView) {
            hoverView?.let { it.scaleX = 1f; it.scaleY = 1f }
            v?.let { it.scaleX = 1.08f; it.scaleY = 1.08f; vibrate(4) }
            hoverView = v
        }
        pointer.hovering = v != null
    }

    override fun snapTarget(x: Float, y: Float): PointF? {
        val v = nearestSnap(x, y, dp(22)) ?: return null
        if (!v.getGlobalVisibleRect(rect)) return null
        return PointF(rect.exactCenterX(), rect.exactCenterY())
    }

    override fun onPalmMenu() { menu.toggle(); vibrate(25) }

    override fun onPinch(down: Boolean) { vibrate(if (down) 14 else 6) }

    @Suppress("DEPRECATION")
    private fun vibrate(ms: Long) {
        try {
            val vib = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
            if (vib.hasVibrator()) vib.vibrate(VibrationEffect.createOneShot(ms, 90))
        } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ voice search

    fun voiceSearch(lang: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen(lang)
        else { pendingVoiceLang = lang; micPerm.launch(Manifest.permission.RECORD_AUDIO) }
    }

    private fun listen(lang: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { toast("Voice search is not available on this phone"); return }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { toast(if (lang == "ml-IN") "🎤 പറയൂ…" else "🎤 Listening…", 6000) }
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) { toast("Didn't catch that"); return }
                panel.loadInBrowser("https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8"))
                toast("🔎 $t")
            }
            override fun onError(error: Int) { toast("Voice: didn't catch that. Try again.") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        r.startListening(i)
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        head.start()
        panel.resume()
        if (!running) { running = true; Choreographer.getInstance().postFrameCallback(frame) }
    }

    override fun onPause() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
        head.stop()
        panel.pause()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        panel.destroy()
        analysisExecutor.execute { hands.close() }
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        /** Horizontal field of view of the back camera as shown on screen. */
        const val HFOV_DEG = 64.0
    }
}
