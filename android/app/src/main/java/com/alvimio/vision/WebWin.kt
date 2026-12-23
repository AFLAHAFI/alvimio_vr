package com.alvimio.vision

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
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
 * A web page as a floating window. The page lives on its own small invisible display,
 * and that display draws straight into a GPU texture.
 */
class WebWin(world: World, id: String, title: String, icon: String, private val homeUrl: String, startUrl: String? = null, width: Float = 0.8f)
    : GlWin(world, id, title, icon, width, if (world.small) 960 else 1280, if (world.small) 570 else 760), Typing {

    override val content = ExtTex(pxW, pxH, world.main)
    override val holdToGrab = true
    private var vd: VirtualDisplay? = null
    private var pres: Page? = null
    private var web: WebView? = null
    private var frame: FrameLayout? = null
    private var full: View? = null
    private var fullCb: WebChromeClient.CustomViewCallback? = null
    private var downT = 0L
    @Volatile private var dx = 0f
    @Volatile private var dy = 0f
    @Volatile private var dragQueued = false
    @Volatile var url: String = startUrl ?: homeUrl
        private set
    private var dead = false

    init {
        bars = listOf(
            BarBtn(0, "◀") { ui { back() } }, BarBtn(1, "⟳") { ui { web?.reload() } }, BarBtn(2, "🏠") { ui { web?.loadUrl(homeUrl) } },
            BarBtn(3, "⌨") { world.openKeyboard(this) }, BarBtn(7, "A−") { ui { zoom(-15) } }, BarBtn(8, "A+") { ui { zoom(15) } }, closeBtn())
        world.main.post { create() }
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
            val w = WebView(p.context); web = w
            fl.setBackgroundColor(Ui.BG)
            val wait = TextView(p.context).apply { text = "Loading…"; textSize = 20f; setTextColor(Ui.MUTED); gravity = Gravity.CENTER }
            fl.addView(wait, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            fl.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setUp(w)
            p.v = fl
            p.show()
            p.window?.decorView?.dispatchWindowFocusChanged(true)
            w.requestFocus()
            w.loadUrl(url)
        } catch (e: Exception) { Log.e("WebWin", "create $id", e); world.toast("Could not open $title: ${e.message}") }
    }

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
            override fun onPageStarted(v: WebView, u: String?, i: android.graphics.Bitmap?) { if (u != null) url = u }
            override fun onPageFinished(v: WebView, u: String?) {
                v.evaluateJavascript(SELECT_JS, null)
                val t = v.title
                if (!t.isNullOrBlank() && u?.contains("appassets") != true) world.gl { this@WebWin.title = t.take(40); barDirty = true }
            }
            override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) { if (u != null) url = u }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                world.gl { world.toast("The page used too much memory and was closed"); world.close(this@WebWin) }
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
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
    private fun back() { if (full != null) leaveFull() else if (web?.canGoBack() == true) web?.goBack() }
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
    override fun press(pid: Int, px: Float, py: Float) { if (owner >= 0) return; owner = pid; ui { downT = SystemClock.uptimeMillis(); send(MotionEvent.ACTION_DOWN, px, py) } }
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

    override fun typeText(s: String) = Unit.also { ui { web?.evaluateJavascript("$FIND_JS;__avT(${JSONObject.quote(s)})", null) } }
    override fun backspace(n: Int) = Unit.also { ui { web?.evaluateJavascript("$FIND_JS;__avD($n)", null) } }
    override fun enter() = Unit.also { ui { web?.evaluateJavascript("$FIND_JS;__avN()", null) } }

    fun pause(p: Boolean) { ui { if (p) web?.onPause() else web?.onResume() } }

    override fun free() {
        super.free()
        world.main.post {
            dead = true
            try { leaveFull(); pres?.dismiss(); frame?.removeAllViews(); web?.stopLoading(); web?.destroy(); vd?.release() } catch (e: Exception) { Log.w("WebWin", "free", e) }
            web = null; pres = null; vd = null
            world.gl { content.free() }
        }
    }

    companion object {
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
