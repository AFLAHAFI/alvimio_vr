package com.alvimio.vision

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewAssetLoader

/**
 * The floating screen: a header (drag area, tabs, actions), a quick-link row,
 * and three WebViews (Browser, YouTube, Laptop Cast). Fullscreen video stays inside the panel.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class ScreenPanel(private val act: MainActivity) {

    val view = FrameLayout(act)
    private val content = FrameLayout(act)
    private val fs = FrameLayout(act)
    private val quick = LinearLayout(act)
    private val tabs = ArrayList<TextView>()
    private val tabColors = ArrayList<Int>()
    private val title = TextView(act)
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var current = 0
    private val loaded = BooleanArray(3)
    private var quickRow: View? = null

    private val assetLoader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(act))
        .build()

    private val chrome = object : WebChromeClient() {
        override fun onShowCustomView(v: View, cb: CustomViewCallback) {
            if (customView != null) { cb.onCustomViewHidden(); return }
            customView = v; customCb = cb
            fs.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            fs.visibility = View.VISIBLE
        }
        override fun onHideCustomView() { hideCustom() }
    }

    private val browser = makeWebView()
    private val youtube = makeWebView()
    private val cast = makeWebView()
    private val webs = listOf(browser, youtube, cast)

    init {
        view.background = glass(act, 22f, 0xEB0A0F1A.toInt(), 0x47FFFFFF)
        view.clipToOutline = true

        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        view.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // ---- header (SK Vision style: round tabs, grab bar, round actions) ----
        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(act.dp(10), act.dp(6), act.dp(10), act.dp(4))
        }
        col.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(54)))
        val drag = act.dragListener { act.screenPanel }
        header.setOnTouchListener(drag)

        val tabDefs = listOf(Triple("🌐", 0xFF3D7CFF.toInt(), "Browser"), Triple("▶", 0xFFFF2D2D.toInt(), "YouTube"), Triple("💻", 0xFF14B8D6.toInt(), "Cast"))
        tabDefs.forEachIndexed { i, (icon, color, _) ->
            val b = round(act, icon, color, 17f) { showTab(i) }
            tabs.add(b); tabColors.add(color)
            header.addView(b, LinearLayout.LayoutParams(act.dp(42), act.dp(42)).apply { marginEnd = act.dp(8) })
        }
        title.apply { textSize = 15f; setTextColor(0xD9FFFFFF.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(act.dp(4), 0, 0, 0) }
        header.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val grabArea = FrameLayout(act).apply { setOnTouchListener(drag) }
        grabArea.addView(View(act).apply { background = glass(act, 5f, 0x66FFFFFF, 0x00000000) },
            FrameLayout.LayoutParams(act.dp(120), act.dp(8), Gravity.CENTER))
        header.addView(grabArea, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        fun action(label: String, color: Int, fn: () -> Unit) {
            header.addView(round(act, label, color, 16f, fn), LinearLayout.LayoutParams(act.dp(42), act.dp(42)).apply { marginStart = act.dp(8) })
        }
        action("◀", 0x40FFFFFF) { goBack() }
        action("⟳", 0x40FFFFFF) { webs[current].reload() }
        action("⌨", 0xFF6C7385.toInt()) { act.openKeyboard() }
        action("−", 0x40FFFFFF) { act.scalePanel(act.screenPanel, 1f / 1.15f) }
        action("+", 0x40FFFFFF) { act.scalePanel(act.screenPanel, 1.15f) }

        // ---- quick links (browser tab) ----
        quick.orientation = LinearLayout.HORIZONTAL
        quick.gravity = Gravity.CENTER_VERTICAL
        quick.setPadding(act.dp(8), 0, act.dp(8), act.dp(6))
        val links = listOf(
            "Google" to "https://www.google.com",
            "YouTube" to "https://m.youtube.com",
            "Wikipedia" to "https://en.m.wikipedia.org",
            "മലയാളം" to "https://www.manoramaonline.com",
            "GitHub" to "https://github.com"
        )
        for ((label, url) in links) {
            quick.addView(pill(act, label, 13f) { loadInBrowser(url) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(38)).apply { marginEnd = act.dp(6) })
        }
        quick.addView(pill(act, "🎤 Search", 13f) { act.voiceSearch("en-IN") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(38)).apply { marginEnd = act.dp(6) })
        quick.addView(pill(act, "🎤 മലയാളം", 13f) { act.voiceSearch("ml-IN") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(38)))
        val qs = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(quick) }
        col.addView(qs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- content ----
        col.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        for (w in webs) content.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fs.setBackgroundColor(Color.BLACK)
        fs.visibility = View.GONE
        content.addView(fs, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        cast.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoader.shouldInterceptRequest(request.url)
        }
        quickRow = qs
        showTab(0)
    }


    private fun makeWebView(): WebView = WebView(act).apply {
        setBackgroundColor(Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.setSupportMultipleWindows(false)
        // look like normal Chrome so sites (YouTube) serve the full experience
        settings.userAgentString = settings.userAgentString.replace("; wv", "")
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val s = request.url.scheme ?: return true
                return !(s == "http" || s == "https") // never open other apps
            }
        }
        webChromeClient = chrome
    }

    fun showTab(i: Int) {
        current = i
        webs.forEachIndexed { j, w -> w.visibility = if (j == i) View.VISIBLE else View.INVISIBLE }
        tabs.forEachIndexed { j, t -> t.background = roundBg(act, tabColors[j], j == i); t.alpha = if (j == i) 1f else 0.7f }
        title.text = listOf("Browser", "YouTube", "Laptop Cast")[i]
        quickRow?.visibility = if (i == 0) View.VISIBLE else View.GONE
        if (!loaded[i]) {
            loaded[i] = true
            when (i) {
                0 -> browser.loadUrl("https://www.google.com")
                1 -> youtube.loadUrl("https://m.youtube.com")
                2 -> cast.loadUrl("https://appassets.androidplatform.net/assets/cast/receiver.html")
            }
        }
    }

    fun loadInBrowser(url: String) {
        loaded[0] = true
        browser.loadUrl(url)
        showTab(0)
    }

    fun reload() = webs[current].reload()

    /** Types into whatever text box is focused on the current page. */
    fun typeText(s: String) {
        val w = webs[current]
        w.requestFocus()
        w.evaluateJavascript("document.execCommand('insertText', false, " + org.json.JSONObject.quote(s) + ");", null)
    }

    fun typeKey(code: Int) {
        val w = webs[current]
        w.requestFocus()
        if (code == KeyEvent.KEYCODE_DEL) {
            w.evaluateJavascript("document.execCommand('delete', false, null);", null)
        } else {
            w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            w.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
    }

    private fun hideCustom() {
        customView?.let { fs.removeView(it) }
        fs.visibility = View.GONE
        customView = null
        customCb?.onCustomViewHidden()
        customCb = null
    }

    /** Returns true if something went back. */
    fun goBack(): Boolean {
        if (customView != null) { hideCustom(); return true }
        val w = webs[current]
        if (w.canGoBack()) { w.goBack(); return true }
        return false
    }

    fun pause() = webs.forEach { it.onPause() }
    fun resume() = webs.forEach { it.onResume() }
    fun destroy() = webs.forEach { it.destroy() }
}
