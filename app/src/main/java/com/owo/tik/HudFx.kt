package com.owo.tik

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Live sci-fi background: drifting grid, rising particles, scan sweep, hex data rain, radar.
 *  Drawn in code, so it never "loops", adds 0 MB, and stops when the app isn't visible. */
class LiveBg(c: Context) : View(c) {
    private val d = resources.displayMetrics.density
    private val t0 = SystemClock.uptimeMillis()
    private var running = false
    private val grid = Paint().apply { strokeWidth = 1f }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scan = Paint()
    private val hex = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Hud.MONO; textSize = 10 * d }
    private val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Hud.a(Hud.CYAN, 0xAA); strokeWidth = 2 * d; style = Paint.Style.STROKE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val rnd = Random(7)
    private class P(var x: Float, var y: Float, val v: Float, val r: Float, val ph: Float, val mag: Boolean)
    private val parts = List(Hud.theme.particles) { P(rnd.nextFloat(), rnd.nextFloat(), 0.012f + rnd.nextFloat() * 0.04f,
        0.8f + rnd.nextFloat() * 2.2f, rnd.nextFloat() * 6.28f, rnd.nextInt(6) == 0) }
    private class Col(val x: Float, val speed: Float, val off: Float, val chars: String)
    private val cols = List(Hud.theme.rain) { Col(rnd.nextFloat(), 0.03f + rnd.nextFloat() * 0.05f, rnd.nextFloat(),
        String(CharArray(14) { "0123456789ABCDEF"[rnd.nextInt(16)] })) }
    private val arc = RectF()
    private val rainA = if (Hud.theme.rain > 15) 90 else 40
    private val live = Themes.live(c)

    override fun onDraw(cv: Canvas) {
        val t = (SystemClock.uptimeMillis() - t0) / 1000f
        val w = width.toFloat(); val h = height.toFloat()
        cv.drawColor(Hud.BG)
        // drifting grid with a slow "breathing" brightness
        val step = 32 * d; val oy = (t * 10 * d) % step
        grid.color = Hud.CYAN; grid.alpha = (14 + 8 * sin(t * 0.8f)).toInt()
        var x = 0f; while (x < w) { cv.drawLine(x, 0f, x, h, grid); x += step }
        var y = oy - step; while (y < h) { cv.drawLine(0f, y, w, y, grid); y += step }
        // hex data rain (very faint)
        for (c in cols) {
            val cx = c.x * w; val base = ((t * c.speed + c.off) % 1.4f - 0.2f) * h
            for (i in c.chars.indices) {
                hex.color = Hud.CYAN; hex.alpha = (rainA - i * rainA / 14).coerceAtLeast(0)
                cv.drawText(c.chars[i].toString(), cx, base - i * 12 * d, hex)
            }
        }
        // radar rings, bottom-right
        val rx = w * 0.82f; val ry = h * 0.86f
        for (k in 0 until 3) {
            val p = ((t / 4f) + k / 3f) % 1f
            ring.color = Hud.CYAN; ring.alpha = ((1 - p) * 60).toInt()
            cv.drawCircle(rx, ry, p * w * 0.45f, ring)
        }
        arc.set(rx - 60 * d, ry - 60 * d, rx + 60 * d, ry + 60 * d)
        ring.color = Hud.MAGENTA; ring.alpha = 90
        cv.drawArc(arc, (t * 90) % 360, 50f, false, ring)
        // particles rising, twinkling
        for (p in parts) {
            p.y -= p.v / 60f; if (p.y < -0.02f) { p.y = 1.02f; p.x = rnd.nextFloat() }
            val tw = 0.5f + 0.5f * sin(t * 2.2f + p.ph)
            dot.color = if (p.mag) Hud.MAGENTA else Hud.CYAN; dot.alpha = (40 + 150 * tw).toInt()
            cv.drawCircle(p.x * w + sin(t * 0.7f + p.ph) * 6 * d, p.y * h, p.r * d, dot)
        }
        // scan sweep going down
        val sy = (t / 6f % 1f) * h
        scan.shader = LinearGradient(0f, sy - 80 * d, 0f, sy, Hud.a(Hud.CYAN, 0), Hud.a(Hud.CYAN, 0x33), Shader.TileMode.CLAMP)
        cv.drawRect(0f, sy - 80 * d, w, sy, scan)
        scan.shader = null; scan.color = Hud.a(Hud.CYAN, 0x88); cv.drawRect(0f, sy, w, sy + d, scan)
        // corner brackets
        val m = 10 * d; val L = 26 * d
        for ((cx, sx) in listOf(m to 1f, w - m to -1f)) for ((cy, sy2) in listOf(m to 1f, h - m to -1f)) {
            cv.drawLine(cx, cy, cx + sx * L, cy, bracket); cv.drawLine(cx, cy, cx, cy + sy2 * L, bracket)
        }
        if (running) postInvalidateOnAnimation()
    }

    override fun onWindowVisibilityChanged(v: Int) {
        super.onWindowVisibilityChanged(v)
        running = live && v == VISIBLE; if (running) postInvalidateOnAnimation()
    }
}

/** Neon segmented progress bar. p<0 = scanning (indeterminate). */
class HudProgress(c: Context) : View(c) {
    private val d = resources.displayMetrics.density
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shown = 0f      // animated value
    private var target = 0f
    var color = Hud.CYAN; set(v) { field = v; invalidate() }
    var indeterminate = true

    fun set(p: Float) {
        if (p < 0) { indeterminate = true } else { indeterminate = false; target = p.coerceIn(0f, 100f)
            if (target < shown - 30) shown = 0f }   // next stream (video then audio) starts again from 0
        invalidate()
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val pad = 3 * d
        frame.color = color; frame.alpha = 200
        cv.drawRect(d, d, w - d, h - d, frame)
        val n = 30; val gap = 2 * d; val sw = (w - 2 * pad - gap * (n - 1)) / n
        val t = SystemClock.uptimeMillis() / 1000f
        shown += (target - shown) * 0.15f
        for (i in 0 until n) {
            val x = pad + i * (sw + gap)
            val on = if (indeterminate) {
                val head = (t * 1.3f % 1.4f) * n; i > head - 7 && i <= head
            } else (i + 1) <= shown / 100f * n + 0.5f
            seg.color = color; seg.alpha = if (on) 230 else 28
            cv.drawRect(x, pad, x + sw, h - pad, seg)
        }
        if (!indeterminate && shown in 1f..99.5f) {   // bright glint running over the filled part
            val fx = pad + (w - 2 * pad) * shown / 100f
            val gx = pad + ((t * 0.8f) % 1f) * (fx - pad)
            glow.shader = LinearGradient(gx - 30 * d, 0f, gx + 30 * d, 0f,
                intArrayOf(0x00FFFFFF, 0x88FFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            cv.drawRect(pad, pad, fx, h - pad, glow)
        }
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }
}

/** Small animation helpers. */
object Fx {
    /** slide up + fade in, one after another */
    fun enter(vararg vs: View, start: Long = 80, gap: Long = 70) = vs.forEachIndexed { i, v ->
        v.alpha = 0f; v.translationY = 40f * v.resources.displayMetrics.density
        v.animate().alpha(1f).translationY(0f).setStartDelay(start + i * gap).setDuration(420)
            .setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun show(v: View) {
        if (v.visibility == View.VISIBLE && v.alpha == 1f) return
        v.visibility = View.VISIBLE; v.alpha = 0f; v.scaleY = 0.85f
        v.animate().alpha(1f).scaleY(1f).setStartDelay(0).setDuration(260).setInterpolator(OvershootInterpolator(1.2f)).start()
    }

    fun hide(v: View) {
        if (v.visibility != View.VISIBLE) return
        v.animate().alpha(0f).setStartDelay(0).setDuration(180).withEndAction { v.visibility = View.GONE; v.alpha = 1f }.start()
    }

    /** buttons squash a little when pressed */
    fun press(v: View) = v.setOnTouchListener { b, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { b.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                b.animate().scaleX(0.95f).scaleY(0.92f).setDuration(80).start() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                b.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(3f)).start()
        }
        false
    }

    /** title: neon flicker + slow glow pulse */
    fun neon(tv: android.widget.TextView, color: Int) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600; repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val f = it.animatedFraction
                val flick = if (f in 0.02f..0.05f || f in 0.08f..0.10f) 0.35f else 1f
                tv.alpha = flick
                tv.setShadowLayer(10f + 10f * sin(f * 2 * PI).toFloat().let { s -> (s + 1) / 2 }, 0f, 0f, color)
            }
            start()
        }
    }

    /** status line: types itself out */
    fun type(tv: android.widget.TextView, s: String) {
        (tv.tag as? ValueAnimator)?.cancel()
        if (s.length > 140) { tv.text = s; return }
        tv.tag = ValueAnimator.ofInt(0, s.length).apply {
            duration = (s.length * 14L).coerceAtMost(600)
            addUpdateListener { tv.text = s.substring(0, it.animatedValue as Int) }
            start()
        }
    }
}
