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

    /** draws the overlay frames for a W-wide video; returns (frame folder, region width, region height) */
    private fun frames(c: Context, W: Int, dir: File): Triple<File, Int, Int> {
        Fonts.load(c)
        val ih = max(14, (0.052f * W).roundToInt()); val margin = (0.045f * W).roundToInt(); val pad = max(4, ih / 5)   // ih: STAR picked "C" (69% of the first size)
        val src = BitmapFactory.decodeResource(c.resources, R.drawable.owo_mark)
        val mark = Bitmap.createScaledBitmap(src, (src.width * ih.toFloat() / src.height).roundToInt(), ih, true)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Fonts.bold; textSize = ih * 0.62f }
        val b = Rect(); tp.getTextBounds("OWO TIK", 0, 7, b)
        val name = Bitmap.createBitmap(b.width() + 4, b.height() + 4, Bitmap.Config.ARGB_8888)
        Canvas(name).drawText("OWO TIK", 2f - b.left, 2f - b.top, tp)
        val gap = (ih * 0.22f).roundToInt()
        val rw = min(W, mark.width + gap + name.width + margin + 2 * pad); val rh = margin + ih + 2 * pad
        val R = rw - margin; val top = margin
        val layer = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888); val lc = Canvas(layer)
        val out = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888); val oc = Canvas(out)
        val blur = Paint().apply { maskFilter = BlurMaskFilter(max(2f, ih / 12f), BlurMaskFilter.Blur.NORMAL) }
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; alpha = (0.35f * 255).toInt() }
        val fade = Paint(Paint.FILTER_BITMAP_FLAG)
        val n = (FPS * SECS).toInt()
        for (fi in 0 until n) {
            val t = fi / FPS.toFloat(); val o = outAmount(t)
            layer.eraseColor(0)
            val mx = R - mark.width - (gap + name.width) * o; val edge = mx + mark.width
            val nx = edge + gap - (name.width + gap) * (1 - o)
            lc.save(); lc.clipRect(RectF(edge, 0f, rw.toFloat(), rh.toFloat()))          // the name only shows right of the face (the mask)
            lc.drawBitmap(name, nx, top + (ih - name.height) / 2f, null); lc.restore()
            lc.drawBitmap(mark, mx, top.toFloat(), null)
            out.eraseColor(0)
            val off = IntArray(2); val sa = layer.extractAlpha(blur, off)
            fade.alpha = (opacity(t) * 255).roundToInt()
            oc.saveLayerAlpha(0f, 0f, rw.toFloat(), rh.toFloat(), fade.alpha)
            oc.drawBitmap(sa, off[0].toFloat(), off[1].toFloat(), shadow); oc.drawBitmap(layer, 0f, 0f, null)
            oc.restore(); sa.recycle()
            FileOutputStream(File(dir, "f%03d.png".format(fi))).use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return Triple(dir, rw, rh)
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
    fun apply(c: Context, f: File): File {
        if (!on(c)) return f
        val dir = File(c.cacheDir, "mark-" + System.nanoTime())
        val dst = File(f.parentFile, f.nameWithoutExtension + ".owo.mp4")
        try {
            val i = info(f) ?: return f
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
