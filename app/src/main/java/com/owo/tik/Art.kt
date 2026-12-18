package com.owo.tik

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** The three physical objects: video = film strip, audio = vinyl record, picture = Polaroid. */
class MediaArt(ctx: Context, kind: String) : View(ctx) {
    var kind = kind
        set(v) { field = v; invalidate() }
    var bmp: Bitmap? = null
        set(v) { field = v; invalidate() }
    /** -2 = no download, -1 = starting, 0..100 = downloading */
    var progress = -2f
        set(v) { field = v; invalidate() }
    var spinning = false
        set(v) { field = v; last = 0L; invalidate() }
    var develop = 1f
        private set
    var caption = ""
    var queued = false

    private var angle = 0f; private var scroll = 0f; private var last = 0L
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val r = RectF(); private val src = Rect()
    private val cm = ColorMatrix()

    /** Polaroid: fade the photo in from grey, like it's developing */
    fun developIn(ms: Long = 2200) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { develop = it.animatedValue as Float; invalidate() }; start()
        }
    }
    fun undeveloped() { develop = 0f; invalidate() }

    private fun d(v: Float) = context.dp(v)
    /** DJ OWO (TIK's mascot in his headphones), drawn once per size, for film frames with no picture yet */
    private var djBmp: Bitmap? = null
    private fun dj(px: Int): Bitmap? {
        if (px < 8) return null
        djBmp?.takeIf { it.height == px }?.let { return it }
        return try {
            val v = Owo(context, portrait = true)
            val spec = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
            v.measure(spec, spec); v.layout(0, 0, px, px)
            Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)); djBmp = it }
        } catch (_: Throwable) { null }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else (now - last).coerceAtMost(50).toFloat(); last = now
        if (spinning) { angle = (angle + dt * 0.20f) % 360f; scroll += dt * 0.045f }
        when {
            kind == "video" -> film(c)
            kind == "audio" && cover && bmp != null -> sleeve(c)
            kind == "audio" -> vinyl(c)
            else -> polaroid(c)
        }
        if (queued) {
            p.style = Paint.Style.STROKE; p.strokeWidth = d(1.5f); p.color = alpha(Pal.ink, 0.5f)
            p.pathEffect = DashPathEffect(floatArrayOf(d(5f), d(4f)), 0f)
            r.set(d(1f), d(1f), width - d(1f), height - d(1f)); c.drawRoundRect(r, d(10f), d(10f), p); p.pathEffect = null
        }
        if (spinning) postInvalidateOnAnimation()
    }

    private fun crop(c: Canvas, b: Bitmap, dst: RectF, paint: Paint) {
        val sa = b.width.toFloat() / b.height; val da = dst.width() / dst.height()
        if (sa > da) { val w = (b.height * da).toInt(); src.set((b.width - w) / 2, 0, (b.width + w) / 2, b.height) }
        else { val h = (b.width / da).toInt(); src.set(0, (b.height - h) / 2, b.width, (b.height + h) / 2) }
        c.drawBitmap(b, src, dst, paint)
    }

    // ---------- film strip ----------
    private fun film(c: Canvas) {
        val w = width.toFloat(); val h = min(height.toFloat(), w * 0.62f); val top = (height - h) / 2
        r.set(0f, top, w, top + h)
        p.style = Paint.Style.FILL; p.color = Pal.vinyl; c.drawRoundRect(r, d(6f), d(6f), p)
        c.save(); c.clipRect(r)
        // sprocket holes (scroll with the film)
        val hole = h * 0.075f; val gap = h * 0.17f; val off = scroll % gap
        p.color = Pal.holes
        var x = -off + gap * 0.3f
        while (x < w) {
            c.drawRoundRect(x, top + h * 0.05f, x + hole * 1.3f, top + h * 0.05f + hole, d(1.5f), d(1.5f), p)
            c.drawRoundRect(x, top + h * 0.95f - hole, x + hole * 1.3f, top + h * 0.95f, d(1.5f), d(1.5f), p)
            x += gap
        }
        // frames
        val fh = h * 0.66f; val fy = top + h * 0.17f; val fw = fh * 1.3f; val fg = h * 0.06f
        val foff = (scroll * 0.9f) % (fw + fg)
        var fx = -foff + fg
        var i = 0
        while (fx < w) {
            r.set(fx, fy, fx + fw, fy + fh)
            val b = bmp
            if (b != null) { p.alpha = if (i % 2 == 0) 255 else 225; crop(c, b, r, p); p.alpha = 255 }
            else {   // no thumbnail yet: DJ OWO (headphones on) waits in each frame instead of an empty grey box
                p.color = 0xFF2A2A2A.toInt(); c.drawRect(r, p)
                dj((fh * 0.86f).toInt())?.let { o -> c.drawBitmap(o, r.centerX() - o.width / 2f, r.bottom - o.height - fh * 0.02f, p) }
            }
            fx += fw + fg; i++
        }
        c.restore()
        if (progress >= 0) { p.color = Pal.red; c.drawRect(0f, top + h - d(3f), w * progress / 100f, top + h, p) }
    }

    /** shelf songs: show the album cover itself (the record is the fallback when there's no cover) */
    var cover = false
    private fun sleeve(c: Canvas) {
        val b = bmp ?: return
        val s = min(width.toFloat(), height.toFloat()) * 0.96f
        val x0 = (width - s) / 2; val y0 = (height - s) / 2
        r.set(x0, y0, x0 + s, y0 + s)
        p.style = Paint.Style.FILL; p.color = Pal.card
        p.setShadowLayer(d(5f), 0f, d(2.5f), alpha(0xFF000000.toInt(), if (Pal.dark) 0.5f else 0.25f))
        c.drawRoundRect(r, d(8f), d(8f), p); p.clearShadowLayer()
        c.save(); c.clipPath(Path().apply { addRoundRect(r, d(8f), d(8f), Path.Direction.CW) })
        p.color = Color.WHITE; crop(c, b, r, p); c.restore()
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1f); p.color = alpha(if (Pal.dark) Color.WHITE else Color.BLACK, 0.10f)
        c.drawRoundRect(r, d(8f), d(8f), p); p.style = Paint.Style.FILL
    }

    // ---------- vinyl record ----------
    private fun vinyl(c: Canvas) {
        val s = min(width.toFloat(), height.toFloat())
        val arm = progress > -2f
        val cx = if (arm) width / 2f - s * 0.06f else width / 2f; val cy = height / 2f; val rad = s * 0.46f
        p.style = Paint.Style.FILL; p.color = Pal.disc
        val groove = if (Pal.dark) Color.BLACK else Color.WHITE      // grooves/shine in the opposite tone of the disc
        p.setShadowLayer(d(6f), 0f, d(3f), alpha(0xFF000000.toInt(), 0.35f)); c.drawCircle(cx, cy, rad, p); p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = d(0.8f); p.color = alpha(groove, if (Pal.dark) 0.09f else 0.07f)
        var gr = rad * 0.94f
        while (gr > rad * 0.42f) { c.drawCircle(cx, cy, gr, p); gr -= rad * 0.045f }
        // light reflection stays still while the disc turns
        p.strokeWidth = rad * 0.5f; p.color = alpha(groove, 0.06f)
        r.set(cx - rad * 0.7f, cy - rad * 0.7f, cx + rad * 0.7f, cy + rad * 0.7f)
        c.drawArc(r, -60f, 30f, false, p); c.drawArc(r, 120f, 30f, false, p)
        // label (turns with the record)
        val lr = rad * 0.36f
        c.save(); c.rotate(angle, cx, cy)
        p.style = Paint.Style.FILL
        val b = bmp
        if (b != null) {
            c.save(); val path = Path().apply { addCircle(cx, cy, lr, Path.Direction.CW) }; c.clipPath(path)
            r.set(cx - lr, cy - lr, cx + lr, cy + lr); p.color = Color.WHITE; crop(c, b, r, p); c.restore()   // full strength, not the 6% shine
        } else {
            p.color = Pal.red; c.drawCircle(cx, cy, lr, p)
            p.color = Color.WHITE; p.textAlign = Paint.Align.CENTER; p.typeface = Fonts.bold; p.textSize = lr * 0.42f
            c.drawText("OWO", cx, cy - lr * 0.28f, p)
        }
        c.restore()
        p.color = Pal.bg; c.drawCircle(cx, cy, s * 0.025f, p)
        // tonearm glides inward as the download progresses
        if (arm) {
            val px = cx + rad * 1.02f; val py = cy - rad * 0.95f
            val t = (progress.coerceAtLeast(0f) / 100f)
            val hr = rad * (0.92f - 0.5f * t); val ha = Math.toRadians(-25.0 + 40.0 * t)
            val hx = cx + (hr * cos(ha)).toFloat(); val hy = cy + (hr * sin(ha)).toFloat()
            p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = d(3f); p.color = 0xFFB9B5AE.toInt()
            c.drawLine(px, py, hx, hy, p)
            p.style = Paint.Style.FILL; p.color = 0xFF8E8A83.toInt(); c.drawCircle(px, py, d(6f), p)
            p.color = Pal.red; c.drawCircle(hx, hy, d(4.5f), p)
        }
    }

    // ---------- Polaroid ----------
    private fun polaroid(c: Canvas) {
        val pw = min(width.toFloat() * 0.96f, height * 0.84f); val ph = pw / 0.84f
        val x0 = (width - pw) / 2; val y0 = (height - ph) / 2
        r.set(x0, y0, x0 + pw, y0 + ph)
        p.style = Paint.Style.FILL; p.color = Color.WHITE
        p.setShadowLayer(d(5f), 0f, d(2.5f), alpha(0xFF000000.toInt(), if (Pal.dark) 0.5f else 0.25f)); c.drawRect(r, p); p.clearShadowLayer()
        p.style = Paint.Style.STROKE; p.strokeWidth = d(1f); p.color = 0xFFDDD9D1.toInt(); c.drawRect(r, p)   // fine edge: white on white
        p.style = Paint.Style.FILL
        val m = pw * 0.07f
        r.set(x0 + m, y0 + m, x0 + pw - m, y0 + m + (pw - 2 * m))
        val b = bmp
        if (b != null) {
            cm.setSaturation(develop); p.colorFilter = ColorMatrixColorFilter(cm)
            crop(c, b, r, p); p.colorFilter = null
            if (develop < 1f) { p.color = alpha(0xFF2B2B2B.toInt(), 0.9f * (1f - develop)); c.drawRect(r, p) }
        } else {
            p.color = 0xFF2B2B2B.toInt(); c.drawRect(r, p)
            if (spinning) {   // chemicals swirling while it "develops"
                val t = angle / 360f * 6.28f
                val gx = r.centerX() + r.width() * 0.25f * cos(t); val gy = r.centerY() + r.height() * 0.25f * sin(t * 0.7f)
                p.shader = RadialGradient(gx, gy, r.width() * 0.6f, intArrayOf(0x55807A70, 0x00000000), null, Shader.TileMode.CLAMP)
                c.drawRect(r, p); p.shader = null
            }
        }
        if (caption.isNotBlank()) {
            p.color = 0xFF1A1A1A.toInt(); p.textAlign = Paint.Align.CENTER; p.typeface = Fonts.hand; p.textSize = pw * 0.12f
            val cap = if (p.measureText(caption) > pw * 0.9f) caption.take(18) + "…" else caption
            c.drawText(cap, x0 + pw / 2, y0 + ph - (ph - (pw - m)) * 0.32f, p)
        }
        if (progress >= 0 && b == null) {
            p.color = Pal.red; c.drawRect(x0 + m, r.bottom + d(4f), x0 + m + (pw - 2 * m) * progress / 100f, r.bottom + d(6f), p)
        }
    }
}
