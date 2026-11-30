package com.owo.tik

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.Button
import android.widget.TextView

/** One theme pack = background + main colour + accent colour + how busy the live background is. */
data class ThemePack(val id: String, val name: String, val tag: String,
                     val bg: Int, val main: Int, val accent: Int, val text: Int, val dim: Int,
                     val rain: Int, val particles: Int)

object Themes {
    val all = listOf(
        ThemePack("cyber", "CYBER", "cyan + magenta · the original", 0xFF05070D.toInt(), 0xFF00E5FF.toInt(), 0xFFFF2BD6.toInt(), 0xFFCFEFFF.toInt(), 0xFF5F7A90.toInt(), 9, 70),
        ThemePack("terminal", "TERMINAL", "green code rain · hacker", 0xFF020803.toInt(), 0xFF00FF66.toInt(), 0xFFB6FF00.toInt(), 0xFFC8FFD8.toInt(), 0xFF4F7A5C.toInt(), 22, 40),
        ThemePack("synth", "SYNTHWAVE", "sunset orange + hot pink", 0xFF0B0414.toInt(), 0xFFFF8A00.toInt(), 0xFFFF2E88.toInt(), 0xFFFFE2CC.toInt(), 0xFF8A6A86.toInt(), 6, 80),
        ThemePack("ice", "ICE", "frost blue + violet · calm", 0xFF040812.toInt(), 0xFF9AD8FF.toInt(), 0xFF8C6BFF.toInt(), 0xFFE6F4FF.toInt(), 0xFF6A7C99.toInt(), 5, 110),
        ThemePack("crimson", "CRIMSON", "red alert + gold", 0xFF0C0304.toInt(), 0xFFFF3344.toInt(), 0xFFFFC400.toInt(), 0xFFFFE0E0.toInt(), 0xFF8A5F62.toInt(), 9, 60),
    )
    private fun prefs(c: Context) = c.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun current(c: Context) = all.firstOrNull { it.id == prefs(c).getString("theme", "cyber") } ?: all[0]
    fun set(c: Context, id: String) = prefs(c).edit().putString("theme", id).apply()
    fun live(c: Context) = prefs(c).getBoolean("live", true)
    fun setLive(c: Context, on: Boolean) = prefs(c).edit().putBoolean("live", on).apply()
}

/** Sci-fi HUD palette + helpers. Colours follow the chosen theme pack. */
object Hud {
    var BG = 0xFF05070D.toInt()
    var CYAN = 0xFF00E5FF.toInt()      // main colour
    var MAGENTA = 0xFFFF2BD6.toInt()   // accent colour
    var TEXT = 0xFFCFEFFF.toInt()
    var DIM = 0xFF5F7A90.toInt()
    var theme = Themes.all[0]
    val MONO: Typeface = Typeface.MONOSPACE
    val MONO_BOLD: Typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    fun load(c: Context) {
        theme = Themes.current(c)
        BG = theme.bg; CYAN = theme.main; MAGENTA = theme.accent; TEXT = theme.text; DIM = theme.dim
    }

    fun a(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    private fun box(fill: Int, stroke: Int, w: Int) = GradientDrawable().apply {
        setColor(fill); setStroke(w, stroke); cornerRadius = 4f
    }

    private fun states(pressed: Drawable, normal: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), pressed); addState(intArrayOf(), normal)
    }

    private fun px(c: Context, dp: Float) = (dp * c.resources.displayMetrics.density).toInt().coerceAtLeast(1)
    fun neon(c: Context, col: Int): Drawable = states(box(a(col, 0x55), col, px(c, 2f)), box(a(col, 0x14), col, px(c, 2f)))
    fun solid(c: Context, col: Int): Drawable = states(box(a(col, 0xB0), col, px(c, 2f)), box(col, col, px(c, 2f)))
    fun panel(c: Context): Drawable = box(a(CYAN, 0x12), a(CYAN, 0x66), px(c, 1f))

    enum class Style { NEON, ACCENT, SOLID }

    fun text(c: Context, s: String, sp: Float, color: Int = TEXT, glow: Boolean = false, bold: Boolean = false) =
        TextView(c).apply {
            text = s; textSize = sp; setTextColor(color)
            typeface = if (bold) MONO_BOLD else MONO
            if (glow) setShadowLayer(14f, 0f, 0f, color)
        }

    fun button(c: Context, s: String, style: Style = Style.NEON) = Button(c).apply {
        text = s; textSize = 17f; typeface = MONO_BOLD
        letterSpacing = 0.12f; stateListAnimator = null; isAllCaps = true
        maxLines = 1   // long labels shrink to fit instead of wrapping (wrapping pushed buttons down)
        when (style) {
            Style.NEON -> { background = neon(c, CYAN); setTextColor(CYAN) }
            Style.ACCENT -> { background = neon(c, MAGENTA); setTextColor(MAGENTA) }
            Style.SOLID -> { background = solid(c, CYAN); setTextColor(BG) }
        }
    }

    /** dialogs in the theme's colours */
    fun show(b: AlertDialog.Builder): AlertDialog = b.show().apply {
        window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(0xFF0A0F18.toInt()); setStroke(px(context, 1.5f), a(CYAN, 0x99)); cornerRadius = 10f })
        findViewById<TextView>(android.R.id.message)?.apply { setTextColor(TEXT); typeface = MONO; textSize = 13f }
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
            .forEach { getButton(it)?.apply { setTextColor(if (it == AlertDialog.BUTTON_NEGATIVE) MAGENTA else CYAN); typeface = MONO_BOLD } }
    }
}
