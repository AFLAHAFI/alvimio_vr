package com.alvimio.vision

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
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
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var current = 0
    private val loaded = BooleanArray(3)
    private var lastX = 0f
    private var lastY = 0f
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

        // ---- header ----
        val header = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(act.dp(8), act.dp(6), act.dp(8), act.dp(6))
        }
        col.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(58)))
        val drag = View.OnTouchListener { v, e -> onDragTouch(v, e) }
        header.setOnTouchListener(drag)

        val grip = TextView(act).apply {
            text = "⠿"; textSize = 22f; setTextColor(0xAAFFFFFF.toInt()); gravity = Gravity.CENTER
            setPadding(act.dp(8), 0, act.dp(10), 0)
            setOnTouchListener(drag)
        }
        header.addView(grip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        listOf("🌐 Browser", "▶ YouTube", "💻 Cast").forEachIndexed { i, label ->
            val b = pill(act, label, 14f) { showTab(i) }
            tabs.add(b)
            header.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(44)).apply { marginEnd = act.dp(6) })
        }
        val spacer = View(act).apply { setOnTouchListener(drag) }
        header.addView(spacer, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        fun action(label: String, fn: () -> Unit) {
            header.addView(pill(act, label, 17f, fn), LinearLayout.LayoutParams(act.dp(46), act.dp(44)).apply { marginStart = act.dp(6) })
        }
        action("◀") { goBack() }
        action("⟳") { webs[current].reload() }
        action("−") { act.scaleBy(1f / 1.12f) }
        action("+") { act.scaleBy(1.12f) }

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
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(42)).apply { marginEnd = act.dp(6) })
        }
        quick.addView(pill(act, "🎤 Search", 13f) { act.voiceSearch("en-IN") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(42)).apply { marginEnd = act.dp(6) })
        quick.addView(pill(act, "🎤 മലയാളം", 13f) { act.voiceSearch("ml-IN") },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(42)))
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

    private fun onDragTouch(v: View, e: MotionEvent): Boolean {
        val p = act.toRoot(v, e.x, e.y)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = p[0]; lastY = p[1]; view.alpha = 0.9f; act.onPanelGrab(true) }
            MotionEvent.ACTION_MOVE -> { act.onPanelDrag(p[0] - lastX, p[1] - lastY); lastX = p[0]; lastY = p[1] }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { view.alpha = 1f; act.onPanelGrab(false) }
        }
        return true
    }

    fun showTab(i: Int) {
        current = i
        webs.forEachIndexed { j, w -> w.visibility = if (j == i) View.VISIBLE else View.INVISIBLE }
        tabs.forEachIndexed { j, t -> setActive(t, j == i, act) }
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
