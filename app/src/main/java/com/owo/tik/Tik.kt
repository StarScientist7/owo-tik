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
    private inline fun <T> usingEngine(f: () -> T): T { engineLock.readLock().lock(); try { return f() } finally { engineLock.readLock().unlock() } }
    /** retries quietly until nothing is running (a queued lock would make new checks wait behind a long download) */
    private inline fun <T> swappingEngine(f: () -> T): T {
        val until = System.currentTimeMillis() + 30 * 60_000L
        while (!engineLock.writeLock().tryLock()) {
            if (System.currentTimeMillis() > until) throw java.io.IOException("TIK was busy downloading; it will update later")
            Thread.sleep(1500)
        }
        try { return f() } finally { engineLock.writeLock().unlock() }
    }

    fun update(c: Context): String {
        init(c)
        val app = c.applicationContext
        engine(app).edit().putLong("checked", System.currentTimeMillis()).apply()
        val have = YoutubeDL.getInstance().version(app)
        val tag = try { latestTag() } catch (e: Exception) {
            Log.w("OwoTik", "latest tag", e)
            return try { swappingEngine { YoutubeDL.getInstance().updateYoutubeDL(app) }; "yt-dlp is now ${version(app)}." }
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
            }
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

    /** newest [n] shelf rows whose files still exist (the history file itself is never edited) */
    fun shelfRows(c: Context, n: Int): List<List<String>> {
        val out = ArrayList<List<String>>()
        for (row in history(c).asReversed()) {
            if (BuildConfig.DEBUG && row.getOrNull(4)?.startsWith("demo:") == true) { out += row; if (out.size == n) break; continue }  // test copy screenshots
            val u = savedUri(c, row) ?: continue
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
            if (out.size >= 8) return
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
        val r = YoutubeDLRequest("ytsearch8:" + q.trim().take(120)).apply {
            addOption("--flat-playlist"); addOption("-J"); addOption("--no-warnings"); addOption("--socket-timeout", "20")
        }
        val out = try { usingEngine { YoutubeDL.getInstance().execute(r).out } } catch (e: Exception) { Log.e("OwoTik", "search", e); return null }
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
        val out = try { usingEngine { YoutubeDL.getInstance().execute(r).out } } catch (e: Exception) { Log.e("OwoTik", "playlist", e); return null }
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
        if (fast && isYouTube(url)) addOption("--extractor-args", "youtube:player_client=visionos")
    }
    fun isYouTube(url: String) = Regex("""^https?://([a-z0-9-]+\.)*(youtube\.com|youtu\.be|youtube-nocookie\.com)/""", RegexOption.IGNORE_CASE).containsMatchIn(url)

    // the details a preview fetched, so the download that follows starts at once instead of scanning the link again
    private fun infoFile(c: Context, url: String) = File(c.cacheDir, "info/" + sha256Text(url) + ".json")
    private fun sha256Text(t: String) = java.security.MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun freshInfo(c: Context, url: String): File? = infoFile(c, url).takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < 20 * 60_000L }

    /** "no limit": the best quality the site has */
    const val BEST = 9999
    /** the usual steps for Lower, highest first */
    val STEPS = listOf(2160, 1440, 1080, 720, 480, 360)

    private fun videoFormat(r: YoutubeDLRequest, h: Int) = r.apply {
        // highest resolution allowed first; at that size prefer H.264 + AAC so it plays everywhere.
        // AV1 is skipped when anything else exists: many budget phones can't play it.
        addOption("-f", "bestvideo[height<=$h][vcodec!^=av01]+bestaudio/bestvideo[height<=$h]+bestaudio/best[height<=$h]/best")
        addOption("-S", "res,vcodec:h264,acodec:m4a")
    }

    /** yt-dlp first, always: an added site only goes through OWO's sniffer while yt-dlp says "unsupported",
     *  so the day a yt-dlp update learns the site, TIK quietly goes back to yt-dlp for it. */
    fun probe(c: Context, kind: String, h: Int, page: String): Probe? {
        // OPEN IN TIK: the person just watched this page in TIK's browser and it caught the video: use that
        if (kind != "picture") Sites.cached(page)?.let { return probeOne(c, kind, h, page, it) }
        val first = probeOne(c, kind, h, page, page)
        if (kind != "picture" && first != null && first.err.isNotBlank() && why(first.err, page).first == "unsupported" && Sites.added(c, page)) {
            val media = Sites.sniffNow(c, page, kind)
            if (media != null) return probeOne(c, kind, h, page, media)
        }
        return first
    }

    private fun probeOne(c: Context, kind: String, h: Int, page: String, url: String): Probe? {
        init(c)
        val sniffed = url != page                     // the media OWO's sniffer caught on an added site's page
        fun ask(fast: Boolean): YoutubeDLRequest = base(url, fast).apply { addOption("--no-warnings"); addOption("-j"); addOption("--socket-timeout", "20") }
            .also { r -> if (kind == "video") videoFormat(r, h) else r.addOption("-f", "bestaudio/best") }
        val out = try { usingEngine { YoutubeDL.getInstance().execute(ask(true)).out } } catch (e: Exception) {
            if (isYouTube(url)) try { usingEngine { YoutubeDL.getInstance().execute(ask(false)).out } } catch (e2: Exception) {   // quick door shut: the usual, slower way
                Log.e("OwoTik", "probe", e2); return Probe(null, 0, null, "", "", err = (e2.message ?: e2.javaClass.simpleName).take(600)) }
            else { Log.e("OwoTik", "probe", e); return Probe(null, 0, null, "", "", err = (e.message ?: e.javaClass.simpleName).take(600)) } }
        val line = out.lineSequence().firstOrNull { it.trimStart().startsWith("{") } ?: return null
        val d = try { JSONObject(line) } catch (e: Exception) { return null }
        try { infoFile(c, url).apply { parentFile?.mkdirs(); writeText(line) } } catch (_: Exception) {}
        val dur = num(d, "duration") ?: 0.0
        val parts = d.optJSONArray("requested_formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: listOf(d)
        var tot = 0.0; var ok = true
        for (f in parts) {
            val s = num(f, "filesize") ?: num(f, "filesize_approx") ?: num(f, "tbr")?.takeIf { dur > 0 }?.let { it * 125 * dur } ?: headSize(f)
            if (s != null) tot += s else ok = false
        }
        val id = d.optString("id")
        val ex = (d.optString("extractor_key").ifBlank { d.optString("extractor") }).lowercase()
        return Probe(if (ok && tot > 0) tot.toLong() else null, dur.toInt(), num(d, "height")?.toInt(),
            if (id.isNotBlank() && !sniffed) "$ex:$id" else "",
            (if (sniffed) Sites.titleFor(page) else null) ?: d.optString("title", "?").replace('\n', ' '), d.optString("thumbnail"))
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
                 keepPartial: Boolean = false, progress: (Float, String) -> Unit): List<Saved> {
        downloading.incrementAndGet()
        // ONE TOTAL %: when OWO's mark will be added, the download fills 0-60 % and the mark 60-100 % (never named on screen)
        val split = if (kind == "video" && Mark.on(c)) 60f else 100f
        val total: (Float, String) -> Unit = { p, line -> progress(if (p < 0) p else (p.coerceAtMost(100f) * split / 100f), line) }
        markProgress.set(if (split < 100f) { f -> progress(split + (100f - split) * f.coerceIn(0f, 1f), "") } else null)
        try { return downloadNow(c, kind, h, url, job, keepPartial, total) } finally { downloading.decrementAndGet(); markProgress.remove() }
    }
    /** the mark's share of the total %, for the thread that's downloading */
    private val markProgress = ThreadLocal<((Float) -> Unit)?>()

    private fun downloadNow(c: Context, kind: String, h: Int, url: String, job: String,
                            keepPartial: Boolean, progress: (Float, String) -> Unit): List<Saved> {
        init(c)
        val dir = File(c.cacheDir, "dl/$job").apply { mkdirs() }
        var keep = false
        // ADD A SITE: an added site downloads the media OWO's sniffer caught; the file is named after the page
        val media = if (kind == "picture") url else Sites.cached(url)          // caught by OPEN IN TIK or an added site's sniffer
            ?: if (!Sites.added(c, url)) url else run { probe(c, kind, h, url); Sites.cached(url) ?: url }   // the ball skips the preview: decide here
        val sniffName = if (media == url) null else
            (Sites.titleFor(url) ?: Sites.host(url)).replace(Regex("[%/\\\\:*?\"<>|\\n]"), " ").trim().take(80).ifBlank { Sites.host(url) } + ".%(ext)s"
        val info = if (kind == "picture") null else freshInfo(c, media)
        try {
            if (info != null && kind == "video" && sniffName == null) try {   // the preview's details hold the file links: fetch them now, no yt-dlp start-up
                return direct(c, info, job, dir, progress)
            } catch (e: Failed) { if (e.message == "cancelled") throw e; dir.listFiles()?.forEach { it.deleteRecursively() } }
            catch (e: Exception) { Log.w("OwoTik", "direct", e); dir.listFiles()?.forEach { it.deleteRecursively() } }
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
            if (!keep) info?.delete()
        }
    }

    private fun saveWith(c: Context, kind: String, h: Int, url: String, job: String, dir: File, sniffName: String?,
                         progress: (Float, String) -> Unit, src: () -> YoutubeDLRequest): List<Saved> {
            when (kind) {
                "video" -> run(job, videoFormat(src(), h).apply {
                    addOption("--windows-filenames"); addOption("--merge-output-format", "mp4")
                    addOption("-P", dir.absolutePath); addOption("-o", sniffName ?: "%(uploader,channel&{} - |)s%(title).80s.%(ext)s")   // no uploader: just the title, never "NA - "
                }, progress)
                "audio" -> run(job, src().apply {
                    addOption("--windows-filenames"); addOption("-x"); addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0"); addOption("--embed-metadata"); addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                    addOption("-P", dir.absolutePath); addOption("-o", sniffName ?: "%(title).80s.%(ext)s")
                }, progress)
                "picture" -> {
                    val p = pictureCheck(url)
                    val direct = p.url != null && try { fetch(p.url!!, p.ctype, dir, progress); true }
                        catch (e: Failed) { if (e.message?.startsWith("server said") != true) throw e
                            dir.listFiles()?.forEach { it.delete() }; false }   // site refused the plain fetch: let yt-dlp try
                    if (direct) Unit
                    else if (p.url != null) run(job, base(p.url!!).apply {
                        addOption("--windows-filenames"); addOption("-P", dir.absolutePath); addOption("-o", "%(title).80s.%(ext)s")
                    }, progress)
                    else run(job, base(url).apply {   // last resort: biggest cover/thumbnail picture
                        addOption("--windows-filenames"); addOption("--skip-download"); addOption("--write-thumbnail")
                        addOption("-P", dir.absolutePath); addOption("-o", "%(title).80s.%(ext)s")
                    }, progress)
                }
            }
            val files = dir.listFiles()?.filter { f -> listOf(".part", ".ytdl", ".temp").none { f.name.endsWith(it) } }.orEmpty()
            if (files.isEmpty()) throw Failed("nothing was saved")
            return files.map { publish(c, it, kind) }
    }

    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun cancel(job: String) { stopped += job; YoutubeDL.getInstance().destroyProcessById(job) }

    /** yt-dlp's "cookies" field (name=value; Domain=…; Path=…; …) as a Cookie header: just the name=value pairs */
    private fun cookieHeader(raw: String): String? {
        if (raw.isBlank()) return null
        val attrs = setOf("domain", "path", "expires", "max-age", "secure", "httponly", "samesite")
        return raw.split(';').map { it.trim() }.filter { it.contains('=') && it.substringBefore('=').trim().lowercase() !in attrs }
            .joinToString("; ") { it.substringBefore('=').trim() + "=" + it.substringAfter('=').trim().trim('"') }   // quoted values go out bare, as yt-dlp sends them
            .ifBlank { null }
    }

    /** a video straight from the links in the preview's details (yt-dlp's choice of formats), joined by ffmpeg when
     *  the site sends picture and sound apart. Anything unusual throws, and the caller lets yt-dlp do it instead. */
    private fun direct(c: Context, info: File, job: String, dir: File, progress: (Float, String) -> Unit): List<Saved> {
        stopped -= job
        val d = JSONObject(info.readText())
        val parts = d.optJSONArray("requested_formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: listOf(d)
        if (parts.isEmpty() || parts.size > 2 || parts.any { it.optString("url").isBlank() || it.optString("protocol", "https") !in listOf("https", "http") })
            throw IllegalStateException("not a plain download")
        val sizes = parts.map { (num(it, "filesize") ?: num(it, "filesize_approx"))?.toLong() ?: -1L }
        val total = sizes.takeIf { l -> l.all { it > 0 } }?.sum() ?: -1L
        var got = 0L
        val files = parts.mapIndexed { i, f ->
            val out = File(dir, "part$i." + f.optString("ext", "bin"))
            val size = sizes[i]
            // YouTube crawls a plain whole-file request; in 10 MB pieces (as yt-dlp does) it runs at full speed
            val chunk = if (size > 0) 10L * 1024 * 1024 else Long.MAX_VALUE
            var pos = 0L; var last = 0L
            out.outputStream().use { o ->
                while (size <= 0 || pos < size) {
                    val k = (URL(f.getString("url")).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20000; readTimeout = 30000
                        f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { n -> setRequestProperty(n, h.getString(n)) } }
                        cookieHeader(f.optString("cookies"))?.let { setRequestProperty("Cookie", it) }   // TikTok hands the file only to the visitor it met
                        if (size > 0) setRequestProperty("Range", "bytes=$pos-${minOf(pos + chunk, size) - 1}")
                    }
                    if (k.responseCode !in 200..299) { k.disconnect(); throw IllegalStateException("http ${k.responseCode}") }
                    var n = 0L
                    k.inputStream.use { st ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            if (job in stopped) throw Failed("cancelled")
                            val r = st.read(buf); if (r < 0) break
                            o.write(buf, 0, r); got += r; n += r
                            val now = System.currentTimeMillis()
                            if (now - last > 300) { last = now; progress(if (total > 0) got * 100f / total else 0f, "[download] ${fmtSize(got)}") }
                        }
                    }
                    k.disconnect(); pos += n
                    if (size <= 0 || n == 0L) break        // unknown size: one request was the whole file
                }
            }
            if (size > 0 && pos != size) throw IllegalStateException("short read $pos of $size")
            out
        }
        val who = d.optString("uploader").ifBlank { d.optString("channel") }
        val name = ((if (who.isNotBlank()) "$who - " else "") + d.optString("title", "video").take(80)).replace(Regex("[%/\\\\:*?\"<>|\\n]"), " ").trim().ifBlank { "video" }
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

    private fun run(job: String, r: YoutubeDLRequest, progress: (Float, String) -> Unit) {
        val res = try {
            usingEngine { YoutubeDL.getInstance().execute(r, job) { p, _, line -> progress(p, line) } }
        } catch (e: YoutubeDL.CanceledException) { throw Failed("cancelled")
        } catch (e: Exception) { Log.e("OwoTik", "run", e); throw Failed(e.message?.lines()?.lastOrNull { it.contains("ERROR") } ?: e.message ?: "yt-dlp failed") }
        if (res.exitCode != 0) throw Failed(res.err.lines().lastOrNull { it.contains("ERROR") } ?: "yt-dlp exit ${res.exitCode}")
    }

    private fun fetch(url: String, ctype: String, dir: File, progress: (Float, String) -> Unit) {
        var name = URL(url).path.substringAfterLast('/').substringBefore(':').ifBlank { "picture" }
        if ('.' !in name) name += "." + ctype.removePrefix("image/").substringBefore(';').replace("jpeg", "jpg").ifBlank { "jpg" }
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

    fun publish(c: Context, f0: File, kind: String): Saved {
        val f = if ((MimeTypeMap.getSingleton().getMimeTypeFromExtension(f0.extension.lowercase()) ?: "").startsWith("video/"))
            Mark.apply(c, f0) { markProgress.get()?.invoke(it) } else f0   // OWO's corner mark, quietly
        val ext = f.extension.lowercase()
        val display = tidyName(f.name)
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
        cr.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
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
