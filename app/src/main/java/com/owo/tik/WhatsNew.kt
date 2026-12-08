package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.1"
    val ITEMS = listOf(
        "Whole playlists" to "Paste a playlist link, tick what you want, or grab the lot.",
        "Best quality by default" to "Downloads take the sharpest quality your link has.",
        "Widgets" to "Paste-and-grab, your lab and your queue, right on the home screen.",
        "Show it off" to "Hit 10, 100, 1000 saves and OWO makes you a card for your socials. Your gallery, but make it famous.",
        "Send the app itself" to "The paper plane now sends the whole app, even with zero bars. Spam all your friends; OWO owes you a cookie (cookie not included). Your invite code rides along, and OWO tells you when a friend joins.")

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
