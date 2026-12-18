package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.5"
    val ITEMS = listOf(
        "Find songs by name" to "No link? Type the song's name, or a line you remember, and TIK finds it.",
        "WhatsApp Status saver" to "Tap the green button under the tiles to keep the statuses you've already watched. No data needed.",
        "Open in TIK" to "When a site blocks downloaders, TIK opens the page itself and grabs the video for you.",
        "A livelier wait" to "One honest percentage, plus a few silly lines while you wait. OWO swears the hamster is real.",
        "Share it the OWO way" to "Sending OWO TIK to a friend? OWO DROP does it with zero data.")

    private fun p(c: Context) = c.getSharedPreferences("whatsnew", Context.MODE_PRIVATE)
    private fun ver(c: Context) = (c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "").removeSuffix("-test")
    /** fresh install: these notes are old news */
    fun mark(c: Context) { p(c).edit().putString("seen", ver(c)).apply() }
    /** true once per new version, if there are notes for it (test copies always have them) */
    fun due(c: Context): Boolean {
        val v = ver(c)
        if (p(c).getString("seen", null) == v) return false
        mark(c)
        val debug = c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return (ITEMS.isNotEmpty() && (v == FOR || debug)).also { if (it) shownNow = true }
    }
    /** What's new was shown in this run: other nudges (tips) wait for another day */
    @Volatile var shownNow = false
}
