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
 * onGet(peek): the red button was tapped; peek = the details when they are ready, null = not yet (use the usual card).
 * [first] = the part already chosen (kept while switching Video <-> Audio); [size] = the download's size when the card knows it better.
 * onSwitch(kind): Video / Audio / Picture was tapped at the top: the next Preview takes over this same sheet (handOver).
 */
class Preview(private val a: Activity, private val kind: String, private val hit: Tik.Hit, private val cover: Bitmap?,
              on: Pair<android.app.Dialog, LinearLayout>? = null, private val onSwitch: ((String) -> Unit)? = null,
              first: Part? = null, private val size: Long? = null, private val back: String = "Back to the results", private val onGet: (Tik.Peek?, Part?) -> Unit) {
    private val job = "peek-" + System.nanoTime()
    private val sheet = on ?: a.openSheet()
    private val dlg = sheet.first
    private var player: ExoPlayer? = null
    private var peek: Tik.Peek? = null
    private var again = false                       // fresh links were already fetched once
    private var dragging = false
    private var closed = false
    private var away = false                        // TIK is not in front right now
    private var shown = false                       // away, but playing on
    private var failed = false
    private var dataOk = Tik.isMetered(a)           // opened on mobile data = they already said yes to it

    private val art = MediaArt(a, kind).apply { bmp = this@Preview.cover; spinning = true }
    /** OWO on the dance floor, either side of the record; over a video he sways in the bottom corners. Only drawn while this window is open: downloads never wait for him */
    private val owo = if (kind == "picture") null else Owo(a).apply {
        calm = kind == "video"
        scene(floors = { val w = stage.width.toFloat(); val h = stage.height.toFloat(); val side = if (calm) a.dp(62f) else (w - h) / 2; val g = h - a.dp(if (calm) 3f else 8f)
            if (side <= 0f) emptyList() else listOf(android.graphics.RectF(0f, 0f, side, g), android.graphics.RectF(w - side, 0f, w, g)) },
            hide = { null }, memories = { emptyList() })
        song = { o -> ears?.now(o) == true }
    }
    private val ears = if (kind != "picture") Ears(a) else null          // so he dances to this song, not to a clock
    private val tv = TextureView(a).apply { alpha = 0f }
    private val stage = FrameLayout(a)
    private val now = a.label("0:00", 12.5f, Pal.muted)
    private val len = a.label(Tik.fmtTime(hit.dur), 12.5f, Pal.muted)
    private val what = when (kind) { "audio" -> "MP3"; "picture" -> "picture"; else -> "video" }
    private val note = a.hand(if (kind == "picture") "fetching the full picture…" else "cueing it up… give OWO a few seconds", 18f, Pal.muted).apply { gravity = Gravity.CENTER }
    private val play: TextView = a.btn("Loading…", Btn.OUTLINE) { toggle() }.apply { isEnabled = false; alpha = 0.5f }
    private val get: TextView = a.btn("Get " + (first?.let { Tik.fmtTime(((it.to - it.from + 500) / 1000).toInt()) } ?: what), Btn.RED) { val p = peek; val c = part?.takeUnless { it.from <= 0 && it.to >= total() - 50 }; close(); onGet(p, c) }      // all of it is not a part
    private val bar = SeekBar(a).apply {
        max = 1000; isEnabled = false
        progressTintList = ColorStateList.valueOf(Pal.red); thumbTintList = ColorStateList.valueOf(Pal.red)
        secondaryProgressTintList = ColorStateList.valueOf(alpha(Pal.red, 0.35f))
        progressBackgroundTintList = ColorStateList.valueOf(alpha(Pal.ink, 0.25f))
        contentDescription = "Where you are in the preview"
    }

    // ---------- JUST A PART ----------
    /** the piece they want, null = the whole thing */
    var part: Part? = first; private set
    private val cutSlot = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
    private val cutLine: TextView = a.label("✂  Just a part of it", 14.5f, Pal.red, Fonts.bold).apply { gravity = Gravity.CENTER; visibility = View.GONE
        setPadding(a.dpi(12), a.dpi(9), a.dpi(12), a.dpi(9)); background = ripple(null, a.dp(18f)); setOnClickListener { cutTapped() } }
    private fun total(): Long = player?.duration?.takeIf { it > 0 } ?: ((peek?.probe?.dur?.takeIf { it > 0 } ?: hit.dur) * 1000L)
    private fun offerCut() {
        if (peek != null && total() < 2 * Trim.LEAST) wholeOnly()
        if (kind == "picture" || peek == null || total() < 2 * Trim.LEAST || cutLine.visibility == View.VISIBLE) return
        cutLine.visibility = View.VISIBLE
        part?.let { p -> val t = total(); trim(if (p.to <= t) p else Part(p.from.coerceAtMost(t - Trim.LEAST), t)) }
        if (cutNow) { cutNow = false; if (part == null) cutTapped() }
    }
    /** came from "Just a part of it" on the card: the handles are there at once */
    var cutNow = false
        // they asked for a part: until its handles are there, the red button would fetch ALL of it (phone test, 2026-12-28)
        set(on) { field = on; get.isEnabled = !on; get.alpha = if (on) 0.5f else 1f; if (on) get.text = "Get your part" }
    /** no part to be had after all: say plainly what the button gets instead */
    private fun wholeOnly() { if (cutNow) { cutNow = false; get.text = listOfNotNull("Get all of it", size?.let { "≈ " + Tik.fmtSize(it) }).joinToString(" ") } }
    private fun cutTapped() {
        if (part != null) { part = null; cutSlot.removeAllViews(); cutLine.text = "✂  Just a part of it"; priced(); return }
        // half a minute from where they are: about a chorus, or one WhatsApp status
        val t = total(); val from = position().coerceIn(0, t - Trim.LEAST) / 100 * 100
        trim(Part(from, minOf(from + 30_000, t)))
    }
    private fun trim(p: Part) {
        part = p; cutSlot.removeAllViews()
        cutSlot.addView(Trim(a, total(), p) { q, start, done -> part = q; priced()
            stage.removeCallbacks(hear); if (done) { hearFrom = if (start) q.from else maxOf(q.from, q.to - 2000); stage.postDelayed(hear, 350) } }, lin(MATCH, WRAP))
        cutLine.text = "Get all of it instead"; priced()
    }
    /** let go of a handle: play from there, so they hear (and see) exactly where it cuts */
    private var hearFrom = 0L
    private val hear = Runnable { player?.let { it.seekTo(hearFrom); if (!away) it.play() } }
    /** the button says what they'd get, and what it costs */
    private fun priced() {
        val pk = peek ?: return; if (cutNow) return; val all = size ?: pk.probe.bytes; val p = part
        if (p == null) { get.text = listOfNotNull("Get $what", all?.let { "≈ " + Tik.fmtSize(it) }).joinToString(" "); cutNote.visibility = View.GONE; return }
        val some = Tik.sendsParts(pk)
        val cost = all?.let { if (some) minOf(it, (it * (p.secs + if (kind == "video") 6 else 2) * 1000 / total().coerceAtLeast(1)).toLong() + if (kind == "video") 600_000 else 250_000) else it }      // + the run-up and the index (measured)
        get.text = listOfNotNull("Get ${Tik.fmtTime(((p.to - p.from + 500) / 1000).toInt())}", cost?.let { "≈ " + Tik.fmtSize(it) }).joinToString(" ")
        cutNote.visibility = if (some) View.GONE else View.VISIBLE
    }
    private val cutNote = a.label("${Tik.siteName(hit.url)} only sends the whole thing, so it uses that much data. You keep just your part.", 12f, Pal.muted).apply { gravity = Gravity.CENTER; visibility = View.GONE }

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            // Wi-Fi dropped and mobile data took over: stop until they say so
            if (!dataOk && p.playWhenReady && Tik.isMetered(a)) { p.pause(); note.text = "you're on mobile data now: Play carries on with it"; dataOk = true; if (shown) ShowService.tell(this@Preview) }
            if (p.duration > 0) {
                if (!dragging) { bar.progress = (p.currentPosition * 1000 / p.duration).toInt(); now.text = Tik.fmtTime((p.currentPosition / 1000).toInt()) }
                bar.secondaryProgress = (p.bufferedPosition * 1000 / p.duration).toInt()
            }
            part?.let { if (p.isPlaying && hearFrom <= p.currentPosition && p.currentPosition >= it.to) p.pause() }      // the end of their part
            stage.postDelayed(this, if (part == null) 400 else 100)
        }
    }

    /** where it is now, so Video and Audio carry on from the same spot */
    fun position() = player?.let { if (it.playbackState == Player.STATE_ENDED) 0L else it.currentPosition } ?: startAt
    private var startAt = 0L                                         // not playing yet (or a picture): the spot it was asked to start from
    /** another kind takes over this sheet: stop, empty it, pass it on. The question to the site may finish: its answer covers both kinds */
    fun handOver(): Pair<android.app.Dialog, LinearLayout>? {
        if (closed || !dlg.isShowing) return null
        dlg.setOnDismissListener(null); release(stopAsking = false)
        sheet.second.run { removeViews(1, childCount - 1) }           // the little handle on top stays
        return sheet
    }

    fun open(at: Long = 0L) {
        startAt = at
        val box = sheet.second
        box.addView(a.hand(when (kind) { "audio" -> "have a listen 🎧"; "picture" -> "the full picture 📸"; else -> "have a look 🎬" }, 26f, Pal.red))
        onSwitch?.let { s -> box.addView(a.kindSwitch(kind, s).first, lin(MATCH, WRAP).apply { topMargin = a.dpi(10) }) }
        stage.clipToOutline = true
        stage.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, a.dp(16f))
        }
        stage.addView(art, FrameLayout.LayoutParams(MATCH, MATCH))
        if (kind == "video") stage.addView(tv, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
        owo?.let { o -> stage.addView(o, FrameLayout.LayoutParams(MATCH, MATCH)); if (kind == "audio") o.postDelayed({ o.enter(from = -a.dp(26f)) }, 450) }
        stage.setOnClickListener { toggle() }
        box.addView(stage, lin(MATCH, a.dpi(190)).apply { topMargin = a.dpi(12) })
        box.addView(a.label(hit.title, 16f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
            lin(MATCH, WRAP).apply { topMargin = a.dpi(12) })
        if (hit.who.isNotBlank()) box.addView(a.label(hit.who, 13f, Pal.muted).apply { gravity = Gravity.CENTER; maxLines = 1 }, lin(MATCH, WRAP))
        val row = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(now); row.addView(bar, lin(0, WRAP, 1f)); row.addView(len)
        if (kind != "picture") box.addView(row, lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        box.addView(note, lin(MATCH, WRAP).apply { topMargin = a.dpi(2) })
        if (kind != "picture") { box.addView(cutSlot, lin(MATCH, WRAP)); box.addView(cutNote, lin(MATCH, WRAP).apply { topMargin = a.dpi(4) }); box.addView(cutLine, lin(WRAP, WRAP)) }
        val acts = LinearLayout(a)
        if (kind != "picture") acts.addView(play, lin(0, WRAP, 1f).apply { rightMargin = a.dpi(10) })
        get.maxLines = 1; get.setPadding(a.dpi(10), get.paddingTop, a.dpi(10), get.paddingBottom)     // "Get video ≈ 53.2 MB" on one line
        get.setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        acts.addView(get, lin(0, a.dpi(46), 1.8f))
        box.addView(acts, lin(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        box.addView(a.label(back, 15f, Pal.muted).apply { gravity = Gravity.CENTER; setPadding(0, a.dpi(14), 0, a.dpi(2)); setOnClickListener { close() } }, lin(MATCH, WRAP))
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) player?.let { now.text = Tik.fmtTime((it.duration.coerceAtLeast(0) * v / 1000 / 1000).toInt()) } }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; player?.let { if (it.duration > 0) it.seekTo(it.duration * s.progress / 1000) } }
        })
        dlg.setOnDismissListener { release() }
        if (!dlg.isShowing) dlg.show()
        if (kind == "picture") picture() else load(fresh = false, at = at)
    }

    /** PICTURE: the site's biggest picture for this one, whole and sharp, in its own shape */
    private fun picture() { stage.postDelayed(slow, 10_000); thread {
        val p = Tik.pictureCheck(hit.url)
        val b = p.url?.let { Tik.fetchBitmap(it) }
        a.runOnUiThread {
            stage.removeCallbacks(slow); art.spinning = false
            if (closed || a.isDestroyed) return@runOnUiThread
            p.bytes?.let { get.text = "Get picture ≈ ${Tik.fmtSize(it)}" }
            val pic = b ?: cover
            if (pic == null) { note.text = "couldn't show it just now, but the button still works"; return@runOnUiThread }
            val h = minOf(stage.width.toFloat() * pic.height / pic.width, a.resources.displayMetrics.heightPixels * 0.42f)
            stage.layoutParams = stage.layoutParams.apply { height = h.toInt() }
            stage.addView(android.widget.ImageView(a).apply { setImageBitmap(pic); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                contentDescription = "The picture you'd get"; alpha = 0f; animate().alpha(1f).setDuration(250).start() }, FrameLayout.LayoutParams(MATCH, MATCH))
            art.visibility = View.INVISIBLE
            note.text = if (b != null) "${b.width} × ${b.height}, straight to your gallery" else "a small copy: the one you get is sharper"
        }
    } }

    /** TIK left the screen, or the screen went off: a preview that plays (or is about to) plays on */
    fun leave() { away = true
        if (!closed && kind != "picture" && (player?.let { it.playWhenReady && it.playbackState != Player.STATE_ENDED } ?: !failed)) shown = ShowService.start(a, this)
        if (!shown) player?.pause() }
    fun back() {
        away = false; shown = false; ShowService.stop(a, this)
        // coming back while paused: Android threw the last picture away, so draw it again (already loaded, no data)
        if (kind == "video") stage.postDelayed({ player?.let { if (!it.playWhenReady) it.seekTo(it.currentPosition + 40) } }, 350)   // +40 ms: a jump to the very same spot is ignored
    }
    fun close() { if (dlg.isShowing) dlg.dismiss() else release() }

    private fun release(stopAsking: Boolean = true) {
        if (closed) return
        closed = true; shown = false; ShowService.stop(a, this)
        stage.keepScreenOn = false
        stage.removeCallbacks(tick); stage.removeCallbacks(slow); stage.removeCallbacks(hear); art.spinning = false; owo?.party = false
        val p = player; player = null
        p?.removeListener(watch); p?.release()      // a slow goodbye must not count as a dead link
        if (stopAsking) thread { Tik.cancel(job) }  // still asking the site? stop that too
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
            priced()
            if (p.sound == null && p.picture == null) sorry(null) else start(p, at)
        }
    } }

    private fun sorry(why: String?) {
        failed = true; shown = false; ShowService.stop(a, this)
        art.spinning = false; owo?.party = false; play.text = "No preview"; play.isEnabled = false; play.alpha = 0.5f
        offerCut(); wholeOnly()
        note.text = why ?: if (peek != null) "no preview for this one, but the red button still works" else "couldn't open a preview just now"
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
        x.playWhenReady = !away || shown
        x.setWakeMode(C.WAKE_MODE_NETWORK)          // the screen may go off: the phone stays up while it plays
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
            stage.keepScreenOn = kind == "video" && p.playWhenReady && !ended && p.playbackState != Player.STATE_IDLE      // watching: the screen stays on
            if (p.duration > 0) offerCut()
            if (shown) { if (ended) { shown = false; ShowService.stop(a, this@Preview) } else ShowService.tell(this@Preview) }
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
        override fun onRenderedFirstFrame() { tv.animate().alpha(1f).setDuration(250).start(); art.visibility = View.INVISIBLE; stage.setBackgroundColor(Color.BLACK)
            if (kind == "video") owo?.enter(from = -a.dp(26f)) }              // he walks in once there is a picture to sway to
        override fun onPlayerError(e: PlaybackException) {
            Log.w("OwoTik", "preview", e)
            val p = player ?: return
            if (closed) return
            if (again) { sorry(null); return }
            again = true                            // a site sometimes hands out links that stop early: ask once for new ones, go on from here
            note.text = "loading…"
            load(fresh = true, at = p.currentPosition)
        }
    }

    private fun toggle() {
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> { p.seekTo(part?.from ?: 0); p.play() }
            p.playWhenReady -> p.pause()
            part != null && (p.currentPosition >= part!!.to - 50 || p.currentPosition < part!!.from) -> { hearFrom = part!!.from; p.seekTo(hearFrom); p.play() }
            else -> p.play()
        }
    }
    // ---------- for the notification while they're away ----------
    val name get() = hit.title
    val who get() = hit.who
    fun art() = cover
    fun long() = player?.duration?.takeIf { it > 0 } ?: -1L
    fun playing() = player?.playWhenReady ?: !failed
    /** really sounding right now; during a phone call it isn't, though it carries on by itself afterwards */
    fun moving() = player?.isPlaying == true
    fun waiting() = player.let { it == null || it.playbackState == Player.STATE_BUFFERING }
    /** what the notification says under the title: why it stopped, if it did */
    fun say(): String = if (!playing() && dataOk && note.text.contains("mobile data")) "mobile data now · Play carries on" else hit.who.ifBlank { "OWO TIK preview" }
    fun playOn(on: Boolean) { val p = player ?: return; if (on != p.playWhenReady) toggle() }
    fun goTo(ms: Long) { hearFrom = ms; player?.seekTo(ms); ShowService.tell(this) }
    companion object { var testDelay = 0L }
}
