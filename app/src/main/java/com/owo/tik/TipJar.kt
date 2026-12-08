package com.owo.tik

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Happy-moment tip nudge: right after OWO helped (a happy moment within the last 6 h), once the app has
 * proved itself (3+ days, 5+ happy moments), at most once a month (3 months after a tip).
 * Where tipping can't work yet (MoMo is local), it asks for a friend share instead.
 */
object TipJar {
    /** flip to true when the worldwide tip link replaces MoMo */
    const val WORLDWIDE = false
    private const val DAY = 86_400_000L
    private fun p(c: Context) = c.getSharedPreferences("tip", Context.MODE_PRIVATE)

    /** OWO just did its job well (or the person shared a brag card: strong = counts as proven) */
    fun happy(c: Context, strong: Boolean = false) {
        val p = p(c); val now = System.currentTimeMillis()
        val n = p.getInt("happies", 0) + 1
        p.edit().putLong("happyAt", now).putInt("happies", if (strong) maxOf(n, 5) else n)
            .putLong("since", p.getLong("since", 0L).takeIf { it > 0 } ?: now).apply()
    }

    fun due(c: Context): Boolean {
        val p = p(c); val now = System.currentTimeMillis()
        return p.getInt("happies", 0) >= 5 && now - p.getLong("since", now) >= 3 * DAY &&
            now - p.getLong("happyAt", 0L) <= 6 * 3600_000L && now >= p.getLong("nextAt", 0L)
    }

    /** the person answered: rest a month, or three after a tip */
    fun answered(c: Context, tipped: Boolean) {
        p(c).edit().putLong("nextAt", System.currentTimeMillis() + (if (tipped) 90 else 30) * DAY).apply()
    }

    private fun country(c: Context): String = try {
        val t = c.getSystemService(TelephonyManager::class.java)
        listOf(t?.networkCountryIso, t?.simCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }
    } catch (_: Exception) { null }?.uppercase() ?: ""

    fun canTip(c: Context) = WORLDWIDE || country(c) == "UG"

    /** region-fit line: data-bundle jokes only where data is costly */
    fun line(c: Context): String = when {
        !canTip(c) -> "Best tip there is: tell one friend about OWO. It's free, and STAR does a happy dance every time."
        ShareApp.dataCostly(c) -> "A small tip keeps STAR caffeinated and the updates coming. Cheaper than a data bundle, promise ☕"
        else -> "A small tip keeps STAR caffeinated and the updates coming ☕"
    }
}
