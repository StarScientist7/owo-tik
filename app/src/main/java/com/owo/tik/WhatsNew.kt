package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.7"
    val ITEMS = listOf(
        "Made for your Status" to "Tap the little plane on a video or song. TIK finds the best 40 seconds, and OWO dances along.",
        "OWO has stickers" to "A whole pack for WhatsApp, from laughing out loud to good night. Find them under Share.",
        "Bring a friend" to "Share now has a code to scan. Friend sitting next to you? No excuses left.",
        "Your year in TIK" to "Ten saves or more this year? Your lab has a card for you, ready to share.",
        "A calmer ball" to "The floating ball now rests instead of bouncing all day. Your battery says thank you.")

    private fun p(c: Context) = c.getSharedPreferences("whatsnew", Context.MODE_PRIVATE)
    private fun ver(c: Context) = (c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "").removeSuffix("-test")
    /** fresh install: these notes are old news */
    fun mark(c: Context) { p(c).edit().putString("seen", ver(c)).apply() }
    /** true once per new version, if there are notes for it (test copies always have them) */
    fun due(c: Context): Boolean = waiting(c).also { mark(c); if (it) shownNow = true }
    /** the notes are about to be shown: everything else that wants to pop up waits for another time */
    fun waiting(c: Context): Boolean {
        val v = ver(c)
        val debug = c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return p(c).getString("seen", null) != v && ITEMS.isNotEmpty() && (v == FOR || debug)
    }
    /** What's new was shown in this run: other nudges (tips) wait for another day */
    @Volatile var shownNow = false
}
