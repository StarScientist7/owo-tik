package com.owo.tik

import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.math.ceil

/** a piece of a video or song, in milliseconds */
data class Part(val from: Long, val to: Long) {
    val secs get() = (to - from) / 1000.0
    /** "1:20–2:05", for people */
    val said get() = Tik.fmtTime((from / 1000).toInt()) + "–" + Tik.fmtTime((to / 1000).toInt())
    /** the same for a file name, where ":" isn't allowed */
    val filed get() = " (" + said.replace(':', '.').replace('–', '-') + ")"
    /** so a piece is never taken for the whole thing on the shelf */
    val key get() = "#$from-$to"
}

/**
 * JUST A PART: cuts exactly where they asked, without re-making the whole piece.
 * A video can only be copied from a key frame, and those sit up to 5 seconds apart. So the bit from the asked start up to the
 * next key frame is made fresh, everything after it is copied untouched, and the two are joined (rehearsed frame by frame, 2026-12-28).
 * [v] and [a] are files, or a Door to a file that is still on the internet: then only the piece's own bytes travel.
 */
object Cut {
    private const val TICKS = 90000
    private fun s(x: Double) = "%.6f".format(java.util.Locale.US, x)

    /** picture [v] + sound [a] (the same source is fine) -> [out].mp4; false = it couldn't be cut */
    fun video(v: String, a: String, p: Part, dir: File, out: File, stop: () -> Boolean, progress: (Float) -> Unit = {}): Boolean {
        val at = p.from / 1000.0; val len = p.secs
        val raw = File(dir, "cut-v.mp4"); val snd = File(dir, "cut-a.mp4")
        var okV = false; var okA = false
        val jobs = listOf(
            kotlin.concurrent.thread { okV = run(stop, "-ss", s(at), "-t", s(len), "-i", v, "-map", "0:v:0", "-c", "copy", "-video_track_timescale", "$TICKS", raw.path) },
            kotlin.concurrent.thread { okA = sound(a, at, len, snd, stop) })
        val f0 = System.currentTimeMillis(); jobs.forEach { it.join() }; Log.i("OwoTik", "cut: fetched in ${System.currentTimeMillis() - f0} ms")
        progress(0.6f)
        if (!okV || stop()) return false
        if (!okA && a != v) return false                                  // the sound was there, so don't save a silent video
        val m = look(raw, stop) ?: return false
        val t0 = System.currentTimeMillis()
        val pic: File; val bits = raw.length() * 8 / (len + m.early.coerceAtLeast(0.0)).coerceAtLeast(0.5)
        if (!m.h264 && m.pixels > 1920L * 1088) {
            // 4K in another format would take minutes to make afresh: keep it untouched and start at the key frame, a moment early
            pic = File(dir, "cut-e.mp4")
            if (!run(stop, "-ignore_editlist", "1", "-i", raw.path, "-map", "0:v:0", "-c", "copy", "-avoid_negative_ts", "make_zero", "-video_track_timescale", "$TICKS", pic.path)) return false
            if (okA && m.early > 0.01) okA = sound(a, (at - m.early).coerceAtLeast(0.0), len + m.early, snd, stop)
            Log.i("OwoTik", "cut: kept whole, starts ${s(m.early)} s early")
        } else if (m.key == null || !m.h264 || turned(raw)) {
            pic = File(dir, "cut-w.mp4")
            if (!fresh(raw, null, pic, bits * if (m.h264) 1.5 else 2.0, stop)) return false
            Log.i("OwoTik", "cut: made afresh")
        } else {
            val list = StringBuilder("ffconcat version 1.0\n")
            if (m.key > 0.002) {
                if (!fresh(raw, m.key - 0.002, File(dir, "cut-1.mp4"), bits * 1.5, stop)) return false
                list.append("file cut-1.mp4\nduration ${s(m.key)}\n")
            }
            if (!run(stop, "-ss", s(m.key + 0.000001), "-i", raw.path, "-map", "0:v:0", "-c", "copy", "-bsf:v", "h264_mp4toannexb,dump_extra=freq=keyframe",
                    "-video_track_timescale", "$TICKS", File(dir, "cut-2.mp4").path)) return false
            list.append("file cut-2.mp4\n")
            val l = File(dir, "cut.txt").apply { writeText(list.toString()) }
            pic = File(dir, "cut-j.mp4")
            if (!run(stop, "-f", "concat", "-safe", "0", "-i", l.path, "-map", "0:v:0", "-c", "copy", "-video_track_timescale", "$TICKS", pic.path)) return false
        }
        progress(0.9f)
        val ok = if (okA) run(stop, "-i", pic.path, "-i", snd.path, "-map", "0:v:0", "-map", "1:a:0", "-c", "copy", "-movflags", "+faststart", out.path)
            else run(stop, "-i", pic.path, "-c", "copy", "-movflags", "+faststart", out.path)
        Log.i("OwoTik", "cut ${p.said}: key at ${m.key}, h264 ${m.h264}, sound $okA, ${System.currentTimeMillis() - t0} ms, ok $ok")
        dir.listFiles { f -> f.name.startsWith("cut-") || f.name == "cut.txt" }?.forEach { if (it != out) it.delete() }
        return ok && out.length() > 1024
    }

    /** the piece of a sound as it is; steps are 20-odd ms long */
    fun sound(a: String, at: Double, len: Double, out: File, stop: () -> Boolean) =
        run(stop, "-ss", s(at), "-t", s(len), "-i", a, "-map", "0:a:0", "-vn", "-c", "copy", out.path) && out.length() > 256

    /** straight to MP3, starting on the exact spot: some sound files can only be COPIED from a point up to 5 s earlier (phone test, 2026-12-28) */
    fun song(a: String, p: Part, out: File, stop: () -> Boolean) =
        run(stop, "-ss", s(p.from / 1000.0), "-t", s(p.secs), "-i", a, "-map", "0:a:0", "-vn", "-map_metadata", "-1", "-c:a", "libmp3lame", "-q:a", "0", out.path) && out.length() > 2048

    /** a finished MP3, cut with its cover and tags kept */
    fun mp3(f: File, p: Part, out: File, stop: () -> Boolean) =
        run(stop, "-ss", s(p.from / 1000.0), "-t", s(p.secs), "-i", f.path, "-map", "0", "-c", "copy", "-id3v2_version", "3", out.path) && out.length() > 256

    /** sized from the original: free of a limit, a 1.5 MB TikTok came out at 10.6 MB (phone test, 2026-12-28). [rate] = the original's bits a second */
    private fun fresh(raw: File, len: Double?, out: File, rate: Double, stop: () -> Boolean): Boolean { val k = (rate / 1000).toInt().coerceIn(1200, 40_000)
        return run(stop, *(if (len != null) arrayOf("-t", s(len)) else emptyArray<String>()), "-i", raw.path, "-map", "0:v:0", "-an",
        "-c:v", "libx264", "-preset", "superfast", "-b:v", "${k}k", "-maxrate", "${k * 3 / 2}k", "-bufsize", "${k * 2}k", "-pix_fmt", "yuv420p", "-enc_time_base", "1:$TICKS", "-fps_mode", "passthrough",
        "-bsf:v", "h264_mp4toannexb,dump_extra=freq=keyframe", "-video_track_timescale", "$TICKS", out.path) }

    /** key = seconds from the asked start to the first clean key frame (null = none); early = how long before the start the copy begins */
    private class Seen(val h264: Boolean, val pixels: Long, val key: Double?, val early: Double)
    private fun look(raw: File, stop: () -> Boolean): Seen? {
        val pr = Tik.ffmpeg("-i", raw.path, "-map", "0:v:0", "-c", "copy", "-f", "framecrc", "-").redirectErrorStream(false).redirectError(File("/dev/null")).start()
        var h264 = false; var pixels = 0L; var tb = TICKS.toDouble(); var first: Long? = null; var key: Long? = null; var open = false; var n = 0
        pr.inputStream.bufferedReader().forEachLine { l ->
            if (stop()) { pr.destroy(); return@forEachLine }
            if (l.startsWith("#")) {
                val w = l.substringAfter(": ", "")
                if (l.startsWith("#tb")) w.split('/').let { tb = it[1].toDouble() / it[0].toDouble() }
                if (l.startsWith("#codec_id")) h264 = w.trim() == "h264"
                if (l.startsWith("#dimensions")) w.trim().split('x').let { pixels = it[0].toLong() * it[1].toLong() }
                return@forEachLine
            }
            val c = l.split(',').map { it.trim() }; if (c.size < 6) return@forEachLine
            val pts = c[2].toLongOrNull() ?: return@forEachLine; n++
            val flags = c.firstOrNull { it.startsWith("F=0x") }?.drop(4)?.toLongOrNull(16)
            if (first == null) first = pts
            if (key == null) { if ((flags == null || flags and 1L == 1L) && pts >= -tb * 0.0005) key = pts }
            else if (pts < key!!) open = true                              // frames that lean on what came before: not a clean start
        }
        if (pr.waitFor() != 0 || n == 0) return null
        return Seen(h264, pixels, key?.takeIf { !open }?.let { ceil(it.coerceAtLeast(0) * 1e6 / tb) / 1e6 }, (-(first ?: 0L) / tb).coerceAtLeast(0.0))
    }
    /** a "turn me" tag: a joined file can't carry two kinds, so such a video is made afresh, upright */
    private fun turned(f: File) = try { val r = MediaMetadataRetriever(); r.setDataSource(f.path)
        val t = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0; r.release(); t != 0 } catch (_: Exception) { false }

    fun run(stop: () -> Boolean, vararg a: String): Boolean {
        val pr = Tik.ffmpeg("-nostdin", *a).start()
        val watch = kotlin.concurrent.thread { try { while (!pr.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (stop()) pr.destroy() } catch (_: InterruptedException) {} }
        val said = try { pr.inputStream.bufferedReader().readText() } catch (_: java.io.IOException) { "" } finally { watch.join(2000) }
        return (pr.waitFor() == 0).also { if (!it && !stop()) Log.w("OwoTik", "cut: ffmpeg ${pr.exitValue()}: ${said.takeLast(400)}") }
    }

    /**
     * A door on this phone only (127.0.0.1, with a secret in its address) to one file on the internet. ffmpeg jumps around in it and
     * TIK fetches just those bytes, half a MB at a time, with the site's own headers.
     */
    class Door(private val size: Long, private val stop: () -> Boolean, private val got: (Int) -> Unit, private val net: () -> Boolean, private val ask: (String) -> HttpURLConnection) : Closeable {
        private val srv = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val word = java.math.BigInteger(100, java.security.SecureRandom()).toString(36)
        val url = "http://127.0.0.1:${srv.localPort}/$word"
        /** what the site said when it refused (403 = a dead link) */
        @Volatile var refused = 0
        init { kotlin.concurrent.thread(name = "owo-door") { while (!srv.isClosed) { val c = try { srv.accept() } catch (_: Exception) { break }
            kotlin.concurrent.thread { try { c.use { serve(it) } } catch (_: java.io.IOException) {} catch (e: Exception) { Log.w("OwoTik", "door", e) } } } } }

        private fun serve(c: Socket) {
            c.soTimeout = 15_000
            c.sendBufferSize = 16 * 1024      // or the phone buys far ahead of what ffmpeg reads: 5.2 MB for a 0.45 MB piece (measured 2026-12-28)
            val r = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            if (r.readLine()?.split(' ')?.getOrNull(1) != "/$word") return
            var from = 0L; var to = size - 1; var ranged = false
            while (true) { val l = r.readLine() ?: return; if (l.isEmpty()) break
                if (l.startsWith("Range:", true)) Regex("""bytes=(\d+)-(\d*)""").find(l)?.let { ranged = true; from = it.groupValues[1].toLong(); it.groupValues[2].toLongOrNull()?.let { e -> to = minOf(to, e) } } }
            val o = c.getOutputStream()
            fun head(t: String) = o.write((t.replace("\n", "\r\n") + "\r\n\r\n").toByteArray())
            if (from > to) { head("HTTP/1.1 416 Range Not Satisfiable\nContent-Range: bytes */$size\nContent-Length: 0\nConnection: close"); return }
            var step = 128L shl 10                                           // ffmpeg often only looks at the start of a file, then jumps: small first, bigger once it settles
            var k = open(from, to, step) ?: return                                 // refused before a byte went out: ffmpeg sees a closed door
            head("HTTP/1.1 ${if (ranged) "206 Partial Content" else "200 OK"}\nContent-Type: application/octet-stream\nAccept-Ranges: bytes\nContent-Length: ${to - from + 1}" +
                (if (ranged) "\nContent-Range: bytes $from-$to/$size" else "") + "\nConnection: close")
            val buf = ByteArray(32 * 1024); var pos = from; var bad = 0
            while (true) {
                val was = pos; var lost = false
                k.inputStream.use { st -> while (true) { if (stop()) return; val n = try { st.read(buf) } catch (_: java.io.IOException) { lost = true; -1 }; if (n < 0) break; got(n); sum.addAndGet(n.toLong()); o.write(buf, 0, n); pos += n } }
                if (pos > to) return
                // the Wi-Fi went half way: ffmpeg just waits at the door, and the piece carries on from the same byte
                if (lost) { bad = if (pos > was) 0 else bad + 1; if (bad > 4) return; net() } else if (pos == was) return
                step = 512L shl 10; k = open(pos, to, step) ?: return
            }
        }
        private fun open(at: Long, to: Long, step: Long): HttpURLConnection? { var tries = 0
            while (true) try { knocks.incrementAndGet(); val k = ask("bytes=$at-${minOf(at + step, to + 1) - 1}")
                if (k.responseCode == 206 || (k.responseCode == 200 && at == 0L)) return k
                refused = k.responseCode; k.disconnect(); return null
            } catch (e: java.io.IOException) { if (stop()) throw e; if (net()) tries = 0 else if (++tries > 4) throw e; Thread.sleep(400L * (tries + 1)) } }
        private val sum = java.util.concurrent.atomic.AtomicLong(); private val knocks = java.util.concurrent.atomic.AtomicInteger()
        override fun close() { Log.i("OwoTik", "door: ${sum.get() / 1024} KB of ${size / 1024} in $knocks pieces"); try { srv.close() } catch (_: Exception) {} }
    }
}
