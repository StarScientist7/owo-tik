package com.owo.tik

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import com.yausername.youtubedl_android.YoutubeDL
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * OWO's mark on saved videos: a white OWO face in the top-right corner. At the start "OWO TIK" slides out of it,
 * holds ~2 s and slides back in; then the face stays, see-through, to the end. No sound, nothing shown while it's added.
 * Anything goes wrong -> the original video is kept as it was. The switch (i menu) only unlocks at the Silver Pin (5 friends).
 */
object Mark {
    const val FRIENDS_TO_UNLOCK = 5
    private const val FPS = 30; private const val SECS = 3.2f
    private const val DIM = 0.5f; private const val FULL = 0.92f
    // without the phone's video chip: x264 superfast does ~0.31 s of work per second of 480x864 video on a TECNO KL5.
    // Skip the mark when that estimate passes this budget (e.g. long 1080p), so nobody waits minutes after 100%.
    private const val SW_BUDGET_S = 120.0

    private fun prefs(c: Context) = c.getSharedPreferences("mark", Context.MODE_PRIVATE)
    fun unlocked(c: Context) = Love.friends(c) >= FRIENDS_TO_UNLOCK
    /** on unless switched off, and it can only be off once unlocked (losing friends never happens, but be safe) */
    fun on(c: Context) = prefs(c).getBoolean("on", true) || !unlocked(c)
    fun set(c: Context, on: Boolean) { prefs(c).edit().putBoolean("on", on).apply() }

    // ---------------------------------------------------------------- the moves (same as owo-kit/demos/tik_watermark.py)
    private fun cl(x: Float) = x.coerceIn(0f, 1f)
    private fun ease(x: Float) = 1 - (1 - cl(x)).pow(3)
    private fun inout(x: Float) = cl(x).let { 3 * it * it - 2 * it * it * it }
    private fun outAmount(t: Float) = if (t < 2.35f) ease((t - 0.15f) / 0.25f) else 1 - inout((t - 2.35f) / 0.3f)
    private fun opacity(t: Float) = if (t < 2.35f) DIM + (FULL - DIM) * ease((t - 0.05f) / 0.25f) else FULL - (FULL - DIM) * inout((t - 2.6f) / 0.4f)

    /** draws OWO's mark for a W-wide video, one frame at a time (frame n-1 = the face that stays to the end) */
    private class Painter(c: Context, W: Int) {
        val n = (FPS * SECS).toInt()
        private val ih = max(14, (0.052f * W).roundToInt()); private val margin = (0.045f * W).roundToInt(); private val pad = max(4, ih / 5)   // ih: STAR picked "C" (69%)
        private val mark: Bitmap; private val name: Bitmap
        private val gap = (ih * 0.22f).roundToInt()
        val rw: Int; val rh: Int
        private val right: Int; private val top = margin
        private val layer: Bitmap; private val lc: Canvas
        private val blur = Paint().apply { maskFilter = BlurMaskFilter(max(2f, ih / 12f), BlurMaskFilter.Blur.NORMAL) }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = (0.35f * 255).toInt() }
        private val fade = Paint(Paint.FILTER_BITMAP_FLAG)
        init {
            Fonts.load(c)
            val src = BitmapFactory.decodeResource(c.resources, R.drawable.owo_mark)
            mark = Bitmap.createScaledBitmap(src, (src.width * ih.toFloat() / src.height).roundToInt(), ih, true)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Fonts.bold; textSize = ih * 0.62f }
            val b = Rect(); tp.getTextBounds("OWO TIK", 0, 7, b)
            name = Bitmap.createBitmap(b.width() + 4, b.height() + 4, Bitmap.Config.ARGB_8888)
            Canvas(name).drawText("OWO TIK", 2f - b.left, 2f - b.top, tp)
            rw = min(W, mark.width + gap + name.width + margin + 2 * pad); rh = margin + ih + 2 * pad
            right = rw - margin
            layer = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888); lc = Canvas(layer)
        }
        fun draw(fi: Int, out: Bitmap) {
            val t = fi / FPS.toFloat(); val o = outAmount(t)
            layer.eraseColor(0)
            val mx = right - mark.width - (gap + name.width) * o; val edge = mx + mark.width
            val nx = edge + gap - (name.width + gap) * (1 - o)
            lc.save(); lc.clipRect(RectF(edge, 0f, rw.toFloat(), rh.toFloat()))          // the name only shows right of the face (the mask)
            lc.drawBitmap(name, nx, top + (ih - name.height) / 2f, null); lc.restore()
            lc.drawBitmap(mark, mx, top.toFloat(), null)
            out.eraseColor(0); val oc = Canvas(out)
            val off = IntArray(2); val sa = layer.extractAlpha(blur, off)
            fade.alpha = (opacity(t) * 255).roundToInt()
            oc.saveLayerAlpha(0f, 0f, rw.toFloat(), rh.toFloat(), fade.alpha)
            oc.drawBitmap(sa, off[0].toFloat(), off[1].toFloat(), shadow); oc.drawBitmap(layer, 0f, 0f, null)
            oc.restore(); sa.recycle()
        }
    }

    /** the old way's input: every frame as a PNG; returns (frame folder, region width, region height) */
    private fun frames(c: Context, W: Int, dir: File): Triple<File, Int, Int> {
        val p = Painter(c, W)
        val out = Bitmap.createBitmap(p.rw, p.rh, Bitmap.Config.ARGB_8888)
        for (fi in 0 until p.n) { p.draw(fi, out); FileOutputStream(File(dir, "f%03d.png".format(fi))).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return Triple(dir, p.rw, p.rh)
    }

    // ---------------------------------------------------------------- the fast way: Media3 (phone's video chip + GPU)
    /** Some chips (MediaTek on TECNO) advertise no bitrate modes, so Media3 leaves them in their own quality mode and the
     *  marked video comes out ~4x bigger. Ask the chip for variable bitrate at [rate] directly; Media3's own setup if it refuses. */
    private class SizedEncoders(private val c: Context, private val rate: Int) : androidx.media3.transformer.Codec.EncoderFactory {
        private val plain = androidx.media3.transformer.DefaultEncoderFactory.Builder(c)
            .setRequestedVideoEncoderSettings(androidx.media3.transformer.VideoEncoderSettings.Builder().setBitrate(rate).build()).build()
        override fun createForAudioEncoding(f: androidx.media3.common.Format) = plain.createForAudioEncoding(f)
        override fun createForVideoEncoding(f: androidx.media3.common.Format): androidx.media3.transformer.Codec {
            try {
                val w = (f.width + 15) / 16 * 16; val h = (f.height + 15) / 16 * 16          // these chips want 16-pixel steps
                val mime = androidx.media3.common.MimeTypes.VIDEO_H264
                val mf = android.media.MediaFormat.createVideoFormat(mime, w, h).apply {
                    setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(android.media.MediaFormat.KEY_BIT_RATE, rate)
                    setInteger(android.media.MediaFormat.KEY_BITRATE_MODE, android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    setFloat(android.media.MediaFormat.KEY_FRAME_RATE, if (f.frameRate > 0) f.frameRate else 30f)
                    setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                val name = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findEncoderForFormat(
                    android.media.MediaFormat.createVideoFormat(mime, w, h)) ?: return plain.createForVideoEncoding(f)
                val out = f.buildUpon().setSampleMimeType(mime).setWidth(w).setHeight(h).setAverageBitrate(rate).build()
                return androidx.media3.transformer.DefaultCodec(c, out, mf, name, false, null)
            } catch (e: Exception) { android.util.Log.w("OwoTik", "mark: own encoder setup refused, using Media3's", e) }
            return plain.createForVideoEncoding(f)
        }
    }

    /** marks [f] into [dst] with Media3 Transformer; true when the result looks right */
    private fun media3(c: Context, f: File, dst: File, i: Info, progress: (Float) -> Unit): Boolean {
        val p = Painter(c, i.w)
        val pic = Bitmap.createBitmap(p.rw, p.rh, Bitmap.Config.ARGB_8888)
        val settings = androidx.media3.effect.OverlaySettings.Builder()
            .setBackgroundFrameAnchor(1f, 1f).setOverlayFrameAnchor(1f, 1f).build()      // top-right corner on top-right corner
        val overlay = object : androidx.media3.effect.BitmapOverlay() {
            private var drawn = -1
            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                val fi = min(p.n - 1, (presentationTimeUs * FPS / 1_000_000L).toInt().coerceAtLeast(0))
                if (fi != drawn) { p.draw(fi, pic); drawn = fi }                  // redraw = new generation id = re-uploaded
                return pic
            }
            override fun getOverlaySettings(presentationTimeUs: Long) = settings
        }
        val effects = androidx.media3.transformer.Effects(com.google.common.collect.ImmutableList.of<androidx.media3.common.audio.AudioProcessor>(),
            com.google.common.collect.ImmutableList.of<androidx.media3.common.Effect>(androidx.media3.effect.OverlayEffect(com.google.common.collect.ImmutableList.of(overlay))))
        val item = androidx.media3.transformer.EditedMediaItem.Builder(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(f)))
            .setEffects(effects).build()
        val rate = max(1_500_000, (i.bps * 0.9).toInt()).coerceAtMost(12_000_000)
        val thread = android.os.HandlerThread("owo-mark").apply { start() }
        val done = java.util.concurrent.CountDownLatch(1); var ok = false
        var t: androidx.media3.transformer.Transformer? = null
        android.os.Handler(thread.looper).post {
            try {
                t = androidx.media3.transformer.Transformer.Builder(c).setLooper(thread.looper)
                    .setVideoMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
                    .setEncoderFactory(SizedEncoders(c, rate))
                    .addListener(object : androidx.media3.transformer.Transformer.Listener {
                        override fun onCompleted(comp: androidx.media3.transformer.Composition, r: androidx.media3.transformer.ExportResult) { ok = true; done.countDown() }
                        override fun onError(comp: androidx.media3.transformer.Composition, r: androidx.media3.transformer.ExportResult, e: androidx.media3.transformer.ExportException) {
                            android.util.Log.w("OwoTik", "mark (media3)", e); done.countDown() }
                    }).build()
                t!!.start(item, dst.absolutePath)
            } catch (e: Exception) { android.util.Log.w("OwoTik", "mark (media3 start)", e); done.countDown() }
        }
        // generous: never stuck forever (a 4-minute 1080p video should take about a minute)
        val limit = max(90_000L, i.ms * 2)
        val until = System.currentTimeMillis() + limit
        val holder = androidx.media3.transformer.ProgressHolder()
        val pct = java.util.concurrent.atomic.AtomicInteger(0)
        while (!done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) && System.currentTimeMillis() < until) {
            android.os.Handler(thread.looper).post {           // Transformer is asked on its own thread
                try { if (t?.getProgress(holder) == androidx.media3.transformer.Transformer.PROGRESS_STATE_AVAILABLE) pct.set(holder.progress) } catch (_: Exception) {}
            }
            progress(pct.get() / 100f)
        }
        if (done.count > 0) {
            android.os.Handler(thread.looper).post { try { t?.cancel() } catch (_: Exception) {} }
            android.util.Log.w("OwoTik", "mark (media3) timed out")
        }
        thread.quitSafely()
        return ok && good(dst, i)
    }

    // ---------------------------------------------------------------- adding it
    private fun ffmpeg(args: List<String>): Boolean {
        val ff = YoutubeDL::class.java.getDeclaredField("ffmpegPath").apply { isAccessible = true }.get(YoutubeDL) as File
        val ld = YoutubeDL::class.java.getDeclaredField("ENV_LD_LIBRARY_PATH").apply { isAccessible = true }.get(YoutubeDL) as String
        val pb = ProcessBuilder(listOf(ff.absolutePath, "-y", "-loglevel", "error") + args).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = ld
        val pr = pb.start(); pr.inputStream.bufferedReader().readText()
        return pr.waitFor() == 0
    }

    private class Info(val w: Int, val h: Int, val ms: Long, val bps: Int)
    private fun info(f: File): Info? = try {
        val r = MediaMetadataRetriever(); r.setDataSource(f.absolutePath)
        fun k(x: Int) = r.extractMetadata(x)
        if (k(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") { r.release(); null } else {
            var w = k(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = k(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = k(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val x = w; w = h; h = x }
            val ms = k(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val bps = k(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            r.release(); if (w < 64 || h < 64) null else Info(w, h, ms, bps)
        }
    } catch (_: Exception) { null }

    /** returns the marked video (an .mp4 beside [f], which is deleted), or [f] untouched if switched off / anything fails */
    fun apply(c: Context, f: File, progress: (Float) -> Unit = {}): File {
        if (!on(c)) return f
        val dir = File(c.cacheDir, "mark-" + System.nanoTime())
        val dst = File(f.parentFile, f.nameWithoutExtension + ".owo.mp4")
        try {
            val i = info(f) ?: return f
            // fast way first: Media3 on the phone's own video chip (long 1080p too); the old ways only if it fails
            if (try { media3(c, f, dst, i, progress) } catch (e: Throwable) { android.util.Log.w("OwoTik", "mark (media3)", e); false }) {
                val final = File(f.parentFile, f.nameWithoutExtension + ".mp4")
                f.delete(); if (!dst.renameTo(final)) return dst
                return final
            }
            dst.delete()
            dir.mkdirs()
            val (fd, rw, _) = frames(c, i.w, dir)
            fun base(pix: String) = listOf("-i", f.absolutePath, "-framerate", "$FPS", "-i", File(fd, "f%03d.png").absolutePath,
                "-filter_complex", "[0:v][1:v]overlay=${i.w - rw}:0:eof_action=repeat:format=auto,format=$pix[v]", "-map", "[v]", "-map", "0:a?")
            val tail = listOf("-c:a", "copy", "-movflags", "+faststart", dst.absolutePath)
            val rate = max(1_500_000, (i.bps * 0.9).toInt()).coerceAtMost(12_000_000)
            // the phone's video chip (fast) where ffmpeg can reach it; fails in ~1 s on phones where it can't (e.g. TECNO KL5)
            var ok = ffmpeg(base("nv12") + listOf("-c:v", "h264_mediacodec", "-ndk_codec", "1", "-b:v", "$rate") + tail) && good(dst, i)
            val est = i.w.toDouble() * i.h / (480 * 864) * 0.31 * (i.ms / 1000.0)
            if (!ok && i.ms > 0 && est <= SW_BUDGET_S)
                ok = ffmpeg(base("yuv420p") + listOf("-c:v", "libx264", "-preset", "superfast", "-crf", "23") + tail) && good(dst, i)
            if (!ok) { dst.delete(); return f }
            val final = File(f.parentFile, f.nameWithoutExtension + ".mp4")
            f.delete(); if (!dst.renameTo(final)) return dst
            return final
        } catch (_: Throwable) { dst.delete(); return if (f.exists()) f else dst }
        finally { dir.deleteRecursively() }
    }

    /** the new file plays for as long as the original (within a second) and has pictures in it */
    private fun good(out: File, i: Info): Boolean {
        if (!out.exists() || out.length() < 1024) return false
        val o = info(out) ?: return false
        return i.ms <= 0 || kotlin.math.abs(o.ms - i.ms) < 1500
    }
}
