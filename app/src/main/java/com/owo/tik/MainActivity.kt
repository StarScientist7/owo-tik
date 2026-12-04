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
    private lateinit var link: EditText
    private lateinit var net: TextView
    private lateinit var status: TextView
    private lateinit var btnPaste: TextView
    private lateinit var btnQueue: TextView
    private lateinit var ver: TextView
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
    private lateinit var gSlow: TextView
    private var slowSince = 0L
    private lateinit var gFill: View
    private lateinit var btnOpen: TextView
    // shelf
    private lateinit var shelf: LinearLayout
    private val thumbs = LruCache<String, Bitmap>(40)
    private val loader = Executors.newFixedThreadPool(2)
    // tour targets
    private lateinit var scroll: ScrollView
    private lateinit var linkBox: View
    private lateinit var formatsRow: View
    private lateinit var shelfHead: View
    private lateinit var aboutBtn: View
    private lateinit var tipSlot: FrameLayout
    private lateinit var updSlot: FrameLayout

    private var lastClip = ""
    private var previewThumb: Bitmap? = null
    private var kind = ""; private var h = 1080; private var url = ""; private var title = ""; private var key = ""
    private var recheck = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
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
                    android.graphics.RectF(t.right + gap, 0f, i.left - dp(2f), row.bottom.toFloat()),             // beside the title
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
            hint = "Paste a link from any app"; setHintTextColor(Pal.muted); setTextColor(Pal.ink)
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
        lc.addView(link, lin(0, WRAP, 1f)); lc.addView(btnPaste); linkBox = lc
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
        col.addView(formats, lin(MATCH, WRAP)); formatsRow = formats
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
        // honest note when a download crawls: TIK has no server, so slowness is the network or the site
        gSlow = hand("slow network: that's your connection (or the site), not TIK", 18f, Pal.red).apply {
            gravity = Gravity.CENTER; visibility = View.GONE }
        prog.addView(gSlow, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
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
        col.addView(sh, lin(MATCH, WRAP).apply { topMargin = dpi(26); bottomMargin = dpi(8) }); shelfHead = sh
        shelf = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(shelf, lin(MATCH, WRAP))

        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        ver = label("yt-dlp: starting the engine…", 12.5f, Pal.muted)
        foot.addView(ver, lin(0, WRAP, 1f))
        foot.addView(btn("Update yt-dlp", Btn.OUTLINE) { updateYtdlp() }.apply { textSize = 13f; setPadding(dpi(14), dpi(9), dpi(14), dpi(9)) })
        col.addView(foot, lin(MATCH, WRAP).apply { topMargin = dpi(24) })

        setContentView(frame)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)   // welcome waits for the answer
        else scroll.postDelayed({ welcomeOrTip() }, 600)
        refreshVer()   // first start unpacks python + yt-dlp
        takeShared(intent)
        if (Tik.queue(this).isNotEmpty()) QueueJob.schedule(this)   // safety net: re-arm the queue
    }

    private fun tap(v: View) = v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); takeShared(i) }

    /** TikTok/YouTube Share button -> link goes straight into the box */
    private fun takeShared(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        Tik.findLink(i.getStringExtra(Intent.EXTRA_TEXT))?.let { Tour.used(this, "share"); Sound.play("paste"); owo.react("paste"); owoSay(OwoLines.paste(it)); link.setText(it); lastClip = it; cancelChoice("Link received. Pick video, audio or picture.") }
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
        super.onResume()
        Updater.resume(this); Love.resume(this)
        Updater.check(this, "owo-tik", false) { r -> updStrip(); r?.let { offerUpdate(it) } }
        refreshNet(); refreshShelf()
        Bus.listener = { s ->
            when {   // only while TIK is on screen; the notification has its own sound otherwise
                s.startsWith("✅") -> { Sound.play(if (Bus.kind == "picture") "shutter" else "saved"); owo.react("saved"); owoSaved(Bus.kind, Bus.lastTitle) }
                s.startsWith("❌") -> { Sound.play("failed", 0.8f); owo.react("failed"); owoSay(OwoLines.failed(), force = true) }
            }
            say(s); endProgress(s); refreshShelf()
        }
        Bus.onProgress = { p, info, t -> progress(p, info, t) }
        Bus.engine = { s ->
            if (s.startsWith("yt-dlp updated")) Sound.play("fresh") else if (s.startsWith("yt-dlp update failed")) Sound.play("failed", 0.6f)
            say(s); refreshVer()
        }
        if (Bus.active) progress(Bus.lastP, Bus.lastInfo, Bus.lastTitle)
        else if (Bus.last.isNotBlank()) { say(Bus.last); prog.visibility = View.GONE }
        refreshVer()
        Tik.autoUpdate(this)
    }

    override fun onPause() { owo.removeCallbacks(idle); Love.pause(this); Bus.listener = null; Bus.onProgress = null; Bus.engine = null; super.onPause() }

    private fun refreshVer() {
        if (Tik.updating) { ver.text = "yt-dlp updating…"; return }
        thread { val v = Tik.version(this); runOnUiThread { ver.text = if (v == "bundled") "yt-dlp built-in (old)" else "yt-dlp $v" } }
    }

    /** Android only lets apps read the clipboard while focused */
    override fun onWindowFocusChanged(f: Boolean) {
        super.onWindowFocusChanged(f)
        if (!f) return
        playSignature()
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
        gArt.spinning = true; gArt.progress = p; dot.live = true; owo.busy(true)
        btnOpen.visibility = View.GONE
        gTitle.text = t
        gFill.scaleX = (p.coerceAtLeast(0f) / 100f)
        val verb = when (Bus.kind) { "audio" -> "Spinning up"; "picture" -> "Developing"; else -> "Rolling" }
        gInfo.text = if (p < 0) "$verb…" else "%.0f%%".format(p) + if (info.isNotBlank()) "  ·  $info" else ""
        slowNote(info)
    }

    /** under 100 KB/s for 8 seconds in a row -> show the note; it goes away when speed recovers */
    private fun slowNote(info: String) {
        val m = Regex("""([\d.]+)\s*(GB|MB|KB|B)/s""").find(info)
        val bps = m?.let { val n = it.groupValues[1].toDoubleOrNull() ?: return@let null
            n * when (it.groupValues[2]) { "GB" -> 1073741824.0; "MB" -> 1048576.0; "KB" -> 1024.0; else -> 1.0 } }
        val now = System.currentTimeMillis()
        if (bps == null) return                       // no speed yet (starting / finishing): leave as is
        if (bps < 100 * 1024) { if (slowSince == 0L) slowSince = now } else slowSince = 0L
        val show = slowSince != 0L && now - slowSince >= 8_000
        if (show != (gSlow.visibility == View.VISIBLE)) gSlow.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun endProgress(s: String) {
        slowSince = 0L; gSlow.visibility = View.GONE
        dot.live = false; owo.busy(false)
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
        if (c != null) { link.setText(c); lastClip = c; Sound.play("paste"); owo.react("paste"); owoSay(OwoLines.paste(c)); say("Pasted. Pick video, audio or picture.") } else say("No link on the clipboard.")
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
        if (k == "audio" || k == "picture") Tour.used(this, k)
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
        Tour.used(this, "lower")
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
    /** files deleted in Gallery/Files drop off the shelf (checked off the main thread) */
    private fun refreshShelf() {
        val gen = ++shelfGen
        loader.execute {
            val q = Tik.queue(this).map { listOf("", it.first, "", it.second, "", "queued") }
            val rows = q + Tik.shelfRows(this, 12)
            runOnUiThread { if (gen == shelfGen && !isDestroyed) drawShelf(rows) }
        }
    }

    private fun drawShelf(rows: List<List<String>>) {
        shelf.removeAllViews()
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
            this.queued = queued; cover = true
            if (type == "picture") { caption = if (queued) "waiting…" else shortDate(row[0]); rotation = listOf(-3f, 2f, -1.5f, 3f)[row[3].length % 4] }
        }
        box.addView(art, lin(MATCH, dpi(92)))
        if (type != "picture" || queued) box.addView(label(if (queued) "Waiting for Wi-Fi" else row[3], 12f,
            if (queued) Pal.muted else Pal.ink, Fonts.medium).apply { gravity = Gravity.CENTER; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END }, lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        if (BuildConfig.DEBUG && uri?.startsWith("demo:") == true) {         // test copy screenshots: a picture from files/
            art.bmp = android.graphics.BitmapFactory.decodeFile(java.io.File(filesDir, uri.removePrefix("demo:")).path)
        } else if (uri != null) {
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
        Tour.used(this, "update")
        if (!Updater.online(this)) { say("No internet right now. Connect, then tap Update yt-dlp."); return }
        Tik.updateAsync(this)?.let { say(it) } ?: refreshVer()
    }

    private fun about() = Tour.used(this, "about").let { aboutSheet("OWO TIK", "grab it, keep it.",
        "Saves videos, songs (MP3 with cover) and pictures from TikTok, YouTube and more. Shows how much data it will use first, " +
            "and can wait for free Wi-Fi.",
        emptyList(),
        "StarScientist7/owo-tik", onUpdate = { checkUpdates() }, onSupport = { supportSheet() }, love = true,
        extra = { labCard() }, onTour = { tour() }, sound = true) }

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
        if (!Tour.welcomed(this)) { Tour.welcome(this, "OWO TIK") { tour() }; return }
        val t = Tour.pickTip(this, tips()) ?: return
        tipSlot.addView(Tour.tipCard(this, scroll, t), FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dpi(14) })
    }

    private fun stShare() = Stop("share or paste",
        "In TikTok or YouTube, tap Share → OWO TIK and the link lands here. Or copy a link and tap Paste.", { listOf(linkBox) })
    private fun stPick() = Stop("pick what you want",
        "Video (up to 1080p), Audio (an MP3 with its cover art) or Picture (the cover, full quality).", { listOf(formatsRow) })
    private fun stQueue() = Stop("the Wi-Fi chip",
        "Green means free Wi-Fi: download away. On mobile data, tap \"Queue it for free Wi-Fi\" and TIK grabs it later by itself.",
        { listOf(net, btnQueue) })
    private fun stLab() = Stop("the  i  button",
        "Your lab (everything you've saved), app updates, and Support OWO. You can replay this tour from there too.", { listOf(aboutBtn) })

    private fun tourStops(): List<Stop> {
        var demo = false
        return listOf(
            stShare(), stPick(),
            Stop("see the cost first",
                "Before anything downloads, TIK shows how much data it will use. Download it, go Lower to save data, or say No.",
                { listOf(preview) },
                before = {
                    if (preview.visibility != View.VISIBLE && kind.isBlank()) {   // show an example card for the tour
                        demo = true; pArt.kind = "video"; pTitle.text = "An example video"; pInfo.text = "1080p · 0:42"
                        pData.text = "≈ 12.4 MB"; btnGo.text = "Get ≤1080p"; btnGo.visibility = View.VISIBLE
                        btnLower.visibility = View.VISIBLE; preview.visibility = View.VISIBLE
                    }
                },
                after = { if (demo) { demo = false; preview.visibility = View.GONE } }),
            stQueue(),
            Stop("your shelf",
                "Your downloads as reels, records and Polaroids. Tap one to open it. Delete it in your gallery and it tidies itself away.",
                { listOf(shelfHead, shelf) }),
            stLab())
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

    private fun tips() = promosAfter(listOf(
        Tip("share", "You can skip copy-paste: in TikTok or YouTube tap Share → OWO TIK.", stShare()),
        Tip("queue", "On mobile data? Queue links and TIK downloads them on free Wi-Fi, even while closed.", stQueue()),
        Tip("audio", "Audio saves an MP3 with the cover art built in, ready for your music app.", stPick()),
        Tip("about", "Tap  i  to see your lab: how much you've saved and how much data the Wi-Fi queue kept off your bundle.", stLab()),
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
        fun sz(b: Long) = if (b < 1048576) "${(b + 1023) / 1024} KB" else Tik.fmtSize(b)
        loader.execute {
            val l = Tik.lab(this)
            runOnUiThread {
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
