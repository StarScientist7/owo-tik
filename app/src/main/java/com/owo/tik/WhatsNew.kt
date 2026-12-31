package com.owo.tik

import android.content.Context
import android.content.pm.ApplicationInfo

/** Shown once after an update (never on a fresh install, where the welcome and tour do the job). */
object WhatsNew {
    /** the release these notes belong to: update both with every release.
     *  STAR's rule: at most 5 items and at most 2 jokes (share line + one more); the rest short and plain. */
    const val FOR = "2.8.1"
    val ITEMS = listOf(
        "Move the ball" to "Hold it, drag it anywhere, let go. It stays where you put it.",
        "Or send it home" to "Drop it on the X and it's gone. OWO won't take it personally. Bring it back in the i menu, under Bubble.")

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
