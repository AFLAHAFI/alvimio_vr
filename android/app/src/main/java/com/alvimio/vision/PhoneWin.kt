package com.alvimio.vision

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.net.Uri
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import rikka.shizuku.Shizuku

/** Connection to the helper that Shizuku runs. Main thread, except [io]. */
class PhoneLink(private val world: World) {
    enum class State { NO_APP, NOT_RUNNING, ASK, CONNECTING, READY }

    @Volatile var state = State.NOT_RUNNING
        private set
    @Volatile var svc: IPhoneService? = null
        private set
    /** Calls to the helper run here, in order. */
    val io = Executors.newSingleThreadExecutor()
    var changed: () -> Unit = {}

    private val args = Shizuku.UserServiceArgs(ComponentName(world.act.packageName, PhoneService::class.java.name))
        .daemon(false).processNameSuffix("phone").debuggable(false).version(3)

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(n: ComponentName?, b: IBinder?) { svc = IPhoneService.Stub.asInterface(b); set(if (svc != null) State.READY else State.NOT_RUNNING) }
        override fun onServiceDisconnected(n: ComponentName?) { svc = null; set(State.NOT_RUNNING) }
    }
    private val perm = Shizuku.OnRequestPermissionResultListener { _, r -> if (r == PackageManager.PERMISSION_GRANTED) bind() else set(State.ASK) }
    private val alive = Shizuku.OnBinderReceivedListener { check() }
    private val gone = Shizuku.OnBinderDeadListener { svc = null; check() }

    init { Shizuku.addRequestPermissionResultListener(perm); Shizuku.addBinderReceivedListenerSticky(alive); Shizuku.addBinderDeadListener(gone); check() }

    private fun set(s: State) { state = s; world.gl { changed() } }

    fun check() {
        world.main.post {
            if (svc != null) return@post
            if (!ping()) { set(if (installed()) State.NOT_RUNNING else State.NO_APP); return@post }
            try { if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) bind() else set(State.ASK) } catch (e: Exception) { Log.w("PhoneLink", "check", e); set(State.NOT_RUNNING) }
        }
    }

    private fun ping() = try { Shizuku.pingBinder() } catch (_: Throwable) { false }
    private fun installed() = try { world.act.packageManager.getPackageInfo(SHIZUKU, 0); true } catch (_: Exception) { false }

    private fun bind() { if (state == State.CONNECTING) return; set(State.CONNECTING); try { Shizuku.bindUserService(args, conn) } catch (e: Throwable) { Log.e("PhoneLink", "bind", e); set(State.ASK) } }

    /** The one button on the set-up page. */
    fun next() = world.main.post {
        val pm = world.act.packageManager
        when (state) {
            State.NO_APP -> try { world.act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHIZUKU"))) } catch (_: Exception) { world.act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))) }
            State.NOT_RUNNING -> pm.getLaunchIntentForPackage(SHIZUKU)?.let { world.act.startActivity(it) }
            State.ASK -> try { Shizuku.requestPermission(7) } catch (e: Throwable) { Log.w("PhoneLink", "ask", e); check() }
            else -> check()
        }
    }

    fun close() {
        Shizuku.removeRequestPermissionResultListener(perm); Shizuku.removeBinderReceivedListener(alive); Shizuku.removeBinderDeadListener(gone)
        io.execute { try { svc?.close() } catch (_: Exception) {} }
        world.main.post { try { if (svc != null) Shizuku.unbindUserService(args, conn, true) } catch (_: Throwable) {}; svc = null }
        io.shutdown()
    }

    companion object { const val SHIZUKU = "moe.shizuku.privileged.api" }
}

/** Your phone's apps in a floating window: a home page with all apps, and the app you open. */
class PhoneWin(world: World, val wide: Boolean) : CanvasWin(world, "phone", "Phone", "@phone", if (wide) 0.8f else 0.36f, if (wide) 1440 else 810, if (wide) 810 else 1440), Typing {
    override val maxW = if (wide) 3f else 1.8f
    override val minW = if (wide) 0.3f else 0.16f
    private val link = PhoneLink(world).also { it.changed = { dirty = true } }
    private val screen = ExtTex(pxW, pxH, world.main)
    @Volatile private var opened = false
    @Volatile private var showApp = false
    private var wasShown = false
    private class App(val name: String, val comp: String, val pic: Bitmap)
    @Volatile private var apps: List<App> = emptyList()
    private var scroll = 0f; private var grabY = 0f; private var grabS = 0f; private var moved = false
    private var maxScroll = 0f

    override val content: ExtTex? get() = if (showApp && screen.ready) screen else canvas.tex
    override val slop get() = 10f
    override val glass: Boolean get() = !showApp

    init {
        bars = listOf(BarBtn("@back") { if (showApp) io { it.key(KeyEvent.KEYCODE_BACK) } }, BarBtn("@home") { showApp = false; dirty = true },
            BarBtn("@keys") { world.openKeyboard(this) }, BarBtn(if (wide) "@phone" else "@turned") { world.openPhone(!wide) })
        thread(isDaemon = true) { load() }
    }

    private fun load() {
        val pm = world.act.packageManager
        val l = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        apps = l.filter { it.activityInfo.packageName != world.act.packageName }.mapNotNull {
            try {
                val d = it.loadIcon(pm); val b = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, 120, 120); d.draw(Canvas(b))
                App(it.loadLabel(pm).toString(), it.activityInfo.packageName + "/" + it.activityInfo.name, b)
            } catch (_: Exception) { null }
        }.sortedBy { it.name.lowercase() }
        dirty = true
    }

    private fun io(f: (IPhoneService) -> Unit) { val s = link.svc ?: return; try { link.io.execute { try { f(s) } catch (e: Exception) { Log.w("PhoneWin", "call", e) } } } catch (_: Exception) {} }

    private fun start(a: App) {
        world.toast("Opening ${a.name}…")
        io { s ->
            if (!opened) opened = s.open(screen.surface, pxW, pxH, if (wide) 240 else 320) >= 0
            val err = s.launch(a.comp)
            world.gl { if (err.isEmpty()) { showApp = true; title = a.name; barDirty = true } else world.toast("${a.name}: $err", 5000) }
        }
    }

    override fun refresh(dt: Float) {
        if (dirty) relayout()
        screen.update()
        if (showApp != wasShown) { wasShown = showApp; if (!showApp) { title = "Phone"; barDirty = true } }
        super.refresh(dt)
    }

    private fun relayout() {
        if (link.state != PhoneLink.State.READY) {
            btns = listOf(Btn(RectF(pxW / 2f - 260, pxH * 0.68f, pxW / 2f + 260, pxH * 0.68f + 120), "", when (link.state) {
                PhoneLink.State.NO_APP -> "Get Shizuku"; PhoneLink.State.NOT_RUNNING -> "Open Shizuku"; PhoneLink.State.ASK -> "Allow"; else -> "Connecting…" }, Ui.BLUE) { link.next() })
            return
        }
        val n = if (wide) 8 else 4
        val cw = pxW.toFloat() / n; val ch = 205f
        maxScroll = max(0f, 130 + ((apps.size + n - 1) / n) * ch - pxH + 30)
        scroll = scroll.coerceIn(0f, maxScroll)
        btns = apps.mapIndexedNotNull { i, a ->
            val x = (i % n) * cw; val y = 130 + (i / n) * ch - scroll
            if (y < 60 || y > pxH - 90) null else Btn(RectF(x + 8, y + 6, x + cw - 8, y + ch - 6), "", a.name, 0x00000000, false, { false }, a.pic) { start(a) }
        }
    }

    override fun paint(c: Canvas) {
        Ui.glass(c, pxW.toFloat(), pxH.toFloat())
        val x = pxW / 2f
        if (link.state != PhoneLink.State.READY) {
            Icons.draw(c, "phone", x, pxH * 0.14f, 150f)
            Ui.center(c, "Your phone apps in VR", x, pxH * 0.26f, 52f, Ui.INK, pxW - 60f)
            val t = when (link.state) {
                PhoneLink.State.NO_APP -> listOf("This window needs the free app Shizuku.", "1. Get Shizuku from the Play Store", "2. In it, choose Wireless debugging", "    and follow its steps", "3. Press Start, then come back here")
                PhoneLink.State.NOT_RUNNING -> listOf("Shizuku is not running.", "Open it and press Start,", "then come back here.", "After a phone restart you must", "start it again.")
                PhoneLink.State.ASK -> listOf("Shizuku is ready.", "Press Allow, then confirm", "in the box that Shizuku shows.")
                else -> listOf("Connecting…") }
            t.forEachIndexed { i, s -> Ui.center(c, s, x, pxH * 0.36f + i * 54, 36f, if (i == 0) Ui.INK else Ui.MUTED, pxW - 50f) }
            for (b in btns) paintBtn(c, b, 46f)
            Ui.center(c, "Shizuku gives strong access to your phone.", x, pxH * 0.9f, 28f, Ui.MUTED, pxW - 40f)
            Ui.center(c, "Turn Wireless debugging off when you are done.", x, pxH * 0.9f + 38, 28f, Ui.MUTED, pxW - 40f)
            return
        }
        for (b in btns) paintBtn(c, b)
        Ui.fill.color = 0xFF323F4B.toInt(); c.drawRect(0f, 0f, pxW.toFloat(), 118f, Ui.fill)
        Ui.left(c, "Apps", 36f, 62f, 58f)
        if (apps.isEmpty()) Ui.center(c, "Loading apps…", x, pxH / 2f, 40f, Ui.MUTED)
        if (maxScroll > 1) { val h = pxH * pxH / (pxH + maxScroll); val y = (pxH - h) * scroll / maxScroll; Ui.rr(c, RectF(pxW - 12f, y + 6, pxW - 4f, y + h - 6), 4f, 0x55FFFFFF) }
    }

    // touch goes to the app, or scrolls the home page
    private var owner = -1
    @Volatile private var mx = 0f; @Volatile private var my = 0f; @Volatile private var mq = false
    override fun snap(px: Float, py: Float): FloatArray? = null
    override fun clickable(px: Float, py: Float) = showApp || super.clickable(px, py)
    override fun press(pid: Int, px: Float, py: Float) {
        if (owner >= 0) return
        owner = pid
        if (showApp) { io { it.touch(MotionEvent.ACTION_DOWN, px, py) }; return }
        grabY = py; grabS = scroll; moved = false
        super.press(pid, px, py)
    }
    override fun drag(pid: Int, px: Float, py: Float) {
        if (pid != owner) return
        if (showApp) { mx = px; my = py; if (!mq) { mq = true; io { mq = false; it.touch(MotionEvent.ACTION_MOVE, mx, my) } }; return }
        if (abs(py - grabY) > 30) moved = true
        if (moved) { scroll = (grabS + grabY - py).coerceIn(0f, maxScroll); downOn[pid] = null; dirty = true }
    }
    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) {
        if (pid != owner) return
        owner = -1
        if (showApp) { mq = false; io { it.touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, px, py) }; return }
        super.release(pid, px, py, cancel || moved)
    }

    override fun typeText(s: String) { io { if (!it.text(s)) world.toast("This text cannot be typed into phone apps") } }
    override fun backspace(n: Int) { io { s -> repeat(n) { s.key(KeyEvent.KEYCODE_DEL) } } }
    override fun enter() { io { it.key(KeyEvent.KEYCODE_ENTER) } }
    fun recheck() = link.check()
    /** Debug: opens an app by its name. */
    fun test(n: String) { val a = apps.firstOrNull { it.name == n }; if (a != null && link.state == PhoneLink.State.READY) start(a) else Log.i("AVDEMO", "PHONE not ready: ${link.state} ${apps.size}") }

    override fun free() { super.free(); link.close(); world.main.postDelayed({ world.gl { screen.free() } }, 600) }
}
