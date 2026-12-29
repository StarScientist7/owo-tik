package com.owo.tik

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Runs downloads one after another in the foreground, so leaving the app (or HiOS) doesn't kill them. */
class DownloadService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val jobGroup = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val cancelled: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val pending = AtomicInteger(0)
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_CANCEL) {
            i.getStringExtra("job")?.let { j -> jobGroup[j]?.let { cancelled += it }; Tik.cancel(j) }    // a playlist: the rest stops too
            return START_NOT_STICKY
        }
        val kind = i?.getStringExtra("kind") ?: return START_NOT_STICKY
        val url = i.getStringExtra("url") ?: return START_NOT_STICKY
        val h = i.getIntExtra("h", Tik.BEST)
        val title = i.getStringExtra("title") ?: url
        val key = i.getStringExtra("key") ?: Tik.urlKey(url)
        val group = i.getStringExtra("group").orEmpty()
        val part = i.getLongExtra("to", 0L).takeIf { it > 0 }?.let { Part(i.getLongExtra("from", 0L), it) }
        val job = "j" + System.currentTimeMillis() + "_" + startId
        pending.incrementAndGet()
        startForeground(NOTE_FG, progressNote(this, "Waiting…  $title", -1f, job),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (group.isNotEmpty()) { jobGroup[job] = group; cancelled -= group }
        worker.execute {
            if (group.isNotEmpty() && group in cancelled) {     // the playlist was cancelled while this one waited
                jobGroup -= job
                if (pending.decrementAndGet() == 0) main.post { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                return@execute
            }
            var last = 0L
            val nm = getSystemService(NotificationManager::class.java)
            var failed = false
            try {
                Bus.kind = kind
                Bus.progress(-1f, "", title)
                val saved = Tik.download(this, kind, h, url, job, part = part) { p, line ->
                    val now = System.currentTimeMillis()
                    Bus.progress(p, line, title)
                    if (now - last > 700) { last = now
                        nm.notify(NOTE_FG, progressNote(this, title, p, job)) }
                }
                Bus.saved = saved.firstOrNull { !it.mime.startsWith("image/") || kind == "picture" }
                Tik.labAdd(this, kind, Bus.saved?.uri, waited = false)
                // the bubble only knows the link: the shelf wants the name
                val shown = if (title.startsWith("http")) Bus.saved?.name?.let { Tik.plainName(it) }?.ifBlank { null } ?: title else title
                Tik.addHistory(this, kind, key, shown, Bus.saved?.uri, group)
                if (shown != title) Bus.progress(1f, "", shown)
                done(this, "✅ Saved to ${Tik.folderFor(kind)} · tap to open", shown, Bus.saved)
                Bus.post("✅ SAVED → ${saved.joinToString("\n") { it.name }}")
            } catch (e: Exception) {
                val why = e.message ?: "unknown error"
                android.util.Log.w("OwoTik", "download failed ($kind): $why", e)
                if (why == "cancelled") { done(this, "Cancelled", title); Bus.post("✖ cancelled - partial data was used") }
                else { val (code, plain) = Tik.why(why, url)
                       Bus.fail = Triple(url, code, why.take(600))
                       done(this, "❌ Download failed", plain)
                       Bus.post("❌ FAILED: $plain"); failed = true }
            } finally {
                jobGroup -= job
                if (pending.decrementAndGet() == 0) {
                    main.post { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                    if (failed) Tik.autoUpdate(this, afterFail = true)   // an old yt-dlp is the usual cause
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }

    companion object {
        const val ACTION_CANCEL = "com.owo.tik.CANCEL"
        const val NOTE_FG = 1
        /** starts at a new number every time TIK starts: Android would hand an old note's button, with the old file, to a new note with the same number */
        private val doneId = AtomicInteger(100 + (System.currentTimeMillis() / 1000 % 1_000_000_000).toInt())

        fun start(c: Context, kind: String, h: Int, url: String, title: String, key: String, group: String = "", part: Part? = null) {
            c.startForegroundService(Intent(c, DownloadService::class.java)
                .putExtra("kind", kind).putExtra("h", h).putExtra("url", url)
                .putExtra("title", title).putExtra("key", key).putExtra("group", group)
                .putExtra("from", part?.from ?: 0L).putExtra("to", part?.to ?: 0L))
        }

        fun channel(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel("done", "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
        }

        private fun openApp(c: Context) = PendingIntent.getActivity(c, 0,
            Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        fun progressNote(c: Context, title: String, p: Float, job: String): Notification {
            channel(c)
            val cancel = PendingIntent.getService(c, job.hashCode(),
                Intent(c, DownloadService::class.java).setAction(ACTION_CANCEL).putExtra("job", job),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Builder(c, "dl").setSmallIcon(R.drawable.ic_stat_tik)
                .setContentTitle("OWO TIK ⬇ ${if (p >= 0) "%.0f%%".format(p) else ""}").setContentText(title)
                .setProgress(100, p.coerceAtLeast(0f).toInt(), p < 0).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(openApp(c))
                .addAction(Notification.Action.Builder(null, "CANCEL", cancel).build()).build()
        }

        fun openIntent(s: Tik.Saved) = Intent(Intent.ACTION_VIEW).setDataAndType(s.uri, s.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

        fun done(c: Context, head: String, body: String, open: Tik.Saved? = null) {
            channel(c); val id = doneId.incrementAndGet()
            c.getSystemService(NotificationManager::class.java).notify(id,
                Notification.Builder(c, "done").setSmallIcon(R.drawable.ic_stat_tik).setContentTitle(head)
                    .setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
                    .setContentIntent(open?.let { PendingIntent.getActivity(c, id, openIntent(it), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } ?: openApp(c))
                    .setAutoCancel(true).apply { open?.let { s ->
                        val send = Intent(Intent.ACTION_SEND).setType(s.mime).putExtra(Intent.EXTRA_STREAM, s.uri).putExtra(Intent.EXTRA_TEXT, Spread.caption(c)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        send.clipData = android.content.ClipData.newRawUri(s.name, s.uri)
                        addAction(Notification.Action.Builder(null, "SHARE", PendingIntent.getActivity(c, id, Spread.chooser(c, send, "Share it").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()) } }.build())
        }
    }
}

/** Tiny in-process status line for the open screen. */
object Bus {
    @Volatile var listener: ((String) -> Unit)? = null
    /** the last failed download: link, reason code, raw error (for the "tell STAR" box) */
    @Volatile var fail: Triple<String, String, String>? = null
    /** percent (-1 = starting), speed · ETA text, title */
    @Volatile var onProgress: ((Float, String, String) -> Unit)? = null
    @Volatile var last: String = ""
    @Volatile var active = false
    @Volatile var saved: Tik.Saved? = null
    @Volatile var kind = "video"
    /** preview picture of what's downloading (set by the screen when it knows one) */
    @Volatile var thumb: android.graphics.Bitmap? = null
    @Volatile var lastP = -1f; @Volatile var lastInfo = ""; @Volatile var lastTitle = ""
    private val main = Handler(Looper.getMainLooper())
    private val rx = Regex("""at\s+([\d.]+\s*[KMG]?i?B/s)(?:.*ETA\s+(\S+))?""")   // "1.41MiB/s" (yt-dlp) and "1.2 MB/s" (TIK's own fast way)
    fun post(s: String) { last = s; active = false; main.post { listener?.invoke(s) } }
    /** yt-dlp update news: kept in [last] so a rotated/reopened screen still shows it */
    @Volatile var engine: ((String) -> Unit)? = null
    fun note(s: String) { last = s; main.post { engine?.invoke(s) } }
    fun progress(p: Float, line: String, title: String) {
        if (p < 0) { lastInfo = ""; saved = null }
        val m = rx.find(line)
        val info = buildString {
            if (m != null) { append(m.groupValues[1].replace("MiB", " MB").replace("KiB", " KB"))
                if (m.groupValues[2].isNotBlank()) append(" · ETA ${m.groupValues[2]}") }
            else if ("Merger" in line || "ExtractAudio" in line || "EmbedThumbnail" in line) append("finishing (ffmpeg)…")
        }
        active = true; lastP = p; if (info.isNotBlank()) lastInfo = info; lastTitle = title
        main.post { onProgress?.invoke(p, lastInfo, title) }
    }
}
