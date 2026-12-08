package com.owo.tik

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.widget.RemoteViews
import kotlin.concurrent.thread

/**
 * Home-screen widgets, drawn by hand onto a picture so they look like the app (not stock Android).
 * Each widget paints in dp units on a canvas the size of its cell; tapping it runs [OwoWidget.tap].
 */
abstract class OwoWidget : AppWidgetProvider() {
    /** draw the widget; [w] × [h] are in dp */
    abstract fun paint(c: Context, cv: Canvas, w: Float, h: Float)
    open fun tap(c: Context): PendingIntent = Widgets.open(c)

    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { ids.forEach { render(c, m, it) } }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) { render(c, m, id) }

    fun picture(c: Context, wd: Int, hd: Int): Bitmap {
        val s = minOf(c.resources.displayMetrics.density, 2.5f)
        val bmp = Bitmap.createBitmap((wd * s).toInt().coerceAtLeast(1), (hd * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp); cv.scale(s, s)
        paint(c, cv, wd.toFloat(), hd.toFloat())
        return bmp
    }

    fun render(c: Context, m: AppWidgetManager, id: Int) {
        try {
            Pal.load(c); Fonts.load(c)
            val o = m.getAppWidgetOptions(id)
            val port = c.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            var wd = o.getInt(if (port) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
            var hd = o.getInt(if (port) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
            if (wd <= 0) wd = 160; if (hd <= 0) hd = 110
            val bmp = picture(c, wd, hd)
            val rv = RemoteViews(c.packageName, R.layout.owo_widget)
            rv.setImageViewBitmap(R.id.owo_widget_img, bmp)
            rv.setOnClickPendingIntent(R.id.owo_widget_img, tap(c))
            m.updateAppWidget(id, rv)
        } catch (e: Exception) { android.util.Log.w("OwoWidget", "draw failed: $e") }
    }
}

object Widgets {
    val ALL: List<Class<out OwoWidget>> = listOf(GrabWidget::class.java, LabWidget::class.java, QueueWidget::class.java)
    /** redraw every placed widget (off the main thread); call whenever the app's data changes */
    fun refresh(c: Context) {
        val app = c.applicationContext
        thread {
            val m = AppWidgetManager.getInstance(app) ?: return@thread
            for (k in ALL) {
                val ids = try { m.getAppWidgetIds(ComponentName(app, k)) } catch (_: Exception) { null } ?: continue
                if (ids.isEmpty()) continue
                val w = k.getDeclaredConstructor().newInstance()
                ids.forEach { w.render(app, m, it) }
            }
        }
    }
    fun open(c: Context, extra: String? = null): PendingIntent {
        val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (extra != null) i.putExtra("owo_widget", extra)
        return PendingIntent.getActivity(c, (extra ?: "open").hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
    fun broadcast(c: Context, k: Class<*>, action: String): PendingIntent =
        PendingIntent.getBroadcast(c, action.hashCode(), Intent(c, k).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

// ---- drawing helpers (dp units) ----
private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
fun Canvas.card(w: Float, h: Float, fill: Int, radius: Float, stroke: Int = 0, inset: Float = 2f) {
    val r = RectF(inset, inset, w - inset, h - inset)
    pen.reset(); pen.isAntiAlias = true; pen.style = Paint.Style.FILL; pen.color = fill; drawRoundRect(r, radius, radius, pen)
    if (stroke != 0) { pen.style = Paint.Style.STROKE; pen.strokeWidth = 1f; pen.color = stroke; drawRoundRect(r, radius, radius, pen) }
}
/** text at (x, baseline y), shortened with … to fit [max] width; returns the width drawn */
fun Canvas.text(s: String, x: Float, y: Float, size: Float, color: Int, tf: Typeface, align: Paint.Align = Paint.Align.LEFT,
                max: Float = 10_000f, spacing: Float = 0f): Float {
    pen.reset(); pen.isAntiAlias = true; pen.textSize = size; pen.color = color; pen.typeface = tf; pen.textAlign = align; pen.letterSpacing = spacing
    var t = s
    if (pen.measureText(t) > max) { while (t.isNotEmpty() && pen.measureText("$t…") > max) t = t.dropLast(1); t = "${t.trimEnd()}…" }
    drawText(t, x, y, pen); return pen.measureText(t)
}
fun Canvas.ring(cx: Float, cy: Float, r: Float, frac: Float, track: Int, color: Int, width: Float) {
    pen.reset(); pen.isAntiAlias = true; pen.style = Paint.Style.STROKE; pen.strokeWidth = width; pen.strokeCap = Paint.Cap.ROUND
    pen.color = track; drawCircle(cx, cy, r, pen)
    pen.color = color; if (frac > 0f) drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -90f, 360f * frac.coerceIn(0f, 1f), false, pen)
}
fun Canvas.dot(cx: Float, cy: Float, r: Float, color: Int) { pen.reset(); pen.isAntiAlias = true; pen.color = color; drawCircle(cx, cy, r, pen) }
fun Canvas.line(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float = 1f) {
    pen.reset(); pen.isAntiAlias = true; pen.color = color; pen.strokeWidth = width; pen.strokeCap = Paint.Cap.ROUND; drawLine(x1, y1, x2, y2, pen)
}
fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a * 255).toInt().coerceIn(0, 255) shl 24)
fun ago(ms: Long): String {
    val m = (System.currentTimeMillis() - ms) / 60_000
    return when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 1440 -> "${m / 60} h ago"; else -> "${m / 1440} d ago" }
}
fun span(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m < 60) "$m min" else if (m < 1440) (if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} min") else "${m / 1440} d ${m / 60 % 24} h"
}

/** test copies only (registered in src/debug): draws every widget at three sizes into files/wprev/ */
class WidgetPreview : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (!BuildConfig.DEBUG) return
        Pal.load(c); Fonts.load(c)
        val dir = java.io.File(c.filesDir, "wprev").apply { mkdirs() }
        for (k in Widgets.ALL) for ((w, h) in listOf(170 to 80, 170 to 170, 260 to 170)) {
            val b = k.getDeclaredConstructor().newInstance().picture(c, w, h)
            java.io.File(dir, "${k.simpleName}_${w}x$h.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
