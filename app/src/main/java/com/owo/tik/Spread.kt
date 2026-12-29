package com.owo.tik

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.view.View

/**
 * How TIK gets around: every link carries this phone's invite code, and a file sent from TIK says where it came from.
 * Nothing is ever sent by itself: the person taps, picks the app, and can delete the words before sending.
 */
object Spread {
    private const val HOME = "https://starscientist7.github.io/owo/"
    /** the download page; the invite code (once this phone has one) rides along */
    fun link(c: Context) = HOME + (Love.myCode(c)?.let { "?i=$it" } ?: "") + "#tik"
    /** the words that go with a file: Repost to Status and Share */
    fun caption(c: Context) = "Saved with OWO TIK 🎧 Free, no ads: ${link(c)}"
    /** kept inside every song, where music apps show a song's details */
    const val SONG_NOTE = "Saved with OWO TIK, free at starscientist7.github.io/owo"

    private val CODE = Regex("""^[2-9A-HJ-NP-Z]{5}$""")
    private val IN_LINK = Regex("""starscientist7\.github\.io/owo/?\?i=([2-9A-HJ-NP-Z]{5})(?![0-9A-Za-z])""")
    /** OWO's own page is never something to download: a copied invite must not land in the link box */
    fun ours(link: String) = "starscientist7.github.io/owo" in link.lowercase()
    /** the invite code in a message or a link someone sent, or null */
    fun codeIn(text: String?) = text?.let { IN_LINK.find(it)?.groupValues?.get(1) }
    /** owotik://invite/K7F2X, from the download page's "Open TIK" button. It only fills in the box: the person still taps. */
    fun codeFrom(i: Intent?): String? = i?.takeIf { it.action == Intent.ACTION_VIEW }?.data?.takeIf { it.scheme == "owotik" && it.host == "invite" }
        ?.lastPathSegment?.uppercase()?.takeIf { CODE.matches(it) }

    /** the link was opened before the welcome: the code waits for the question on the second launch */
    fun keep(c: Context, code: String) = p(c).edit().putString("code", code).apply()
    fun kept(c: Context): String? = p(c).getString("code", null)?.also { p(c).edit().remove("code").apply() }

    /** where cards and clips wait to be shared. Only old ones go: an app may still be sending the last one */
    fun cards(c: Context) = java.io.File(c.cacheDir, "card").apply { mkdirs(); val old = System.currentTimeMillis() - HOUR; listFiles()?.forEach { if (it.lastModified() < old) it.delete() } }

    // ---------------------------------------------------------------- sending a file from the shelf
    fun shareFile(a: Activity, uri: Uri, mime: String, title: String): Boolean = try {
        val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, caption(a))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = ClipData.newRawUri(title, uri)
        a.startActivity(chooser(a, i, "Share it")); true
    } catch (_: Exception) { false }

    /** Android tells us only THAT an app was picked, never which one: a share that was cancelled shouldn't be followed by a question */
    fun chooser(c: Context, i: Intent, title: String): Intent = Intent.createChooser(i, title,
        PendingIntent.getBroadcast(c, 77, Intent(c, SentReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    // ---------------------------------------------------------------- "Send TIK too?" and the cards: rare on purpose
    private fun p(c: Context) = c.getSharedPreferences("spread", Context.MODE_PRIVATE)
    private const val HOUR = 3_600_000L; private const val DAY = 24 * HOUR
    /** at most one card or question a day, whichever comes first */
    fun quiet(c: Context) = System.currentTimeMillis() - p(c).getLong("last", 0) in 0 until DAY
    fun shown(c: Context) = p(c).edit().putLong("last", System.currentTimeMillis()).apply()

    @Volatile var sentAt = 0L                           // a file was just handed to an app
    /** back from sending a file: offer to send TIK along, every 10 days at most, and never again after two "no"s in a row */
    fun askTooDue(c: Context): Boolean {
        if (System.currentTimeMillis() - sentAt !in 0 until 10 * 60_000L) return false
        sentAt = 0L
        return !quiet(c) && p(c).getInt("no", 0) < 2 && System.currentTimeMillis() - p(c).getLong("tooAt", 0) !in 0 until 10 * DAY
    }
    fun askedToo(c: Context) { p(c).edit().putLong("tooAt", System.currentTimeMillis()).apply(); shown(c) }
    fun saidToo(c: Context, yes: Boolean) = p(c).edit().putInt("no", if (yes) 0 else p(c).getInt("no", 0) + 1).apply()

    private val GB = intArrayOf(1, 5, 10, 25, 50, 100, 250, 500)
    /** the newest "kept off mobile data" mark reached and not shown yet, in GB */
    fun dataDue(c: Context): Int? = GB.lastOrNull { Tik.lab(c).waitedBytes >= it * (1L shl 30) }?.takeIf { it > p(c).getInt("gb", 0) && !quiet(c) }
    fun dataShown(c: Context, gb: Int) { p(c).edit().putInt("gb", gb).apply(); shown(c) }

    const val YEAR_MIN = 10
    /** the year the card is about: until mid January it's still the one that just ended */
    fun year(now: java.time.LocalDate = java.time.LocalDate.now()) = if (now.monthValue == 1 && now.dayOfMonth <= 15) now.year - 1 else now.year
    /** offered by itself once a year, 26 December to 15 January */
    fun yearDue(c: Context, now: java.time.LocalDate = java.time.LocalDate.now()): Int? {
        if (!((now.monthValue == 12 && now.dayOfMonth >= 26) || (now.monthValue == 1 && now.dayOfMonth <= 15))) return null
        val y = year(now); return y.takeIf { p(c).getInt("year", 0) < y && !quiet(c) && Year.of(Tik.history(c), y).all >= YEAR_MIN }
    }
    fun yearShown(c: Context, y: Int) { p(c).edit().putInt("year", y).apply(); shown(c) }
}

/** one year of saves, worked out from the phone's own list */
class Year(val year: Int, val videos: Int, val songs: Int, val pictures: Int, val month: String, val mood: String) {
    val all get() = videos + songs + pictures
    companion object {
        fun of(rows: List<List<String>>, year: Int): Year {
            val mine = rows.filter { it[0].startsWith("$year-") }
            val kinds = mine.groupingBy { if (it[1] == "audio" || it[1] == "picture") it[1] else "video" }.eachCount()
            fun top(n: (String) -> Int?) = mine.mapNotNull { n(it[0]) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val m = top { it.drop(5).take(2).toIntOrNull()?.takeIf { x -> x in 1..12 } }
            val part = top { it.drop(11).take(2).toIntOrNull()?.takeIf { x -> x in 0..23 }?.let { h -> when (h) { in 0..4 -> 0; in 5..11 -> 1; in 12..16 -> 2; in 17..20 -> 3; else -> 4 } } }
            return Year(year, kinds["video"] ?: 0, kinds["audio"] ?: 0, kinds["picture"] ?: 0,
                m?.let { java.time.Month.of(it).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) } ?: "",
                when (part) { 0 -> "Mostly after midnight. No regrets."; 1 -> "Mostly in the morning. Who are you?"; 2 -> "Mostly in the afternoon. Busy, clearly."
                    3 -> "Mostly in the evening. Classic."; 4 -> "Mostly at night. Sleep can wait."; else -> "" })
        }
    }
}

class SentReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Spread.sentAt = System.currentTimeMillis() } }

/** the download page as a QR square: always dark on white, whatever the theme, so any camera reads it */
class QrView(c: Context, text: String) : View(c) {
    private val q = Qr.of(text); private val p = Paint()
    init { contentDescription = "QR code for OWO TIK's download page"; background = shape(Color.WHITE, context.dp(16f)); if (q == null) visibility = GONE }
    override fun onDraw(c: Canvas) {
        val q = q ?: return
        val cell = (minOf(width, height) / (Qr.SIZE + 8)).coerceAtLeast(1)          // whole pixels, and the empty border scanners need
        val x0 = (width - cell * Qr.SIZE) / 2; val y0 = (height - cell * Qr.SIZE) / 2; p.color = 0xFF121212.toInt()
        for (r in 0 until Qr.SIZE) for (k in 0 until Qr.SIZE) if (q[r][k]) c.drawRect((x0 + k * cell).toFloat(), (y0 + r * cell).toFloat(), (x0 + (k + 1) * cell).toFloat(), (y0 + (r + 1) * cell).toFloat(), p)
    }
}

/** the file's own picture, asleep and dim; water in its colours rises over it, waves and all, and wakes it up */
class FillBox(c: Context) : View(c) {
    private var to = 0f; private var now = 0f; private var t0 = 0L; private var last = 0L
    private var pic: android.graphics.Bitmap? = null; private var tints = intArrayOf(0xFFFFB648.toInt(), 0xFFFF5A3C.toInt(), 0xFFC2316B.toInt()); private var water: android.graphics.Shader? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private val r = android.graphics.RectF(); private val box = android.graphics.Path(); private val wave = android.graphics.Path(); private val at = android.graphics.Rect()
    private val asleep = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(.15f); postConcat(android.graphics.ColorMatrix().apply { setScale(.42f, .42f, .42f, 1f) }) })
    private val moves = android.animation.ValueAnimator.areAnimatorsEnabled()
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textSize = c.dp(36f); textAlign = Paint.Align.CENTER; color = Color.WHITE; setShadowLayer(c.dp(6f), 0f, c.dp(1f), 0xB0000000.toInt()) }
    fun set(v: Float) { to = v.coerceIn(0f, 1f); invalidate() }
    /** three lively colours out of [b], top to bottom. A gray or black picture has none to give, so it gets OWO's own */
    fun from(b: android.graphics.Bitmap) {
        val s = android.graphics.Bitmap.createScaledBitmap(b, 24, 24, true).copy(android.graphics.Bitmap.Config.ARGB_8888, false); val h = FloatArray(3); var life = 0f
        val got = IntArray(3) { k -> var x = 0f; var y = 0f; var z = 0f; var all = 0f
            for (j in k * 8 until k * 8 + 8) for (i in 0 until 24) { val q = s.getPixel(i, j); Color.colorToHSV(q, h); val m = .02f + h[1] * h[1] * h[2]
                x += Color.red(q) * m; y += Color.green(q) * m; z += Color.blue(q) * m; all += m; life += h[1] * h[2] / 576 }
            Color.RGBToHSV((x / all).toInt(), (y / all).toInt(), (z / all).toInt(), h); h[1] = (h[1] * 1.4f).coerceIn(.45f, .9f); h[2] = h[2].coerceIn(.7f, .95f); Color.HSVToColor(h) }
        if (life > .07f) tints = got
        pic = b; water = null; invalidate()
    }
    private fun picture(c: Canvas, w: Float, h: Float) { val b = pic ?: return          // fills the box, middle first
        val k = maxOf(w / b.width, h / b.height); val pw = (w / k).toInt().coerceIn(1, b.width); val ph = (h / k).toInt().coerceIn(1, b.height)
        at.set((b.width - pw) / 2, (b.height - ph) / 2, (b.width + pw) / 2, (b.height + ph) / 2); c.drawBitmap(b, at, r, p) }
    /** the water's surface: two waves of different lengths, so it never looks like a pattern */
    private fun surface(w: Float, h: Float, y: Float, a: Float, s: Float, shift: Float, shut: Boolean) { wave.reset(); val n = 48
        for (i in 0..n) { val x = w * i / n; val q = 6.2832f * i / n; val v = y + a * (.7f * kotlin.math.sin(q * 1.3f + s * 2.6f + shift) + .3f * kotlin.math.sin(q * 2.7f - s * 3.7f + shift)); if (i == 0) wave.moveTo(x, v) else wave.lineTo(x, v) }
        if (shut) { wave.lineTo(w, h); wave.lineTo(0f, h); wave.close() } }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); if (w < 1 || h < 1) return
        val ms = android.os.SystemClock.uptimeMillis(); if (t0 == 0L) { t0 = ms; last = ms }; val dt = ((ms - last) / 1000f).coerceAtMost(.1f); last = ms; val s = if (moves) (ms - t0) / 1000f else 0f
        now += (to - now) * (dt * 4f).coerceAtMost(1f); if (to - now < .002f) now = to
        r.set(0f, 0f, w, h); box.reset(); box.addRoundRect(r, context.dp(16f), context.dp(16f), android.graphics.Path.Direction.CW); c.save(); c.clipPath(box)
        c.drawColor(0xFF2A2624.toInt()); p.shader = null; p.color = Color.WHITE; p.style = Paint.Style.FILL; p.colorFilter = asleep; picture(c, w, h); p.colorFilter = null
        val y = h * (1 - now); val a = context.dp(7f) * ((1 - now) * 8f).coerceAtMost(1f) * (now * 20f).coerceAtMost(1f)                                    // it settles flat when the cup is full
        if (water == null) water = android.graphics.LinearGradient(0f, 0f, 0f, h, tints, null, android.graphics.Shader.TileMode.CLAMP)
        surface(w, h, y - a * .5f, a, s * .8f, 2f, true); p.shader = water; p.alpha = 110; c.drawPath(wave, p)                                                  // the wave behind
        surface(w, h, y, a, s, 0f, true); c.save(); c.clipPath(wave); p.shader = null; p.alpha = 255; picture(c, w, h); p.shader = water; p.alpha = if (pic == null) 255 else 60; c.drawRect(r, p); p.shader = null
        p.color = Color.WHITE
        for (i in 0 until 9) { val life = (s * (.16f + i % 3 * .05f) + i * .37f) % 1f; val x = w * ((i * .618f + .13f) % 1f) + context.dp(5f) * kotlin.math.sin(s * 2 + i); p.alpha = (90 * (1 - life)).toInt()         // bubbles
            c.drawCircle(x, h - (h - y) * life, context.dp(1.6f + i % 4 * .9f), p) }
        c.restore()
        surface(w, h, y, a, s, 0f, false); p.style = Paint.Style.STROKE; p.strokeWidth = context.dp(2f); p.color = Color.WHITE; p.alpha = if (now > .005f && now < .995f) 170 else 0; c.drawPath(wave, p); p.style = Paint.Style.FILL; p.alpha = 255
        c.drawText("${(to * 100).toInt()}%", w / 2, h / 2 - (t.ascent() + t.descent()) / 2, t); c.restore()
        if (moves || now != to) postInvalidateDelayed(24)                                 // about 30 a second: smooth enough for water, and the phone is busy
    }
}
