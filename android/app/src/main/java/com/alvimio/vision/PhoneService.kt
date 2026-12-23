package com.alvimio.vision

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The part of the phone window that needs shell rights. Shizuku starts it in its own process.
 * It opens one hidden display, starts the app you picked on it, and passes your taps to that display.
 * It does nothing else: no files, no settings, no other displays.
 */
@Keep
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "WrongConstant")
class PhoneService @Keep constructor(base: Context?) : IPhoneService.Stub() {

    @Keep constructor() : this(null)

    private val ctx: Context = Shell(base ?: system())
    private var vd: VirtualDisplay? = null
    private var id = -1
    private var down = 0L

    private class Shell(b: Context) : ContextWrapper(b) {
        override fun getPackageName() = PKG
        override fun getOpPackageName() = PKG
        @RequiresApi(31) override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(SHELL_UID).setPackageName(PKG).build()
        override fun getApplicationContext(): Context = this
    }

    private fun system(): Context {
        if (Looper.getMainLooper() == null) @Suppress("DEPRECATION") Looper.prepareMainLooper()
        val at = Class.forName("android.app.ActivityThread")
        val t = at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(t) as Context
    }

    override fun open(surface: Surface, w: Int, h: Int, dpi: Int): Int {
        close()
        // every wish is looked up by name in this phone's own DisplayManager; one that it does not know is left out
        val f = WISHES.sumOf { name -> flag(name) }
        val c = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
        val dm = c.newInstance(ctx)
        val d = dm.createVirtualDisplay("alvimio-phone", w, h, dpi, surface, f)
        vd = d
        id = d.display.displayId
        hideKeyboard()
        Log.i(TAG, "display $id ${w}x$h")
        return id
    }

    private fun flag(name: String): Int = try {
        DisplayManager::class.java.getDeclaredField("VIRTUAL_DISPLAY_FLAG_$name").apply { isAccessible = true }.getInt(null)
    } catch (_: Throwable) { Log.i(TAG, "no $name on Android ${Build.VERSION.SDK_INT}"); 0 }

    /** The phone's own keyboard would pop up over the VR view; we have our own. */
    private fun hideKeyboard() {
        try {
            val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            try { wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, id, 2) }
            catch (_: NoSuchMethodException) { wm.javaClass.getMethod("setShouldShowIme", Int::class.java, Boolean::class.java).invoke(wm, id, false) }
        } catch (e: Throwable) { Log.w(TAG, "keyboard policy", e) }
    }

    override fun launch(component: String): String {
        if (id < 0) return "no display"
        if (!Regex("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+").matches(component)) return "bad name"
        val p = ProcessBuilder("am", "start", "--display", "$id", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", component).redirectErrorStream(true).start()
        val o = p.inputStream.bufferedReader().readText()
        p.waitFor(8, TimeUnit.SECONDS)
        Log.i(TAG, o)
        return if ("Error" in o || "Exception" in o) o.lines().firstOrNull { "Error" in it || "Exception" in it } ?: o else ""
    }

    private val im: Any by lazy { ctx.getSystemService(Context.INPUT_SERVICE) as InputManager }
    private val inject by lazy { InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java) }
    private val setDisplay by lazy { InputEvent::class.java.getMethod("setDisplayId", Int::class.java) }

    private fun send(e: InputEvent): Boolean = try { setDisplay.invoke(e, id); inject.invoke(im, e, 0) as Boolean } catch (t: Throwable) { Log.w(TAG, "inject", t); false }

    override fun touch(action: Int, x: Float, y: Float) {
        if (id < 0) return
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val pp = MotionEvent.PointerProperties().apply { this.id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val pc = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 1f }
        val e = MotionEvent.obtain(down, now, action, 1, arrayOf(pp), arrayOf(pc), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        send(e); e.recycle()
    }

    override fun key(code: Int) {
        val now = SystemClock.uptimeMillis()
        for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) send(KeyEvent(now, now, a, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
    }

    override fun text(s: String): Boolean {
        val ev = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(s.toCharArray()) ?: return false
        for (e in ev) send(e)
        return true
    }

    override fun close() { try { vd?.release() } catch (_: Throwable) {}; vd = null; id = -1 }
    override fun destroy() { close(); exitProcess(0) }

    companion object {
        /** What the hidden display must do. */
        private val WISHES = listOf(
            "PUBLIC", "PRESENTATION", "OWN_CONTENT_ONLY",       // a second screen that shows only what we start on it
            "SUPPORTS_TOUCH", "TOUCH_FEEDBACK_DISABLED",        // takes our taps, without the phone's click sound
            "ROTATES_WITH_CONTENT", "DESTROY_CONTENT_ON_REMOVAL", // turns with the app, and closes the app with the window
            "TRUSTED", "OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED",  // works beside the phone's own screen
            "OWN_FOCUS", "DEVICE_DISPLAY_GROUP")                // typing here does not disturb the main screen
        private const val TAG = "PhoneService"; private const val PKG = "com.android.shell"; private const val SHELL_UID = 2000
    }
}
