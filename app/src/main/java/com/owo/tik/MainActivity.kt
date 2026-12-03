@file:Suppress("DEPRECATION")

package com.owo.tik

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** the red "record" dot by the title: glows and pulses while something downloads */
class RecDot(c: Context) : View(c) {
    var live = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(context.dpi(22), context.dpi(22))
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = context.dp(6f)
        if (live) {
            val t = (System.currentTimeMillis() % 1200) / 1200f
            p.color = alpha(Pal.red, 0.35f * (1 - t)); c.drawCircle(cx, cy, r * (1 + t * 0.8f), p)
            postInvalidateOnAnimation()
        }
        p.color = Pal.red; c.drawCircle(cx, cy, r, p)
    }
}

class MainActivity : Activity() {
    private lateinit var link: EditText
    private lateinit var net: TextView
    private lateinit var status: TextView
    private lateinit var btnPaste: TextView
    private lateinit var btnQueue: TextView
    private lateinit var ver: TextView
    private lateinit var dot: RecDot
    // preview
    private lateinit var preview: LinearLayout
    private lateinit var pArt: MediaArt
    private lateinit var pTitle: TextView
    private lateinit var pInfo: TextView
    private lateinit var pData: TextView
    private lateinit var btnGo: TextView
    private lateinit var btnLower: TextView
    // progress
    private lateinit var prog: LinearLayout
    private lateinit var gArt: MediaArt
    private lateinit var gTitle: TextView
    private lateinit var gInfo: TextView
    private lateinit var gFill: View
    private lateinit var btnOpen: TextView
    // shelf
    private lateinit var shelf: LinearLayout
    private val thumbs = LruCache<String, Bitmap>(40)
    private val loader = Executors.newFixedThreadPool(2)

    private var lastClip = ""
    private var previewThumb: Bitmap? = null
    private var kind = ""; private var h = 1080; private var url = ""; private var title = ""; private var key = ""
    private var recheck = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Pal.load(this); Fonts.load(this)
        studioWindow()
        val frame = FrameLayout(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(col) },
            FrameLayout.LayoutParams(MATCH, MATCH))
        val scrim = scrim(); frame.addView(scrim, FrameLayout.LayoutParams(MATCH, 0))
        frame.setOnApplyWindowInsetsListener { _, ins ->
            col.setPadding(dpi(20), dpi(22) + ins.systemWindowInsetTop, dpi(20), dpi(36))
            scrim.layoutParams = scrim.layoutParams.apply { height = ins.systemWindowInsetTop + dpi(16) }
            ins
        }

        // header
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        dot = RecDot(this); top.addView(dot)
        top.addView(label("OWO TIK", 34f, Pal.ink, Fonts.bold).apply { letterSpacing = -0.02f },
            lin(0, WRAP, 1f).apply { leftMargin = dpi(6) })
        top.addView(label("i", 16f, Pal.ink, Fonts.bold).apply {
            gravity = Gravity.CENTER; contentDescription = "About"
            background = ripple(shape(0, dp(18f), dpi(2), Pal.ink), dp(18f)); setOnClickListener { about() }
        }, lin(dpi(36), dpi(36)))
        col.addView(top, lin(MATCH, WRAP))
        col.addView(hand("grab it, keep it.", 26f, Pal.muted), lin(WRAP, WRAP).apply { leftMargin = dpi(4) })
        net = label("", 13f, Pal.ink, Fonts.medium).apply { setPadding(dpi(12), dpi(6), dpi(12), dpi(6)) }
        col.addView(net, lin(WRAP, WRAP).apply { topMargin = dpi(10) })

        // link box
        val lc = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        card(lc, 8)
        link = EditText(this).apply {
            hint = "Paste a TikTok or YouTube link"; setHintTextColor(Pal.muted); setTextColor(Pal.ink)
            typeface = Fonts.regular; textSize = 15f; isSingleLine = true; background = null
            inputType = InputType.TYPE_TEXT_VARIATION_URI; imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(dpi(10), dpi(10), dpi(6), dpi(10))
        }
        btnPaste = btn("Paste") { pasteOrClear() }.apply { textSize = 14f; setPadding(dpi(16), dpi(10), dpi(16), dpi(10)) }
        link.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { btnPaste.text = if (e.isNullOrBlank()) "Paste" else "✕" }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        lc.addView(link, lin(0, WRAP, 1f)); lc.addView(btnPaste)
        col.addView(lc, lin(MATCH, WRAP).apply { topMargin = dpi(16) })

        // the three formats
        col.addView(caps("What do you want?"), lin(MATCH, WRAP).apply { topMargin = dpi(22); bottomMargin = dpi(10) })
        val formats = LinearLayout(this)
        listOf(Triple("video", "Video", "1080p MP4"), Triple("audio", "Audio", "MP3 + cover"), Triple("picture", "Picture", "Full quality"))
            .forEachIndexed { i, (k, name, sub) ->
                val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                card(t, 12)
                t.background = ripple(shape(Pal.card, dp(22f)), dp(22f))
                t.addView(MediaArt(this, k), lin(MATCH, dpi(70)))
                t.addView(label(name, 16f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(10) })
                t.addView(label(sub, 12f, Pal.muted))
                t.setOnClickListener { tap(it); check(k, if (k == "video") 1080 else 0) }
                formats.addView(t, lin(0, WRAP, 1f).apply { if (i > 0) leftMargin = dpi(6); if (i < 2) rightMargin = dpi(6) })
            }
        col.addView(formats, lin(MATCH, WRAP))
        btnQueue = btn("Queue it for free Wi-Fi", Btn.OUTLINE) { queueIt() }
        col.addView(btnQueue, lin(MATCH, WRAP).apply { topMargin = dpi(12) })

        // preview card: what it would download, and how much data
        preview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE }
        card(preview, 18)
        pArt = MediaArt(this, "video"); preview.addView(pArt, lin(MATCH, dpi(150)))
        pTitle = label("", 18f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 3 }
        preview.addView(pTitle, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        pInfo = label("", 13.5f, Pal.muted).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
        preview.addView(pInfo, lin(MATCH, WRAP).apply { topMargin = dpi(4) })
        pData = label("", 26f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER }
        preview.addView(pData, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        preview.addView(caps("data it will use").apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
        val acts = LinearLayout(this)
        btnGo = btn("Download", Btn.RED) { go() }
        btnLower = btn("Lower", Btn.OUTLINE) { lower() }
        acts.addView(btnGo, lin(0, WRAP, 1.4f).apply { rightMargin = dpi(6) })
        acts.addView(btnLower, lin(0, WRAP, 1f).apply { rightMargin = dpi(6) })
        acts.addView(btn("No", Btn.TEXT) { cancelChoice("Cancelled. Nothing downloaded.") }, lin(0, WRAP, 0.7f))
        preview.addView(acts, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        col.addView(preview, lin(MATCH, WRAP).apply { topMargin = dpi(16) })

        // live progress: the reel rolls, the record spins, the Polaroid develops
        prog = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE }
        card(prog, 18)
        gArt = MediaArt(this, "video"); prog.addView(gArt, lin(MATCH, dpi(170)))
        gTitle = label("", 16f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END }
        prog.addView(gTitle, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        val bar = FrameLayout(this).apply { background = shape(alpha(Pal.red, 0.14f), dp(2f)) }
        gFill = View(this).apply { background = shape(Pal.red, dp(2f)); pivotX = 0f; scaleX = 0f }
        bar.addView(gFill, FrameLayout.LayoutParams(MATCH, MATCH))
        prog.addView(bar, lin(MATCH, dpi(4)).apply { topMargin = dpi(12) })
        gInfo = label("", 13.5f, Pal.muted, Fonts.medium).apply { gravity = Gravity.CENTER }
        prog.addView(gInfo, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        btnOpen = btn("Open") { Bus.saved?.let { s -> try { startActivity(DownloadService.openIntent(s)) }
            catch (e: Exception) { say("No app on this phone can open ${s.mime}") } } }.apply { visibility = View.GONE }
        prog.addView(btnOpen, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        col.addView(prog, lin(MATCH, WRAP).apply { topMargin = dpi(16) })

        status = label("", 14f, Pal.muted).apply { setLineSpacing(0f, 1.25f) }
        col.addView(status, lin(MATCH, WRAP).apply { topMargin = dpi(12) })

        // the shelf: your downloads as reels, records and Polaroids
        val sh = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        sh.addView(caps("Your shelf"), lin(0, WRAP, 1f))
        sh.addView(hand("newest first", 18f, Pal.muted))
        col.addView(sh, lin(MATCH, WRAP).apply { topMargin = dpi(26); bottomMargin = dpi(8) })
        shelf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shelf, lin(MATCH, WRAP))

        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        ver = label("yt-dlp: starting the engine…", 12.5f, Pal.muted)
        foot.addView(ver, lin(0, WRAP, 1f))
        foot.addView(btn("Update yt-dlp", Btn.OUTLINE) { updateYtdlp() }.apply { textSize = 13f; setPadding(dpi(14), dpi(9), dpi(14), dpi(9)) })
        col.addView(foot, lin(MATCH, WRAP).apply { topMargin = dpi(24) })

        setContentView(frame)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        thread { val v = Tik.version(this); runOnUiThread { ver.text = "yt-dlp $v" } }   // first start unpacks python + yt-dlp
        takeShared(intent)
        if (Tik.queue(this).isNotEmpty()) QueueJob.schedule(this)   // safety net: re-arm the queue
    }

    private fun tap(v: View) = v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); takeShared(i) }

    /** TikTok/YouTube Share button -> link goes straight into the box */
    private fun takeShared(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        Tik.findLink(i.getStringExtra(Intent.EXTRA_TEXT))?.let { link.setText(it); lastClip = it; cancelChoice("Link received. Pick video, audio or picture.") }
    }

    override fun onResume() {
        super.onResume()
        Updater.resume(this); Love.resume(this)
        Updater.check(this, "owo-tik", false) { it?.let { r -> offerUpdate(r) } }
        refreshNet(); refreshShelf()
        Bus.listener = { s -> say(s); endProgress(s); refreshShelf() }
        Bus.onProgress = { p, info, t -> progress(p, info, t) }
        if (Bus.active) progress(Bus.lastP, Bus.lastInfo, Bus.lastTitle)
        else if (Bus.last.isNotBlank()) { say(Bus.last); prog.visibility = View.GONE }
    }

    override fun onPause() { Love.pause(this); Bus.listener = null; Bus.onProgress = null; super.onPause() }

    /** Android only lets apps read the clipboard while focused */
    override fun onWindowFocusChanged(f: Boolean) {
        super.onWindowFocusChanged(f)
        if (!f) return
        val cm = getSystemService(ClipboardManager::class.java)
        val c = Tik.findLink(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString())
        if (c != null && c != lastClip && link.text.isBlank()) { link.setText(c); say("Link from your clipboard.") }
        if (c != null) lastClip = c
    }

    private fun say(s: String) {
        status.text = s.replace("✅ SAVED → ", "Saved ✓  ").replace("❌ FAILED: ", "Failed: ").replace("\n› ", "\n")
            .replace("✖ cancelled - partial data was used", "Cancelled. Some data was already used.")
    }

    private fun progress(p: Float, info: String, t: String) {
        if (prog.visibility != View.VISIBLE) { prog.visibility = View.VISIBLE; prog.alpha = 0f; prog.animate().alpha(1f).setDuration(250).start() }
        if (gArt.kind != Bus.kind || p < 0) {
            gArt.kind = Bus.kind
            gArt.bmp = if (Bus.kind == "picture") null else Bus.thumb
            if (Bus.kind == "picture") gArt.undeveloped()
        }
        gArt.spinning = true; gArt.progress = p; dot.live = true
        btnOpen.visibility = View.GONE
        gTitle.text = t
        gFill.scaleX = (p.coerceAtLeast(0f) / 100f)
        val verb = when (Bus.kind) { "audio" -> "Spinning up"; "picture" -> "Developing"; else -> "Rolling" }
        gInfo.text = if (p < 0) "$verb…" else "%.0f%%".format(p) + if (info.isNotBlank()) "  ·  $info" else ""
    }

    private fun endProgress(s: String) {
        dot.live = false
        if (prog.visibility != View.VISIBLE) return
        val ok = s.startsWith("✅")
        gArt.spinning = false; gArt.progress = -2f
        if (ok) {
            gFill.scaleX = 1f; gInfo.text = "Saved to ${Tik.folderFor(gArt.kind)} ✓"
            Bus.saved?.let { sv ->
                btnOpen.visibility = View.VISIBLE
                if (gArt.kind == "picture" || gArt.bmp == null) loader.execute {
                    val bm = try { contentResolver.loadThumbnail(sv.uri, Size(600, 600), null) } catch (e: Exception) { null }
                    runOnUiThread { if (bm != null) { gArt.bmp = bm; if (gArt.kind == "picture") gArt.developIn() } }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 30) prog.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        } else {
            gInfo.text = "Stopped"
            prog.postDelayed({ if (!Bus.active) prog.visibility = View.GONE }, 3500)
        }
    }

    private fun pasteOrClear() {
        if (link.text.isNotBlank()) { link.setText(""); cancelChoice(""); return }
        val cm = getSystemService(ClipboardManager::class.java)
        val c = Tik.findLink(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString())
        if (c != null) { link.setText(c); lastClip = c; say("Pasted. Pick video, audio or picture.") } else say("No link on the clipboard.")
    }

    private fun refreshNet() {
        val m = Tik.isMetered(this)
        net.text = if (m) "●  Mobile data: downloads cost data" else "●  Free Wi-Fi: download away"
        net.setTextColor(if (m) Pal.red else Pal.green)
        net.background = shape(alpha(if (m) Pal.red else Pal.green, 0.10f), dp(16f))
        btnQueue.visibility = if (m) View.VISIBLE else View.GONE
    }

    private fun currentLink(): String? {
        val u = Tik.findLink(link.text.toString())
        if (u == null) say("Paste a link first.")
        return u
    }

    private fun cancelChoice(msg: String) { kind = ""; preview.visibility = View.GONE; say(msg) }

    private fun check(k: String, height: Int, lowering: Boolean = false) {
        recheck = lowering
        val u = currentLink() ?: return
        refreshNet()
        kind = k; h = height; url = u; title = ""; key = ""; previewThumb = null
        preview.visibility = View.VISIBLE
        pArt.kind = k; pArt.bmp = null; pArt.spinning = true; pArt.progress = -2f; pArt.caption = ""
        if (k == "picture") pArt.undeveloped()
        pTitle.text = "Checking the link…"; pInfo.text = "asking the site what it would send"; pData.text = "…"
        btnGo.visibility = View.GONE; btnLower.visibility = View.GONE
        say("")
        thread {
            if (k == "picture") {
                val p = Tik.pictureCheck(u)
                val host = u.substringAfter("://").substringBefore('/').removePrefix("www.")
                runOnUiThread {
                    title = host; key = Tik.urlKey(u)
                    show(host, if (p.url != null) (if (p.upgraded) "Found a bigger original · " else "") + p.ctype
                        else "No full picture in the post: the largest cover picture instead",
                        p.bytes?.let { "≈ " + Tik.fmtSize(it) } ?: if (p.url == null) "small" else "unknown")
                }
            } else {
                val p = Tik.probe(this, k, height, u)
                val bm = p?.thumb?.takeIf { it.isNotBlank() }?.let { Tik.fetchBitmap(it) }
                runOnUiThread {
                    title = p?.title ?: u; key = p?.key?.ifBlank { null } ?: Tik.urlKey(u)
                    previewThumb = bm; pArt.bmp = bm
                    val info = if (p == null) "Couldn't check the size (a download may still work)" else buildString {
                        if (p.dur > 0) append("Length ${Tik.fmtTime(p.dur)}")
                        if (k == "video" && p.height != null) append("  ·  ${p.height}p")
                        if (k == "audio" && p.dur > 0) append("  ·  MP3 ≈ ${Tik.fmtSize(p.dur * 245000L / 8)} on disk")
                    }
                    show(p?.title ?: u, info, p?.bytes?.let { "≈ " + Tik.fmtSize(it) } ?: "unknown")
                }
            }
        }
    }

    private fun show(t: String, info: String, data: String) {
        if (kind.isBlank()) return
        pArt.spinning = false
        if (kind == "picture") pArt.caption = "ready?"
        pTitle.text = t; pInfo.text = info; pData.text = data
        btnLower.visibility = if (kind == "video") View.VISIBLE else View.GONE
        btnGo.text = if (kind == "video") "Get ≤${h}p" else "Download"
        val before = Tik.already(this, kind, key)
        if (before != null && !recheck)
            ask("Already on your shelf", "You got this $kind on $before\n\nDownload it again anyway?", "Download again", "Skip",
                onNo = { cancelChoice("Skipped. No data used.") }) { btnGo.visibility = View.VISIBLE }
        else btnGo.visibility = View.VISIBLE
    }

    private fun lower() {
        val next = when (h) { 1080 -> 720; 720 -> 480; 480 -> 360; else -> 1080 }
        check("video", next, lowering = true)
    }

    private fun go() {
        if (kind.isBlank()) return
        tap(btnGo)
        Bus.kind = kind; Bus.thumb = if (kind == "picture") null else previewThumb
        DownloadService.start(this, kind, h, url, title.ifBlank { url }, key)
        val k = kind
        cancelChoice("Started. You can leave the app; it finishes in the notification. Saving to ${Tik.folderFor(k)}.")
        link.setText("")
    }

    private fun queueIt() {
        val u = currentLink() ?: return
        val (dlg, box) = openSheet()
        box.addView(label("Queue for free Wi-Fi", 24f, Pal.ink, Fonts.bold))
        box.addView(label("It downloads by itself next time you're on unmetered Wi-Fi. No data used now.", 14.5f, Pal.muted).apply {
            gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(6); bottomMargin = dpi(10) })
        for ((k, name) in listOf("video" to "Video", "audio" to "Audio", "picture" to "Picture", "auto" to "Whichever works")) {
            box.addView(btn(name, if (k == "auto") Btn.OUTLINE else Btn.BLACK) {
                dlg.dismiss()
                Tik.enqueue(this, k, u); QueueJob.schedule(this)
                link.setText("")
                cancelChoice("Queued (${Tik.queue(this).size} waiting). It downloads by itself on unmetered Wi-Fi.")
                refreshShelf()
            }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        }
        dlg.show()
    }

    // ---------------------------------------------------------------- shelf
    private fun refreshShelf() {
        shelf.removeAllViews()
        val q = Tik.queue(this).map { listOf("", it.first, "", it.second, "", "queued") }
        val rows = q + Tik.history(this).takeLast(12).reversed()
        if (rows.isEmpty()) {
            shelf.addView(hand("Empty for now. Your first download lands here.", 21f, Pal.muted)); return
        }
        for (chunk in rows.chunked(3)) {
            val r = LinearLayout(this)
            chunk.forEachIndexed { i, row -> r.addView(shelfItem(row), lin(0, WRAP, 1f).apply {
                if (i > 0) leftMargin = dpi(6); if (i < 2) rightMargin = dpi(6) }) }
            repeat(3 - chunk.size) { r.addView(View(this), lin(0, 1, 1f)) }
            shelf.addView(r, lin(MATCH, WRAP).apply { bottomMargin = dpi(16) })
        }
    }

    private fun shelfItem(row: List<String>): View {
        val type = row[1].let { if (it == "auto") "video" else it }
        val queued = row.getOrNull(5) == "queued"
        val uri = row.getOrNull(4)?.takeIf { it.isNotBlank() }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val art = MediaArt(this, type).apply {
            this.queued = queued
            if (type == "picture") { caption = if (queued) "waiting…" else shortDate(row[0]); rotation = listOf(-3f, 2f, -1.5f, 3f)[row[3].length % 4] }
        }
        box.addView(art, lin(MATCH, dpi(92)))
        if (type != "picture" || queued) box.addView(label(if (queued) "Waiting for Wi-Fi" else row[3], 12f,
            if (queued) Pal.muted else Pal.ink, Fonts.medium).apply { gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END }, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        if (uri != null) {
            thumbs.get(uri)?.let { art.bmp = it } ?: loader.execute {
                val bm = try { contentResolver.loadThumbnail(Uri.parse(uri), Size(320, 320), null) } catch (e: Exception) { null }
                if (bm != null) { thumbs.put(uri, bm); runOnUiThread { art.bmp = bm } }
            }
            box.setOnClickListener {
                val mime = when (type) { "video" -> "video/*"; "audio" -> "audio/*"; else -> "image/*" }
                try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                catch (e: Exception) { say("Couldn't open it. Maybe it was deleted.") }
            }
        } else if (!queued) box.setOnClickListener { say("Saved before the shelf existed: find it in ${Tik.folderFor(type)}.") }
        return box
    }

    private fun shortDate(s: String) = try {
        java.time.LocalDateTime.parse(s.replace(' ', 'T')).format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
    } catch (e: Exception) { "" }

    private fun updateYtdlp() {
        say(if (Tik.isMetered(this)) "Updating yt-dlp (about 3 MB on mobile data)…" else "Updating yt-dlp…")
        thread {
            val r = try { Tik.update(this) } catch (e: Exception) { "FAILED: ${e.message}" }
            runOnUiThread { say("yt-dlp update: $r"); ver.text = "yt-dlp ${Tik.version(this)}" }
        }
    }

    private fun about() = aboutSheet("OWO TIK", "grab it, keep it.",
        "Saves videos, songs (MP3 with cover) and pictures from TikTok, YouTube and more. Shows how much data it will use first, " +
            "and can wait for free Wi-Fi.",
        listOf("ENGINE" to "yt-dlp + ffmpeg via youtubedl-android (GPL)", "YOUR DATA" to "No account, no ads. Only an anonymous ♥ count of phones using OWO TIK. Files go to your gallery and music"),
        "StarScientist7/owo-tik", onUpdate = { checkUpdates() }, onSupport = { supportSheet() }, love = true)

    private fun supportSheet() {
        val (dlg, box) = openSheet()
        box.addView(hand("keep the lab running ♥", 26f, Pal.red))
        box.addView(label("Support OWO", 28f, Pal.ink, Fonts.bold))
        box.addView(label(Support.NOTE, 14.5f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(caps(Support.NETWORK), lin(WRAP, WRAP).apply { topMargin = dpi(20) })
        box.addView(label(Support.NUMBER, 32f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(2) })
        box.addView(btn("Send with MTN MoMo", Btn.RED) { Support.dial(this) }, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        box.addView(btn("Copy number", Btn.OUTLINE) { Support.copy(this) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        dlg.show()
    }

    private fun offerUpdate(r: Updater.Release) {
        val (dlg, box) = openSheet()
        box.addView(hand("fresh out the lab!", 24f, Pal.red))
        box.addView(label("OWO TIK ${r.version}", 28f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(2) })
        box.addView(label("You have ${Updater.current(this)}", 14f, Pal.muted))
        if (r.notes.isNotBlank()) box.addView(label(r.notes.replace("**", "").take(600), 14f, alpha(Pal.ink, 0.8f)).apply {
            setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        val info = label("%.1f MB".format(r.size / 1048576.0) + if (Updater.metered(this)) " · on mobile data" else " · on Wi-Fi", 13.5f, Pal.muted, Fonts.medium).apply { gravity = Gravity.CENTER }
        box.addView(info, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        box.addView(btn("Update now", Btn.RED) { Updater.start(this, r) { info.text = it } }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(btn("Later", Btn.OUTLINE) { Updater.later(this, r); dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        dlg.show()
    }

    private fun checkUpdates() {
        if (!Updater.online(this)) { android.widget.Toast.makeText(this, "No internet right now", android.widget.Toast.LENGTH_SHORT).show(); return }
        Updater.check(this, "owo-tik", true) { r ->
            if (r != null) offerUpdate(r)
            else android.widget.Toast.makeText(this, "You're up to date (v${Updater.current(this)})", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}
