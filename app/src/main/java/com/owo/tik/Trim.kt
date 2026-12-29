package com.owo.tik

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.Gravity
import android.widget.LinearLayout
import kotlin.math.abs

/** JUST A PART: a bar with two handles, and -/+ buttons for the last second or two (a finger is too fat for an hour-long video) */
class Trim(c: Context, private val total: Long, first: Part, private val moved: (Part, Boolean, Boolean) -> Unit) : LinearLayout(c) {
    var part = first; private set
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF()
    private var held = 0                                                  // -1 the start, 1 the end
    private val labels = arrayOf(c.label("", 15f, Pal.ink, Fonts.bold), c.label("", 15f, Pal.ink, Fonts.bold))

    private val bar = object : View(c) {
        private val pad get() = context.dp(14f)
        private fun x(ms: Long) = pad + (width - 2 * pad) * ms / total
        private fun ms(x: Float) = ((x - pad) / (width - 2 * pad) * total).toLong().coerceIn(0, total)
        override fun onDraw(cv: Canvas) {
            val m = height / 2f; val h = context.dp(3f)
            p.style = Paint.Style.FILL; p.color = alpha(Pal.ink, 0.18f); r.set(pad, m - h, width - pad, m + h); cv.drawRoundRect(r, h, h, p)
            val a = x(part.from); val b = x(part.to)
            p.color = Pal.red; r.set(a, m - h, b, m + h); cv.drawRect(r, p)
            for ((i, q) in listOf(a, b).withIndex()) {
                val w = context.dp(if (held == (if (i == 0) -1 else 1)) 6.5f else 5f); val t = context.dp(14f)
                p.color = Pal.red; r.set(q - w, m - t, q + w, m + t); cv.drawRoundRect(r, w, w, p)
                p.color = 0xFFFFFFFF.toInt(); r.set(q - context.dp(0.8f), m - t * 0.4f, q + context.dp(0.8f), m + t * 0.4f); cv.drawRect(r, p)
            }
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val a = abs(e.x - x(part.from)); val b = abs(e.x - x(part.to))
                    held = if (a < b || (a == b && e.x < x(part.from))) -1 else 1
                    parent?.requestDisallowInterceptTouchEvent(true); slide(ms(e.x), false)
                }
                MotionEvent.ACTION_MOVE -> slide(ms(e.x), false)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { val w = held; held = 0; invalidate(); moved(part, w < 0, true); performClick() }
            }
            return true
        }
        override fun performClick(): Boolean { super.performClick(); return true }
        private fun slide(t: Long, done: Boolean) = set(if (held < 0) t else part.from, if (held > 0) t else part.to, held < 0, done)
    }

    /** whole tenths, at least a second long */
    private fun set(f0: Long, t0: Long, start: Boolean, done: Boolean) {
        var f = f0 / 100 * 100; var t = if (t0 >= total) total else t0 / 100 * 100
        if (start) f = f.coerceIn(0, (t - LEAST).coerceAtLeast(0)) else t = t.coerceIn(minOf(f + LEAST, total), total)
        part = Part(f, t); show(); bar.invalidate(); moved(part, start, done)
    }
    private fun show() { labels[0].text = clock(part.from); labels[1].text = clock(part.to) }
    private fun clock(ms: Long) = Tik.fmtTime((ms / 1000).toInt()) + "." + ms / 100 % 10

    init {
        orientation = VERTICAL
        bar.contentDescription = "Choose the start and the end"
        addView(bar, lin(MATCH, c.dpi(44)))
        val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        fun knob(t: String, say: String, go: () -> Unit) = c.label(t, 20f, Pal.ink, Fonts.bold).apply { gravity = Gravity.CENTER; contentDescription = say
            background = ripple(shape(alpha(Pal.ink, 0.08f), c.dp(18f)), c.dp(18f)); setOnClickListener { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); go() } }
        fun side(i: Int, what: String) = LinearLayout(c).apply { gravity = Gravity.CENTER
            val start = i == 0
            fun by(d: Long) = if (start) set(part.from + d, part.to, true, true) else set(part.from, part.to + d, false, true)
            addView(knob("−", "$what earlier") { by(-500) }, lin(c.dpi(36), c.dpi(36)))
            addView(labels[i].apply { gravity = Gravity.CENTER; maxLines = 1 }, lin(c.dpi(74), WRAP))
            addView(knob("+", "$what later") { by(500) }, lin(c.dpi(36), c.dpi(36)))
        }
        row.addView(side(0, "Start"), lin(0, WRAP, 1f)); row.addView(side(1, "End"), lin(0, WRAP, 1f))
        addView(row, lin(MATCH, WRAP))
        show()
    }
    companion object { const val LEAST = 1000L }
}
