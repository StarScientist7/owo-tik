package com.owo.tik

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint

/** TIK's widgets: studio card, handwritten notes, red/gold/blue like the lab. */
private fun Canvas.studio(w: Float, h: Float) = card(w, h, Pal.card, 20f, Pal.line)

/** One tap: open TIK and paste the link from the clipboard */
class GrabWidget : OwoWidget() {
    override fun tap(c: Context) = Widgets.open(c, "paste")
    override fun paint(c: Context, cv: Canvas, w: Float, h: Float) {
        cv.studio(w, h)
        val r = minOf(h * 0.3f, 24f); val cx = w - 14f - r; val cy = h / 2
        cv.dot(cx, cy, r, Pal.red)
        cv.line(cx, cy - r * 0.45f, cx, cy + r * 0.35f, Pal.onInk, 2.4f)                       // ↓ into the lab
        cv.line(cx - r * 0.38f, cy, cx, cy + r * 0.4f, Pal.onInk, 2.4f); cv.line(cx + r * 0.38f, cy, cx, cy + r * 0.4f, Pal.onInk, 2.4f)
        val maxW = cx - r - 26f
        cv.dot(18f, cy - 9f, 4f, Pal.red)
        cv.text("OWO TIK", 28f, cy - 4f, 14f, Pal.ink, Fonts.bold, max = maxW)
        cv.text("paste a link", 16f, cy + 16f, 15f, Pal.muted, Fonts.hand, max = maxW)
    }
}

/** a band of the lab's colours (red, gold, blue) from the edge [y0] fading out by [y1], inside the card's corners */
private fun Canvas.glow(w: Float, h: Float, y0: Float, y1: Float) {
    if (kotlin.math.abs(y1 - y0) < 12f) return
    val across = android.graphics.LinearGradient(0f, 0f, w, 0f, (if (Perk.on) intArrayOf(0xFFB8860B.toInt(), 0xFFFFE08A.toInt(), 0xFFB8860B.toInt()) else intArrayOf(Pal.red, Pal.gold, Pal.blue)), null, android.graphics.Shader.TileMode.CLAMP)
    val fade = android.graphics.LinearGradient(0f, y0, 0f, y1, intArrayOf(0x66000000, 0x00000000), null, android.graphics.Shader.TileMode.CLAMP)
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = android.graphics.ComposeShader(across, fade, android.graphics.PorterDuff.Mode.DST_IN) }
    save()
    clipPath(android.graphics.Path().apply { addRoundRect(android.graphics.RectF(2f, 2f, w - 2f, h - 2f), 20f, 20f, android.graphics.Path.Direction.CW) })
    drawRect(0f, minOf(y0, y1), w, maxOf(y0, y1), p)
    restore()
}

/** your lab: what this phone has saved with TIK */
class LabWidget : OwoWidget() {
    override fun paint(c: Context, cv: Canvas, w: Float, h: Float) {
        cv.studio(w, h)
        val l = Tik.lab(c)
        val cw = (w - 24f) / 3f
        val size = minOf(cw * 0.42f, h * 0.2f).coerceIn(14f, 34f)
        val showTotal = h > 120f
        // one block (title, counts, total), centred top to bottom: no empty band
        val block = 22f + 16f + size + 16f + (if (showTotal) 30f else 0f)
        val top = ((h - block) / 2f).coerceAtLeast(8f)
        if (top > 14f) { cv.glow(w, h, 2f, top + 4f); cv.glow(w, h, h - 2f, top + block - 4f) }     // fill the spare space with colour
        cv.text("your lab", 16f, top + 22f, 20f, Pal.ink, Fonts.hand)
        val ny = top + 22f + 16f + size
        val cols = listOf(Triple(l.video, "VIDEOS", Pal.red), Triple(l.audio, "SONGS", Pal.gold), Triple(l.picture, "PICS", Pal.blue))
        cols.forEachIndexed { i, (n, word, col) ->
            val x = 12f + cw * i + cw / 2
            cv.text("%,d".format(n), x, ny, size, col, Fonts.bold, Paint.Align.CENTER, cw - 4f)
            cv.text(word, x, ny + 15f, 9.5f, withAlpha(col, 0.85f), Fonts.medium, Paint.Align.CENTER, cw - 4f, 0.08f)
            if (i > 0) cv.line(12f + cw * i, ny - size * 0.8f, 12f + cw * i, ny + 12f, Pal.line)
        }
        if (showTotal) {
            val all = l.video + l.audio + l.picture
            cv.text(if (all == 0) "the lab is waiting for its first sample" else "${Tik.fmtSize(l.bytes)} saved",
                w / 2, ny + 15f + 30f, 14f, Pal.muted, Fonts.hand, Paint.Align.CENTER, w - 24f)
        }
    }
}

/** the Wi-Fi queue: how many links are waiting, and whether this network is free */
class QueueWidget : OwoWidget() {
    override fun paint(c: Context, cv: Canvas, w: Float, h: Float) {
        cv.studio(w, h)
        val n = Tik.queue(c).size; val free = !Tik.isMetered(c)
        val cy = h / 2
        cv.dot(20f, cy - 8f, 4.5f, if (free) Pal.green else Pal.gold)
        cv.text(if (free) "Free Wi-Fi" else "Mobile data", 30f, cy - 3.5f, 12.5f, if (free) Pal.green else Pal.gold, Fonts.medium, max = w - 44f)
        val line = when { n == 0 -> "nothing queued"; free -> "$n grabbing now"; else -> "$n waiting for free Wi-Fi" }
        cv.text(line, 16f, cy + 17f, 16f, Pal.ink, Fonts.hand, max = w - 28f)
    }
}
