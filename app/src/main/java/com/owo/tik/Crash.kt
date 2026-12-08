package com.owo.tik

import android.app.Application
import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Starts before anything else in the app, so a crash anywhere (screen, alarm, service) is caught. */
class OwoApp : Application() {
    override fun onCreate() { super.onCreate(); Crash.install(this) }
}

/**
 * Crash notes. When the app crashes, a short note (what broke and where in OWO's code) is kept on the phone
 * and sent with Love's anonymous channel next time there's internet. Links, numbers and file paths are
 * blanked out first, so nothing personal ever leaves the phone.
 */
object Crash {
    private const val MAX = 5
    private fun file(c: Context) = File(c.filesDir, "crash-notes.json")
    @Synchronized fun <T> notes(c: Context, f: (JSONArray) -> T): T {
        val fl = file(c)
        val a = try { JSONArray(fl.readText()) } catch (_: Exception) { JSONArray() }
        val r = f(a)
        val tmp = File(c.filesDir, "crash-notes.json.tmp"); tmp.writeText(a.toString()); tmp.renameTo(fl)
        return r
    }
    fun pending(c: Context): Int = try { if (!file(c).exists()) 0 else notes(c) { a -> (0 until a.length()).count { !a.getJSONObject(it).optBoolean("sent") } } } catch (_: Exception) { 0 }

    fun install(app: Application) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { save(app, t, e) } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
        if (pending(app) > 0) Love.schedule(app)
    }

    /** blank out anything that could be personal: links, long numbers, file paths, emails */
    fun scrub(s: String?): String = (s ?: "")
        .replace(Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://\S+"""), "<link>")
        .replace(Regex("""[\w.+-]+@[\w-]+\.[\w.]+"""), "<email>")
        .replace(Regex("""(/storage|/sdcard|/data|content:)\S*"""), "<file>")
        .replace(Regex("""\+?\d[\d \-]{5,}\d"""), "<number>")

    private fun save(c: Context, t: Thread, e: Throwable) {
        var root = e; while (root.cause != null && root.cause !== root) root = root.cause!!
        val frames = (e.stackTrace.toList() + (if (root !== e) root.stackTrace.toList() else emptyList()))
        val ours = frames.firstOrNull { it.className.startsWith("com.owo.") }
        val stack = buildString {
            append(e.javaClass.name).append(": ").append(scrub(e.message).take(160)).append('\n')
            e.stackTrace.take(14).forEach { append("  at ").append(it.toString()).append('\n') }
            if (root !== e) {
                append("caused by ").append(root.javaClass.name).append(": ").append(scrub(root.message).take(160)).append('\n')
                root.stackTrace.take(10).forEach { append("  at ").append(it.toString()).append('\n') }
            }
        }.take(3000)
        val note = JSONObject().put("at", System.currentTimeMillis())
            .put("e", (root.javaClass.simpleName + ": " + scrub(root.message)).take(300))
            .put("w", (ours?.let { "${it.className.removePrefix("com.owo.")}.${it.methodName}:${it.lineNumber}" } ?: t.name).take(200))
            .put("s", stack).put("v", Updater.current(c).take(20)).put("seen", false)
        notes(c) { a -> a.put(note); while (a.length() > MAX) a.remove(0) }
    }

    /** the app crashed last time and the user hasn't been told yet (shown once) */
    fun unseen(c: Context): Boolean = try {
        if (!file(c).exists()) false else notes(c) { a ->
            var any = false
            for (i in 0 until a.length()) { val n = a.getJSONObject(i); if (!n.optBoolean("seen")) { any = true; n.put("seen", true) } }
            any
        }
    } catch (_: Exception) { false }
}
