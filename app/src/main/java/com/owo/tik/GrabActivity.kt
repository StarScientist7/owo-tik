package com.owo.tik

import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle

/**
 * Invisible blink when the ball is tapped: Android 10+ lets only the app in focus read the
 * clipboard, so TIK takes focus for a moment, reads the copied link, hands it to the ball and leaves.
 */
class GrabActivity : Activity() {
    private var done = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        overridePendingTransition(0, 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        read(intent.getLongExtra("after", 0L), android.os.SystemClock.uptimeMillis())
    }

    /** after = the ball just pressed "Copy link": the app writes the link a moment later, so wait for it (≤2 s) */
    private fun read(after: Long, t0: Long) {
        var text: String? = null; var at = 0L
        try {
            val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                text = clip.getItemAt(0).coerceToText(this)?.toString()
                at = clip.description?.timestamp ?: 0L
            }
        } catch (_: Exception) {}
        if (after > 0 && at < after && android.os.SystemClock.uptimeMillis() - t0 < 2000) {
            window.decorView.postDelayed({ read(after, t0) }, 150); return
        }
        startService(Intent(this, BubbleService::class.java).putExtra("cmd", "menu")
            .putExtra("clip", text).putExtra("clip_at", at).putExtra("strict", intent.getBooleanExtra("strict", false)))
        finish()
        overridePendingTransition(0, 0)
    }
}
