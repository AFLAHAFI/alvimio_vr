package com.alvimio.vision

import android.Manifest
import android.annotation.SuppressLint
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
import android.view.MotionEvent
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
import androidx.core.view.ViewCompat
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
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

class MainActivity : ComponentActivity(), PointerController.Listener {

    private lateinit var root: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var dimView: View
    private lateinit var worldLayer: FrameLayout
    private lateinit var screen: ScreenPanel
    private lateinit var keyboard: KeyboardPanel
    private lateinit var ring: AppRing
    private lateinit var cursor: CursorView
    private lateinit var splash: SplashView
    private lateinit var statusView: TextView
    private lateinit var toastView: TextView

    lateinit var screenPanel: WorldPanel
        private set
    lateinit var keyboardPanel: WorldPanel
        private set
    private val panels = ArrayList<WorldPanel>()

    private lateinit var head: HeadTracker
    private lateinit var hands: HandTracker
    private lateinit var pointer: PointerController
    private lateinit var updater: Updater

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    val mainHandler = Handler(Looper.getMainLooper())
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
    private var placedOnce = false

    private var handMode = "…"
    private var lastHandNs = 0L
    private var lastFrameNs = 0L
    private var hoverView: View? = null
    private val snapList = ArrayList<View>()
    private val rect = Rect()
    private var running = false
    private var grabbed: WorldPanel? = null
    private var resizeStart = 1f
    private var palmT = 0f
    private var palmPx = 0f
    private var palmPy = 0f

    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else splash.setMessage("Camera permission is needed. Allow it and reopen the app.")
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
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        hideSystemBars()

        head = HeadTracker(this)
        buildUi()
        updater = Updater(this)

        hands = HandTracker(this,
            onResult = { lm, labels, w, h -> mainHandler.post { onHands(lm, labels, w, h) } },
            onStatus = { s -> mainHandler.post { onHandStatus(s) } })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    ring.isOpen -> ring.hide()
                    keyboardPanel.shown -> closeKeyboard()
                    screen.goBack() -> {}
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
        }, mainHandler)

        // a web text box asked for the phone keyboard: hide it and show our VR keyboard instead
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            if (insets.isVisible(WindowInsetsCompat.Type.ime())) mainHandler.post {
                WindowInsetsControllerCompat(window, root).hide(WindowInsetsCompat.Type.ime())
                openKeyboard()
            }
            insets
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else camPerm.launch(Manifest.permission.CAMERA)

        mainHandler.postDelayed(object : Runnable {
            override fun run() { updateStatus(); mainHandler.postDelayed(this, 500) }
        }, 500)
        mainHandler.postDelayed({ updater.check(true) }, 4000)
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

        screen = ScreenPanel(this)
        worldLayer.addView(screen.view, FrameLayout.LayoutParams(dp(640), dp(380), Gravity.TOP or Gravity.START))
        // the screen takes about half the view by default, so the room stays visible around it
        screenPanel = WorldPanel(screen.view, 0.52f, 0.60f).apply { user = prefs.getFloat("scale", 1f) }

        keyboard = KeyboardPanel(this)
        worldLayer.addView(keyboard.view, FrameLayout.LayoutParams(dp(560), dp(330), Gravity.TOP or Gravity.START))
        keyboardPanel = WorldPanel(keyboard.view, 0.5f, 0.55f).apply { shown = false; user = prefs.getFloat("kscale", 1f) }
        keyboard.view.visibility = View.GONE
        // pinch-and-hold anywhere on the keyboard's empty area also grabs it
        keyboard.view.setOnTouchListener(dragListener { keyboardPanel })
        panels.add(screenPanel); panels.add(keyboardPanel)

        // head-locked HUD
        statusView = TextView(this).apply {
            textSize = 12f; setTextColor(0xD9FFFFFF.toInt()); gravity = Gravity.CENTER
            background = glass(this@MainActivity, 16f, 0xB30B101C.toInt(), 0x33FFFFFF)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        root.addView(statusView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(8) })

        val orb = round(this, "✋", 0xCC0B101C.toInt(), 18f) { ring.show(root.width / 2f, root.height / 2f) }
        root.addView(orb, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(10), 0, 0) })

        toastView = TextView(this).apply {
            textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; alpha = 0f
            background = glass(this@MainActivity, 18f, 0xE60B101C.toInt(), 0x5538E1FF)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        root.addView(toastView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(44) })

        ring = AppRing(this, listOf(
            AppRing.Item("🌐", "Browser", 0xFF3D7CFF.toInt()) { showScreen(0) },
            AppRing.Item("▶", "YouTube", 0xFFFF2D2D.toInt()) { showScreen(1) },
            AppRing.Item("💻", "Laptop Cast", 0xFF14B8D6.toInt()) { showScreen(2) },
            AppRing.Item("⌨", "Keyboard", 0xFF6C7385.toInt()) { openKeyboard() },
            AppRing.Item("🎯", "Recenter", 0xFF8B5CFF.toInt()) { recenter() },
            AppRing.Item("＋", "Bigger", 0xFF0F9D58.toInt()) { scalePanel(screenPanel, 1.15f) },
            AppRing.Item("－", "Smaller", 0xFFF5A623.toInt()) { scalePanel(screenPanel, 1f / 1.15f) },
            AppRing.Item("🌗", "Dim room", 0xFF555B6E.toInt()) { toggleDim() },
            AppRing.Item("🖐", "Hands", 0xFFFF4F9A.toInt()) { toggleSkeleton() },
            AppRing.Item("⬇", "Update", 0xFFFFB020.toInt()) { updater.updateNow() },
            AppRing.Item("ℹ", "Help", 0xFF2F5BD3.toInt()) { showHelp() },
            AppRing.Item("⏻", "Exit", 0xFFE50914.toInt()) { finish() }
        )) { }
        root.addView(ring.view, FrameLayout.LayoutParams(match))

        pointer = PointerController(root, this)
        cursor = CursorView(this, pointer).apply { showSkeleton = prefs.getBoolean("skeleton", true) }
        root.addView(cursor, FrameLayout.LayoutParams(match))

        splash = SplashView(this)
        root.addView(splash, FrameLayout.LayoutParams(match))

        setContentView(root)
    }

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
        mainHandler.removeCallbacks(hideToast)
        mainHandler.postDelayed(hideToast, ms)
    }
    private val hideToast = Runnable { toastView.animate().alpha(0f).setDuration(300).start() }

    private fun updateStatus() {
        val seen = System.nanoTime() - lastHandNs < 500_000_000L
        val n = pointer.hands.count { it.valid }
        val hand = if (seen) (if (n == 2) "✋✋ 2 hands" else "✋ Hand") else "· No hand"
        statusView.text = "ALVIMIO Vision   $hand   ·   $handMode"
    }

    private fun showHelp() {
        toast("☝ Point + hold = click · 🤏 Pinch = click · Pinch + move = scroll · Pinch + hold on screen = grab · Grab + other hand pinch = resize · 🖐 Open palm = apps · ✊ Fist = close", 7000)
    }

    private fun showScreen(tab: Int) {
        screen.showTab(tab)
        if (!screenPanel.shown) { screenPanel.shown = true; screen.view.visibility = View.VISIBLE }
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

    fun scalePanel(p: WorldPanel, f: Float) {
        p.user = (p.user * f).coerceIn(0.35f, 2.2f)
        savePanelScale(p)
    }

    private fun savePanelScale(p: WorldPanel) {
        prefs.edit().putFloat(if (p === keyboardPanel) "kscale" else "scale", p.user).apply()
    }

    fun openKeyboard() {
        if (keyboardPanel.shown) return
        keyboardPanel.shown = true
        keyboard.view.visibility = View.VISIBLE
        // place it below the screen, a little towards you
        keyboardPanel.yaw = screenPanel.yaw
        keyboardPanel.pitch = (screenPanel.pitch - 0.42).coerceAtLeast(-1.1)
        keyboardPanel.placed = true
    }

    fun closeKeyboard() {
        keyboardPanel.shown = false
        keyboard.view.visibility = View.GONE
    }

    fun typeText(s: String) = screen.typeText(s)
    fun typeKey(code: Int) = screen.typeKey(code)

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
                mainHandler.postDelayed({
                    splash.finish()
                    toast("🖐 Open your palm for apps · ☝ Point and hold to click", 4500)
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

    private fun onHands(lm: List<List<FloatArray>>, labels: List<String>, w: Int, h: Int) {
        if (lm.isNotEmpty()) lastHandNs = System.nanoTime()
        pointer.onHands(lm, labels, w, h)
    }

    // ------------------------------------------------------------------ frame loop

    private fun onFrame(nowNs: Long) {
        val dt = if (lastFrameNs == 0L) 0f else ((nowNs - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = nowNs
        if (root.width > 0) {
            if (head.ready) {
                head.matrix(rm)
                computeBasis()
                if (!placedOnce) { recenter(false); placedOnce = true }
            }
            for (p in panels) layoutPanel(p, dt)
        }
        pointer.onFrame(nowNs)
        updatePalmRing(dt)
        updateHover()
        cursor.invalidate()
    }

    private fun updatePalmRing(dt: Float) {
        if (pointer.palmOpen) {
            val near = hypot(pointer.palmX - palmPx, pointer.palmY - palmPy) < pointer.palmSize * 0.35f
            if (near) palmT += dt else { palmT = 0f; palmPx = pointer.palmX; palmPy = pointer.palmY }
            if (!ring.isOpen && palmT > 0.45f) { ring.show(pointer.palmX, pointer.palmY); vibrate(25) }
            if (ring.isOpen) ring.follow(pointer.palmX, pointer.palmY)
        } else palmT = 0f
        ring.tick(dt, pointer.palmOpen)
        cursor.palmHold = if (!ring.isOpen && pointer.palmOpen) (palmT / 0.45f).coerceIn(0f, 1f) else 0f
        cursor.palmHoldX = palmPx
        cursor.palmHoldY = palmPy
        cursor.palmHoldR = pointer.palmSize * 0.7f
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
        tmpA[0] = -fwd[0] * fwd[2]; tmpA[1] = -fwd[1] * fwd[2]; tmpA[2] = 1.0 - fwd[2] * fwd[2]
        rollRad = if (normalize(tmpA) < 1e-3) 0.0 else {
            cross(tmpA, up, tmpB)
            atan2(dot(tmpB, fwd), dot(tmpA, up))
        }
    }

    private fun focal(): Double = (root.width / 2.0) / tan(Math.toRadians(HFOV_DEG / 2.0))

    private fun fitScale(p: WorldPanel): Float {
        val v = p.view
        if (v.width == 0 || v.height == 0) return 1f
        return min(p.fitW * root.width / v.width, p.fitH * root.height / v.height)
    }

    private fun layoutPanel(p: WorldPanel, dt: Float) {
        val v = p.view
        if (!p.shown) return
        if (v.width == 0) return
        if (!head.ready) {
            // no rotation sensor: keep centred
            v.pivotX = v.width / 2f; v.pivotY = v.height / 2f
            val s = fitScale(p) * p.user
            v.scaleX = s; v.scaleY = s
            v.translationX = (root.width - v.width) / 2f + (p.yaw * 400).toFloat()
            v.translationY = (root.height - v.height) / 2f - (p.pitch * 400).toFloat()
            return
        }
        val cp = cos(p.pitch)
        tmpA[0] = sin(p.yaw) * cp; tmpA[1] = cos(p.yaw) * cp; tmpA[2] = sin(p.pitch)
        val cx = dot(tmpA, right)
        val cy = dot(tmpA, up)
        val cz = dot(tmpA, fwd)
        if (cz < 0.25) { if (v.visibility != View.INVISIBLE) v.visibility = View.INVISIBLE; return }
        if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
        val f = focal()
        val sx = root.width / 2.0 + f * cx / cz
        val sy = root.height / 2.0 - f * cy / cz
        val s = (fitScale(p) * p.user / cz).toFloat()
        v.pivotX = v.width / 2f
        v.pivotY = v.height / 2f
        v.translationX = (sx - v.width / 2.0).toFloat()
        v.translationY = (sy - v.height / 2.0).toFloat()
        v.scaleX = s
        v.scaleY = s
        v.rotation = Math.toDegrees(-rollRad).toFloat()

        // see-through while a hand is in front of it, so you can see your real hand
        val handOver = pointer.visible && handOverlaps(v) && grabbed !== p
        val target = if (handOver) 1f else 0f
        p.seeThrough += (target - p.seeThrough) * min(1f, dt * 8f)
        v.alpha = 1f - 0.45f * p.seeThrough
    }

    private fun handOverlaps(v: View): Boolean {
        if (!v.getGlobalVisibleRect(rect)) return false
        for (h in pointer.hands) {
            if (!h.valid) continue
            for (i in intArrayOf(0, 5, 9, 13, 17, 8)) if (rect.contains(h.x(i).toInt(), h.y(i).toInt())) return true
        }
        return false
    }

    fun recenter(showToast: Boolean = true) {
        screenPanel.yaw = headYaw
        screenPanel.pitch = headPitch.coerceIn(-0.7, 0.9)
        screenPanel.placed = true
        if (keyboardPanel.shown) {
            keyboardPanel.yaw = screenPanel.yaw
            keyboardPanel.pitch = (screenPanel.pitch - 0.42).coerceAtLeast(-1.1)
        }
        if (showToast) { toast("🎯 Screen moved in front of you"); vibrate(15) }
    }

    private fun movePanel(p: WorldPanel, dx: Float, dy: Float) {
        if (!head.ready) { p.yaw += dx / 400.0; p.pitch -= dy / 400.0; return }
        val f = focal()
        val c = cos(rollRad)
        val s = sin(rollRad)
        val ux = dx * c - dy * s
        val uy = dx * s + dy * c
        p.yaw += ux / f / max(cos(p.pitch), 0.3)
        p.pitch = (p.pitch - uy / f).coerceIn(-1.25, 1.25)
    }

    /** Drag listener for a panel's top bar; works for finger touch and hand pinch. */
    @SuppressLint("ClickableViewAccessibility")
    fun dragListener(get: () -> WorldPanel?): View.OnTouchListener {
        var lx = 0f
        var ly = 0f
        return View.OnTouchListener { v, e ->
            val p = get() ?: return@OnTouchListener false
            val pt = toRoot(v, e.x, e.y)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lx = pt[0]; ly = pt[1]; grab(p, true) }
                MotionEvent.ACTION_MOVE -> { movePanel(p, pt[0] - lx, pt[1] - ly); lx = pt[0]; ly = pt[1] }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> grab(p, false)
            }
            true
        }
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

    // ------------------------------------------------------------------ PointerController.Listener

    private fun collectSnap(v: View) {
        if (v.visibility != View.VISIBLE || v.alpha < 0.05f) return
        if (v.tag == SNAP) snapList.add(v)
        if (v is ViewGroup && v !is WebView) for (i in 0 until v.childCount) collectSnap(v.getChildAt(i))
    }

    private fun nearestSnap(x: Float, y: Float, slop: Int): View? {
        snapList.clear()
        collectSnap(if (ring.isOpen) ring.view else root)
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
        val v = when {
            pointer.pinching -> hoverView
            pointer.visible -> nearestSnap(pointer.x, pointer.y, dp(6))
            else -> null
        }
        if (v !== hoverView) {
            hoverView?.let { it.scaleX = 1f; it.scaleY = 1f }
            v?.let { it.scaleX = 1.15f; it.scaleY = 1.15f; vibrate(4) }
            hoverView = v
        }
        pointer.hovering = v != null
    }

    override fun snapTarget(x: Float, y: Float): PointF? {
        val v = nearestSnap(x, y, dp(22)) ?: return null
        if (!v.getGlobalVisibleRect(rect)) return null
        return PointF(rect.exactCenterX(), rect.exactCenterY())
    }

    override fun isOnSnap(x: Float, y: Float): Boolean = nearestSnap(x, y, dp(6)) != null

    override fun panelAt(x: Float, y: Float): WorldPanel? {
        if (ring.isOpen) return null
        // keyboard is on top of the screen when both overlap
        for (p in panels.reversed()) {
            if (!p.shown || p.view.visibility != View.VISIBLE) continue
            if (p.view.getGlobalVisibleRect(rect) && rect.contains(x.toInt(), y.toInt())) return p
        }
        return null
    }

    override fun grab(p: WorldPanel, on: Boolean) {
        grabbed = if (on) p else null
        val v = p.view
        if (on) {
            v.background = glass(this, if (p === keyboardPanel) 24f else 22f, 0xEB0A0F1A.toInt(), ACCENT)
            vibrate(12)
        } else {
            v.background = glass(this, if (p === keyboardPanel) 24f else 22f, 0xEB0A0F1A.toInt(), 0x47FFFFFF)
            savePanelScale(p)
        }
    }

    override fun grabMove(p: WorldPanel, dx: Float, dy: Float) = movePanel(p, dx, dy)

    override fun resize(p: WorldPanel, k: Float, start: Boolean) {
        if (start) { resizeStart = p.user; toast("↔ Pull hands apart = bigger, together = smaller", 1500); return }
        p.user = (resizeStart * k).coerceIn(0.35f, 2.2f)
    }

    override fun fist() {
        if (ring.isOpen) { ring.hide(); vibrate(20) }
    }

    override fun feedback(ms: Long) = vibrate(ms)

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
                screen.loadInBrowser("https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8"))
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
        screen.resume()
        if (!running) { running = true; Choreographer.getInstance().postFrameCallback(frame) }
    }

    override fun onPause() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
        head.stop()
        screen.pause()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        screen.destroy()
        analysisExecutor.execute { hands.close() }
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        /** Horizontal field of view of the back camera as shown on screen. */
        const val HFOV_DEG = 64.0
    }
}
