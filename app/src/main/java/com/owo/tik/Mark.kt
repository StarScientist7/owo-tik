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
 * OWO's mark on saved videos: an OWO face in the top-right corner. At the start "OWO TIK" slides out of it,
 * holds ~2 s and slides back in; the face stays, see-through; in the last second "OWO TIK" slides out again and the
 * video ENDS with the name fully out (STAR, 2026-12-23). White on dark corners, near-black on bright ones.
 * Videos over 5 minutes are left alone (nobody posts those on Status; it only slowed the save). No sound, nothing shown.
 * Anything goes wrong -> the original video is kept as it was. The switch (i menu) only unlocks at the Silver Pin (5 friends).
 */
object Mark {
    const val FRIENDS_TO_UNLOCK = 5
    private const val FPS = 30; private const val SECS = 3.2f
    private const val DIM = 0.5f; private const val FULL = 0.92f
    // without the phone's video chip: x264 superfast does ~0.31 s of work per second of 480x864 video on a TECNO KL5.
    // Skip the mark when that estimate passes this budget (e.g. long 1080p), so nobody waits minutes after 100%.
    private const val SW_BUDGET_S = 120.0
    /** STAR, 2026-12-23: the mark is for Status-length videos; longer ones are saved as they are */
    const val MAX_MS = 5 * 60_000L
    private const val OUTRO = 0.9f            // the name starts sliding out this long before the end
    private const val INK = 0xFF141414.toInt()
    /** true = the mark shows in the first and last 3 s only, and the middle of the video is copied untouched (much faster).
     *  false = the face stays in the corner the whole way, so every frame has to be made again */
    @Volatile var ENDS = true
    private const val EDGE = 3f
    private val tailLen get() = if (ENDS) EDGE else OUTRO + 0.1f        // when the closing moves begin, before the end
    private val shortest get() = if (ENDS) 6.5f else 4.5f               // clips up to this keep the name out the whole time

    private fun prefs(c: Context) = c.getSharedPreferences("mark", Context.MODE_PRIVATE)
    fun unlocked(c: Context) = Love.friends(c) >= FRIENDS_TO_UNLOCK
    /** on unless switched off, and it can only be off once unlocked (losing friends never happens, but be safe) */
    fun on(c: Context) = prefs(c).getBoolean("on", true) || !unlocked(c)
    fun set(c: Context, on: Boolean) { prefs(c).edit().putBoolean("on", on).apply() }

    // ---------------------------------------------------------------- the moves (same as owo-kit/demos/tik_watermark.py)
    private fun cl(x: Float) = x.coerceIn(0f, 1f)
    private fun ease(x: Float) = 1 - (1 - cl(x)).pow(3)
    private fun inout(x: Float) = cl(x).let { 3 * it * it - 2 * it * it * it }
    private fun introOut(t: Float) = if (t < 2.35f) ease((t - 0.15f) / 0.25f) else 1 - inout((t - 2.35f) / 0.3f)
    private fun introOpacity(t: Float) = if (t < 2.35f) DIM + (FULL - DIM) * ease((t - 0.05f) / 0.25f) else FULL - (FULL - DIM) * inout((t - 2.6f) / 0.4f)
    /** d = video length in s (0 = unknown: no outro). Short clips (< 4.5 s) keep the name out the whole time */
    private fun outAmount(t: Float, d: Float): Float {
        if (d in 0.01f..shortest) return ease((t - 0.15f) / 0.25f)
        if (ENDS) { val e = t - (d - EDGE)
            return if (d > 0 && e >= 0) ease((e - 0.35f) / 0.35f) else if (t < 2.2f) ease((t - 0.15f) / 0.25f) else 1 - inout((t - 2.2f) / 0.3f) }
        val s = d - OUTRO
        return if (d > 0 && t >= s) ease((t - s) / 0.3f) else introOut(t)
    }
    private fun opacity(t: Float, d: Float): Float {
        if (d in 0.01f..shortest) return DIM + (FULL - DIM) * ease((t - 0.05f) / 0.25f)
        if (ENDS) { val e = t - (d - EDGE)
            return FULL * (if (d > 0 && e >= 0) ease(e / 0.3f) else if (t < 2.6f) ease(t / 0.25f) else 1 - inout((t - 2.6f) / 0.35f)) }
        val s = d - OUTRO
        return if (d > 0 && t >= s - 0.1f) DIM + (FULL - DIM) * ease((t - (s - 0.1f)) / 0.25f) else introOpacity(t)
    }

    /** draws OWO's mark for a W-wide video, one frame at a time (frame n-1 = the face that stays to the end) */
    private class Painter(c: Context, W: Int, val d: Float = 0f, dark: Boolean = false) {
        val n = (FPS * SECS).toInt()
        private val ih = max(14, (0.052f * W).roundToInt()); private val margin = (0.045f * W).roundToInt(); private val pad = max(4, ih / 5)   // ih: STAR picked "C" (69%)
        private val mark: Bitmap; private val name: Bitmap
        private val gap = (ih * 0.22f).roundToInt()
        val rw: Int; val rh: Int
        private val right: Int; private val top = margin
        private val layer: Bitmap; private val lc: Canvas
        private val blur = Paint().apply { maskFilter = BlurMaskFilter(max(2f, ih / 12f), BlurMaskFilter.Blur.NORMAL) }
        // dark mark on a bright corner: a soft LIGHT glow behind it instead of a shadow
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) Color.WHITE else Color.BLACK; alpha = ((if (dark) 0.45f else 0.35f) * 255).toInt() }
        private val fade = Paint(Paint.FILTER_BITMAP_FLAG)
        init {
            Fonts.load(c)
            val src = BitmapFactory.decodeResource(c.resources, R.drawable.owo_mark)
            val white = Bitmap.createScaledBitmap(src, (src.width * ih.toFloat() / src.height).roundToInt(), ih, true)
            mark = if (!dark) white else Bitmap.createBitmap(white.width, white.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(white, 0f, 0f, Paint().apply { colorFilter = android.graphics.PorterDuffColorFilter(INK, android.graphics.PorterDuff.Mode.SRC_IN) })
            }
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) INK else Color.WHITE; typeface = Fonts.bold; textSize = ih * 0.62f }
            val b = Rect(); tp.getTextBounds("OWO TIK", 0, 7, b)
            name = Bitmap.createBitmap(b.width() + 4, b.height() + 4, Bitmap.Config.ARGB_8888)
            Canvas(name).drawText("OWO TIK", 2f - b.left, 2f - b.top, tp)
            rw = min(W, mark.width + gap + name.width + margin + 2 * pad); rh = margin + ih + 2 * pad
            right = rw - margin
            layer = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888); lc = Canvas(layer)
        }
        fun draw(fi: Int, out: Bitmap) = drawAt(fi / FPS.toFloat(), out)
        fun drawAt(t: Float, out: Bitmap) {
            val o = outAmount(t, d)
            layer.eraseColor(0)
            val mx = right - mark.width - (gap + name.width) * o; val edge = mx + mark.width
            val nx = edge + gap - (name.width + gap) * (1 - o)
            lc.save(); lc.clipRect(RectF(edge, 0f, rw.toFloat(), rh.toFloat()))          // the name only shows right of the face (the mask)
            lc.drawBitmap(name, nx, top + (ih - name.height) / 2f, null); lc.restore()
            lc.drawBitmap(mark, mx, top.toFloat(), null)
            out.eraseColor(0); val oc = Canvas(out)
            val off = IntArray(2); val sa = layer.extractAlpha(blur, off)
            fade.alpha = (opacity(t, d) * 255).roundToInt()
            oc.saveLayerAlpha(0f, 0f, rw.toFloat(), rh.toFloat(), fade.alpha)
            oc.drawBitmap(sa, off[0].toFloat(), off[1].toFloat(), shadow); oc.drawBitmap(layer, 0f, 0f, null)
            oc.restore(); sa.recycle()
        }
    }

    /** the same mark for a clip TIK draws itself: [draw] paints the moment t (seconds) into a [w] x [h] picture for the top-right corner */
    class Over(val w: Int, val h: Int, val draw: (Float, Bitmap) -> Unit)
    fun over(c: Context, W: Int, secs: Float, f: File, from: Float): Over {
        val p = Painter(c, W, secs, corner(f, (from * 1e6f).toLong(), (secs * 1e6f).toLong()) > 0.62f)
        return Over(p.rw, p.rh) { t, b -> p.drawAt(t, b) }
    }

    /** the old way's input: every frame as a PNG; returns (frame folder, region width, region height) */
    private fun frames(c: Context, W: Int, dir: File, d: Float, dark: Boolean): Triple<File, Int, Int> {
        val p = Painter(c, W, d, dark)
        val out = Bitmap.createBitmap(p.rw, p.rh, Bitmap.Config.ARGB_8888)
        for (fi in 0 until p.n) { p.draw(fi, out); FileOutputStream(File(dir, "f%03d.png".format(fi))).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        // the outro: the last OUTRO+0.2 s, drawn at the real end times (o000.png = d - OUTRO - 0.2)
        val m = ((tailLen + 0.1f) * FPS).toInt() + 1
        for (k in 0 until m) { p.drawAt(d - tailLen - 0.1f + k / FPS.toFloat(), out); FileOutputStream(File(dir, "o%03d.png".format(k))).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        return Triple(dir, p.rw, p.rh)
    }

    /** bright or dark where the mark sits? Average brightness of the top-right corner at 5 moments (0..1) */
    private fun corner(f: File, i: Info): Float = corner(f, 0L, i.ms * 1000L)
    private fun corner(f: File, a: Long, len: Long): Float = try {
        val r = MediaMetadataRetriever(); r.setDataSource(f.absolutePath)
        var sum = 0.0; var cnt = 0
        for (k in 0 until 5) {
            val us = a + len * (k * 2 + 1) / 10
            val b = (if (android.os.Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 320)
                     else r.getFrameAtTime(us)) ?: continue
            val x0 = (b.width * 0.6f).toInt(); val y1 = max(1, (b.height * 0.18f).toInt())
            var y = 0; while (y < y1) { var x = x0; while (x < b.width) {
                val p = b.getPixel(x, y); sum += (0.299 * Color.red(p) + 0.587 * Color.green(p) + 0.114 * Color.blue(p)) / 255.0; cnt++; x += 2 }; y += 2 }
            b.recycle()
        }
        r.release(); if (cnt == 0) 0f else (sum / cnt).toFloat()
    } catch (_: Exception) { 0f }
    /** STAR: dark mark on bright videos, light on dark. 0.62 = clearly bright (white walls, sky, lyric cards on white) */
    private fun darkFor(f: File, i: Info) = corner(f, i) > 0.62f

    // ---------------------------------------------------------------- the fast way: Media3 (phone's video chip + GPU)
    /** Some chips (MediaTek on TECNO) advertise no bitrate modes, so Media3 leaves them in their own quality mode and the
     *  marked video comes out ~4x bigger. Ask the chip for constant bitrate at [rate] directly; Media3's own setup if it refuses. */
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
                    // constant, not variable: on MediaTek "variable" came out 3x bigger on calm videos for the same picture (measured 2026-12-23)
                    setInteger(android.media.MediaFormat.KEY_BITRATE_MODE, android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    setFloat(android.media.MediaFormat.KEY_FRAME_RATE, if (f.frameRate > 0) f.frameRate else 30f)
                    setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    if (RATE > 0) { setInteger(android.media.MediaFormat.KEY_PRIORITY, 1); setInteger(android.media.MediaFormat.KEY_OPERATING_RATE, RATE) }   // not live: as fast as the chip goes
                }
                val name = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findEncoderForFormat(
                    android.media.MediaFormat.createVideoFormat(mime, w, h)) ?: return plain.createForVideoEncoding(f)
                val out = f.buildUpon().setSampleMimeType(mime).setWidth(w).setHeight(h).setAverageBitrate(rate).build()
                return androidx.media3.transformer.DefaultCodec(c, out, mf, name, false, null)
            } catch (e: Exception) { android.util.Log.w("OwoTik", "mark: own encoder setup refused, using Media3's", e) }
            return plain.createForVideoEncoding(f)
        }
    }

    private fun up16(n: Int) = (n + 15) / 16 * 16
    /** frames a second to ask of the video chip; 0 = leave it alone (its "live playback" pace) */
    private const val RATE = 240
    /** the reading side at full speed too; Media3's own decoder if the chip refuses */
    private class QuickDecoders(private val c: Context) : androidx.media3.transformer.Codec.DecoderFactory {
        private val plain = androidx.media3.transformer.DefaultDecoderFactory(c)
        override fun createForAudioDecoding(f: androidx.media3.common.Format): androidx.media3.transformer.Codec = plain.createForAudioDecoding(f)
        override fun createForVideoDecoding(f: androidx.media3.common.Format, out: android.view.Surface, sdr: Boolean): androidx.media3.transformer.Codec {
            if (RATE > 0 && !sdr) try {
                val mf = androidx.media3.common.util.MediaFormatUtil.createMediaFormatFromFormat(f)
                val name = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).findDecoderForFormat(
                    android.media.MediaFormat.createVideoFormat(f.sampleMimeType!!, f.width, f.height))
                if (name != null) {
                    mf.setInteger("allow-frame-drop", 0)                       // every frame, never skip to keep up
                    mf.setInteger(android.media.MediaFormat.KEY_PRIORITY, 1); mf.setInteger(android.media.MediaFormat.KEY_OPERATING_RATE, RATE)
                    return androidx.media3.transformer.DefaultCodec(c, f, mf, name, true, out)
                }
            } catch (e: Exception) { android.util.Log.w("OwoTik", "mark: own decoder setup refused, using Media3's", e) }
            return plain.createForVideoDecoding(f, out, sdr)
        }
    }

    /** marks [f] into [dst] with Media3 Transformer; true when the result looks right */
    private fun media3(c: Context, f: File, dst: File, i: Info, dark: Boolean, progress: (Float) -> Unit, at: Float = 0f, whole: Float = i.ms / 1000f, bits: Int = 0): Boolean {
        val d = whole                                  // [f] can be a piece that starts [at] seconds into a [whole]-second video
        val p = Painter(c, i.w, d, dark)
        val pic = Bitmap.createBitmap(p.rw, p.rh, Bitmap.Config.ARGB_8888)
        val settings = androidx.media3.effect.OverlaySettings.Builder()
            .setBackgroundFrameAnchor(1f, 1f).setOverlayFrameAnchor(1f, 1f).build()      // top-right corner on top-right corner
        val overlay = object : androidx.media3.effect.BitmapOverlay() {
            private var drawn = -1
            override fun getBitmap(presentationTimeUs: Long): Bitmap {
                val fi = ((presentationTimeUs / 1e6 + at) * FPS).toInt().coerceAtLeast(0)
                val tail = d > 0 && fi >= ((d - tailLen - 0.1f) * FPS).toInt()      // the outro moves again near the end
                val key = if (tail) fi else min(p.n - 1, fi)
                if (key != drawn) { p.drawAt(key / FPS.toFloat(), pic); drawn = key }   // redraw = new generation id = re-uploaded
                return pic
            }
            override fun getOverlaySettings(presentationTimeUs: Long) = settings
        }
        val effects = androidx.media3.transformer.Effects(com.google.common.collect.ImmutableList.of<androidx.media3.common.audio.AudioProcessor>(),
            com.google.common.collect.ImmutableList.copyOf(listOf<androidx.media3.common.Effect>(androidx.media3.effect.OverlayEffect(com.google.common.collect.ImmutableList.of(overlay))) +
                // a piece keeps its exact size: the 16-pixel steps are filled with empty rows (hidden again in ends()) instead of stretching the picture
                (if (bits > 0 && (i.w % 16 != 0 || i.h % 16 != 0)) listOf(androidx.media3.effect.Crop(-1f, 2f * up16(i.w) / i.w - 1f, 1f - 2f * up16(i.h) / i.h, 1f)) else emptyList())))
        val item = androidx.media3.transformer.EditedMediaItem.Builder(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(f)))
            .setEffects(effects).build()
        val rate = if (bits > 0) bits else max(1_500_000, (i.bps * 0.9).toInt()).coerceAtMost(12_000_000)
        // generous: never stuck forever (a 4-minute 1080p video should take about a minute)
        return film(c, item, dst, rate, max(90_000L, i.ms * 2), { halt() }, progress) && !halt() && good(dst, i)
    }

    /** the phone's video chip films [item] into [dst]; true = it finished happily */
    fun film(c: Context, item: androidx.media3.transformer.EditedMediaItem, dst: File, rate: Int, limit: Long, stop: () -> Boolean, progress: (Float) -> Unit): Boolean {
        val thread = android.os.HandlerThread("owo-mark").apply { start() }
        val done = java.util.concurrent.CountDownLatch(1); var ok = false
        var t: androidx.media3.transformer.Transformer? = null
        android.os.Handler(thread.looper).post {
            try {
                t = androidx.media3.transformer.Transformer.Builder(c).setLooper(thread.looper)
                    .setVideoMimeType(androidx.media3.common.MimeTypes.VIDEO_H264)
                    .setEncoderFactory(SizedEncoders(c, rate))
                    .setAssetLoaderFactory(androidx.media3.transformer.DefaultAssetLoaderFactory(c, QuickDecoders(c), androidx.media3.common.util.Clock.DEFAULT))
                    .addListener(object : androidx.media3.transformer.Transformer.Listener {
                        override fun onCompleted(comp: androidx.media3.transformer.Composition, r: androidx.media3.transformer.ExportResult) { ok = true; done.countDown() }
                        override fun onError(comp: androidx.media3.transformer.Composition, r: androidx.media3.transformer.ExportResult, e: androidx.media3.transformer.ExportException) {
                            android.util.Log.w("OwoTik", "mark (media3)", e); done.countDown() }
                    }).build()
                t!!.start(item, dst.absolutePath)
            } catch (e: Exception) { android.util.Log.w("OwoTik", "mark (media3 start)", e); done.countDown() }
        }
        val until = System.currentTimeMillis() + limit
        val holder = androidx.media3.transformer.ProgressHolder()
        val pct = java.util.concurrent.atomic.AtomicInteger(0)
        while (!done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) && System.currentTimeMillis() < until && !stop()) {
            android.os.Handler(thread.looper).post {           // Transformer is asked on its own thread
                try { if (t?.getProgress(holder) == androidx.media3.transformer.Transformer.PROGRESS_STATE_AVAILABLE) pct.set(holder.progress) } catch (_: Exception) {}
            }
            progress(pct.get() / 100f)
        }
        if (done.count > 0) {
            android.os.Handler(thread.looper).post { try { t?.cancel() } catch (_: Exception) {} }
            android.util.Log.w("OwoTik", if (stop()) "mark: cancelled" else "mark (media3) timed out")
        }
        thread.quitSafely()
        return ok
    }

    // ---------------------------------------------------------------- only the first and last seconds
    /** test copy only: make-believe trouble */
    val refuse = java.util.concurrent.atomic.AtomicInteger(0); @Volatile var tight = false
    /** Cuts [f] at two key frames, marks the first and last piece, and joins them to the untouched middle and the original sound.
     *  Only for H.264 (the phone's chip writes H.264, and one video can't mix kinds). false = do the whole video instead. */
    private fun ends(c: Context, f: File, dst: File, i: Info, dark: Boolean, dir: File, progress: (Float) -> Unit): Boolean {
        val t0 = System.currentTimeMillis(); val log = StringBuilder(); fun lap(n: String) { log.append(" $n ${System.currentTimeMillis() - t0}") }
        fun no(why: String): Boolean { android.util.Log.i("OwoTik", "mark ends: whole video instead ($why)$log"); return false }
        if (i.w % 2 != 0 || i.h % 2 != 0) return no("odd size")
        val dUs = i.ms * 1000L; val edge = (EDGE * 1_000_000).toLong() + 50_000; val tall = i.h > i.w
        val x = android.media.MediaExtractor()
        val k1: Long; val k2: Long; val mid: Long
        try {
            x.setDataSource(f.absolutePath)
            val n = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) == "video/avc" } ?: return no("not H.264")
            val mf = x.getTrackFormat(n)
            if (mf.containsKey(android.media.MediaFormat.KEY_ROTATION) && mf.getInteger(android.media.MediaFormat.KEY_ROTATION) != 0) return no("turned")
            x.selectTrack(n)
            val buf = java.nio.ByteBuffer.allocate(8 shl 20)
            /** the key frame we landed on, if it is a real fresh start (IDR): nothing after it may lean on frames before it */
            fun here(): Long? {
                val size = try { x.readSampleData(buf, 0) } catch (_: IllegalArgumentException) { return null }
                var o = 0
                while (o + 5 <= size) {
                    if (buf.getInt(o) == 1) { if (buf.get(o + 4).toInt() and 31 == 5) return x.sampleTime; o += 4; while (o + 4 <= size && buf.getInt(o) != 1) o++ }
                    else { if (buf.get(o + 4).toInt() and 31 == 5) return x.sampleTime; val l = buf.getInt(o); if (l <= 0) return null; o += 4 + l }
                }
                return null
            }
            x.seekTo(edge, android.media.MediaExtractor.SEEK_TO_NEXT_SYNC); k1 = here() ?: return no("no clean start near the beginning")
            x.seekTo(dUs - edge, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC); k2 = here() ?: return no("no clean start near the end")
            // TALL videos: Media3 films the ends lying down and adds a "turn me" tag, and the joined file has room for only one tag, so the
            // untouched middle got turned too (2.6 did that). Their ends are made upright by ffmpeg instead, unless the video is so short
            // that the chip does all of it sooner.
            if (tall && (k1 + dUs - k2) / 1e6 * SOFT > dUs / 1e6 * CHIP) return no("tall and short")
            x.seekTo((k1 + k2) / 2, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC); mid = x.sampleTime
        } finally { x.release() }
        lap("scan")
        if (k1 < edge || k2 > dUs - edge || k2 <= k1 || k1 + (dUs - k2) > dUs * 0.7) return no("too short between")          // nothing worth keeping in between
        dir.mkdirs()
        fun s(us: Long) = "%.6f".format(java.util.Locale.US, us / 1e6)
        if (!ffmpeg(listOf("-i", f.absolutePath, "-map", "0:v:0", "-c", "copy", "-f", "segment", "-segment_times", s(k1 - 10_000) + "," + s(k2 - 10_000),
                "-bsf:v", "h264_mp4toannexb,dump_extra=freq=keyframe",      // every jump point carries its own settings, so skipping around never lands on the marked ends' ones
            "-reset_timestamps", "1", "-segment_format", "mp4", "-segment_format_options", "video_track_timescale=90000", File(dir, "p%d.mp4").absolutePath))) return no("cut")
        lap("cut")
        val p = (0..2).map { File(dir, "p$it.mp4") }
        if (p.any { !it.exists() } || File(dir, "p3.mp4").exists()) return no("pieces")
        val bits = max(2_000_000, (i.bps * 1.3).toInt()).coerceAtMost(14_000_000)        // the ends are tiny: give them room to look like the middle
        val done = arrayOf(File(dir, "a.mp4"), File(dir, "b.mp4")); val ok = BooleanArray(2); val part = FloatArray(2)
        if (tall) frames(c, i.w, dir, dUs / 1e6f, dark)
        fun one(n: Int) {
            val src = p[n * 2]; val pi = info(src) ?: return
            if (BuildConfig.DEBUG && refuse.getAndDecrement() > 0) return
            if (tall) {
                val pics = if (n == 0) listOf("-framerate", "$FPS", "-i", File(dir, "f%03d.png").absolutePath)
                    else listOf("-framerate", "$FPS", "-itsoffset", "%.6f".format(java.util.Locale.US, dUs / 1e6 - tailLen - 0.1 - k2 / 1e6), "-i", File(dir, "o%03d.png").absolutePath)
                // every picture keeps its own time (passthrough), and never more pictures than went in
                ok[n] = ffmpeg(listOf("-i", src.absolutePath) + pics + listOf("-filter_complex", "[0:v][1:v]overlay=main_w-overlay_w:0:eof_action=repeat:format=yuv420,format=yuv420p[v]",
                    "-map", "[v]", "-c:v", "libx264", "-preset", "superfast", "-crf", "18", "-enc_time_base", "1:90000", "-fps_mode", "passthrough",
                    "-frames:v", "${pictures(src)}", "-video_track_timescale", "90000", done[n].absolutePath))
                part[n] = 1f; return
            }
            val raw = File(dir, "raw$n.mp4"); val padX = up16(pi.w) - pi.w; val padY = up16(pi.h) - pi.h
            ok[n] = try { media3(c, src, raw, pi, dark, { part[n] = it }, if (n == 0) 0f else k2 / 1e6f, dUs / 1e6f, bits) &&
                (if (padX + padY == 0) raw.renameTo(done[n]) else ffmpeg(listOf("-i", raw.absolutePath, "-map", "0:v:0", "-c", "copy", "-bsf:v", "h264_metadata=crop_right=$padX:crop_bottom=$padY",
                    "-video_track_timescale", "90000", done[n].absolutePath))) } catch (e: Throwable) { android.util.Log.w("OwoTik", "mark ends", e); false }
        }
        // both ends together; on a phone short of memory they take turns
        val mem = android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
        val turns = mem.lowMemory || mem.availMem < 700L shl 20 || (BuildConfig.DEBUG && tight); log.append(" free ${mem.availMem shr 20} MB${if (turns) " (in turns)" else ""}")
        val jobs = if (turns) listOf(kotlin.concurrent.thread { one(0); one(1) }) else (0..1).map { n -> kotlin.concurrent.thread { one(n) } }
        while (jobs.any { it.isAlive }) { jobs.forEach { it.join(200) }; progress((part[0] + part[1]) * 0.45f) }
        // another app may be holding the video chip: an end that was refused gets one more go, alone, before the whole video is done instead
        for (n in 0..1) if (!ok[n] && !halt()) { lap("again$n"); done[n].delete(); one(n) }
        lap("marked")
        if (!ok[0] || !ok[1]) return no("ends ${ok[0]} ${ok[1]}")
        val list = File(dir, "list.txt")
        list.writeText("ffconcat version 1.0\nfile a.mp4\nduration ${s(k1)}\nfile p1.mp4\nduration ${s(k2 - k1)}\nfile b.mp4\nduration ${s(dUs - k2)}\n")
        val joined = ffmpeg(listOf("-f", "concat", "-safe", "0", "-i", list.absolutePath, "-i", f.absolutePath, "-map", "0:v:0", "-map", "1:a?",
            "-c", "copy", "-video_track_timescale", "90000", dst.absolutePath)) && good(dst, i)
        lap("joined"); android.util.Log.i("OwoTik", "mark ends, ms:$log; ends ${k1 / 1000} + ${(dUs - k2) / 1000} ms of video")
        val o = if (joined) info(dst) else null
        return if (!joined) no("join") else if (o?.w != i.w || o.h != i.h) no("size ${o?.w}x${o?.h}") else inStep(dst, listOf(k1, mid, k2)) || no("out of step")
    }
    /** rough seconds of work per second of video, same size of picture: ffmpeg on the processor, Media3 on the video chip (KL5, 1080p) */
    private const val SOFT = 1.6; private const val CHIP = 0.43
    private fun pictures(f: File): Int {
        val x = android.media.MediaExtractor()
        try { x.setDataSource(f.absolutePath); x.selectTrack((0 until x.trackCount).first { x.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)!!.startsWith("video/") })
            var n = 0; while (x.sampleTime >= 0) { n++; if (!x.advance()) break }; return n
        } finally { x.release() }
    }
    /** the untouched part must sit exactly where it sat in the original, or sound and picture drift apart */
    private fun inStep(out: File, keys: List<Long>): Boolean {
        val x = android.media.MediaExtractor()
        try {
            x.setDataSource(out.absolutePath)
            val v = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)!!.startsWith("video/") } ?: return false
            // the middle has no "turn me" tag, so the joined file must not have one either
            val mf = x.getTrackFormat(v); if (mf.containsKey(android.media.MediaFormat.KEY_ROTATION) && mf.getInteger(android.media.MediaFormat.KEY_ROTATION) != 0) {
                android.util.Log.w("OwoTik", "mark ends: the middle would be turned"); return false }
            x.selectTrack(v)
            for (k in keys) { x.seekTo(k, android.media.MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                if (kotlin.math.abs(x.sampleTime - k) > 5_000) { android.util.Log.w("OwoTik", "mark ends: out of step at $k (${x.sampleTime})"); return false } }
            return keys.isNotEmpty()
        } finally { x.release() }
    }

    // ---------------------------------------------------------------- adding it
    private fun ffmpeg(args: List<String>): Boolean {
        val ff = YoutubeDL::class.java.getDeclaredField("ffmpegPath").apply { isAccessible = true }.get(YoutubeDL) as File
        val ld = YoutubeDL::class.java.getDeclaredField("ENV_LD_LIBRARY_PATH").apply { isAccessible = true }.get(YoutubeDL) as String
        val pb = ProcessBuilder(listOf(ff.absolutePath, "-y", "-loglevel", "error") + args).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = ld
        val pr = pb.start(); val watch = kotlin.concurrent.thread { try { while (!pr.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (halt()) pr.destroy() } catch (_: InterruptedException) {} }
        val said = try { pr.inputStream.bufferedReader().readText() } catch (_: java.io.IOException) { "" } finally { watch.join(2000) }
        return (pr.waitFor() == 0).also { if (!it) android.util.Log.w("OwoTik", "ffmpeg ${pr.exitValue()}: ${said.takeLast(400)}") }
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
    /** one video at a time (the chip and the memory are shared); [stop] = the download was cancelled: drop everything, [f] comes back untouched */
    fun apply(c: Context, f: File, stop: () -> Boolean = { false }, progress: (Float) -> Unit = {}): File {
        if (!on(c)) return f
        while (!turn.tryLock(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (stop()) return f
        halt = stop
        try { return applyNow(c, f, progress) } finally { halt = { false }; turn.unlock() }
    }
    private val turn = java.util.concurrent.locks.ReentrantLock()
    @Volatile private var halt: () -> Boolean = { false }

    private fun applyNow(c: Context, f: File, progress: (Float) -> Unit): File {
        val dir = File(c.cacheDir, "mark-" + System.nanoTime())
        val dst = File(f.parentFile, f.nameWithoutExtension + ".owo.mp4")
        try {
            val i = info(f) ?: return f
            if (i.ms > MAX_MS) return f                                     // long videos: saved as they are (STAR, 2026-12-23)
            val dark = darkFor(f, i)
            // fast way first: Media3 on the phone's own video chip (long 1080p too); the old ways only if it fails
            val m0 = System.currentTimeMillis()
            if (ENDS && try { ends(c, f, dst, i, dark, dir, progress) } catch (e: Throwable) { android.util.Log.w("OwoTik", "mark ends", e); false }) {
                android.util.Log.i("OwoTik", "mark ends: ${i.w}x${i.h} ${i.ms / 1000}s in ${System.currentTimeMillis() - m0} ms, ${dst.length() / 1024} KB")
                val final = File(f.parentFile, f.nameWithoutExtension + ".mp4")
                f.delete(); if (!dst.renameTo(final)) return dst
                return final
            }
            dst.delete(); if (halt()) return f
            if (try { media3(c, f, dst, i, dark, progress).also { android.util.Log.i("OwoTik", "mark: ${i.w}x${i.h} ${i.ms / 1000}s rate $RATE in ${System.currentTimeMillis() - m0} ms ok=$it ${dst.length() / 1024} KB") } } catch (e: Throwable) { android.util.Log.w("OwoTik", "mark (media3)", e); false }) {
                val final = File(f.parentFile, f.nameWithoutExtension + ".mp4")
                f.delete(); if (!dst.renameTo(final)) return dst
                return final
            }
            dst.delete(); if (halt()) return f
            dir.mkdirs()
            val d = i.ms / 1000f
            val (fd, rw, _) = frames(c, i.w, dir, d, dark)
            val os = "%.3f".format(java.util.Locale.US, d - tailLen - 0.1f)
            // intro (repeats its last frame = the resting face) until the outro starts, then the outro frames on top
            fun base(pix: String) = listOf("-i", f.absolutePath, "-framerate", "$FPS", "-i", File(fd, "f%03d.png").absolutePath,
                "-framerate", "$FPS", "-itsoffset", os, "-i", File(fd, "o%03d.png").absolutePath,
                "-filter_complex", "[0:v][1:v]overlay=${i.w - rw}:0:eof_action=repeat:format=yuv420:enable='lt(t,$os)'[a];" +
                    "[a][2:v]overlay=${i.w - rw}:0:eof_action=repeat:format=yuv420:enable='gte(t,$os)',format=$pix[v]", "-map", "[v]", "-map", "0:a?")
            val tail = listOf("-c:a", "copy", "-movflags", "+faststart", dst.absolutePath)
            val rate = max(1_500_000, (i.bps * 0.9).toInt()).coerceAtMost(12_000_000)
            // the phone's video chip (fast) where ffmpeg can reach it; fails in ~1 s on phones where it can't (e.g. TECNO KL5)
            var ok = ffmpeg(base("nv12") + listOf("-c:v", "h264_mediacodec", "-ndk_codec", "1", "-b:v", "$rate") + tail) && good(dst, i)
            val est = i.w.toDouble() * i.h / (480 * 864) * 0.31 * (i.ms / 1000.0)
            if (!ok && !halt() && i.ms > 0 && est <= SW_BUDGET_S)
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
