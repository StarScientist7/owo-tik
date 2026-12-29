package com.owo.tik

// OWO "love tracker" v3 (shared by every OWO app; template: ~/Projects/owo-kit/Love.kt.template).
// Counts phones, not people: an anonymous Firebase sign-in gives each install a random uid.
//   apps/<app>/users/<uid> = first-seen time  -> ALL-TIME
//   apps/<app>/live/<uid>  = last heartbeat   -> LIVE (seen in the last 5 s)
//   apps/<app>/days/<day>/<uid> = {v version, c country, m model, a android sdk, o opens, s saves, i installed by, t time}
//     one row per phone per day (UTC+3); only the owner's laptop dashboard can read these.
// Heartbeat every 3 s only while the app is on screen; removed on pause. Plain REST, no SDK.
// Offline use still counts: each day's numbers are kept in a small file (safe across processes) and
// LoveJob sends any unsent days as soon as the phone is online, even if the app is never opened again.

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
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
    const val KEY = "AIzaSyCLVbj9ldx5mRm_Bxtjl1fmqnthWth8ZNc"   // Firebase project owo-stats (shared by all OWO apps)
    private val APP = if (BuildConfig.DEBUG) "owo-test" else "owo-tik"   // test builds never count as real users
    private const val BEAT_MS = 3_000L     // live means live: at most 5 s old
    private const val LIVE_MS = 5_000L
    private const val KEEP_DAYS = 30       // days older than this are forgotten, sent or not
    const val JOB_ID = 707070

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

    private fun node(path: String, q: String = "", app: String = APP) = "$DB/apps/$app/$path.json?auth=$token$q"
    private val APPS = if (APP == "owo-tik") listOf(APP, "owo-tikpc") else listOf(APP)   // the love tracker: phones and computers in one number
    private const val NOW = "{\".sv\":\"timestamp\"}"

    // ---- daily records: love-days.json = { "2026-12-08": {o, s, u, so, ss, su}, ... }  (u = seconds on screen; so/ss/su = what the server already has) ----
    private fun fmt() = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("Africa/Kampala") }
    private fun day(): String = fmt().format(System.currentTimeMillis() + skew)

    /** read-modify-write the days file under a cross-process lock (services may run in their own process) */
    private fun <T> days(c: Context, f: (JSONObject) -> T): T {
        val dir = c.filesDir
        RandomAccessFile(File(dir, "love-days.lock"), "rw").channel.use { ch ->
            ch.lock().use {
                val file = File(dir, "love-days.json")
                val j = try { JSONObject(file.readText()) } catch (_: Exception) { JSONObject() }
                migrate(c, j)
                val r = f(j)
                val tmp = File(dir, "love-days.json.${android.os.Process.myPid()}.tmp")
                tmp.writeText(j.toString()); tmp.renameTo(file)
                return r
            }
        }
    }
    /** v2 kept only today's numbers in prefs: carry them over once */
    private fun migrate(c: Context, j: JSONObject) {
        val p = prefs(c); val d = p.getString("day", null) ?: return
        if (p.getBoolean("dirty", false) && !j.has(d)) j.put(d, JSONObject().put("o", p.getInt("o", 0)).put("s", p.getInt("s", 0)))
        p.edit().remove("day").remove("o").remove("s").remove("dirty").remove("sent").commit()
    }
    private fun unsent(d: JSONObject) = d.optInt("o") != d.optInt("so", -1) || d.optInt("s") != d.optInt("ss", -1) || d.optInt("u") != d.optInt("su", 0)

    // ---- "Share anonymous counts" (i menu). Off = no daily counts, no "open now" dot, no crash notes, no invite codes.
    //      Feedback the person writes, and STAR's replies to it, still work. ----
    fun sharing(c: Context) = prefs(c).getBoolean("share", true)
    fun setSharing(c0: Context, on: Boolean) {
        val c = c0.applicationContext
        prefs(c).edit().putBoolean("share", on).apply { if (!on) putLong("shareOffAt", System.currentTimeMillis()) }.apply()
        if (!on) thread { try { if (ready(c) && auth(c)) http("DELETE", node("live/$uid")) } catch (_: Exception) { } }
    }
    /** counts switched off: OWO mentions it casually, a week later, then once a month, 3 times ever */
    private val NUDGES = listOf(
        "Psst… counts are off, so STAR can't tell anyone uses me. Flip them back on in i? 🙏",
        "With counts off, STAR's flying blind. They're only numbers! The switch is in i.",
        "Last time I'll ask, promise: counts help keep me free. Back on in i, if you like.")
    fun shareNudge(c: Context): String? {
        if (sharing(c)) return null
        val p = prefs(c); val now = System.currentTimeMillis(); val n = p.getInt("shareNudges", 0)
        val off = p.getLong("shareOffAt", 0L); if (n >= NUDGES.size || off == 0L) return null
        val last = p.getLong("shareNudgeAt", 0L)
        val next = if (last > 0) last + 30 * 86_400_000L else off + 7 * 86_400_000L
        if (now < next) return null
        p.edit().putInt("shareNudges", n + 1).putLong("shareNudgeAt", now).apply()
        return NUDGES[n]
    }
    /** the tiny "why" pop-up before counts go off */
    const val WHY = "These counts are only numbers: how often the app opens, minutes used, things done. They show STAR which apps people really use and what to fix first, and keep the apps free. No names, no files, no messages. Ever."
    private fun askOff(c: Context, ask: ((() -> Unit) -> Unit)?, off: () -> Unit) {
        if (ask != null) { ask { setSharing(c, false); off() }; return }   // the app's own sheet
        try {
            android.app.AlertDialog.Builder(c)
                .setTitle("Before you switch off…")
                .setMessage(WHY)
                .setPositiveButton("Keep sharing ♥", null)
                .setNegativeButton("Switch off") { _, _ -> setSharing(c, false); off() }
                .show()
        } catch (_: Exception) { setSharing(c, false); off() }
    }
    /** the switch row for the i menu, drawn with the app's own [mk] text style and colours */
    fun shareRow(c: Context, mk: (CharSequence, Float, Int) -> android.widget.TextView, ink: Int, dim: Int, accent: Int, track: Int,
                 ask: ((() -> Unit) -> Unit)? = null): android.view.View {
        val dp = c.resources.displayMetrics.density
        val col = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (14 * dp).toInt(), 0, (4 * dp).toInt()) }
        val row = android.widget.LinearLayout(c).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        row.addView(mk("Share anonymous counts", 13.5f, ink), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(android.widget.Switch(c).apply {
            isChecked = sharing(c); contentDescription = "Share anonymous counts"
            thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent, 0xFFF2F2F2.toInt()))
            trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(accent and 0x66FFFFFF, track))
            var quiet = false
            setOnCheckedChangeListener { sw, on ->
                if (quiet) return@setOnCheckedChangeListener
                if (on) { setSharing(c, true); return@setOnCheckedChangeListener }
                quiet = true; sw.isChecked = true; quiet = false          // stays on until they answer the pop-up
                askOff(c, ask) { quiet = true; sw.isChecked = false; quiet = false }
            } }, android.widget.LinearLayout.LayoutParams(-2, -2))
        col.addView(row)
        col.addView(mk("Helps STAR see which apps people use. No names, no files, no messages.", 11.5f, dim))
        return col
    }

    private fun bump(c: Context, what: String) {
        if (!sharing(c)) return
        try {
            val d = day()
            days(c) { j -> (j.optJSONObject(d) ?: JSONObject().also { j.put(d, it) }).let { it.put(what, it.optInt(what) + 1) } }
            schedule(c)
        } catch (_: Exception) { }   // e.g. a service running before the phone's first unlock: skip, never crash
    }

    /** time on screen: counted from resume to pause, at most 3 h per visit (a phone left on with the app open) */
    private var openedAt = 0L
    private fun addTime(c: Context, secs: Int) {
        if (secs <= 0 || !sharing(c)) return
        try {
            val d = day()
            days(c) { j -> (j.optJSONObject(d) ?: JSONObject().also { j.put(d, it) }).let { it.put("u", (it.optInt("u") + secs).coerceAtMost(86_400)) } }
            schedule(c)
        } catch (_: Exception) { }
    }

    /** a file was saved (call from anywhere, even with the app closed); sent when the phone is online */
    fun saved(c: Context) = bump(c.applicationContext, "s")

    private fun zoneCountry(): String? = try { android.icu.util.TimeZone.getRegion(TimeZone.getDefault().id).takeIf { it.length == 2 && it[0].isLetter() } } catch (_: Exception) { null }
    private fun country(c: Context): String = try {
        val t = c.getSystemService(TelephonyManager::class.java)
        // where the phone is, else its SIM, else its clock's zone. Never its language: "English (US)" is not America
        listOf(t?.networkCountryIso, t?.simCountryIso, zoneCountry()).firstOrNull { !it.isNullOrBlank() }
    } catch (e: Exception) { null }?.uppercase()?.take(3) ?: "?"
    private fun model() = (if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL
        else "${Build.MANUFACTURER} ${Build.MODEL}").trim().take(60)

    /** which app first installed this one: a browser, WhatsApp, Xender, Files... ("?" if Android won't say).
     *  Remembered on first sight, because after an in-app update Android names the app itself instead. */
    fun installedBy(c: Context): String = try {
        val p = prefs(c)
        p.getString("i", null) ?: run {
            val pm = c.packageManager
            val who = (if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(c.packageName).let { it.initiatingPackageName ?: it.installingPackageName }
                       else @Suppress("DEPRECATION") pm.getInstallerPackageName(c.packageName))?.take(60) ?: "?"
            if (who == c.packageName) who else who.also { if (it != "?") p.edit().putString("i", it).apply() }
        }
    } catch (_: Exception) { "?" }

    /** send every unsent day (newest first); forget days older than KEEP_DAYS */
    private fun sendDays(c: Context) {
        val cutoff = fmt().format(System.currentTimeMillis() + skew - KEEP_DAYS * 86_400_000L)
        val todo = days(c) { j ->
            j.keys().asSequence().toList().forEach { k -> if (k < cutoff) j.remove(k) }
            j.keys().asSequence().filter { unsent(j.getJSONObject(it)) }.sortedDescending()
                .map { it to Triple(j.getJSONObject(it).optInt("o"), j.getJSONObject(it).optInt("s"), j.getJSONObject(it).optInt("u")) }.toList()
        }
        for ((d, osu) in todo) {
            val (o, s, u) = osu
            val row = JSONObject().put("v", Updater.current(c).take(20)).put("c", country(c)).put("m", model())
                .put("a", Build.VERSION.SDK_INT).put("o", o.coerceIn(0, 1000)).put("s", s.coerceIn(0, 10000)).put("u", u.coerceIn(0, 86_400)).put("i", installedBy(c))
                .put("t", JSONObject().put(".sv", "timestamp"))
            val (code, _) = http("PUT", node("days/$d/$uid"), row.toString())
            if (code != 200) return                       // try again later
            days(c) { all -> all.optJSONObject(d)?.put("so", o)?.put("ss", s)?.put("su", u) }
        }
    }
    private fun anyUnsent(c: Context) = try { days(c) { j -> j.keys().asSequence().any { unsent(j.getJSONObject(it)) } } } catch (_: Exception) { false }

    /** Google's test phones (Play Protect scanning sideloads): same rule as owo-stats.py is_robot().
     *  TIK is never on Play, so "installed by the Play Store" can only be a robot. */
    private fun robot(c: Context) = model() == "OnePlus8Pro" || listOf("sdk_gphone", "QEMU", "Android-x86").any { it in model() } || installedBy(c) == "com.android.vending"

    /** the first time ever: join the all-time list (robots don't: their day rows still go, so the dashboard can show them apart) */
    private fun join(c: Context) {
        val p = prefs(c)
        if (!p.getBoolean("counted", false) && !robot(c)) {
            val (code, _) = http("PUT", node("users/$uid"), NOW)
            if (code == 200 || code == 401) p.edit().putBoolean("counted", true).apply()   // 401 = already there
        }
    }

    private fun beat(c: Context) {
        if (!ready(c) || !auth(c)) return
        if (!sharing(c)) { if (pendingFeedback(c) > 0) sendFeedback(c); checkReplies(c); return }   // counts off: only the person's own messages
        join(c)
        val (code, text) = http("PUT", node("live/$uid"), NOW)
        if (code == 200) text.trim().toLongOrNull()?.let { skew = it - System.currentTimeMillis() }
        sendDays(c)
        if (pendingFeedback(c) > 0) sendFeedback(c)
        checkReplies(c)
        invites(c)
    }

    // ---- invites: invites/codes/<CODE> = uid (each phone claims one 5-character code),
    //      invites/to/<uid> = who invited this phone (once), invites/by/<inviter>/<uid> = {p app, t} (the inviter counts these) ----
    private const val ABC = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"     // no 0/O or 1/I to mix up
    private fun codeFor(u: String, salt: Int): String {
        val h = java.security.MessageDigest.getInstance("SHA-256").digest("$u#$salt".toByteArray())
        return (0 until 5).map { ABC[(h[it].toInt() and 0xff) % ABC.length] }.joinToString("")
    }
    /** this phone's invite code (null until it has been claimed online) */
    fun myCode(c: Context): String? = prefs(c).getString("code", null)
    /** friends who used this phone's code */
    fun brought(c: Context): Int = prefs(c).getInt("brought", 0)
    /** friends who joined since the last cheer; marks them cheered (shown once) */
    fun newFriends(c: Context): Int {
        val p = prefs(c); val n = p.getInt("brought", 0); val s = p.getInt("cheered", 0)
        return if (n > s) { p.edit().putInt("cheered", n).apply(); n - s } else 0
    }
    /** ask a new install (first week, never asked, not already thanked) for a friend's code */
    fun shouldAskInvite(c: Context): Boolean = try {
        val p = prefs(c)
        !p.getBoolean("askedInvite", false) && !p.getBoolean("thankedHere", false) &&
            System.currentTimeMillis() - c.packageManager.getPackageInfo(c.packageName, 0).firstInstallTime < 7 * 86_400_000L
    } catch (_: Exception) { false }
    fun askedInvite(c: Context) = prefs(c).edit().putBoolean("askedInvite", true).apply()
    /** the "Got a friend's code?" row stays until this app on this phone has thanked a friend (each OWO app thanks once) */
    fun canThankFriend(c: Context) = !prefs(c).getBoolean("thankedHere", false)

    private var inviteCheck = 0L
    /** claim a code once, then refresh the friends count (at most every 10 minutes) */
    private fun invites(c: Context) {
        if (System.currentTimeMillis() - inviteCheck < 10 * 60_000L) return
        inviteCheck = System.currentTimeMillis()
        val p = prefs(c)
        if (p.getString("code", null) == null) for (salt in 0 until 6) {
            val code = codeFor(uid, salt)
            val (k, _) = http("PUT", "$DB/invites/codes/$code.json?auth=$token", "\"$uid\"")
            if (k == 200) { p.edit().putString("code", code).apply(); break }
            val (k2, t2) = http("GET", "$DB/invites/codes/$code.json?auth=$token")     // taken: by us already, or by someone else
            if (k2 == 200 && t2.trim() == "\"$uid\"") { p.edit().putString("code", code).apply(); break }
        }
        if (!p.getBoolean("toChecked", false)) {            // this install thanked someone before per-app thanks? then its row stays hidden
            val (k0, t0) = http("GET", "$DB/invites/to/$uid.json?auth=$token")
            if (k0 == 200) p.edit().putBoolean("toChecked", true).apply { if (t0.trim() != "null") putBoolean("thankedHere", true) }.apply()
        }
        val (k, t) = http("GET", "$DB/invites/by/$uid.json?auth=$token")
        if (k == 200) {
            val j = try { JSONObject(t) } catch (_: Exception) { JSONObject() }
            val old = j.keys().asSequence().count { (j.optJSONObject(it)?.optLong("t") ?: 0L) in 1 until FAIR_FROM }
            p.edit().putInt("brought", j.length()).putInt("legacy", old).apply()
        }
        val me = dev(c)
        if (me.isNotEmpty() && sayDev(c, me)) {          // friends counted per PHONE in THIS app: survives reinstalls; every OWO app has its own ladder
            val got = HashSet<String>()                     // friend phones; a friend counts once per app
            var ok = true
            for (k in listOf(me, "u$uid")) {                // "u…" = thanked while this install had no tag yet
                val (f1, t1) = http("GET", "$DB/invites/fairapp/$APP/$k.json?auth=$token&shallow=true")
                if (f1 == 200) got += keyList(t1) else ok = false
                val (f2, t2) = http("GET", "$DB/invites/fair/$k.json?auth=$token")      // older thank-yous, kept by the app they were made in
                if (f2 == 200) (try { JSONObject(t2) } catch (_: Exception) { JSONObject() }).let { j -> j.keys().forEach { d -> if (j.optJSONObject(d)?.optString("p") == APP) got += d } } else ok = false
            }
            if (ok) p.edit().putInt("fair", got.size).apply()
        }
    }

    // ---- fair play: invites/dev/<uid> = this phone's tag (once), invites/thanked/<tag> = inviter (once per PHONE, ever),
    //      invites/fair/<inviter tag>/<friend tag> = {p, t}: the friends keepsakes count. Reinstalling can't thank twice. ----
    private const val FAIR_FROM = 1796936400000L     // 2026-12-11 00:00 EAT: friends from before fair play still count, once
    /** this phone's OWO tag: Android gives every OWO app (one signing key) the same ID, kept through reinstalls.
     *  Salted and hashed, so it is never the phone's real ID. */
    @android.annotation.SuppressLint("HardwareIds")
    fun dev(c: Context): String = try {
        val id = android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
        if (id.isBlank()) "" else java.security.MessageDigest.getInstance("SHA-256").digest("owo-fair#$id".toByteArray()).take(10).joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { "" }
    /** tell the server which phone this install is on (once per install); true when it knows */
    private fun sayDev(c: Context, me: String): Boolean {
        val p = prefs(c)
        if (p.getString("devFor", null) == uid) return true
        val ok = http("PUT", "$DB/invites/dev/$uid.json?auth=$token", "\"$me\"").first == 200 ||
            http("GET", "$DB/invites/dev/$uid.json?auth=$token").second.trim() == "\"$me\""
        if (ok) p.edit().putString("devFor", uid).apply()
        return ok
    }
    private fun keyList(t: String): List<String> = try { JSONObject(t).keys().asSequence().toList() } catch (_: Exception) { emptyList() }
    /** friends who used this phone's code IN THIS APP, fairly counted (keepsakes: 5 = silver pin, 20 = gold crown; each OWO app has its own ladder) */
    fun friends(c: Context): Int = prefs(c).getInt("fair", 0) + prefs(c).getInt("legacy", 0)
    /** the ladder in one line, for the Share sheet */
    fun ladderLine(c: Context): String { val n = friends(c)
        return when { n >= 20 -> "👑 Gold Crown holder · $n friends brought"; n >= 5 -> "Silver Pin holder · $n of 20 to the Gold Crown 👑"
            else -> "$n of 5 friends to your Silver Pin" } }
    /** a keepsake reached since this app last celebrated one: 5 or 20 (shown once per app), else 0 */
    fun newKeepsake(c: Context): Int { val p = prefs(c); val n = friends(c); val tier = if (n >= 20) 20 else if (n >= 5) 5 else 0
        return if (tier > p.getInt("keepShown", 0)) { p.edit().putInt("keepShown", tier).apply(); tier } else 0 }
    fun keepsakeTitle(tier: Int) = if (tier >= 20) "Gold Crown unlocked!" else "Silver Pin unlocked!"
    fun keepsakeLine(tier: Int, n: Int) = if (tier >= 20) "$n friends joined OWO because of you. The Gold Crown is yours, and only a handful of phones on Earth wear one. OWO bows. Slowly. With style."
        else "$n friends joined OWO because of you! OWO pinned the Silver Pin on its jacket so everyone knows. ${(20 - n).coerceAtLeast(1)} more friends and it's crown time 👑"

    /** a friend's code typed on this phone: done(null) = thanked, else the reason to show */
    fun redeem(c0: Context, typed: String, done: (String?) -> Unit) {
        val c = c0.applicationContext
        val code = typed.uppercase().filter { it in ABC }
        thread {
            val r = try {
                if (code.length != 5) "Codes have 5 letters and numbers."
                else if (!(ready(c) && auth(c))) "No internet right now. Try again in a bit."
                else {
                    val (k, t) = http("GET", "$DB/invites/codes/$code.json?auth=$token")
                    val who = if (k == 200 && t.trim() != "null") t.trim().trim('"') else ""
                    if (who.isBlank()) "Hmm, nobody has that code. Check it with your friend?"
                    else if (who == uid) "That's your own code. Nice try 😄"
                    else if (http("GET", "$DB/apps/$APP/users/$who.json?auth=$token").second.trim().let { it == "null" || it.isEmpty() })
                        "That code belongs to another OWO app. Ask your friend for their ${APP.removePrefix("owo-").uppercase()} code, or use this one in the app it came from."
                    else {
                        val me = dev(c)
                        val inv = if (me.isEmpty()) "" else http("GET", "$DB/invites/dev/$who.json?auth=$token").let { (k2, t2) -> if (k2 == 200) t2.trim().trim('"').takeIf { it != "null" } ?: "" else "" }
                        if (me.isNotEmpty() && inv == me) "That's your own code. Nice try 😄"       // the same phone, in this app
                        else if (me.isNotEmpty() && !sayDev(c, me)) "No internet right now. Try again in a bit."
                        else {
                            fun stamp() = JSONObject().put("p", APP).put("t", JSONObject().put(".sv", "timestamp"))
                            val body = JSONObject().put("to/$uid", who).put("by/$who/$uid", stamp())
                            // one thank-you per phone in EACH app, and it climbs the friend's ladder in THIS app only
                            if (me.isNotEmpty()) body.put("thanks/$me/$APP", who).put("fairapp/$APP/${inv.ifEmpty { "u$who" }}/$me", JSONObject().put("t", JSONObject().put(".sv", "timestamp")))
                            if (http("PATCH", "$DB/invites.json?auth=$token", body.toString()).first == 200) null
                            else "You've already thanked a friend in this app."
                        }
                    }
                }
            } catch (_: Exception) { "No internet right now. Try again in a bit." }
            if (r == null || r.startsWith("You've already thanked")) prefs(c).edit().putBoolean("thankedHere", true).putBoolean("invited", true).apply()
            main.post { done(r) }
        }
    }

    // ---- replies from STAR: replies/<uid>/<ms> {m, q, t}, readable only by this phone; each shown once ----
    class Reply(val id: String, val message: String, val quote: String)
    /** set by the screen while it's showing; a reply waits on the server until there's someone to show it to */
    @Volatile var onReply: ((Reply) -> Unit)? = null
    private var lastReplyCheck = 0L
    /** replies on screen right now (not read yet): never shown twice at once */
    private val showing = java.util.Collections.synchronizedSet(HashSet<String>())
    /** the person closed the reply sheet: only now does the reply count as read (a reply that
     *  never made it onto the screen, e.g. the app closed first, comes back next time) */
    fun replyRead(c: Context, id: String) {
        showing.remove(id)
        val p = prefs(c)
        p.edit().putStringSet("repliesSeen", (p.getStringSet("repliesSeen", emptySet())!! + id).toSet()).apply()
    }
    private fun checkReplies(c: Context) {
        val now = System.currentTimeMillis()
        if (onReply == null || now - lastReplyCheck < 60_000L) return
        lastReplyCheck = now
        val (code, text) = http("GET", "$DB/replies/$uid.json?auth=$token")
        if (code != 200 || text.trim() == "null") return
        val j = JSONObject(text); val p = prefs(c)
        val seen = p.getStringSet("repliesSeen", emptySet())!!
        for (k in j.keys().asSequence().filter { it !in seen && it !in showing }.sorted()) {
            val o = j.optJSONObject(k) ?: continue
            val r = Reply(k, o.optString("m"), o.optString("q"))
            showing.add(k)
            main.post {
                val show = onReply
                if (show == null) { showing.remove(k); return@post }
                try { show(r) } catch (_: Exception) { showing.remove(k) }
            }
        }
    }

    // ---- feedback: kept in love-feedback.json until it reaches the inbox (works offline; LoveJob sends it later) ----
    private fun fbFile(c: Context) = File(c.filesDir, "love-feedback.json")
    @Synchronized private fun <T> fbList(c: Context, f: (org.json.JSONArray) -> T): T {
        val file = fbFile(c)
        val a = try { org.json.JSONArray(file.readText()) } catch (_: Exception) { org.json.JSONArray() }
        val r = f(a)
        val tmp = File(c.filesDir, "love-feedback.json.tmp"); tmp.writeText(a.toString()); tmp.renameTo(file)
        return r
    }
    fun pendingFeedback(c: Context): Int = try { if (!fbFile(c).exists()) 0 else fbList(c) { it.length() } } catch (_: Exception) { 0 }

    /** save the message, then try to send it now; done(true) = it reached the inbox, false = it will go when there's internet */
    fun feedback(c0: Context, message: String, reach: String, done: (Boolean) -> Unit) {
        val c = c0.applicationContext
        fbList(c) { it.put(JSONObject().put("m", message.trim().take(1000)).put("r", reach.trim().take(120)).put("at", System.currentTimeMillis())) }
        schedule(c)
        thread {
            val ok = try { ready(c) && auth(c) && sendFeedback(c) } catch (_: Exception) { false }
            main.post { done(ok) }
        }
    }

    /** oldest first; the inbox takes one message a minute per phone, so the rest wait for the next try */
    private fun sendFeedback(c: Context): Boolean {
        while (true) {
            val item = fbList(c) { if (it.length() == 0) null else it.getJSONObject(0) } ?: return true
            val msg = JSONObject().put("p", APP).put("m", item.optString("m")).put("r", item.optString("r"))
                .put("v", Updater.current(c).take(20)).put("c", country(c)).put("d", model()).put("t", JSONObject(NOW))
            val body = JSONObject().put("feedback/${uid}_${item.optLong("at")}", msg).put("fbLast/$uid", JSONObject(NOW))
                .put("fbPing", JSONObject(NOW))          // "a letter arrived" (no content) for STAR's phone
            val (code, _) = http("PATCH", "$DB/.json?auth=$token", body.toString())
            if (code != 200) return false
            fbList(c) { a -> if (a.length() > 0 && a.getJSONObject(0).optLong("at") == item.optLong("at")) a.remove(0) }
        }
    }

    // ---- crash notes (Crash.kt): one a minute per phone, like letters ----
    private fun sendCrashes(c: Context): Boolean {
        while (true) {
            val item = Crash.notes(c) { a -> (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { !it.optBoolean("sent") } } ?: return true
            val n = JSONObject().put("p", APP).put("e", item.optString("e")).put("w", item.optString("w")).put("s", item.optString("s"))
                .put("v", item.optString("v")).put("d", model()).put("a", Build.VERSION.SDK_INT).put("t", JSONObject(NOW))
            val body = JSONObject().put("crashes/${uid}_${item.optLong("at")}", n).put("crLast/$uid", JSONObject(NOW))
            val (code, _) = http("PATCH", "$DB/.json?auth=$token", body.toString())
            if (code != 200) return false
            Crash.notes(c) { a -> for (i in 0 until a.length()) { val x = a.getJSONObject(i); if (x.optLong("at") == item.optLong("at")) x.put("sent", true) } }
        }
    }

    /** ask Android to run LoveJob once the phone has any internet (kept across restarts) */
    fun schedule(c: Context) {
        try {
            val js = c.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, LoveJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        } catch (_: Exception) { }
    }

    // ---- ADD A SITE tally: apps/owo-tik/sites/<site with , for .>/<uid> = time. The site name only, never the link.
    private fun wants(c: Context) = prefs(c).getStringSet("wantSites", emptySet())!!
    fun wantSite(c0: Context, site: String) {
        val c = c0.applicationContext
        prefs(c).edit().putStringSet("wantSites", wants(c) + site).apply()
        schedule(c)
    }
    private fun sendWants(c: Context) {
        for (site in wants(c)) {
            val key = site.lowercase().replace('.', ',')
            val ok = !Regex("^[a-z0-9-]+(,[a-z0-9-]+)+$").matches(key) || key.length > 80 ||   // not a site name: drop it
                http("PUT", node("sites/$key/$uid"), NOW).first.let { it == 200 || it == 401 || it == 403 }   // 401/403 = this phone already counted
            if (ok) prefs(c).edit().putStringSet("wantSites", wants(c) - site).apply()
        }
    }

    /** LoveJob's work: returns true when something is still unsent (Android retries later) */
    fun backgroundSend(c: Context): Boolean = try {
        val on = sharing(c)
        if (ready(c) && auth(c)) { if (on) { join(c); sendDays(c) }; if (pendingFeedback(c) > 0) sendFeedback(c); if (on && Crash.pending(c) > 0) sendCrashes(c); if (wants(c).isNotEmpty()) sendWants(c) }   // site requests the person asked for go either way
        (on && anyUnsent(c)) || pendingFeedback(c) > 0 || (on && Crash.pending(c) > 0) || wants(c).isNotEmpty()
    } catch (_: Exception) { true }

    /** fetch both numbers, phones + computers together (background); done() on the main thread */
    fun count(c: Context, done: () -> Unit) {
        val app = c.applicationContext
        thread {
            try {
                if (ready(app) && auth(app)) {
                    val since = System.currentTimeMillis() + skew - LIVE_MS
                    val q = "&orderBy=" + URLEncoder.encode("\"\$value\"", "UTF-8") + "&startAt=$since"
                    fun sum(path: String, q: String): Int? {              // null = one side didn't answer: keep the last number, half would look like people left
                        var n = 0
                        for (a in APPS) { val (code, t) = http("GET", node(path, q, a)); if (code != 200) return null; n += keys(t) }
                        return n
                    }
                    sum("live", q)?.let { live = it }
                    sum("users", "&shallow=true")?.let { allTime = it }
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
        val app = c.applicationContext
        thread { bump(app, "o"); if (Crash.pending(app) > 0) schedule(app) }      // one app open; crash notes go via LoveJob
        beating = true; loop.ctx = app; main.post(loop)
        openedAt = android.os.SystemClock.elapsedRealtime()
    }

    fun pause(c: Context) {
        if (!beating) return
        beating = false; main.removeCallbacks(loop)
        val app = c.applicationContext
        val secs = if (openedAt > 0) ((android.os.SystemClock.elapsedRealtime() - openedAt) / 1000).toInt().coerceIn(0, 3 * 3600) else 0
        openedAt = 0L
        if (secs > 0) thread { addTime(app, secs) }
        thread { try { if (ready(app) && token.isNotBlank()) http("DELETE", node("live/$uid")) } catch (e: Exception) { } }
    }
}

/** Sends the love tracker's unsent days whenever Android sees internet, with or without the app open. */
class LoveJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread { val again = Love.backgroundSend(applicationContext); jobFinished(p, again) }
        return true
    }
    override fun onStopJob(p: JobParameters) = true
}
