package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.3"
    val ITEMS = listOf(
        "Floating ball" to "Switch it on in i and TIK's vinyl ball floats over your other apps. See something good? Tap the ball and grab it right there.",
        "Copies the link for you" to "With TIK's helper on, the ball taps Share and Copy link by itself in YouTube, TikTok, Instagram and more.",
        "Details in seconds" to "YouTube sizes now show in about 15 seconds instead of two minutes. Your patience can finally retire.",
        "Add a site" to "TIK doesn't know a site yet? Add it, and OWO learns to find the video on that page.",
        "Your counts, your call" to "New switch in i: turn the anonymous daily counts off any time. No names, files or messages were ever in them.")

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
