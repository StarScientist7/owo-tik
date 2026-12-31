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
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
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
    private var blinkAt = 0L
    /** opening signature, part 1: the REC light blinks twice, like a recorder starting up */
    fun blink() { blinkAt = android.os.SystemClock.uptimeMillis(); invalidate() }
    private fun blinkAlpha(): Float {
        if (blinkAt == 0L) return 1f
        val t = android.os.SystemClock.uptimeMillis() - blinkAt
        if (t > 600) { blinkAt = 0L; return 1f }
        postInvalidateOnAnimation()
        return if ((t / 150) % 2 == 0L) 0.15f else 1f
    }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(context.dpi(22), context.dpi(22))
    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = context.dp(6f)
        if (live) {
            val t = (System.currentTimeMillis() % 1200) / 1200f
            p.color = alpha(Pal.red, 0.35f * (1 - t)); c.drawCircle(cx, cy, r * (1 + t * 0.8f), p)
            postInvalidateOnAnimation()
        }
        p.color = alpha(Pal.red, blinkAlpha()); c.drawCircle(cx, cy, r, p)
    }
}

/** the "OWO TIK" title; flash() = opening signature, part 2: a camera flash sweeps through the letters */
class FlashTitle(c: Context) : TextView(c) {
    private var at = 0L
    private val m = Matrix()
    private var sweep: LinearGradient? = null
    fun flash() { at = android.os.SystemClock.uptimeMillis(); invalidate() }
    override fun onDraw(c: Canvas) {
        val t = if (at == 0L) -1f else (android.os.SystemClock.uptimeMillis() - at) / 800f
        if (t < 0f || t > 1f) {
            if (at != 0L) { at = 0L; paint.shader = null }
            super.onDraw(c); return
        }
        val w = paint.measureText(text.toString()).coerceAtLeast(1f)
        val band = w * 0.45f
        val glow = kotlin.math.sin(Math.PI * t).toFloat()                   // the flash blooms, then fades
        // letters dim a little while the light passes, so a white flash shows even on white (dark theme) letters
        val side = alpha(currentTextColor, 1f - (if (Pal.dark) 0.45f else 0.3f) * glow)
        sweep = LinearGradient(0f, 0f, band, 0f, intArrayOf(side, Color.WHITE, Color.WHITE, side),
            floatArrayOf(0f, 0.42f, 0.58f, 1f), Shader.TileMode.CLAMP)
        val e = 1f - (1f - t) * (1f - t)                                    // ease out: fast pop, soft finish
        m.setTranslate(-band + (w + band) * e + paddingLeft, 0f); sweep!!.setLocalMatrix(m)
        paint.shader = sweep
        super.onDraw(c)
        postInvalidateOnAnimation()
    }
}

class MainActivity : Activity() {
    companion object { @Volatile var onScreen = false }
    private lateinit var link: EditText
    private lateinit var net: TextView
    private lateinit var status: TextView
    private lateinit var btnPaste: TextView
    private lateinit var btnQueue: TextView
    private lateinit var dot: RecDot
    private lateinit var nameView: FlashTitle
    private lateinit var owo: Owo
    private var signature = false

    /** opening signature (once per launch, ~1.2 s): REC blinks twice, then a camera flash sweeps the name.
     *  Starts when the screen is really on show, not while Android is still fading the app in. */
    private fun playSignature() {
        if (!signature) return
        signature = false
        dot.postDelayed({ dot.blink() }, 200)
        dot.postDelayed({ nameView.flash() }, 800)
        dot.postDelayed({ owo.enter() }, 1700)                   // then OWO strolls in
    }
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
    private lateinit var gFun: TextView
    private var funAt = 0L; private var funIdx = -1
    private lateinit var gSlow: TextView
    private var slowSince = 0L
    // speed + time left (STAR, 2026-12-23: they're back). ETA from the TOTAL % (so it covers the mark too), speed from the engine's line
    private var etaT0 = 0L; private var etaP0 = 0f; private var etaShown = 0L; private var lastBps = 0.0; private var bpsAt = 0L; private var lastExtra = ""
    private lateinit var gFill: View
    private lateinit var btnOpen: TextView
    private lateinit var btnShare: TextView
    // shelf
    private lateinit var shelf: LinearLayout
    private val thumbs = LruCache<String, Bitmap>(40)
    private val loader = Executors.newFixedThreadPool(2)
    private val picLoader = Executors.newFixedThreadPool(2)      // shelf thumbnails: a fast scroll must not hold up the rest
    private val SHELF_STEP = 24
    private lateinit var shelfSort: TextView
    // tour targets
    private lateinit var scroll: ScrollView
    private lateinit var linkBox: View
    private lateinit var formatsRow: View
    private lateinit var shelfHead: View
    private lateinit var labBox: LinearLayout
    private var labOpen = false
    private lateinit var aboutBtn: View
    private lateinit var shareView: View
    private lateinit var tipSlot: FrameLayout
    private lateinit var updSlot: FrameLayout

    private var lastClip = ""
    private var previewThumb: Bitmap? = null
    private val tiles = HashMap<String, View>()
    private var kind = ""                                       // the chosen one wears a red edge while its card is open
        set(v) { field = v; for ((k, t) in tiles) t.background = ripple(shape(Pal.card, dp(22f), if (k == v) dpi(2) else 0, Pal.red), dp(22f)) }
    private var h = Tik.BEST; private var gotH = 0; private var url = ""; private var title = ""; private var key = ""
    private var recheck = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        wasWelcomed = getSharedPreferences("tour", MODE_PRIVATE).getBoolean("welcomed", false)
        Pal.load(this); Fonts.load(this); Sound.init(this)
        studioWindow()
        val frame = FrameLayout(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(col) }
        frame.addView(scroll, FrameLayout.LayoutParams(MATCH, MATCH))
        val scrim = scrim(); frame.addView(scrim, FrameLayout.LayoutParams(MATCH, 0))
        frame.setOnApplyWindowInsetsListener { _, ins ->
            col.setPadding(dpi(20), dpi(22) + ins.systemWindowInsetTop, dpi(20), dpi(36))
            scrim.layoutParams = scrim.layoutParams.apply { height = ins.systemWindowInsetTop + dpi(16) }
            ins
        }

        // header
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        dot = RecDot(this); top.addView(dot)
        top.addView(FlashTitle(this).also { nameView = it }.apply {
            text = "OWO TIK"; textSize = 34f; setTextColor(Pal.ink); typeface = Fonts.bold
            includeFontPadding = false
            letterSpacing = -0.02f
            setOnLongClickListener { tour(); true } },   // long-press the name: replay the tour
            lin(WRAP, WRAP).apply { leftMargin = dpi(6) })
        top.addView(View(this), lin(0, 1, 1f))                   // the gap where OWO lives
        shareView = ShareGlyph(this, Pal.ink, 1.9f).apply {
            contentDescription = "Share ${ShareApp.NAME} with a friend"
            background = ripple(shape(0, dp(18f), dpi(2), Pal.ink), dp(18f)); setOnClickListener { v -> (v as ShareGlyph).fly(); v.postDelayed({ shareSheet() }, 380) }
        }
        top.addView(shareView, lin(dpi(36), dpi(36)).apply { rightMargin = dpi(8) })
        top.addView(label("i", 16f, Pal.ink, Fonts.bold).also { aboutBtn = it }.apply {
            gravity = Gravity.CENTER; contentDescription = "About"
            background = ripple(shape(0, dp(18f), dpi(2), Pal.ink), dp(18f)); setOnClickListener { about() }
        }, lin(dpi(36), dpi(36)))
        // OWO's stage: the title row, tagline and Wi-Fi pill, with OWO on a see-through layer on top
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(top, lin(MATCH, WRAP))
        signature = b == null && android.animation.ValueAnimator.areAnimatorsEnabled()
        if (b != null) top.post { owo.enter() }                   // rotation: he's already here
        val tagline = hand("grab it, keep it.", 26f, Pal.muted)
        head.addView(tagline, lin(WRAP, WRAP).apply { leftMargin = dpi(4) })
        net = label("", 13f, Pal.ink, Fonts.medium).apply { setPadding(dpi(12), dpi(6), dpi(12), dpi(6)) }
        head.addView(net, lin(WRAP, WRAP).apply { topMargin = dpi(10) })
        val stage = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        stage.addView(head, FrameLayout.LayoutParams(MATCH, WRAP))
        owo = Owo(this); stage.addView(owo, FrameLayout.LayoutParams(MATCH, MATCH))
        col.clipChildren = false                                   // his notes may float above the header
        col.addView(stage, lin(MATCH, WRAP))
        fun inStage(v: View) = android.graphics.Rect(0, 0, v.width, v.height).also { stage.offsetDescendantRectToMyCoords(v, it) }
        owo.scene(
            floors = {
                val t = inStage(nameView); val i = inStage(aboutBtn); val row = inStage(top)
                val g = inStage(tagline); val n = inStage(net); val gap = dp(10f)
                listOf(
                    android.graphics.RectF(t.right + gap, 0f, inStage(shareView).left - dp(2f), row.bottom.toFloat()),             // beside the title
                    android.graphics.RectF(maxOf(g.right, n.right) + gap, 0f, stage.width - dp(2f), n.bottom.toFloat()) // beside the pill
                )
            },
            hide = { inStage(aboutBtn).let { android.graphics.RectF(it) } },
            memories = { thumbs.snapshot().values.filter { !it.isRecycled }.take(8) },
            avoid = { listOf(android.graphics.RectF(inStage(nameView))) })
        owo.talk = { if (it.isNotEmpty()) owoSay(it) }
        updSlot = FrameLayout(this)
        col.addView(updSlot, lin(MATCH, WRAP))
        tipSlot = FrameLayout(this)
        col.addView(tipSlot, lin(MATCH, WRAP))

        // link box
        val lc = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        card(lc, 8)
        link = EditText(this).apply {
            hint = "Paste a link, or type a song"; setHintTextColor(Pal.muted); setTextColor(Pal.ink)
            typeface = Fonts.regular; textSize = 15f; isSingleLine = true; background = null
            inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_SEARCH
            // SONG SEARCH: the keyboard's search key on a typed name = find the song (as audio)
            setOnEditorActionListener { _, a, _ ->
                if (a == EditorInfo.IME_ACTION_SEARCH && Tik.findLink(text.toString()) == null && text.isNotBlank()) { searchSheet(text.toString(), "audio"); true } else false
            }
            setPadding(dpi(10), dpi(10), dpi(6), dpi(10))
        }
        btnPaste = btn("Paste") { pasteOrClear() }.apply { textSize = 14f; setPadding(dpi(16), dpi(10), dpi(16), dpi(10)) }
        link.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { btnPaste.text = if (e.isNullOrBlank()) "Paste" else "✕" }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        lc.addView(link, lin(0, WRAP, 1f)); lc.addView(btnPaste); linkBox = lc
        col.addView(lc, lin(MATCH, WRAP).apply { topMargin = dpi(16) })

        // the three formats
        col.addView(caps("What do you want?"), lin(MATCH, WRAP).apply { topMargin = dpi(22); bottomMargin = dpi(10) })
        val formats = LinearLayout(this)
        listOf(Triple("video", "Video", "Best MP4"), Triple("audio", "Audio", "MP3 + cover"), Triple("picture", "Picture", "Full quality"))
            .forEachIndexed { i, (k, name, sub) ->
                val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
                card(t, 12)
                t.background = ripple(shape(Pal.card, dp(22f)), dp(22f)); tiles[k] = t
                t.addView(MediaArt(this, k), lin(MATCH, dpi(70)))
                t.addView(label(name, 16f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(10) })
                t.addView(label(sub, 12f, Pal.muted).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))   // centred under the name on every tile
                t.setOnClickListener { tap(it); check(k, if (k == "video") Tik.BEST else 0) }
                formats.addView(t, lin(0, WRAP, 1f).apply { if (i > 0) leftMargin = dpi(6); if (i < 2) rightMargin = dpi(6) })
            }
        col.addView(formats, lin(MATCH, WRAP)); formatsRow = formats
        // STATUS SAVER: a slim button under the three tiles (keeps the three-tile look)
        val st = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16), dpi(12), dpi(14), dpi(12))
            // a gentle green: a light wash of WhatsApp-ish green over the card, thin green edge (never loud)
            background = ripple(shape(blend(Pal.card, Pal.green, 0.16f), dp(18f), dpi(1), alpha(Pal.green, 0.45f)), dp(18f))
            addView(label("◎", 20f, Pal.green, Fonts.bold), lin(WRAP, WRAP).apply { rightMargin = dpi(12) })
            val t = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            t.addView(label("WhatsApp Status", 15f, Pal.ink, Fonts.bold))
            t.addView(label("Save the ones you've watched · no data", 12f, Pal.muted))
            addView(t, lin(0, WRAP, 1f))
            addView(label("›", 22f, Pal.green, Fonts.bold))
            contentDescription = "WhatsApp Status saver"
            setOnClickListener { tap(it); startActivity(Intent(this@MainActivity, StatusActivity::class.java)) }
        }
        col.addView(st, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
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
        btnGo = btn("Download", Btn.RED) { goAction?.invoke() ?: go() }
        btnLower = btn("Lower", Btn.OUTLINE) { lower() }
        acts.addView(btnGo, lin(0, WRAP, 1.4f).apply { rightMargin = dpi(6) })
        acts.addView(btnLower, lin(0, WRAP, 1f).apply { rightMargin = dpi(6) })
        acts.addView(btn("No", Btn.TEXT) { cancelChoice("Cancelled. Nothing downloaded.") }, lin(0, WRAP, 0.7f))
        preview.addView(acts, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        btnPart = label("✂  Just a part of it", 14.5f, Pal.red, Fonts.bold).apply { gravity = Gravity.CENTER; visibility = View.GONE
            setPadding(dpi(12), dpi(9), dpi(12), dpi(9)); background = ripple(null, dp(18f)); setOnClickListener { tap(it); partOf() } }
        preview.addView(btnPart, lin(WRAP, WRAP).apply { topMargin = dpi(6) })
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
        // a silly line under the %, a new one (and a new colour) every few seconds while it works
        gFun = hand("", 17f, Pal.muted).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        prog.addView(gFun, lin(MATCH, WRAP).apply { topMargin = dpi(2) })
        // honest note when a download crawls: TIK has no server, so slowness is the network or the site
        gSlow = hand("slow network: that's your connection (or the site), not TIK", 18f, Pal.red).apply {
            gravity = Gravity.CENTER; visibility = View.GONE }
        prog.addView(gSlow, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        btnOpen = btn("Open") { Bus.saved?.let { s -> try { startActivity(DownloadService.openIntent(s)) }
            catch (e: Exception) { say("No app on this phone can open ${s.mime}") } } }.apply { visibility = View.GONE }
        btnShare = btn("Share", Btn.OUTLINE) { Bus.saved?.let { s -> shareSave(s.uri, s.mime, Tik.plainName(s.name)) } }.apply { visibility = View.GONE }
        prog.addView(LinearLayout(this).apply { addView(btnOpen, lin(0, WRAP, 1f)); addView(btnShare, lin(0, WRAP, 1f).apply { marginStart = dpi(10) }) }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        col.addView(prog, lin(MATCH, WRAP).apply { topMargin = dpi(16) })

        status = label("", 14f, Pal.muted).apply { setLineSpacing(0f, 1.25f) }
        col.addView(status, lin(MATCH, WRAP).apply { topMargin = dpi(12) })

        // your lab: a slim strip above the shelf (tap to open the full card); hidden until the first download
        labBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        col.addView(labBox, lin(MATCH, WRAP).apply { topMargin = dpi(22) })

        // the shelf: your downloads as reels, records and Polaroids
        val sh = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        sh.addView(caps("Your shelf"), lin(0, WRAP, 1f))
        shelfSort = hand("newest first  ⇅", 18f, Pal.muted).apply {
            visibility = View.INVISIBLE; setPadding(dpi(16), dpi(10), 0, dpi(4)); minHeight = dpi(44); gravity = Gravity.BOTTOM or Gravity.END
            setOnClickListener { tap(it); shelfAz = !shelfAz; refreshShelf() }
        }
        sh.addView(shelfSort)
        col.addView(sh, lin(MATCH, WRAP).apply { topMargin = dpi(12); bottomMargin = dpi(8) }); shelfHead = sh
        shelf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shelf, lin(MATCH, WRAP))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> lookShelf() }

        col.addView(View(this), lin(MATCH, dpi(24)))   // blank space at the bottom (no yt-dlp version footnote)

        setContentView(frame)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)   // welcome waits for the answer
        else scroll.postDelayed({ welcomeOrTip() }, 600)
        invited = b?.getString("invited")
        if (b != null || (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) { if (Spread.codeFrom(intent) != null) intent.data = null }     // reopened from the recents list: that link was used already
        takeShared(intent)
        if (intent?.getStringExtra("owo_widget") == "paste") widgetPaste = true
        if (Tik.queue(this).isNotEmpty()) QueueJob.schedule(this)   // safety net: re-arm the queue
    }

    private fun tap(v: View) = v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); takeShared(i); if (i.getStringExtra("owo_widget") == "paste") widgetPaste = true }
    private var widgetPaste = false

    /** the code out of a friend's link, until its question has been shown: What's new or any other open sheet goes first */
    private var invited: String? = null
    private val asking = object : Runnable { override fun run() {
        val code = invited
        if (code == null || isFinishing || isDestroyed || !onScreen) return             // back on screen: onResume asks again
        if (WhatsNew.waiting(this@MainActivity) || Sheets.up(this@MainActivity)) { owo.postDelayed(this, 700); return }
        if (Love.canThankFriend(this@MainActivity)) inviteAskSheet(code)               // kept until it's answered: turning the phone closes the question, and it comes back
        else { invited = null; say("You've already thanked a friend here. OWO remembers ♥") }
    } }
    private fun askInvited() { owo.removeCallbacks(asking); owo.postDelayed(asking, 700) }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); invited?.let { o.putString("invited", it) } }

    /** TikTok/YouTube Share button -> link goes straight into the box */
    private fun takeShared(i: Intent?) {
        Spread.codeFrom(i)?.let { code -> i?.action = Intent.ACTION_MAIN; i?.data = null       // used once: not again when the screen turns
            if (!Tour.welcomed(this)) { Spread.keep(this, code); return }
            invited = code; if (onScreen) askInvited(); return }                             // else onResume does, in a moment
        if (i?.action != Intent.ACTION_SEND) return
        val got = Tik.findLink(i.getStringExtra(Intent.EXTRA_TEXT))
        if (got != null && Spread.ours(got)) { say("That's OWO's own link. Share one from a video or a song."); return }
        got?.let { Tour.used(this, "share"); Sound.play("paste"); owo.react("paste"); owoSay(OwoLines.paste(it)); link.setText(it); lastClip = it; cancelChoice("Link received. Pick video, audio or picture.") }
    }

    // ---------------------------------------------------------------- OWO talks
    private var lastSay = 0L; private var lastTouch = 0L; private var lastFact = 0L; private var factsToday = 0
    /** one line at a time, at least 20 s apart unless it's about something the user just did */
    private fun owoSay(text: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSay < 20_000) return
        lastSay = now; owo.say(text)
    }
    /** after a download: enjoy-it line, or a milestone on every 5th download (quoting it) */
    private fun owoSaved(kind: String, title: String) = loader.execute {
        val l = Tik.lab(this); val n = l.video + l.audio + l.picture
        runOnUiThread { owoSay(if (n > 0 && n % 5 == 0) OwoLines.milestone(n, title) else OwoLines.saved(kind, title), force = true) }
    }
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean { lastTouch = System.currentTimeMillis(); return super.dispatchTouchEvent(e) }
    /** idle for 45 s on the main screen: a short random fact (at most every 3 minutes, 3 per visit) */
    private val idle = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (now - lastTouch > 45_000 && now - lastFact > 180_000 && factsToday < 3 && !Bus.active && hasWindowFocus()) {
                lastFact = now; factsToday++; owoSay(OwoLines.fact())
            }
            owo.postDelayed(this, 5_000)
        }
    }

    /** test copies only: adb shell am start ... --es owo_act dj  (hum, memories, snap, dj, nap, paste, saved, failed, busy, idle) */
    private fun owoTest(i: Intent?) {
        if (!BuildConfig.DEBUG) return
        val a = i?.getStringExtra("owo_act") ?: return
        i.removeExtra("owo_act")
        if (a == "cancel") { java.io.File(cacheDir, "dl").list()?.forEach { startService(Intent(this, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL).putExtra("job", it)) }; return }
        if (a.startsWith("slow:")) { Preview.testDelay = a.removePrefix("slow:").toLong(); return }
        if (a.startsWith("hear:")) { val u = a.removePrefix("hear:"); look?.close(); look = Preview(this, "audio", Tik.Hit(u, u.substringAfterLast('/').substringBeforeLast('.'), "test", 90, ""), null) { _, _ -> look = null }.also { it.open() }; return }
        if (a.startsWith("dl:")) { val (_, k, u) = a.split(":", limit = 3); Bus.kind = k; DownloadService.start(this, k, if (k == "video") Tik.BEST else 0, u, u, Tik.urlKey(u)); return }     // timing tests
        if (a == "memories" && thumbs.size() == 0) thumbs.put("test", Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).also {
            val cv = Canvas(it); cv.drawColor(Pal.red); val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.gold }
            cv.drawCircle(110f, 45f, 28f, pp); pp.color = 0xFF2E9E5B.toInt(); cv.drawRect(0f, 85f, 160f, 120f, pp) })
        owo.postDelayed({
            when {
                a == "paste" -> { owo.react(a); owoSay(OwoLines.paste("https://vt.tiktok.com/x"), true) }
                a == "saved" -> { owo.react(a); owoSay(Tik.history(this).lastOrNull().let { r -> OwoLines.saved(r?.get(1) ?: "audio", r?.get(3) ?: "Lo-fi beats to study to") }, true) }
                a == "milestone" -> { owo.react("saved"); owoSay(OwoLines.milestone(5, "Having a birthday in January is a red flag"), true) }
                a == "failed" -> { owo.react(a); owoSay(OwoLines.failed(), true) }
                a == "fact" -> owoSay(OwoLines.fact(), true)
                a == "tip" -> { tipSlot.removeAllViews(); tipSlot.addView(Tour.tipCard(this, scroll,
                    Tip("promo_test", "My friend OWO Buzz is an alarm that only vibrates: wake up without waking the whole room.", link = "Get it free →" to site)),
                    FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpi(14) }) }
                a == "busy" -> owo.busy(true); a == "idle" -> owo.busy(false)
                else -> owo.doAct(a)
            }
        }, 400)
    }

    override fun onResume() {
        owoTest(intent)
        lastTouch = System.currentTimeMillis(); factsToday = 0; owo.removeCallbacks(idle); owo.postDelayed(idle, 5_000)
        super.onResume(); look?.back(); onScreen = true; Engine.warmUp(this)
        if (invited != null) askInvited()
        Nudge.opened(this)          // DAILY NUDGE: opened today = no note tonight; books the next evening
        if (BubbleService.wanted(this)) BubbleCmd.start(this)
        Updater.resume(this); Love.onReply = { replySheet(it) }; Love.resume(this)
        if (Crash.unseen(this)) owo.post { if (!isFinishing) crashSheet() }
        else if (!WhatsNew.waiting(this) && !Sheets.up(this) && invited == null) { val nf = Love.newFriends(this)          // one sheet at a time: What's new comes first
            val ks = if (wasWelcomed) Love.newKeepsake(this) else 0     // never on top of the welcome tour
            if (ks > 0) owo.post { if (!isFinishing) keepsakeSheet(ks) }
            else if (nf > 0) owo.post { if (!isFinishing) cheerSheet() }
            else if (wasWelcomed && Love.shouldAskInvite(this)) owo.post { if (!isFinishing) inviteAskSheet() }
            else if (wasWelcomed && Spread.askTooDue(this)) owo.post { if (!isFinishing) sendTooSheet() }
            else if (wasWelcomed && !Spread.quiet(this) && Brag.due(this) != null) Brag.due(this)?.let { m -> owo.post { if (!isFinishing) bragSheet(m) } }
            else if (wasWelcomed && !WhatsNew.shownNow && Spread.dataDue(this) != null) Spread.dataDue(this)?.let { gb -> owo.post { if (!isFinishing) dataSheet(gb) } }
            else if (wasWelcomed && !WhatsNew.shownNow && Spread.yearDue(this) != null) Spread.yearDue(this)?.let { y -> owo.post { if (!isFinishing) yearSheet(y, asked = false) } }
            else if (wasWelcomed && !WhatsNew.shownNow && !Spread.quiet(this) && TipJar.due(this)) owo.post { if (!isFinishing) tipSheet() }
            else if (wasWelcomed && !WhatsNew.shownNow) Love.shareNudge(this)?.let { line -> owo.postDelayed({ if (!isFinishing) owo.say(line) }, 1800) }
        }
        Updater.check(this, "owo-tik", false) { r -> updStrip(); r?.let { offerUpdate(it) } }
        refreshNet(); refreshShelf()
        try { getSystemService(android.net.ConnectivityManager::class.java).registerDefaultNetworkCallback(netWatch, android.os.Handler(android.os.Looper.getMainLooper())) } catch (_: Exception) {}
        Bus.listener = { s ->
            when {   // only while TIK is on screen; the notification has its own sound otherwise
                s.startsWith("✅") -> { Sound.play(if (Bus.kind == "picture") "shutter" else "saved"); owo.react("saved"); owoSaved(Bus.kind, Bus.lastTitle) }
                s.startsWith("❌") -> { Sound.play("failed", 0.8f); owo.react("failed"); owoSay(OwoLines.failed(), force = true) }
            }
            say(s); endProgress(s); refreshShelf()
            if (s.startsWith("❌")) Bus.fail?.let { (u, code, raw) -> owo.postDelayed({ failSheet(u, code, raw) }, 600) }
        }
        Bus.onProgress = { p, info, t -> progress(p, info, t) }
        Bus.engine = { s ->
            if (s.startsWith("yt-dlp updated")) Sound.play("fresh") else if (s.startsWith("yt-dlp update failed")) Sound.play("failed", 0.6f)
            say(s)
        }
        if (Bus.active) progress(Bus.lastP, Bus.lastInfo, Bus.lastTitle)
        else if (Bus.last.isNotBlank()) { say(Bus.last); prog.visibility = View.GONE }
        Tik.autoUpdate(this)
    }

    override fun onPause() { try { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(netWatch) } catch (_: Exception) {}; netWatch.off(); owo.removeCallbacks(idle); Love.onReply = null; Love.pause(this); Bus.listener = null; Bus.onProgress = null; Bus.engine = null; Widgets.refresh(this); look?.leave(); onScreen = false; Engine.rest(); super.onPause() }
    override fun onDestroy() { look?.close(); look = null; super.onDestroy() }


    /** Android only lets apps read the clipboard while focused */
    override fun onWindowFocusChanged(f: Boolean) {
        super.onWindowFocusChanged(f)
        if (!f) return
        playSignature()
        val cm = getSystemService(ClipboardManager::class.java)
        val c = Tik.findLink(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString())?.takeUnless { Spread.ours(it) }
        if (c != null && c != lastClip && link.text.isBlank()) { link.setText(c); say("Link from your clipboard.") }
        if (c != null) lastClip = c
        if (widgetPaste) { widgetPaste = false; if (link.text.isBlank()) pasteOrClear() else say("Link ready. Pick video, audio or picture.") }   // from the Grab widget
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
        gArt.spinning = true; gArt.progress = p; dot.live = true; owo.busy(true)
        btnOpen.visibility = View.GONE; btnShare.visibility = View.GONE
        gTitle.text = t
        gFill.scaleX = (p.coerceAtLeast(0f) / 100f)
        val verb = when (Bus.kind) { "audio" -> "Spinning up"; "picture" -> "Developing"; else -> "Rolling" }
        gInfo.text = if (p < 0) "$verb…" else "%.0f%%".format(p) + speedEta(p, info)   // total % · speed · time left (no stage names)
        funLine()
        slowNote(info)
    }

    /** bytes per second from a progress line: yt-dlp says "at 1.23MiB/s", our own fast path "at 1.2 MB/s" */
    private fun bpsOf(info: String): Double? {
        val m = Regex("""([\d.]+)\s*(GiB|MiB|KiB|GB|MB|KB|B)/s""").find(info) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        return n * when (m.groupValues[2].replace("i", "")) { "GB" -> 1073741824.0; "MB" -> 1048576.0; "KB" -> 1024.0; else -> 1.0 }
    }

    /** " · 1.2 MB/s · 0:35 left", refreshed at most once a second so it doesn't flicker */
    private fun speedEta(p: Float, info: String): String {
        val now = System.currentTimeMillis()
        if (p < 0 || etaT0 == 0L || p < etaP0) { etaT0 = now; etaP0 = p.coerceAtLeast(0f); etaShown = 0L; lastBps = 0.0; bpsAt = 0L; lastExtra = ""; return "" }
        bpsOf(info)?.let { lastBps = it; bpsAt = now }
        if (now - etaShown < 1000) return lastExtra
        etaShown = now
        val parts = mutableListOf<String>()
        if (lastBps > 0 && now - bpsAt < 2500) parts += Tik.fmtSize(lastBps.toLong()) + "/s"         // no fresh speed (e.g. adding the mark): hide it
        val secs = (now - etaT0) / 1000.0; val done = p - etaP0
        if (secs >= 3 && done >= 1f && p < 100f) {
            val left = ((100f - p) / (done / secs)).toInt()
            parts += if (left >= 3600) "over an hour left" else if (left < 5) "almost done" else Tik.fmtTime(left) + " left"
        }
        lastExtra = if (parts.isEmpty()) "" else " · " + parts.joinToString(" · ")
        return lastExtra
    }

    /** under 100 KB/s for 8 seconds in a row -> show the note; it goes away when speed recovers */
    private fun slowNote(info: String) {
        val bps = bpsOf(info)
        val now = System.currentTimeMillis()
        if (bps == null) return                       // no speed yet (starting / finishing): leave as is
        if (bps < 100 * 1024) { if (slowSince == 0L) slowSince = now } else slowSince = 0L
        val show = slowSince != 0L && now - slowSince >= 8_000
        if (show != (gSlow.visibility == View.VISIBLE)) gSlow.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** every ~7 s: the next silly line, each in its own colour (never about the mark: that stays invisible) */
    private fun funLine() {
        val now = System.currentTimeMillis()
        if (gFun.visibility == View.VISIBLE && now - funAt < 7_000) return
        funAt = now
        val lines = OwoLines.WORKING
        funIdx = (funIdx + 1 + kotlin.random.Random.nextInt(lines.size - 1)) % lines.size
        val colors = intArrayOf(Pal.red, Pal.gold, Pal.blue, Pal.green, 0xFFB57BFF.toInt(), 0xFFFF8A3D.toInt(), 0xFF2FB8B8.toInt(), 0xFFFF6FA8.toInt())
        gFun.text = lines[funIdx]; gFun.setTextColor(colors[funIdx % colors.size])
        if (gFun.visibility != View.VISIBLE) gFun.visibility = View.VISIBLE
        gFun.alpha = 0f; gFun.animate().alpha(1f).setDuration(220).start()
    }

    private fun endProgress(s: String) {
        gFun.visibility = View.GONE
        slowSince = 0L; gSlow.visibility = View.GONE; etaT0 = 0L
        dot.live = false; owo.busy(false)
        if (prog.visibility != View.VISIBLE) return
        val ok = s.startsWith("✅")
        gArt.spinning = false; gArt.progress = -2f
        if (ok) {
            gFill.scaleX = 1f; gInfo.text = "Saved to ${Tik.folderFor(gArt.kind)} ✓"
            Bus.saved?.let { sv ->
                btnOpen.visibility = View.VISIBLE; btnShare.visibility = View.VISIBLE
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
        if (c != null && Spread.ours(c)) say("That's OWO's own link. Copy one from a video or a song.")
        else if (c != null) { link.setText(c); lastClip = c; Sound.play("paste"); owo.react("paste"); owoSay(OwoLines.paste(c)); say("Pasted. Pick video, audio or picture.") } else say("No link on the clipboard.")
    }

    /** the internet changed while TIK is open: the label at the top follows */
    private val netWatch = object : android.net.ConnectivityManager.NetworkCallback() {
        private var last = ""
        private fun look() { net.removeCallbacks(tell); net.postDelayed(tell, 400) }
        private val tell = Runnable { val now = "${Updater.online(this@MainActivity)} ${Tik.isMetered(this@MainActivity)}"; if (now != last) { last = now; refreshNet() } }
        override fun onCapabilitiesChanged(n: android.net.Network, c: android.net.NetworkCapabilities) = look()
        override fun onLost(n: android.net.Network) = look()
        fun off() { net.removeCallbacks(tell); last = "" }
    }
    private fun refreshNet() {
        val m = Tik.isMetered(this); val off = !Updater.online(this)
        val tone = if (off) Pal.muted else if (m) Pal.red else Pal.green
        net.text = if (off) "●  No internet right now" else if (m) "●  Mobile data: downloads cost data" else "●  Free Wi-Fi: download away"
        net.setTextColor(tone)
        net.background = shape(alpha(tone, 0.10f), dp(16f))
        btnQueue.visibility = if (m) View.VISIBLE else View.GONE
    }

    private fun currentLink(): String? {
        val u = Tik.findLink(link.text.toString())
        if (u == null) say("Paste a link first.")
        return u
    }

    /** JUST A PART, from the download card: the same preview, with the card's own quality and size */
    private var part: Part? = null
    private var gotBytes: Long? = null; private var gotDur = 0
    private lateinit var btnPart: TextView
    private fun partOf() {
        if (kind != "video" && kind != "audio") return
        val height = h; val k = kind
        (link.parent as View).run { defaultFocusHighlightEnabled = false; isFocusableInTouchMode = true; requestFocus() }      // or the keyboard comes back over the progress card
        peekAt(Tik.Hit(url, title.ifBlank { url }, "", gotDur, ""), k, previewThumb, HashSet(), null, card = true) { _, p, piece ->
            if (k == "video" && height != Tik.BEST) Tik.forget(this, url, k)      // the preview may have looked at the best one: ask again for theirs
            getPeeked(Tik.Hit(url, title, "", gotDur, ""), k, p, piece, height) }
    }

    private fun cancelChoice(msg: String) { kind = ""; part = null; preview.visibility = View.GONE; say(msg) }

    /** replaces Download for one preview (a photo post offers "Get the picture") */
    private var goAction: (() -> Unit)? = null
    private val REQ_WATCH = 77
    /** the failed link the "tell STAR" box was already offered for */
    private var failOffered = ""
    private var plChecked = ""          // a link already looked at as a playlist ("Just this one" / not a playlist)

    private fun check(k: String, height: Int, lowering: Boolean = false) {
        if (k == "audio" || k == "picture") Tour.used(this, k)
        recheck = lowering
        // SONG SEARCH: words, not a link -> look it up; the results start on the tile that was tapped
        val typed = link.text.toString().trim()
        if (!lowering && Tik.findLink(typed) == null && typed.length >= 2) { searchSheet(typed, k); return }
        val u = currentLink() ?: return
        refreshNet()
        if (k != "picture" && !lowering && u != plChecked && Tik.looksLikePlaylist(u)) { checkPlaylist(k, height, u); return }
        kind = k; h = height; url = u; title = ""; key = ""; previewThumb = null; goAction = null; part = null; gotBytes = null; gotDur = 0; btnPart.visibility = View.GONE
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
                val probed = java.util.concurrent.atomic.AtomicBoolean(false)
                thread {       // a first look in a second or two: title + thumbnail while the full check runs
                    val q = Tik.quickLook(u) ?: return@thread
                    val qb = q.second?.let { Tik.fetchBitmap(it) }
                    runOnUiThread {
                        if (probed.get() || url != u || kind != k) return@runOnUiThread
                        q.first?.let { pTitle.text = it }
                        if (qb != null) { pArt.bmp = qb; previewThumb = qb }
                        pInfo.text = "checking size and quality…"
                    }
                }
                val p = Tik.probe(this, k, height, u)
                probed.set(true)
                val bm = p?.thumb?.takeIf { it.isNotBlank() }?.let { Tik.fetchBitmap(it) } ?: previewThumb
                runOnUiThread {
                    if (p != null && p.err.isNotBlank()) { probeFailed(u, p.err); return@runOnUiThread }
                    title = p?.title ?: u; key = p?.key?.ifBlank { null } ?: Tik.urlKey(u); gotH = p?.height ?: 0; gotBytes = p?.bytes; gotDur = p?.dur ?: 0
                    previewThumb = bm; pArt.bmp = bm
                    val info = if (p == null) "Couldn't check the size (a download may still work)" else buildString {
                        if (p.dur > 0) append("Length ${Tik.fmtTime(p.dur)}")
                        if (k == "video" && p.height != null) append("  ·  ${p.height}p" + if (height == Tik.BEST) " (the best it has)" else "")
                        if (k == "audio" && p.dur > 0) append("  ·  MP3 ≈ ${Tik.fmtSize(p.dur * 245000L / 8)} on disk")
                    }.trimStart(' ', '·')
                    show(p?.title ?: u, info, p?.bytes?.let { "≈ " + Tik.fmtSize(it) } ?: "unknown")
                }
            }
        }
    }

    private fun checkPlaylist(k: String, height: Int, u: String) {
        kind = k; h = height; url = u
        preview.visibility = View.VISIBLE
        pArt.kind = k; pArt.bmp = null; pArt.spinning = true; pArt.progress = -2f; pArt.caption = ""
        pTitle.text = "Is this a playlist?"; pInfo.text = "listing what's in it (titles only, tiny data)"; pData.text = "…"
        btnGo.visibility = View.GONE; btnLower.visibility = View.GONE
        thread {
            val pl = Tik.playlist(this, u)
            runOnUiThread {
                if (kind != k || url != u || isDestroyed) return@runOnUiThread
                plChecked = u
                if (pl == null) check(k, height) else { preview.visibility = View.GONE; playlistSheet(k, height, u, pl) }
            }
        }
    }

    /** a playlist: pick which ones, see the total size first, then grab them now or queue them for free Wi-Fi */
    /** PREVIEW playing over the search results, if any */
    private var look: Preview? = null
    /** hear / watch a result before downloading it. Costs data, so mobile data asks first (once per search); Wi-Fi just plays */
    private fun peekAt(hit: Tik.Hit, k: String, cover: Bitmap?, paid: MutableSet<String>, from: Preview?, card: Boolean = false, picked: (String, Tik.Peek?, Part?) -> Unit) {
        // a yes to video covers audio too, never the other way round (video costs five times more)
        if (k != "picture" && Tik.isMetered(this) && k !in paid && "video" !in paid) {
            ask("Preview uses data", "You're on mobile data. A preview takes about ${if (k == "audio") "1 MB" else "5 MB"} a minute, and only for the part you play.",
                "Play it", "Not now") { paid += k; peekAt(hit, k, cover, paid, from, card, picked) }
            return
        }
        val at = from?.position() ?: 0L
        val sheet = from?.handOver()                                     // Video <-> Audio <-> Picture in the same sheet
        if (sheet == null) look?.close()
        Tour.used(this, "preview")
        look = Preview(this, k, hit, cover, sheet, if (card) null else { n -> peekAt(hit, n, cover, paid, look, false, picked) }, from?.part,
            if (card) gotBytes else null, if (card) "Never mind" else "Back to the results") { p, part -> look = null; picked(k, p, part) }.also { it.cutNow = card; it.open(at) }
    }

    /** Download tapped under a preview: the details are here already, so it starts at once */
    private fun getPeeked(hit: Tik.Hit, k: String, p: Tik.Peek?, piece: Part?, height: Int = Tik.BEST) {
        kind = k; h = if (k == "video") height else 0; url = hit.url; title = p?.probe?.title ?: hit.title; key = p?.probe?.key?.ifBlank { null } ?: Tik.urlKey(hit.url)
        part = piece; if (piece != null) { key += piece.key; title += " (" + piece.said + ")" }
        val before = Tik.already(this, k, key)
        if (before == null) go()
        else ask("Already on your shelf", "You got this $k on $before\n\nDownload it again anyway?", "Download again", "Skip",
            onNo = { cancelChoice("Skipped.") }) { go() }
    }

    /** SONG SEARCH: the top YouTube matches for what was typed; tap one = the usual preview (size first, then Download) */
    private fun searchSheet(q: String, k: String) {
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(link.windowToken, 0)
        // let go of the box too, or the keyboard comes back when the sheet closes and hides the progress card
        (link.parent as View).run { defaultFocusHighlightEnabled = false; isFocusableInTouchMode = true; requestFocus() }
        val (dlg, box) = openSheet()
        // the list stays on the tile that was tapped; Video | Audio | Picture shows up inside the preview (STAR, 2026-12-28)
        box.addView(hand(when (k) { "audio" -> "finding that song 🎧"; "picture" -> "finding that picture 📸"; else -> "finding that video 🎬" }, 26f, Pal.red))
        box.addView(label("“${q.take(60)}”", 14f, Pal.muted), lin(MATCH, WRAP).apply { topMargin = dpi(2) })
        val how = when (k) { "audio" -> "♫ to listen  ·  tap the name for the MP3"; "picture" -> "🔍 to look  ·  tap the name for the picture"; else -> "▶ to watch  ·  tap the name for the video" }
        val paid = HashSet<String>()                                      // kinds they said yes to on mobile data
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val wait = Owo(this, portrait = true)
        list.addView(wait, lin(dpi(64), dpi(64)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dpi(16) })
        list.addView(label("searching… (about 0.2 MB with the pictures)", 13f, Pal.muted).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { bottomMargin = dpi(10) })
        box.addView(list, lin(MATCH, WRAP))
        box.addView(label("Not now", 15f, Pal.muted).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(4)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show(); Sound.play("paste", 0.5f)
        thread {
            val hits = Tik.search(this, q)
            runOnUiThread {
                if (!dlg.isShowing) return@runOnUiThread
                list.removeAllViews()
                if (hits.isNullOrEmpty()) {
                    list.addView(label(if (hits == null) "Couldn't search just now. Check the internet and try again." else "Nothing found. Try adding the artist's name too.",
                        14.5f, alpha(Pal.ink, 0.8f)).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
                    return@runOnUiThread
                }
                list.addView(caps(how), lin(MATCH, WRAP).apply { topMargin = dpi(14); bottomMargin = dpi(4) })
                hits.forEach { hit ->
                    val row = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(8), dpi(8), dpi(12), dpi(8))
                        background = ripple(shape(alpha(Pal.ink, 0.05f), dp(14f)), dp(14f))
                    }
                    val img = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; background = shape(Pal.card, dp(8f)); clipToOutline = true }
                    var cover: Bitmap? = null
                    val pic = FrameLayout(this).apply {
                        addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
                        addView(label(when (k) { "audio" -> "♫"; "picture" -> "🔍"; else -> "▶" }, if (k == "audio") 18f else 13f, Color.WHITE, Fonts.bold).apply { gravity = Gravity.CENTER; background = shape(alpha(Color.BLACK, 0.55f), dp(14f)) },
                            FrameLayout.LayoutParams(dpi(28), dpi(28), Gravity.CENTER))
                        contentDescription = "Preview ${hit.title}"
                        setOnClickListener { v -> tap(v)
                            peekAt(hit, k, cover, paid, null) { got, p, piece ->
                                dlg.dismiss()
                                previewThumb = cover
                                if (p != null || got == "picture") getPeeked(hit, got, p, piece) else { link.setText(hit.url); plChecked = hit.url; check(got, if (got == "video") Tik.BEST else 0) }
                            } }
                    }
                    row.addView(pic, lin(dpi(84), dpi(48)).apply { rightMargin = dpi(12) })
                    val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    t.addView(label(hit.title, 14.5f, Pal.ink, Fonts.medium).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                    t.addView(label(listOf(hit.who, "%d:%02d".format(hit.dur / 60, hit.dur % 60)).filter { it.isNotBlank() }.joinToString("  ·  "), 12f, Pal.muted).apply { maxLines = 1 })
                    row.addView(t, lin(0, WRAP, 1f))
                    row.setOnClickListener { tap(it); dlg.dismiss(); link.setText(hit.url); plChecked = hit.url; check(k, if (k == "video") Tik.BEST else 0) }
                    list.addView(row, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
                    thread { Tik.fetchBitmap(hit.thumb)?.let { b -> runOnUiThread { cover = b; img.setImageBitmap(b) } } }
                }
            }
        }
    }

    private fun playlistSheet(k: String, height: Int, u: String, pl: Tik.Playlist) {
        val word = if (k == "audio") "songs" else "videos"
        val (dlg, box) = openSheet()
        box.addView(hand("A playlist!", 30f, Pal.red))
        box.addView(label(pl.title, 18f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END }, lin(MATCH, WRAP).apply { topMargin = dpi(2) })
        val had = pl.items.map { Tik.already(this, k, it.key) != null }
        val haveN = had.count { it }
        box.addView(label("${pl.items.size} $word" + (if (pl.items.size >= Tik.PL_MAX) " (the first ${Tik.PL_MAX})" else "") +
            (if (haveN > 0) "  ·  $haveN already on your shelf, unticked" else ""), 13.5f, Pal.muted).apply { gravity = Gravity.CENTER },
            lin(MATCH, WRAP).apply { topMargin = dpi(4) })
        val picked = BooleanArray(pl.items.size) { !had[it] }
        val size = label("Working out the size…", 15f, Pal.ink, Fonts.medium).apply { gravity = Gravity.CENTER }
        val grab = btn("", Btn.BLACK) {}; val now = btn("", Btn.OUTLINE) {}
        val all = label("", 13f, Pal.red, Fonts.medium).apply { setPadding(dpi(4), dpi(10), dpi(4), dpi(6)) }
        var rate = -1.0                                   // bytes per second, from one real check
        fun count() = picked.count { it }
        fun refresh() {
            val n = count(); val secs = pl.items.indices.filter { picked[it] }.sumOf { pl.items[it].dur.toLong() }
            all.text = if (n == pl.items.size) "Untick all" else "Tick all"
            size.text = when {
                n == 0 -> "Nothing ticked"
                rate > 0 && secs > 0 -> "≈ ${Tik.fmtSize((rate * secs).toLong())} for $n $word  ·  " + when {
                    secs < 60 -> "$secs s"; secs < 3600 -> "${(secs + 30) / 60} min"
                    else -> "${secs / 3600} h ${(secs % 3600) / 60} min" }
                rate == 0.0 -> "$n $word  ·  size unknown"
                else -> "Working out the size…"
            }
            val m = Tik.isMetered(this)
            grab.text = if (m) "Queue $n for free Wi-Fi" else "Grab $n $word"
            now.text = "Download $n now (uses data)"
            now.visibility = if (m) View.VISIBLE else View.GONE
            grab.isEnabled = n > 0; now.isEnabled = n > 0; grab.alpha = if (n > 0) 1f else 0.4f; now.alpha = grab.alpha
        }
        box.addView(size, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val boxes = ArrayList<android.widget.CheckBox>()
        pl.items.forEachIndexed { i, it ->
            val cb = android.widget.CheckBox(this).apply {
                text = (if (it.dur > 0) Tik.fmtTime(it.dur) + "   " else "") + it.title
                textSize = 14f; setTextColor(if (had[i]) Pal.muted else Pal.ink); typeface = Fonts.regular
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                buttonTintList = android.content.res.ColorStateList.valueOf(Pal.red)
                isChecked = picked[i]; setOnCheckedChangeListener { _, on -> picked[i] = on; refresh() }
            }
            boxes += cb; list.addView(cb, lin(MATCH, WRAP))
        }
        all.setOnClickListener { val on = count() != pl.items.size; boxes.forEach { it.isChecked = on } }
        box.addView(all, lin(WRAP, WRAP).apply { gravity = Gravity.END })
        box.addView(ScrollView(this).apply { addView(list) }, lin(MATCH, minOf(dpi(300), dpi(52) * pl.items.size)))
        fun start(queue: Boolean) {
            dlg.dismiss()
            val chosen = pl.items.indices.filter { picked[it] }.map { pl.items[it] }
            if (queue) {
                for (it in chosen) { Tik.tagGroup(this, it.url, pl.title); Tik.enqueue(this, k, it.url) }
                QueueJob.schedule(this); Sound.play("queued"); owoSay(OwoLines.queued(), force = true)
                cancelChoice("Queued ${chosen.size} $word from “${pl.title}”. They download by themselves on unmetered Wi-Fi.")
            } else {
                Bus.kind = k; Bus.thumb = null
                for (it in chosen) DownloadService.start(this, k, height, it.url, it.title, it.key, pl.title)
                cancelChoice("Grabbing ${chosen.size} $word, one after another. Cancel in the notification stops the rest too.")
            }
            link.setText(""); refreshShelf()
        }
        grab.setOnClickListener { start(Tik.isMetered(this)) }
        now.setOnClickListener { start(false) }
        box.addView(grab, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(now, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(btn("Just this one", Btn.TEXT) { dlg.dismiss(); check(k, height) }, lin(MATCH, WRAP).apply { topMargin = dpi(4) })
        refresh(); dlg.show()
        // one real size check on the first ticked item gives bytes-per-second for the estimate
        val first = pl.items.indices.firstOrNull { picked[it] && pl.items[it].dur > 0 }?.let { pl.items[it] }
        if (first == null) { rate = 0.0; refresh() } else thread {
            val p = Tik.probe(this, k, height, first.url)
            val r = if (p?.bytes != null && p.dur > 0) p.bytes.toDouble() / p.dur else 0.0
            runOnUiThread { rate = r; if (dlg.isShowing) refresh() }
        }
    }

    /** the site said no before any data was spent: say why in plain words; photo posts get a Picture button */
    private fun probeFailed(u: String, raw: String) {
        if (kind.isBlank() || url != u) return
        val (code, plain) = Tik.why(raw, u)
        pArt.spinning = false; pArt.progress = -2f
        btnLower.visibility = View.GONE
        if (code == "photos") {
            pTitle.text = "Photos, not a video"; pInfo.text = plain; pData.text = "no video here"
            goAction = { check("picture", 0) }; btnGo.text = "Get the picture"; btnGo.visibility = View.VISIBLE
            owoSay("ooh, a photo post!", true)
        } else {
            pTitle.text = "That link didn't work"; pInfo.text = plain; pData.text = "no data used"
            btnGo.visibility = View.GONE
            // OPEN IN TIK: the post may still play in a real browser; TIK catches the video while the person watches
            if (code == "gate" || code == "private" || code == "other") {
                val k = kind
                goAction = { openWatch(u, k) }; btnGo.text = "Open in TIK ▶"; btnGo.visibility = View.VISIBLE
            }
            Sound.play("failed", 0.8f); owo.react("failed")
            if (code == "gate") owoSay("it plays in a browser. let's watch it together!", true)   // not a bug for STAR: the button is the fix
            else if (code == "age") owoSay("that one's for grown-ups in Instagram only 🙈", true)    // nothing to fix: the site's rule
            else failSheet(u, code, raw)
        }
    }

    /** a link from the ball hit a "browsers only" wall: offer TIK's browser (nothing for STAR to fix) */
    private fun gateSheet(u: String) {
        val (dlg, box) = openSheet()
        box.addView(hand("it only plays in a browser 🍿", 26f, Pal.ink))
        box.addView(label(Tik.why("account authentication is required", u).second, 14.5f, alpha(Pal.ink, 0.8f)).apply { setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(btn("Open in TIK ▶", Btn.RED) { dlg.dismiss(); openWatch(u, if (kind.isBlank()) "video" else kind) },
            lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        box.addView(label("Not now", 15f, Pal.muted).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(4)); setOnClickListener { dlg.dismiss() } },
            lin(MATCH, WRAP))
        dlg.show()
    }

    private fun openWatch(u: String, k: String) {
        @Suppress("DEPRECATION") startActivityForResult(Intent(this, WatchActivity::class.java).putExtra("url", u).putExtra("kind", k), REQ_WATCH)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        // TIK's browser caught the video: check the link again (it now uses what was caught) so size + Download show as usual
        if (req == REQ_WATCH && res == RESULT_OK) data?.getStringExtra("kind")?.let { k -> failOffered = ""; check(k, h) }
    }

    /** a link failed: let the person tell STAR what kind of link it was (the link itself only if they agree) */
    private fun failSheet(u: String, code: String, raw: String) {
        if (failOffered == u || isFinishing || code == "net" || code == "engine" || code == "busy") return   // their own internet: nothing for STAR to fix
        failOffered = u
        if (code == "unsupported" && !Sites.added(this, u)) { addSiteSheet(u); return }
        if (code == "gate") { gateSheet(u); return }
        if (code == "age") return
        val (dlg, box) = openSheet()
        box.addView(hand("that link didn't work 😕", 26f, Pal.red))
        val whyText = if (code == "unsupported") "OWO gave this one everything it had, but this site keeps its videos locked away (or it's not a video page). Tell STAR, it may still get sorted."
            else Tik.why(raw, u).second
        box.addView(label(whyText, 14.5f, alpha(Pal.ink, 0.8f)).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(label("Tell STAR about it and it gets looked at. Everything below is optional.", 13.5f, Pal.muted).apply { setLineSpacing(0f, 1.2f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(caps("What kind of link was it?"), lin(WRAP, WRAP).apply { topMargin = dpi(16) })
        val kinds = listOf("Video", "Reel / short", "Photo post", "Story", "Music", "Live", "Other")
        var picked = ""
        val chips = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val chipViews = mutableListOf<TextView>()
        kinds.chunked(3).forEach { row ->
            val r = android.widget.LinearLayout(this)
            row.forEach { k ->
                val t = label(k, 14f, Pal.ink).apply {
                    gravity = Gravity.CENTER; setPadding(dpi(12), dpi(8), dpi(12), dpi(8))
                    background = shape(alpha(Pal.ink, 0.06f), dp(18f), dpi(1), alpha(Pal.ink, 0.16f))
                }
                t.setOnClickListener {
                    picked = if (picked == k) "" else k
                    chipViews.forEach { c -> val on = c.text == picked
                        c.background = shape(if (on) Pal.red else alpha(Pal.ink, 0.06f), dp(18f), dpi(1), if (on) Pal.red else alpha(Pal.ink, 0.16f))
                        c.setTextColor(if (on) Pal.onInk else Pal.ink) }
                }
                chipViews += t; r.addView(t, lin(WRAP, WRAP).apply { rightMargin = dpi(8) })
            }
            chips.addView(r, lin(WRAP, WRAP).apply { topMargin = dpi(8) })
        }
        box.addView(chips, lin(MATCH, WRAP))
        fun field(h: String, lines: Int) = android.widget.EditText(this).apply {
            hint = h; setHintTextColor(alpha(Pal.muted, 0.85f)); setTextColor(Pal.ink); textSize = 15f; typeface = Fonts.regular
            background = shape(alpha(Pal.ink, 0.06f), dp(14f), dpi(1), alpha(Pal.ink, 0.14f))
            setPadding(dpi(14), dpi(12), dpi(14), dpi(12)); gravity = Gravity.TOP or Gravity.START
            if (lines == 1) isSingleLine = true else minLines = lines
            filters = arrayOf(android.text.InputFilter.LengthFilter(if (lines == 1) 120 else 400))
        }
        val more = field("Anything else? (which app it came from, what you tapped…)", 2)
        val reach = field("How can STAR reach you? (optional)", 1)
        box.addView(more, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(reach, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        val share = android.widget.CheckBox(this).apply {
            isChecked = true; text = "Include the link, so STAR can try it"; setTextColor(Pal.ink); typeface = Fonts.regular; textSize = 14f
            buttonTintList = android.content.res.ColorStateList.valueOf(Pal.red)
        }
        box.addView(share, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        val note = label("Anonymous, unless you add a way to reach you.", 12.5f, Pal.muted).apply { gravity = Gravity.CENTER }
        var busy = false
        box.addView(btn("Send to STAR", Btn.RED) {
            if (busy) return@btn
            busy = true; note.text = "Sending…"
            val host = u.substringAfter("://").substringBefore('/').removePrefix("www.").take(60)
            val err = if (share.isChecked) raw.replace(Regex("\\s+"), " ").take(300) else "(link kept private)"
            val m = buildString {
                append("🔗 Link failed · ${picked.ifBlank { "kind not said" }} · $host · reason: $code\n")
                append(if (share.isChecked) u.take(300) else "(link kept private)").append('\n')
                append("Error: ").append(err)
                more.text.toString().trim().takeIf { it.isNotBlank() }?.let { append("\nThey said: ").append(it) }
            }.take(1000)
            Love.feedback(this, m, reach.text.toString()) { ok ->
                busy = false; dlg.dismiss(); owo.react("saved")
                owoSay(if (ok) "sent! STAR will take a look ♥" else "saved! it reaches STAR when you're online ♥", true)
            }
        }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(note, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    private fun show(t: String, info: String, data: String) {
        if (kind.isBlank()) return
        goAction = null
        pArt.spinning = false
        if (kind == "picture") pArt.caption = "ready?"
        pTitle.text = t; pInfo.text = info; pData.text = data
        btnLower.visibility = if (kind == "video" && (gotH == 0 || gotH > Tik.STEPS.last())) View.VISIBLE else View.GONE
        btnPart.visibility = if (kind != "picture" && gotDur >= 2) View.VISIBLE else View.GONE
        btnGo.text = if (kind == "audio") "Get MP3" else if (kind == "picture") "Get picture" else if (gotH > 0) "Get ${gotH}p" else if (h == Tik.BEST) "Get best" else "Get ≤${h}p"
        val before = Tik.already(this, kind, key)
        if (before != null && !recheck)
            ask("Already on your shelf", "You got this $kind on $before\n\nDownload it again anyway?", "Download again", "Skip",
                onNo = { cancelChoice("Skipped. No data used.") }) { btnGo.visibility = View.VISIBLE }
        else btnGo.visibility = View.VISIBLE
    }

    private fun lower() {
        Tour.used(this, "lower")
        // one step below what this video really has (4K -> 1440p -> 1080p ...); after 360p, back to the best
        val now = if (gotH > 0) minOf(gotH, h) else h      // a site may have nothing that small: keep stepping, don't ask for the same one again
        val next = Tik.STEPS.firstOrNull { it < now } ?: Tik.BEST
        check("video", next, lowering = true)
    }

    private fun go() {
        if (kind.isBlank()) return
        tap(btnGo)
        Bus.kind = kind; Bus.thumb = if (kind == "picture") null else previewThumb
        DownloadService.start(this, kind, h, url, title.ifBlank { url }, key, part = part)
        val k = kind
        cancelChoice("Started. You can leave the app; it finishes in the notification. Saving to ${Tik.folderFor(k)}.")
        link.setText("")
    }

    private fun queueIt() {
        Tour.used(this, "queue")
        val u = currentLink() ?: return
        val (dlg, box) = openSheet()
        box.addView(label("Queue for free Wi-Fi", 24f, Pal.ink, Fonts.bold))
        box.addView(label("It downloads by itself next time you're on unmetered Wi-Fi. No data used now.", 14.5f, Pal.muted).apply {
            gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(6); bottomMargin = dpi(10) })
        for ((k, name) in listOf("video" to "Video", "audio" to "Audio", "picture" to "Picture", "auto" to "Whichever works")) {
            box.addView(btn(name, if (k == "auto") Btn.OUTLINE else Btn.BLACK) {
                dlg.dismiss()
                Tik.enqueue(this, k, u); QueueJob.schedule(this); Sound.play("queued"); owoSay(OwoLines.queued(), force = true)
                link.setText("")
                cancelChoice("Queued (${Tik.queue(this).size} waiting). It downloads by itself on unmetered Wi-Fi.")
                refreshShelf()
            }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        }
        dlg.show()
    }

    // ---------------------------------------------------------------- shelf
    private var shelfGen = 0
    private var shelfRows: List<List<String>> = emptyList(); private var shelfDrawn = 0; private var shelfWasAz = false
    private var shelfAz: Boolean
        get() = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("shelfAz", false)
        set(on) { getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("shelfAz", on).apply() }
    /** files deleted in Gallery/Files drop off the shelf (checked off the main thread) */
    private fun refreshShelf() {
        val gen = ++shelfGen; val az = shelfAz
        loader.execute {
            val q = Tik.queue(this).map { listOf("", it.first, "", it.second, "", "", "queued") }
            // a playlist shows as one stack where its newest item would be
            val seen = HashSet<String>(); val stacked = ArrayList<List<String>>()
            val all = Tik.shelfRows(this, Int.MAX_VALUE)
            val sizes = all.groupingBy { it.getOrNull(5).orEmpty() }.eachCount()
            for (row in all) {
                val g = row.getOrNull(5).orEmpty()
                if (g.isEmpty()) stacked += row
                else if (seen.add(g)) stacked += row.take(5) + g + listOf("stack", sizes[g].toString())
            }
            val rows = q + if (az) Tik.aToZ(stacked) { if (it.getOrNull(6) == "stack") it[5] else it[3] } else stacked
            val l = Tik.lab(this)
            runOnUiThread { if (gen == shelfGen && !isDestroyed) { drawShelf(rows); drawLab(l) } }
        }
    }

    /** the lab strip: "your lab · 12 videos · 4 songs · 2 pictures"; tap to open the full card, tap the card to fold it */
    private fun drawLab(l: Tik.Lab) {
        val all = l.video + l.audio + l.picture
        labBox.visibility = if (all == 0) View.GONE else View.VISIBLE
        if (all == 0) return
        labBox.removeAllViews()
        if (labOpen) {
            labBox.addView(labCard().apply { setOnClickListener { toggleLab() } }, lin(MATCH, WRAP)); return
        }
        val strip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16), dpi(8), dpi(12), dpi(8))
            background = shape(alpha(Pal.ink, 0.04f), dp(18f), dpi(1), Pal.line)
            contentDescription = "your lab"; setOnClickListener { toggleLab() }
        }
        strip.addView(hand("your lab", 19f, Pal.ink))
        val sb = android.text.SpannableStringBuilder()
        fun part(n: Int, word: String, c: Int) {
            if (n == 0) return
            if (sb.isNotEmpty()) sb.append("  ·  ")
            val st = sb.length; sb.append("%,d".format(n))
            sb.setSpan(android.text.style.ForegroundColorSpan(c), st, sb.length, 0)
            sb.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), st, sb.length, 0)
            sb.append(" $word")
        }
        part(l.video, if (l.video == 1) "video" else "videos", Pal.red)
        part(l.audio, if (l.audio == 1) "song" else "songs", Pal.gold)
        part(l.picture, if (l.picture == 1) "picture" else "pictures", Pal.blue)
        strip.addView(label("", 13f, Pal.muted).apply { text = sb; gravity = Gravity.END; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            lin(0, WRAP, 1f).apply { leftMargin = dpi(10) })
        strip.addView(label("▾", 14f, Pal.muted), lin(WRAP, WRAP).apply { leftMargin = dpi(8) })
        labBox.addView(strip, lin(MATCH, WRAP))
    }

    private fun toggleLab() {
        labOpen = !labOpen
        android.transition.TransitionManager.beginDelayedTransition(labBox.parent as android.view.ViewGroup)
        loader.execute { val l = Tik.lab(this); runOnUiThread { if (!isDestroyed) drawLab(l) } }
    }

    /** the whole shelf, a few rows at a time: more are added as you scroll down */
    private fun drawShelf(rows: List<List<String>>) {
        shelfSort.text = if (shelfAz) "A to Z  ⇅" else "newest first  ⇅"
        shelfSort.contentDescription = if (shelfAz) "Sorted A to Z. Tap for newest first" else "Newest first. Tap to sort A to Z"
        shelfSort.visibility = if (rows.size > 1) View.VISIBLE else View.INVISIBLE
        if (rows == shelfRows && shelfAz == shelfWasAz && shelf.childCount > 0) { lookShelf(); return }      // nothing new: stay where they were reading
        val had = shelfDrawn
        shelfRows = rows; shelfWasAz = shelfAz; shelfDrawn = 0; shelf.removeAllViews()
        if (rows.isEmpty()) {
            shelf.addView(hand("Empty for now. Your first download lands here.", 21f, Pal.muted)); return
        }
        moreShelf(maxOf(SHELF_STEP, (had + 2) / 3 * 3))
        shelf.post { lookShelf() }
    }

    private fun moreShelf(n: Int) {
        val to = minOf(shelfRows.size, shelfDrawn + n)
        for (chunk in shelfRows.subList(shelfDrawn, to).chunked(3)) {
            val r = LinearLayout(this); val pics = ArrayList<Pic>()
            chunk.forEachIndexed { i, row -> r.addView(shelfItem(row, pics), lin(0, WRAP, 1f).apply {
                if (i > 0) leftMargin = dpi(6); if (i < 2) rightMargin = dpi(6) }) }
            repeat(3 - chunk.size) { r.addView(View(this), lin(0, 1, 1f)) }
            r.tag = pics
            shelf.addView(r, lin(MATCH, WRAP).apply { bottomMargin = dpi(16) })
        }
        shelfDrawn = to
    }

    /** one thumbnail on the shelf: only held while it's near the screen */
    private class Pic(val art: MediaArt, val uri: String) { @Volatile var near = false; var tries = 0 }

    /** pictures come when their row gets close and go when it's far, so a shelf of hundreds stays light */
    private fun lookShelf() {
        if (isDestroyed) return
        val h = scroll.height; val top = shelf.top - scroll.scrollY
        for (i in 0 until shelf.childCount) {
            val v = shelf.getChildAt(i); @Suppress("UNCHECKED_CAST") val pics = v.tag as? List<Pic> ?: continue
            val near = top + v.bottom > -h && top + v.top < 2 * h
            for (p in pics) if (near && !p.near && p.tries < 3) { p.near = true; bring(p) } else if (!near && p.near) { p.near = false; p.art.bmp = null }
        }
        if (shelfDrawn < shelfRows.size && top + shelf.height < 2 * h) { moreShelf(SHELF_STEP); shelf.post { lookShelf() } }
    }

    private fun bring(p: Pic) {
        thumbs.get(p.uri)?.let { p.art.bmp = it; return }
        picLoader.execute {
            if (!p.near) return@execute          // scrolled past already
            val bm = try { contentResolver.loadThumbnail(Uri.parse(p.uri), Size(320, 320), null) } catch (e: Exception) { null }
            runOnUiThread { if (bm == null) { p.near = false; p.tries++ } else { thumbs.put(p.uri, bm); if (p.near) p.art.bmp = bm } }
        }
    }

    private fun shelfItem(row: List<String>, pics: MutableList<Pic>): View {
        val type = row[1].let { if (it == "auto") "video" else it }
        val queued = row.getOrNull(6) == "queued"
        val stack = row.getOrNull(6) == "stack"
        val uri = row.getOrNull(4)?.takeIf { it.isNotBlank() }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val art = MediaArt(this, type).apply {
            this.queued = queued; cover = true
            if (type == "picture") { caption = if (queued) "waiting…" else shortDate(row[0]); rotation = listOf(-3f, 2f, -1.5f, 3f)[row[3].length % 4] }
        }
        val frame = android.widget.FrameLayout(this)
        frame.addView(art, android.widget.FrameLayout.LayoutParams(MATCH, dpi(92)))
        if (stack) frame.addView(label("▤ " + row[7], 12f, Pal.onInk, Fonts.bold).apply {
            background = shape(Pal.red, dp(10f)); setPadding(dpi(8), dpi(2), dpi(8), dpi(2)) },
            android.widget.FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dpi(4), dpi(4), 0) })
        box.addView(frame, lin(MATCH, dpi(92)))
        if (type != "picture" || queued || stack || shelfAz) box.addView(label(if (queued) "Waiting for Wi-Fi" else if (stack) row[5] else row[3], 12f,
            if (queued) Pal.muted else Pal.ink, Fonts.medium).apply { gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END }, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        if (BuildConfig.DEBUG && uri?.startsWith("demo:") == true) {         // test copy screenshots: a picture from files/
            art.bmp = android.graphics.BitmapFactory.decodeFile(java.io.File(filesDir, uri.removePrefix("demo:")).path)
        } else if (uri != null) {
            pics += Pic(art, uri)
            if (!stack) frame.addView(FrameLayout(this).apply {          // small to look at, easy to hit
                contentDescription = "Share ${row[3]}"
                val g = ShareGlyph(this@MainActivity, Color.WHITE, 1.7f).apply { background = shape(0xB3121212.toInt(), dp(14f)); scaleX = .92f; scaleY = .92f }
                addView(g, FrameLayout.LayoutParams(dpi(28), dpi(28), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dpi(4), dpi(4)) })
                setOnClickListener { tap(it); g.fly(); shareSave(Uri.parse(uri), when (type) { "video" -> "video/*"; "audio" -> "audio/*"; else -> "image/*" }, row[3]) }
            }, FrameLayout.LayoutParams(dpi(44), dpi(44), Gravity.BOTTOM or Gravity.END))
            if (stack) box.setOnClickListener { stackSheet(row[5]) } else box.setOnClickListener {
                val mime = when (type) { "video" -> "video/*"; "audio" -> "audio/*"; else -> "image/*" }
                try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                catch (e: Exception) { say("Couldn't open it. Maybe it was deleted.") }
            }
        } else if (!queued) box.setOnClickListener { say("Saved before the shelf existed: find it in ${Tik.folderFor(type)}.") }
        return box
    }

    /** everything saved from one playlist; tap one to play it */
    private fun stackSheet(group: String) {
        val (dlg, box) = openSheet()
        box.addView(hand("from the playlist", 20f, Pal.muted))
        box.addView(label(group, 19f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 2 }, lin(MATCH, WRAP))
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(ScrollView(this).apply { addView(list) }, lin(MATCH, dpi(340)).apply { topMargin = dpi(10) })
        loader.execute {
            val rows = Tik.shelfRows(this, Int.MAX_VALUE).filter { it.getOrNull(5) == group }
            runOnUiThread {
                if (rows.isEmpty()) list.addView(label("Nothing left: the files were deleted.", 14f, Pal.muted))
                for (r in rows) list.addView(LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL
                  addView(label("▶  " + r[3], 14.5f, Pal.ink).apply {
                    setPadding(dpi(4), dpi(10), dpi(4), dpi(10)); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    setOnClickListener {
                        val u = r.getOrNull(4)?.takeIf { it.isNotBlank() } ?: return@setOnClickListener say("Find it in ${Tik.folderFor(r[1])}.")
                        val mime = when (r[1]) { "audio" -> "audio/*"; "picture" -> "image/*"; else -> "video/*" }
                        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                        catch (e: Exception) { say("Couldn't open it. Maybe it was deleted.") }
                    }
                  }, lin(0, WRAP, 1f))
                  r.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { u -> addView(ShareGlyph(this@MainActivity, Pal.muted, 1.7f).apply { contentDescription = "Share ${r[3]}"
                      setOnClickListener { fly(); shareSave(Uri.parse(u), when (r[1]) { "audio" -> "audio/*"; "picture" -> "image/*"; else -> "video/*" }, r[3]) } }, lin(dpi(44), dpi(44))) }
                }, lin(MATCH, WRAP))
            }
        }
        box.addView(btn("Close", Btn.TEXT) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        dlg.show()
    }

    private fun shortDate(s: String) = try {
        java.time.LocalDateTime.parse(s.replace(' ', 'T')).format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
    } catch (e: Exception) { "" }

    private fun about(tour: Boolean = false) = Tour.used(this, "about").let {
        val bubbleRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(11), 0, dpi(11))
            addView(caps("BUBBLE"), lin(dpi(92), WRAP))
            val v = label("", 14f, Pal.ink); addView(v, lin(0, WRAP, 1f))
            fun bind() {
                val on = BubbleService.wanted(this@MainActivity)
                val allowed = BubbleService.allowed(this@MainActivity)
                v.text = if (on) if (allowed) "On  ·  floating handle on screen edge" else "On (grant 'Draw over other apps')"
                else "Off"
                v.setTextColor(if (on && allowed) Pal.green else if (on) Pal.gold else Pal.muted)
            }
            bind()
            setOnClickListener {
                val allowed = BubbleService.allowed(this@MainActivity)
                if (!allowed) {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")))
                } else {
                    val on = !BubbleService.wanted(this@MainActivity)
                    BubbleService.setWanted(this@MainActivity, on)
                    if (on) BubbleCmd.start(this@MainActivity) else BubbleCmd.stop(this@MainActivity)
                    Sound.play("paste")
                    bind()
                }
            }
        }
        val sitesRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(11), 0, dpi(11))
            addView(caps("SITES"), lin(dpi(92), WRAP))
            val v = label("", 14f, Pal.ink); addView(v, lin(0, WRAP, 1f))
            fun bindSites() {
                val n = Sites.list(this@MainActivity).size
                v.text = if (n == 0) "Add a site TIK doesn't know yet" else "$n added  ·  tap to see or add"
                v.setTextColor(if (n == 0) Pal.muted else Pal.ink)
            }
            bindSites()
            setOnClickListener { sitesSheet { bindSites() } }
        }
        val bubbleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bubbleRow, lin(MATCH, WRAP))
            addView(sitesRow, lin(MATCH, WRAP))
        }
        aboutSheet("OWO TIK", "grab it, keep it.",
            "Saves videos, songs (MP3 with cover) and pictures from a link in almost any app. Shows how much data it will use first, " +
                "and can wait for free Wi-Fi.\n\nOnly download what you\nhave the right to keep.",
            emptyList(),   // the BUBBLE explainer row was removed (STAR, 2026-12-18): the on/off row above says enough
            "StarScientist7/owo-tik", onUpdate = { checkUpdates() }, onSupport = { supportSheet() }, love = true,
            onTour = { tour() }, sound = true, extra = { bubbleBox }, extraStop = "the bubble" to
                "A small record lives on the screen edge. Copy a link, tap it → Video / Audio / Picture. Hold and drag to move it, or drop it on the X to remove it. Turn the ball on here.",
            tour = tour, onShare = { shareSheet() }) }

    // ---------------------------------------------------------------- showing people around
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        scroll.postDelayed({ welcomeOrTip() }, 400)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!Tour.back()) super.onBackPressed() }

    private var greeted = false
    private fun welcomeOrTip() {
        if (greeted || isFinishing) return
        greeted = true
        if (!Tour.welcomed(this)) { WhatsNew.mark(this); Tour.welcome(this, "OWO TIK") { tour() }; return }
        if (WhatsNew.due(this)) { whatsNewSheet(); return }
        val t = Tour.pickTip(this, tips()) ?: return
        tipSlot.addView(Tour.tipCard(this, scroll, t), FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpi(14) })
    }

    private fun stShare() = Stop("share or paste",
        "In TikTok, YouTube, Instagram, Facebook, X and many more, tap Share → OWO TIK and the link lands here. Or copy a link and tap Paste.", { listOf(linkBox) })
    private fun stPick() = Stop("pick what you want",
        "Video in the best quality the site has (tap Lower to save data), Audio (an MP3 with its cover art) or Picture (full quality).", { listOf(formatsRow) })
    private fun stQueue() = Stop("the Wi-Fi chip",
        "Green means free Wi-Fi: download away. On mobile data, tap \"Queue it for free Wi-Fi\" and TIK grabs it later by itself.",
        { listOf(net, btnQueue) })
    private fun stLab() = Stop("share and  i ",
        "The paper plane shares OWO TIK with a friend. The  i  holds app updates and Support & feedback. You can replay this tour from there too.", { listOf(shareView, aboutBtn) },
        extra = "Show me the About page" to { about(tour = true) })

    private fun stKeep() = Stop("keepsakes", "Friends who type your invite code earn you keepsakes: 5 friends get you the Silver Pin, 20 get you the Gold Crown plus the gold Studio Pass. Your code and how close you are live under the paper plane.", { listOf(shareView) })
    private fun tourStops(): List<Stop> {
        var demo = false
        return listOf(
            stShare(), stPick(),
            Stop("see the cost first",
                "Before anything downloads, TIK shows how much data it will use. Download it, go Lower to save data, or say No.",
                { listOf(preview) },
                before = {
                    if (preview.visibility != View.VISIBLE && kind.isBlank()) {   // show an example card for the tour
                        demo = true; pArt.kind = "video"; pTitle.text = "An example video"; pInfo.text = "Length 0:42  ·  1080p (the best it has)"
                        pData.text = "≈ 12.4 MB"; btnGo.text = "Get 1080p"; btnGo.visibility = View.VISIBLE
                        btnLower.visibility = View.VISIBLE; preview.visibility = View.VISIBLE
                    }
                },
                after = { if (demo) { demo = false; preview.visibility = View.GONE } }),
            stQueue(),
            Stop("your shelf",
                "Everything you've saved, as reels, records and Polaroids. Tap one to open it, or tap \"newest first\" to sort A to Z. Delete it in your gallery and it tidies itself away.",
                { listOf(shelfHead, shelf) }),
            stKeep(), stLab())
    }

    private fun tour() { scroll.smoothScrollTo(0, 0); Tour.run(this, scroll, tourStops()) }

    /** "did you know?" — only for things this person hasn't tried yet */
    private fun has(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }
    private val site = "https://starscientist7.github.io/owo/"
    /** OWO recommends his siblings, but only the apps this phone doesn't already have */
    private fun promos() = listOf(
        Triple("com.owo.buzz", "promo_buzz", "My friend OWO Buzz is an alarm that only vibrates: wake up without waking the whole room."),
        Triple("com.owo.volt", "promo_volt", "OWO Volt guards your battery and tells you the moment the power goes off."),
        Triple("com.owo.planner", "promo_planner", "Got goals? OWO Planner breaks them into small steps and keeps a 🔥 streak for daily habits."),
        Triple("com.owo.sentinel", "promo_sentinel", "If a thief swaps your SIM, OWO Sentinel quietly texts you where your phone is."),
    ).filter { !has(it.first) }.map { (_, id, text) -> Tip(id, text, link = "Get it free →" to site) }

    private fun tips() = promosAfter(listOfNotNull(
        if (Love.friends(this) >= 20) null else Tip("keepsakes", "Bring 5 friends with your invite code and you get the Silver Pin. Bring 20 for the Gold Crown and the gold Studio Pass. Bragging rights included.", stKeep()),
            Tip("share", "You can skip copy-paste: in TikTok, YouTube, Instagram and more, tap Share → OWO TIK.", stShare()),
        Tip("queue", "On mobile data? Queue links and TIK downloads them on free Wi-Fi, even while closed.", stQueue()),
        Tip("audio", "Audio saves an MP3 with the cover art built in, ready for your music app.", stPick()),
        if (labBox.visibility != View.VISIBLE) null else Tip("lab", "Tap \"your lab\" above your shelf to see how much you've saved and how much data the Wi-Fi queue kept off your bundle.",
            Stop("your lab", "Everything you've saved with TIK, and how much data the Wi-Fi queue kept off your bundle. Counted on this phone only.", { listOf(labBox) })),
        Tip("lower", "On the data preview, Lower picks a smaller video so it uses less data."),
        Tip("picture", "Picture grabs the cover or photo in full quality, straight into your gallery.", stPick()),
    ))
    /** two TIK tips, then one OWO sibling, and so on */
    private fun promosAfter(t: List<Tip>): List<Tip> {
        val pr = promos().shuffled().toMutableList(); val out = ArrayList<Tip>()
        t.forEachIndexed { i, tip -> out += tip; if (i % 2 == 1 && pr.isNotEmpty()) out += pr.removeAt(0) }
        return out + pr
    }

    /** "your lab": what this phone has saved with TIK (counted here only, never sent) */
    private fun labCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dpi(16), dpi(12), dpi(16), dpi(14)); background = shape(alpha(Pal.ink, 0.04f), dp(18f), dpi(1), Pal.line)
        }
        card.addView(hand("your lab", 21f, Pal.ink))
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun col(title: String, color: Int): TextView {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val n = label("—", 30f, color, Fonts.bold).apply { gravity = Gravity.CENTER }
            c.addView(n, lin(MATCH, WRAP))
            c.addView(caps(title, alpha(color, 0.85f)).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
            if (row.childCount > 0) row.addView(View(this).apply { setBackgroundColor(Pal.line) }, lin(dpi(1), dpi(40)))
            row.addView(c, lin(0, WRAP, 1f))
            return n
        }
        val nv = col("Videos", Pal.red); val na = col("Songs", Pal.gold); val np = col("Pictures", Pal.blue)
        card.addView(row, lin(MATCH, WRAP).apply { topMargin = dpi(4) })
        val vibe = hand("", 21f, Pal.ink).apply { gravity = Gravity.CENTER }
        card.addView(vibe, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        val total = label("", 13.5f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER }
        card.addView(total, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        val wifi = label("", 13.5f, Pal.green, Fonts.medium).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) }
        card.addView(wifi, lin(MATCH, WRAP).apply { topMargin = dpi(4) })
        val year = label("", 14.5f, Pal.red, Fonts.medium).apply { gravity = Gravity.CENTER; visibility = View.GONE; minHeight = dpi(44); setPadding(dpi(16), dpi(8), dpi(16), 0) }
        card.addView(year, lin(WRAP, WRAP))
        fun sz(b: Long) = if (b < 1048576) "${(b + 1023) / 1024} KB" else Tik.fmtSize(b)
        loader.execute {
            val l = Tik.lab(this); val y = Spread.year(); val enough = Year.of(Tik.history(this), y).all >= Spread.YEAR_MIN
            runOnUiThread {
                if (enough) { year.text = "Show off my $y ›"; year.visibility = View.VISIBLE; year.setOnClickListener { tap(it); yearSheet(y, asked = true) } }
                nv.text = "%,d".format(l.video); na.text = "%,d".format(l.audio); np.text = "%,d".format(l.picture)
                val all = l.video + l.audio + l.picture
                val ranked = listOf("video" to l.video, "audio" to l.audio, "picture" to l.picture).sortedByDescending { it.second }
                val fav = ranked[0].first; val big = ranked[0].second
                val mixed = all >= 6 && ranked[1].second * 3 >= big * 2      // runner-up close behind: an all-rounder
                val (line, col) = when {
                    all == 0 -> "the lab is waiting for its first sample" to Pal.muted
                    mixed -> "a bit of everything: the lab's all-rounder ⚗" to Pal.green
                    fav == "video" -> (if (big >= 50) "the reel archivist: a cinema in your pocket 🎬"
                        else if (big >= 10) "a true film buff, rolling reel after reel 🎞"
                        else "a film buff in the making 🎬") to Pal.red
                    fav == "audio" -> (if (big >= 50) "a full jukebox: the DJ booth is yours 🎧"
                        else if (big >= 10) "a crate digger with fine taste 💿"
                        else "a playlist in the making 🎵") to Pal.gold
                    else -> (if (big >= 50) "the gallery curator: every wall is full 🖼"
                        else if (big >= 10) "a keen eye, frame after frame 📸"
                        else "a little gallery in the making 📸") to Pal.blue
                }
                vibe.text = line; vibe.setTextColor(col)
                total.text = if (all == 0) "Your first download starts the count."
                    else if (l.bytes > 0) "About ${sz(l.bytes)} saved" else "$all saved"
                wifi.text = if (l.waited > 0) "${sz(l.waitedBytes)} waited for free Wi-Fi: kept off your mobile data ✓"
                    else "Tip: on mobile data, queue links. TIK grabs them on free Wi-Fi."
                if (l.waited == 0) wifi.setTextColor(Pal.muted)
            }
        }
        return card
    }

    /** "Tell OWO what you think": anonymous, straight to STAR's inbox (kept and sent later when offline) */
    private fun feedbackCard(box: LinearLayout, dlg: android.app.Dialog) {
        box.addView(hand("tell OWO what you think", 24f, Pal.red))
        fun field(h: String, lines: Int) = android.widget.EditText(this).apply {
            hint = h; setHintTextColor(alpha(Pal.muted, 0.85f)); setTextColor(Pal.ink); textSize = 15f; typeface = Fonts.regular
            background = shape(alpha(Pal.ink, 0.06f), dp(14f), dpi(1), alpha(Pal.ink, 0.14f))
            setPadding(dpi(14), dpi(12), dpi(14), dpi(12)); gravity = Gravity.TOP or Gravity.START
            if (lines == 1) isSingleLine = true else minLines = lines
            filters = arrayOf(android.text.InputFilter.LengthFilter(if (lines == 1) 120 else 1000))
        }
        val msg = field("An idea, a bug, a kind word…", 3)
        val reach = field("How can STAR reach you? (optional)", 1)
        box.addView(msg, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(reach, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        val note = label("Anonymous, unless you add a way to reach you.", 12.5f, Pal.muted).apply { gravity = Gravity.CENTER }
        var busy = false
        box.addView(btn("Send to OWO", Btn.RED) {
            val m = msg.text.toString().trim()
            if (m.length < 2) { msg.requestFocus(); note.text = "Write a few words first." }
            else if (!busy) {
                busy = true; note.text = "Sending…"
                Love.feedback(this, m, reach.text.toString()) { ok ->
                    busy = false; dlg.dismiss(); owo.react("saved")
                    owoSay(if (ok) "thank you! STAR will read this ♥" else "got it! it's saved and will reach STAR soon ♥", true)
                }
            }
        }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(note, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(label("Prefer email? starscientist.contact@gmail.com", 12.5f, Pal.muted).apply {
            gravity = Gravity.CENTER; setPadding(0, dpi(6), 0, dpi(6)); paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener {
                val mail = "starscientist.contact@gmail.com"
                try { startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO,
                    android.net.Uri.parse("mailto:$mail?subject=" + android.net.Uri.encode("OWO TIK feedback")))) }
                catch (_: Exception) {
                    getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("email", mail))
                    note.text = "No email app here, so the address is copied ✓"
                }
            }
        }, lin(MATCH, WRAP).apply { topMargin = dpi(2) })
        box.addView(android.view.View(this).apply { setBackgroundColor(alpha(Pal.ink, 0.12f)) }, lin(MATCH, dpi(1)).apply { topMargin = dpi(20); bottomMargin = dpi(18) })
    }

    /** once after an update: what changed, in a short list */
    private fun whatsNewSheet() {
        val (dlg, box) = openSheet()
        box.addView(hand("What's new ✨", 26f, Pal.red))
        box.addView(label("You're on ${Updater.current(this)}. Here's what OWO has been up to:", 13.5f, Pal.muted, Fonts.regular), lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        for ((t, l) in WhatsNew.ITEMS) {
            box.addView(label(t, 15.5f, Pal.red, Fonts.regular).apply { paint.isFakeBoldText = true }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
            box.addView(label(l, 14f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(2) })
        }
        box.addView(btn("Got it, OWO", Btn.RED) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(22) })
        dlg.show(); owo.react("saved")
    }

    /** a reply from STAR to this phone's feedback (shown once) */
    /** the app crashed last time: say sorry once, and offer to tell STAR what happened */
    /** Share: send the app itself (offline, no data for the friend) or just a link */
    private var wasWelcomed = false     // true from the second launch on: never ask for a code on top of the welcome

    private fun shareSheet() {
        Tour.used(this, "keepsakes")
        val (dlg, box) = openSheet()
        box.addView(hand("Share OWO TIK", 26f, Pal.red))
        Love.myCode(this)?.let { code ->
            val n = Love.brought(this)
            box.addView(label(if (n > 0) "Your invite code: $code · you've brought $n friend${if (n == 1) "" else "s"} 🏆" else "Your invite code: $code. Friends type it once and you get the credit 🏆",
                14f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        }
        box.addView(android.widget.LinearLayout(this).apply { gravity = Gravity.CENTER
            for ((t, art, need) in listOf(Triple("Silver Pin", R.drawable.keepsake_pin, 5), Triple("Gold Crown", R.drawable.keepsake_crown, 20))) { val got = Love.friends(this@MainActivity) >= need
                addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(art); alpha = if (got) 1f else 0.35f; if (!got) colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) }) }, android.widget.LinearLayout.LayoutParams(dpi(30), dpi(30)).apply { marginStart = dpi(8) })
                addView(label(t, 14f, Pal.ink, Fonts.regular).apply { alpha = if (got) 1f else 0.35f; setPadding(dpi(6), 0, dpi(8), 0) }) }
        }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(label(Love.ladderLine(this), 13.5f, Pal.red, Fonts.regular).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        if (Love.canThankFriend(this)) box.addView(label("Got a friend's code? Type it here ›", 14.5f, Pal.red, Fonts.regular).apply { setPadding(0, dpi(12), 0, dpi(2)); setOnClickListener { dlg.dismiss(); inviteAskSheet() } }, lin(MATCH, WRAP))
        box.addView(btn("Send the app itself", Btn.RED) { dlg.dismiss(); if (!ShareApp.sendApk(this)) ShareApp.send(this) }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label(ShareApp.offlineLine(this), 14f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(QrView(this, Spread.link(this)), lin(dpi(148), dpi(148)).apply { topMargin = dpi(18); gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(label("Friend next to you? Let them scan this.", 13.5f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        if (Stickers.can(this)) box.addView(label("Add OWO's stickers to WhatsApp ›", 15f, Pal.red, Fonts.medium).apply { gravity = Gravity.CENTER; setPadding(0, dpi(16), 0, 0)
            setOnClickListener { if (Stickers.add(this@MainActivity)) dlg.dismiss() else say("WhatsApp didn't open. Try again?") } }, lin(MATCH, WRAP))
        if (Stickers.can(this) && Stickers.luganda(this)) box.addView(label("Add the Luganda ones too ›", 15f, Pal.red, Fonts.medium).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, 0)
            setOnClickListener { if (Stickers.add(this@MainActivity, Stickers.LUGANDA)) dlg.dismiss() else say("WhatsApp didn't open. Try again?") } }, lin(MATCH, WRAP))
        box.addView(label("Send a link instead", 15f, Pal.ink, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(16), 0, dpi(6)); setOnClickListener { dlg.dismiss(); ShareApp.send(this@MainActivity) } }, lin(MATCH, WRAP))
        box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(10), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    /** asked once, on a new install's second launch: who sent you OWO? (credits the friend's code) */
    private fun inviteAskSheet(link: String? = null) {
        val ready = link ?: Spread.kept(this) ?: Spread.codeIn(try { getSystemService(android.content.ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() } catch (_: Exception) { null })
            ?.takeIf { it != Love.myCode(this) }
        Love.askedInvite(this)
        val (dlg, box) = openSheet()
        box.addView(hand("Did a friend send you OWO?", 26f, Pal.red))
        box.addView(label(if (ready != null) "Their code came with the link. One tap and they get a trophy, you get OWO's eternal gratitude." else "Type their invite code. They get a trophy, you get OWO's eternal gratitude.", 15f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        val code = android.widget.EditText(this).apply {
            hint = "Their code, like K7F2X"; setHintTextColor(alpha(Pal.muted, 0.85f)); setTextColor(Pal.ink); textSize = 17f; typeface = Fonts.regular
            background = shape(alpha(Pal.ink, 0.06f), dp(14f), dpi(1), alpha(Pal.ink, 0.14f)); setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
            isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(android.text.InputFilter.LengthFilter(8), android.text.InputFilter.AllCaps()); letterSpacing = 0.12f
            if (ready != null) setText(ready)
        }
        box.addView(code, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        val why = label("", 13.5f, Pal.muted, Fonts.regular).apply { visibility = View.GONE }
        box.addView(why, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        var busy = false
        box.addView(btn("Thank my friend", Btn.RED) {
            if (busy) return@btn
            busy = true; why.visibility = View.GONE
            Love.redeem(this, code.text.toString()) { r ->
                busy = false
                if (r == null) { dlg.dismiss(); android.widget.Toast.makeText(this, "Done! Your friend just got a trophy 🏆", android.widget.Toast.LENGTH_LONG).show() }
                else { why.text = r; why.visibility = View.VISIBLE }
            }
        }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(label("No, I found it myself", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        if (link != null) dlg.setOnDismissListener { if (!isChangingConfigurations && !isDestroyed) invited = null }
        dlg.show()
    }

    /** a milestone reached: a square card for socials (each milestone offered once) */
    private fun bragSheet(n: Int) {
        Spread.shown(this)
        cardSheet(Brag.card(this, n), "Show it off? 🎬", "A card for your socials. Your friends see the number, OWO gets a tiny ad. Everyone wins.") { Brag.answered(this, n) }
    }
    /** what the Wi-Fi queue kept off mobile data: once per mark (1, 5, 10 GB...) */
    private fun dataSheet(gb: Int) { Spread.shown(this)
        cardSheet(Brag.dataCard(this, gb), "OWO saved you $gb GB 🥹", "That's how much waited for free Wi-Fi instead of using your mobile data. Worth a little brag.", "OWO saved me $gb GB of mobile data.") { Spread.dataShown(this, gb) } }
    /** the year in saves: from "your lab" any time, and offered once around New Year */
    private fun yearSheet(y: Int, asked: Boolean) {
        val data = Year.of(Tik.history(this), y); if (!asked) Spread.shown(this)
        cardSheet(Brag.yearCard(this, data), "Your $y in TIK 🎬", if (asked) "Here's your year so far, ready for your Status." else "What a year. Your friends should probably know.", "My $y in OWO TIK.") { if (!asked) Spread.yearShown(this, y) } }

    private fun cardSheet(bmp: Bitmap, title: String, line: String, said: String = "Saved with OWO TIK.", answered: () -> Unit) {
        val (dlg, box) = openSheet()
        box.addView(hand(title, 26f, Pal.red))
        box.addView(label(line, 14.5f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        val pic = android.widget.ImageView(this).apply {
            setImageBitmap(bmp); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            clipToOutline = true; outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(14f)) }
            }
        }
        box.addView(pic, lin(dpi(270), dpi(270)).apply { topMargin = dpi(16); gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(btn("Share it", Btn.RED) { answered(); dlg.dismiss(); Brag.share(this, bmp, said) }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
        box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { answered(); dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.setOnCancelListener { answered() }
        dlg.show()
    }

    // ---------------------------------------------------------------- sending a save to someone
    /** the Share button on every save: straight to Android's share list; a song can also become a card for Status */
    private fun shareSave(uri: Uri, mime: String, title: String) {
        val video = mime.startsWith("video/")
        val blink = (video || mime.startsWith("audio/")) && try { android.media.MediaMetadataRetriever().run { setDataSource(this@MainActivity, uri); val ms = extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0; release(); ms < 3000 } } catch (_: Exception) { false }      // too short for a clip
        if (blink || !video && !mime.startsWith("audio/")) { if (!Spread.shareFile(this, uri, mime, title)) say("Couldn't share it. Maybe it was deleted."); return }
        val (dlg, box) = openSheet()
        box.addView(hand(if (video) "Share this video" else "Share this song", 26f, Pal.red).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
        box.addView(label(title, 15f, Pal.ink, Fonts.medium).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(btn("Make a Status video", Btn.RED) { dlg.dismiss(); songCardSheet(uri, title, video) }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label("Up to ${SongCard.SECS} seconds of the best part, with OWO dancing ${if (video) "in the corner" else "to it"}.", 13.5f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        box.addView(btn(if (video) "Send the video" else "Send the song", Btn.OUTLINE) { dlg.dismiss(); if (!Spread.shareFile(this, uri, mime, title)) say("Couldn't share it. Maybe it was deleted.") }, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        dlg.show()
    }

    /** makes the song's (or the video's) clip for Status, shows it with sound, then shares it; closing the sheet stops everything */
    private fun songCardSheet(uri: Uri, title: String, video: Boolean) {
        val (dlg, box) = openSheet(); val gone = java.util.concurrent.atomic.AtomicBoolean()
        val head = hand("OWO is putting on dancing shoes…", 24f, Pal.red).apply { gravity = Gravity.CENTER }
        box.addView(head, lin(MATCH, WRAP))
        val stage = FrameLayout(this); box.addView(stage, lin(dpi(207), dpi(368)).apply { topMargin = dpi(14); gravity = Gravity.CENTER_HORIZONTAL })
        val pct = FillBox(this); stage.addView(pct, FrameLayout.LayoutParams(MATCH, MATCH))
        val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; box.addView(slot, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        slot.addView(btn("Cancel", Btn.OUTLINE) { dlg.dismiss() }, lin(MATCH, WRAP))
        var player: android.widget.VideoView? = null
        dlg.setOnDismissListener { gone.set(true); try { player?.stopPlayback() } catch (_: Exception) {}; window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); dlg.show()
        kotlin.concurrent.thread(name = "owo-songcard") {
            val bm = try { contentResolver.loadThumbnail(uri, Size(640, 640), null) } catch (_: Exception) { null }
            bm?.let { b -> runOnUiThread { pct.from(b)
                if (video && b.width > b.height) { stage.layoutParams = stage.layoutParams.apply { width = dpi(300); height = dpi(300) * b.height / b.width }; stage.requestLayout() } } }        // a wide video gets a wide box
            val f = SongCard.make(this, uri, title, video, { gone.get() || isDestroyed }) { p -> runOnUiThread { pct.set(p) } }
            runOnUiThread {
                if (gone.get() || isFinishing || isDestroyed) return@runOnUiThread
                if (f == null) { dlg.dismiss(); say(if (video) "OWO couldn't make a clip from this video. Sending the video itself still works." else "OWO couldn't make a video from this song. Sending the song itself still works."); return@runOnUiThread }
                head.text = "Ready for your Status 🎧"; stage.removeAllViews(); slot.removeAllViews()
                val v = android.widget.VideoView(this); player = v
                v.setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                v.setOnPreparedListener { mp -> mp.isLooping = true; v.start() }; v.setOnErrorListener { _, _, _ -> true }
                v.setVideoPath(f.path); stage.addView(v, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
                slot.addView(btn("Share it", Btn.RED) { dlg.dismiss(); Brag.shareSong(this, f) }, lin(MATCH, WRAP))
                slot.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
            }
        }
    }

    /** right after a file was sent to someone: would they like TIK as well? */
    private fun sendTooSheet() {
        Spread.askedToo(this)
        val (dlg, box) = openSheet()
        box.addView(hand("They don't have TIK? Send it too", 26f, Pal.red).apply { gravity = Gravity.CENTER })
        box.addView(label("Then they can save their own and stop asking you. " + ShareApp.offlineLine(this), 15f, Pal.ink, Fonts.regular).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(btn("Send TIK too", Btn.RED) { Spread.saidToo(this, true); dlg.dismiss(); if (!ShareApp.sendApk(this)) ShareApp.send(this) }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label("They have it", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { Spread.saidToo(this@MainActivity, false); dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.setOnCancelListener { Spread.saidToo(this, false) }
        dlg.show()
    }

    /** a friend used this phone's code: celebrate once, nudge another share */
    private fun cheerSheet() {
        val n = Love.brought(this)
        val (dlg, box) = openSheet()
        box.addView(hand("You brought a friend! 🏆", 26f, Pal.red))
        box.addView(label(if (n == 1) "Someone joined OWO with your invite code. OWO is proud of you." else "$n friends have joined OWO with your code. OWO is considering naming a sandwich after you.",
            16f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(btn("Send it to one more", Btn.RED) { dlg.dismiss(); shareSheet() }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label("Nice", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    /** a keepsake reached (5 friends = Silver Pin, 20 = Gold Crown): shown once, a proper moment */
    private fun keepsakeSheet(tier: Int) {
        val n = Love.friends(this)
        val (dlg, box) = openSheet()
        if (tier >= 20 && !Perk.on) dlg.setOnDismissListener { if (!isFinishing) recreate() }   // Studio Pass: put the gold look on
        box.addView(android.widget.ImageView(this).apply { setImageResource(if (tier >= 20) R.drawable.keepsake_crown else R.drawable.keepsake_pin); scaleX = .5f; scaleY = .5f; alpha = 0f; animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(150).setDuration(650).setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start() }, lin(dpi(150), dpi(150)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        box.addView(hand(Love.keepsakeTitle(tier), 26f, Pal.red))
        box.addView(label(Love.keepsakeLine(tier, n) + (if (tier >= 20) "\n\nStudio Pass unlocked: gold records, gold film, golden headphones and a shinier save sound. Fancy." else ""),
            16f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(btn("Show it off", Btn.RED) { dlg.dismiss(); if (!Brag.shareKeepsake(this, tier)) shareSheet() }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label("Wear it proudly", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    /** ADD A SITE. failed = the link that just failed (its site is filled in, then it's tried again); null = added by hand */
    private fun addSiteSheet(failed: String?) {
        val (dlg, box) = openSheet()
        box.addView(hand(if (failed != null) "OWO hasn't met this site yet 👋" else "Add a site", 26f, Pal.red))
        box.addView(label((if (failed != null) "This site and OWO haven't been introduced yet. Introduce them? " else "Got a site TIK doesn't open yet? Introduce it to OWO. ") +
            "Once it's added, OWO gives this site its special treatment: this link and every one after it from the same site.",
            15f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(caps("Site"), lin(WRAP, WRAP).apply { topMargin = dpi(16) })
        val field = android.widget.EditText(this).apply {
            setText(failed?.let { Sites.host(it) } ?: ""); hint = "example.com  (or paste any link from it)"
            setHintTextColor(alpha(Pal.muted, 0.85f)); setTextColor(Pal.ink); textSize = 16f; typeface = Fonts.medium; isSingleLine = true
            background = shape(alpha(Pal.ink, 0.06f), dp(14f), dpi(1), alpha(Pal.ink, 0.14f)); setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
            filters = arrayOf(android.text.InputFilter.LengthFilter(300))
        }
        box.addView(field, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        box.addView(label("Worth a try: sites that lock their videos (paid streaming, logins) still won't open up.",
            13f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(btn("OK", Btn.RED) {
            val h = Sites.add(this, field.text.toString())
            if (h == null) { field.error = "That doesn't look like a site"; return@btn }
            dlg.dismiss(); Sound.play("paste"); owo.react("paste"); Love.wantSite(this, h)
            failOffered = ""          // if the sniffer can't crack it either, "tell STAR" may show for this link
            if (failed != null) {     // try the link again, the new way
                val k = kind.ifBlank { Bus.kind }.takeIf { it == "video" || it == "audio" } ?: "video"
                val hh = if (kind.isNotBlank()) this.h else if (k == "video") Tik.BEST else 0
                link.setText(failed); owoSay("nice to meet you, $h!", true); check(k, hh)
            } else say("$h added. OWO will remember it.")
        }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
        box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    /** YOUR SITES (About): see them, remove one, add one */
    private fun sitesSheet(onChange: () -> Unit) {
        val (dlg, box) = openSheet()
        box.addView(hand("Your sites", 26f, Pal.red))
        val list = Sites.list(this)
        box.addView(label(if (list.isEmpty()) "None yet. When a site doesn't work, OWO offers to add it, or add one yourself."
            else "OWO gives links from these sites its special treatment. Tap one to remove it.", 14.5f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        list.forEach { site ->
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(14), dpi(12), dpi(14), dpi(12))
                background = shape(alpha(Pal.ink, 0.06f), dp(14f))
                addView(label(site, 16f, Pal.ink, Fonts.medium), lin(0, WRAP, 1f))
                addView(label("remove", 13.5f, Pal.red, Fonts.medium))
                setOnClickListener { Sites.remove(this@MainActivity, site); dlg.dismiss(); onChange(); sitesSheet(onChange) }
            }
            box.addView(row, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        }
        box.addView(btn("+ Add a site", Btn.RED) { dlg.dismiss(); addSiteSheet(null) }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
        box.addView(label("Done", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    private fun crashSheet() {
        val (dlg, box) = openSheet()
        box.addView(hand("Oops, OWO tripped 🙈", 26f, Pal.red))
        box.addView(label("OWO tripped over a cable and the app closed. Sorry! A short note about what broke (nothing personal) is on its way to STAR, so the fix comes in the next update.", 16f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(label("Remember what you tapped just before? Telling STAR gets it fixed twice as fast. (Fixing speed not scientifically measured.)", 14f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(btn("Tell STAR what happened", Btn.RED) { dlg.dismiss(); supportSheet() }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.show()
    }

    private fun replySheet(r: Love.Reply) {
        val (dlg, box) = openSheet()
        dlg.setOnDismissListener { Love.replyRead(this, r.id) }      // counted as read only once it was on screen
        box.addView(hand("STAR replied ♥", 26f, Pal.red))
        if (r.quote.isNotBlank()) box.addView(label("You wrote: “${r.quote}”", 13.5f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        box.addView(label(r.message, 16.5f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f); setTextIsSelectable(true) },
            lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(btn("Thanks, OWO", Btn.RED) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        dlg.show(); owo.react("saved")
    }

    /** right after a happy moment: a tip (or, where tipping can't work, a friend share). Once a month at most. */
    private fun tipSheet() {
        val (dlg, box) = openSheet()
        val tip = TipJar.canTip(this)
        box.addView(hand("OWO did good today? 🎬", 26f, Pal.red))
        box.addView(label(TipJar.line(this), 14.5f, Pal.muted, Fonts.regular).apply { setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        val go: () -> Unit = if (tip) ({ supportSheet() }) else ({ shareSheet() })
        box.addView(btn(if (tip) "Tip STAR ☕" else "Tell a friend", Btn.RED) { TipJar.answered(this, true); dlg.dismiss(); go() }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
        box.addView(label("Maybe later", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { TipJar.answered(this@MainActivity, false); dlg.dismiss() } }, lin(MATCH, WRAP))
        dlg.setOnCancelListener { TipJar.answered(this, false) }
        dlg.show()
    }

    private fun supportSheet() {
        val (dlg, box) = openSheet()
        feedbackCard(box, dlg)
        box.addView(hand("keep the lab running ♥", 26f, Pal.red))
        box.addView(label("Support OWO", 28f, Pal.ink, Fonts.bold))
        box.addView(label(Support.NOTE, 14.5f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(label(Support.SOON, 14.5f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        box.addView(btn("Tell a friend", Btn.RED) { dlg.dismiss(); shareSheet() }, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        dlg.show()
    }

    /** small strip while an update waits (after "Later"): one tap opens the update sheet */
    private fun updStrip() {
        updSlot.removeAllViews()
        val r = Updater.available(this) ?: return
        val ready = Updater.ready(this, r)
        updSlot.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16), dpi(11), dpi(14), dpi(11))
            background = shape(alpha(Pal.red, 0.10f), dp(16f), dpi(1), alpha(Pal.red, 0.4f))
            addView(label("✦  TIK ${r.version} is " + (if (ready) "ready to install" else "out"), 14f, Pal.ink, Fonts.medium), lin(0, WRAP, 1f))
            addView(label(if (ready) "Install →" else "Update →", 13.5f, Pal.red, Fonts.bold))
            setOnClickListener { offerUpdate(r) }
        }, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpi(14) })
    }

    private fun offerUpdate(r: Updater.Release) {
        val (dlg, box) = openSheet()
        box.addView(hand("fresh out the lab!", 24f, Pal.red))
        box.addView(label("OWO TIK ${r.version}", 28f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(2) })
        box.addView(label("You have ${Updater.current(this)}", 14f, Pal.muted))
        if (r.notes.isNotBlank()) box.addView(label(r.notes.replace("**", "").take(600), 14f, alpha(Pal.ink, 0.8f)).apply {
            setLineSpacing(0f, 1.25f) }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        val ready = Updater.ready(this, r)
        val info = label(if (ready) "Already downloaded on free Wi-Fi · installs in seconds"
            else "%.1f MB".format(r.size / 1048576.0) + if (Updater.metered(this)) " · on mobile data" else " · on Wi-Fi",
            13.5f, if (ready) Pal.green else Pal.muted, Fonts.medium).apply { gravity = Gravity.CENTER }
        box.addView(info, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        box.addView(btn(if (ready) "Install now" else "Update now", Btn.RED) { Updater.start(this, r) { info.text = it } },
            lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        box.addView(btn("Later", Btn.OUTLINE) { Updater.later(this, r); dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
        dlg.setOnDismissListener { updStrip() }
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
