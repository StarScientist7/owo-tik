package com.owo.tik

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlin.concurrent.thread

/** One file read in 1 MB pieces, never as one endless request: YouTube slows those down, and on mobile data
 *  a preview closed early must not have pulled in more than the part that was played. */
private class Pieces(private val up: DefaultHttpDataSource, private val size: Long) : DataSource {
    private var spec: DataSpec? = null
    private var pos = 0L; private var end = 0L; private var left = 0L; private var open = false

    override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
    override fun getUri(): Uri? = up.uri ?: spec?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders

    override fun open(s: DataSpec): Long {
        spec = s; pos = s.position
        if (size <= 0) { open = true; left = Long.MAX_VALUE; end = Long.MAX_VALUE; return up.open(s) }   // size unknown: one plain request
        end = if (s.length != C.LENGTH_UNSET.toLong()) minOf(size, pos + s.length) else size
        left = 0L
        if (pos < end) next()                      // fail here, not on the first read, so the player sees the real error
        return (end - pos).coerceAtLeast(0L)
    }
    private fun next() {
        shut()
        val n = minOf(PIECE, end - pos)
        open = true
        up.open(spec!!.buildUpon().setPosition(pos).setLength(n).build()); left = n
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        if (left <= 0) next()
        val n = up.read(b, off, minOf(len.toLong(), left).toInt())
        if (n == C.RESULT_END_OF_INPUT) {
            if (size <= 0) return n
            throw java.io.EOFException("piece ended early at $pos of $end")
        }
        pos += n; if (size > 0) left -= n
        return n
    }
    private fun shut() { if (open) { open = false; up.close() } }
    override fun close() = shut()
    private companion object { const val PIECE = 1024L * 1024 }
}

/**
 * PREVIEW: hear the song / watch the video (about 480p, normal sound) before spending data on the whole thing.
 * Opens over the search results, so closing it goes straight back to them.
 * onGet(peek): Download was tapped; peek = the details when they are ready, null = not yet (use the usual card).
 */
class Preview(private val a: Activity, private val kind: String, private val hit: Tik.Hit, cover: Bitmap?,
              private val onGet: (Tik.Peek?) -> Unit) {
    private val job = "peek-" + System.nanoTime()
    private val sheet = a.openSheet()
    private val dlg = sheet.first
    private var player: ExoPlayer? = null
    private var peek: Tik.Peek? = null
    private var again = false                       // fresh links were already fetched once
    private var dragging = false
    private var closed = false
    private var away = false                        // TIK is not in front right now
    private var dataOk = Tik.isMetered(a)           // opened on mobile data = they already said yes to it

    private val art = MediaArt(a, kind).apply { bmp = cover; spinning = true }
    /** OWO on the dance floor, either side of the record. Only drawn while this window is open: downloads never wait for him */
    private val owo = if (kind != "audio") null else Owo(a).apply {
        scene(floors = { val w = art.width.toFloat(); val h = art.height.toFloat(); val side = (w - h) / 2; val g = h - a.dp(8f)
            if (side <= 0f) emptyList() else listOf(android.graphics.RectF(0f, 0f, side, g), android.graphics.RectF(w - side, 0f, w, g)) },
            hide = { null }, memories = { emptyList() })
        song = { o -> ears?.now(o) == true }
    }
    private val ears = if (kind == "audio") Ears(a) else null          // so he dances to this song, not to a clock
    private val tv = TextureView(a).apply { alpha = 0f }
    private val stage = FrameLayout(a)
    private val now = a.label("0:00", 12.5f, Pal.muted)
    private val len = a.label(Tik.fmtTime(hit.dur), 12.5f, Pal.muted)
    private val note = a.hand("cueing it up… give OWO a few seconds", 18f, Pal.muted).apply { gravity = Gravity.CENTER }
    private val play: TextView = a.btn("Loading…", Btn.OUTLINE) { toggle() }.apply { isEnabled = false; alpha = 0.5f }
    private val get: TextView = a.btn("Download", Btn.RED) { val p = peek; close(); onGet(p) }
    private val bar = SeekBar(a).apply {
        max = 1000; isEnabled = false
        progressTintList = ColorStateList.valueOf(Pal.red); thumbTintList = ColorStateList.valueOf(Pal.red)
        secondaryProgressTintList = ColorStateList.valueOf(alpha(Pal.red, 0.35f))
        progressBackgroundTintList = ColorStateList.valueOf(alpha(Pal.ink, 0.25f))
        contentDescription = "Where you are in the preview"
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            // Wi-Fi dropped and mobile data took over: stop until they say so
            if (!dataOk && p.playWhenReady && Tik.isMetered(a)) { p.pause(); note.text = "you're on mobile data now: Play carries on with it"; dataOk = true }
            if (p.duration > 0) {
                if (!dragging) { bar.progress = (p.currentPosition * 1000 / p.duration).toInt(); now.text = Tik.fmtTime((p.currentPosition / 1000).toInt()) }
                bar.secondaryProgress = (p.bufferedPosition * 1000 / p.duration).toInt()
            }
            stage.postDelayed(this, 400)
        }
    }

    fun open() {
        val box = sheet.second
        box.addView(a.hand(if (kind == "audio") "have a listen 🎧" else "have a look 🎬", 26f, Pal.red))
        stage.clipToOutline = true
        stage.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, a.dp(16f))
        }
        stage.addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
        if (kind == "video") stage.addView(tv, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
        owo?.let { o -> stage.addView(o, FrameLayout.LayoutParams(MATCH, MATCH)); o.postDelayed({ o.enter(from = -a.dp(26f)) }, 450) }
        stage.setOnClickListener { toggle() }
        box.addView(stage, lin(MATCH, a.dpi(190)).apply { topMargin = a.dpi(12) })
        box.addView(a.label(hit.title, 16f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
            lin(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        if (hit.who.isNotBlank()) box.addView(a.label(hit.who, 13f, Pal.muted).apply { gravity = Gravity.CENTER; maxLines = 1 }, lin(MATCH, WRAP))
        val row = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(now); row.addView(bar, lin(0, WRAP, 1f)); row.addView(len)
        box.addView(row, lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        box.addView(note, lin(MATCH, WRAP).apply { topMargin = a.dpi(2) })
        val acts = LinearLayout(a)
        acts.addView(play, lin(0, WRAP, 1f).apply { rightMargin = a.dpi(10) })
        get.maxLines = 1; get.setPadding(a.dpi(10), get.paddingTop, a.dpi(10), get.paddingBottom)     // "Download ≈ 53.2 MB" on one line
        acts.addView(get, lin(0, WRAP, 1.8f))
        box.addView(acts, lin(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        box.addView(a.label("Back to the results", 15f, Pal.muted).apply { gravity = Gravity.CENTER; setPadding(0, a.dpi(14), 0, a.dpi(2)); setOnClickListener { close() } }, lin(MATCH, WRAP))
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) player?.let { now.text = Tik.fmtTime((it.duration.coerceAtLeast(0) * v / 1000 / 1000).toInt()) } }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; player?.let { if (it.duration > 0) it.seekTo(it.duration * s.progress / 1000) } }
        })
        dlg.setOnDismissListener { release() }
        dlg.show()
        load(fresh = false, at = 0L)
    }

    fun pause() { away = true; player?.pause() }
    fun back() {
        away = false
        // coming back while paused: Android threw the last picture away, so draw it again (already loaded, no data)
        if (kind == "video") stage.postDelayed({ player?.let { if (!it.playWhenReady) it.seekTo(it.currentPosition + 40) } }, 350)   // +40 ms: a jump to the very same spot is ignored
    }
    fun close() { if (dlg.isShowing) dlg.dismiss() else release() }

    private fun release() {
        if (closed) return
        closed = true
        stage.removeCallbacks(tick); stage.removeCallbacks(slow); art.spinning = false; owo?.party = false
        player?.release(); player = null
        thread { Tik.cancel(job) }                  // still asking the site? stop that too
    }

    /** ten seconds without an answer: say who is slow, so it doesn't look frozen */
    private val slow = Runnable { note.text = "${Tik.siteName(hit.url)} is being slow… OWO's still on it" }

    private fun load(fresh: Boolean, at: Long) { stage.postDelayed(slow, 10_000); thread {
        if (BuildConfig.DEBUG && testDelay > 0) Thread.sleep(testDelay)                             // test copy: a slow day at the site
        val p = if (BuildConfig.DEBUG && hit.url.startsWith("http://127.0.0.1"))                    // test copy: a song from the computer, over the cable
            Tik.Peek(Tik.Probe(null, hit.dur, null, "", hit.title), null, Tik.Stream(hit.url, emptyMap(), -1))
        else Tik.peek(a.applicationContext, kind, hit.url, job, fresh)
        a.runOnUiThread {
            stage.removeCallbacks(slow)
            if (closed || a.isDestroyed) return@runOnUiThread
            if (p == null || p.probe.err.isNotBlank()) { sorry(p?.probe?.err?.let { Tik.why(it, hit.url).second }); return@runOnUiThread }
            peek = p
            get.text = listOfNotNull("Download", p.probe.bytes?.let { "≈ " + Tik.fmtSize(it) }).joinToString(" ")
            if (p.sound == null && p.picture == null) sorry(null) else start(p, at)
        }
    } }

    private fun sorry(why: String?) {
        art.spinning = false; owo?.party = false; play.text = "No preview"; play.isEnabled = false; play.alpha = 0.5f
        note.text = why ?: if (peek != null) "no preview for this one, but Download still works" else "couldn't open a preview just now"
    }

    private fun source(s: Tik.Stream): MediaSource {
        val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)
            .setAllowCrossProtocolRedirects(false).setDefaultRequestProperties(s.headers)
        s.headers["User-Agent"]?.let { http.setUserAgent(it) }
        return ProgressiveMediaSource.Factory { Pieces(http.createDataSource(), s.bytes) }.createMediaSource(MediaItem.fromUri(s.url))
    }

    private fun start(p: Tik.Peek, at: Long) {
        val x = player ?: (ears?.let { ExoPlayer.Builder(a, it) } ?: ExoPlayer.Builder(a))
            // stay about 20 s ahead, no more: whatever isn't watched isn't paid for
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 20_000, 1_000, 2_500).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(if (kind == "audio") C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)   // other music pauses politely
            .setHandleAudioBecomingNoisy(true)      // earphones pulled out: pause
            .build().also { player = it; it.addListener(watch); if (kind == "video") it.setVideoTextureView(tv) }
        val parts = listOfNotNull(p.picture, p.sound).map { source(it) }
        x.setMediaSource(if (parts.size == 1) parts[0] else MergingMediaSource(*parts.toTypedArray()), at)
        x.playWhenReady = !away                     // left the app while it loaded: wait for Play
        x.prepare()
        play.isEnabled = true; play.alpha = 1f; bar.isEnabled = true
        stage.removeCallbacks(tick); stage.post(tick)
    }

    private val watch = object : Player.Listener {
        override fun onEvents(p: Player, e: Player.Events) {
            val ended = p.playbackState == Player.STATE_ENDED
            play.text = if (ended) "Again" else if (p.playWhenReady) "Pause" else "Play"
            art.spinning = p.isPlaying || p.playbackState == Player.STATE_BUFFERING
            owo?.party = p.isPlaying
            if (p.playerError == null && !(dataOk && !p.playWhenReady)) note.text = when {
                p.playbackState == Player.STATE_BUFFERING -> "loading…"
                ended -> "that's the whole thing. Keep it?"
                else -> if (kind == "video") "a lighter copy: the download is sharper" else ""
            }
        }
        override fun onVideoSizeChanged(v: VideoSize) {
            if (v.width <= 0 || v.height <= 0 || stage.width <= 0) return
            val r = v.width * v.pixelWidthHeightRatio / v.height
            // the picture's own shape, never stretched; tall clips stay short enough to keep Download on screen
            val h = minOf(stage.width / r, a.resources.displayMetrics.heightPixels * 0.42f)
            stage.layoutParams = stage.layoutParams.apply { height = h.toInt() }
            tv.layoutParams = FrameLayout.LayoutParams((h * r).toInt(), h.toInt(), Gravity.CENTER)
        }
        override fun onRenderedFirstFrame() { tv.animate().alpha(1f).setDuration(250).start(); art.visibility = View.INVISIBLE; stage.setBackgroundColor(Color.BLACK) }
        override fun onPlayerError(e: PlaybackException) {
            Log.w("OwoTik", "preview", e)
            val p = player ?: return
            if (again) { sorry(null); return }
            again = true                            // a site sometimes hands out links that stop early: ask once for new ones, go on from here
            note.text = "loading…"
            load(fresh = true, at = p.currentPosition)
        }
    }

    private fun toggle() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> { p.seekTo(0); p.play() }
            p.playWhenReady -> p.pause()
            else -> p.play()
        }
    }
    companion object { var testDelay = 0L }
}
