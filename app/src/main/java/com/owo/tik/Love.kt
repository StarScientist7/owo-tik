package com.owo.tik

// OWO "love tracker" (shared by every OWO app; template: ~/Projects/owo-kit/Love.kt.template).
// Counts phones, not people: an anonymous Firebase sign-in gives each install a random uid.
//   apps/<app>/users/<uid> = first-seen time  -> ALL-TIME
//   apps/<app>/live/<uid>  = last heartbeat   -> LIVE (seen in the last 5 s)
//   apps/<app>/days/<day>/<uid> = {v version, c country, m model, a android sdk, o opens, s saves, t time}
//     one row per phone per day (UTC+3); only the owner's laptop dashboard can read these.
// Heartbeat every 3 s only while the app is on screen; removed on pause. Plain REST, no SDK.

import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

object Love {
    // fill these from the Firebase console (both are public by design; the database rules do the guarding)
    const val DB = "https://owo-stats-default-rtdb.europe-west1.firebasedatabase.app"
    const val KEY = "AIzaSyCLVbj9ldx5mRm_Bxtjl1fmqnthWth8ZNc"   // Firebase project owo-stats
    private val APP = if (BuildConfig.DEBUG) "owo-test" else "owo-tik"   // test builds never count as real users
    private const val BEAT_MS = 3_000L     // live means live: at most 5 s old
    private const val LIVE_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private var token = ""; private var tokenUntil = 0L; private var uid = ""
    private var skew = 0L          // server time - phone time, learnt from each heartbeat
    private var beating = false
    @Volatile var live = -1; @Volatile var allTime = -1   // -1 = unknown

    private fun prefs(c: Context) = c.getSharedPreferences("love", Context.MODE_PRIVATE)
    private fun ready(c: Context) = DB.isNotBlank() && KEY.isNotBlank() && Updater.online(c)

    private fun http(method: String, url: String, body: String? = null, form: Boolean = false): Pair<Int, String> {
        val k = URL(url).openConnection() as HttpURLConnection
        k.requestMethod = method; k.connectTimeout = 10_000; k.readTimeout = 10_000
        if (body != null) {
            k.doOutput = true
            k.setRequestProperty("Content-Type", if (form) "application/x-www-form-urlencoded" else "application/json")
            k.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = k.responseCode
        // read to the end and DON'T disconnect: Android keeps the secure connection open and reuses it,
        // so a 3-second heartbeat doesn't pay for a new TLS handshake every time (that was most of the data)
        val text = (if (code < 400) k.inputStream else k.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        return code to text
    }

    /** anonymous sign-in once, then refresh the 1-hour token when needed */
    @Synchronized private fun auth(c: Context): Boolean {
        if (token.isNotBlank() && System.currentTimeMillis() < tokenUntil) return true
        val p = prefs(c); val refresh = p.getString("refresh", "") ?: ""
        val (code, text) = if (refresh.isBlank())
            http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$KEY", "{\"returnSecureToken\":true}")
        else
            http("POST", "https://securetoken.googleapis.com/v1/token?key=$KEY",
                "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(refresh, "UTF-8"), form = true)
        if (code != 200) { if (code in 400..403 && refresh.isNotBlank()) p.edit().remove("refresh").apply(); return false }
        val j = JSONObject(text)
        token = j.optString("idToken", j.optString("id_token"))
        uid = j.optString("localId", j.optString("user_id"))
        val life = j.optString("expiresIn", j.optString("expires_in", "3600")).toLongOrNull() ?: 3600
        tokenUntil = System.currentTimeMillis() + (life - 120) * 1000
        p.edit().putString("refresh", j.optString("refreshToken", j.optString("refresh_token", refresh))).apply()
        return token.isNotBlank() && uid.isNotBlank()
    }

    private fun node(path: String, q: String = "") = "$DB/apps/$APP/$path.json?auth=$token$q"
    private const val NOW = "{\".sv\":\"timestamp\"}"

    // ---- daily record ----
    private fun day(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Africa/Kampala") }
        .format(System.currentTimeMillis() + skew)
    private fun bump(c: Context, what: String) = synchronized(this) {
        val p = prefs(c); val d = day()
        if (p.getString("day", "") != d) p.edit().putString("day", d).putInt("o", 0).putInt("s", 0).apply()
        p.edit().putInt(what, p.getInt(what, 0) + 1).putBoolean("dirty", true).apply()
    }
    /** a file was saved (call from anywhere, even with the app closed); sent with the next heartbeat */
    fun saved(c: Context) = bump(c, "s")
    private fun country(c: Context): String = try {
        val t = c.getSystemService(TelephonyManager::class.java)
        listOf(t?.networkCountryIso, t?.simCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }
    } catch (e: Exception) { null }?.uppercase()?.take(3) ?: "?"
    private fun model() = (if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL
        else "${Build.MANUFACTURER} ${Build.MODEL}").trim().take(60)
    private fun sendDay(c: Context) {
        val p = prefs(c); val d = day()
        if (p.getString("day", "") != d) p.edit().putString("day", d).putInt("o", 0).putInt("s", 0).putBoolean("dirty", true).apply()
        if (!p.getBoolean("dirty", false) && p.getString("sent", "") == d) return
        val j = JSONObject().put("v", Updater.current(c).take(20)).put("c", country(c)).put("m", model())
            .put("a", Build.VERSION.SDK_INT).put("o", p.getInt("o", 0).coerceIn(0, 1000)).put("s", p.getInt("s", 0).coerceIn(0, 10000))
            .put("t", JSONObject().put(".sv", "timestamp"))
        val (code, _) = http("PUT", node("days/$d/$uid"), j.toString())
        if (code == 200) p.edit().putBoolean("dirty", false).putString("sent", d).apply()
    }

    private fun beat(c: Context) {
        if (!ready(c) || !auth(c)) return
        val p = prefs(c)
        if (!p.getBoolean("counted", false)) {          // first time ever: join the all-time list
            val (code, _) = http("PUT", node("users/$uid"), NOW)
            if (code == 200 || code == 401) p.edit().putBoolean("counted", true).apply()   // 401 = already there
        }
        val (code, text) = http("PUT", node("live/$uid"), NOW)
        if (code == 200) text.trim().toLongOrNull()?.let { skew = it - System.currentTimeMillis() }
        sendDay(c)
    }

    /** fetch both numbers (background); done() on the main thread */
    fun count(c: Context, done: () -> Unit) {
        val app = c.applicationContext
        thread {
            try {
                if (ready(app) && auth(app)) {
                    val since = System.currentTimeMillis() + skew - LIVE_MS
                    val q = "&orderBy=" + URLEncoder.encode("\"\$value\"", "UTF-8") + "&startAt=$since"
                    http("GET", node("live", q)).let { (code, t) -> if (code == 200) live = keys(t) }
                    http("GET", node("users", "&shallow=true")).let { (code, t) -> if (code == 200) allTime = keys(t) }
                }
            } catch (e: Exception) { }
            main.post(done)
        }
    }
    private fun keys(t: String) = if (t.trim() == "null") 0 else JSONObject(t).length()

    private val inFlight = java.util.concurrent.atomic.AtomicBoolean(false)   // never stack beats on a slow network
    private val loop = object : Runnable {
        lateinit var ctx: Context
        override fun run() {
            if (!beating) return
            val c = ctx
            if (inFlight.compareAndSet(false, true)) thread { try { beat(c) } catch (e: Exception) { } finally { inFlight.set(false) } }
            main.postDelayed(this, BEAT_MS)
        }
    }

    fun resume(c: Context) {
        if (DB.isBlank() || beating) return
        bump(c.applicationContext, "o")      // one app open
        beating = true; loop.ctx = c.applicationContext; main.post(loop)
    }

    fun pause(c: Context) {
        if (!beating) return
        beating = false; main.removeCallbacks(loop)
        val app = c.applicationContext
        thread { try { if (ready(app) && token.isNotBlank()) http("DELETE", node("live/$uid")) } catch (e: Exception) { } }
    }
}
