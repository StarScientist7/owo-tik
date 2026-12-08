package com.owo.tik

// "Showing people around": a thank-you note on first open, a spotlight tour over the REAL buttons,
// and now-and-then "did you know?" tips about features this person hasn't used yet.
// Everything is remembered in prefs "tour" on this phone only.

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate

class Stop(val title: String, val body: String, val targets: () -> List<View>,
           val before: (() -> Unit)? = null, val after: (() -> Unit)? = null,
           val extra: Pair<String, () -> Unit>? = null)   // optional second button, e.g. "Show me the About page"

class Tip(val id: String, val text: String, val stop: Stop? = null, val link: Pair<String, String>? = null)   // link = label to url

object Tour {
    private fun p(c: Context) = c.getSharedPreferences("tour", Context.MODE_PRIVATE)
    fun welcomed(c: Context) = p(c).getBoolean("welcomed", false)
    /** a feature was used: its tip never needs to show */
    fun used(c: Context, id: String) { p(c).edit().putBoolean("used_$id", true).apply() }
    private fun isUsed(c: Context, id: String) = p(c).getBoolean("used_$id", false)

    /** first open: thank you + offer the tour (once; the tour is replayable from About) */
    fun welcome(a: Activity, app: String, onTour: () -> Unit) {
        p(a).edit().putBoolean("welcomed", true).apply()
        val (dlg, box) = a.openSheet()
        box.addView(Owo(a, portrait = true), lin(a.dpi(110), a.dpi(110)))      // OWO says hi
        box.addView(a.hand("thank you for grabbing $app ♥", 26f, Pal.red).apply { gravity = Gravity.CENTER })
        box.addView(a.label("I'm OWO! $app is free, with no ads, made by one person. Let me show you around: it takes about 30 seconds.",
            15f, alpha(Pal.ink, 0.8f)).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = a.dpi(10) })
        box.addView(a.btn("Show me around", Btn.RED) { dlg.dismiss(); onTour() }, lin(MATCH, WRAP).apply { topMargin = a.dpi(22) })
        box.addView(a.btn("I'll explore myself", Btn.TEXT) { dlg.dismiss() }, lin(MATCH, WRAP).apply { topMargin = a.dpi(6) })
        box.addView(a.label("You can replay the tour any time from the  i  button.", 12.5f, Pal.muted).apply { gravity = Gravity.CENTER },
            lin(MATCH, WRAP).apply { topMargin = a.dpi(8) })
        dlg.show()
    }

    // ---------------------------------------------------------------- tips
    /** At most one tip a day, every 3rd open, only for features not used yet, each tip shown once. */
    fun pickTip(c: Context, tips: List<Tip>): Tip? {
        val pr = p(c)
        if (!welcomed(c)) return null
        val opens = pr.getInt("opens", 0) + 1
        pr.edit().putInt("opens", opens).apply()
        val today = LocalDate.now().toString()
        if (opens % 3 != 0 || pr.getString("tipDay", "") == today) return null
        val t = tips.firstOrNull { !isUsed(c, it.id) && !pr.getBoolean("shown_${it.id}", false) } ?: return null
        pr.edit().putString("tipDay", today).putBoolean("shown_${t.id}", true).apply()
        return t
    }

    /** the little card: handwritten "did you know?", the tip, ✕, and "Show me" when it has a spotlight */
    fun tipCard(a: Activity, scroll: ScrollView, t: Tip): View {
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dpi(16), a.dpi(10), a.dpi(10), a.dpi(12))
            background = shape(alpha(Pal.red, 0.07f), a.dp(18f), a.dpi(1), alpha(Pal.red, 0.35f))
        }
        val head = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(Owo(a, portrait = true), lin(a.dpi(48), a.dpi(48)).apply { rightMargin = a.dpi(6) })
        head.addView(a.hand("did you know?", 21f, Pal.red), lin(0, WRAP, 1f))
        head.addView(a.label("✕", 15f, Pal.muted).apply {
            setPadding(a.dpi(10), a.dpi(4), a.dpi(6), a.dpi(4)); contentDescription = "Hide tip"
            setOnClickListener { used(a, t.id); card.animate().alpha(0f).setDuration(200).withEndAction { card.visibility = View.GONE }.start() }
        })
        card.addView(head)
        card.addView(a.label(t.text, 14f, alpha(Pal.ink, 0.85f)).apply { setLineSpacing(0f, 1.2f) }, lin(MATCH, WRAP).apply { topMargin = a.dpi(2) })
        t.link?.let { (label, url) ->
            card.addView(a.label(label, 13.5f, Pal.red, Fonts.bold).apply {
                setPadding(0, a.dpi(8), a.dpi(8), 0)
                setOnClickListener { used(a, t.id); try { a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) { } }
            })
        }
        t.stop?.let { s ->
            card.addView(a.label("Show me →", 13.5f, Pal.red, Fonts.bold).apply {
                setPadding(0, a.dpi(8), a.dpi(8), 0); setOnClickListener { run(a, scroll, listOf(s)) }
            })
        }
        return card
    }

    // ---------------------------------------------------------------- spotlight tour
    @Volatile private var active: (() -> Unit)? = null
    /** Back button during a tour ends it; true = handled */
    fun back(): Boolean { val f = active ?: return false; f(); return true }

    /** root = the window to light up: the app screen by default, or a sheet's own window (the About tour) */
    fun run(a: Activity, scroll: ScrollView, stops: List<Stop>, onEnd: () -> Unit = {}, root: FrameLayout = a.findViewById(android.R.id.content)) {
        if (active != null || stops.isEmpty()) return
        val shade = Shade(a)
        val bubble = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dpi(18), a.dpi(14), a.dpi(18), a.dpi(12))
            background = shape(Pal.card, a.dp(22f)); elevation = a.dp(8f)
        }
        val layer = FrameLayout(a).apply { isClickable = true; alpha = 0f; elevation = a.dp(30f) }
        layer.addView(shade, FrameLayout.LayoutParams(MATCH, MATCH))
        layer.addView(bubble, FrameLayout.LayoutParams(MATCH, WRAP).apply { leftMargin = a.dpi(18); rightMargin = a.dpi(18) })
        root.addView(layer, FrameLayout.LayoutParams(MATCH, MATCH))
        layer.animate().alpha(1f).setDuration(250).start()

        var i = -1
        fun end() {
            stops.getOrNull(i)?.after?.invoke()
            active = null
            layer.animate().alpha(0f).setDuration(200).withEndAction { root.removeView(layer); onEnd() }.start()
        }
        active = { end() }

        fun show(n: Int) {
            stops.getOrNull(i)?.after?.invoke()
            i = n
            val s = stops[n]
            s.before?.invoke()
            // scroll the target into the middle of the screen, then light it up
            scroll.post {
                val vs = s.targets().filter { it.isShown }
                if (vs.isNotEmpty()) {
                    val r = Rect(); val u = Rect()
                    vs.forEachIndexed { k, v -> r.set(0, 0, v.width, v.height); scroll.offsetDescendantRectToMyCoords(v, r); if (k == 0) u.set(r) else u.union(r) }
                    val max = (scroll.getChildAt(0).height - scroll.height).coerceAtLeast(0)
                    scroll.smoothScrollTo(0, (u.centerY() - scroll.height / 2).coerceIn(0, max))
                }
                layer.postDelayed({
                    if (active == null) return@postDelayed
                    val hole = RectF()
                    val base = IntArray(2).also { layer.getLocationInWindow(it) }
                    s.targets().filter { it.isShown }.forEachIndexed { k, v ->
                        val at = IntArray(2); v.getLocationInWindow(at)
                        val r = RectF((at[0] - base[0]).toFloat(), (at[1] - base[1]).toFloat(),
                            (at[0] - base[0] + v.width).toFloat(), (at[1] - base[1] + v.height).toFloat())
                        if (k == 0) hole.set(r) else hole.union(r)
                    }
                    if (!hole.isEmpty) hole.inset(-a.dp(8f), -a.dp(8f))
                    shade.moveTo(hole, a.dp(20f))
                    // bubble text
                    bubble.removeAllViews()
                    val top = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
                    top.addView(Owo(a, portrait = true), lin(a.dpi(52), a.dpi(52)).apply { rightMargin = a.dpi(6) })   // OWO shows you around
                    top.addView(a.hand(s.title, 23f, Pal.red), lin(0, WRAP, 1f))
                    if (stops.size > 1) top.addView(a.caps("${n + 1} / ${stops.size}"))
                    bubble.addView(top)
                    bubble.addView(a.label(s.body, 14.5f, alpha(Pal.ink, 0.85f)).apply { setLineSpacing(0f, 1.25f) },
                        lin(MATCH, WRAP).apply { topMargin = a.dpi(4) })
                    val acts = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
                    val last = n == stops.size - 1
                    if (!last) acts.addView(a.btn("Skip tour", Btn.TEXT) { end() }, lin(WRAP, WRAP))
                    acts.addView(View(a), lin(0, 1, 1f))
                    s.extra?.let { (label, go) -> bubble.addView(a.btn(label, Btn.OUTLINE) { end(); go() }, lin(MATCH, WRAP).apply { topMargin = a.dpi(12) }) }
                    acts.addView(a.btn(if (last) (if (stops.size > 1) "Done ✓" else "Got it") else "Next", Btn.RED) {
                        if (last) end() else show(n + 1)
                    }, lin(WRAP, WRAP))
                    bubble.addView(acts, lin(MATCH, WRAP).apply { topMargin = a.dpi(12) })
                    // below the light if it fits, otherwise above it
                    bubble.measure(View.MeasureSpec.makeMeasureSpec(layer.width - a.dpi(36), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    val bh = bubble.measuredHeight; val gap = a.dpi(14)
                    val y = when {
                        hole.isEmpty -> (layer.height - bh) / 2
                        hole.bottom + gap + bh < layer.height - a.dpi(24) -> (hole.bottom + gap).toInt()
                        else -> (hole.top - gap - bh).toInt().coerceAtLeast(a.dpi(40))
                    }
                    (bubble.layoutParams as FrameLayout.LayoutParams).topMargin = y
                    bubble.requestLayout()
                    bubble.alpha = 0f; bubble.translationY = a.dp(8f)
                    bubble.animate().alpha(1f).translationY(0f).setDuration(220).start()
                }, 380)
            }
        }
        show(0)
    }

    /** dark veil with a rounded "light" cut out around the target */
    private class Shade(ctx: Context) : View(ctx) {
        private val hole = RectF(); private var r = 0f
        private val dim = Paint().apply { color = alpha(Color.BLACK, if (Pal.dark) 0.78f else 0.68f) }
        private val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Pal.red; strokeWidth = ctx.dp(2f) }
        private var anim: ValueAnimator? = null
        init { setLayerType(LAYER_TYPE_HARDWARE, null) }

        fun moveTo(to: RectF, radius: Float) {
            r = radius; anim?.cancel()
            if (hole.isEmpty || to.isEmpty) { hole.set(to); invalidate(); return }
            val from = RectF(hole)
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320; interpolator = DecelerateInterpolator(1.6f)
                addUpdateListener { v -> val f = v.animatedValue as Float
                    hole.set(from.left + (to.left - from.left) * f, from.top + (to.top - from.top) * f,
                        from.right + (to.right - from.right) * f, from.bottom + (to.bottom - from.bottom) * f); invalidate() }
                start()
            }
        }

        override fun onDraw(c: Canvas) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
            if (!hole.isEmpty) { c.drawRoundRect(hole, r, r, clear); c.drawRoundRect(hole, r, r, ring) }
        }
    }
}
