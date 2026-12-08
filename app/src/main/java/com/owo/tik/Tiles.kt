package com.owo.tik

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.view.View
import android.view.animation.DecelerateInterpolator

/** path from a tiny SVG subset in a 100×100 box: M L C Q Z, and O x,y,r for a circle */
fun doodlePath(d: String): Path {
    val p = Path(); if (d.isBlank()) return p
    val t = Regex("[MLCQZO]|-?[0-9.]+").findAll(d).map { it.value }.toList()
    var i = 0; var cmd = 'M'
    fun n() = t[i++].toFloat()
    while (i < t.size) {
        if (t[i][0].isLetter()) { cmd = t[i][0]; i++; if (cmd == 'Z') { p.close(); continue } }
        when (cmd) {
            'M' -> { p.moveTo(n(), n()); cmd = 'L' }
            'L' -> p.lineTo(n(), n())
            'C' -> p.cubicTo(n(), n(), n(), n(), n(), n())
            'Q' -> p.quadTo(n(), n(), n(), n())
            'O' -> { val x = n(); val y = n(); p.addCircle(x, y, n(), Path.Direction.CW) }
            else -> i++
        }
    }
    return p
}

/** A small line drawing for the About tiles that sketches itself in: [lines] in [inkC], [accent] in [accentC] (dashed if [dashed]), [mark] in [markC]. */
class Doodle(ctx: Context, lines: String, accent: String = "", mark: String = "", private val inkC: Int, private val accentC: Int,
             private val markC: Int = accentC, private val dashed: Boolean = false, private val stroke: Float = 1.6f) : View(ctx) {
    private val paths = listOf(doodlePath(lines), doodlePath(accent), doodlePath(mark))
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val part = Path()
    private var frac = 1f
    fun sketch(delay: Long = 0, ms: Long = 520) {
        frac = 0f; invalidate()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; startDelay = delay; interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { frac = it.animatedValue as Float; invalidate() }
        }.start()
    }
    private fun draw(c: Canvas, p: Path) {
        val m = PathMeasure(p, false)
        do { part.reset(); m.getSegment(0f, m.length * frac, part, true); c.drawPath(part, pen) } while (m.nextContour())
    }
    override fun onDraw(c: Canvas) {
        val s = minOf(width, height).toFloat(); val k = s / 100f
        c.save(); c.translate((width - s) / 2f, (height - s) / 2f); c.scale(k, k)
        pen.strokeWidth = stroke * resources.displayMetrics.density / k
        pen.color = inkC; pen.pathEffect = null; draw(c, paths[0])
        pen.color = accentC; pen.pathEffect = if (dashed) DashPathEffect(floatArrayOf(5f, 6f), 0f) else null; draw(c, paths[1])
        pen.color = markC; pen.pathEffect = null; draw(c, paths[2])
        c.restore()
    }
}
