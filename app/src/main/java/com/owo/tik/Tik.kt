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

    fun init(c: Context) = synchronized(this) {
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
    private const val AUTO_EVERY = 24 * 3600_000L       // ask GitHub once a day (a tiny request; downloads only if newer)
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
    fun update(c: Context): String {
        init(c)
        val app = c.applicationContext
        engine(app).edit().putLong("checked", System.currentTimeMillis()).apply()
        val have = YoutubeDL.getInstance().version(app)
        val tag = try { latestTag() } catch (e: Exception) {
            Log.w("OwoTik", "latest tag", e)
            return try { YoutubeDL.getInstance().updateYoutubeDL(app); "yt-dlp is now ${version(app)}. Try your link again." }
                   catch (e2: Exception) { throw java.io.IOException(friendly(e)) }
        }
        if (tag == have) return "yt-dlp is already the newest ($tag)."
        val tmp = File(app.cacheDir, "yt-dlp.download")
        try {
            val k = URL("https://github.com/yt-dlp/yt-dlp/releases/download/$tag/yt-dlp").openConnection() as HttpURLConnection
            k.connectTimeout = 15_000; k.readTimeout = 30_000; k.setRequestProperty("User-Agent", UA)
            if (k.responseCode != 200) throw java.io.IOException("GitHub answered ${k.responseCode}")
            k.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            k.disconnect()
            val head = tmp.inputStream().use { val b = ByteArray(2); it.read(b); String(b) }
            if (tmp.length() < 1_000_000 || (head != "#!" && head != "PK")) throw java.io.IOException("the download came out broken, try again")
            // same place and settings the library uses, so YoutubeDL picks it up on the next run
            val dir = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp").apply { mkdirs() }
            val part = File(dir, "yt-dlp.new")
            tmp.copyTo(part, true)
            if (!part.renameTo(File(dir, "yt-dlp"))) throw java.io.IOException("couldn't replace the old yt-dlp")
            // the library's own settings file (youtubedl_common.SharedPrefsHelper): YoutubeDL.version() reads it
            app.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit()
                .putString("dlpVersion", tag).putString("dlpVersionName", "yt-dlp $tag").commit()
        } catch (e: Exception) { Log.w("OwoTik", "update", e); throw java.io.IOException(friendly(e)) }
        finally { tmp.delete() }
        return "yt-dlp updated to $tag. Try your link again."
    }

    /** Starts an update in the background; progress and the answer reach the screen through Bus (survives rotation).
     *  Returns null when started, otherwise why not. */
    fun updateAsync(c: Context, intro: String = ""): String? {
        synchronized(this) {
            if (updating) return "Already updating yt-dlp…"
            if (downloading.get() > 0) return "Let the download finish, then update yt-dlp."
            updating = true
        }
        val app = c.applicationContext
        Bus.note(intro + if (isMetered(app)) "Updating yt-dlp (about 3 MB on mobile data)…" else "Updating yt-dlp…")
        kotlin.concurrent.thread {
            val msg = try { update(app) } catch (e: Exception) { "yt-dlp update failed: ${e.message}" }
            updating = false
            Bus.note(msg)
        }
        return null
    }

    /** days since the yt-dlp release in use (its version is a date, e.g. 2026.11.23); big when built-in/unknown */
    private fun ageDays(v: String?): Long = try {
        val d = java.time.LocalDate.parse(v!!.take(10).replace('.', '-'))
        java.time.temporal.ChronoUnit.DAYS.between(d, java.time.LocalDate.now())
    } catch (e: Exception) { 999 }

    /** Automatic, every app open and after a failed download:
     *  free Wi-Fi -> check daily; mobile data -> only when yt-dlp is old (10+ days) or a download just failed. */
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
                    updateAsync(app, if (afterFail) "Download failed, so I'm updating yt-dlp for you. " else "")
            } catch (e: Exception) { Log.w("OwoTik", "auto update", e) }
        }
    }

    fun isMetered(c: Context) =
        (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    val LINK = Regex("""https?://\S+""")
    fun findLink(s: String?): String? = s?.let { LINK.find(it)?.value?.trimEnd('.', ',', ')', '"', '\'') }

    // ---------- sizes (1024-based, same as wifi-stats / fastfetch) ----------
    fun fmtSize(b: Long) = if (b >= 1L shl 30) "%.2f GB".format(b / 1073741824.0) else "%.1f MB".format(b / 1048576.0)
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

    private fun histFile(c: Context) = File(c.filesDir, "tik-history.tsv")   // date \t type \t key \t title [\t saved uri]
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
            out += if (u.isEmpty() || row.getOrNull(4) == u) row else row.take(4) + u
            if (out.size == n) break
        }
        return out
    }

    fun addHistory(c: Context, type: String, key: String, title: String, uri: android.net.Uri? = null) = synchronized(lock) {
        Love.saved(c)
        if (key.isBlank()) return
        val d = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        histFile(c).appendText("$d\t$type\t$key\t${title.replace('\t', ' ').replace('\n', ' ')}\t${uri ?: ""}\n")
    }

    // ---------- DATA PREVIEW: ask yt-dlp what it WOULD download (nothing is downloaded) ----------
    data class Probe(val bytes: Long?, val dur: Int, val height: Int?, val key: String, val title: String, val thumb: String = "")

    /** small preview picture (cover / video thumbnail), a few dozen KB */
    fun fetchBitmap(url: String): android.graphics.Bitmap? = try {
        val con = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        con.connectTimeout = 8000; con.readTimeout = 8000
        con.setRequestProperty("User-Agent", "Mozilla/5.0")
        con.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
    } catch (e: Exception) { null }

    private fun num(o: JSONObject, k: String): Double? = (o.opt(k) as? Number)?.toDouble()?.takeIf { it > 0 }

    private fun base(url: String) = YoutubeDLRequest(url).apply {
        // a link with &list=... would otherwise download the WHOLE playlist (data!)
        addOption("--no-playlist"); addOption("--playlist-items", "1")
    }

    private fun videoFormat(r: YoutubeDLRequest, h: Int) = r.apply {
        // among the allowed quality, prefer H.264 + AAC so it plays everywhere
        addOption("-f", "bestvideo[height<=$h]+bestaudio/best"); addOption("-S", "res,vcodec:h264,acodec:m4a")
    }

    fun probe(c: Context, kind: String, h: Int, url: String): Probe? {
        init(c)
        val r = base(url).apply { addOption("--no-warnings"); addOption("-j") }
        if (kind == "video") videoFormat(r, h) else r.addOption("-f", "bestaudio/best")
        val out = try { YoutubeDL.getInstance().execute(r).out } catch (e: Exception) { Log.e("OwoTik", "probe", e); return null }
        val d = try { JSONObject(out.lineSequence().first { it.trimStart().startsWith("{") }) } catch (e: Exception) { return null }
        val dur = num(d, "duration") ?: 0.0
        val parts = d.optJSONArray("requested_formats")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: listOf(d)
        var tot = 0.0; var ok = true
        for (f in parts) {
            val s = num(f, "filesize") ?: num(f, "filesize_approx") ?: num(f, "tbr")?.takeIf { dur > 0 }?.let { it * 125 * dur }
            if (s != null) tot += s else ok = false
        }
        val id = d.optString("id")
        val ex = (d.optString("extractor_key").ifBlank { d.optString("extractor") }).lowercase()
        return Probe(if (ok && tot > 0) tot.toLong() else null, dur.toInt(), num(d, "height")?.toInt(),
            if (id.isNotBlank()) "$ex:$id" else "", d.optString("title", "?").replace('\n', ' '), d.optString("thumbnail"))
    }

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
        try { return downloadNow(c, kind, h, url, job, keepPartial, progress) } finally { downloading.decrementAndGet() }
    }

    private fun downloadNow(c: Context, kind: String, h: Int, url: String, job: String,
                            keepPartial: Boolean, progress: (Float, String) -> Unit): List<Saved> {
        init(c)
        val dir = File(c.cacheDir, "dl/$job").apply { mkdirs() }
        var keep = false
        try {
            when (kind) {
                "video" -> run(job, videoFormat(base(url), h).apply {
                    addOption("--windows-filenames"); addOption("--merge-output-format", "mp4")
                    addOption("-P", dir.absolutePath); addOption("-o", "%(uploader)s - %(title).80s.%(ext)s")
                }, progress)
                "audio" -> run(job, base(url).apply {
                    addOption("--windows-filenames"); addOption("-x"); addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0"); addOption("--embed-metadata"); addOption("--embed-thumbnail")
                    addOption("--convert-thumbnails", "jpg")
                    addOption("-P", dir.absolutePath); addOption("-o", "%(title).80s.%(ext)s")
                }, progress)
                "picture" -> {
                    val p = pictureCheck(url)
                    if (p.url != null) fetch(p.url, p.ctype, dir, progress)
                    else run(job, base(url).apply {   // last resort: biggest cover/thumbnail picture
                        addOption("--windows-filenames"); addOption("--skip-download"); addOption("--write-thumbnail")
                        addOption("-P", dir.absolutePath); addOption("-o", "%(title).80s.%(ext)s")
                    }, progress)
                }
            }
            val files = dir.listFiles()?.filter { f -> listOf(".part", ".ytdl", ".temp").none { f.name.endsWith(it) } }.orEmpty()
            if (files.isEmpty()) throw Failed("nothing was saved")
            return files.map { publish(c, it, kind) }
        } catch (e: Failed) {
            keep = keepPartial && e.message == "cancelled"
            throw e
        } finally {
            if (!keep) dir.deleteRecursively()
        }
    }

    fun cancel(job: String) { YoutubeDL.getInstance().destroyProcessById(job) }

    private fun run(job: String, r: YoutubeDLRequest, progress: (Float, String) -> Unit) {
        val res = try {
            YoutubeDL.getInstance().execute(r, job) { p, _, line -> progress(p, line) }
        } catch (e: YoutubeDL.CanceledException) { throw Failed("cancelled")
        } catch (e: Exception) { Log.e("OwoTik", "run", e); throw Failed(e.message?.lines()?.lastOrNull { it.contains("ERROR") } ?: e.message ?: "yt-dlp failed") }
        if (res.exitCode != 0) throw Failed(res.err.lines().lastOrNull { it.contains("ERROR") } ?: "yt-dlp exit ${res.exitCode}")
    }

    private fun fetch(url: String, ctype: String, dir: File, progress: (Float, String) -> Unit) {
        var name = URL(url).path.substringAfterLast('/').substringBefore(':').ifBlank { "picture" }
        if ('.' !in name) name += "." + ctype.removePrefix("image/").substringBefore(';').replace("jpeg", "jpg").ifBlank { "jpg" }
        val k = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000; setRequestProperty("User-Agent", UA)
        }
        if (k.responseCode !in 200..299) throw Failed("server said ${k.responseCode}")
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
        val i = name.indexOf(" - "); if (i <= 0) return name
        val who = name.substring(0, i).trim(); val rest = name.substring(i + 3)
        return if (rest.trimStart().startsWith(who, ignoreCase = true)) rest.trimStart() else name
    }

    private fun publish(c: Context, f: File, kind: String): Saved {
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
    fun enqueue(c: Context, kind: String, url: String) = synchronized(lock) { queueFile(c).appendText("$kind\t$url\n") }
    fun dequeue(c: Context, kind: String, url: String) = synchronized(lock) {
        val rest = queue(c).toMutableList(); rest.remove(kind to url)
        queueFile(c).writeText(rest.joinToString("") { "${it.first}\t${it.second}\n" })
    }
}
