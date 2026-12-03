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

    /** yt-dlp breaks every few weeks when TikTok/YouTube change - one tap updates it. */
    fun update(c: Context): String {
        init(c)
        val st = YoutubeDL.getInstance().updateYoutubeDL(c.applicationContext)
        return "${st?.name ?: "DONE"} · now ${version(c)}"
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

    /** returns "date: title" of the last time you got this, or null */
    fun already(c: Context, type: String, key: String): String? =
        history(c).lastOrNull { it[1] == type && it[2] == key }?.let { "${it[0]}${if (it[3].isNotBlank()) ": " + it[3] else ""}" }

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
