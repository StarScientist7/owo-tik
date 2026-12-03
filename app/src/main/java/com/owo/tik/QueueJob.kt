package com.owo.tik

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Queued links: Android runs this only on UNMETERED Wi-Fi (never mobile data or a phone hotspot). */
class QueueJob : JobService() {
    @Volatile private var job: String? = null
    @Volatile private var stopped = false

    override fun onStartJob(p: JobParameters): Boolean {
        stopped = false
        Thread {
            for ((kind, url) in Tik.queue(this)) {
                if (stopped) return@Thread
                val tries = if (kind == "auto") listOf("video", "audio", "picture") else listOf(kind)
                var ok = false; var why = ""
                for (k in tries) {
                    if (stopped) return@Thread
                    val id = "q" + Tik.urlKey(url).hashCode().toUInt()
                    job = id
                    try {
                        val probe = if (k == "picture") null else Tik.probe(this, k, 1080, url)
                        val s = Tik.download(this, k, 1080, url, id, keepPartial = true) { _, _ -> }.firstOrNull()
                        Tik.labAdd(this, k, s?.uri, waited = true)
                        Tik.addHistory(this, k, probe?.key?.ifBlank { null } ?: Tik.urlKey(url), probe?.title ?: url, s?.uri)
                        DownloadService.done(this, "✅ Queued $k saved to ${Tik.folderFor(k)}", probe?.title ?: url, s)
                        ok = true; break
                    } catch (e: Exception) { why = e.message ?: "error"; if (stopped) return@Thread }
                }
                if (!ok) DownloadService.done(this, "❌ Queued download failed", "$url\n$why\nTry UPDATE yt-dlp, then queue it again")
                Tik.dequeue(this, kind, url)
            }
            jobFinished(p, false)
        }.start()
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean {   // Wi-Fi left / time limit: try again later
        stopped = true; job?.let { Tik.cancel(it) }
        return true
    }

    companion object {
        fun schedule(c: Context) {
            c.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(77, ComponentName(c, QueueJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setPersisted(true).build())
        }
    }
}
