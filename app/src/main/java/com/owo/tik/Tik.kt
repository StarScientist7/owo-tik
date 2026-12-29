package com.owo.tik

import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.provider.MediaStore
import android.util.Log
import android.webkit.MimeTypeMap
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The tik.sh engine, Android edition. Everything here blocks: call it off the main thread. */
object Tik {
    const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"
    @Volatile private var ready = false

    private var app: Context? = null
    fun init(c: Context) = synchronized(this) {
        app = c.applicationContext
        if (!ready) {
            YoutubeDL.getInstance().init(c.applicationContext)
            FFmpeg.getInstance().init(c.applicationContext)
            Engine.unpack(c.applicationContext)          // no more compiling yt-dlp on every run
            ready = true
        }
    }

    fun version(c: Context): String = try { init(c); YoutubeDL.getInstance().version(c.applicationContext) ?: "bundled" } catch (e: Exception) { Log.e("OwoTik", "init", e); "engine error: ${e.message}" }

    // ---------- yt-dlp engine updates ----------
    // yt-dlp breaks every few weeks when TikTok/YouTube/Instagram change. The library's own updater asks
    // api.github.com, which allows only 60 checks an hour per network: on shared Wi-Fi (college, free hotspots)
    // that runs out and the update fails. github.com's "latest release" redirect has no such limit.
    @Volatile var updating = false
    val downloading = java.util.concurrent.atomic.AtomicInteger(0)   // yt-dlp runs in progress (never swap it mid-run)
    private const val AUTO_EVERY = 10 * 60_000L         // free Wi-Fi: ask GitHub on every open (10 min apart; downloads only if newer)
    private const val AFTER_FAIL = 2 * 3600_000L        // after a failed download, again within 2 hours
    private const val STALE_DAYS = 10                   // older than this, update even on mobile data (~3 MB)
    private fun engine(c: Context) = c.getSharedPreferences("engine", Context.MODE_PRIVATE)

    private fun latestTag(): String {
        val k = URL("https://github.com/yt-dlp/yt-dlp/releases/latest").openConnection() as HttpURLConnection
        k.instanceFollowRedirects = false; k.requestMethod = "HEAD"
        k.connectTimeout = 15_000; k.readTimeout = 15_000; k.setRequestProperty("User-Agent", UA)
        val code = k.responseCode; val loc = k.getHeaderField("Location"); k.disconnect()
        return loc?.substringAfterLast("/tag/", "")?.takeIf { Regex("""[\w.\-]+""").matches(it) }
            ?: throw java.io.IOException("GitHub answered $code")
    }

    private fun friendly(e: Exception): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            e is java.net.UnknownHostException -> "no internet (couldn't reach GitHub)"
            e is java.net.SocketTimeoutException -> "the network is too slow right now, try again"
            "403" in m || "429" in m -> "GitHub is refusing this network for a while. Try again later or on another network"
            else -> m
        }
    }

    /** Blocking. Fetches the newest yt-dlp straight from github.com; returns a message for the screen. */
    /** yt-dlp runs (checks, downloads) share it; swapping in a new yt-dlp takes it alone.
     *  A running yt-dlp re-reads its own file while it works, so a swap mid-run broke it ("bad local file header"). */
    private val engineLock = java.util.concurrent.locks.ReentrantReadWriteLock()
    private inline fun <T> usingEngine(f: () -> T): T { freshFirst(); engineLock.readLock().lock(); try { return f() } finally { engineLock.readLock().unlock() } }
    /** retries quietly until nothing is running (a queued lock would make new checks wait behind a long download) */
    private inline fun <T> swappingEngine(f: () -> T): T {
        val until = System.currentTimeMillis() + 30 * 60_000L
        while (!engineLock.writeLock().tryLock()) {
            if (System.currentTimeMillis() > until) throw java.io.IOException("TIK was busy downloading; it will update later")
            Thread.sleep(1500)
        }
        try { return f() } finally { engineLock.writeLock().unlock() }
    }

    /** a new install carries the engine it was built with, often months old, and YouTube turns that one away:
     *  the first job waits for the new one (~3 MB) instead of failing. No internet, or tried just now -> carry on with what we have. */
    private fun freshFirst() {
        val c = app ?: return
        try {
            if (ageDays(YoutubeDL.getInstance().version(c)) < 45 || !Updater.online(c)) return
            val mine = synchronized(this) { if (updating || System.currentTimeMillis() - engine(c).getLong("checked", 0) < AUTO_EVERY) false else { updating = true; true } }
            if (mine) try { Log.i("OwoTik", "first run: " + update(c)) } finally { updating = false }
            else { val until = System.currentTimeMillis() + 45_000; while (updating && System.currentTimeMillis() < until) Thread.sleep(200) }
        } catch (e: Exception) { Log.w("OwoTik", "first run", e) }
    }

    fun update(c: Context): String {
        init(c)
        val app = c.applicationContext
        engine(app).edit().putLong("checked", System.currentTimeMillis()).apply()
        val have = YoutubeDL.getInstance().version(app)
        val tag = try { latestTag() } catch (e: Exception) {
            Log.w("OwoTik", "latest tag", e)
            return try { swappingEngine { YoutubeDL.getInstance().updateYoutubeDL(app); Engine.stop(); Engine.unpack(app) }; "yt-dlp is now ${version(app)}." }
                   catch (e2: Exception) { throw java.io.IOException(friendly(e)) }
        }
        if (tag == have) return "yt-dlp is already the newest ($tag)."
        val tmp = File(app.cacheDir, "yt-dlp.download")
        try {
            val base = "https://github.com/yt-dlp/yt-dlp/releases/download/$tag"
            // the release's own checksum list first (tiny): no match, no swap
            val want = String(fetch("$base/SHA2-256SUMS").readBytes()).lineSequence()
                .map { it.trim().split(Regex("\\s+\\*?")) }.firstOrNull { it.size == 2 && it[1] == "yt-dlp" }?.get(0)?.lowercase()
                ?: throw java.io.IOException("couldn't read yt-dlp's checksum list, try again")
            fetch("$base/yt-dlp").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            val head = tmp.inputStream().use { val b = ByteArray(2); it.read(b); String(b) }
            if (tmp.length() < 1_000_000 || (head != "#!" && head != "PK")) throw java.io.IOException("the download came out broken, try again")
            if (sha256(tmp) != want) throw java.io.IOException("the download didn't match yt-dlp's checksum, so I kept the old one")
            // same place and settings the library uses, so YoutubeDL picks it up on the next run
            val dir = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp").apply { mkdirs() }
            val part = File(dir, "yt-dlp.new")
            tmp.copyTo(part, true)
            swappingEngine {   // waits for running checks/downloads to finish; new ones wait the few ms this takes
                if (!part.renameTo(File(dir, "yt-dlp"))) throw java.io.IOException("couldn't replace the old yt-dlp")
            // the library's own settings file (youtubedl_common.SharedPrefsHelper): YoutubeDL.version() reads it
            app.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit()
                .putString("dlpVersion", tag).putString("dlpVersionName", "yt-dlp $tag").commit()
                Engine.stop(); Engine.unpack(app)
            }
            if (MainActivity.onScreen) Engine.warmUp(app)
        } catch (e: Exception) { Log.w("OwoTik", "update", e); throw java.io.IOException(friendly(e)) }
        finally { tmp.delete() }
        return "yt-dlp updated to $tag."
    }

    /** GET that follows GitHub's redirect to its download server; caller closes the stream */
    private fun fetch(url: String): java.io.InputStream {
        val k = URL(url).openConnection() as HttpURLConnection
        k.connectTimeout = 15_000; k.readTimeout = 30_000; k.setRequestProperty("User-Agent", UA)
        if (k.responseCode != 200) { k.disconnect(); throw java.io.IOException("GitHub answered ${k.responseCode}") }
        return k.inputStream
    }

    fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Starts an update in the background; progress and the answer reach the screen through Bus (survives rotation).
     *  Returns null when started, otherwise why not. */
    fun updateAsync(c: Context, intro: String = "", silent: Boolean = false): String? {
        synchronized(this) {
            if (updating) return "Already updating yt-dlp…"
            if (downloading.get() > 0) return "Let the download finish, then update yt-dlp."
            updating = true
        }
        val app = c.applicationContext
        if (!silent) Bus.note(intro + if (isMetered(app)) "Updating yt-dlp (about 3 MB on mobile data)…" else "Updating yt-dlp…")
        kotlin.concurrent.thread {
            val msg = try { update(app); if (intro.isNotEmpty()) "All set. Try your link again." else "" } catch (e: Exception) { if (silent) "" else "yt-dlp update failed: ${e.message}" }
            updating = false
            if (!silent && msg.isNotEmpty()) Bus.note(msg)
        }
        return null
    }

    /** days since the yt-dlp release in use (its version is a date, e.g. 2026.11.23); big when built-in/unknown */
    private fun ageDays(v: String?): Long = try {
        val d = java.time.LocalDate.parse(v!!.take(10).replace('.', '-'))
        java.time.temporal.ChronoUnit.DAYS.between(d, java.time.LocalDate.now())
    } catch (e: Exception) { 999 }

    /** Automatic, every app open and after a failed download:
     *  free Wi-Fi -> check on every open; mobile data -> only when yt-dlp is old (10+ days) or a download just failed. */
    fun autoUpdate(c: Context, afterFail: Boolean = false) {
        val app = c.applicationContext
        kotlin.concurrent.thread {
            try {
                if (updating || downloading.get() > 0 || !Updater.online(app)) return@thread
                init(app)
                val have = YoutubeDL.getInstance().version(app)
                val stale = have == null || ageDays(have) >= STALE_DAYS
                if (isMetered(app) && !stale && !afterFail) return@thread
                val ago = System.currentTimeMillis() - engine(app).getLong("checked", 0)
                if (have == null || ago > (if (afterFail) AFTER_FAIL else AUTO_EVERY))
                    updateAsync(app, if (afterFail) "Download failed, so I'm updating yt-dlp for you. " else "", silent = !afterFail)   // app open: quietly
            } catch (e: Exception) { Log.w("OwoTik", "auto update", e) }
        }
    }

    fun isMetered(c: Context) =
        (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    val LINK = Regex("""https?://\S+""")
    fun findLink(s: String?): String? = s?.let { LINK.find(it)?.value?.trimEnd('.', ',', ')', '"', '\'') }

    // ---------- sizes (1024-based, same as wifi-stats / fastfetch) ----------
    fun fmtSize(b: Long) = if (b >= 1L shl 30) "%.2f GB".format(b / 1073741824.0) else if (b >= 1L shl 20) "%.1f MB".format(b / 1048576.0) else "%d KB".format((b / 1024).coerceAtLeast(1))
    fun fmtTime(s: Int) = "%d:%02d".format(s / 60, s % 60)

    // ---------- "you already downloaded this" ----------
    /** same video = same key, whatever link form you paste (youtu.be, m.youtube, ?si=... tracking bits) */
    fun urlKey(url: String): String {
        var u = url.substringAfter("://").removePrefix("www.").removePrefix("m.")
        listOf(Regex("""^youtu\.be/([A-Za-z0-9_-]+)"""), Regex("""^youtube\.com/.*[?&]v=([A-Za-z0-9_-]+)"""),
            Regex("""^youtube\.com/shorts/([A-Za-z0-9_-]+)""")).forEach { r ->
            r.find(u)?.let { return "youtube:${it.groupValues[1]}" }
        }
        u = u.substringBefore('?').substringBefore('#')
        return u.trimEnd('/')
    }

    private fun histFile(c: Context) = File(c.filesDir, "tik-history.tsv")   // date \t type \t key \t title [\t saved uri [\t playlist]]
    private val lock = Any()

    fun history(c: Context): List<List<String>> = synchronized(lock) {
        val f = histFile(c); if (!f.exists()) return emptyList()
        f.readLines().map { it.split('\t') }.filter { it.size >= 4 }
    }

    /** returns "date: title" of the last time you got this, or null (a copy you since deleted doesn't count) */
    fun already(c: Context, type: String, key: String): String? =
        history(c).lastOrNull { it[1] == type && it[2] == key && savedUri(c, it) != null }
            ?.let { "${it[0]}${if (it[3].isNotBlank()) ": " + it[3] else ""}" }

    /** False only when the saved file is known to be gone (deleted, or in the gallery's trash).
     *  Old rows without a link, or any doubt, count as still there: never hide something by mistake. */
    fun stillThere(c: Context, uri: String?): Boolean {
        if (uri.isNullOrBlank()) return true
        return try {
            c.contentResolver.query(android.net.Uri.parse(uri), arrayOf(MediaStore.MediaColumns._ID), null, null, null)
                ?.use { it.count > 0 } ?: true
        } catch (e: Exception) { true }
    }

    /** Where this download lives now: its link, "" when we can't tell (keep showing it), or null when it's gone.
     *  Old rows (saved before TIK kept links) are looked up by name in TIK's own folders. */
    fun savedUri(c: Context, row: List<String>): String? {
        val u = row.getOrNull(4)
        if (!u.isNullOrBlank()) return if (stillThere(c, u)) u else null
        val key = row[1] + "\u0000" + row[3]
        synchronized(oldFound) { oldFound[key] }?.let { return it.ifEmpty { null } }
        val found = findOld(c, row[1], row[3]) ?: return ""        // couldn't tell: never hide by mistake
        synchronized(oldFound) { oldFound[key] = found }
        return found.ifEmpty { null }
    }
    private val oldFound = HashMap<String, String>()   // per app run: "" = gone

    /** a link for the file, "" if it's not in TIK's folders any more, null if the check itself failed */
    private fun findOld(c: Context, type: String, title: String): String? {
        // yt-dlp swaps / : ? etc. in file names, so match only the plain start of the title
        val bit = title.split(Regex("""[^\p{L}\p{N} ,'-]+""")).map { it.trim() }.maxByOrNull { it.length }.orEmpty().take(30)
        if (bit.length < 4) return null
        val esc = bit.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val cols = when (type) {
            "audio" -> listOf(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
            "picture" -> listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            "video" -> listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            else -> listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        }
        return try {
            for (col in cols) {
                c.contentResolver.query(col, arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\' AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("%$esc%", "%OWO TIK%"), null)?.use {
                    if (it.moveToFirst()) return android.content.ContentUris.withAppendedId(col, it.getLong(0)).toString()
                } ?: return null
            }
            ""
        } catch (e: Exception) { null }
    }

    // ---------- "Your lab" card in About: counted on this phone only, never sent anywhere ----------
    class Lab(val video: Int, val audio: Int, val picture: Int, val bytes: Long, val waited: Int, val waitedBytes: Long)
    private fun labPrefs(c: Context) = c.getSharedPreferences("lab", Context.MODE_PRIVATE)
    private fun labKind(k: String) = if (k == "audio" || k == "picture") k else "video"

    private fun sizeOf(c: Context, uri: String?): Long = if (uri.isNullOrBlank()) 0L else try {
        c.contentResolver.query(android.net.Uri.parse(uri), arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    } catch (e: Exception) { 0L }

    /** first time: count what's already in the history (sizes only for files still on the phone) */
    private fun seedLab(c: Context): Unit = synchronized(lock) {
        val p = labPrefs(c)
        if (p.getBoolean("seeded", false)) return
        val e = p.edit()
        val n = HashMap<String, Int>(); var bytes = 0L
        for (row in history(c)) { val k = labKind(row[1]); n[k] = (n[k] ?: 0) + 1; bytes += sizeOf(c, row.getOrNull(4)) }
        n.forEach { (k, v) -> e.putInt(k, v) }
        e.putLong("bytes", bytes).putBoolean("seeded", true).commit()
    }

    /** call BEFORE addHistory. waited = came through the free-Wi-Fi queue */
    fun labAdd(c: Context, kind: String, uri: android.net.Uri?, waited: Boolean) {
        seedLab(c)
        val size = sizeOf(c, uri?.toString())
        synchronized(lock) {
            val p = labPrefs(c); val k = labKind(kind)
            val e = p.edit().putInt(k, p.getInt(k, 0) + 1).putLong("bytes", p.getLong("bytes", 0) + size)
            if (waited) e.putInt("waited", p.getInt("waited", 0) + 1).putLong("waitedBytes", p.getLong("waitedBytes", 0) + size)
            e.commit()
        }
        Widgets.refresh(c)
    }

    fun lab(c: Context): Lab {
        seedLab(c)
        val p = labPrefs(c)
        return Lab(p.getInt("video", 0), p.getInt("audio", 0), p.getInt("picture", 0), p.getLong("bytes", 0),
            p.getInt("waited", 0), p.getLong("waitedBytes", 0))
    }

    private fun idOf(uri: String) = uri.split('/').let { if (it.size < 4) "" else it[it.size - 3] + "/" + it.last() }     // "video/123"
    /** everything in TIK's folders, asked in three questions instead of one per download (a shelf can hold hundreds) */
    private fun filesHere(c: Context): Set<String> {
        val out = HashSet<String>()
        for (col in listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)) try {
            c.contentResolver.query(col, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("%OWO TIK%"), null)
                ?.use { while (it.moveToNext()) out += idOf(android.content.ContentUris.withAppendedId(col, it.getLong(0)).toString()) }
        } catch (_: Exception) {}
        return out
    }

    /** A to Z the way people read titles: capitals, accents, fancy letters, quotes and emoji at the start don't count; Part 2 before Part 10 */
    fun aToZ(rows: List<List<String>>, name: (List<String>) -> String): List<List<String>> {
        val col = android.icu.text.Collator.getInstance().apply { strength = android.icu.text.Collator.PRIMARY }
        (col as? android.icu.text.RuleBasedCollator)?.let { try { it.numericCollation = true } catch (_: Exception) {} }      // Part 2 before Part 10
        return rows.map { r ->
            val t = java.text.Normalizer.normalize(name(r), java.text.Normalizer.Form.NFKC)
            r to col.getCollationKey(t.dropWhile { !it.isLetterOrDigit() }.ifEmpty { t })
        }.sortedBy { it.second }.map { it.first }
    }

    /** newest [n] shelf rows whose files still exist (the history file itself is never edited) */
    fun shelfRows(c: Context, n: Int): List<List<String>> {
        val out = ArrayList<List<String>>(); val here = filesHere(c)
        for (row in history(c).asReversed()) {
            if (BuildConfig.DEBUG && row.getOrNull(4)?.startsWith("demo:") == true) { out += row; if (out.size == n) break; continue }  // test copy screenshots
            val u = row.getOrNull(4)?.takeIf { idOf(it) in here } ?: savedUri(c, row) ?: continue      // only the odd ones are looked up one by one
            out += if (u.isEmpty() || row.getOrNull(4) == u) row else row.take(4) + u + row.drop(5)
            if (out.size == n) break
        }
        return out
    }

    fun addHistory(c: Context, type: String, key: String, title: String, uri: android.net.Uri? = null, group: String = "") = synchronized(lock) {
        Love.saved(c); TipJar.happy(c)
        if (key.isBlank()) return
        val d = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val g = if (group.isBlank()) "" else "\t" + group.replace('\t', ' ').replace('\n', ' ')
        histFile(c).appendText("$d\t$type\t$key\t${title.replace('\t', ' ').replace('\n', ' ')}\t${uri ?: ""}$g\n")
    }

    // ---------- PLAYLISTS: list what's in it (titles + lengths only, nothing is downloaded) ----------
    data class PlItem(val url: String, val title: String, val dur: Int, val key: String)
    data class Playlist(val title: String, val items: List<PlItem>)
    private val PL_HINT = Regex("""[?&]list=|/playlist|/sets/|/album""", RegexOption.IGNORE_CASE)
    fun looksLikePlaylist(url: String) = PL_HINT.containsMatchIn(url)
    const val PL_MAX = 200

    // ---------- SONG SEARCH: type a name, get the song (YouTube's search, titles only: a few KB) ----------
    const val HITS = 18
    data class Hit(val url: String, val title: String, val who: String, val dur: Int, val thumb: String)
    /** fast way first: YouTube's own search, as its website asks it (~1 s, ~30 KB); the engine only if that fails */
    fun search(c: Context, q: String): List<Hit>? = try { quickSearch(q).takeIf { it.isNotEmpty() } } catch (e: Exception) { Log.w("OwoTik", "quick search", e); null }
        ?: engineSearch(c, q)

    private fun quickSearch(q: String): List<Hit> {
        val body = JSONObject().put("context", JSONObject().put("client", JSONObject()
                .put("clientName", "WEB").put("clientVersion", "2.20251201.01.00").put("hl", "en")))
            .put("query", q.trim().take(120)).put("params", "EgIQAQ%3D%3D")          // videos only
        val k = java.net.URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false").openConnection() as java.net.HttpURLConnection
        k.connectTimeout = 10_000; k.readTimeout = 15_000; k.requestMethod = "POST"; k.doOutput = true
        k.setRequestProperty("Content-Type", "application/json")
        k.outputStream.use { it.write(body.toString().toByteArray()) }
        if (k.responseCode != 200) { k.disconnect(); throw java.io.IOException("search said ${k.responseCode}") }
        val d = JSONObject(k.inputStream.bufferedReader().use { it.readText() }); k.disconnect()
        val out = ArrayList<Hit>()
        fun walk(o: Any?) {
            if (out.size >= HITS) return
            when (o) {
                is JSONObject -> {
                    o.optJSONObject("videoRenderer")?.let { v ->
                        val id = v.optString("videoId"); val len = v.optJSONObject("lengthText")?.optString("simpleText").orEmpty()
                        val dur = len.split(':').mapNotNull { it.toIntOrNull() }.fold(0) { a, x -> a * 60 + x }
                        val title = v.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                        val who = v.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                        if (id.length in 6..20 && dur > 0 && title.isNotBlank())
                            out += Hit("https://www.youtube.com/watch?v=$id", title.replace('\n', ' '), who, dur, "https://i.ytimg.com/vi/$id/mqdefault.jpg")
                        return
                    }
                    o.keys().forEach { walk(o.opt(it)) }
                }
                is org.json.JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
            }
        }
        walk(d)
        return out
    }

    private fun engineSearch(c: Context, q: String): List<Hit>? {
        init(c)
        val r = YoutubeDLRequest("ytsearch$HITS:" + q.trim().take(120)).apply {
            addOption("--flat-playlist"); addOption("-J"); addOption("--no-warnings"); addOption("--socket-timeout", "20")
        }
        val out = try { usingEngine { Engine.ask(c, r) } } catch (e: Exception) { Log.e("OwoTik", "search", e); return null }
        val d = try { JSONObject(out.lineSequence().first { it.trimStart().startsWith("{") }) } catch (e: Exception) { return null }
        val a = d.optJSONArray("entries") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val e = a.optJSONObject(i) ?: return@mapNotNull null
            val id = e.optString("id").takeIf { it.length in 6..20 } ?: return@mapNotNull null
            val dur = num(e, "duration")?.toInt() ?: 0
            if (dur <= 0) return@mapNotNull null                         // lives and odd entries: not a song
            Hit("https://www.youtube.com/watch?v=$id", e.optString("title").replace('\n', ' '),
                (e.optString("channel").takeIf { it.isNotBlank() && it != "null" } ?: e.optString("uploader")).takeIf { it != "null" }.orEmpty(),
                dur, "https://i.ytimg.com/vi/$id/mqdefault.jpg")
        }
    }

    fun playlist(c: Context, url: String): Playlist? {
        init(c)
        val r = YoutubeDLRequest(url).apply {
            addOption("--flat-playlist"); addOption("--yes-playlist"); addOption("-J"); addOption("--no-warnings")
            addOption("--playlist-end", PL_MAX.toString())
        }
        val out = try { usingEngine { Engine.ask(c, r) } } catch (e: Exception) { Log.e("OwoTik", "playlist", e); return null }
        val d = try { JSONObject(out.lineSequence().first { it.trimStart().startsWith("{") }) } catch (e: Exception) { return null }
        if (d.optString("_type") != "playlist") return null
        val a = d.optJSONArray("entries") ?: return null
        val items = (0 until a.length()).mapNotNull { i ->
            val e = a.optJSONObject(i) ?: return@mapNotNull null
            val id = e.optString("id")
            val u = e.optString("url").takeIf { it.startsWith("http") } ?: e.optString("webpage_url").takeIf { it.startsWith("http") }
                ?: if (e.optString("ie_key").equals("Youtube", true) && id.isNotBlank()) "https://www.youtube.com/watch?v=$id" else null
            u ?: return@mapNotNull null
            val title = e.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: "Item ${i + 1}"
            if (title == "[Private video]" || title == "[Deleted video]") return@mapNotNull null
            val ex = e.optString("ie_key").lowercase()
            PlItem(u, title.replace('\n', ' ').replace('\t', ' '), num(e, "duration")?.toInt() ?: 0,
                if (ex.isNotBlank() && id.isNotBlank()) "$ex:$id" else urlKey(u))
        }
        if (items.size < 2) return null
        return Playlist(d.optString("title").takeIf { it.isNotBlank() && it != "null" }?.replace('\t', ' ') ?: "Playlist", items)
    }

    /** queued playlist items remember their playlist's name until they're saved (the shelf groups them) */
    private fun groups(c: Context) = c.getSharedPreferences("groups", Context.MODE_PRIVATE)
    fun tagGroup(c: Context, url: String, name: String) = groups(c).edit().putString(url, name).apply()
    fun takeGroup(c: Context, url: String): String = groups(c).getString(url, "").orEmpty().also { if (it.isNotEmpty()) groups(c).edit().remove(url).apply() }

    // ---------- DATA PREVIEW: ask yt-dlp what it WOULD download (nothing is downloaded) ----------
    data class Probe(val bytes: Long?, val dur: Int, val height: Int?, val key: String, val title: String, val thumb: String = "", val err: String = "")

    /** "www.reddit.com/..." -> "Reddit" (for plain-words messages) */
    fun siteName(url: String): String = Sites.host(url).substringBeforeLast('.').substringAfterLast('.')
        .replaceFirstChar { it.uppercase() }.let { if (it.isBlank()) "This site" else it.replace("Youtube", "YouTube").replace("Youtu", "YouTube").replace("Tiktok", "TikTok") }

    /** why a link failed, in plain words: (code, text). Codes: photos, private, gate, unsupported, gone, net, geo, other */
    fun why(raw: String, url: String): Pair<String, String> {
        val err = raw.lineSequence().lastOrNull { "ERROR:" in it }
        val m = (err ?: raw).lowercase(); val ig = "instagram" in m || "instagram.com" in url
        return when {
            err == null && ("traceback" in m || "zipimport" in m || "importerror" in m) ->
                "engine" to "TIK's downloader was mid-update. Tap again in a few seconds."
            ig && "no video formats" in m -> "photos" to "This post is photos, not a video 📸 Tap Picture for the cover photo. (Instagram keeps the rest for logged-in eyes only.)"
            ig && ("isn't available to everyone" in m || "not available to everyone" in m || "age-restricted" in m) ->
                "age" to "Instagram only shows this one to signed-in adults in its own app 🔞, and it doesn't let other apps sign in. TIK can't reach it, sorry."
            "private video" in m || "video is private" in m || "account is private" in m || "members-only" in m || "members only" in m ||
                "isn't available to everyone" in m || "not available to everyone" in m ->
                "private" to "This one is private: only some people can see it. If you're one of them, tap Open in TIK, sign in there if asked, and press play."
            "account authentication is required" in m || "not a bot" in m || "unable to access the reddit api" in m || "403: blocked" in m || "empty media response" in m || "login" in m ||
                "cookies" in m || "private" in m || "sign in" in m ->
                "gate" to "${siteName(url)} only shows this to people in a browser, not to downloaders. Tap Open in TIK, press play, and TIK catches the video as you watch."
            "unsupported url" in m || "[generic]" in m -> "unsupported" to "TIK couldn't find a video on this page. If it's a site you use, tell STAR below and it may get added."
            "404" in m || "not found" in m || "unavailable" in m || "removed" in m || "does not exist" in m ->
                "gone" to "This post is gone or unavailable. It may have been deleted."
            "429" in m || "too many requests" in m || "server said 503" in m ->
                "busy" to "The site is busy and asked TIK to slow down. Try again in a minute."
            "geo" in m || "your country" in m -> "geo" to "The site doesn't allow this in your country."
            ("unable to download webpage" in m && "http error" !in m) || "timed out" in m || "network is unreachable" in m ||
                "resolve" in m || "no address associated" in m || "connection refused" in m || "connection reset" in m ->
                "net" to "Couldn't reach the site. Check your internet and try again."
            else -> "other" to "The site didn't hand this one over. TIK is freshening its downloader; try again in a minute."
        }
    }

    /** a file's size from the server itself, for sites that don't say (Instagram). Null for streams and on any doubt. */
    private fun headSize(f: JSONObject): Double? = try {
        val u = f.optString("url"); val proto = f.optString("protocol")
        if (!u.startsWith("http") || "m3u8" in proto || "dash_frag" in proto || "ism" in proto) null else {
            val k = java.net.URL(u).openConnection() as java.net.HttpURLConnection
            k.requestMethod = "HEAD"; k.connectTimeout = 8000; k.readTimeout = 8000; k.instanceFollowRedirects = true
            f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { n -> k.setRequestProperty(n, h.optString(n)) } }
            val len = k.getHeaderField("Content-Length")?.toLongOrNull(); k.disconnect()
            len?.takeIf { it > 0 }?.toDouble()
        }
    } catch (_: Exception) { null }

    /** small preview picture (cover / video thumbnail), a few dozen KB */
    fun fetchBitmap(url: String): android.graphics.Bitmap? = try {
        val con = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        con.connectTimeout = 8000; con.readTimeout = 8000
        con.setRequestProperty("User-Agent", "Mozilla/5.0")
        con.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
    } catch (e: Exception) { null }

    private fun num(o: JSONObject, k: String): Double? = (o.opt(k) as? Number)?.toDouble()?.takeIf { it > 0 }

    private fun base(url: String, fast: Boolean = true) = opts(YoutubeDLRequest(unshare(url)), url, fast)

    /** Reddit share links (/r/x/s/ID) aren't known to yt-dlp: it fetches them as a plain page, which Reddit blocks once a
     *  sign-in is attached. TIK follows the redirect itself (no sign-in sent) and hands yt-dlp the real /comments/ post. */
    private val unshared = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val SHARE = Regex("""^https?://(www\.|old\.|m\.)?reddit\.com/r/[^/]+/s/[A-Za-z0-9]+""", RegexOption.IGNORE_CASE)
    fun unshare(url: String): String {
        if (!SHARE.containsMatchIn(url)) return url
        unshared[url]?.let { return it }
        return try {
            val k = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            k.instanceFollowRedirects = false; k.connectTimeout = 10_000; k.readTimeout = 10_000   // Android's own agent: Reddit 403s a bare "Mozilla/5.0"
            val loc = k.getHeaderField("Location"); k.disconnect()
            val real = loc?.substringBefore('?')?.takeIf { "/comments/" in it } ?: return url
            unshared[url] = real; real
        } catch (_: Exception) { url }
    }
    private fun opts(r: YoutubeDLRequest, url: String, fast: Boolean = true) = r.apply {
        // a link with &list=... would otherwise download the WHOLE playlist (data!)
        addOption("--no-playlist"); addOption("--playlist-items", "1")
        Sites.headersFor(url).forEach { addOption("--add-header", it) }   // ADD A SITE: caught media wants its page as Referer
        // YouTube's visionos door needs no JS puzzle: ~13 s instead of ~60 s on a phone, same 1080p picture
        if (fast && isYouTube(url)) addOption("--extractor-args", "youtube:player_client=visionos;skip=hls")      // the streaming lists repeat the same pictures and cost a second
    }
    fun isYouTube(url: String) = Regex("""^https?://([a-z0-9-]+\.)*(youtube\.com|youtu\.be|youtube-nocookie\.com)/""", RegexOption.IGNORE_CASE).containsMatchIn(url)

    // the details a preview fetched, so the download that follows starts at once instead of scanning the link again
    private fun infoFile(c: Context, url: String, kind: String) = File(c.cacheDir, "info/" + sha256Text("$kind $url") + ".json")   // a song's details are not its video's
    private fun sha256Text(t: String) = java.security.MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun freshInfo(c: Context, url: String, kind: String): File? = infoFile(c, url, kind).takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 20 * 60_000L }

    /** "no limit": the best quality the site has */
    const val BEST = 9999
    /** the usual steps for Lower, highest first */
    val STEPS = listOf(2160, 1440, 1080, 720, 480, 360)

    private fun videoFormat(r: YoutubeDLRequest, h: Int) = r.apply {
        // highest resolution allowed first; at that size prefer H.264 + AAC so it plays everywhere.
        // AV1 is skipped when anything else exists: many budget phones can't play it.
        // "res" counts the SHORT side: with height, a tall video's "480p" came out as 240 x 426 (checked 2026-12-28; wide ones pick the same as before)
        addOption("-f", "bestvideo[vcodec!^=av01]+bestaudio/bestvideo+bestaudio/best")
        addOption("-S", "res:$h,vcodec:h264,acodec:m4a")
    }

    /** yt-dlp first, always: an added site only goes through OWO's sniffer while yt-dlp says "unsupported",
     *  so the day a yt-dlp update learns the site, TIK quietly goes back to yt-dlp for it. */
    fun probe(c: Context, kind: String, h: Int, page: String, job: String? = null, reuse: Boolean = true): Probe? {
        // OPEN IN TIK: the person just watched this page in TIK's browser and it caught the video: use that
        if (kind != "picture") Sites.cached(page)?.let { return probeOne(c, kind, h, page, it, job) }
        val first = probeOne(c, kind, h, page, page, job, reuse)
        if (kind != "picture" && first != null && first.err.isNotBlank() && why(first.err, page).first == "unsupported" && Sites.added(c, page)) {
            val media = Sites.sniffNow(c, page, kind)
            if (media != null) return probeOne(c, kind, h, page, media, job)
        }
        return first
    }

    /** YouTube's answer lists the video AND the sound, so whoever checked one kind already has the other: no second trip.
     *  The old choice is wiped out of it first, then yt-dlp picks again from the same list. */
    private fun otherKind(c: Context, url: String, kind: String): File? {
        if (!isYouTube(url) || kind == "picture") return null
        val f = freshInfo(c, url, if (kind == "audio") "video" else "audio") ?: return null
        return try {
            val d = JSONObject(f.readText()); val a = d.getJSONArray("formats")
            val own = HashSet<String>(); for (i in 0 until a.length()) a.getJSONObject(i).keys().forEach { own += it }
            (own + listOf("requested_formats", "requested_downloads", "format", "format_id")).forEach { d.remove(it) }
            File(f.path + ".both").apply { writeText(d.toString()); setLastModified(f.lastModified()) }
        } catch (_: Exception) { null }
    }

    private fun probeOne(c: Context, kind: String, h: Int, page: String, url: String, job: String? = null, reuse: Boolean = true): Probe? {
        init(c)
        val sniffed = url != page                     // the media OWO's sniffer caught on an added site's page
        fun ask(fast: Boolean): YoutubeDLRequest = base(url, fast).apply { addOption("--no-warnings"); addOption("-j"); addOption("--socket-timeout", "20") }
            .also { r -> if (kind == "video") videoFormat(r, h) else r.addOption("-f", "bestaudio/best") }
        val had = if (reuse) otherKind(c, url, kind) else null
        val saved = had?.let { f -> try { usingEngine { Engine.ask(c, YoutubeDLRequest(listOf()).apply {
            addOption("--load-info-json", f.absolutePath); addOption("--no-warnings"); addOption("-j")
            if (kind == "video") videoFormat(this, h) else addOption("-f", "bestaudio/best") }, job) }.takeIf { o -> o.lineSequence().any { it.trimStart().startsWith("{") } }
        } catch (e: YoutubeDL.CanceledException) { return null } catch (e: Exception) { Log.w("OwoTik", "other kind", e); null } }
        val out = saved ?: try { usingEngine { Engine.ask(c, ask(true), job) } } catch (e: YoutubeDL.CanceledException) { return null   // a preview closed early
        } catch (e: Exception) {
            if (isYouTube(url)) Log.w("OwoTik", "quick door shut: " + e.message?.takeLast(300))
            if (isYouTube(url)) try { usingEngine { Engine.ask(c, ask(false), job) } } catch (e2: Exception) {   // quick door shut: the usual, slower way
                Log.e("OwoTik", "probe", e2); return Probe(null, 0, null, "", "", err = (e2.message ?: e2.javaClass.simpleName).take(600)) }
            else { Log.e("OwoTik", "probe", e); return Probe(null, 0, null, "", "", err = (e.message ?: e.javaClass.simpleName).take(600)) } }
        val line = out.lineSequence().firstOrNull { it.trimStart().startsWith("{") } ?: return null
        val d = try { JSONObject(line) } catch (e: Exception) { return null }
        try { infoFile(c, url, kind).apply { parentFile?.mkdirs(); writeText(line)
            if (saved != null) setLastModified(had.lastModified()) } } catch (_: Exception) {}      // its links are as old as the first check
        val dur = num(d, "duration") ?: 0.0
        val parts = d.optJSONArray("requested_formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: listOf(d)
        var tot = 0.0; var ok = true
        for (f in parts) {
            val s = num(f, "filesize") ?: num(f, "filesize_approx") ?: num(f, "tbr")?.takeIf { dur > 0 }?.let { it * 125 * dur } ?: headSize(f)
            if (s != null) tot += s else ok = false
        }
        val id = d.optString("id")
        val ex = (d.optString("extractor_key").ifBlank { d.optString("extractor") }).lowercase()
        return Probe(if (ok && tot > 0) tot.toLong() else null, dur.toInt(), num(d, "height")?.let { minOf(it, num(d, "width") ?: it) }?.toInt(),      // 1080 x 1920 is 1080p to people
            if (id.isNotBlank() && !sniffed) "$ex:$id" else "",
            (if (sniffed) Sites.titleFor(page) else null) ?: d.optString("title", "?").replace('\n', ' '), d.optString("thumbnail"))
    }

    // ---------- PREVIEW: links to play before downloading (about 480p + normal sound), out of the details a check already fetched ----------
    class Stream(val url: String, val headers: Map<String, String>, val bytes: Long)
    /** picture = null for a song, or when one link carries both picture and sound */
    class Peek(val probe: Probe, val picture: Stream?, val sound: Stream?, val at: Long = System.currentTimeMillis())
    /** can this one come in pieces, so a part costs only its own data? */
    fun sendsParts(p: Peek) = p.probe.bytes != null && listOfNotNull(p.picture, p.sound).let { l -> l.isNotEmpty() && l.all { ".googlevideo.com/" in it.url } }
    private val peeks = java.util.concurrent.ConcurrentHashMap<String, Peek>()

    private val peekTurns = java.util.concurrent.ConcurrentHashMap<String, Any>()
    /** one at a time per link: switched to Audio while Video was still loading? wait for that answer, it has both */
    fun peek(c: Context, kind: String, url: String, job: String, fresh: Boolean): Peek? =
        synchronized(peekTurns.getOrPut(url) { Any() }) { peekNow(c, kind, url, job, fresh) }

    private fun peekNow(c: Context, kind: String, url: String, job: String, fresh: Boolean): Peek? {
        val k = "$kind $url"
        if (!fresh) peeks[k]?.takeIf { System.currentTimeMillis() - it.at < 20 * 60_000L && freshInfo(c, url, kind) != null }?.let { return it }
        peeks.remove(k)
        val p = probe(c, kind, if (kind == "video") BEST else 0, url, job, reuse = !fresh) ?: return null
        if (p.err.isNotBlank()) return Peek(p, null, null)
        val d = try { JSONObject(infoFile(c, url, kind).readText()) } catch (e: Exception) { return Peek(p, null, null) }
        val all = d.optJSONArray("formats")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .filter { it.optString("url").startsWith("https://") && it.optString("protocol") == "https" }
        fun has(f: JSONObject, w: String) = f.optString(w, "none").let { it != "none" && it != "null" && it.isNotBlank() }
        fun side(f: JSONObject) = minOf(num(f, "height") ?: 0.0, num(f, "width") ?: 9999.0)      // a tall clip's 480p is its width
        fun stream(f: JSONObject) = Stream(f.getString("url"), HashMap<String, String>().apply {
            f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { n -> put(n, h.optString(n)) } }
            cookieHeader(f.optString("cookies"))?.let { put("Cookie", it) } }, num(f, "filesize")?.toLong() ?: -1L)
        // sound: the best up to ~140 kbps, m4a first (every phone plays it)
        val songs = all.filter { has(it, "acodec") && !has(it, "vcodec") && (num(it, "tbr") ?: 999.0) > 0 }
        val song = songs.filter { (num(it, "tbr") ?: 999.0) <= 140 }.maxWithOrNull(compareBy({ (num(it, "tbr") ?: 0.0) >= 90 }, { it.optString("ext") == "m4a" }, { num(it, "tbr") ?: 0.0 }))
            ?: songs.minByOrNull { num(it, "tbr") ?: 9999.0 }
        if (kind == "audio") return Peek(p, null, (song ?: all.filter { has(it, "acodec") }.minByOrNull { side(it) })?.let { stream(it) }).also { peeks[k] = it }
        // picture: the biggest up to 480p, H.264 first; never AV1 (many budget phones can't play it)
        val vids = all.filter { has(it, "vcodec") && !it.optString("vcodec").startsWith("av01") && side(it) > 0 && (has(it, "acodec") || song != null) }
        val vid = vids.filter { side(it) <= 480 }.maxWithOrNull(compareBy({ side(it) }, { it.optString("vcodec").startsWith("avc") }))
            ?: vids.minByOrNull { side(it) } ?: return Peek(p, null, null)
        return Peek(p, stream(vid), if (has(vid, "acodec")) null else stream(song!!)).also { peeks[k] = it }
    }

    /** a fast first look while yt-dlp works: title + thumbnail from the site's oEmbed or its share-preview tags */
    fun quickLook(url: String): Pair<String?, String?>? = try {
        val enc = java.net.URLEncoder.encode(url, "UTF-8")
        val oembed = when {
            isYouTube(url) -> "https://www.youtube.com/oembed?format=json&url=$enc"
            Regex("""^https?://([a-z0-9-]+\.)*tiktok\.com/""", RegexOption.IGNORE_CASE).containsMatchIn(url) -> "https://www.tiktok.com/oembed?url=$enc"
            else -> null
        }
        fun get(u: String, max: Int): String {
            val k = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 6000; readTimeout = 6000; setRequestProperty("User-Agent", UA) }
            return k.inputStream.use { st -> val b = ByteArray(max); var n = 0; while (n < max) { val r = st.read(b, n, max - n); if (r < 0) break; n += r }; String(b, 0, n) }.also { k.disconnect() }
        }
        val oe = oembed?.let { o -> try { JSONObject(get(o, 200_000)).let { j -> j.optString("title").ifBlank { null } to j.optString("thumbnail_url").ifBlank { null } } } catch (_: Exception) { null } }
        if (oe != null && (oe.first != null || oe.second != null)) oe
        else {
            val html = get(url, 400_000)
            fun meta(k: String) = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(html).map { it.value }
                .firstOrNull { Regex("""(?:property|name)\s*=\s*["']$k["']""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                ?.let { Regex("""content\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
                ?.replace("&amp;", "&")?.replace("&quot;", "\"")?.replace("&#39;", "'")?.ifBlank { null }
            (meta("og:title") ?: meta("twitter:title")) to (meta("og:image") ?: meta("twitter:image"))
        }
    } catch (e: Exception) { null }

    // ---------- PICTURES (highest quality) ----------
    /** known image hosts serve a small copy by default; ask for the original instead */
    fun upgradeImg(url: String): String {
        var u = url
        when {
            "pbs.twimg.com/" in u -> {
                u = u.replace(Regex(":(thumb|small|medium|large)$"), ":orig")
                if ("name=" in u) u = u.replace(Regex("name=[a-z0-9]+"), "name=orig")
                else if ("/media/" in u && !u.endsWith(":orig")) u += if ('?' in u) "&name=orig" else "?name=orig"
            }
            "i.pinimg.com/" in u -> u = u.replace(Regex("""i\.pinimg\.com/[0-9]+x[0-9]*/"""), "i.pinimg.com/originals/")
            "googleusercontent.com/" in u -> u = u.replace(Regex("""=[swh][0-9][^/?#]*$"""), "=s0")
        }
        return u
    }

    /** HEAD a link (follows redirects): content-type and bytes */
    fun headInfo(url: String): Pair<String, Long?> = try {
        val k = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"; connectTimeout = 15000; readTimeout = 15000; setRequestProperty("User-Agent", UA)
        }
        val r = (k.contentType ?: "") to k.contentLengthLong.takeIf { it > 0 }
        k.disconnect(); r
    } catch (e: Exception) { "" to null }

    /** a post/page link: the og:image (the full picture the site shows when you share it) */
    fun ogImage(url: String): String? = try {
        val k = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 15000; setRequestProperty("User-Agent", UA)
        }
        val html = k.inputStream.use { s -> val buf = ByteArray(1 shl 20); var n = 0
            while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r < 0) break; n += r }
            String(buf, 0, n) }
        k.disconnect()
        Regex("""<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image)(?::url)?["'][^>]*>""", RegexOption.IGNORE_CASE)
            .find(html)?.value?.let { Regex("""content=["']([^"']+)["']""").find(it)?.groupValues?.get(1) }
            ?.replace("&amp;", "&")
    } catch (e: Exception) { null }

    data class Pic(val url: String?, val ctype: String, val bytes: Long?, val upgraded: Boolean)

    /** null url = fall back to the largest cover picture yt-dlp can find */
    fun pictureCheck(url: String): Pic {
        var (ct, _) = headInfo(url)
        var target: String? = if (ct.startsWith("image/")) url else ogImage(url)
        if (target == null) return Pic(null, "", null, false)
        var upgraded = false
        val up = upgradeImg(target)
        if (up != target && headInfo(up).first.startsWith("image/")) { target = up; upgraded = true }
        val (ct2, bytes) = headInfo(target)
        return Pic(target, ct2.ifBlank { "image" }, bytes, upgraded)
    }

    // ---------- DOWNLOAD ----------
    class Failed(msg: String) : Exception(msg)
    data class Saved(val name: String, val uri: android.net.Uri, val mime: String)

    /** Downloads into a private temp folder, then hands the files to the gallery/music app. Returns saved names. */
    /** keepPartial = the queue: if Android stops the job, leave the half-done .part files so the
     *  next run (same job id) continues where it stopped instead of starting from 0. */
    fun download(c: Context, kind: String, h: Int, url: String, job: String,
                 keepPartial: Boolean = false, part: Part? = null, progress: (Float, String) -> Unit): List<Saved> {
        downloading.incrementAndGet()
        cutting.set(part?.takeIf { kind != "picture" }?.let { Cutting(it, job) })
        // ONE TOTAL %: when OWO's mark will be added, the download fills 0-60 % and the mark 60-100 % (never named on screen)
        val split = if (kind == "video" && Mark.on(c)) 60f else 100f
        val total: (Float, String) -> Unit = { p, line -> progress(if (p < 0) p else (p.coerceAtMost(100f) * split / 100f), line) }
        markProgress.set(if (split < 100f) { f -> progress(split + (100f - split) * f.coerceIn(0f, 1f), "") } else null)
        markStop.set { job in stopped }
        try { return downloadNow(c, kind, h, url, job, keepPartial, total) } finally { downloading.decrementAndGet(); markProgress.remove(); markStop.remove(); cutting.remove() }
    }
    /** JUST A PART, for the thread that's downloading; [done] = only that piece was fetched, so there is nothing left to cut */
    private class Cutting(val part: Part, val job: String, var done: Boolean = false)
    private val cutting = ThreadLocal<Cutting?>()
    /** the ball can ask for another size than the last check did: forget what that check picked */
    fun forget(c: Context, url: String, kind: String) { infoFile(c, url, kind).delete() }
    /** the mark's share of the total %, for the thread that's downloading */
    private val markProgress = ThreadLocal<((Float) -> Unit)?>()
    private val markStop = ThreadLocal<(() -> Boolean)?>()          // cancelled while the mark goes on

    private fun downloadNow(c: Context, kind: String, h: Int, url: String, job: String,
                            keepPartial: Boolean, progress: (Float, String) -> Unit): List<Saved> {
        init(c)
        val dir = File(c.cacheDir, "dl/$job").apply { mkdirs() }
        var keep = false
        // ADD A SITE: an added site downloads the media OWO's sniffer caught; the file is named after the page
        val media = if (kind == "picture") url else Sites.cached(url)          // caught by OPEN IN TIK or an added site's sniffer
            ?: if (!Sites.added(c, url)) url else run { probe(c, kind, h, url); Sites.cached(url) ?: url }   // the ball skips the preview: decide here
        val sniffName = if (media == url) null else
            (Sites.titleFor(url) ?: Sites.host(url)).replace(Regex("[%/\\\\:*?\"<>|\\n]"), " ").trim().bytes(120).trim().ifBlank { Sites.host(url) } + ".%(ext)s"
        // no preview was made (the ball, the queue, a playlist): get the details first, then fetch the file links directly
        fun look() { val p = probe(c, kind, h, url, job); if (job in stopped) throw Failed("cancelled")
            if (p != null && p.err.isNotBlank() && isYouTube(media)) throw Failed(p.err) }      // both of YouTube's doors were already tried
        if (kind != "picture" && sniffName == null) stopped -= job
        var deadLinks = false
        try {
            if (kind != "picture" && sniffName == null) for (round in 0..2) {
                if (round > 0 || freshInfo(c, media, kind) == null) look()
                val i = freshInfo(c, media, kind) ?: break
                try { return if (kind == "video") direct(c, i, job, dir, progress) else directSong(c, i, job, dir, progress) }
                catch (e: Failed) { if (e.message == "cancelled") throw e; dir.listFiles()?.forEach { it.deleteRecursively() }; break }
                catch (e: Exception) { Log.w("OwoTik", "direct ($round)", e); dir.listFiles()?.forEach { it.deleteRecursively() }
                    deadLinks = e.message?.startsWith("http 403") == true
                    if (e is java.io.IOException) { awaitNet(job); continue }          // cut off half way: once more
                    if (!deadLinks) break }             // 403 = YouTube handed out dead links (it shows within a second): ask for new ones
            }
            val info = if (kind == "picture" || deadLinks) null else freshInfo(c, media, kind)
            if (info != null) try {          // the preview's details: no second scan of the link
                return saveWith(c, kind, h, url, job, dir, sniffName, progress) { opts(YoutubeDLRequest(listOf()).apply { addOption("--load-info-json", info.absolutePath) }, media) }
            } catch (e: Failed) { if (e.message == "cancelled") throw e; dir.listFiles()?.forEach { it.deleteRecursively() } }   // links in them went stale: scan again
            return try { saveWith(c, kind, h, url, job, dir, sniffName, progress) { base(media) } }
            catch (e: Failed) { if (e.message == "cancelled" || kind == "picture" || !isYouTube(media)) throw e
                dir.listFiles()?.forEach { it.deleteRecursively() }
                saveWith(c, kind, h, url, job, dir, sniffName, progress) { base(media, fast = false) } }   // YouTube's quick door shut: the usual way
        } catch (e: Failed) {
            keep = keepPartial && e.message == "cancelled"
            throw e
        } finally {
            if (!keep) dir.deleteRecursively()
            if (!keep && kind != "picture") infoFile(c, media, kind).delete()
        }
    }

    private fun saveWith(c: Context, kind: String, h: Int, url: String, job: String, dir: File, sniffName: String?,
                         progress: (Float, String) -> Unit, src: () -> YoutubeDLRequest): List<Saved> {
            when (kind) {
                "video" -> run(job, videoFormat(src(), h).apply {
                    addOption("--windows-filenames"); addOption("--merge-output-format", "mp4")
                    addOption("-P", dir.absolutePath); addOption("-o", sniffName ?: "%(uploader,channel&{} - |).60B%(title).120B.%(ext)s")   // no uploader: just the title, never "NA - "
                }, progress)
                "audio" -> run(job, src().apply {
                    addOption("--windows-filenames"); addOption("-x"); addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0"); addOption("--embed-metadata"); addOption("--embed-thumbnail")
                    addOption("--parse-metadata", "${Spread.SONG_NOTE}:%(meta_comment)s")
                    addOption("--convert-thumbnails", "jpg")
                    addOption("-P", dir.absolutePath); addOption("-o", sniffName ?: "%(title).120B.%(ext)s")
                }, progress)
                "picture" -> {
                    val p = pictureCheck(url)
                    val direct = p.url != null && try { fetch(p.url!!, p.ctype, dir, progress); true }
                        catch (e: Failed) { if (e.message?.startsWith("server said") != true) throw e
                            dir.listFiles()?.forEach { it.delete() }; false }   // site refused the plain fetch: let yt-dlp try
                    if (direct) Unit
                    else if (p.url != null) run(job, base(p.url!!).apply {
                        addOption("--windows-filenames"); addOption("-P", dir.absolutePath); addOption("-o", "%(title).120B.%(ext)s")
                    }, progress)
                    else run(job, base(url).apply {   // last resort: biggest cover/thumbnail picture
                        addOption("--windows-filenames"); addOption("--skip-download"); addOption("--write-thumbnail")
                        addOption("-P", dir.absolutePath); addOption("-o", "%(title).120B.%(ext)s")
                    }, progress)
                }
            }
            val files = dir.listFiles()?.filter { f -> listOf(".part", ".ytdl", ".temp").none { f.name.endsWith(it) } }.orEmpty()
            if (files.isEmpty()) throw Failed("nothing was saved")
            return files.map { publish(c, it, kind) }
    }

    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun cancel(job: String) { stopped += job; Engine.cancel(job); YoutubeDL.getInstance().destroyProcessById(job) }

    /** yt-dlp's "cookies" field (name=value; Domain=…; Path=…; …) as a Cookie header: just the name=value pairs */
    private fun cookieHeader(raw: String): String? {
        if (raw.isBlank()) return null
        val attrs = setOf("domain", "path", "expires", "max-age", "secure", "httponly", "samesite")
        return raw.split(';').map { it.trim() }.filter { it.contains('=') && it.substringBefore('=').trim().lowercase() !in attrs }
            .joinToString("; ") { it.substringBefore('=').trim() + "=" + it.substringAfter('=').trim().trim('"') }   // quoted values go out bare, as yt-dlp sends them
            .ifBlank { null }
    }

    /** bytes so far and the speed over the last second, for all connections together */
    private class Meter(val total: Long, val progress: (Float, String) -> Unit) {
        val got = java.util.concurrent.atomic.AtomicLong()
        private var last = 0L; private var winAt = System.currentTimeMillis(); private var winGot = 0L; private var bps = 0L
        fun add(n: Int) { got.addAndGet(n.toLong()); tick() }
        @Synchronized private fun tick() {
            val now = System.currentTimeMillis(); val g = got.get()
            if (now - winAt >= 1000) { bps = (g - winGot).coerceAtLeast(0) * 1000 / (now - winAt); winAt = now; winGot = g }
            if (now - last > 300) { last = now; progress(if (total > 0) (g * 100f / total).coerceAtMost(100f) else 0f, "[download] ${fmtSize(g)}" + (if (bps > 0) " at ${fmtSize(bps)}/s" else "")) }
        }
    }
    private fun openPart(f: JSONObject, range: String?) = (URL(f.getString("url")).openConnection() as HttpURLConnection).apply {
        connectTimeout = 20000; readTimeout = 30000
        f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { n -> setRequestProperty(n, h.getString(n)) } }
        cookieHeader(f.optString("cookies"))?.let { setRequestProperty("Cookie", it) }   // TikTok hands the file only to the visitor it met
        range?.let { setRequestProperty("Range", it) }
    }
    /** the internet went away: hold on up to a minute for it. true = it was gone and it's back */
    private fun awaitNet(job: String): Boolean {
        val c = app ?: return false
        if (Updater.online(c)) return false
        val until = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < until) { if (job in stopped) throw Failed("cancelled"); if (Updater.online(c)) return true; Thread.sleep(300) }
        throw Failed("ERROR: No address associated with hostname")          // still nothing: say so
    }
    /** one file. YouTube crawls a plain whole-file request, so it goes in pieces, a few connections side by side */
    private fun pull(f: JSONObject, out: File, size: Long, job: String, meter: Meter, wrong: java.util.concurrent.atomic.AtomicReference<Exception?>, small: Long = 0L, landed: ((Int) -> Unit)? = null) {
        val yt = ".googlevideo.com/" in f.getString("url")
        if (size <= 0 || !yt) {                       // other sites: one plain request, as they expect
            val k = openPart(f, if (size > 0) "bytes=0-${size - 1}" else null)
            if (k.responseCode !in 200..299) { k.disconnect(); throw IllegalStateException("http ${k.responseCode}") }
            var n = 0L
            out.outputStream().use { o -> k.inputStream.use { st -> val buf = ByteArray(256 * 1024)
                while (true) { if (job in stopped) throw Failed("cancelled"); if (wrong.get() != null) return
                    val r = st.read(buf); if (r < 0) break; o.write(buf, 0, r); n += r; meter.add(r) } } }
            k.disconnect()
            if (size > 0 && n != size) throw IllegalStateException("short read $n of $size")
            return
        }
        val piece = if (small > 0) small else if (size > 64L shl 20) 4L shl 20 else 2L shl 20
        val next = java.util.concurrent.atomic.AtomicLong()
        java.io.RandomAccessFile(out, "rw").use { it.setLength(size) }
        val lanes = ((size + piece - 1) / piece).coerceAtMost(LANES.toLong()).toInt()
        (1..lanes).map { kotlin.concurrent.thread {
            try { java.io.RandomAccessFile(out, "rw").use { o ->
                val buf = ByteArray(128 * 1024)
                while (wrong.get() == null) {
                    val from = next.getAndAdd(piece); if (from >= size) break
                    val end = minOf(from + piece, size); var pos = from; var tries = 0
                    while (pos < end) try {
                        val k = openPart(f, "bytes=$pos-${end - 1}")
                        if (k.responseCode != 206) { val c = k.responseCode; k.disconnect(); throw IllegalStateException("http $c") }
                        o.seek(pos)
                        k.inputStream.use { st -> while (pos < end) {
                            if (job in stopped) throw Failed("cancelled")
                            if (wrong.get() != null) return@thread
                            val r = st.read(buf, 0, minOf(buf.size.toLong(), end - pos).toInt()); if (r < 0) break
                            o.write(buf, 0, r); pos += r; meter.add(r) } }
                        if (pos < end) throw java.io.IOException("piece ended early")
                    } catch (e: java.io.IOException) { if (awaitNet(job)) tries = 0 else if (++tries > 4) throw e; Thread.sleep(400L * (tries + 1)) }     // a network hiccup: carry on from the same byte
                    landed?.invoke((from / piece).toInt())
                }
            } } catch (e: Exception) { wrong.compareAndSet(null, e) }
        } }.forEach { it.join() }
    }
    private const val LANES = 4

    private fun ffPath() = YoutubeDL::class.java.getDeclaredField("ffmpegPath").apply { isAccessible = true }.get(YoutubeDL) as File
    fun ffmpeg(vararg a: String): ProcessBuilder = ProcessBuilder(listOf(ffPath().absolutePath, "-y", "-loglevel", "error") + a).redirectErrorStream(true).apply {
        environment()["LD_LIBRARY_PATH"] = YoutubeDL::class.java.getDeclaredField("ENV_LD_LIBRARY_PATH").apply { isAccessible = true }.get(YoutubeDL) as String }

    /** plain sound [pcm] (16 bit) to MP3 on several cores: one block per core (20 to 50 seconds each), each starting a few frames early and running a few
     *  late. Those extra frames are thrown away and no frame borrows bits from its neighbours, so the joined file plays exactly
     *  like one converted in one go (checked sample by sample at the joins, 2026-12-23). Returns the seconds written. */
    private fun blocks(pcm: java.io.InputStream, out: File, sr: Int, ch: Int, dur: Double, dead: java.util.concurrent.atomic.AtomicBoolean): Double {
        val warm = 12; val fb = 1152 * ch * 2                       // MP3 frames, and one frame's bytes of plain sound
        val cores = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
        val sec = sr / 1152.0                                                       // MP3 frames in a second
        val step = (if (dur > 0) dur / cores + 1 else 30.0).coerceIn(20.0, 50.0).let { (it * sec).toInt() }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(cores)
        val live = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Process, Boolean>())
        fun converter() = ffmpeg("-f", "s16le", "-ar", "$sr", "-ac", "$ch", "-i", "pipe:0", "-c:a", "libmp3lame", "-q:a", "0", "-reservoir", "0",
            "-write_xing", "0", "-id3v2_version", "0", "-f", "mp3", "pipe:1").redirectErrorStream(false).redirectError(File("/dev/null")).start().also { live += it }
        // starting one takes up to 0.8 s on a budget phone: do that now, while the song is still coming in
        val ready = java.util.concurrent.ConcurrentLinkedQueue<Process>()
        repeat(if (dur > 0) minOf(cores, (dur * sec / step).toInt() + 1) else 2) { ready += converter() }
        fun one(b: ByteArray, len: Int, first: Boolean, last: Boolean): Pair<ByteArray, Int> {
            if (dead.get()) throw IllegalStateException("stopped")
            val x = ready.poll() ?: converter()
            try {
                val w = kotlin.concurrent.thread { try { x.outputStream.use { it.write(b, 0, len) } } catch (_: java.io.IOException) {} }
                val m = x.inputStream.readBytes(); w.join()
                if (x.waitFor() != 0) throw IllegalStateException("mp3 block")
                val f = mp3Frames(m) ?: throw IllegalStateException("mp3 frames")
                val a = if (first) 0 else warm; val z = if (last) f.size - 1 else a + step
                if (z > f.size - 1 || z < a) throw IllegalStateException("mp3 block too short")
                return m.copyOfRange(f[a], f[z]) to z - a
            } finally { live -= x; x.destroy() }
        }
        try {
            val todo = ArrayDeque<java.util.concurrent.Future<Pair<ByteArray, Int>>>()
            var frames = 0L
            out.outputStream().buffered(1 shl 18).use { o ->
                fun take() {
                    val x = todo.removeFirst()
                    while (true) try { val (m, n) = x.get(200, java.util.concurrent.TimeUnit.MILLISECONDS); o.write(m); frames += n; return }
                        catch (_: java.util.concurrent.TimeoutException) { if (dead.get()) throw IllegalStateException("stopped") }
                }
                var carry = ByteArray(0); var first = true; var last = false
                while (!last) {
                    if (dead.get()) throw IllegalStateException("stopped")
                    val b = ByteArray((if (first) step + warm else step + 2 * warm) * fb)
                    carry.copyInto(b); var n = carry.size
                    while (n < b.size) { val r = pcm.read(b, n, b.size - n); if (r < 0) break; n += r }
                    if (dead.get()) throw IllegalStateException("stopped")
                    last = n < b.size
                    if (!last) carry = b.copyOfRange(b.size - 2 * warm * fb, b.size)
                    val f0 = first; val l0 = last; val len = n
                    if (len > 0) todo += pool.submit(java.util.concurrent.Callable { one(b, len, f0, l0) })
                    first = false
                    while (todo.size > cores) take()                                    // never more than a few blocks in memory
                }
                while (todo.isNotEmpty()) take()
            }
            return frames * 1152.0 / sr
        } finally { pool.shutdownNow(); live.forEach { it.destroy() } }
    }
    private val MP3_RATES = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    /** where every MP3 frame starts, plus the end; null = something in there isn't a plain MP3 frame */
    private fun mp3Frames(b: ByteArray): IntArray? {
        var at = IntArray(b.size / 300 + 16); var n = 0; var o = 0
        while (o + 4 <= b.size) {
            if (b[o] != 0xFF.toByte() || (b[o + 1].toInt() and 0xFE) != 0xFA) return null
            val x = b[o + 2].toInt() and 0xFF
            val rate = MP3_RATES.getOrNull(x shr 4) ?: return null
            val sr = when (x shr 2 and 3) { 0 -> 44100; 1 -> 48000; else -> return null }
            if (rate == 0) return null
            if (n + 2 > at.size) at = at.copyOf(at.size * 2)
            at[n++] = o; o += 144000 * rate / sr + (x shr 1 and 1)
        }
        if (n + 1 > at.size) at = at.copyOf(n + 1)
        at[n++] = minOf(o, b.size)
        return at.copyOf(n)
    }

    private fun wholeMp3(raw: File, mp3: File, job: String) {
        val p2 = ffmpeg("-i", raw.absolutePath, "-vn", "-map_metadata", "-1", "-c:a", "libmp3lame", "-q:a", "0", mp3.absolutePath).redirectOutput(File("/dev/null")).start()
        while (!p2.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (job in stopped) { p2.destroy(); throw Failed("cancelled") }
        if (p2.exitValue() != 0 || mp3.length() < 2048) throw IllegalStateException("ffmpeg: mp3")
    }

    /** a song straight from the details: turned into MP3 WHILE it downloads, then cover + tags. Same quality settings as before.
     *  Anything unusual throws, and the caller lets yt-dlp do it instead. */
    private fun directSong(c: Context, info: File, job: String, dir: File, progress: (Float, String) -> Unit): List<Saved> {
        stopped -= job
        val d = JSONObject(info.readText())
        if (d.optJSONArray("requested_formats") != null || !d.optString("url").startsWith("http") || d.optString("protocol") !in listOf("https", "http")) throw IllegalStateException("not a plain download")
        val t0 = System.currentTimeMillis()
        val k = cutting.get()
        val door = k?.let { doors(d, listOf(d), it, job, progress) }?.first()       // JUST A PART: only its bytes
        val size = num(d, "filesize")?.toLong() ?: -1L
        val art = File(dir, "cover.jpg")
        val cover = kotlin.concurrent.thread { try { fetchBitmap(d.optString("thumbnail"))?.let { b -> art.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 93, it) } } } catch (_: Exception) { art.delete() } }
        val raw = File(dir, "part0." + d.optString("ext", "bin")); val mp3 = File(dir, "part1.mp3")
        val meter = Meter(size) { p, l -> progress(p * 0.96f, l) }
        val sr = num(d, "asr")?.toInt()?.takeIf { it == 44100 || it == 48000 } ?: 44100
        val ch = if (num(d, "audio_channels")?.toInt() == 1) 1 else 2
        if (door != null) {
            val got = door.use { Cut.song(it.url, k.part, mp3) { job in stopped } }
            if (job in stopped) throw Failed("cancelled")
            if (door.refused != 0) throw IllegalStateException("http ${door.refused}")
            if (!got) throw IllegalStateException("the piece didn't come out")
            k.done = true
        } else {
        val pr = ffmpeg("-i", "pipe:0", "-vn", "-f", "s16le", "-ar", "$sr", "-ac", "$ch", "pipe:1").redirectErrorStream(false).redirectError(File("/dev/null")).start()
        var piped = true; var secs = 0.0; val dead = java.util.concurrent.atomic.AtomicBoolean()
        val conv = kotlin.concurrent.thread(name = "owo-mp3") { try { secs = blocks(pr.inputStream, mp3, sr, ch, num(d, "duration") ?: 0.0, dead) } catch (e: Exception) { if (!dead.get()) Log.w("OwoTik", "blocks", e); secs = 0.0; pr.destroy() } }
        try {
            if (size > 0 && ".googlevideo.com/" in d.getString("url")) {
                val step = 384L shl 10; val n = ((size + step - 1) / step).toInt()
                val done = Array(n) { java.util.concurrent.CountDownLatch(1) }
                val wrong = java.util.concurrent.atomic.AtomicReference<Exception?>()
                val feed = kotlin.concurrent.thread {
                    try { pr.outputStream.use { pipe ->
                        val buf = ByteArray(step.toInt())
                        for (i in 0 until n) {
                            while (!done[i].await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (wrong.get() != null) return@thread
                            val len = minOf(step, size - i * step).toInt()
                            java.io.RandomAccessFile(raw, "r").use { it.seek(i * step); it.readFully(buf, 0, len) }
                            pipe.write(buf, 0, len)
                        }
                    } } catch (_: java.io.IOException) { piped = false }          // ffmpeg can't read it as a stream: use the whole file after
                }
                pull(d, raw, size, job, meter, wrong, step) { done[it].countDown() }
                wrong.get()?.let { throw it }
                Log.i("OwoTik", "song: all bytes in at ${System.currentTimeMillis() - t0} ms")
                while (feed.isAlive) { feed.join(200); if (job in stopped) throw Failed("cancelled") }
            } else raw.outputStream().use { o -> pr.outputStream.use { pipe ->
                val buf = ByteArray(64 * 1024); var pos = 0L
                while (size <= 0 || pos < size) {
                    val k = openPart(d, if (size > 0) "bytes=$pos-${minOf(pos + (10L shl 20), size) - 1}" else null)
                    if (k.responseCode !in 200..299) { val code = k.responseCode; k.disconnect(); throw IllegalStateException("http $code") }
                    var n = 0L
                    k.inputStream.use { st -> while (true) {
                        if (job in stopped) throw Failed("cancelled")
                        val r = st.read(buf); if (r < 0) break
                        o.write(buf, 0, r); n += r
                        if (piped) try { pipe.write(buf, 0, r) } catch (_: java.io.IOException) { piped = false }
                        meter.add(r) } }
                    pos += n; if (size <= 0 || n == 0L) break
                }
                if (size > 0 && pos != size) throw IllegalStateException("short read $pos of $size")
            } }
            while (conv.isAlive) { conv.join(200); if (job in stopped) throw Failed("cancelled") }
            val ok = piped && pr.waitFor() == 0 && secs > 0 && mp3.length() > 2048 && secs > (num(d, "duration") ?: 0.0) - 2
            if (!ok) {                                       // anything odd: the whole file, one core, as before
                Log.w("OwoTik", "song: blocks gave $secs s (piped $piped), converting in one go"); mp3.delete()
                wholeMp3(raw, mp3, job)
            }
            Log.i("OwoTik", "song: mp3 ready at ${System.currentTimeMillis() - t0} ms, in blocks $ok, $secs s of sound")
        } catch (e: Exception) { dead.set(true); pr.destroy(); throw e }
        }
        progress(97f, "[EmbedThumbnail]")
        cover.join(8000)
        fun s(vararg k: String) = k.firstNotNullOfOrNull { n -> (d.optJSONArray(n)?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } } ?: d.optString(n)).takeIf { it.isNotBlank() && it != "null" } }
        val name = d.optString("title", "song").bytes(120).replace(Regex("[%/\\\\:*?\"<>|\\n]"), " ").trim().ifBlank { "song" }
        val final = File(dir, "$name.mp3")
        val tags = listOf("title" to s("track", "title"), "artist" to s("artists", "artist", "creator", "uploader", "channel"), "album" to s("album"),
            "date" to s("release_date", "upload_date"), "genre" to s("genre"), "comment" to Spread.SONG_NOTE + (s("webpage_url")?.let { " · $it" } ?: "")).flatMap { (k, v) -> if (v == null) emptyList() else listOf("-metadata", "$k=${v.replace('\n', ' ')}") }
        val pic = art.length() > 500
        val p3 = ffmpeg("-i", mp3.absolutePath, *(if (pic) arrayOf("-i", art.absolutePath, "-map", "0:a", "-map", "1:v", "-disposition:v", "attached_pic", "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)") else arrayOf()),
            "-c", "copy", "-id3v2_version", "3", *tags.toTypedArray(), final.absolutePath).start()
        val msg = p3.inputStream.bufferedReader().readText()
        if (p3.waitFor() != 0 || final.length() < 2048) throw IllegalStateException("ffmpeg tags: ${msg.take(200)}")
        Log.i("OwoTik", "song: ${fmtSize(meter.got.get())} to mp3 in ${System.currentTimeMillis() - t0} ms")
        progress(100f, "")
        return listOf(publish(c, final, "audio"))
    }

    /** a video straight from the links in the preview's details (yt-dlp's choice of formats), joined by ffmpeg when
     *  the site sends picture and sound apart. Anything unusual throws, and the caller lets yt-dlp do it instead. */
    private fun direct(c: Context, info: File, job: String, dir: File, progress: (Float, String) -> Unit): List<Saved> {
        stopped -= job
        val d = JSONObject(info.readText())
        val parts = d.optJSONArray("requested_formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: listOf(d)
        if (parts.isEmpty() || parts.size > 2 || parts.any { it.optString("url").isBlank() || it.optString("protocol", "https") !in listOf("https", "http") })
            throw IllegalStateException("not a plain download")
        cutting.get()?.let { k -> piece(c, d, parts, k, job, dir, progress)?.let { return listOf(publish(c, it, "video")) } }
        val sizes = parts.map { num(it, "filesize")?.toLong() ?: -1L }             // exact only: an estimate would cut the file short
        val total = parts.map { (num(it, "filesize") ?: num(it, "filesize_approx"))?.toLong() ?: -1L }.takeIf { l -> l.all { it > 0 } }?.sum() ?: -1L   // for the bar
        val t0 = System.currentTimeMillis()
        val meter = Meter(total, progress)
        // picture and sound at the same time, not one after the other
        val files = parts.mapIndexed { i, f -> File(dir, "part$i." + f.optString("ext", "bin")) }
        val wrong = java.util.concurrent.atomic.AtomicReference<Exception?>()
        parts.mapIndexed { i, f -> kotlin.concurrent.thread { try { pull(f, files[i], sizes[i], job, meter, wrong) } catch (e: Exception) { wrong.compareAndSet(null, e) } } }.forEach { it.join() }
        wrong.get()?.let { throw it }
        Log.i("OwoTik", "direct: ${fmtSize(meter.got.get())} in ${System.currentTimeMillis() - t0} ms")
        val name = videoName(d)
        val final = File(dir, "$name." + (if (files.size == 2) "mp4" else d.optString("ext", "mp4")))
        if (files.size == 1) files[0].renameTo(final)
        else {
            progress(99f, "[Merger] joining picture and sound")
            val ff = YoutubeDL::class.java.getDeclaredField("ffmpegPath").apply { isAccessible = true }.get(YoutubeDL) as File
            val ld = YoutubeDL::class.java.getDeclaredField("ENV_LD_LIBRARY_PATH").apply { isAccessible = true }.get(YoutubeDL) as String
            val pb = ProcessBuilder(ff.absolutePath, "-y", "-loglevel", "error", "-i", files[0].absolutePath, "-i", files[1].absolutePath,
                "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-movflags", "+faststart", final.absolutePath).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = ld
            val pr = pb.start(); val msg = pr.inputStream.bufferedReader().readText()
            if (pr.waitFor() != 0 || !final.exists() || final.length() == 0L) throw IllegalStateException("ffmpeg: ${msg.take(200)}")
            files.forEach { it.delete() }
        }
        progress(100f, "")
        return listOf(publish(c, final, "video"))
    }

    private fun videoName(d: JSONObject): String { val who = d.optString("uploader").ifBlank { d.optString("channel") }
        return ((if (who.isNotBlank()) "${who.bytes(57).trim()} - " else "") + d.optString("title", "video").bytes(120)).replace(Regex("[%/\\\\:*?\"<>|\\n]"), " ").trim().ifBlank { "video" } }

    /** JUST A PART of a YouTube video: only that piece's bytes are fetched. null = not possible here (another site): the whole file comes, and publish() cuts it */
    private fun piece(c: Context, d: JSONObject, parts: List<JSONObject>, k: Cutting, job: String, dir: File, progress: (Float, String) -> Unit): File? {
        val doors = doors(d, parts, k, job, progress) ?: return null
        try {
            val out = File(dir, videoName(d) + ".mp4")
            val ok = Cut.video(doors[0].url, doors.last().url, k.part, dir, out, { job in stopped }) { progress(90f + it * 10f, "[Merger]") }
            if (job in stopped) throw Failed("cancelled")
            doors.firstOrNull { it.refused != 0 }?.let { throw IllegalStateException("http ${it.refused}") }
            if (!ok) { out.delete(); throw IllegalStateException("the piece didn't come out") }
            k.done = true; progress(100f, "")
            return out
        } finally { doors.forEach { it.close() } }
    }
    private fun doors(d: JSONObject, parts: List<JSONObject>, k: Cutting, job: String, progress: (Float, String) -> Unit): List<Cut.Door>? {
        val sizes = parts.map { num(it, "filesize")?.toLong() ?: return null }
        if (parts.any { ".googlevideo.com/" !in it.getString("url") }) return null
        val dur = num(d, "duration") ?: return null
        val meter = Meter((sizes.sum() * (k.part.secs + 5) / dur).toLong().coerceIn(1, sizes.sum())) { p, l -> progress(minOf(p, 100f) * 0.9f, l) }
        return parts.mapIndexed { i, f -> Cut.Door(sizes[i], { job in stopped }, { n -> meter.add(n) }, { awaitNet(job) }) { r -> openPart(f, r) } }
    }

    private fun run(job: String, r: YoutubeDLRequest, progress: (Float, String) -> Unit) {
        val res = try {
            usingEngine { YoutubeDL.getInstance().execute(r, job) { p, _, line -> progress(p, line) } }
        } catch (e: YoutubeDL.CanceledException) { throw Failed("cancelled")
        } catch (e: Exception) { Log.e("OwoTik", "run", e); throw Failed(e.message?.lines()?.lastOrNull { it.contains("ERROR") } ?: e.message ?: "yt-dlp failed") }
        if (res.exitCode != 0) throw Failed(res.err.lines().lastOrNull { it.contains("ERROR") } ?: "yt-dlp exit ${res.exitCode}")
    }

    /** a picture's name out of its link: "Test%20sunset.jpg" is "Test sunset.jpg" to a person */
    fun linkName(path: String, ctype: String): String {
        val raw = android.net.Uri.decode(path.substringAfterLast('/').substringBefore(':'))
            .replace(Regex("[/\\\\\\p{Cntrl}\uFFFD]"), " ").trim().trimStart('.').ifBlank { "picture" }
        val own = raw.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 && MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)?.startsWith("image/") == true }
        val stem = if (own != null) raw.substringBeforeLast('.') else raw          // "Dr. No" and "photo.php" have no picture ending of their own
        val ext = own ?: ctype.substringAfter("image/", "").substringBefore(';').substringBefore('+').trim().replace("jpeg", "jpg").ifBlank { "jpg" }
        return stem.bytes(180).trimEnd() + "." + ext
    }

    private fun fetch(url: String, ctype: String, dir: File, progress: (Float, String) -> Unit) {
        val name = linkName(URL(url).path, ctype)
        var k: HttpURLConnection
        var tries = 0
        while (true) {   // a busy site (429/503) asks us to wait: wait as long as it says (max 10 s), up to 3 tries
            k = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 60000; setRequestProperty("User-Agent", UA)
            }
            val code = k.responseCode
            if (code in 200..299) break
            k.disconnect()
            if ((code == 429 || code == 503) && ++tries < 3) {
                Thread.sleep(((k.getHeaderField("Retry-After")?.toLongOrNull() ?: (3L * tries)).coerceIn(1, 10)) * 1000); continue
            }
            throw Failed("server said $code")
        }
        val total = k.contentLengthLong
        File(dir, name).outputStream().use { o -> k.inputStream.use { i ->
            val buf = ByteArray(64 * 1024); var got = 0L
            while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); got += n
                if (total > 0) progress(got * 100f / total, "") }
        } }
        k.disconnect()
    }

    /** Copy into Movies / Music / Pictures "OWO TIK" so the gallery and music player see it. */
    /** "Pharrell Williams - Pharrell Williams - Happy" -> "Pharrell Williams - Happy" */
    fun tidyName(name: String): String {
        if (name.startsWith("NA - ")) return name.removePrefix("NA - ")   // older yt-dlp naming with no uploader
        val i = name.indexOf(" - "); if (i <= 0) return name
        val who = name.substring(0, i).trim(); val rest = name.substring(i + 3)
        return if (rest.trimStart().startsWith(who, ignoreCase = true)) rest.trimStart() else name
    }

    /** Reddit calls its silent clips ".gif", but they are MP4s: go by what's inside, or no gallery plays them */
    private fun realKind(f: File): File {
        if (f.extension.lowercase() !in listOf("gif", "bin", "unknown_video")) return f
        val h = ByteArray(8); try { f.inputStream().use { it.read(h) } } catch (_: Exception) { return f }
        if (String(h, 4, 4, Charsets.ISO_8859_1) != "ftyp") return f
        val to = File(f.parentFile, f.nameWithoutExtension + ".mp4"); return if (f.renameTo(to)) to else f
    }
    /** the whole file is here (a site that can't send just a piece): cut the piece out of it */
    private fun cutHere(f: File, k: Cutting, stop: () -> Boolean): File {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: ""
        val dir = File(f.parentFile, "cut").apply { mkdirs() }
        val out = File(dir, f.nameWithoutExtension + if (mime.startsWith("audio/")) ".mp3" else ".mp4")
        val ok = if (mime.startsWith("audio/")) Cut.mp3(f, k.part, out, stop) else if (mime.startsWith("video/")) Cut.video(f.path, f.path, k.part, dir, out, stop) else return f
        if (stop()) throw Failed("cancelled")
        if (!ok) throw Failed("couldn't cut that part out")
        f.delete(); k.done = true
        return out
    }

    /** the file's name tells whoever receives it where it came from: "Title - Download more with OWO TIK.mp4" */
    /** a file name holds 255 BYTES (Japanese takes 3 a letter, emoji 4), and Android wants ~20 of them for ".pending-…-" while saving, + " (1)" */
    private const val NAME_MAX = 225
    /** the start of a text, at most [n] bytes, never half an emoji */
    private fun String.bytes(n: Int): String { var i = 0; var used = 0
        while (i < length) { val cp = codePointAt(i); val b = if (cp < 0x80) 1 else if (cp < 0x800) 2 else if (cp < 0x10000) 3 else 4
            if (used + b > n) break; used += b; i += Character.charCount(cp) }
        return substring(0, i) }
    private const val NAME_TAG = " - Download more with OWO TIK"
    fun plainName(name: String) = name.substringAfterLast('/').substringBeforeLast('.').removeSuffix(NAME_TAG).trim()
    fun taggedName(name: String, piece: String = ""): String {
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0) name.substring(dot) else ""
        var stem = (if (dot > 0) name.substring(0, dot) else name).removeSuffix(NAME_TAG).trimEnd()
        // some alphabets use 3-4 bytes per letter: a long title gives way, never the tag
        while (stem.isNotEmpty() && (stem + piece + NAME_TAG + ext).toByteArray().size > NAME_MAX) stem = stem.substring(0, stem.offsetByCodePoints(stem.length, -1))
        return stem.trimEnd() + piece + NAME_TAG + ext
    }

    fun publish(c: Context, given: File, kind: String): Saved {
        val stop = markStop.get() ?: { false }
        val k = cutting.get()
        val f0 = realKind(given).let { f -> if (k == null || k.done) f else cutHere(f, k, stop) }
        val f = if ((MimeTypeMap.getSingleton().getMimeTypeFromExtension(f0.extension.lowercase()) ?: "").startsWith("video/"))
            Mark.apply(c, f0, stop) { markProgress.get()?.invoke(it) } else f0   // OWO's corner mark, quietly
        if (stop()) throw Failed("cancelled")
        val ext = f.extension.lowercase()
        val display = taggedName(tidyName(f.name), k?.part?.filed.orEmpty())
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val (coll, folder) = when {
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/OWO TIK"
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/OWO TIK"
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/OWO TIK"
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/OWO TIK"
        }
        val cr = c.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, display)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(coll, v) ?: throw Failed("couldn't save $display")
        cr.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 20) } }
        cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return Saved("$folder/$display", uri, mime)
    }

    fun folderFor(kind: String) = when (kind) { "video" -> "Movies/OWO TIK"; "audio" -> "Music/OWO TIK"; else -> "Pictures/OWO TIK" }

    // ---------- QUEUE: downloads by itself on unmetered Wi-Fi ----------
    private fun queueFile(c: Context) = File(c.filesDir, "queue.tsv")   // kind \t url
    fun queue(c: Context): List<Pair<String, String>> = synchronized(lock) {
        val f = queueFile(c); if (!f.exists()) return emptyList()
        f.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
    }
    fun enqueue(c: Context, kind: String, url: String) { synchronized(lock) { queueFile(c).appendText("$kind\t$url\n") }; Widgets.refresh(c) }
    fun dequeue(c: Context, kind: String, url: String) { synchronized(lock) {
        val rest = queue(c).toMutableList(); rest.remove(kind to url)
        queueFile(c).writeText(rest.joinToString("") { "${it.first}\t${it.second}\n" })
    }; Widgets.refresh(c) }
}
