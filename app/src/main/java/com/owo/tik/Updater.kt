package com.owo.tik

// OWO in-app updater (shared by every OWO app; template: ~/Projects/owo-kit/Updater.kt.template).
// Checks GitHub Releases on every open (at most every 6 h; a tiny redirect, not the rate-limited API),
// pre-downloads the APK on free Wi-Fi so installing takes seconds, and keeps a small "update ready"
// strip on screen after "Later". Installs through PackageInstaller. Same signing key required.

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
    private const val EVERY_MS = 6 * 3600_000L
    private const val SNOOZE_MS = 24 * 3600_000L      // "Later" hides the big sheet this long (the strip stays)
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

    /** done(release) on the main thread when the big sheet should show, else done(null).
     *  force = from "Check for updates" (ignores the 6 h limit and "Later"). The strip uses [available]. */
    fun check(c: Context, repo: String, force: Boolean, done: (Release?) -> Unit) {
        val p = prefs(c); val now = System.currentTimeMillis()
        val app = c.applicationContext
        if (!online(c) || (!force && now - p.getLong("last", 0) < EVERY_MS)) { done(sheetFor(app, force)); return }
        p.edit().putLong("last", now).apply()
        thread {
            val r = try { find(repo, current(app)) } catch (e: Exception) { android.util.Log.w("OwoUpdater", "check", e); null }
            if (r != null) {
                p.edit().putString("aVer", r.version).putString("aNotes", r.notes).putString("aUrl", r.url).putLong("aSize", r.size).apply()
                if (!metered(app)) prefetch(app, r)
            }
            main.post { done(sheetFor(app, force)) }
        }
    }

    /** the newer release we know about (kept between opens, even offline), or null */
    fun available(c: Context): Release? {
        val p = prefs(c); val v = p.getString("aVer", "") ?: ""
        if (v.isEmpty() || !newer(v, current(c))) { tidy(c); return null }
        return Release(v, p.getString("aNotes", "") ?: "", p.getString("aUrl", "") ?: "", p.getLong("aSize", 0))
    }
    private fun sheetFor(c: Context, force: Boolean): Release? {
        val r = available(c) ?: return null
        val p = prefs(c)
        val snoozed = p.getString("later", "") == r.version && System.currentTimeMillis() - p.getLong("laterAt", 0) < SNOOZE_MS
        return if (force || !snoozed) r else null
    }

    private fun head(url: String, follow: Boolean): HttpURLConnection {
        val k = URL(url).openConnection() as HttpURLConnection
        k.instanceFollowRedirects = follow; k.requestMethod = "HEAD"
        k.connectTimeout = 8000; k.readTimeout = 8000; k.setRequestProperty("User-Agent", "OWO-app")
        return k
    }

    /** newest release if it beats [have]: tag from github.com's /latest redirect, APK by its fixed name */
    private fun find(repo: String, have: String): Release? {
        val base = "https://github.com/$OWNER/$repo/releases"
        val loc = head("$base/latest", false).let { k -> try { k.getHeaderField("Location") } finally { k.disconnect() } }
            ?: throw java.io.IOException("no latest release")
        val tag = loc.substringAfterLast("/tag/", "")
        if (tag.isEmpty() || !newer(tag, have)) return null
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        for (name in listOf("$repo-$abi.apk", "$repo.apk")) {
            val url = "$base/download/$tag/$name"
            val k = head(url, true)
            try { if (k.responseCode == 200) return Release(tag.trimStart('v', 'V'), notes(repo, tag), url, k.contentLengthLong.coerceAtLeast(0)) }
            finally { k.disconnect() }
        }
        return null
    }

    /** release notes are a nice extra: the API may be rate-limited on shared Wi-Fi, so never depend on it */
    private fun notes(repo: String, tag: String): String = try {
        val con = URL("https://api.github.com/repos/$OWNER/$repo/releases/tags/$tag").openConnection() as HttpURLConnection
        con.connectTimeout = 5000; con.readTimeout = 5000
        con.setRequestProperty("Accept", "application/vnd.github+json"); con.setRequestProperty("User-Agent", "OWO-app")
        appNotes(JSONObject(con.inputStream.bufferedReader().use { it.readText() }).optString("body"))
    } catch (e: Exception) { "" }

    // ---- quiet pre-download on free Wi-Fi ----
    private fun dir(c: Context) = File(c.filesDir, "update").apply { mkdirs() }
    private fun fileFor(c: Context, r: Release) = File(dir(c), "${r.version}.apk")
    /** already downloaded and complete: installing is instant */
    fun ready(c: Context, r: Release) = fileFor(c, r).let { it.exists() && (r.size <= 0 || it.length() == r.size) }
    @Volatile private var fetching = false
    private fun prefetch(c: Context, r: Release) {
        if (fetching || ready(c, r)) return
        fetching = true
        try { fetch(r, fileFor(c, r), null) } catch (e: Exception) { android.util.Log.w("OwoUpdater", "prefetch", e) }
        finally { fetching = false }
    }
    /** old downloads go once the update is installed */
    private fun tidy(c: Context) { File(c.filesDir, "update").listFiles()?.forEach { it.delete() } }

    private fun fetch(r: Release, f: File, status: ((String) -> Unit)?) {
        val part = File(f.path + ".part")
        val con = URL(r.url).openConnection() as HttpURLConnection
        con.instanceFollowRedirects = true; con.setRequestProperty("User-Agent", "OWO-app")
        con.connectTimeout = 15_000; con.readTimeout = 30_000
        if (con.responseCode != 200) throw java.io.IOException("GitHub answered ${con.responseCode}")
        val total = con.contentLengthLong.takeIf { it > 0 } ?: r.size
        var got = 0L; var lastPct = -1
        con.inputStream.use { inp -> part.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = inp.read(buf); if (n < 0) break
                out.write(buf, 0, n); got += n
                val pct = if (total > 0) (got * 100 / total).toInt() else -1
                if (status != null && pct != lastPct) { lastPct = pct; main.post { status(if (pct >= 0) "Downloading… $pct%" else "Downloading…") } }
            }
        } }
        con.disconnect()
        if (total > 0 && got != total) { part.delete(); throw java.io.IOException("the download was cut short") }
        part.renameTo(f)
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
        val f = fileFor(a, r)
        thread {
            try {
                if (!ready(a, r)) fetch(r, f, status)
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
