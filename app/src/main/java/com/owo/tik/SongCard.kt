package com.owo.tik

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * SONG CARD: up to 40 seconds of a saved song as a tall video for Status: the record turns, the cover sits in its middle, OWO dances to the
 * song's own beat. Made on the phone, no internet. The liveliest 40 seconds are picked by loudness (usually the chorus).
 * A VIDEO keeps its own picture: its best 40 seconds, with a small OWO dancing in the corners.
 */
object SongCard {
    const val W = 720; const val H = 1280; private const val FPS = 24; const val SECS = 40
    private const val SR = 11025; private const val LOOK = 600            // the first 10 minutes are enough to find the chorus
    private const val RX = 360f; private const val RY = 430f; private const val RR = 270f; private const val FLOOR = 905f

    private val live: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** the finished video in the card folder, or null (stopped, or something about the song didn't work) */
    fun make(c: Context, uri: Uri, title: String, video: Boolean, stop: () -> Boolean, progress: (Float) -> Unit): File? {
        val id = java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(java.util.Date()); live += id         // a cancelled run may still be tidying up: each has its own folder and name
        File(c.cacheDir, "songcard").listFiles()?.forEach { if (it.name !in live) it.deleteRecursively() }          // left behind when Android closed TIK midway
        val dir = File(c.cacheDir, "songcard/$id").apply { mkdirs() }
        val out = File(Spread.cards(c), if (video) "OWO-TIK-video-$id.mp4" else "OWO-TIK-song-$id.mp4")
        try {
            val t0 = System.currentTimeMillis()
            val song = File(dir, "song"); (c.contentResolver.openInputStream(uri) ?: return null).use { i -> song.outputStream().use { o -> val buf = ByteArray(1 shl 18); while (true) { if (stop()) return null; val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n) } } }
            if (video) return if (clip(c, song, out, stop, progress) && !stop()) out.also { android.util.Log.i("OwoTik", "video clip: done in ${System.currentTimeMillis() - t0} ms, ${it.length() / 1024} KB") } else { out.delete(); null }
            var cover: Bitmap? = null; var who = ""
            try { val r = MediaMetadataRetriever(); r.setDataSource(song.path); cover = r.embeddedPicture?.let { small(it) }; who = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(); r.release() } catch (_: Exception) {}
            val pcm = hear(song, stop) ?: return null; if (stop()) return null
            val secs = min(SECS.toFloat(), pcm.size / SR.toFloat()); if (secs < 3f) return null
            val from = best(pcm, secs)
            val g = ears(pcm, from, secs)
            progress(0.06f)
            if (!film(c, song, title, who, cover, g, from, secs, out, stop) { progress(0.06f + 0.94f * it) } || stop()) { out.delete(); return null }
            android.util.Log.i("OwoTik", "song card: $secs s from $from in ${System.currentTimeMillis() - t0} ms, ${out.length() / 1024} KB")
            return out
        } catch (e: Throwable) { android.util.Log.w("OwoTik", "song card", e); out.delete(); return null }              // also when a small phone runs out of memory
        finally { dir.deleteRecursively(); live -= id }
    }

    private fun small(b: ByteArray): Bitmap? { val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(b, 0, b.size, o)
        o.inSampleSize = 1; while (min(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= 480) o.inSampleSize *= 2
        o.inJustDecodeBounds = false; return BitmapFactory.decodeByteArray(b, 0, b.size, o) }

    /** the song as plain sound, one channel, small */
    private fun hear(f: File, stop: () -> Boolean): ShortArray? {
        val pr = Tik.ffmpeg("-t", "$LOOK", "-i", f.path, "-map", "0:a:0", "-ac", "1", "-ar", "$SR", "-f", "s16le", "-").redirectErrorStream(false).redirectError(File("/dev/null")).start()
        val o = java.io.ByteArrayOutputStream(6 shl 20); val buf = ByteArray(1 shl 16)
        pr.inputStream.use { while (true) { val n = it.read(buf); if (n < 0) break; o.write(buf, 0, n); if (stop()) { pr.destroy(); return null } } }
        pr.waitFor(); val raw = o.toByteArray(); if (raw.size < SR) return null
        return ShortArray(raw.size / 2).also { ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    /** OWO's ears warm up on the 12 seconds before the part, so he's on the beat from the first frame */
    private fun ears(pcm: ShortArray, from: Float, secs: Float): Groove {
        val g = Groove().apply { format(SR, 1) }; val a = min(pcm.size, ((from - 12f).coerceAtLeast(0f) * SR).toInt()); val b = min(pcm.size, ((from + secs + 1f) * SR).toInt()).coerceAtLeast(a)
        g.hear(java.nio.ShortBuffer.wrap(pcm, a, b - a), a * 1_000_000L / SR); return g
    }

    /** where the loudest [secs] seconds start (the first of equals), on a half second */
    fun best(pcm: ShortArray, secs: Float): Float {
        val step = SR / 2; val n = pcm.size / step; val w = (secs * 2).toInt(); if (n <= w) return 0f
        val e = DoubleArray(n) { i -> var s = 0.0; for (k in i * step until (i + 1) * step) s += pcm[k].toDouble() * pcm[k]; s }
        var sum = 0.0; for (i in 0 until w) sum += e[i]
        var top = sum; var at = 0
        for (i in w until n) { sum += e[i] - e[i - w]; if (sum > top * 1.001) { top = sum; at = i - w + 1 } }
        return at / 2f
    }

    private fun lay(s: String, size: Float, color: Int, font: android.graphics.Typeface, lines: Int, w: Int = W - 120): StaticLayout {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = font }
        return StaticLayout.Builder.obtain(s, 0, s.length, p, w).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(lines).setEllipsize(android.text.TextUtils.TruncateAt.END).setLineSpacing(0f, 1.05f).setIncludePad(false).build()
    }
    private fun StaticLayout.at(c: Canvas, y: Float) { c.save(); c.translate((W - width) / 2f, y); draw(c); c.restore() }

    /** everything that doesn't move: the cover, blown up and dimmed, and the words */
    private fun back(title: String, who: String, cover: Bitmap?): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val cv = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        cv.drawColor(0xFF1B1412.toInt())
        if (cover != null) {
            val s = min(cover.width, cover.height); val sq = Bitmap.createBitmap(cover, (cover.width - s) / 2, (cover.height - s) / 2, s, s)
            var soft = sq; for (n in intArrayOf(96, 24, 9)) soft = Bitmap.createScaledBitmap(soft, n, n, true)
            for (n in intArrayOf(24, 96, 320)) soft = Bitmap.createScaledBitmap(soft, n, n, true)                         // small steps: soft colours, no squares
            cv.drawBitmap(soft, null, RectF((W - H) / 2f, 0f, (W + H) / 2f, H.toFloat()), p)
        } else { p.shader = LinearGradient(0f, 0f, W.toFloat(), H.toFloat(), 0xFFFF5A3C.toInt(), 0xFF5B1F6B.toInt(), Shader.TileMode.CLAMP); cv.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p); p.shader = null }
        p.shader = LinearGradient(0f, 0f, 0f, H.toFloat(), intArrayOf(0x8C000000.toInt(), 0x59000000, 0xD9000000.toInt()), floatArrayOf(0f, .45f, .8f), Shader.TileMode.CLAMP); cv.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p); p.shader = null
        val name = title.ifBlank { "A song worth keeping" }; val by = who.takeIf { it.isNotBlank() && !name.contains(it, ignoreCase = true) }      // "Artist - Song" says it already
        var t = lay(name, 46f, Color.WHITE, Fonts.bold, 2); val tight = t.lineCount > 1 && by != null
        if (tight) t = lay(name, 38f, Color.WHITE, Fonts.bold, 2)                                                       // two lines and an artist: all of it stays above the progress line
        t.at(cv, 940f); if (by != null) lay(by, if (tight) 26f else 30f, 0xCCFFFFFF.toInt(), Fonts.medium, 1).at(cv, 940f + t.height + if (tight) 4f else 10f)
        lay("Saved with OWO TIK", 38f, 0xFFF2B33D.toInt(), Fonts.hand, 1).at(cv, 1122f)
        lay("free  ·  starscientist7.github.io/owo", 22f, 0xB3FFFFFF.toInt(), Fonts.medium, 1).at(cv, 1168f)
        disc(cv)
        return b
    }

    /** the record itself: its shine comes from a lamp that doesn't move, so only the label has to turn */
    private fun disc(cv: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0x66000000; cv.drawCircle(RX, RY + 14f, RR + 6f, p); p.color = 0xFF0D0D0D.toInt(); cv.drawCircle(RX, RY, RR, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; var r = RR * .56f; while (r < RR * .97f) { p.color = 0x1FFFFFFF; cv.drawCircle(RX, RY, r, p); r += 7f }
        p.color = Color.WHITE; p.shader = android.graphics.SweepGradient(RX, RY, intArrayOf(0, 0x40FFFFFF, 0, 0, 0x40FFFFFF, 0, 0), floatArrayOf(0f, .1f, .2f, .5f, .6f, .7f, 1f)); p.strokeWidth = RR * .42f; cv.drawCircle(RX, RY, RR * .765f, p); p.shader = null
        p.strokeCap = Paint.Cap.ROUND; p.color = 0xFFE9E6DF.toInt(); p.strokeWidth = 9f                    // the arm
        cv.drawLine(650f, 128f, 640f, 330f, p); cv.drawLine(640f, 330f, 556f, 470f, p); p.style = Paint.Style.FILL; cv.drawCircle(650f, 128f, 26f, p); p.color = 0xFF2B2B2B.toInt(); cv.drawCircle(650f, 128f, 11f, p)
        cv.save(); cv.rotate(31f, 556f, 470f); p.color = 0xFFFF5A3C.toInt(); cv.drawRoundRect(542f, 456f, 570f, 500f, 6f, 6f, p); cv.restore()
        p.color = 0x40FFFFFF; cv.drawRoundRect(60f, 1096f, 660f, 1102f, 3f, 3f, p)
    }
    /** the middle of the record: the song's cover, or TIK's red label */
    private fun label(cover: Bitmap?): Bitmap {
        val l = RR * .52f; val s = (l * 2).toInt(); val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val cv = Canvas(b); val m = s / 2f; val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (cover != null) { val q = min(cover.width, cover.height).toFloat(); p.shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setTranslate(-(cover.width - q) / 2, -(cover.height - q) / 2); postScale(s / q, s / q) }) }; cv.drawCircle(m, m, m - 1, p); p.shader = null
        } else { p.color = 0xFFFF5A3C.toInt(); cv.drawCircle(m, m, m - 1, p); p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.typeface = Fonts.bold; p.textSize = 40f; cv.drawText("OWO TIK", m, m * .6f, p) }
        p.color = 0xFF0D0D0D.toInt(); cv.drawCircle(m, m, 13f, p); p.color = 0xFFF2F0EB.toInt(); cv.drawCircle(m, m, 6f, p)
        return b
    }

    private fun film(c: Context, song: File, title: String, who: String, cover: Bitmap?, g: Groove, from: Float, secs: Float, out: File, stop: () -> Boolean, progress: (Float) -> Unit): Boolean {
        Fonts.load(c)
        val label = label(cover); val bg = back(title, who, cover)
        val zoom = 78f / c.dp(13f)                                                         // OWO drawn big: his body is 13 dp in the app
        val owo = Owo(c, film = true).apply { scene({ listOf(RectF(400f / zoom, 0f, 690f / zoom, FLOOR / zoom)) }, { null }, { emptyList() }) }
        var us = 0L; owo.song = { o -> g.at(us, o) }; owo.party = true
        val n = (secs * FPS).toInt(); val l = "%.3f".format(java.util.Locale.US, secs); val end = "%.3f".format(java.util.Locale.US, secs - 1.2f)
        val b = bg.copy(Bitmap.Config.ARGB_8888, true); val cv = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // only what moves is painted again: the label, OWO with his notes, and the line that fills up
        val m = label.width / 2f; val turn = RectF(RX - m - 2, RY - m - 2, RX + m + 2, RY + m + 2); val dance = RectF(300f, 380f, W.toFloat(), 936f); val line = RectF(56f, 1092f, 664f, 1106f)
        fun again(r: RectF) { cv.save(); cv.clipRect(r); cv.drawBitmap(bg, 0f, 0f, null); cv.restore() }
        val raw = ByteBuffer.allocate(W * H * 4)
        val pr = Tik.ffmpeg("-f", "rawvideo", "-pix_fmt", "rgba", "-s", "${W}x$H", "-r", "$FPS", "-i", "-", "-ss", "%.3f".format(java.util.Locale.US, from), "-t", l, "-i", song.path,
            "-map", "0:v:0", "-map", "1:a:0", "-map_metadata", "-1", "-c:v", "libx264", "-preset", "superfast", "-crf", "23", "-pix_fmt", "yuv420p",
            "-af", "afade=t=in:d=0.4,afade=t=out:st=$end:d=1.2", "-c:a", "aac", "-b:a", "160k", "-ac", "2", "-movflags", "+faststart", "-t", l, out.path).start()
        return feed(pr, stop, progress) { pipe, stopped -> for (f in 0 until n) {
            if (stopped()) return@feed false
            us = ((from + f / FPS.toFloat()) * 1e6).toLong()
            again(turn); again(dance); again(line)
            p.color = Color.WHITE; cv.save(); cv.rotate(f * 200f / FPS, RX, RY); cv.drawBitmap(label, RX - m, RY - m, p); cv.restore()        // 33 turns a minute, like the real thing
            cv.save(); cv.clipRect(dance); cv.scale(zoom, zoom); owo.frame(cv, if (f == 0) 0f else 1f / FPS); cv.restore()
            p.color = 0xFFFF5A3C.toInt(); cv.drawRoundRect(60f, 1096f, 60f + 600f * (f + 1) / n, 1102f, 3f, 3f, p)
            raw.rewind(); b.copyPixelsToBuffer(raw); pipe.write(raw.array())
            if (f % 6 == 0) progress(f / n.toFloat())
        }; true } && out.length() > 10_000
    }

    /** hands pictures over on its own thread, up to three ahead, so OWO draws the next one while ffmpeg still chews on the last */
    private class Ahead(private val out: java.io.OutputStream) : java.io.OutputStream() {
        private val spare = java.util.concurrent.ArrayBlockingQueue<ByteArray>(3); private val ready = java.util.concurrent.ArrayBlockingQueue<ByteArray>(4); private var made = 0
        @Volatile private var bad: java.io.IOException? = null
        private val hand = kotlin.concurrent.thread(name = "owo-film") {
            while (true) { val b = ready.take(); if (b.isEmpty()) break
                if (bad == null) try { out.write(b) } catch (e: java.io.IOException) { bad = e }                  // keeps emptying the queue, so nobody waits for a dead ffmpeg
                spare.put(b) } }
        override fun write(b: ByteArray) { bad?.let { throw it }
            val q = spare.poll() ?: if (made < 3) { made++; ByteArray(b.size) } else spare.take()
            System.arraycopy(b, 0, q, 0, b.size); ready.put(q) }
        override fun write(b: Int) = throw UnsupportedOperationException()
        override fun close() { ready.put(ByteArray(0)); hand.join(); out.close(); bad?.let { throw it } }
    }

    /** hands the pictures from [draw] to ffmpeg and waits for it; true = it finished happily */
    private fun feed(pr: Process, stop: () -> Boolean, progress: (Float) -> Unit, draw: (java.io.OutputStream, () -> Boolean) -> Boolean): Boolean {
        val said = StringBuilder(); val ear = kotlin.concurrent.thread { try { pr.inputStream.bufferedReader().forEachLine { said.append(it).append('\n') } } catch (_: Exception) {} }
        try {
            if (!Ahead(pr.outputStream).use { draw(it, stop) }) return false
            while (!pr.waitFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (stop()) return false
            ear.join(1000); if (pr.exitValue() != 0) android.util.Log.w("OwoTik", "song card: $said")
            progress(1f); return pr.exitValue() == 0
        } catch (e: java.io.IOException) { ear.join(500); android.util.Log.w("OwoTik", "song card pipe: $said", e); return false }
        finally { if (pr.isAlive) pr.destroyForcibly() }                                  // a polite stop kept packing the cancelled film to its end
    }

    private fun f3(x: Float) = "%.3f".format(java.util.Locale.US, x)

    /** OWO in the bottom corners of a [w] x [h] video: he lives in a strip [sh] high that starts [top] pixels down */
    private class Dancer(c: Context, private val w: Int, h: Int, g: Groove?, private val from: Float) {
        private val body = min(w, h) * .066f; private val zoom = body / c.dp(13f); private val side = min(body * 5f, w / 2f)
        private val floor = if (h > w * 1.6f) h * .84f else h - body * .3f               // tall ones fill the Status screen, and WhatsApp writes the caption over the bottom
        val sh = min(h, (body * 8.4f).toInt() / 2 * 2); val top = (floor + body * .3f - sh).toInt().coerceIn(0, h - sh) / 2 * 2
        private var us = 0L
        private val y = (floor - top) / zoom                                              // worked out here: inside apply {}, "top" would be OWO's own
        private val owo = Owo(c, film = true).apply { calm = true
            scene({ listOf(RectF((w - side) / zoom, 0f, w / zoom, this@Dancer.y), RectF(0f, 0f, side / zoom, this@Dancer.y)) }, { null }, { emptyList() })
            song = { o -> g != null && g.at(us, o) }; party = true }
        /** just him: a window [win] wide that walks along with him, so the chip gets a small picture instead of a whole strip */
        val win = min(w, (body * 6.4f).toInt() / 2 * 2); var left = 0; private set
        fun near(cv: Canvas, f: Int) { us = ((from + f / FPS.toFloat()) * 1e6).toLong(); val dt = if (f == 0) 0f else 1f / FPS
            if (f == 0) owo.frame(Canvas(), 0f)                                          // finds his place first
            left = (owo.spot * zoom - win / 2f).toInt().coerceIn(0, w - win)
            cv.save(); cv.clipRect(0, 0, win, sh); cv.translate(-left.toFloat(), 0f); cv.scale(zoom, zoom); owo.frame(cv, dt); cv.restore() }
        fun draw(cv: Canvas, f: Int) { us = ((from + f / FPS.toFloat()) * 1e6).toLong()
            cv.save(); cv.clipRect(0, 0, w, sh); cv.scale(zoom, zoom); owo.frame(cv, if (f == 0) 0f else 1f / FPS); cv.restore() }
    }

    /** a picture laid over the film, painted again 24 times a second */
    private class Layer(private val pic: Bitmap, private val last: Int, private val x: () -> Float, private val y: Float, private val ox: Float, private val oy: Float, private val paint: (Int) -> Unit) : androidx.media3.effect.BitmapOverlay() {
        private var at = -1; private var zero = -1L; var spent = 0L
        override fun getBitmap(us: Long): Bitmap { if (zero < 0) zero = us; val f = ((us - zero) * FPS / 1_000_000).toInt().coerceIn(0, last); while (at < f) paint(++at); return pic }
        override fun getTextureId(us: Long): Int { val a = System.nanoTime(); return super.getTextureId(us).also { spent += System.nanoTime() - a } }
        override fun getOverlaySettings(us: Long): androidx.media3.effect.OverlaySettings = androidx.media3.effect.OverlaySettings.Builder().setBackgroundFrameAnchor(x(), y).setOverlayFrameAnchor(ox, oy).build()
    }
    /** the quick way: the phone's video chip does the filming, TIK only paints OWO. false = do it with ffmpeg instead */
    private fun chip(c: Context, src: File, out: File, w: Int, h: Int, from: Float, secs: Float, g: Groove?, marked: Boolean, stop: () -> Boolean, progress: (Float) -> Unit): Boolean { val mute = File(out.path + ".mute.mp4"); return try {
        val t0 = System.currentTimeMillis(); var drew = 0L; val n = (secs * FPS).toInt()
        val dance = Dancer(c, w, h, g, from); val b = Bitmap.createBitmap(dance.win, dance.sh, Bitmap.Config.ARGB_8888); val cv = Canvas(b)
        val layers = mutableListOf<androidx.media3.effect.TextureOverlay>(Layer(b, n - 1, { 2f * (dance.left + dance.win / 2f) / w - 1f }, 1f - 2f * (dance.top + dance.sh / 2f) / h, 0f, 0f) { f -> val a = System.nanoTime(); b.eraseColor(0); dance.near(cv, f); drew += System.nanoTime() - a })
        if (marked) { val m = Mark.over(c, w, secs, src, from); val mb = Bitmap.createBitmap(m.w, m.h, Bitmap.Config.ARGB_8888); layers += Layer(mb, n - 1, { 1f }, 1f, 1f, 1f) { f -> m.draw(f / FPS.toFloat(), mb) } }
        val fps = try { val x = android.media.MediaExtractor(); x.setDataSource(src.path); val f = (0 until x.trackCount).map { x.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            val v = if (f?.containsKey(android.media.MediaFormat.KEY_FRAME_RATE) == true) f.getInteger(android.media.MediaFormat.KEY_FRAME_RATE) else 30; x.release(); v } catch (_: Exception) { 30 }
        val looks = mutableListOf<androidx.media3.common.Effect>()
        if (fps > 31) looks += androidx.media3.effect.FrameDropEffect.createDefaultFrameDropEffect(30f)
        looks += androidx.media3.effect.Presentation.createForWidthAndHeight(w, h, androidx.media3.effect.Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        looks += androidx.media3.effect.OverlayEffect(com.google.common.collect.ImmutableList.copyOf(layers))
        val part = androidx.media3.common.MediaItem.Builder().setUri(Uri.fromFile(src)).setClippingConfiguration(androidx.media3.common.MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs((from * 1000).toLong()).setEndPositionMs(((from + secs) * 1000).toLong()).build()).build()
        val item = androidx.media3.transformer.EditedMediaItem.Builder(part).setRemoveAudio(true).setEffects(androidx.media3.transformer.Effects(com.google.common.collect.ImmutableList.of<androidx.media3.common.audio.AudioProcessor>(), com.google.common.collect.ImmutableList.copyOf(looks))).build()
        val rate = (3_200_000f * w * h / (720 * 1280)).toInt().coerceIn(900_000, 3_200_000)
        // the chip makes the picture alone and the sound is laid under it after: with both at once the finished pictures wait for the sound in memory (over 1 GB, and the phone closes other apps)
        val ok = Mark.film(c, item, mute, rate, 150_000L, stop) { progress(0.06f + 0.88f * it) } && !stop() && sound(mute, src, out, from, secs, stop)
        val long = if (ok) { val r = MediaMetadataRetriever(); try { r.setDataSource(out.path); (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000f } finally { r.release() } } else 0f
        android.util.Log.i("OwoTik", "video clip by chip: ${w}x$h at $fps fps, $secs s from $from, mark $marked, sound ${g != null}, ok $ok, $long s long, ${System.currentTimeMillis() - t0} ms of which OWO ${drew / 1000000}, painting and handing over ${layers.sumOf { (it as Layer).spent } / 1000000}")
        (ok && kotlin.math.abs(long - secs) < 1f).also { if (!it) out.delete() else progress(1f) }
    } catch (e: Exception) { android.util.Log.w("OwoTik", "video clip by chip", e); out.delete(); false } finally { mute.delete() } }

    /** [film] as it is, with the sound of [src] under it, coming in and leaving softly */
    private fun sound(film: File, src: File, out: File, from: Float, secs: Float, stop: () -> Boolean): Boolean {
        val pr = Tik.ffmpeg("-i", film.path, "-ss", f3(from), "-t", f3(secs), "-i", src.path, "-map", "0:v:0", "-map", "1:a:0?", "-map_metadata", "-1", "-c:v", "copy",
            "-af", "afade=t=in:d=0.3,afade=t=out:st=${f3(secs - 0.8f)}:d=0.8", "-c:a", "aac", "-b:a", "160k", "-ac", "2", "-movflags", "+faststart", "-t", f3(secs), out.path).redirectOutput(File("/dev/null")).start()
        val until = System.currentTimeMillis() + 60_000
        try { while (!pr.waitFor(100, java.util.concurrent.TimeUnit.MILLISECONDS)) if (stop() || System.currentTimeMillis() > until) return false
            return pr.exitValue() == 0 } finally { if (pr.isAlive) pr.destroyForcibly() }
    }

    /** the best part of a video as it is, with OWO in its corners. No sound in it? Then the middle, and he sways */
    private fun clip(c: Context, src: File, out: File, stop: () -> Boolean, progress: (Float) -> Unit): Boolean {
        var w0 = 0; var h0 = 0; var dur = 0f
        val r = MediaMetadataRetriever()
        try { r.setDataSource(src.path); fun k(x: Int) = r.extractMetadata(x)?.toIntOrNull() ?: 0
            w0 = k(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); h0 = k(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT); dur = k(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000f
            if (k(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) { val x = w0; w0 = h0; h0 = x }
        } finally { r.release() }
        if (w0 < 64 || h0 < 64 || dur < 3f) return false
        val z = minOf(1f, 720f / min(w0, h0), 1280f / maxOf(w0, h0)); val w = (w0 * z / 2).toInt() * 2; val h = (h0 * z / 2).toInt() * 2
        val pcm = hear(src, stop); if (stop()) return false
        val secs = min(SECS.toFloat(), dur)
        var from = if (pcm != null && pcm.any { it > 60 }) best(pcm, secs) else (dur - secs) / 2
        val clear = dur >= secs + 6.4f                                                  // room to stay out of the 3 seconds at each end that already carry OWO's mark
        from = if (clear) from.coerceIn(3.2f, dur - secs - 3.2f) else from.coerceIn(0f, dur - secs)
        val g = pcm?.let { ears(it, from, secs) }
        progress(0.06f)
        Fonts.load(c)
        val marked = Mark.on(c) && (clear || dur * 1000 > Mark.MAX_MS)
        if (chip(c, src, out, w / 16 * 16, h / 16 * 16, from, secs, g, marked, stop, progress)) return true
        if (stop()) return false
        val mark = if (marked) Mark.over(c, w, secs, src, from) else null
        val mb = mark?.let { Bitmap.createBitmap(it.w, it.h, Bitmap.Config.ARGB_8888) }
        val dance = Dancer(c, w, h, g, from); val sh = dance.sh; val top = dance.top
        // one see-through picture per moment: OWO's strip, and under it the corner mark; ffmpeg puts each where it belongs
        val fh = sh + (mark?.h ?: 0); val b = Bitmap.createBitmap(w, fh, Bitmap.Config.ARGB_8888); val cv = Canvas(b)
        val px = IntArray(w * fh); val raw = ByteBuffer.allocate(px.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); val ints = raw.asIntBuffer()
        val put = "[0:v]scale=$w:$h:flags=bilinear,setsar=1,format=yuv420p[v];" + if (mark == null) "[v][1:v]overlay=0:$top:format=yuv420[out]" else
            "[1:v]split[a][b];[a]crop=$w:$sh:0:0[o];[b]crop=${mark.w}:${mark.h}:0:$sh[m];[v][o]overlay=0:$top:format=yuv420[x];[x][m]overlay=${w - mark.w}:0:format=yuv420[out]"
        val fades = "afade=t=in:d=0.3,afade=t=out:st=${f3(secs - 0.8f)}:d=0.8"
        val pr = Tik.ffmpeg("-ss", f3(from), "-t", f3(secs), "-i", src.path, "-f", "rawvideo", "-pix_fmt", "rgba", "-s", "${w}x$fh", "-r", "$FPS", "-i", "-",
            "-filter_complex", put, "-map", "[out]", "-map", "0:a:0?", "-map_metadata", "-1", "-fpsmax", "30", "-c:v", "libx264", "-preset", "superfast", "-crf", "23", "-maxrate", "3M", "-bufsize", "6M", "-pix_fmt", "yuv420p",
            "-af", fades, "-c:a", "aac", "-b:a", "160k", "-ac", "2", "-movflags", "+faststart", "-t", f3(secs), out.path).start()
        val n = (secs * FPS).toInt(); var waited = 0L; val began = System.nanoTime()
        val ok = feed(pr, stop, progress = { progress(0.06f + 0.94f * it) }) { pipe, stopped -> for (f in 0 until n) {
            if (stopped()) return@feed false
            b.eraseColor(0); dance.draw(cv, f)
            if (mark != null) { mark.draw(f / FPS.toFloat(), mb!!); cv.drawBitmap(mb, 0f, sh.toFloat(), null) }
            raw.rewind(); b.copyPixelsToBuffer(raw); ints.rewind(); ints.get(px)
            for (i in px.indices) { val v = px[i]; val a = v ushr 24; if (a in 1..254) {                                        // Android darkens see-through pixels in advance, ffmpeg wants them plain; only soft edges need it
                fun u(sh: Int) = minOf(255, ((v ushr sh and 255) * 255 + a / 2) / a) shl sh
                ints.put(i, (a shl 24) or u(16) or u(8) or u(0)) } }
            val t1 = System.nanoTime(); pipe.write(raw.array()); waited += System.nanoTime() - t1
            if (f % 6 == 0) progress(0.06f + 0.94f * f / n)
        }; true }
        android.util.Log.i("OwoTik", "video clip: ${w0}x$h0 -> ${w}x$h, $secs s from $from of $dur, mark ${mark != null}, sound ${pcm != null}, ok $ok, film ${(System.nanoTime() - began) / 1000000} ms of which ffmpeg made us wait ${waited / 1000000}")
        return ok && out.length() > 10_000
    }
}
