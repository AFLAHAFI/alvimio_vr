package com.alvimio.vision

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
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
 */
class Updater(private val act: MainActivity) {

    private var apkUrl: String? = null
    private var tag: String? = null
    private var downloadId = -1L

    private val currentCode: Long =
        PackageInfoCompat.getLongVersionCode(act.packageManager.getPackageInfo(act.packageName, 0))

    fun check(silent: Boolean) {
        thread(isDaemon = true) {
            try {
                val c = URL(API).openConnection() as HttpURLConnection
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val t = j.getString("tag_name")
                val code = t.substringAfterLast('.').toLongOrNull() ?: 0L
                val assets = j.getJSONArray("assets")
                var url: String? = null
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) url = a.getString("browser_download_url")
                }
                act.runOnUiThread {
                    if (code > currentCode && url != null) {
                        apkUrl = url; tag = t
                        act.toast("⬇ Update $t is ready. Open your hand, More, Update.", 6000)
                    } else if (!silent) act.toast("✅ You have the latest version")
                }
            } catch (e: Exception) {
                if (!silent) act.runOnUiThread { act.toast("Update check failed. Check internet.") }
            }
        }
    }

    fun updateNow() {
        val url = apkUrl
        if (url == null) { act.toast("Checking for updates…"); check(false); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !act.packageManager.canRequestPackageInstalls()) {
            act.toast("Allow ALVIMIO Vision to install updates, then tap Update again", 5000)
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
            return
        }
        val dir = act.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return
        val file = File(dir, "update.apk")
        if (file.exists()) file.delete()
        val dm = act.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle("ALVIMIO Vision ${tag ?: ""}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(act, Environment.DIRECTORY_DOWNLOADS, "update.apk")
        downloadId = dm.enqueue(req)
        act.toast("⬇ Downloading update…", 4000)
        poll(dm, file)
    }

    private fun poll(dm: DownloadManager, file: File) {
        val id = downloadId
        act.mainHandler.postDelayed({
            val cur = dm.query(DownloadManager.Query().setFilterById(id))
            var status = -1
            if (cur != null) {
                if (cur.moveToFirst()) status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                cur.close()
            }
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> install(file)
                DownloadManager.STATUS_FAILED -> act.toast("Download failed. Try again.")
                else -> poll(dm, file)
            }
        }, 800)
    }

    private fun install(file: File) {
        val uri = FileProvider.getUriForFile(act, act.packageName + ".files", file)
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        act.startActivity(i)
    }

    companion object {
        const val API = "https://api.github.com/repos/AFLAHAFI/alvimio_vr/releases/latest"
    }
}
