package com.alvimio.vision

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Checks GitHub Releases for a newer ALVIMIO Vision APK and installs it through
 * Android's normal installer (you confirm every install). Only this app is updated.
 *
 * A new version downloads by itself. A bar at the top right of the screen shows how far it is, and then one button: Install.
 * It is plain Android, so it can be read and touched even when the VR view has a problem.
 */
@SuppressLint("SetTextI18n")
class Updater(private val act: MainActivity, root: FrameLayout) {

    private enum class Step { NONE, CHECKING, LOADING, READY, FAILED }

    private var step = Step.NONE
    private var apkUrl: String? = null
    private var tag = ""
    private var code = 0L
    private var id = -1L
    /** The user went to the settings to allow installs; go on when they come back. */
    private var waiting = false
    /** The bar was closed while it downloads; it comes back when there is something to press. */
    private var hidden = false
    private var checkedAt = 0L
    private val prefs = act.getSharedPreferences("update", Context.MODE_PRIVATE)
    private var round = 0 // a new round makes old progress checks stop

    private val currentCode = PackageInfoCompat.getLongVersionCode(act.packageManager.getPackageInfo(act.packageName, 0))
    private val file: File? get() = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "update.apk") }
    private val dm = act.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    // ------------------------------------------------------------------ the bar

    private val text = TextView(act).apply { textSize = 14f; setTextColor(0xFFFFFFFF.toInt()); maxLines = 2 }
    private val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; progressTintList = ColorStateList.valueOf(ACCENT) }
    private val go = pill(act, "", 14f) { press() }.apply { background = glass(act, 22f, 0xFF2F6BFF.toInt(), 0x66FFFFFF) }
    private val no = pill(act, "✕", 15f) { close() }
    private val panel = LinearLayout(act).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = glass(act, 26f, 0xF01E262F.toInt(), 0x55FFFFFF)
        setPadding(act.dp(18), act.dp(8), act.dp(8), act.dp(8))
        val left = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        left.addView(text)
        left.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, act.dp(10)).apply { topMargin = act.dp(4) })
        addView(left, LinearLayout.LayoutParams(act.dp(190), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = act.dp(12) })
        addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, act.dp(44)).apply { marginEnd = act.dp(6) })
        addView(no, LinearLayout.LayoutParams(act.dp(44), act.dp(44)))
        isClickable = true
        visibility = View.GONE
    }

    init { root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = act.dp(8); marginEnd = act.dp(12) }) }

    private fun show(s: Step, line: String, button: String? = null, part: Float = -1f) {
        step = s
        text.text = line
        bar.visibility = if (s == Step.LOADING || s == Step.CHECKING) View.VISIBLE else View.GONE
        bar.isIndeterminate = part < 0f
        if (part >= 0f) bar.progress = (part * 1000).toInt()
        go.visibility = if (button == null) View.GONE else View.VISIBLE
        go.text = button ?: ""
        if (s != Step.LOADING) hidden = false
        panel.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    private fun close() {
        waiting = false
        if (step == Step.LOADING) hidden = true // the download goes on
        else { round++; step = Step.NONE }
        panel.visibility = View.GONE
    }

    private fun press() { if (step == Step.READY) install() else if (apkUrl != null) load() else check(false) }

    // ------------------------------------------------------------------ steps

    /** [silent]: at the start of the app. Says something only when there is a new version. */
    fun check(silent: Boolean) {
        if (step == Step.LOADING || step == Step.CHECKING) return
        checkedAt = System.currentTimeMillis()
        if (!silent) show(Step.CHECKING, "Looking for a new version…")
        thread(isDaemon = true) {
            var error = false
            var url: String? = null; var t = ""
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                t = j.getString("tag_name")
                val assets = j.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) url = a.getString("browser_download_url")
                }
            } catch (e: Exception) { Log.w(TAG, "check", e); error = true }
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                val n = t.substringAfterLast('.').toLongOrNull() ?: 0L
                when {
                    error -> if (!silent) show(Step.FAILED, "No answer from GitHub. Check the internet.", "Try again")
                    n > currentCode && url != null -> {
                        apkUrl = url; tag = t; code = n
                        if (loaded()) ready() else load()
                    }
                    silent -> if (n in 1..currentCode && id < 0) file?.delete() // it is installed now, so the download is not needed any more
                    else -> { hidden = false; show(Step.NONE, "✅ You have the latest version"); val r = ++round; act.mainHandler.postDelayed({ if (r == round && step == Step.NONE) panel.visibility = View.GONE }, 3000) }
                }
            }
        }
    }

    /** The Update button in the app ring. */
    fun updateNow() {
        hidden = false
        when {
            step == Step.LOADING || step == Step.CHECKING -> panel.visibility = View.VISIBLE
            apkUrl == null || step == Step.NONE -> check(false)
            loaded() -> install()
            else -> load()
        }
    }

    /** Back in the app, for example from the settings page. */
    fun resumed() {
        if (waiting) {
            waiting = false
            if (allowed()) install() else show(Step.READY, "Android must allow ALVIMIO Vision to install updates", "Allow")
        } else if (checkedAt > 0 && System.currentTimeMillis() - checkedAt > 3 * 3600_000L && step == Step.NONE) check(true)
    }

    private fun ready() = show(Step.READY, "New version $tag is ready", "Install")

    private fun allowed() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act.packageManager.canRequestPackageInstalls()

    /** The complete new version is already on the phone. */
    private fun loaded(): Boolean {
        val f = file ?: return false
        if (id >= 0 || !f.exists()) return false
        val p = act.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false // null when the file is not complete
        return p.packageName == act.packageName && PackageInfoCompat.getLongVersionCode(p) == code
    }

    private fun load() {
        val url = apkUrl ?: return
        // a download from the last time the app was open may still be running
        val old = prefs.getLong("id", -1L)
        if (old >= 0 && prefs.getString("tag", "") == tag && status(old) in intArrayOf(DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED)) id = old
        else {
            if (old >= 0) try { dm.remove(old) } catch (_: Exception) {}
            val f = file ?: run { show(Step.FAILED, "The phone's storage is not available", "Try again"); return }
            if (f.exists()) f.delete()
            try {
                id = dm.enqueue(DownloadManager.Request(Uri.parse(url)).setTitle("ALVIMIO Vision $tag")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE).setAllowedOverRoaming(false)
                    .setDestinationInExternalFilesDir(act, Environment.DIRECTORY_DOWNLOADS, "update.apk"))
            } catch (e: Exception) { Log.w(TAG, "enqueue", e); show(Step.FAILED, "Download could not start", "Try again"); return }
            prefs.edit().putLong("id", id).putString("tag", tag).apply()
        }
        show(Step.LOADING, "Downloading $tag…")
        follow(++round)
    }

    private fun status(i: Long): Int = try { dm.query(DownloadManager.Query().setFilterById(i))?.use { c -> if (c.moveToFirst()) c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else 0 } ?: 0 } catch (_: Exception) { 0 }

    private fun follow(r: Int) {
        act.mainHandler.postDelayed({
            if (r != round || id < 0) return@postDelayed
            var s = DownloadManager.STATUS_FAILED; var got = 0L; var all = -1L; var why = 0
            dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) {
                    s = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    got = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    all = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    why = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                }
            }
            when (s) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    id = -1; prefs.edit().remove("id").apply()
                    if (loaded()) ready() else show(Step.FAILED, "The download is damaged", "Try again")
                }
                DownloadManager.STATUS_FAILED -> { id = -1; prefs.edit().remove("id").apply(); show(Step.FAILED, "Download failed" + (if (why > 0) " ($why)" else ""), "Try again") }
                DownloadManager.STATUS_PAUSED -> { show(Step.LOADING, "Waiting for the internet…  " + size(got, all), null, part(got, all)); follow(r) }
                else -> { show(Step.LOADING, "Downloading $tag\n" + size(got, all), null, part(got, all)); follow(r) }
            }
        }, 300)
    }

    private fun install() {
        val f = file ?: return
        if (!allowed()) { // Android asks this once
            waiting = true
            show(Step.READY, "Switch on \"Allow from this source\", then come back", "Allow")
            try { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName))) } catch (e: Exception) { Log.w(TAG, "settings", e) }
            return
        }
        show(Step.READY, "New version $tag is ready", "Install") // stays, in case the installer is closed by mistake
        try {
            act.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(act, act.packageName + ".files", f), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { Log.w(TAG, "install", e); show(Step.FAILED, "The installer did not open: ${e.message}", "Try again") }
    }

    companion object {
        private const val TAG = "Updater"
        const val API = "https://api.github.com/repos/AFLAHAFI/alvimio_vr/releases/latest"

        fun part(got: Long, all: Long) = if (all > 0) (got.toFloat() / all).coerceIn(0f, 1f) else -1f
        fun size(got: Long, all: Long) = if (all > 0) "%.1f of %.1f MB  ·  %d%%".format(got / 1e6, all / 1e6, got * 100 / all) else "%.1f MB".format(got / 1e6)
    }
}
