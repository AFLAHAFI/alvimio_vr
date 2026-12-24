package com.alvimio.vision

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session
import java.io.File
import java.util.EnumSet
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Starts everything: permissions, camera tracking, the GL view, sound, voice and files. */
class MainActivity : ComponentActivity() {

    val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var gl: GLSurfaceView
    private lateinit var world: World
    private lateinit var splash: SplashView
    private lateinit var orb: View
    private lateinit var state: TextView
    private var sized = false
    private var blackFixes = 0
    val memory: Long by lazy { ActivityManager.MemoryInfo().also { (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }.totalMem }
    lateinit var head: HeadTracker
        private set
    private lateinit var updater: Updater

    private var session: Session? = null
    private var askedArInstall = false
    private var arOff = false
    private var tracking = false
    private var checks = 0
    private var resumed = false
    private var recognizer: SpeechRecognizer? = null
    private var pendingLang: String? = null
    private var clickSound: AudioTrack? = null
    private val prefs by lazy { getSharedPreferences("vision", MODE_PRIVATE) }

    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startTracking() else splash.setMessage("ALVIMIO Vision needs the camera. Allow it in the phone settings, then open the app again.")
    }
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val l = pendingLang; pendingLang = null
        if (ok && l != null) listen(l) else toast("Voice typing needs the microphone")
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // ALT_FOCUSABLE_IM: the phone's own keyboard may never cover the VR view
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        hideBars()
        head = HeadTracker(this)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        gl = GLSurfaceView(this)
        gl.setEGLContextClientVersion(3)
        gl.setEGLConfigChooser(Chooser { world.tier.samples })
        gl.preserveEGLContextOnPause = true
        world = World(this, gl, mainHandler)
        world.startTier(memory, if (BuildConfig.DEBUG) intent.getStringExtra("mode") else null)
        @Suppress("DEPRECATION") android.graphics.Point().also { windowManager.defaultDisplay.getRealSize(it); world.full[0] = maxOf(it.x, it.y); world.full[1] = minOf(it.x, it.y) }
        gl.setRenderer(world)
        gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY // see beat
        val fill = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(gl, FrameLayout.LayoutParams(fill, fill))
        root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            @Suppress("DEPRECATION") val r = windowManager.defaultDisplay.rotation
            if (r != world.rotation) { world.rotation = r; world.gl { world.turned() } }
            if (v.width > v.height && (!sized || world.full[0] != v.width || world.full[1] != v.height)) { sized = true; world.full[0] = v.width; world.full[1] = v.height; world.applyScale() }
        }
        gl.setOnTouchListener { v, e -> finger(v, e); true }

        // small button for use without hands
        orb = pill(this, "☰", 18f) { world.gl { world.toggleRing() } }.apply { background = glass(this@MainActivity, 22f, 0x800B101C.toInt(), 0x33FFFFFF); setPadding(0, 0, 0, 0) }
        root.addView(orb, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(10), 0, 0) })
        state = pill(this, "✋ …", 13f) { showReport() }.apply { background = glass(this@MainActivity, 22f, 0x800B101C.toInt(), 0x33FFFFFF) }
        root.addView(state, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44), Gravity.TOP or Gravity.START).apply { setMargins(dp(64), dp(10), 0, 0) })
        splash = SplashView(this)
        root.addView(splash, FrameLayout.LayoutParams(fill, fill))
        setContentView(root)

        updater = Updater(this, root)
        makeClick()
        thread(isDaemon = true) { world.words = Words(assets.open("words.txt").bufferedReader().use { it.readLines() }) }
        if (BuildConfig.DEBUG) intent.getStringExtra("demo")?.let { world.demo = Demo(it) }
        if (BuildConfig.DEBUG) intent.getStringExtra("open")?.let { world.openFirst = it; ArTracker.slide = "slide" in it }
        if (BuildConfig.DEBUG && intent.getBooleanExtra("noar", false)) arOff = true
        if (BuildConfig.DEBUG && intent.getBooleanExtra("light", false)) world.light = true

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { world.gl { world.toggleRing() } } })
        if (Build.VERSION.SDK_INT >= 29) (getSystemService(POWER_SERVICE) as PowerManager).addThermalStatusListener(mainExecutor) { s -> world.hot = s >= PowerManager.THERMAL_STATUS_SEVERE }
        if (has(Manifest.permission.CAMERA)) startTracking() else camPerm.launch(Manifest.permission.CAMERA)
        mainHandler.postDelayed({ updater.check(true) }, 9000)
    }

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ camera tracking

    /** ARCore when the phone supports it; otherwise camera and gyro. */
    private fun startTracking() {
        if (tracking || !has(Manifest.permission.CAMERA)) return
        if (arOff || world.tier == Tier.LITE) { useGyro(null); return }
        splash.setMessage("Checking the phone…")
        val a = try { ArCoreApk.getInstance().checkAvailability(this) } catch (e: Exception) { Log.w(TAG, "ar", e); useGyro(null); return }
        if (a.isTransient && checks++ < 20) { mainHandler.postDelayed({ startTracking() }, 250); return }
        if (!a.isSupported) { useGyro(if (head.hasGyro) "This phone has no ARCore. The camera picture keeps the windows in place." else "This phone has no ARCore and no gyro, so windows keep their direction only"); return }
        try {
            if (ArCoreApk.getInstance().requestInstall(this, !askedArInstall) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) { askedArInstall = true; return } // continues in onResume
            val s = Session(this)
            s.configure(Config(s).apply {
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                focusMode = Config.FocusMode.AUTO // hands are close
                planeFindingMode = Config.PlaneFindingMode.DISABLED
                lightEstimationMode = Config.LightEstimationMode.DISABLED
                depthMode = Config.DepthMode.DISABLED
                instantPlacementMode = Config.InstantPlacementMode.DISABLED
                cloudAnchorMode = Config.CloudAnchorMode.DISABLED
            })
            val f = CameraConfigFilter(s).setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
            s.getSupportedCameraConfigs(f).minByOrNull { val z = it.imageSize; kotlin.math.abs(z.width * z.height - 640 * 480) }?.let { s.cameraConfig = it }
            if (world.light) s.getSupportedCameraConfigs(CameraConfigFilter(s)).also { l -> Log.i(TAG, "cameras " + l.joinToString { "${it.imageSize} ${it.textureSize} ${it.fpsRange}" }) }.minByOrNull { it.textureSize.width * it.textureSize.height * 10L + it.imageSize.width }?.let { s.cameraConfig = it }
            session = s
            tracking = true
            splash.setMessage("Look around slowly…")
            world.use { ArTracker(this, head, s) }
            if (resumed) resumeSession()
        } catch (e: Throwable) { Log.w(TAG, "ARCore not usable", e); session = null; tracking = false; useGyro("ARCore could not start, using the gyro") }
    }

    private fun useGyro(why: String?) {
        if (why != null) arOff = true
        tracking = true
        splash.setMessage("Starting camera…")
        world.use { GyroTracker(this, this, head, mainHandler) { m -> runOnUiThread { splash.setMessage("Camera error: $m"); toast("Camera error: $m", 6000) } } }
        if (why != null) mainHandler.postDelayed({ toast(why, 6000) }, 3000)
    }

    private fun resumeSession() {
        try { session?.resume() } catch (e: Exception) { Log.w(TAG, "resume", e); session?.close(); session = null; tracking = false; useGyro("The camera is busy, using the gyro") }
    }

    /** The graphics were lost while the app was in the background. */
    fun restartTracking() {
        val s = session
        if (s != null) world.use { ArTracker(this, head, s) } else if (tracking) useGyro(null)
    }

    /** Leaves ARCore and starts again with what the mode now asks for. */
    private fun changeTracking() = world.gl {
        world.dropTracker()
        mainHandler.post { session?.let { try { it.pause() } catch (_: Exception) {}; it.close() }; session = null; tracking = false; startTracking() }
    }

    fun tierChanged() {
        val ar = world.tier != Tier.LITE && !arOff
        if (ar != (session != null)) changeTracking()
    }

    /** The camera works but its picture does not reach the screen: make it again, then try the other way. */
    fun cameraBlack() {
        blackFixes++
        if (blackFixes == 1) restartTracking()
        else if (blackFixes == 2 && session != null) { arOff = true; changeTracking(); toast("ARCore gives a black picture on this phone, using the gyro", 6000) }
    }

    @SuppressLint("SetTextI18n")
    fun status(hands: Int, fps: Int) { state.text = (if (hands > 0) "✋ Hand found" else "✋ Show your hand") + "  ·  $fps fps" }

    /** Plain Android text, so it can be read and sent even when nothing else works. */
    fun showReport() = world.gl {
        val r = world.report()
        mainHandler.post {
            if (isFinishing) return@post
            val t = "ALVIMIO Vision ${BuildConfig.VERSION_NAME}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${"%.1f".format(memory / 1e9)} GB\n$r\nCamera fixes: $blackFixes"
            AlertDialog.Builder(this).setTitle("Report").setMessage(t)
                .setPositiveButton("Share") { _, _ -> try { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), "Share report")) } catch (_: Exception) {} }
                .setNegativeButton("Close", null).show()
        }
    }

    // ------------------------------------------------------------------ rhythm

    /** Asks for a picture in an even rhythm. Drawing without pause would take the GPU away from the hand tracking. */
    private var lastBeat = 0L
    private val beat = object : Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if (!resumed) return
            Choreographer.getInstance().postFrameCallback(this)
            if (t - lastBeat >= world.periodNs - 4_000_000L) { lastBeat = t; gl.requestRender() }
        }
    }

    fun ready(ar: Boolean) {
        splash.finish()
        Log.i(TAG, "ready ar=$ar")
        toast(if (ar) "🖐 Hold up your open hand to see your apps" else "🖐 Hold up your open hand for apps", 5000)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hideBars(); head.start()
        if (session != null) resumeSession() else if (!tracking) startTracking()
        gl.onResume()
        Choreographer.getInstance().removeFrameCallback(beat); Choreographer.getInstance().postFrameCallback(beat)
        world.pause(false)
        updater.resumed()
    }

    override fun onPause() {
        resumed = false
        world.gl { world.saveAll() }
        world.pause(true)
        gl.onPause()
        session?.pause()
        head.stop()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        recognizer?.destroy(); world.shutdown(); session?.close(); clickSound?.release(); pops.forEach { it?.release() }
        super.onDestroy()
        if (isFinishing) mainHandler.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400) // frees all pages and GPU memory at once
    }

    // ------------------------------------------------------------------ screen and finger

    private fun hideBars() = WindowInsetsControllerCompat(window, window.decorView).run {
        hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(f: Boolean) { super.onWindowFocusChanged(f); if (f) hideBars() }

    private fun finger(v: View, e: MotionEvent) {
        val x = e.x / v.width * 2 - 1; val y = 1 - e.y / v.height * 2
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> world.gl { world.touch(x, y, true) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> world.gl { world.touch(x, y, false) }
            MotionEvent.ACTION_POINTER_DOWN -> world.gl { world.touch(x, y, false); world.toggleRing() }
        }
    }

    fun boxChanged(on: Boolean) { orb.visibility = if (on) View.GONE else View.VISIBLE; state.visibility = orb.visibility }
    fun toast(s: String, ms: Long = 2600) = world.toast(s, ms)
    fun updateApp() = updater.updateNow()

    // ------------------------------------------------------------------ feedback

    @Suppress("DEPRECATION")
    private val vib by lazy { getSystemService(VIBRATOR_SERVICE) as? Vibrator }
    fun vibrate(ms: Long) { try { vib?.vibrate(VibrationEffect.createOneShot(ms, if (ms < 8) 40 else 110)) } catch (_: Throwable) {} }

    private fun makeClick() {
        try {
            val n = 48000 * 28 / 1000
            val d = ShortArray(n) { i -> val t = i / 48000.0; (sin(2 * PI * 1500 * t) * exp(-t * 190) * 9000).toInt().toShort() }
            clickSound = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build().apply { write(d, 0, n) }
        } catch (e: Exception) { Log.w(TAG, "click sound", e) }
    }

    // three sounds for the game: a balloon, a star, a bomb
    private val pops = arrayOfNulls<AudioTrack>(3)

    private fun popSound(k: Int): AudioTrack {
        val rnd = java.util.Random(4); val n = 48000 * intArrayOf(90, 260, 330)[k] / 1000; var low = 0.0
        val d = ShortArray(n) { i -> val t = i / 48000.0
            val v = when (k) {
                0 -> (rnd.nextGaussian() * 0.35 * exp(-t * 130) + sin(2 * PI * (900 * t - 3200 * t * t)) * exp(-t * 55))
                1 -> (if (t < 0.08) sin(2 * PI * 1047 * t) else sin(2 * PI * 1568 * t)) * exp(-(t % 0.08) * 9) * 0.8 * exp(-t * 4)
                else -> { low += (rnd.nextGaussian() - low) * 0.09; low * 2.6 * exp(-t * 11) + sin(2 * PI * (110 * t - 90 * t * t)) * exp(-t * 9) }
            }
            (v.coerceIn(-1.0, 1.0) * 12000).toInt().toShort() }
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build().apply { write(d, 0, n) }
    }

    /** [kind]: 0 balloon, 1 star, 2 bomb. The pitch climbs with every pop in a row. */
    fun pop(kind: Int, row: Int) { mainHandler.post { try {
        val s = pops[kind] ?: popSound(kind).also { pops[kind] = it }
        s.stop(); s.reloadStaticData(); s.playbackRate = (48000 * (1 + 0.05f * minOf(row, 12))).toInt(); s.play()
    } catch (e: Exception) { Log.w(TAG, "pop", e) } } }

    fun click() { mainHandler.post { try { clickSound?.run { stop(); reloadStaticData(); play() } } catch (_: Exception) {} } }

    // ------------------------------------------------------------------ voice

    fun listen(lang: String) {
        if (!has(Manifest.permission.RECORD_AUDIO)) { pendingLang = lang; micPerm.launch(Manifest.permission.RECORD_AUDIO); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { toast("This phone has no voice recognition"); return }
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(this); recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) = toast(if (lang == "ml-IN") "🎤 പറയൂ…" else "🎤 Listening…", 6000)
            override fun onResults(b: Bundle?) { val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(); if (t.isNullOrBlank()) toast("I did not catch that") else world.heard(t) }
            override fun onError(e: Int) = toast("I did not catch that. Try again.")
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) {}
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
    }

    // ------------------------------------------------------------------ files

    /** Saves a photo or model where the phone's own apps can find it. Returns the place in words. */
    fun saveFile(name: String, mime: String, data: ByteArray, photo: Boolean): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val dir = if (photo) Environment.DIRECTORY_PICTURES + "/ALVIMIO Vision" else Environment.DIRECTORY_DOWNLOADS + "/ALVIMIO Vision"
            val v = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime); put(MediaStore.MediaColumns.RELATIVE_PATH, dir) }
            val u = contentResolver.insert(if (photo) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("no storage")
            contentResolver.openOutputStream(u)!!.use { it.write(data) }
            return dir
        }
        val d = getExternalFilesDir(if (photo) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) ?: filesDir
        File(d, name).writeBytes(data)
        return "Android/data/$packageName"
    }

    /** Smooth edges (4x MSAA) when the phone has them, plain otherwise. */
    private class Chooser(val most: () -> Int) : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, d: EGLDisplay): EGLConfig {
            for (s in intArrayOf(4, 2, 0)) if (s <= most()) for (depth in intArrayOf(24, 16)) {
                val a = intArrayOf(EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, depth, EGL10.EGL_RENDERABLE_TYPE, 0x40,
                    EGL10.EGL_SAMPLE_BUFFERS, if (s > 0) 1 else 0, EGL10.EGL_SAMPLES, s, EGL10.EGL_NONE)
                val n = IntArray(1); val c = arrayOfNulls<EGLConfig>(1)
                if (egl.eglChooseConfig(d, a, c, 1, n) && n[0] > 0) return c[0]!!
            }
            throw IllegalStateException("no graphics config")
        }
    }

    companion object { private const val TAG = "Vision" }
}
