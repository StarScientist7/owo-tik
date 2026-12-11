package com.owo.tik

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File

/**
 * Brag cards: a square picture (1080x1080, survives every Status crop) when a milestone is reached.
 * TIK edition: a strip of film on the dark desk, a big red number, a handwritten note. Every card carries the download page and this phone's invite code.
 */
object Brag {
    private const val S = 1080
    private val MILESTONES = intArrayOf(10, 25, 50, 100, 250, 500, 1000, 2500)

    /** the newest milestone reached and not answered yet, or null */
    fun due(c: Context): Int? {
        val n = count(c); val m = MILESTONES.lastOrNull { n >= it } ?: return null
        return m.takeIf { it > c.getSharedPreferences("brag", Context.MODE_PRIVATE).getInt("milestone", 0) }
    }
    /** the person answered (shared, Not now, or back): never offer this one again. A sheet that closed by itself
     *  (first open after an install or update) is offered again next time. */
    fun answered(c: Context, m: Int) { c.getSharedPreferences("brag", Context.MODE_PRIVATE).edit().putInt("milestone", m).apply() }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, font: android.graphics.Typeface, width: Int,
                     align: Layout.Alignment = Layout.Alignment.ALIGN_CENTER, maxLines: Int = 3, spacing: Float = 1.12f, letter: Float = 0f): Float {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; typeface = font; letterSpacing = letter }
        val l = StaticLayout.Builder.obtain(s, 0, s.length, p, width).setAlignment(align).setLineSpacing(0f, spacing)
            .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
        c.save(); c.translate(x, y); l.draw(c); c.restore()
        return l.height.toFloat()
    }
    private fun pick(list: List<String>, n: Int) = list[((n % list.size) + list.size) % list.size]
    private fun footer(ctx: Context) = "starscientist7.github.io/owo" + (Love.myCode(ctx)?.let { "  ·  code $it" } ?: "")

    fun count(c: Context) = Tik.history(c).size

    private val BG = Color.rgb(0x13, 0x13, 0x13); private val INK = Color.rgb(0xF2, 0xF0, 0xEB); private val MUTED = Color.rgb(0x9A, 0x95, 0x8D)
    private val RED = Color.rgb(0xFF, 0x5A, 0x3C); private val GOLD = Color.rgb(0xF2, 0xB3, 0x3D); private val FILM = Color.rgb(0x0B, 0x0B, 0x0B); private val HOLE = Color.rgb(0x4A, 0x4A, 0x4A)
    private val QUIPS = listOf("My gallery is mostly OWO now.", "Data spent: only what I chose.", "Offline and still watching.")

    /** n saves: what kinds, from the history */
    fun card(ctx: Context, n: Int): Bitmap {
        Fonts.load(ctx)
        val b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        c.drawColor(BG)
        // film strips top and bottom, sprocket holes
        val film = Paint().apply { color = FILM }; val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HOLE }
        for (y0 in listOf(0f, S - 120f)) {
            c.drawRect(0f, y0, S.toFloat(), y0 + 120f, film)
            var x = 22f; while (x < S) { c.drawRoundRect(RectF(x, y0 + 18, x + 46, y0 + 48), 8f, 8f, hole); c.drawRoundRect(RectF(x, y0 + 72, x + 46, y0 + 102), 8f, 8f, hole); x += 78f }
        }
        val m = 90f; val w = (S - 2 * m).toInt()
        text(c, "OWO TIK · SAVED", m, 190f, 34f, MUTED, Fonts.medium, w, letter = 0.25f)
        text(c, "$n", m, 250f, 260f, RED, Fonts.bold, w, maxLines = 1, spacing = 1f)
        text(c, "videos, songs and pictures", m, 560f, 44f, INK, Fonts.medium, w)
        val kinds = Tik.history(ctx).groupingBy { it[1] }.eachCount()
        val parts = listOf("video" to "videos", "audio" to "songs", "picture" to "pictures").mapNotNull { (k, l) -> kinds[k]?.let { "$it $l" } }
        if (parts.size > 1) text(c, parts.joinToString("  ·  "), m, 628f, 36f, MUTED, Fonts.regular, w)
        text(c, pick(QUIPS, n), m, 700f, 64f, GOLD, Fonts.hand, w, maxLines = 2)
        text(c, "Made with OWO TIK", m, S - 265f, 40f, INK, Fonts.bold, w)
        text(c, footer(ctx), m, S - 205f, 28f, MUTED, Fonts.regular, w)
        return b
    }

    /** share the card as a picture (any app: WhatsApp, Instagram, Facebook, X...) */
    fun share(a: Activity, b: Bitmap): Boolean = try {
        val dir = File(a.cacheDir, "card").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "OWO-TIK-saves.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = android.net.Uri.parse("content://${a.packageName}.apkshare/${f.name}")
        val code = Love.myCode(a)?.let { " (my invite code: $it)" } ?: ""
        val i = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "Saved with OWO TIK. Free, no ads: https://starscientist7.github.io/owo/#tik$code")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(f.name, uri)
        TipJar.happy(a, strong = true)
        a.startActivity(Intent.createChooser(i, "Share it").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); true
    } catch (_: Exception) { false }

    /** keepsake brag card: Silver Pin (5 friends) or Gold Crown (20), the invite code is the way in for whoever sees it */
    fun keepsakeCard(ctx: Context, tier: Int): Bitmap {
        Fonts.load(ctx); val b = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        c.drawColor(BG)
        val crown = tier >= 20; val m = 90f; val w = (S - 2 * m).toInt()
        text(c, "OWO TIK · KEEPSAKE", m, 70f, 32f, MUTED, Fonts.regular, w, letter = 0.25f)
        ctx.getDrawable(if (crown) R.drawable.keepsake_crown else R.drawable.keepsake_pin)?.apply { setBounds(300, 130, 780, 610); draw(c) }
        text(c, if (crown) "Gold Crown" else "Silver Pin", m, 615f, 100f, RED, Fonts.bold, w, maxLines = 1, spacing = 1f)
        text(c, "${maxOf(Love.friends(ctx), tier)} friends joined OWO with my code", m, 745f, 42f, INK, Fonts.regular, w)
        text(c, if (crown) "OWO royalty. Bow politely." else "Only the well-connected wear this.", m, 810f, 48f, GOLD, Fonts.hand, w, maxLines = 2)
        text(c, Love.myCode(ctx)?.let { "Get OWO free · use my code $it" } ?: "Get OWO free", m, S - 175f, 40f, INK, Fonts.bold, w)
        text(c, "starscientist7.github.io/owo", m, S - 112f, 30f, MUTED, Fonts.regular, w)
        return b
    }
    fun shareKeepsake(a: Activity, tier: Int): Boolean = try {
        val dir = File(a.cacheDir, "card").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val f = File(dir, "OWO-TIK-keepsake.png"); f.outputStream().use { keepsakeCard(a, tier).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = android.net.Uri.parse("content://${a.packageName}.apkshare/${f.name}")
        val what = if (tier >= 20) "the Gold Crown 👑" else "the Silver Pin 🥈"
        val code = Love.myCode(a)?.let { " Use my code $it when OWO asks." } ?: ""
        val i = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "I earned $what in OWO TIK: ${maxOf(Love.friends(a), tier)} friends joined with my code. Free, no ads: https://starscientist7.github.io/owo/#tik$code")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(f.name, uri)
        TipJar.happy(a, strong = true)
        a.startActivity(Intent.createChooser(i, "Show it off").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); true
    } catch (_: Exception) { false }
}
