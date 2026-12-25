package com.alvimio.vision

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

/**
 * Web pages as a floating window, with tabs and an address field. The pages live on their own small invisible display,
 * and that display draws straight into a GPU texture.
 */
class WebWin(world: World, id: String, title: String, icon: String, private val homeUrl: String, startUrl: String? = null, width: Float = 0.8f)
    : GlWin(world, id, title, icon, width, if (world.small) 960 else 1280, if (world.small) 540 else 720), Typing {

    /** Browsers have tabs and an address field; YouTube and the laptop are one page. */
    val tabbed = id.startsWith("browser")
    private val u = pxW / 1280f
    override val topPx = ((if (tabbed) TABS + TOOLS else TOOLS) * u).toInt()
    override val content = ExtTex(pxW, pxH, world.main)
    override val holdToGrab = true
    private var vd: VirtualDisplay? = null
    private var pres: Page? = null
    private var frame: FrameLayout? = null
    private var full: View? = null
    private var fullCb: WebChromeClient.CustomViewCallback? = null
    private var downT = 0L
    @Volatile private var dx = 0f
    @Volatile private var dy = 0f
    @Volatile private var dragQueued = false
    private var dead = false

    // main thread
    private class Tab(var web: WebView?, var title: String, var url: String)
    private val tabs = ArrayList<Tab>()
    private var cur = 0
    private val web: WebView? get() = tabs.getOrNull(cur)?.web
    private val start = startUrl ?: homeUrl

    // GL thread: what the tool bar shows
    private class Shown(val titles: List<String>, val cur: Int, val url: String, val back: Boolean, val loading: Boolean)
    private var shown = Shown(listOf(title), 0, start, false, true)
    private var loading = true
    /** The address that is being typed, or null. */
    private var typed: String? = null
    private var blink = 0f
    @Volatile var url: String = start
        private set
    /** The open page first, then the other tabs. */
    @Volatile var urls: List<String> = listOf(start)
        private set
    @Volatile var pages = 1
        private set

    init { tools(); world.main.post { create() } }

    /** Tells the tool bar what changed. Main thread. */
    private fun tell() {
        val t = tabs.getOrNull(cur) ?: return
        url = t.url; pages = tabs.size; urls = listOf(t.url) + tabs.filter { it !== t }.map { it.url }
        val s = Shown(tabs.map { it.title }, cur, t.url, full != null || t.web?.canGoBack() == true, loading)
        world.gl { shown = s; tools(); if (tabbed) title = s.titles[s.cur].ifEmpty { "Browser" } else if (s.titles[0].isNotEmpty()) title = s.titles[0]; barDirty = true }
    }

    private lateinit var field: Btn
    private fun tools() {
        val l = ArrayList<Btn>()
        fun b(x0: Float, y0: Float, x1: Float, y1: Float, icon: String, f: () -> Unit) = Btn(RectF(x0 * u, y0 * u, x1 * u, y1 * u), icon, act = f).also { l.add(it) }
        val y = if (tabbed) TABS else 0f
        if (tabbed) {
            val n = shown.titles.size; val w = tabW(n)
            for (i in 0 until n) {
                val x = 14 + i * w
                b(x, 8f, x + w - (if (n > 1) 58 else 4), TABS, "tab$i") { pick(i) }
                if (n > 1) b(x + w - 56, 8f, x + w - 6, TABS, "@close") { ui { drop(i) } }
            }
            b(14 + n * w + 6, 8f, 14 + n * w + 70, TABS, "@plus") { add(null) }
        }
        b(12f, y + 8, 84f, y + 80, "@back") { ui { back() } }
        b(88f, y + 8, 160f, y + 80, "@reload") { ui { web?.reload() } }
        b(164f, y + 8, 236f, y + 80, "@home") { typed = null; topDirty = true; ui { web?.loadUrl(homeUrl) } }
        field = b(250f, y + 10, 1016f, y + 78, "field") { if (tabbed) { typed = ""; blink = 0f; topDirty = true; world.openKeyboard(this) } }
        b(1032f, y + 8, 1104f, y + 80, "@textdown") { ui { zoom(-15) } }
        b(1112f, y + 8, 1184f, y + 80, "@textup") { ui { zoom(15) } }
        b(1194f, y + 8, 1268f, y + 80, "@keys") { world.openKeyboard(this) }
        tops = l; topDirty = true
    }
    private fun tabW(n: Int) = minOf(330f, 1170f / n)

    override fun paintTop(c: Canvas) {
        c.drawColor(0xFF28323D.toInt())
        c.save(); c.scale(u, u)
        fun r(b: Btn) = RectF(b.r.left / u, b.r.top / u, b.r.right / u, b.r.bottom / u)
        val y = if (tabbed) TABS else 0f
        Ui.fill.color = 0xFF35424F.toInt(); c.drawRect(0f, y, 1280f, y + TOOLS, Ui.fill)
        if (tabbed) {
            val n = shown.titles.size; val w = tabW(n)
            for (i in 0 until n) {
                val x = 14 + i * w; val on = i == shown.cur
                if (on) { Ui.fill.color = 0xFF35424F.toInt(); c.drawRoundRect(x, 8f, x + w - 4, TABS + 20, 18f, 18f, Ui.fill) }
                Icons.draw(c, "globe", x + 34, 42f, 30f, if (on) Ui.INK else Ui.MUTED)
                val room = w - (if (n > 1) 124 else 72)
                var s = shown.titles[i].ifEmpty { "New tab" }; Ui.text.textSize = 28f
                if (Ui.text.measureText(s) > room) { s = s.take(Ui.text.breakText(s, true, room - 22, null)) + "…" }
                Ui.left(c, s, x + 60, 42f, 28f, if (on) Ui.INK else Ui.MUTED)
            }
            Ui.fill.color = 0xFF35424F.toInt(); c.drawRect(0f, y, 1280f, y + 24, Ui.fill)
        }
        for (b in tops) {
            val q = r(b); val hot = topHot(b)
            if (b === field) {
                Ui.rr(c, q, 34f, if (typed != null) 0xFF11171D.toInt() else if (hot && tabbed) 0xFF2B3742.toInt() else 0xFF232D37.toInt())
                if (typed != null) { Ui.line.color = 0xFF6FA8FF.toInt(); Ui.line.strokeWidth = 3f; c.drawRoundRect(q, 34f, 34f, Ui.line) }
                val home = shown.url.contains("appassets")
                if (tabbed) Icons.draw(c, "search", q.left + 40, q.centerY(), 38f, Ui.MUTED)
                val t = typed
                var s = if (t != null) t else if (!tabbed) title else if (home) "Search or enter website" else shown.url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
                Ui.text.textSize = 32f; val room = q.width() - 110
                if (Ui.text.measureText(s) > room) { if (t != null) { while (Ui.text.measureText(s) > room) s = s.drop(1) } else s = s.take(Ui.text.breakText(s, true, room - 26, null)) + "…" }
                if (tabbed) { Ui.left(c, s, q.left + 72, q.centerY(), 32f, if (t != null) Ui.INK else Ui.MUTED); if (t != null && blink % 1f < 0.55f) { Ui.fill.color = 0xFF6FA8FF.toInt(); val x = q.left + 76 + Ui.text.measureText(s); c.drawRect(x, q.top + 15, x + 3, q.bottom - 15, Ui.fill) } }
                else Ui.center(c, s, q.centerX(), q.centerY(), 32f, Ui.INK, room)
            } else if (b.icon.startsWith("@")) {
                if (hot) Ui.rr(c, q, minOf(q.width(), q.height()) * 0.45f, 0x40FFFFFF)
                val grey = b.icon == "@back" && !shown.back
                Icons.draw(c, b.icon, q.centerX(), q.centerY(), if (q.height() < 70) 34f else 46f, if (grey) 0xFF6B7885.toInt() else Ui.INK)
            } else if (hot && b.icon != "tab${shown.cur}") Ui.rr(c, q, 16f, 0x22FFFFFF)
        }
        c.restore()
    }

    override fun refresh(dt: Float) {
        if (typed != null) { val a = blink % 1f < 0.55f; blink += dt; if (a != (blink % 1f < 0.55f)) topDirty = true }
        super.refresh(dt)
    }

    // ---- tabs. Main thread

    private fun pick(i: Int) { typed = null; ui { if (i in tabs.indices && i != cur) { cur = i; front() } } }

    private fun front() {
        leaveFull()
        tabs.forEachIndexed { i, t -> t.web?.let { if (i == cur) { it.visibility = View.VISIBLE; it.onResume(); it.requestFocus() } else { it.visibility = View.GONE; it.onPause() } } }
        loading = false; tell()
    }

    /** GL thread. */
    fun add(u: String?, behind: Boolean = false) {
        typed = null
        if (!world.roomForPage()) { ui { web?.loadUrl(u ?: homeUrl) }; if (u == null) world.toast(if (world.tier == Tier.LITE) "Lite mode: one page at a time" else "No more pages in this mode. Close one first.", 3500); return }
        pages++
        ui { val f = frame ?: return@ui; val w = make(f); tabs.add(Tab(w, "", u ?: homeUrl)); if (!behind) cur = tabs.size - 1; front(); w.loadUrl(u ?: homeUrl) }
    }

    private fun drop(i: Int) {
        val t = tabs.getOrNull(i) ?: return
        if (tabs.size == 1) return
        tabs.removeAt(i); if (cur > i || cur >= tabs.size) cur--
        t.web?.let { frame?.removeView(it); it.stopLoading(); it.destroy() }
        front()
    }

    private fun ui(f: () -> Unit) = world.main.post { if (!dead) f() }

    /** The invisible page. It never takes the keyboard focus away from the app. */
    private class Page(ctx: Context, d: Display) : Presentation(ctx, d, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
        lateinit var v: View
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            setContentView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setCancelable(false)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create() {
        if (dead) return
        try {
            val act = world.act
            val dm = act.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val d = dm.createVirtualDisplay("vision-$id", pxW, pxH, if (world.small) 240 else 280, content.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION)
            vd = d
            val p = Page(act, d.display); pres = p
            // built with the page's own context, so text and layout use this display's size and not the phone's
            val fl = FrameLayout(p.context); frame = fl
            fl.setBackgroundColor(Ui.BG)
            val wait = TextView(p.context).apply { text = "Loading…"; textSize = 20f; setTextColor(Ui.MUTED); gravity = Gravity.CENTER }
            fl.addView(wait, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val w = make(fl); tabs.add(Tab(w, "", start))
            p.v = fl
            p.show()
            p.window?.decorView?.dispatchWindowFocusChanged(true)
            w.requestFocus()
            w.loadUrl(start)
        } catch (e: Exception) { Log.e("WebWin", "create $id", e); world.toast("Could not open $title: ${e.message}") }
    }

    private fun make(fl: FrameLayout): WebView {
        val w = WebView(fl.context)
        fl.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setUp(w)
        return w
    }

    private fun tab(v: WebView?) = tabs.firstOrNull { it.web === v }
    private fun went(v: WebView, u: String?) { val t = tab(v) ?: return; if (u != null) t.url = u; tell() }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp(w: WebView) {
        w.setBackgroundColor(Color.TRANSPARENT) // shows "Loading…" until the first page is there
        w.isLongClickable = false
        w.setOnLongClickListener { true }
        w.isHapticFeedbackEnabled = false
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true; useWideViewPort = true
            setSupportMultipleWindows(false); allowFileAccess = false
            // look like normal Chrome so sites serve the full page
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        val assets = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(world.act)).build()
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = assets.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { val s = r.url.scheme; return !(s == "http" || s == "https") }
            // white like every browser: plain pages have dark text and set no background of their own
            override fun onPageCommitVisible(v: WebView, u: String?) { v.setBackgroundColor(Color.WHITE) }
            override fun onPageStarted(v: WebView, u: String?, i: android.graphics.Bitmap?) { if (tab(v)?.web === web) loading = true; went(v, u) }
            override fun onPageFinished(v: WebView, u: String?) {
                v.evaluateJavascript(SELECT_JS, null)
                val t = v.title
                tab(v)?.title = if (u?.contains("appassets") == true) (if (tabbed) "" else title) else (t ?: "").take(60)
                if (tab(v)?.web === web) loading = false
                went(v, u)
            }
            override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) { went(v, u) }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                val t = tab(v); val i = tabs.indexOf(t)
                if (tabs.size > 1 && i >= 0) { drop(i); world.toast("A page used too much memory and was closed") }
                else world.gl { world.toast("The page used too much memory and was closed"); world.close(this@WebWin) }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, t: String?) { if (v.url?.contains("appassets") != true && !t.isNullOrBlank()) { tab(v)?.title = t.take(60); tell() } }
            override fun onShowCustomView(v: View, cb: CustomViewCallback) {
                if (full != null) { cb.onCustomViewHidden(); return }
                full = v; fullCb = cb
                frame?.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            override fun onHideCustomView() = leaveFull()
            // page pop-ups cannot open on an invisible display, so answer them here
            override fun onJsAlert(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.confirm(); world.toast(m ?: ""); return true }
            override fun onJsConfirm(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.cancel(); world.toast((m ?: "") + "  (answered: Cancel)"); return true }
            override fun onJsPrompt(v: WebView?, u: String?, m: String?, d: String?, r: JsPromptResult): Boolean { r.cancel(); return true }
            override fun onJsBeforeUnload(v: WebView?, u: String?, m: String?, r: JsResult): Boolean { r.confirm(); return true }
        }
    }

    private fun leaveFull() { full?.let { frame?.removeView(it) }; full = null; fullCb?.onCustomViewHidden(); fullCb = null }
    private fun back() { if (full != null) leaveFull() else if (web?.canGoBack() == true) web?.goBack(); tell() }
    private fun zoom(d: Int) { web?.settings?.let { it.textZoom = (it.textZoom + d).coerceIn(55, 220) } }
    fun load(u: String) { ui { web?.loadUrl(u) } }

    // ---- touch

    private fun send(a: Int, x: Float, y: Float) {
        val v = pres?.window?.decorView ?: return
        val e = MotionEvent.obtain(downT, SystemClock.uptimeMillis(), a, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        v.dispatchTouchEvent(e); e.recycle()
    }

    private var owner = -1
    override fun press(pid: Int, px: Float, py: Float) { if (owner >= 0) return; owner = pid; if (typed != null) { typed = null; topDirty = true }; ui { downT = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN, px, py) } }
    override fun drag(pid: Int, px: Float, py: Float) {
        if (pid != owner) return
        dx = px; dy = py
        if (!dragQueued) { dragQueued = true; ui { dragQueued = false; send(MotionEvent.ACTION_MOVE, dx, dy) } }
    }
    override fun release(pid: Int, px: Float, py: Float, cancel: Boolean) {
        if (pid != owner) return
        owner = -1
        ui {
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, px, py)
            if (!cancel) world.main.postDelayed({ if (!dead) web?.evaluateJavascript("$FIND_JS;__avE(__avA())") { if (it == "true") world.gl { world.openKeyboard(this) } } }, 260)
        }
    }

    // ---- typing

    override fun typeText(s: String) { val t = typed; if (t != null) { typed = t + s; blink = 0f; topDirty = true } else ui { web?.evaluateJavascript("$FIND_JS;__avT(${JSONObject.quote(s)})", null) } }
    override fun backspace(n: Int) { val t = typed; if (t != null) { typed = t.dropLast(n); blink = 0f; topDirty = true } else ui { web?.evaluateJavascript("$FIND_JS;__avD($n)", null) } }
    override fun enter() {
        val t = typed ?: return ui { web?.evaluateJavascript("$FIND_JS;__avN()", null) }.let {}
        typed = null; topDirty = true
        val q = t.trim(); if (q.isEmpty()) return
        load(if (Regex("^(https?://)?[\\w-]+(\\.[\\w-]+)+(:\\d+)?(/\\S*)?$").matches(q)) (if (q.startsWith("http")) q else "https://$q") else "https://www.google.com/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))
    }
    /** Debug: taps the address field. */
    fun tapField() = field.act()

    fun pause(p: Boolean) { ui { if (p) tabs.forEach { it.web?.onPause() } else web?.onResume() } }

    override fun free() {
        super.free()
        world.main.post {
            dead = true
            try { leaveFull(); pres?.dismiss(); frame?.removeAllViews(); tabs.forEach { it.web?.stopLoading(); it.web?.destroy() }; vd?.release() } catch (e: Exception) { Log.w("WebWin", "free", e) }
            tabs.clear(); pres = null; vd = null
            world.gl { content.free() }
        }
    }

    companion object {
        private const val TABS = 72f
        private const val TOOLS = 88f

        /** Finds the text box in use, also inside frames, and types into it like a keyboard would. */
        private const val FIND_JS = """if(!window.__avA){window.__avA=function(){var a=document.activeElement;try{while(a){if(a.tagName==='IFRAME'&&a.contentDocument&&a.contentDocument.activeElement)a=a.contentDocument.activeElement;else if(a.shadowRoot&&a.shadowRoot.activeElement)a=a.shadowRoot.activeElement;else break}}catch(e){}return a};
window.__avE=function(a){if(!a)return false;if(a.isContentEditable||a.tagName==='TEXTAREA')return true;return a.tagName==='INPUT'&&!/^(button|checkbox|radio|range|submit|color|file|image|reset|hidden)$/i.test(a.type)};
window.__avS=function(a,v,c){var p=a.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;Object.getOwnPropertyDescriptor(p,'value').set.call(a,v);try{a.setSelectionRange(c,c)}catch(e){}a.dispatchEvent(new Event('input',{bubbles:true}))};
window.__avT=function(t){var a=__avA();if(!__avE(a))return;var d=a.ownerDocument;if(d.execCommand('insertText',false,t))return;if('value' in a){var s=a.selectionStart,e=a.selectionEnd,v=a.value;if(s==null){s=e=v.length}__avS(a,v.slice(0,s)+t+v.slice(e),s+t.length)}};
window.__avD=function(n){var a=__avA();if(!__avE(a))return;var d=a.ownerDocument;for(var i=0;i<n;i++){if(d.execCommand('delete',false,null))continue;if('value' in a){var s=a.selectionStart,e=a.selectionEnd,v=a.value;if(s==null){s=e=v.length}if(s===e)s=Math.max(0,s-1);__avS(a,v.slice(0,s)+v.slice(e),s)}}};
window.__avN=function(){var a=__avA();if(!a)return;var o={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};var ok=a.dispatchEvent(new KeyboardEvent('keydown',o));ok=a.dispatchEvent(new KeyboardEvent('keypress',o))&&ok;a.dispatchEvent(new KeyboardEvent('keyup',o));if(!ok)return;if(a.tagName==='TEXTAREA'||a.isContentEditable){if(!(a.form&&/search|q/i.test(a.name||''))){__avT('\n');return}}if(a.form){if(a.form.requestSubmit)a.form.requestSubmit();else a.form.submit()}}}"""

        /** Drop-down lists normally open a system pop-up. Show a list inside the page instead. */
        private const val SELECT_JS = """(function(){if(window.__avSel)return;window.__avSel=1;document.addEventListener('mousedown',function(e){var s=e.target&&e.target.closest&&e.target.closest('select');if(!s||s.multiple||s.disabled)return;e.preventDefault();var b=document.createElement('div');b.style.cssText='position:fixed;inset:0;z-index:2147483647;background:rgba(0,0,0,.6);display:flex;align-items:center;justify-content:center';var l=document.createElement('div');l.style.cssText='background:#141c30;color:#fff;max-height:80%;overflow:auto;border-radius:18px;min-width:50%;font:22px sans-serif';[].forEach.call(s.options,function(o,i){var d=document.createElement('div');d.textContent=o.text;d.style.cssText='padding:18px 26px;border-bottom:1px solid #2a3350;'+(i===s.selectedIndex?'background:#1e7fa6':'');d.onclick=function(v){v.stopPropagation();s.selectedIndex=i;s.dispatchEvent(new Event('input',{bubbles:true}));s.dispatchEvent(new Event('change',{bubbles:true}));b.remove()};l.appendChild(d)});b.onclick=function(){b.remove()};b.appendChild(l);document.body.appendChild(b)},true)})()"""
    }
}
