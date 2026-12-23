package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.6"
    val ITEMS = listOf(
        "Listen before you download" to "Found a song by name? Tap ▶ on its picture to hear or watch it first.",
        "OWO dances to your song" to "Lively song, somersaults. Sad song, he sways with his eyes closed. He's been through things.",
        "Much faster saving" to "Most videos are ready in a fraction of the time. More scrolling, less waiting.",
        "Downloads that don't give up" to "Wi-Fi dropped for a moment? TIK carries on from where it stopped.",
        "Look first, then repost" to "Tap a WhatsApp status to see it full screen, then save it or repost it.")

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
