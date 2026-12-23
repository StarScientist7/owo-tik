package com.owo.tik

import android.content.Context
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.Writer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

/**
 * FAST ENGINE (2026-12-23). yt-dlp comes as a zip of plain source, which the phone compiled again on EVERY run
 * (3.6-6.5 s on a TECNO KL5 before the first byte moved). Two cures:
 *  1. unpacked once per version, so Python keeps its compiled copy (start ~1 s);
 *  2. one engine kept warm while TIK is open (~45 MB), so a check costs only the network.
 * Anything wrong here -> the library's own way, as before.
 */
object Engine {
    private fun field(n: String): Any? = YoutubeDL::class.java.getDeclaredField(n).apply { isAccessible = true }.get(YoutubeDL)
    private fun home(c: Context) = File(c.noBackupFilesDir, "youtubedl-android")
    private fun zip(c: Context) = File(home(c), "yt-dlp/yt-dlp")
    @Volatile private var dir: File? = null

    private fun builder(vararg cmd: String) = ProcessBuilder(*cmd).apply {
        environment().let { e ->
            e["LD_LIBRARY_PATH"] = field("ENV_LD_LIBRARY_PATH") as String; e["SSL_CERT_FILE"] = field("ENV_SSL_CERT_FILE") as String
            e["PYTHONHOME"] = field("ENV_PYTHONHOME") as String; e["HOME"] = field("ENV_PYTHONHOME") as String
            e["TMPDIR"] = field("TMPDIR") as String; e["PATH"] = (System.getenv("PATH") ?: "") + ":" + (field("binDir") as File).absolutePath
            e["YTDLP_NO_PLUGINS"] = "1"
        }
    }

    /** unpack this version once and point the library at it. Call with the engine initialised and not running. */
    @Synchronized fun unpack(c: Context) {
        try {
            val z = zip(c); if (!z.exists()) return
            val name = "fast-${z.length()}-${z.lastModified() / 1000}"
            val d = File(home(c), name)
            if (!File(d, "ok").exists()) {
                val part = File(home(c), "$name.part").apply { deleteRecursively() }
                val p = builder((field("pythonPath") as File).absolutePath, "-c",
                    "import sys,zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])", z.absolutePath, part.absolutePath).redirectErrorStream(true).start()
                val msg = p.inputStream.bufferedReader().readText()
                if (p.waitFor() != 0 || !File(part, "__main__.py").exists()) { part.deleteRecursively(); throw java.io.IOException("unpack: ${msg.takeLast(300)}") }
                File(part, "ok").writeText("1"); d.deleteRecursively()
                if (!part.renameTo(d)) throw java.io.IOException("unpack: rename")
            }
            YoutubeDL::class.java.getDeclaredField("ytdlpPath").apply { isAccessible = true }.set(YoutubeDL, d)
            dir = d
            home(c).listFiles()?.filter { it.name.startsWith("fast-") && it != d }?.forEach { it.deleteRecursively() }     // older versions
        } catch (e: Throwable) { Log.w("OwoTik", "fast engine off, using the plain one", e); dir = null }
    }

    // ---------------------------------------------------------------- the warm one
    private class Warm(val p: Process, val from: File) { val w: Writer = p.outputStream.bufferedWriter(); val r: BufferedReader = p.inputStream.bufferedReader(); @Volatile var ready = false }
    private var warm: Warm? = null
    private val turn = ReentrantLock(true)          // one question at a time
    @Volatile private var now: String? = null       // the job being answered
    @Volatile private var wanted = false            // TIK is on screen
    private var seq = 0
    private val gone = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    /** TIK came on screen: have an engine ready before anything is tapped. No internet used. */
    fun warmUp(c: Context) {
        wanted = true
        val app = c.applicationContext
        thread(name = "owo-warm") { try { Tik.init(app); turn.lock(); try { up(app) } finally { turn.unlock() } } catch (e: Throwable) { Log.w("OwoTik", "warm up", e) } }
    }
    /** TIK left the screen: give the memory back after a minute and a half (switching apps to copy a link keeps it warm) */
    fun rest() {
        wanted = false
        thread(name = "owo-rest") { Thread.sleep(90_000); if (!wanted && turn.tryLock()) try { if (!wanted) stop() } finally { turn.unlock() } }
    }
    /** a new yt-dlp version is in place, or memory is short */
    fun stop() { warm?.let { try { it.p.destroy() } catch (_: Exception) {} }; warm = null }

    private fun up(c: Context): Warm? {
        val d = dir ?: return null
        warm?.let { if (it.p.isAlive && it.from == d) return it; stop() }
        val py = File(d, "owo_engine.py")
        c.assets.open("owo_engine.py").use { i -> py.outputStream().use { i.copyTo(it) } }
        val b = builder((field("pythonPath") as File).absolutePath, "-u", py.absolutePath, d.absolutePath)
        b.redirectError(File("/dev/null"))
        val x = Warm(b.start(), d); warm = x
        val hello = x.r.readLine()
        if (hello == null || !hello.contains("\"ready\"")) { stop(); return null }
        x.ready = true
        return x
    }

    /** runs a question that only prints an answer (-j / -J). Same result and errors as the library's own execute(). */
    fun ask(c: Context, r: YoutubeDLRequest, job: String? = null): String {
        if (dir != null && (wanted || warm != null) && turn.tryLock(20, java.util.concurrent.TimeUnit.SECONDS)) try {
            if (job != null && gone.remove(job)) throw YoutubeDL.CanceledException()
            val x = up(c)
            if (x != null) {
                now = job; val t0 = System.currentTimeMillis()
                val args = JSONArray(listOf("--ignore-config", "--no-cache-dir", "--js-runtimes", "quickjs:" + (field("quickJsPath") as File).absolutePath,
                    "--ffmpeg-location", (field("ffmpegPath") as File).absolutePath) + r.buildCommand())
                val id = ++seq
                val guard = thread(name = "owo-guard") { try { Thread.sleep(150_000); x.p.destroy() } catch (_: InterruptedException) {} }    // never stuck forever
                val line = try { x.w.write(JSONObject().put("id", id).put("args", args).toString() + "\n"); x.w.flush(); x.r.readLine() }
                    catch (e: java.io.IOException) { null } finally { guard.interrupt(); now = null }
                if (job != null && gone.remove(job)) { stop(); throw YoutubeDL.CanceledException() }
                val a = line?.let { try { JSONObject(it) } catch (_: Exception) { null } }
                if (a != null && a.optInt("id") == id) {
                    Log.i("OwoTik", "warm engine: ${System.currentTimeMillis() - t0} ms, code ${a.optInt("code")}, ${line.length / 1024} KB")
                    if (a.optInt("code") != 0) throw com.yausername.youtubedl_android.YoutubeDLException(a.optString("err").ifBlank { "yt-dlp failed" })
                    return a.optString("out")
                }
                stop()                               // it died: the plain way below
            }
        } finally { turn.unlock() }
        return YoutubeDL.getInstance().execute(r, job).out
    }

    fun cancel(job: String) { if (now == job) { gone += job; warm?.p?.destroy() } }
}
