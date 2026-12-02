package com.owo.tik

// OWO in-app updater (shared by every OWO app; template: ~/Projects/owo-kit/Updater.kt.template).
// Checks GitHub Releases (≈5 KB, at most every 12 h), downloads the APK and installs it through
// Android's PackageInstaller (no FileProvider needed). Updates must be signed with the same key.

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Updater {
    private const val OWNER = "StarScientist7"
    private const val EVERY_MS = 12 * 3600_000L
    private val main = Handler(Looper.getMainLooper())
    private var pending: Pair<Release, (String) -> Unit>? = null

    data class Release(val version: String, val notes: String, val url: String, val size: Long)

    private fun prefs(c: Context) = c.getSharedPreferences("updater", Context.MODE_PRIVATE)
    fun current(c: Context): String = c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0"

    // needs ACCESS_NETWORK_STATE in the manifest; never crash the app over an update check
    fun online(c: Context): Boolean = try {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (e: Exception) { false }
    fun metered(c: Context) = try { c.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered } catch (e: Exception) { true }

    /** "1.10" > "1.9"; tags like "v1.5" are fine */
    fun newer(a: String, b: String): Boolean {
        val x = a.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
        return false
    }

    /** done(release) on the main thread when a newer version exists, else done(null).
     *  force = from "Check for updates" (ignores the 12 h limit and "Later"). */
    fun check(c: Context, repo: String, force: Boolean, done: (Release?) -> Unit) {
        val p = prefs(c); val now = System.currentTimeMillis()
        if (!online(c) || (!force && now - p.getLong("last", 0) < EVERY_MS)) { done(null); return }
        p.edit().putLong("last", now).apply()
        thread {
            val r = try {
                val con = URL("https://api.github.com/repos/$OWNER/$repo/releases/latest").openConnection() as HttpURLConnection
                con.connectTimeout = 8000; con.readTimeout = 8000
                con.setRequestProperty("Accept", "application/vnd.github+json"); con.setRequestProperty("User-Agent", "OWO-app")
                val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
                val tag = j.getString("tag_name")
                val assets = j.getJSONArray("assets")
                val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.getString("name").endsWith(".apk") }
                val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
                val pick = apks.firstOrNull { it.getString("name").contains(abi) } ?: apks.firstOrNull()
                if (pick == null || !newer(tag, current(c))) null
                else Release(tag.trimStart('v', 'V'), appNotes(j.optString("body")), pick.getString("browser_download_url"), pick.optLong("size"))
            } catch (e: Exception) { android.util.Log.w("OwoUpdater", "check", e); null }
            val later = p.getString("later", "") == r?.version && now - p.getLong("laterAt", 0) < 24 * 3600_000L
            main.post { done(if (r != null && (force || !later)) r else null) }
        }
    }


    /** release notes minus the GitHub-page-only bits ("Download … below", "Pick arm64 …") */
    private fun appNotes(body: String) = body.replace("\r", "").split("\n\n")
        .filterNot { p -> p.contains("below", true) && (p.contains("download", true) || p.contains("pick", true)) }
        .joinToString("\n\n").trim()

    fun later(c: Context, r: Release) = prefs(c).edit().putString("later", r.version).putLong("laterAt", System.currentTimeMillis()).apply()

    /** download + install; status() gets short progress lines on the main thread */
    fun start(a: Activity, r: Release, status: (String) -> Unit) {
        if (!a.packageManager.canRequestPackageInstalls()) {          // Android asks once per app
            pending = r to status
            status("Allow OWO to install its own updates, then come back.")
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        val f = File(a.cacheDir, "update.apk")
        thread {
            try {
                var con = URL(r.url).openConnection() as HttpURLConnection
                con.instanceFollowRedirects = true; con.setRequestProperty("User-Agent", "OWO-app")
                var hops = 0
                while (con.responseCode in 300..399 && hops++ < 5) {        // GitHub hands off to its download server
                    con = URL(con.getHeaderField("Location")).openConnection() as HttpURLConnection
                }
                val total = con.contentLengthLong.takeIf { it > 0 } ?: r.size
                var got = 0L; var lastPct = -1
                con.inputStream.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); got += n
                        val pct = if (total > 0) (got * 100 / total).toInt() else -1
                        if (pct != lastPct) { lastPct = pct; main.post { status(if (pct >= 0) "Downloading… $pct%" else "Downloading…") } }
                    }
                } }
                main.post { status("Opening the installer…") }
                install(a, f)
            } catch (e: Exception) {
                main.post { status("Download failed: ${e.message ?: "no connection"}. Try again later.") }
            }
        }
    }

    /** call from onResume: carries on after the user allowed "install unknown apps" */
    fun resume(a: Activity) {
        val p = pending ?: return
        if (a.packageManager.canRequestPackageInstalls()) { pending = null; start(a, p.first, p.second) }
    }

    private fun install(c: Context, f: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            f.inputStream().use { inp -> s.openWrite("owo.apk", 0, f.length()).use { out -> inp.copyTo(out); s.fsync(out) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val sender = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java), flags).intentSender
            s.commit(sender)
        }
    }
}

/** Android reports back here: show its "Update this app?" screen, or say what went wrong */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -99)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(c, "Update didn't install: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}",
                Toast.LENGTH_LONG).show()
        }
    }
}
