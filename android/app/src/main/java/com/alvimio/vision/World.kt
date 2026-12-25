package com.alvimio.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Everything you see. Runs on the GL thread: tracking, hands, windows, drawing.
 * Web pages and phone apps draw into GPU textures by themselves, so this loop stays light.
 */
class World(val act: MainActivity, private val gl: GLSurfaceView, val main: Handler) : GLSurfaceView.Renderer, Host {
    override val eye = Eye()
    private val all = ArrayList<GlWin>()
    override val wins: List<Win> get() = all
    private var dock: DockWin? = null
    private var lib: LibWin? = null
    override val front = ArrayList<GlWin>()
    /** The app library is open, or the balloon game runs: other windows do not react. */
    override val only: Boolean get() = lib != null || game.running || scan != null
    private var scan: Scan? = null
    private var scanTex: CanvasTex? = null; private var scanA = 0f; private var scanNs = 0L
    private var dots = 0; private var dotN = 0; private var dotOf: FloatArray? = null; private var dotA = 0f
    private lateinit var pDot: Prog
    val game = Balloons()
    val studio = Studio({ eye }, { toast(it) })
    override val air: AirTool get() = studio
    private val prefs = act.getSharedPreferences("vision", Context.MODE_PRIVATE)

    private val engine = HandEngine(act) { s -> if (s == "FAIL") main.post { toast("Hand tracking could not start. Touch still works.", 5000) } }
    private val hands = HandSet()
    private val inter = Interaction(this)
    private var seen: HandEngine.Result? = null
    var demo: Demo? = null
    var openFirst = ""
    /** Debug: as little work as possible, so that ARCore gets enough time in the slow test emulator. */
    var light = false
    val ready: Boolean get() = placed
    fun corner(sx: Int, sy: Int): FloatArray? { val w = all.firstOrNull { it is WebWin } ?: return null; return eye.project(w.pos + w.b.off(sx * (w.w / 2 + 0.02f), if (sy > 0) w.outTop + 0.02f else -w.outBot - 0.02f)) }
    fun testPhoto(b: Bitmap, f: (HandEngine.Result) -> Unit) = engine.testPhoto(b, f)

    @Volatile private var tracker: Tracker? = null
    private var W = 1; private var H = 1
    @Volatile var rotation = android.view.Surface.ROTATION_90
    private var placed = false
    private var bornNs = 0L
    private var calmF = V3(); private var calmNs = 0L
    private var lastNs = 0L
    private var home = V3(); private var homeYaw = 0f
    @Volatile var words: Words? = null

    // look
    private var room = prefs.getInt("room", 0) // 0 real, 1 dim, 2 space
    private var roomA = 0f
    private var dimA = 1f
    private var libA = 1f // the windows step back while the library is open
    private var spaceFrom = V3()
    @Volatile var box = false
        private set
    private var lines = prefs.getBoolean("lines", false)
    private var shoot = false

    // speed control
    private val pace = Pace().apply { level = prefs.getInt("level21", 1).coerceIn(0, Pace.LAST) }
    @Volatile var tier = Tier.NORMAL
        private set
    /** 60 pictures a second are possible right now. Taken away when the phone cannot hold it. */
    private var fast = true
    /** Time between two pictures, read by the activity that asks for them. */
    @Volatile var periodNs = 33_300_000L
        private set
    /** A screen with few pixels: pages are laid out larger. */
    val small: Boolean get() = full[1] in 1..1000
    private var fpsN = 0; private var fpsT = 0L; private var fps = 0
    @Volatile var hot = false
    var full = IntArray(2)

    fun gl(f: () -> Unit) = gl.queueEvent(f)

    // ------------------------------------------------------------------ GL setup

    private lateinit var pBg: Prog; private lateinit var pWin: Prog; private lateinit var pFrame: Prog; private lateinit var pCap: Prog
    private lateinit var pCur: Prog; private lateinit var pObj: Prog; private lateinit var pStar: Prog; private lateinit var pSky: Prog; private lateinit var pHand: Prog
    private var hp = emptyArray<HandPic>()
    private var quad = 0
    private var stars = 0
    private val capBuf = floats(2 * Hand.BONES.size / 2 * 6 * 7)
    private var capVbo = 0
    private var capN = 0
    private val meshes = IdentityHashMap<Mesh, GlMesh>()
    private val mvp = FloatArray(16); private val mdl = FloatArray(16)
    private val vp = FloatArray(16); private val tmp = FloatArray(16); private val tmp2 = FloatArray(16)
    private var hud: CanvasTex? = null
    private var hudText = ""; private var hudUntil = 0L; private var hudDirty = false; private var hudA = 0f
    private var started = false
    private var tickNs = 0L
    private var handNs = 0L

    override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
        pBg = Prog(Shaders.BG_V, Shaders.BG_F); pWin = Prog(Shaders.WIN_V, Shaders.WIN_F); pFrame = Prog(Shaders.FRAME_V, Shaders.FRAME_F); pCap = Prog(Shaders.CAP_V, Shaders.CAP_F)
        pCur = Prog(Shaders.CUR_V, Shaders.CUR_F); pObj = Prog(Shaders.OBJ_V, Shaders.OBJ_F); pStar = Prog(Shaders.STAR_V, Shaders.STAR_F); pSky = Prog(Shaders.SKY_V, Shaders.SKY_F)
        pDot = Prog(Shaders.DOT_V, Shaders.DOT_F); dotOf = null; scanTex = CanvasTex(PIC_W, PIC_H, main, gpu = false)
        pHand = Prog(Shaders.HAND_V, Shaders.HAND_F); hp = Array(2) { HandPic() }
        val b = IntArray(4); GLES30.glGenBuffers(4, b, 0); quad = b[0]; stars = b[1]; capVbo = b[2]; dots = b[3]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 32, floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)), GLES30.GL_STATIC_DRAW)
        val r = Random(7); val s = FloatArray(STARS * 4)
        for (i in 0 until STARS) { val u = r.nextFloat() * 2 - 1; val t = r.nextFloat() * 6.283f; val q = kotlin.math.sqrt(1 - u * u); s[4 * i] = q * cos(t); s[4 * i + 1] = u; s[4 * i + 2] = q * sin(t); s[4 * i + 3] = 1.2f + r.nextFloat().let { it * it * it } * 4f }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, stars)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, s.size * 4, floats(s), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        meshes.clear(); fbo = 0
        hud = CanvasTex(1200, 110, main, gpu = false)
        if (started) { // Android threw the old graphics away: build the windows again
            val keep = layout(); all.clear(); dock = null; lib = null; front.clear(); tracker = null; placed = false
            prefs.edit().putString("layout", keep).apply()
            main.post { act.restartTracking() }
        }
        started = true
        bornNs = System.nanoTime()
    }

    override fun onSurfaceChanged(g: GL10?, w: Int, h: Int) {
        W = w; H = h
        eye.aspect = w.toFloat() / h
        tracker?.resize(w, h, rotation)
    }

    fun turned() { tracker?.resize(W, H, rotation) }

    /**
     * Any thread. The tracker is made at the next picture and not at once: a phone that starts fast asks for it before
     * its graphics exist, and a camera texture made then stays black for ever.
     */
    fun use(make: () -> Tracker) { next = make }
    @Volatile private var next: (() -> Tracker)? = null
    /** GL thread. */
    fun dropTracker() { next = null; tracker?.free(); tracker = null }

    private var carry = false
    private var trackerNs = 0L
    private fun swap(make: () -> Tracker) {
        if (placed) { home = eye.pos.copy(); homeYaw = eye.yaw; carry = true }
        tracker?.free()
        val t = make()
        tracker = t; t.resize(W, H, rotation)
        t.sit(eye.sit)
        trackerNs = System.nanoTime(); camOk = false; camBad = 0; camCheck = 0L
    }

    // the camera picture on the GPU can fail although the hands still see everything
    private var camOk = false
    private var camBad = 0
    private var camCheck = 0L
    private var fbo = 0
    private var fakeBlack = 3
    private val px = ByteBuffer.allocateDirect(8 * 8 * 4).order(ByteOrder.nativeOrder())

    private fun checkCamera(t: Tracker, now: Long) {
        if (camOk || !t.haveImage || engine.luma < 0 || now - trackerNs < 1_500_000_000L || now < camCheck) return
        camCheck = now + 600_000_000L
        val g = if (BuildConfig.DEBUG && openFirst.contains("blackcam") && fakeBlack-- > 0) 0f else gpuLight(t)
        Log.i("World", "camera light: screen $g, hands ${engine.luma}")
        if (g > 4f) { camOk = true; return }
        if (engine.luma > 26f && ++camBad >= 3) { camOk = true; Log.w("World", "camera picture is black, light ${engine.luma}"); main.post { act.cameraBlack() } }
    }

    /** Brightest value of a tiny copy of the camera picture. */
    private fun gpuLight(t: Tracker): Float {
        if (fbo == 0) {
            val a = IntArray(1); GLES30.glGenTextures(1, a, 0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, a[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, 8, 8)
            val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0); fbo = f[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, a[0], 0)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, 8, 8)
        GLES30.glDisable(GLES30.GL_BLEND); GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        bindQuad(); backdrop(t, 1f, 1f, 1f)
        px.position(0); GLES30.glReadPixels(0, 0, 8, 8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        var m = 0
        for (i in 0 until 64) for (c in 0..2) m = max(m, px.get(i * 4 + c).toInt() and 255)
        return m.toFloat()
    }

    private fun backdrop(t: Tracker, sx: Float, sy: Float, dim: Float) {
        pBg.use(); t.bind(); pBg.i("t", 0); pBg.m4("uT", t.texM); pBg.f("uA0", t.a0[0], t.a0[1], t.a0[2]); pBg.f("uA1", t.a1[0], t.a1[1], t.a1[2])
        pBg.f("uS", sx, sy); pBg.f("uDim", dim)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    // ------------------------------------------------------------------ every frame

    override fun onDrawFrame(g: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1e9f).coerceIn(0.001f, 0.06f)
        lastNs = now
        speed(now)
        next?.let { next = null; swap(it) }
        val t = tracker
        t?.sync = room != 2 && !box // in space there is no camera picture to match, so use the newest direction
        t?.frame(eye, engine, now)
        if (carry && t != null && t.haveImage && (act.head.ready || !act.head.available)) { carry = false; recenter(true) }
        if (t != null) checkCamera(t, now)

        val d = demo
        if (d != null) d.step(now, eye, hands, this) else {
            val r = engine.latest
            if (r != null && r !== seen && t != null) { seen = r; hands.feed(r.hands.map { screen(it, t) }, r.tNs, eye) }
        }
        hands.predict(now)
        if (!placed && t != null && t.haveImage) {
            // start when the picture is there and the direction has settled
            if ((eye.f - calmF).len > 0.035f) { calmF = eye.f; calmNs = now }
            val sure = t.where != "steps" || now - bornNs > 6_000_000_000L
            if ((sure && now - calmNs > 450_000_000L) || now - bornNs > 9_000_000_000L) begin()
        }

        if (openFirst.isNotEmpty() && placed && now - tickNs > 1_000_000_000L) { tickNs = now; Log.i("AVDEMO", "TICK ${tracker?.where}${tracker?.about() ?: ""} at=${eye.pos} yaw=%.2f pitch=%.2f ap=%s ".format(eye.yaw, eye.f.y, all.joinToString("/") { "%.2f".format(it.appear) }) + describe()) }
        inter.update(dt, now, hands.hands)
        engine.eager = inter.pointers.any { it.mode == Mode.MOVE || it.mode == Mode.RESIZE || it.mode == Mode.AIR }
        step(dt, now)
        draw(now)
        if (shoot) { shoot = false; save() }
        if (light) { if (pace.level != Pace.LAST) { pace.level = Pace.LAST; applyScale() }; Thread.sleep(50) }
    }

    private fun screen(f: HandEngine.Found, t: Tracker): RawHand {
        val x = FloatArray(21); val y = FloatArray(21)
        for (i in 0..20) { val a = f.xy[2 * i]; val b = f.xy[2 * i + 1]; x[i] = t.i0[0] * a + t.i0[1] * b + t.i0[2]; y[i] = t.i1[0] * a + t.i1[1] * b + t.i1[2] }
        val c = f.cut
        if (c != null) for (i in 0..3) { val a = c.corner[2 * i]; val b = c.corner[2 * i + 1]; c.corner[2 * i] = t.i0[0] * a + t.i0[1] * b + t.i0[2]; c.corner[2 * i + 1] = t.i1[0] * a + t.i1[1] * b + t.i1[2] }
        return RawHand(x, y, f.world, c)
    }

    private fun step(dt: Float, now: Long) {
        front.clear(); lib?.let { front.add(it) }; dock?.let { front.add(it) }
        if (game.running && front.isEmpty()) all.firstOrNull { it is GameWin && !it.closing }?.let { front.add(it) }
        for (r in listOfNotNull<GlWin>(dock, lib)) {
            // they stay where they opened; only when you walk far to or from them, they keep a readable distance
            val d = r.tPos - eye.pos; val l = d.len; val far = if (r is DockWin) dockD else libD
            val good = l.coerceIn(far * 0.7f, far * 1.4f)
            if (l > 0.05f && good != l) { r.tPos.set(eye.pos + d * (good / l)); r.pos.set(eye.pos + (r.pos - eye.pos).norm() * good); r.tB = r.look(r.tPos, eye.pos, r.tB) }
            r.step(dt, eye.pos); r.refresh(dt)
        }
        if (dock != null) {
            val used = inter.pointers.any { it.on && it.hit?.win.let { w -> w != null && (w === dock || w === lib) } }
            if (used) dockUntil = max(dockUntil, now + (if (lib != null) 25_000_000_000L else 8_000_000_000L)) else if (now > dockUntil) closeDock()
        }
        scanStep(dt, now)
        play(dt)
        var i = 0
        while (i < all.size) {
            val w = all[i]
            w.step(dt, eye.pos); w.refresh(dt)
            if (w.closing && w.appear < 0.03f) { all.removeAt(i); w.free(); saveSoon() } else i++
        }
        val k = approach(5f, dt)
        // safety: in the space room the real world fades back in when you walk away from where you started
        val walked = V3(eye.pos.x - spaceFrom.x, 0f, eye.pos.z - spaceFrom.z).len
        val safe = 1f - ((walked - 0.7f) / 0.5f).coerceIn(0f, 1f)
        roomA += ((if (room == 2) safe else 0f) - roomA) * k
        dimA += ((if (room == 1) 0.32f else 1f) * (if (lib != null) 0.5f else 1f) - dimA) * k
        libA += ((if (lib != null || scan != null) 0f else 1f) - libA) * approach(12f, dt)
        val info = studio.info
        val hint = if (placed && info == null && scan == null) tracker?.hint else null
        if (hint != null && (now > hudUntil || hint == hudText)) { if (hint != hudText || now > hudUntil) say(hint, 900) else hudUntil = now + 900_000_000L }
        if (info != null && info != hudText) say(info, 700) else if (info != null) hudUntil = now + 700_000_000L
        hudA += ((if (now < hudUntil) 1f else 0f) - hudA) * approach(10f, dt)
        if (hudDirty) { hudDirty = false; hud?.draw { c -> Ui.rr(c, RectF(0f, 0f, 1200f, 110f), 55f, 0xE6141A20.toInt()); Ui.center(c, hudText, 600f, 55f, 46f, Ui.INK, 1130f) } }
        hud?.tex?.update()
        if (dirtyLayoutAt != 0L && now > dirtyLayoutAt) { dirtyLayoutAt = 0L; persist() }
    }

    private val tips = ArrayList<Float>()
    private fun play(dt: Float) {
        if (!game.running && game.bits.isEmpty()) return
        val was = game.running
        tips.clear()
        for (h in hands.hands) if (h.valid) for (k in TIPS) if (k == 8 || h.open) { tips.add(h.x[k]); tips.add(h.y[k]) }
        inter.pointers[2].let { if (it.on && it.down) { tips.add(it.nx); tips.add(it.ny) } }
        for (p in game.step(dt, eye, tips)) {
            haptic(if (p.kind == Balloons.Kind.BOMB) 70 else 14); act.pop(p.kind.ordinal, game.row)
            if (p.points != 1) say((if (p.points > 0) "+" else "−") + abs(p.points), 700)
        }
        if (was && !game.running) (all.firstOrNull { it is GameWin } as GameWin?)?.over()
    }

    fun openGame() {
        val o = all.firstOrNull { it is GameWin && !it.closing }
        if (o != null) { show(o); return }
        val w = GameWin(this, game)
        w.place(face(eye.yaw, asin(eye.f.y.coerceIn(-1f, 1f)).coerceIn(-0.2f, 0.2f), 1.3f), eye.pos, true)
        all.add(w)
    }

    /** The score moves up out of the way, or back in front of you. */
    fun gameBoard(w: GlWin, up: Boolean) {
        w.tW = if (up) 0.36f else 0.62f
        val high = w.tW * w.pxH / w.pxW * 0.62f / 1.4f // half of it, as seen from here
        w.place(face(eye.yaw, if (up) atan2(0.97f / eye.proj[5] - high, 1f) else 0.04f, if (up) 1.4f else 1.3f), eye.pos)
    }

    var best: Int
        get() = prefs.getInt("balloons", 0)
        set(v) { prefs.edit().putInt("balloons", v).apply() }

    // ------------------------------------------------------------------ drawing

    private fun draw(now: Long) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val t = tracker ?: return
        if (!t.haveImage) return
        capN = 0
        val fake = demo?.pictures == false
        if (lines || fake) buildCaps()
        for (h in hands.hands) h.cut?.let { if (h.valid) { val p = hp[h.id]; p.load(it, h.seenNs); h.carry(it.corner, p.corner) } }
        if (box) {
            view(t, now, 0, W / 2, 2f / BOX, 1f / BOX, -EYE_GAP / 2)
            view(t, now, W / 2, W / 2, 2f / BOX, 1f / BOX, EYE_GAP / 2)
        } else view(t, now, 0, W, 1f, 1f, 0f)
    }

    private fun view(t: Tracker, now: Long, x: Int, w: Int, kx: Float, ky: Float, shift: Float) {
        GLES30.glViewport(x, 0, w, H)
        System.arraycopy(eye.vp, 0, vp, 0, 16)
        if (kx != 1f || shift != 0f) {
            System.arraycopy(eye.view, 0, tmp, 0, 16); tmp[12] -= shift
            M4.mul(tmp2, eye.proj, tmp)
            for (c in 0..3) { vp[c * 4] = tmp2[c * 4] * kx; vp[c * 4 + 1] = tmp2[c * 4 + 1] * ky; vp[c * 4 + 2] = tmp2[c * 4 + 2]; vp[c * 4 + 3] = tmp2[c * 4 + 3] }
        }
        val sx = 1f / kx; val sy = 1f / ky

        // 1. the room
        GLES30.glDisable(GLES30.GL_BLEND); GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        bindQuad()
        if (roomA < 0.995f) {
            backdrop(t, sx, sy, dimA)
        }
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        if (roomA > 0.005f) space(sx, sy)

        // 2. shapes, except those that are nearer than your hand
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        var reach = 0f
        for (h in hands.hands) if (h.valid) reach = if (reach == 0f) h.z - 0.03f else min(reach, h.z - 0.03f)
        shapes(reach, false)

        if (dotA > 0.01f && dotN > 0) roomDots()
        // 3. windows, far ones first
        val order = all.filter { it.appear > 0.01f && (!game.running || it is GameWin) && libA > 0.02f }.sortedByDescending { (it.pos - eye.pos).len }
        for (o in order) window(o)

        // 4. your real hand in front of the windows; the menu stays on top so no icon hides behind your fingers
        realHand(t, sx, sy)
        shapes(reach, true)
        if (capN > 0) hand(t, sx, sy)
        if (dock != null || lib != null) { GLES30.glDisable(GLES30.GL_DEPTH_TEST); lib?.let { window(it) }; dock?.let { window(it) } }

        // 5. cursors and message
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        cursors()
        val st = scanTex
        if (st != null && scanA > 0.02f && st.tex.ready) {
            val sw = 0.62f; val p = eye.pos + eye.f * 1f - eye.u * (0.66f / eye.proj[5] * (if (box) 0.6f else 1f))
            M4.model(mdl, Basis(eye.r, eye.u, -eye.f), p, sw, sw * PIC_H / PIC_W); pic(st.tex, sw, sw * PIC_H / PIC_W, 0.028f, scanA, true)
        }
        val h = hud
        if (h != null && hudA > 0.02f && h.tex.ready) {
            // at the bottom, or at the top when the keys of the keyboard or the studio are down there
            val up = if (scan != null || all.any { (it is KeyboardWin || it is StudioWin) && !it.closing }) 0.9f else -0.8f
            val p = eye.pos + eye.f * 1f + eye.u * (up / eye.proj[5] * (if (box) 0.6f else 1f))
            M4.model(mdl, Basis(eye.r, eye.u, -eye.f), p, 0.62f, 0.62f * 110 / 1200)
            pic(h.tex, 0.62f, 0.62f * 110 / 1200, 0.028f, hudA, true)
        }
        GLES30.glDepthMask(true)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun bindQuad() {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quad)
        GLES30.glEnableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
    }

    /** Draws a picture of the size [w] x [h] with the matrix in [mdl]. It can be a part of a window of the size [bw] x [bh], [oy] above its middle. */
    private fun pic(x: ExtTex, w: Float, h: Float, r: Float, a: Float, own: Boolean, mix: Float = 0f, col: Int = 0, ca: Float = 1f, bw: Float = w, bh: Float = h, oy: Float = 0f) {
        bindQuad()
        M4.mul(mvp, vp, mdl)
        pWin.use(); x.bind(); pWin.i("t", 0); pWin.m4("uMVP", mvp); pWin.m4("uT", x.m); pWin.f("uSize", bw, bh); pWin.f("uPart", w, h); pWin.f("uOff", 0f, oy); pWin.f("uR", r); pWin.f("uA", a)
        pWin.f("uMix", mix); pWin.color("uC", col, ca); pWin.f("uOwn", if (own) 1f else 0f); pWin.f("uAA", if (mix < 0.99f) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun window(o: GlWin) {
        val a = o.appear.coerceIn(0f, 1f)
        val s = 0.85f + 0.15f * a
        val w = o.w * s; val h = o.h * s
        val th = o.topH * s; val bh = o.barH * s
        val full = h + th + bh; val mid = (th - bh) / 2 // everything together, and its middle
        val behind = (eye.pos - o.pos) dot o.b.n < 0f
        // fade when you walk through it
        val near = ((eye.pos - o.pos).len.let { abs((eye.pos - o.pos) dot o.b.n) + max(0f, it - max(w, h)) } / 0.22f).coerceIn(0.15f, 1f)
        val al = a * near * (if (o === dock || o === lib) 1f else libA)
        if (!o.ownAlpha) {
            val m = 0.085f * max(0.6f, min(w, 1.2f))
            M4.model(mdl, o.b, o.pos + o.b.off(0f, mid)); M4.mul(mvp, vp, mdl)
            bindQuad(); GLES30.glDepthMask(false)
            pFrame.use(); pFrame.m4("uMVP", mvp); pFrame.f("uSize", w, full); pFrame.f("uR", o.round); pFrame.f("uM", m)
            val act = o.held || o.hot == Zone.RESIZE || o.hot == Zone.MOVE
            pFrame.color("uC", if (act || o.glow > 0f) ACCENT else 0xFFB9C8E6.toInt(), al)
            pFrame.f("uGlow", max(if (o.held) 0.9f else 0.14f, o.glow))
            pFrame.f("uHot", o.hotX.toFloat(), o.hotY.toFloat(), if (o.hot == Zone.RESIZE) 1f else 0f)
            pFrame.f("uGrip", if (o.movable) (if (o.hot == Zone.MOVE || o.held) 1f else 0.7f) else 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES30.glDepthMask(true)
        val dark = 0xFF1A2129.toInt(); val turned = if (behind) 0.94f else 0f
        M4.model(mdl, o.b, o.pos, w, h)
        val c = o.content; val r = if (o.ownAlpha) 0f else o.round
        if (c != null && c.ready) pic(c, w, h, r, al, o.ownAlpha || o.glass, turned, dark, 1f, w, if (o.ownAlpha) h else full, if (o.ownAlpha) 0f else -mid)
        else if (!o.ownAlpha) pic(hud!!.tex, w, h, r, al, false, 1f, dark, 1f, w, full, -mid)
        val t = o.topPic
        if (th > 0f && t != null && t.ready) {
            M4.model(mdl, o.b, o.pos + o.b.off(0f, h / 2 + th / 2), w, th)
            pic(t, w, th, r, al, false, turned, dark, 1f, w, full, h / 2 + th / 2 - mid)
        }
        val b = o.barPic
        if (o.hasBar && b != null && b.ready) {
            M4.model(mdl, o.b, o.pos - o.b.off(0f, h / 2 + bh / 2), w, bh)
            pic(b, w, bh, r, al, true, turned, dark, 1f, w, full, -h / 2 - bh / 2 - mid)
        }
    }

    private fun space(sx: Float, sy: Float) {
        bindQuad()
        pSky.use()
        val tx = sx / eye.proj[0]; val ty = sy / eye.proj[5]
        val r = eye.r * tx; val u = eye.u * ty
        pSky.f("uF", eye.f.x, eye.f.y, eye.f.z); pSky.f("uR", r.x, r.y, r.z); pSky.f("uU", u.x, u.y, u.z); pSky.f("uA", roomA); pSky.f("uH", 1.5f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, stars)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 0, 0)
        pStar.use(); pStar.m4("uVP", vp); pStar.f("uE", eye.pos.x, eye.pos.y, eye.pos.z); pStar.f("uPx", H / 620f); pStar.f("uA", roomA)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, STARS)
    }

    private fun roomDots() {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dots); GLES30.glEnableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        pDot.use(); pDot.m4("uVP", vp); pDot.f("uO", eye.off.x, eye.off.y, eye.off.z); pDot.f("uPx", H / 620f); pDot.f("uA", dotA)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, dotN)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    // ------------------------------------------------------------------ learning the room

    private val roomFile get() = act.getFileStreamPath("room.map")
    private var sessionNs = 0L

    /** Looks around the room together with you, so that the app finds its place again later. */
    fun startScan(again: Boolean) {
        val t = tracker
        if (t !is ArTracker && !(BuildConfig.DEBUG && "dots" in openFirst) || t == null) { toast("This phone has no ARCore, so there is nothing to scan"); return }
        if (eye.sit) setSit(false)
        closeDock(); if (again) t.forgetRoom()
        scan = Scan(eye.at.copy(), eye.yaw); t.scanning = true; scanNs = 0L
    }

    private fun endScan(skipped: Boolean) {
        val s = scan ?: return; scan = null; tracker?.scanning = false
        val n = (tracker?.marks?.size ?: 0) / 3
        if (!s.recognised) {
            recenter(true)
            toast(if (skipped) "Scan stopped. Start it again in Settings" else if (n < 90) "Too little to hold on to here. Put a calendar or poster on the wall" else if (s.plain >= 4) "Room learnt. ${s.plain} plain sides: a poster there helps" else "Room learnt. Your windows stay in place now", 6000)
            tracker?.log?.add(System.nanoTime(), "SCAN ${if (skipped) "stopped" else "done"} after %.0f s, %d marks, known %d plain %d of 12, walked %.1f m".format(s.time, n, s.known, s.plain, s.walked))
        }
        keepRoom()
    }

    private fun scanStep(dt: Float, now: Long) {
        val t = tracker; val s = scan
        val m = if (BuildConfig.DEBUG && "dots" in openFirst) testDots else t?.marks
        if (s != null && t != null) {
            s.step(dt, eye.at, eye.yaw, t.learning, m ?: FloatArray(0))
            if (now - scanNs > 120_000_000L) { scanNs = now; scanTex?.draw(s::paint) }
            if (s.ended) endScan(false)
        }
        scanTex?.tex?.update()
        scanA += ((if (scan != null) 1f else 0f) - scanA) * approach(9f, dt)
        dotA += ((if (scan != null) 1f else 0f) - dotA) * approach(if (scan != null) 6f else 1.4f, dt)
        if (m != null && m !== dotOf && dotA > 0.01f) {
            dotOf = m; dotN = m.size / 3
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dots); GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, maxOf(4, m.size * 4), floats(m), GLES30.GL_DYNAMIC_DRAW); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }
        if (placed && scan == null && now - sessionNs > 60_000_000_000L) { sessionNs = now; keepRoom() }
    }

    private val testDots by lazy { val r = java.util.Random(2); FloatArray(900) { i -> if (i % 3 == 1) r.nextFloat() * 2.4f - 1.4f else (if (r.nextBoolean()) 1 else -1) * (1.2f + r.nextFloat() * 1.6f) } }

    /** Saves the map and where the windows stand in it. */
    private fun keepRoom() {
        if (demo != null || openFirst.isNotEmpty()) return
        val l = places()
        tracker?.saveRoom { b -> if (b != null) try {
            val f = java.io.File(roomFile.path + ".new"); f.writeBytes(b); f.renameTo(roomFile); prefs.edit().putString("places", l).apply()
        } catch (e: Exception) { Log.w("World", "room", e) } }
    }

    /** The windows in the coordinates of the map. */
    private fun places() = all.filter { it.saved && !it.closing && (it is WebWin || it is PhoneWin) }.joinToString("\n") { w ->
        val p = w.tPos - eye.off
        "%s %.3f %.3f %.3f %.4f %.3f".format(java.util.Locale.US, if (w is WebWin) w.id.trimEnd { it.isDigit() } else "phone", p.x, p.y, p.z, w.yaw, w.tW)
    }

    /** At the start: is this the room of the last time? */
    private fun knowRoom() {
        val t = tracker ?: return; if (t !is ArTracker) return
        val b = try { if (roomFile.exists()) roomFile.readBytes() else null } catch (_: Exception) { null }
        if (b != null) t.knowRoom(b) { yaw, by -> gl {
            val q = Quat.axis(UP, yaw); val left = ArrayList(all); var n = 0
            for (l in (prefs.getString("places", "") ?: "").lines()) try {
                val a = l.split(' '); if (a.size < 6) continue
                val w = left.firstOrNull { (if (it is WebWin) it.id.trimEnd { c -> c.isDigit() } else if (it is PhoneWin) "phone" else "") == a[0] } ?: continue
                left.remove(w); w.put(q.rot(V3(a[1].toFloat(), a[2].toFloat(), a[3].toFloat())) + by + eye.off, a[4].toFloat() + yaw); w.tW = a[5].toFloat().coerceIn(w.minW, w.maxW); n++
            } catch (_: Exception) {}
            home = eye.pos.copy(); homeYaw = eye.yaw
            haptic(40); toast(if (n > 0) "I know this room. Your windows are where you left them" else "I know this room", 6000)
            scan?.recognised = true
        } }
        startScan(false)
    }

    private fun mesh(m: Mesh) = meshes.getOrPut(m) { GlMesh(m) }

    /** Draws the shapes that are nearer than [reach], or all the others. */
    private fun shapes(reach: Float, near: Boolean) {
        val toys = !near && (game.running || game.bits.isNotEmpty())
        if ((studio.objs.isEmpty() && !studio.active && !toys) || (near && reach == 0f)) return
        GLES30.glDisable(GLES30.GL_BLEND)
        pObj.use(); pObj.m4("uVP", vp); pObj.f("uE", eye.pos.x, eye.pos.y, eye.pos.z)
        for (o in studio.objs) if ((((o.pos - eye.pos) dot eye.f) < reach) == near) shape(o.mesh ?: Shapes.of(o.shape), o.q, o.pos, o.s, o.color, if (o === studio.hover) 1f else 0f)
        if (toys) {
            for (o in game.list) {
                val k = o.size * min(1f, 0.3f + o.age * 3f)
                val q = Quat.axis(V3(sin(o.wave), 0f, cos(o.wave)), 0.12f * sin(o.age * 1.7f + o.wave))
                shape(if (o.kind == Balloons.Kind.BOMB) Models.bomb else if (o.kind == Balloons.Kind.GOLD) Shapes.star else Models.balloon, if (o.kind == Balloons.Kind.BOMB) Quat.axis(UP, atan2(eye.pos.x - o.pos.x, eye.pos.z - o.pos.z)) else if (o.kind == Balloons.Kind.GOLD) Quat.axis(UP, o.age * 2.4f) else q, o.pos, V3(k, k, k), o.color, 0f)
                if (o.kind == Balloons.Kind.NORMAL) shape(Models.string, q, o.pos + q.rot(V3(0f, -k * 0.98f, 0f)), V3(k, k, k), 0xFFE8EDF5.toInt(), 0f)
            }
            for (o in game.bits) { val k = o.size * (1f - o.age / 0.55f).coerceAtLeast(0.05f); shape(Shapes.bead, Quat.ID, o.pos, V3(k, k, k), o.color, 1f) }
        }
        val b = studio.brush
        if (!near && studio.active && b != null && studio.tool != Tool.HAND) { val r = if (studio.tool == Tool.PEN) studio.penR * 2 else 0.014f; shape(Shapes.sphere, Quat.ID, b, V3(r, r, r), if (studio.tool == Tool.ERASE) 0xFFFF4D4D.toInt() else studio.color, 1f) }
        GLES30.glEnable(GLES30.GL_BLEND)
        if (meshes.size > studio.objs.size + 34) { // free old line meshes
            val live = studio.objs.mapNotNull { it.mesh } + Shape.values().map { Shapes.of(it) } + listOf(Models.balloon, Models.bomb, Models.string, Shapes.bead)
            val it = meshes.entries.iterator()
            while (it.hasNext()) { val e = it.next(); if (live.none { l -> l === e.key }) { e.value.free(); it.remove() } }
        }
    }

    private fun shape(m: Mesh, q: Quat, p: V3, s: V3, c: Int, hi: Float) {
        M4.model(mdl, q, p, s)
        pObj.m4("uM", mdl); pObj.f("uInv", 1f / (s.x * s.x), 1f / (s.y * s.y), 1f / (s.z * s.z)); pObj.color("uC", c); pObj.f("uHi", hi)
        mesh(m).draw()
    }

    /**
     * Your real hand, but only where something covers the camera picture: everywhere else you see it anyway.
     * Windows and shapes left their mark in the depth buffer, so the test is "is anything nearer than the far wall".
     */
    private fun realHand(t: Tracker, sx: Float, sy: Float) {
        if (hands.hands.none { it.valid && it.cut != null && it.fade > 0f }) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glDisableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1)
        GLES30.glDepthMask(false)
        GLES30.glDepthFunc(if (roomA > 0.02f) GLES30.GL_ALWAYS else GLES30.GL_GREATER)
        pHand.use(); t.bind(); pHand.i("t", 0); pHand.i("c", 1); pHand.i("e", 2); pHand.m4("uT", t.texM); pHand.f("uA0", t.a0[0], t.a0[1], t.a0[2]); pHand.f("uA1", t.a1[0], t.a1[1], t.a1[2])
        pHand.f("uS", sx, sy); pHand.f("uDim", dimA); pHand.f("uZ", 0.9995f); pHand.f("uPx", 1.2f / Cut.MAX_W, 1.2f / Cut.MAX_H)
        for (h in hands.hands) {
            if (!h.valid || h.cut == null || h.fade <= 0f) continue
            val p = hp[h.id]; val c = p.corner
            p.bind(); GLES30.glUniform4fv(pHand.u("uP[0]"), 2, c, 0); pHand.f("uK", p.kx, p.ky, p.gx, p.gy); pHand.f("uA", h.fade)
            pHand.f("uLive", if (demo == null) ((h.rest - 0.5f) * 2f).coerceIn(0f, 1f) else 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
    }

    /** Sticks along the bones of both hands, in screen space, at the real depth of the hand. */
    private fun buildCaps() {
        capN = 0
        capBuf.position(0)
        val asp = eye.aspect
        for (h in hands.hands) {
            if (!h.valid) continue
            val b = Hand.BONES
            var i = 0
            while (i < b.size) {
                val a = b[i]; val c = b[i + 1]
                val rad = h.size * (if (i / 2 >= Hand.PALM_FROM || i < 4) 0.22f else 0.12f)
                val ax = h.x[a] * asp; val ay = h.y[a]; val bx = h.x[c] * asp; val by = h.y[c]
                val za = depth(h.pz[a]); val zb = depth(h.pz[c])
                var dx = bx - ax; var dy = by - ay
                val len = max(kotlin.math.hypot(dx, dy), 1e-4f); dx /= len; dy /= len
                val L = len / rad
                fun v(e: Float, s: Float) {
                    val along = if (e < 0) -1f else L + 1
                    val px = (if (e < 0) ax - dx * rad else bx + dx * rad) - dy * rad * s
                    val py = (if (e < 0) ay - dy * rad else by + dy * rad) + dx * rad * s
                    capBuf.put(px / asp); capBuf.put(py); capBuf.put(if (e < 0) za else zb); capBuf.put(rad)
                    capBuf.put(along); capBuf.put(s); capBuf.put(L)
                }
                v(-1f, -1f); v(1f, -1f); v(-1f, 1f); v(-1f, 1f); v(1f, -1f); v(1f, 1f)
                capN += 6
                i += 2
            }
        }
        if (capN == 0) return
        capBuf.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, capVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, capN * 28, capBuf, GLES30.GL_STREAM_DRAW)
    }

    private fun depth(z: Float) = (eye.proj[14] - eye.proj[10] * z) / z

    private fun hand(t: Tracker, sx: Float, sy: Float) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, capVbo)
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 28, 16)
        GLES30.glDepthMask(false)
        pCap.use(); t.bind(); pCap.i("t", 0); pCap.m4("uT", t.texM); pCap.f("uA0", t.a0[0], t.a0[1], t.a0[2]); pCap.f("uA1", t.a1[0], t.a1[1], t.a1[2]); pCap.f("uS", sx, sy); pCap.f("uDim", dimA)
        if (demo?.pictures == false) { pCap.f("uCam", 0f); pCap.f("uSoft", 0.3f); pCap.color("uC", 0xFFD9A98A.toInt(), 1f); GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, capN) }
        if (lines) { pCap.f("uCam", 0f); pCap.f("uSoft", 0.85f); pCap.color("uC", ACCENT, 0.35f); GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, capN) }
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDepthMask(true)
    }

    private fun cursors() {
        bindQuad()
        pCur.use(); pCur.m4("uVP", vp); pCur.f("uR", eye.r.x, eye.r.y, eye.r.z); pCur.f("uU", eye.u.x, eye.u.y, eye.u.z)
        fun dot(p: V3, k: Float, c: Int, rad: Float, fill: Float, prog: Float, a: Float) {
            pCur.f("uP", p.x, p.y, p.z); pCur.f("uK", k); pCur.color("uC", c, a); pCur.f("uRad", rad); pCur.f("uFill", fill); pCur.f("uProg", prog)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        for (p in inter.pointers) {
            if (p.palmHold > 0.02f && p.id < 2) {
                val h = hands.hands[p.id]
                val x = (h.x[0] + h.x[9]) / 2; val y = (h.y[0] + h.y[9]) / 2
                dot(eye.pos + eye.ray(x, y) * h.z, min(0.075f, h.z * 0.17f), ACCENT, 0.7f, 0f, p.palmHold, 0.95f)
            }
            if (!p.cursorOn || (p.id == 2 && !p.down)) continue
            val dist = max(0.15f, (p.cursor - eye.pos) dot eye.f)
            val on = p.mode != Mode.IDLE && p.mode != Mode.DONE
            dot(p.cursor, dist * 0.024f, if (p.hot) ACCENT else 0xFFFFFFFF.toInt(), if (on) 0.34f else 0.5f, if (on) 1f else 0f, p.progress, 1f)
        }
    }

    // ------------------------------------------------------------------ speed

    private fun speed(now: Long) {
        fpsN++
        if (fpsT == 0L) fpsT = now
        val dt = now - fpsT
        if (dt < 1_500_000_000L) return
        fps = (fpsN * 1e9 / dt).toInt()
        fpsN = 0; fpsT = now
        main.post { act.status(hands.count, fps) }
        engine.calm = tier == Tier.LITE
        if (hands.count > 0) handNs = now
        (tracker as? GyroTracker)?.rest = hot
        // nobody shows a hand for a while: look less often and stay cool
        engine.minGapNs = if (now - handNs > 15_000_000_000L) 130_000_000L else if (hot) 90_000_000L else if (tier == Tier.LITE) 45_000_000L else 0L
        val target = if (periodNs < 20_000_000L) 60 else 30
        if (placed && now - bornNs > 6_000_000_000L && now - trackerNs > 4_000_000_000L) when (pace.judge(fps, target, hot, tier == Tier.LITE)) {
            Pace.Act.LESS_PIXELS, Pace.Act.MORE_PIXELS -> { prefs.edit().putInt("level21", pace.level).apply(); applyScale() }
            Pace.Act.HALF_RATE -> fast = false
            Pace.Act.LITE -> if (auto) { prefs.edit().putBoolean("weak", true).apply(); toast("This phone is slow here, changing to Lite mode", 5000); setTier(Tier.LITE) }
            Pace.Act.NONE -> {}
        }
        // The camera gives 30 pictures a second. When the hands also need the GPU, drawing more often only slows them down.
        periodNs = if (tier == Tier.FULL && fast && !hot || tier == Tier.NORMAL && fast && !hot && engine.mode == "CPU" && engine.found > 0) 16_600_000L else 33_300_000L
    }

    // ------------------------------------------------------------------ Lite, Normal, Full

    val auto: Boolean get() = !fixedMode && prefs.getString("mode", null) == null
    private var fixedMode = false // a test asked for one mode

    /** Any thread, before the first picture. */
    fun startTier(mem: Long, forced: String? = null) {
        val m = forced ?: prefs.getString("mode", null)
        fixedMode = BuildConfig.DEBUG && forced != null && forced != "auto"
        tier = Tier.values().firstOrNull { it.name.equals(m, true) } ?: if (prefs.getBoolean("weak", false)) Tier.LITE else Tier.forPhone(mem)
    }

    private fun setTier(t: Tier) {
        if (t == tier) return
        tier = t; fast = true
        var n = 0; for (w in all.filter { it is WebWin && !it.closing }) { n += (w as WebWin).pages; if (n > t.pages) close(w) }
        main.post { act.tierChanged() }
    }

    private fun nextMode() {
        val now = if (auto) -1 else tier.ordinal
        if (now == Tier.values().size - 1) { prefs.edit().remove("mode").remove("weak").apply(); setTier(Tier.forPhone(act.memory)); toast("Mode: Auto (${tier.label})"); return }
        val t = Tier.values()[now + 1]
        prefs.edit().putString("mode", t.name).apply(); setTier(t)
        toast(when (t) { Tier.LITE -> "Lite: fastest, one page at a time"; Tier.NORMAL -> "Normal: windows stay in the room"; Tier.FULL -> "Full: for strong phones" }, 5000)
    }

    /** Draws fewer pixels when the phone struggles; the screen scales the picture up for free. */
    fun applyScale() = main.post {
        val s = Pace.scale(pace.level, full[1])
        if (full[0] > 0) gl.holder.setFixedSize((full[0] * s).toInt() and 1.inv(), (full[1] * s).toInt() and 1.inv())
    }

    /** Everything needed to find a problem on a phone that is not here. GL thread. */
    fun report(): String = listOf(
        "Mode: ${if (auto) "Auto, " else ""}${tier.label}",
        "Speed: $fps of ${if (periodNs < 20_000_000L) 60 else 30} fps",
        "Picture: ${W}×$H of ${full[0]}×${full[1]}" + (if (hot) ", phone is HOT" else ""),
        "Tracking: ${tracker?.where ?: "none"}" + (if (eye.sit) ", SIT MODE" else "") + (tracker?.about() ?: ""),
        "Camera light: screen ${tracker?.takeIf { it.haveImage }?.let { gpuLight(it).toInt() } ?: "no picture"}, hands ${engine.luma.toInt()}",
        "Hands: ${engine.mode}, ${engine.ms.toInt()} ms, seen in ${engine.found} of ${engine.looked}",
        "Hand picture: ${engine.cutMs.toInt()} ms",
        "Hand test: ${engine.tried().ifEmpty { "not finished" }}",
        "Graphics: ${GLES30.glGetString(GLES30.GL_RENDERER)}",
        "Windows: ${all.size}").joinToString("\n") + (tracker?.log?.text(45)?.ifEmpty { null }?.let { "\n\nWALK LOG\n$it" } ?: "")
    fun fullLog() = tracker?.log?.all() ?: ""

    fun stats(): String = "${tracker?.where ?: "…"} · hands ${engine.mode} ${engine.ms.toInt()} ms · $fps fps"

    // ------------------------------------------------------------------ windows

    private fun begin() {
        placed = true
        eye.sit = prefs.getBoolean("sit", false) && openFirst.isEmpty(); if (eye.sit) tracker?.sit(true)
        home = eye.pos.copy(); homeYaw = eye.yaw
        spaceFrom = eye.pos.copy()
        studio.load(prefs.getString("studio", "") ?: "")
        val l = prefs.getString("layout", null)
        if (l != null) restore(l)
        if (light) open(HelpWin(this)) else if (all.isEmpty()) openWeb("browser")
        if (openFirst.isEmpty() && demo == null && !light && !eye.sit) knowRoom()
        for (o in openFirst.split(',')) when (o) { // debug only
            "scan", "dots" -> startScan(false)
            "keyboard" -> openKeyboard(); "studio" -> openStudio(); "phone" -> openPhone(false); "help" -> open(HelpWin(this)); "youtube" -> openWeb("youtube"); "cast" -> openWeb("cast")
            "space" -> room = 2; "dim" -> room = 1; "real" -> room = 0; "box" -> { box = true; main.post { act.boxChanged(true) } }; "arrange" -> arrange(); "photo" -> photo(); "ring" -> toggleDock(); "library" -> library(0); "settings" -> library(1); "sit" -> setSit(true)
            "tabs" -> main.postDelayed({ gl { (all.first { it is WebWin } as WebWin).add("https://en.m.wikipedia.org") } }, 2500)
            "min" -> main.postDelayed({ gl { hide(all.first { it is WebWin }) } }, 2500)
            "type" -> { // taps the address field, which must open the keyboard by itself, then types in every way
                fun at(ms: Long, f: () -> Unit) = main.postDelayed({ gl(f) }, ms)
                fun kb(t: String) = (all.firstOrNull { it is KeyboardWin } as KeyboardWin?)?.play(t) ?: Log.i("AVDEMO", "NO KEYBOARD for $t")
                at(3000) { (all.first { it is WebWin } as WebWin).tapField() }
                at(5000) { kb("k e r") }; at(5600) { kb("#0") }; at(6500) { kb("~video") }; at(7500) { kb("space 123") }; at(7900) { kb("7 8 ⌫ ABC") }; at(16000) { kb("enter") }
            }
            "phonego" -> { // opens Settings on the phone display, taps its search box and types
                fun at(ms: Long, f: () -> Unit) = main.postDelayed({ gl(f) }, ms)
                fun p() = all.first { it is PhoneWin } as PhoneWin
                at(4000) { p().test("Settings") }; at(10000) { p().press(2, 400f, 410f) }; at(10080) { p().release(2, 400f, 410f, false) }
                at(14000) { openKeyboard(p()) }; at(14500) { (all.first { it is KeyboardWin } as KeyboardWin).play("w i f i") }
            }
            "game" -> { openGame(); (all.first { it is GameWin } as GameWin).begin() }
            "lite" -> main.postDelayed({ gl { setTier(Tier.LITE) } }, 5000) // changes the mode while running
            "report" -> main.postDelayed({ act.showReport() }, 6000)
            "models", "models2" -> { val l = Shape.values().filter { it >= Shape.STAR }.let { m -> if (o == "models") m.take(8) else m.drop(8) }
                for ((i, t) in l.withIndex()) { studio.tool = Tool.valueOf(t.name); studio.color = Models.usual(t)!!
                    val p = face(eye.yaw + 0.42f - (i % 4) * 0.28f, if (i < 4) 0.34f else 0.06f, 0.85f); studio.press(0, p, eye.pos, V3(0f, 1f, 0f)); studio.move(0, p + eye.r * 0.17f - eye.u * 0.17f); studio.release(0) }; studio.tool = Tool.HAND }
            "shapes" -> { studio.tool = Tool.CUBE; for ((i, t) in listOf(Tool.CUBE, Tool.SPHERE, Tool.CYLINDER, Tool.CONE, Tool.RING, Tool.PEN).withIndex()) { studio.tool = t; studio.color = StudioWin.COLORS[i + 1]
                val p = face(eye.yaw + 0.5f - i * 0.2f, 0.12f, 0.9f); studio.press(0, p, eye.pos, V3(0f, 1f, 0f)); for (k in 1..12) studio.move(0, p + eye.r * (0.01f * k) - eye.u * (0.01f * k) + eye.u * (if (t == Tool.PEN) 0.03f * sin(k * 1f) else 0f)); studio.release(0) } }
        }
        if (openFirst.isEmpty() && !prefs.getBoolean("helped24", false)) { prefs.edit().putBoolean("helped24", true).apply(); open(HelpWin(this)) }
        main.post { act.ready(tracker?.where == "AR") }
    }

    private fun face(yaw: Float, pitch: Float, d: Float) = eye.pos + V3(-sin(yaw) * cos(pitch), sin(pitch), -cos(yaw) * cos(pitch)) * d

    /** Largest width that still shows the whole window with its bar at this distance. */
    private fun fit(w: GlWin, dist: Float): Float {
        val see = 2 * dist / eye.proj[5]; val wide = 2 * dist / eye.proj[0]
        val hk = w.pxH.toFloat() / w.pxW
        val bar = Win.BAR * max(1f, hk) + w.topPx.toFloat() / w.pxW // strip and tools, per metre of width
        return min(see * 0.84f / (hk + bar), wide * 0.72f).coerceIn(w.minW, w.maxW)
    }

    private fun yawOf(o: Win): Float { val d = o.tPos - eye.pos; return atan2(-d.x, -d.z) }
    private fun half(o: Win) = atan2(o.tW / 2, max(0.3f, (o.tPos - eye.pos).len))

    /** Opens a window right in front of you. Windows that are already there never move: the new one comes a little nearer. */
    private fun open(w: GlWin, far: Float = 1.25f): GlWin {
        var dist = far
        val want = w.tW
        for (o in all) if (!o.closing && !o.hidden && o !== w && abs(wrapPi(yawOf(o) - eye.yaw)) < half(o) + 0.3f) dist = min(dist, (o.tPos - eye.pos).len - 0.12f)
        dist = max(dist, 0.75f)
        w.tW = min(want, fit(w, dist))
        val look = asin(eye.f.y.coerceIn(-1f, 1f)).coerceIn(-0.25f, 0.25f) * 0.7f
        w.place(face(eye.yaw, look, dist) - V3(0f, (w.topH - w.barH) / 2 * (w.tW / w.w), 0f), eye.pos, true)
        all.add(w)
        saveSoon()
        return w
    }

    private fun show(w: GlWin) { // bring an open window in front of you
        w.closing = false; w.hidden = false
        w.place(face(eye.yaw, 0.02f, max(0.6f, min(1.4f, (w.pos - eye.pos).len))), eye.pos); w.glow = 1f
    }

    fun openWeb(kind: String, url: String? = null): GlWin? {
        if (kind != "browser") all.firstOrNull { it.id == kind && !it.closing }?.let { show(it); return it }
        val pages = all.filter { it is WebWin && !it.closing }
        if (!roomForPage()) { // the oldest page makes room
            if (!placed || home0) return null
            close(pages.minByOrNull { if (it.hidden) 0 else 1 } ?: return null); if (tier == Tier.LITE) toast("Lite mode shows one page at a time")
        }
        val n = generateSequence(1) { it + 1 }.first { i -> all.none { it.id == "browser$i" } }
        val w = when (kind) {
            "youtube" -> WebWin(this, "youtube", "YouTube", "@play", "https://m.youtube.com", url)
            "cast" -> WebWin(this, "cast", "Laptop Cast", "@laptop", ASSETS + "cast/receiver.html", null, 0.95f)
            else -> WebWin(this, "browser$n", "Browser", "@globe", ASSETS + "home.html", url)
        }
        return open(w)
    }

    fun openPhone(wide: Boolean) {
        val o = all.firstOrNull { it is PhoneWin && !it.closing } as PhoneWin?
        if (o != null && o.wide == wide) { show(o); o.recheck(); return }
        o?.let { close(it) }
        open(PhoneWin(this, wide), if (wide) 1.25f else 1.0f)
    }

    fun openKeyboard(target: GlWin? = null) {
        val t = target ?: focused ?: all.lastOrNull { it is Typing && !it.closing && !it.hidden }
        var k = all.firstOrNull { it is KeyboardWin && !it.closing } as KeyboardWin?
        if (k == null) {
            k = KeyboardWin(this) { words }
            k.tW = prefs.getFloat("kbW", 0.6f)
            // low and close, tilted up at you, under the window you type in
            val yaw = if (t != null) { val d = t.pos - eye.pos; val y = atan2(-d.x, -d.z); if (abs(wrapPi(y - eye.yaw)) < 0.6f) y else eye.yaw } else eye.yaw
            k.place(face(yaw, asin(eye.f.y.coerceIn(-1f, 1f)).coerceIn(-0.3f, 0.3f) - 0.17f, 0.74f), eye.pos, true)
            all.add(k)
        } else if (target == null) k.place(face(eye.yaw, asin(eye.f.y.coerceIn(-1f, 1f)) - 0.12f, 0.74f), eye.pos)
        k.target = t
    }

    private fun openStudio() {
        val o = all.firstOrNull { it is StudioWin && !it.closing }
        if (o != null) { show(o); return }
        studio.active = true
        val w = StudioWin(this, studio)
        w.place(face(eye.yaw, -0.2f, 0.8f), eye.pos, true)
        all.add(w)
        toast("Pinch in the air and pull to make a shape", 5000)
    }

    fun close(w: GlWin) {
        w.closing = true
        if (w is StudioWin) { studio.active = false; saveStudio() }
        if (w is GameWin) game.stop()
        if (w is KeyboardWin) prefs.edit().putFloat("kbW", w.tW).apply()
        if (focused === w) focused = null
        all.forEach { if (it is KeyboardWin && it.target === w) it.target = null }
        saveSoon()
    }

    fun roomForPage() = all.filter { it is WebWin && !it.closing }.sumOf { (it as WebWin).pages } < tier.pages

    // ---- the dock's view of the windows
    fun openWindows(): List<GlWin> = all.filter { !it.closing && it !is KeyboardWin && it !is GameWin && it !is StudioWin }
    /** Puts a window away into the dock. */
    fun hide(w: GlWin) { w.hidden = true; if (focused === w) focused = null; all.forEach { if (it is KeyboardWin && it.target === w) close(it) }; toast("In the dock now. Open your hand to get it back.", 3000) }
    /** Brings a window right in front of you. */
    fun bring(w: GlWin) = show(w)
    /** A tap on a running app: get it back, bring it here, or put it away when it is already in front of you. */
    fun toggle(w: GlWin) {
        val seen = eye.project(w.tPos).let { it != null && abs(it[0]) < 0.8f && abs(it[1]) < 0.8f && it[2] < 3f }
        if (w.hidden) { w.hidden = false; w.glow = 1f; if (!seen) show(w) } else if (seen) hide(w) else show(w)
    }

    private fun arrange() {
        for (w in all) w.hidden = false
        val l = all.filter { !it.closing && it !is KeyboardWin && it !is StudioWin && it !is GameWin }.sortedBy { val d = it.pos - eye.pos; -wrapPi(atan2(-d.x, -d.z) - eye.yaw) }
        if (l.isEmpty()) return
        val d = 1.3f
        for (w in l) w.tW = min(w.tW, if (w.h > w.w) 0.42f else 0.8f)
        val a = l.map { 2 * atan2(it.tW / 2, d) + 0.07f }
        var y = eye.yaw + a.sum() / 2
        l.forEachIndexed { i, w -> y -= a[i] / 2; w.place(face(y, 0f, d), eye.pos); y -= a[i] / 2 }
        toast("Windows arranged around you")
    }

    /** Turns and moves everything so it sits in front of you again. */
    private fun recenter(quiet: Boolean = false) {
        val dy = wrapPi(eye.yaw - homeYaw); val q = Quat.axis(UP, dy)
        for (w in all) w.place(eye.pos + q.rot(w.tPos - home), eye.pos)
        for (o in studio.objs) { o.pos = eye.pos + q.rot(o.pos - home); o.q = (q * o.q).norm() }
        home = eye.pos.copy(); homeYaw = eye.yaw; spaceFrom = eye.pos.copy()
        if (!quiet) toast("Everything is in front of you")
    }

    // ------------------------------------------------------------------ save

    private var dirtyLayoutAt = 0L
    private fun saveSoon() { dirtyLayoutAt = System.nanoTime() + 1_500_000_000L }

    private fun layout(): String {
        val q = Quat.axis(UP, -homeYaw)
        return all.filter { it.saved && !it.closing && (it is WebWin || it is PhoneWin) }.joinToString("\n") { w ->
            val p = q.rot(w.tPos - home)
            val k = when (w) { is WebWin -> w.id.trimEnd { it.isDigit() }; is PhoneWin -> if (w.wide) "phonewide" else "phone"; else -> "" }
            "$k %.3f %.3f %.3f %.3f %s".format(java.util.Locale.US, p.x, p.y, p.z, w.tW, if (w is WebWin && k == "browser") w.urls.joinToString(" ") { it.replace(" ", "%20") } else "-")
        }
    }

    private fun persist() { if (placed && demo == null) prefs.edit().putString("layout", layout()).apply() }
    private fun saveStudio() = prefs.edit().putString("studio", studio.save()).apply()
    fun saveAll() { persist(); saveStudio(); if (scan == null) keepRoom() }

    private var home0 = false // windows of the last time are being opened
    private fun restore(t: String) {
        home0 = true
        val q = Quat.axis(UP, homeYaw)
        for (l in t.lines()) try {
            val a = l.split(' '); if (a.size < 6) continue
            val w: GlWin? = when (a[0]) { "phone" -> PhoneWin(this, false); "phonewide" -> PhoneWin(this, true); else -> openWeb(a[0], a[5].takeIf { it != "-" })?.also { all.remove(it) } }
            if (w == null) continue
            w.tW = a[4].toFloat().coerceIn(w.minW, w.maxW)
            w.place(home + q.rot(V3(a[1].toFloat(), a[2].toFloat(), a[3].toFloat())), eye.pos, true)
            all.add(w)
            if (w is WebWin) a.drop(6).forEach { u -> w.add(u, true) }
        } catch (e: Exception) { Log.w("World", "layout: $l", e) }
        home0 = false
    }

    fun pause(p: Boolean) { all.forEach { (it as? WebWin)?.pause(p) } }

    // ------------------------------------------------------------------ Host: what the hands can call

    var focused: GlWin? = null
        private set
    override fun focus(w: Win) { if (w is GlWin && w is Typing) { focused = w; all.forEach { if (it is KeyboardWin) it.target = w } }; if (w !is KeyboardWin) saveSoon() }
    override fun haptic(ms: Long) = act.vibrate(ms)
    override fun click() = act.click()

    /** Far enough that the whole dock and library are in view. */
    private val dockD: Float get() = max(0.85f, 0.42f * eye.proj[0] / (if (box) 2f / BOX else 1f) * (if (box) 1f else 0.86f))
    private val libD: Float get() = max(1.0f, 0.315f * eye.proj[5] / (if (box) 1f / BOX else 1f))
    private var dockUntil = 0L

    override fun palmMenu(at: V3, pid: Int) { if (scan == null) openDock() }
    override fun palmFollow(at: V3, pid: Int) { if (dock != null) dockUntil = max(dockUntil, System.nanoTime() + 6_000_000_000L) }
    override fun fist() { if (scan != null) { endScan(true); haptic(20) } else if (dock != null || lib != null) { closeDock(); haptic(20) } }
    override fun victory() { photo() }

    fun toggleDock() { if (scan != null) endScan(true) else if (dock != null) closeDock() else openDock() }
    fun closeDock() { dock?.free(); dock = null; library(-1); front.clear() }

    private fun app(n: String, i: String, c: Long, ids: (GlWin) -> Boolean = { false }, f: () -> Unit) = AppItem(n, i, c.toInt(), ids, f)
    private fun site(n: String, i: String, c: Long, u: String) = app(n, i, c) { openWeb("browser", u) }
    private val apps: List<AppItem> by lazy { listOf(
        app("Browser", "@globe", 0xFF3B6BFF, { it is WebWin && it.tabbed }) { openWeb("browser") }, app("YouTube", "@play", 0xFFE0343A, { it.id == "youtube" }) { openWeb("youtube") },
        app("Laptop", "@laptop", 0xFF1597AE, { it.id == "cast" }) { openWeb("cast") }, app("Phone", "@phone", 0xFF2E9E63, { it is PhoneWin }) { openPhone(false) },
        app("3D Studio", "@cube", 0xFF7C55E8) { openStudio() }, app("Balloons", "@balloon", 0xFFE0567C) { openGame() }, app("Keyboard", "@keys", 0xFF5E6E82) { openKeyboard() },
        site("WhatsApp", "@chat", 0xFF23A65A, "https://web.whatsapp.com"), site("Instagram", "@picture", 0xFFC8468E, "https://www.instagram.com"),
        site("Maps", "@pin", 0xFF2C9C7A, "https://www.google.com/maps"), site("Gmail", "@mail", 0xFFD0603A, "https://mail.google.com"), site("Wikipedia", "@book", 0xFF6C7A8A, "https://ml.wikipedia.org"),
        site("3D models", "@box", 0xFF2389C9, "https://sketchfab.com/feed"), app("Help", "@help", 0xFFB58A2A, { it is HelpWin }) { if (all.none { it is HelpWin && !it.closing }) open(HelpWin(this), 1.1f) }) }

    private fun openDock() {
        closeDock()
        val d = DockWin(this, apps) { lib?.page ?: -1 }
        d.w = 0.82f * dockD / 0.85f * (if (box) 0.8f else 1f); d.tW = d.w
        // at the lower edge of what you see
        val low = atan2((if (box) 0.55f else 0.72f) / eye.proj[5], 1f)
        d.place(face(eye.yaw, (asin(eye.f.y.coerceIn(-1f, 1f)) - low).coerceIn(-1.2f, 0.9f), dockD), eye.pos, true)
        dock = d; front.add(d)
        dockUntil = System.nanoTime() + 9_000_000_000L
    }

    /** Opens the page [p] of the library: 0 apps, 1 settings. -1 closes it. */
    fun library(p: Int) {
        val o = lib
        if (p < 0 || o != null && o.page == p) { o?.let { front.remove(it); it.free() }; lib = null; return }
        if (dock == null) openDock()
        o?.free()
        fun on(i: String, n: () -> String, st: () -> Boolean = { false }, wide: Boolean = false, stay: Boolean = true, f: () -> Unit) = LibWin.Set(i, n, st, wide, stay, f)
        val sets = listOf(
            on("@camera", { "Real room" }, { room == 0 }, true) { setRoom(0) }, on("@moon", { "Dim room" }, { room == 1 }, true) { setRoom(1) }, on("@star", { "Space" }, { room == 2 }, true) { setRoom(2) },
            on("@seat", { "Sit mode" }, { eye.sit }) { setSit(!eye.sit) }, on("@vr", { "VR box" }, { box }, stay = false) { box = !box; toast(if (box) "VR box view on. Put the phone in the headset." else "VR box view off"); main.post { act.boxChanged(box) } },
            on("@hand", { "Hand glow" }, { lines }) { lines = !lines; prefs.edit().putBoolean("lines", lines).apply() }, on("@bolt", { "Mode: " + (if (auto) "Auto" else tier.label) }) { nextMode() },
            on("@picture", { "Take photo" }, stay = false) { photo() },
            on("@aim", { "Recenter" }, stay = false) { recenter() }, on("@arrange", { "Arrange" }, stay = false) { arrange() }, on("@close", { "Close all" }, stay = false) { all.toList().forEach { close(it) } },
            on("@room", { "Scan room" }, stay = false) { startScan(true) }, on("@doc", { "Report" }, stay = false) { main.post { act.showReport() } },
            on("@down", { "Update" }, stay = false) { main.post { act.updateApp() } }, on("@power", { "Exit" }, stay = false) { main.post { act.finish() } })
        val l = LibWin(this, apps, sets, p)
        l.w = 0.68f * libD * (if (box) 1.1f else 1f); l.tW = l.w
        val d = dock!!.tPos - eye.pos
        l.place(face(atan2(-d.x, -d.z), asin((d.y / d.len).coerceIn(-1f, 1f)) + 0.275f * (if (box) 1.08f else 1f), libD), eye.pos, true)
        lib = l; front.clear(); front.add(l); dock?.let { front.add(it) }
        dockUntil = System.nanoTime() + 25_000_000_000L
    }

    /** Sitting: only turning your head counts, so the windows cannot slide away. */
    private fun setSit(on: Boolean) {
        eye.sit = on; tracker?.sit(on); prefs.edit().putBoolean("sit", on).apply()
        toast(if (on) "Sit mode: windows stay put. Turn it off to walk around." else "Sit mode off: you can walk around the windows", 4500)
    }

    private fun setRoom(r: Int) { room = r; spaceFrom = eye.pos.copy(); prefs.edit().putInt("room", r).apply(); if (r == 2) toast("Space. Your real room comes back if you walk away.", 4000) }

    // ------------------------------------------------------------------ touch, voice, messages, files

    /** Finger on the glass, for use without a headset. */
    fun touch(x: Float, y: Float, down: Boolean) {
        val p = inter.pointers[2]
        p.on = true; p.nx = x; p.ny = y; p.down = down; p.z = 0.45f
        if (!down) main.postDelayed({ gl { if (!p.down) p.on = false } }, 60)
    }

    fun toast(s: String, ms: Long = 2600) = gl { say(s, ms) }
    private fun say(s: String, ms: Long) { hudText = s; hudUntil = System.nanoTime() + ms * 1_000_000L; hudDirty = true }

    fun voice(lang: String) = main.post { act.listen(lang) }
    fun heard(t: String) = gl { val o = focused as? Typing; if (o != null) { o.typeText("$t "); say("“$t”", 2500) } else openWeb("browser", "https://www.google.com/search?q=" + java.net.URLEncoder.encode(t, "UTF-8")) }

    fun exportStudio(stl: Boolean) {
        if (studio.objs.isEmpty()) { toast("Make a shape first"); return }
        val l = studio.objs.map { it.copy() }
        saveStudio()
        thread(isDaemon = true) {
            try {
                val d = if (stl) StudioExport.stl(l) else StudioExport.glb(l)
                val n = act.saveFile("ALVIMIO-model-" + stamp() + (if (stl) ".stl" else ".glb"), if (stl) "model/stl" else "model/gltf-binary", d, false)
                toast("Saved in $n", 5000)
            } catch (e: Exception) { Log.e("World", "export", e); toast("Could not save: ${e.message}") }
        }
    }

    private fun photo() { shoot = true; haptic(40); act.click() }

    private fun save() {
        val w = W; val h = H
        val b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, b)
        thread(isDaemon = true) {
            try {
                val a = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.position(0); a.copyPixelsFromBuffer(b)
                val m = android.graphics.Matrix().apply { postScale(1f, -1f) }
                val f = Bitmap.createBitmap(a, 0, 0, w, h, m, false).apply { setHasAlpha(false) }
                val o = java.io.ByteArrayOutputStream(); f.compress(Bitmap.CompressFormat.JPEG, 93, o)
                val n = act.saveFile("ALVIMIO-" + stamp() + ".jpg", "image/jpeg", o.toByteArray(), true)
                toast("Photo saved in $n")
            } catch (e: Exception) { Log.e("World", "photo", e); toast("Could not save the photo") }
        }
    }

    private fun stamp() = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())

    fun shutdown() { engine.close() }

    /** For the debug demo and tests. */
    fun describe(): String = "ptr=${inter.pointers.joinToString { "${it.mode}${if (it.on) "+" else "-"}" }} " + all.joinToString(" | ") { "${it.id} pos=${it.pos} w=%.2f".format(it.w) } + " objs=${studio.objs.size} ring=${dock != null} lib=${lib?.page ?: -1} sit=${eye.sit} fixes=${act.head.steady.fixes} $fps fps ${W}x$H"

    companion object {
        const val ASSETS = "https://appassets.androidplatform.net/assets/"
        private const val STARS = 1400
        private val TIPS = intArrayOf(8, 4, 12)
        private const val BOX = 1.25f
        private const val EYE_GAP = 0.034f
    }
}
