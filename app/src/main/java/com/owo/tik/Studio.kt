package com.owo.tik

// OWO TIK "media lab" kit: bright studio desk, bold black type, one tomato-red record accent.
// Fonts: Space Grotesk (titles/body) and Caveat (handwritten labels), both SIL OFL.

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** follows the phone: bright studio desk by day, dark studio at night */
object Pal {
    var dark = false
    var bg = 0; var card = 0; var ink = 0; var onInk = 0; var muted = 0; var line = 0
    var red = 0; var green = 0; var vinyl = 0; var holes = 0; var gold = 0; var blue = 0; var disc = 0
    private fun c(v: Long) = v.toInt()
    fun load(ctx: Context) {
        dark = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (dark) {
            bg = c(0xFF131313); card = c(0xFF1F1F1F); ink = c(0xFFF2F0EB); onInk = c(0xFF131313); muted = c(0xFF9A958D)
            line = c(0xFF2E2E2E); red = c(0xFFFF5A3C); green = c(0xFF4CC27A); vinyl = c(0xFF0B0B0B); holes = c(0xFF4A4A4A)
            gold = c(0xFFF2B33D); blue = c(0xFF5AB8E8); disc = c(0xFFEDEAE4)   // white record on the dark desk
        } else {
            bg = c(0xFFF3F1EC); card = c(0xFFFFFFFF); ink = c(0xFF121212); onInk = c(0xFFFFFFFF); muted = c(0xFF8A867F)
            line = c(0xFFE3DFD7); red = c(0xFFFF4A2B); green = c(0xFF2E9E5B); vinyl = c(0xFF161616); holes = c(0xFFE9E6DF)
            gold = c(0xFFC98A0E); blue = c(0xFF1C8AC4); disc = c(0xFF0B0B0B)
        }
        Perk.on = Love.friends(ctx) >= 20
        if (Perk.on) { disc = c(if (dark) 0xFFE2B54A else 0xFFC9962A); vinyl = c(0xFF2B1F08); holes = c(0xFFC9A24A) }   // Studio Pass: gold record, gold film
    }
}

/** Studio Pass: TIK's perk for the Gold Crown (20 friends): gold record and film, golden headphones, a shinier save sound, gold widget glow */
object Perk { var on = false }

object Fonts {
    lateinit var regular: Typeface; lateinit var medium: Typeface; lateinit var bold: Typeface; lateinit var hand: Typeface
    private fun v(ctx: Context, f: String, w: Int) =
        Typeface.Builder(ctx.assets, "fonts/$f").setFontVariationSettings("'wght' $w").build()
    fun load(ctx: Context) {
        if (::regular.isInitialized) return
        regular = v(ctx, "grotesk.ttf", 400); medium = v(ctx, "grotesk.ttf", 500); bold = v(ctx, "grotesk.ttf", 700)
        hand = v(ctx, "caveat.ttf", 600)
    }
}

fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun Context.dpi(v: Number) = dp(v.toFloat()).roundToInt()
/** [over] laid on [base] at strength [t] (0..1), solid result */
fun blend(base: Int, over: Int, t: Float): Int {
    fun ch(sh: Int) = (((base shr sh) and 0xFF) * (1 - t) + ((over shr sh) and 0xFF) * t).roundToInt() and 0xFF
    return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}
fun alpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).roundToInt() shl 24)
fun shape(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius; if (stroke > 0) setStroke(stroke, strokeColor)
}
fun ripple(content: Drawable?, radius: Float) =
    RippleDrawable(ColorStateList.valueOf(alpha(Pal.ink, 0.08f)), content, shape(Color.WHITE, radius))
fun Context.label(text: CharSequence, sp: Float, color: Int = Pal.ink, tf: Typeface = Fonts.regular) = TextView(this).apply {
    this.text = text; textSize = sp; setTextColor(color); typeface = tf
}
fun Context.caps(text: String, color: Int = Pal.muted) = label(text.uppercase(), 11f, color, Fonts.bold).apply { letterSpacing = 0.12f }
fun Context.hand(text: String, sp: Float = 20f, color: Int = Pal.ink) = label(text, sp, color, Fonts.hand)
fun lin(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
const val MATCH = -1
const val WRAP = -2

/** white card with a soft shadow */
fun Context.card(v: View, pad: Int = 16) = v.apply {
    background = shape(Pal.card, dp(22f), if (Pal.dark) dpi(1) else 0, Pal.line)
    elevation = if (Pal.dark) 0f else dp(3f)
    outlineSpotShadowColor = alpha(Pal.ink, 0.25f); outlineAmbientShadowColor = alpha(Pal.ink, 0.15f)
    setPadding(dpi(pad), dpi(pad), dpi(pad), dpi(pad))
}

enum class Btn { RED, BLACK, OUTLINE, TEXT }

fun Context.btn(t: String, kind: Btn = Btn.BLACK, click: () -> Unit) =
    label(t, 15f, when (kind) { Btn.RED -> Color.WHITE; Btn.BLACK -> Pal.onInk; else -> Pal.ink }, Fonts.bold).apply {
        gravity = Gravity.CENTER; setPadding(dpi(18), dpi(13), dpi(18), dpi(13))
        val body = when (kind) {
            Btn.RED -> shape(Pal.red, dp(26f)); Btn.BLACK -> shape(Pal.ink, dp(26f))
            Btn.OUTLINE -> shape(0, dp(26f), dpi(2), Pal.ink); Btn.TEXT -> null
        }
        background = ripple(body, dp(26f))
        setOnClickListener { click() }
    }

/** VIDEO | AUDIO | PICTURE: says which one you're looking at, and changes it with one tap. Returns the row and a "show this one" call */
fun Context.kindSwitch(now: String, pick: (String) -> Unit): Pair<View, (String) -> Unit> {
    val row = LinearLayout(this).apply { background = shape(alpha(Pal.ink, 0.07f), dp(25f)); setPadding(dpi(4), dpi(4), dpi(4), dpi(4)) }
    var on = now
    val pills = listOf("video" to "Video", "audio" to "Audio", "picture" to "Picture").map { (k, name) ->
        k to label(name, 14.5f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; maxLines = 1; contentDescription = name
            setOnClickListener { if (on != k) { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); pick(k) } } }
            .also { row.addView(it, lin(0, dpi(42), 1f)) }
    }
    val show = { k: String -> on = k
        for ((n, v) in pills) { v.isSelected = n == k; v.setTextColor(if (n == k) Color.WHITE else Pal.ink)
            v.background = ripple(if (n == k) shape(Pal.red, dp(21f)) else null, dp(21f)) } }
    show(now)
    return row to show
}

@Suppress("DEPRECATION")
fun Activity.studioWindow() {
    window.statusBarColor = Color.TRANSPARENT
    window.navigationBarColor = Pal.bg
    window.setBackgroundDrawable(ColorDrawable(Pal.bg))
    var f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    if (!Pal.dark) f = f or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    window.decorView.systemUiVisibility = f
}

fun Context.scrim() = View(this).apply {
    background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Pal.bg, alpha(Pal.bg, 0.92f), alpha(Pal.bg, 0f)))
}

/** the sheet that's open now, so nothing else opens on top of it */
object Sheets {
    private var dlg = java.lang.ref.WeakReference<Dialog>(null); private var on = java.lang.ref.WeakReference<Activity>(null)
    fun opened(a: Activity, d: Dialog) { on = java.lang.ref.WeakReference(a); dlg = java.lang.ref.WeakReference(d) }
    fun up(a: Activity) = on.get() === a && dlg.get()?.isShowing == true
}
fun Activity.openSheet(): Pair<Dialog, LinearLayout> {
    val dlg = Dialog(this); Sheets.opened(this, dlg)
    val r = dp(28f)
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dpi(22), dpi(10), dpi(22), dpi(26))
        background = GradientDrawable().apply { setColor(Pal.card); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
    }
    box.addView(View(this).apply { background = shape(Pal.line, dp(2f)) }, lin(dpi(38), dpi(4)).apply { bottomMargin = dpi(18) })
    dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dlg.setContentView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(box) })
    dlg.window!!.apply {
        setBackgroundDrawable(ColorDrawable(0)); setLayout(MATCH, WRAP); setGravity(Gravity.BOTTOM)
        setWindowAnimations(android.R.style.Animation_InputMethod); setDimAmount(0.4f)
    }
    return dlg to box
}

fun Activity.ask(title: String, msg: String, yes: String, no: String?, onNo: () -> Unit = {}, onYes: () -> Unit) {
    val (dlg, box) = openSheet()
    box.addView(label(title, 24f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER })
    box.addView(label(msg, 15f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
        lin(MATCH, WRAP).apply { topMargin = dpi(10) })
    box.addView(btn(yes, Btn.RED) { dlg.dismiss(); onYes() }, lin(MATCH, WRAP).apply { topMargin = dpi(22) })
    if (no != null) box.addView(btn(no, Btn.OUTLINE) { dlg.dismiss(); onNo() }, lin(MATCH, WRAP).apply { topMargin = dpi(10) })
    dlg.setOnCancelListener { onNo() }
    dlg.show()
}

fun Activity.aboutSheet(name: String, tagline: String, blurb: String, rows: List<Pair<String, String>>, repo: String,
                        onUpdate: (() -> Unit)? = null, onSupport: (() -> Unit)? = null, love: Boolean = false,
                        extra: (() -> View)? = null, onTour: (() -> Unit)? = null, sound: Boolean = false,
                        extraStop: Pair<String, String>? = null, tour: Boolean = false, onShare: (() -> Unit)? = null) {
    val (dlg, box) = openSheet()
    val stops = ArrayList<Stop>()      // the About tour, built alongside the sheet
    box.addView(ImageView(this).apply { setImageResource(applicationInfo.icon) }, lin(dpi(68), dpi(68)))
    box.addView(label(name, 28f, Pal.ink, Fonts.bold), lin(WRAP, WRAP).apply { topMargin = dpi(8) })
    val ver = packageManager.getPackageInfo(packageName, 0).versionName
    box.addView(caps("Version $ver", Pal.red).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP))
    box.addView(hand(tagline, 22f), lin(WRAP, WRAP).apply { topMargin = dpi(6) })
    box.addView(label(blurb, 14.5f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
        lin(MATCH, WRAP).apply { topMargin = dpi(12) })
    if (love) loveCard(dlg).let { v -> box.addView(v, lin(MATCH, WRAP).apply { topMargin = dpi(16) })
        stops += Stop("the love tracker", "How many phones and computers are using $name right now, and how many have ever opened it. Just counts, never names.", { listOf(v) }) }
    extra?.let { e -> e().let { v -> box.addView(v, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
        extraStop?.let { (t, b) -> stops += Stop(t, b, { listOf(v) }) } } }
    box.addView(View(this), lin(1, dpi(14)))
    val details = ArrayList<View>()
    val all = listOf("PART OF" to "The OWO apps") + rows   // FONTS row removed (STAR, 2026-12-18); the OFL licences ship inside the app's assets
    for ((k, v) in all) {
        box.addView(View(this).apply { setBackgroundColor(Pal.line) }, lin(MATCH, dpi(1)))
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(11), 0, dpi(11)) }
        r.addView(caps(k), lin(dpi(92), WRAP))
        r.addView(label(v, 14f, if (k == "SOURCE") Pal.red else Pal.ink), lin(0, WRAP, 1f))
        if (k == "SOURCE") r.setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$repo"))) }
        box.addView(r, lin(MATCH, WRAP)); details += r
    }
    stops += Stop("the details", "What this app is part of and the fonts it uses.", { details })
    if (sound) {   // SOUNDS on/off row
        box.addView(View(this).apply { setBackgroundColor(Pal.line) }, lin(MATCH, dpi(1)))
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(11), 0, dpi(11)) }
        r.addView(caps("SOUNDS"), lin(dpi(92), WRAP))
        val v = label("", 14f, Pal.ink); r.addView(v, lin(0, WRAP, 1f))
        fun bind() { v.text = if (Sound.on) "On  ·  quiet when the phone is on silent" else "Off"; v.setTextColor(if (Sound.on) Pal.green else Pal.muted) }
        bind(); r.setOnClickListener { Sound.on = !Sound.on; bind(); Sound.play("paste") }
        box.addView(r, lin(MATCH, WRAP))
        stops += Stop("sounds", "Tap to turn the little sounds on or off. They stay quiet whenever your phone is on silent.", { listOf(r) })
    }
    onSupport?.let { f -> btn("Support & feedback ♥", Btn.RED) { dlg.dismiss(); f() }.let { b -> box.addView(b, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
        stops += Stop("support & feedback", "Tell OWO what you think (an idea, a bug, a kind word), straight to the person who makes it. And if OWO helps you, a small tip is welcome. Totally optional.", { listOf(b) }) } }
    box.addView(Love.shareRow(this, { t, s, c -> label(t, s, c) }, Pal.ink, Pal.muted, Pal.red, Pal.line, ask = { off -> countsOffSheet(off) }))
    if (onShare != null) box.addView(markRow { dlg.dismiss(); onShare() })
    // the little tools: one row of drawn tiles instead of a stack of buttons (room for more later, same height)
    val tools = LinearLayout(this)
    val doodles = mutableListOf<Doodle>()
    fun tile(word: String, d: Doodle, go: () -> Unit) {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(0, dpi(12), 0, dpi(10)); background = shape(Pal.card, dp(18f), dpi(1), Pal.line)
            contentDescription = word; isClickable = true
            setOnClickListener { d.sketch(0, 300); Sound.play("paste", 0.6f); postDelayed({ dlg.dismiss(); go() }, 330) }
        }
        t.addView(d, lin(dpi(40), dpi(40)))
        t.addView(TextView(this).apply { text = word; textSize = 17f; setTextColor(Pal.ink); typeface = Fonts.hand; gravity = Gravity.CENTER },
            lin(MATCH, WRAP).apply { topMargin = dpi(6) })
        tools.addView(t, lin(0, WRAP, 1f).apply { if (tools.childCount > 0) leftMargin = dpi(8) })
        doodles += d
    }
    onUpdate?.let { f -> tile("Updates", Doodle(this, "M14,30 L42,30 L42,84 L14,84 Z M20,22 L36,22 L36,30 M42,42 L88,42 L88,72 L42,72", accent = "M86,8 L86,24 M78,16 L94,16 M82,12 L90,20 M90,12 L82,20", mark = "M50,47 L54,47 M60,47 L64,47 M70,47 L74,47 M80,47 L84,47 M50,67 L54,67 M60,67 L64,67 M70,67 L74,67 M80,67 L84,67", inkC = Pal.ink, accentC = Pal.gold, markC = Pal.red), f) }
    onTour?.let { f -> tile("Tour", Doodle(this, "M18,12 L82,12 L82,88 L18,88 Z M26,20 L74,20 L74,66 L26,66 Z", accent = "M50,58 C43,50 39,44 39,38 C39,31 44,27 50,27 C56,27 61,31 61,38 C61,44 57,50 50,58 Z O50,38,4", mark = "M30,78 C36,73 40,83 46,77 C52,72 56,82 64,77 L70,77", inkC = Pal.ink, accentC = Pal.red, markC = Pal.gold), f) }
    if (tools.childCount > 0) {
        box.addView(tools, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
        stops += Stop("the little tools", "Updates checks for a new version right now. Tour replays the walk-through.", { listOf(tools) })
    }
    dlg.setOnShowListener { doodles.forEachIndexed { n, d -> d.sketch(250L + n * 110L) } }
    var touring = false
    dlg.setOnDismissListener { if (touring) Tour.back() }      // closing the sheet mid-About-tour ends that tour (only that one)
    dlg.show()
    if (tour) box.postDelayed({
        touring = true
        Tour.run(this, box.parent as ScrollView, stops, onEnd = { touring = false }, root = dlg.findViewById(android.R.id.content))
    }, 450)
}

/** ♥ love tracker: phones and computers using the app right now + all that ever opened it (see Love.kt) */
private fun Activity.loveCard(dlg: Dialog): View {
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dpi(16), dpi(12), dpi(16), dpi(14)); background = shape(alpha(Pal.red, 0.08f), dp(18f), dpi(1), alpha(Pal.red, 0.35f))
    }
    card.addView(hand("the love tracker ♥", 21f, Pal.red))
    val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
    var liveCap: TextView? = null
    fun col(title: String, dot: Boolean): TextView {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val n = label("—", 34f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER }
        c.addView(n, lin(MATCH, WRAP))
        val t = LinearLayout(this).apply { gravity = Gravity.CENTER }
        if (dot) t.addView(View(this).apply {
            background = shape(Pal.red, dp(4f))
            animate().alpha(0.25f).setDuration(900).withEndAction(object : Runnable {
                override fun run() { if (isAttachedToWindow) animate().alpha(if (alpha < 0.5f) 1f else 0.25f).setDuration(900).withEndAction(this) }
            })
        }, lin(dpi(8), dpi(8)).apply { rightMargin = dpi(6) })
        t.addView(caps(title).also { if (dot) liveCap = it })
        c.addView(t)
        row.addView(c, lin(0, WRAP, 1f))
        return n
    }
    val liveN = col("Using now", true)
    row.addView(View(this).apply { setBackgroundColor(alpha(Pal.red, 0.3f)) }, lin(dpi(1), dpi(44)))
    val allN = col("All-time", false)
    card.addView(row, lin(MATCH, WRAP).apply { topMargin = dpi(4) })
    fun show(v: Int) = if (v < 0) "—" else "%,d".format(v)
    val tick = object : Runnable {
        override fun run() {
            if (card.tag == "done") return
            if (Love.DB.isBlank()) return
            Love.count(this@loveCard) {
                liveN.text = show(Love.live); allN.text = show(Love.allTime)
                liveCap?.text = if (Love.live == 1) "JUST YOU ♥" else "USING NOW"   // the 1 is this phone
            }
            card.postDelayed(this, 5_000)
        }
    }
    dlg.setOnDismissListener { card.tag = "done"; card.removeCallbacks(tick) }
    card.post(tick)
    return card
}

/** the tiny "why" before counts go off, in this app's own sheet style */
/** "OWO's mark on videos" switch for the i menu: greyed out until the Silver Pin (5 friends); switching off asks first */
fun Activity.markRow(onShare: () -> Unit): View {
    val open = Mark.unlocked(this)
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dpi(14), 0, dpi(4)) }
    val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    row.addView(label("OWO's mark on videos", 13.5f, Pal.ink), lin(0, WRAP, 1f))
    val sw = android.widget.Switch(this).apply {
        isChecked = Mark.on(this@markRow); contentDescription = "OWO's mark on videos"
        thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.red, 0xFFF2F2F2.toInt()))
        trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Pal.red and 0x66FFFFFF, Pal.line))
    }
    row.addView(sw, lin(WRAP, WRAP)); col.addView(row)
    col.addView(label(if (open) "A small OWO face in the corner of the videos you save. No sound."
        else "Unlocks with the Silver Pin: bring ${Mark.FRIENDS_TO_UNLOCK} friends.", 11.5f, Pal.muted))
    if (!open) {                                   // greyed out; a tap explains and points to Share
        sw.isEnabled = false; sw.isClickable = false; sw.alpha = 0.45f
        col.setOnClickListener { markLockedSheet(onShare) }
    } else {
        var quiet = false
        sw.setOnCheckedChangeListener { v, on ->
            if (quiet) return@setOnCheckedChangeListener
            if (on) { Mark.set(this, true); return@setOnCheckedChangeListener }
            quiet = true; v.isChecked = true; quiet = false          // stays on until they answer
            markOffSheet { Mark.set(this, false); quiet = true; v.isChecked = false; quiet = false }
        }
    }
    return col
}

fun Activity.markLockedSheet(onShare: () -> Unit) {
    val (dlg, box) = openSheet(); val n = Love.friends(this)
    box.addView(hand("OWO signs your videos", 26f, Pal.red))
    box.addView(label("Every video you save gets OWO's little mark in the corner. It's how friends find OWO TIK, and it helps keep the app free. " +
        "Bring ${Mark.FRIENDS_TO_UNLOCK} friends with your invite code to earn the Silver Pin, and the power to switch the mark off.",
        15f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
    box.addView(label(if (n > 0) "You've brought $n so far. ${Mark.FRIENDS_TO_UNLOCK - n} to go!" else "OWO is very proud of this autograph, by the way.",
        14f, Pal.red, Fonts.regular), lin(MATCH, WRAP).apply { topMargin = dpi(10) })
    box.addView(btn("Share OWO TIK", Btn.RED) { dlg.dismiss(); onShare() }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
    box.addView(label("Not now", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss() } }, lin(MATCH, WRAP))
    dlg.show()
}

fun Activity.markOffSheet(off: () -> Unit) {
    val (dlg, box) = openSheet()
    box.addView(hand("Before you switch off…", 26f, Pal.red))
    box.addView(label("OWO's mark is how people who watch your videos find OWO TIK. It's small, it never makes a sound, and it helps keep the app free.",
        15f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
    box.addView(btn("Keep the mark ♥", Btn.RED) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
    box.addView(label("Switch off", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss(); off() } }, lin(MATCH, WRAP))
    dlg.show()
}

fun Activity.countsOffSheet(off: () -> Unit) {
    val (dlg, box) = openSheet()
    box.addView(hand("Before you switch off…", 26f, Pal.red))
    box.addView(label(Love.WHY, 15f, Pal.ink, Fonts.regular).apply { setLineSpacing(0f, 1.3f) }, lin(MATCH, WRAP).apply { topMargin = dpi(12) })
    box.addView(btn("Keep sharing ♥", Btn.RED) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = dpi(18) })
    box.addView(label("Switch off", 15f, Pal.muted, Fonts.regular).apply { gravity = Gravity.CENTER; setPadding(0, dpi(14), 0, dpi(6)); setOnClickListener { dlg.dismiss(); off() } }, lin(MATCH, WRAP))
    dlg.show()
}
