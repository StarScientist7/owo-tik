package com.owo.tik

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** TEST COPY ONLY (src/debug): marks cache/<file> both ways, no screen needed. Only adb can start it. */
class BenchService : Service() {
    private val busy = java.util.concurrent.atomic.AtomicInteger(0)
    override fun onBind(i: Intent?) = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("bench", "Tests", NotificationManager.IMPORTANCE_MIN))
        startForeground(77, Notification.Builder(this, "bench").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("OWO TIK test").build())
        val file = i?.getStringExtra("file") ?: return START_NOT_STICKY.also { stopSelf() }
        val ways = (i.getStringExtra("ways") ?: "ends").split(",")
        busy.incrementAndGet()
        thread {
            try {
                Tik.init(this)
                for (w in ways) {
                    if (w == "skip") { skip(File(cacheDir, "m-ends-$file"), File(cacheDir, file)); continue }
                    Mark.ENDS = w != "full"; Mark.tight = w == "tight"; Mark.refuse.set(if (w == "refused") 1 else 0)
                    val m = File(cacheDir, "m-$w-$file"); File(cacheDir, file).copyTo(m, true)
                    val t = System.currentTimeMillis(); Mark.apply(this, m)
                    Log.i("OwoTik", "bench $w $file ${System.currentTimeMillis() - t} ms ${m.length() / 1024} KB")
                }
            } catch (e: Throwable) { Log.w("OwoTik", "bench", e) }
            Log.i("OwoTik", "bench finished"); if (busy.decrementAndGet() == 0) stopSelf()
        }
        return START_NOT_STICKY
    }

    /** plays both files on the phone's own video chip, skipping back and forth with one decoder, and compares the pictures (lower part, away from the mark) */
    private fun skip(a: File, b: File) {
        val spots = longArrayOf(0, 6_000, 100_000, 203_000, 26_030, 205_000, 143_180, 3_000, 196_260, 6_900, 52_060, 206_000, 65_080, 1_000, 130_160)
        val x = frames(a, spots); val y = frames(b, spots, true)
        spots.forEachIndexed { n, at ->
            val same = x[n].keys.intersect(y[n].keys)
            val d = same.map { k -> val p = x[n][k]!!; val q = y[n][k]!!; p.indices.sumOf { kotlin.math.abs(p[it] - q[it]) }.toDouble() / p.size }
            Log.i("OwoTik", "skip to $at: ${x[n].size}/${y[n].size} pictures, ${same.size} matched, worst difference %.2f of 255".format(d.maxOrNull() ?: -1.0))
        }
    }
    private fun frames(f: File, spots: LongArray, wide: Boolean = false): List<Map<Long, IntArray>> {
        val e = android.media.MediaExtractor(); e.setDataSource(f.absolutePath)
        val t = (0 until e.trackCount).first { e.getTrackFormat(it).getString("mime")!!.startsWith("video/") }; e.selectTrack(t)
        val c = android.media.MediaCodec.createDecoderByType(e.getTrackFormat(t).getString("mime")!!)
        c.configure(e.getTrackFormat(t).apply { setInteger("color-format", 0x7F420888) }, null, null, 0); c.start()
        val bi = android.media.MediaCodec.BufferInfo()
        val out = spots.map { ms ->
            c.flush(); e.seekTo(ms * 1000, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC); if (wide && (ms < 6_882 || ms > 203_828)) e.seekTo(if (ms < 6_882) 0 else 203_829_000, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val most = if (wide) 230 else 40
            val got = HashMap<Long, IntArray>(); val stop = System.currentTimeMillis() + if (wide) 9000 else 3000; var seen = 0; var fed = 0
            while (seen < most && System.currentTimeMillis() < stop) {
                if (fed < most + 20) { val n = c.dequeueInputBuffer(2000); if (n >= 0) { val z = e.readSampleData(c.getInputBuffer(n)!!, 0); if (z < 0) { c.queueInputBuffer(n, 0, 0, 0, 4); fed = 99 } else { c.queueInputBuffer(n, 0, z, e.sampleTime, 0); e.advance(); fed++ } } }
                val o = c.dequeueOutputBuffer(bi, 2000)
                if (o >= 0) {
                    if (wide || seen % 5 == 0) c.getOutputImage(o)?.let { im ->
                        val pl = im.planes[0]; val w = im.cropRect.width(); val h = im.cropRect.height(); val v = ArrayList<Int>()
                        for (r in h / 3 until h step 24) for (q in 0 until w step 24) v.add(pl.buffer.get(r * pl.rowStride + q * pl.pixelStride).toInt() and 255)
                        got[(bi.presentationTimeUs + 500) / 1000] = v.toIntArray() }
                    seen++; c.releaseOutputBuffer(o, false)
                    if (bi.flags and 4 != 0) break
                }
            }
            got
        }
        c.stop(); c.release(); e.release(); return out
    }
}
