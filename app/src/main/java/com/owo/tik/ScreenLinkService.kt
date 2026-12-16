package com.owo.tik

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Optional helper for the floating ball: watches the foreground app's window
 * text and remembers the most recent web link it sees, so the ball can grab
 * from the screen you are looking at instead of only the clipboard.
 * Nothing leaves the phone: the link is only kept in the "bubble" prefs,
 * and only while it is fresh (see [freshLink]).
 * The user turns this on themselves in Settings > Accessibility.
 */
class ScreenLinkService : AccessibilityService() {

    private var lastScanAt = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        e ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> Unit
            else -> return
        }
        val pkg = e.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg.contains("owo.tik")) return   // our own screen already has the link box
        val now = SystemClock.uptimeMillis()
        if (now - lastScanAt < 800) return                      // TikTok/IG fire these constantly while scrolling
        lastScanAt = now

        val sb = StringBuilder()
        e.text?.forEach { sb.append(it).append('\n') }
        try { collect(rootInActiveWindow, sb, intArrayOf(400)) } catch (_: Exception) {}
        val link = Tik.findLink(sb.toString()) ?: return
        getSharedPreferences("bubble", MODE_PRIVATE).edit()
            .putString("screen_link", link)
            .putString("screen_pkg", pkg)
            .putLong("screen_at", System.currentTimeMillis())
            .apply()
    }

    override fun onInterrupt() {}

    override fun onServiceConnected() { super.onServiceConnected(); live = this }
    override fun onDestroy() { if (live === this) live = null; super.onDestroy() }

    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    /** all on-screen nodes of the app windows (the share sheet can be a window of its own) */
    private fun roots(): List<AccessibilityNodeInfo> {
        val list = try { windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root } } catch (_: Exception) { emptyList() }
        return list.ifEmpty { listOfNotNull(rootInActiveWindow) }
    }

    private fun findAny(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        for (r in roots()) {
            val q = ArrayDeque<AccessibilityNodeInfo>(); q.add(r); var n = 0
            while (q.isNotEmpty() && n++ < 3000) {
                val x = q.removeFirst(); if (test(x)) return x
                for (i in 0 until x.childCount) x.getChild(i)?.let { q.add(it) }
            }
        }
        return null
    }

    private fun find(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val dm = resources.displayMetrics
        for (r in roots()) {
            val q = ArrayDeque<AccessibilityNodeInfo>(); q.add(r); var n = 0
            while (q.isNotEmpty() && n++ < 3000) {
                val x = q.removeFirst()
                if (x.isVisibleToUser && test(x)) {
                    val b = android.graphics.Rect(); x.getBoundsInScreen(b)
                    if (b.width() > 0 && b.height() > 0 && b.right > 0 && b.left < dm.widthPixels && b.top < dm.heightPixels && b.bottom > 0) return x
                }
                for (i in 0 until x.childCount) x.getChild(i)?.let { q.add(it) }
            }
        }
        return null
    }

    private fun press(x: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = x; var hops = 0
        while (c != null && !c.isClickable && hops++ < 4) c = c.parent
        if (c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        // some apps (Instagram) ignore the click command: touch the middle of that same button instead
        val b = android.graphics.Rect(); (c ?: x).getBoundsInScreen(b)
        val dm = resources.displayMetrics
        if (b.isEmpty || b.left < 0 || b.top < 0 || b.right > dm.widthPixels || b.bottom > dm.heightPixels) return false
        val path = android.graphics.Path().apply { moveTo(b.exactCenterX(), b.exactCenterY()) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }

    /**
     * The video app on screen: press its Share button, then exactly "Copy link", so the ball gets the
     * link of what you are watching. Only those two buttons are ever pressed; if "Copy link" doesn't
     * show up, the sheet is closed again and nothing else is touched.
     */
    private fun copyCurrent(done: (Boolean) -> Unit) {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        tried = pkg in AUTO_APPS
        if (pkg !in AUTO_APPS) { done(false); return }
        val share = find { n ->
            listOfNotNull(n.text, n.contentDescription).map { it.toString().trim() }
                .any { SHARE.containsMatchIn(it) && !it.contains("copy", true) }
        }
        if (share == null || !press(share)) { done(false); return }
        val t0 = SystemClock.uptimeMillis()
        var lastSpot: android.graphics.Rect? = null     // touch "Copy link" only once it has stopped sliding
        val isCopy = { n: AccessibilityNodeInfo -> listOfNotNull(n.text, n.contentDescription).any { COPY.matches(it.toString().trim()) } }
        fun look() {
            val copy = find(isCopy)
            val here = copy?.let { android.graphics.Rect().also { r -> it.getBoundsInScreen(r) } }
            val still = here != null && lastSpot != null &&
                Math.abs(here.centerX() - lastSpot!!.centerX()) < 24 && Math.abs(here.centerY() - lastSpot!!.centerY()) < 24
            lastSpot = here
            if (copy != null && still) {
                val ok = press(copy)
                // Instagram leaves its sheet open after copying: close it (only if that same sheet is still showing)
                if (ok && pkg in KEEPS_SHEET) ui.postDelayed({ if (find(isCopy) != null) performGlobalAction(GLOBAL_ACTION_BACK); done(true) }, 600)
                else if (ok) done(true)
                else done(false)
                return }
            // Instagram keeps "Copy link" further along a sideways row: bring it into view
            val off0 = findAny(isCopy)
            if (copy == null && off0 == null && SystemClock.uptimeMillis() - t0 > 1200) {      // row not built yet: slide the sheet's bottom row along
                val h = resources.displayMetrics.heightPixels
                findAny { n -> n.isScrollable && n.isVisibleToUser && android.graphics.Rect().also { n.getBoundsInScreen(it) }.let { b -> b.top > h * 0.6 && b.width() > b.height() * 2 } }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            off0?.let { off ->
                if (!off.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)) {
                    var p = off.parent; var hops = 0
                    while (p != null && !p.isScrollable && hops++ < 6) p = p.parent
                    p?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
            }
            if (SystemClock.uptimeMillis() - t0 > 6000) { performGlobalAction(GLOBAL_ACTION_BACK); done(false); return }
            ui.postDelayed({ look() }, 250)
        }
        ui.postDelayed({ look() }, 400)
    }

    private fun collect(node: AccessibilityNodeInfo?, sb: StringBuilder, budget: IntArray) {
        if (node == null || budget[0]-- <= 0 || sb.length > 8000) return
        node.text?.let { if (it.isNotBlank()) sb.append(it).append('\n') }
        node.contentDescription?.let { if (it.isNotBlank()) sb.append(it).append('\n') }
        for (i in 0 until node.childCount) {
            try { collect(node.getChild(i), sb, budget) } catch (_: Exception) {}
            if (sb.length > 8000) return
        }
    }

    companion object {
        @Volatile private var live: ScreenLinkService? = null
        /** the last autoCopy was in a video app (so an old clipboard link there is not what the user means) */
        @Volatile var tried = false
        // apps whose Share sheet has a plain "Copy link" button
        private val AUTO_APPS = setOf("com.google.android.youtube", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
            "com.instagram.android", "com.facebook.katana", "com.pinterest", "com.twitter.android", "com.snapchat.android")
        private val KEEPS_SHEET = setOf("com.instagram.android")
        private val SHARE = Regex("""^share\b""", RegexOption.IGNORE_CASE)
        private val COPY = Regex("""copy link|copy url|copy""", RegexOption.IGNORE_CASE)

        /** true if the ball can copy the link from the app on screen by itself */
        fun canAutoCopy() = live != null
        fun autoCopy(done: (Boolean) -> Unit) {
            val s = live ?: return done(false)
            s.ui.post { try { s.copyCurrent(done) } catch (_: Exception) { done(false) } }
        }

        /** Latest link seen on screen, or null if none / older than 10 minutes. */
        fun freshLink(c: Context): String? {
            val p = c.getSharedPreferences("bubble", MODE_PRIVATE)
            val at = p.getLong("screen_at", 0)
            if (at == 0L || System.currentTimeMillis() - at > 10 * 60 * 1000L) return null
            // a link seen in another app is not "this screen"
            val now = live?.rootInActiveWindow?.packageName?.toString()
            if (now != null && now != p.getString("screen_pkg", null)) return null
            return p.getString("screen_link", null)
        }

        fun isEnabled(c: Context): Boolean {
            val enabled = Settings.Secure.getString(c.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val mine = ComponentName(c, ScreenLinkService::class.java).flattenToString()
            // only THIS app's service (the test copy and the real app share the class name)
            val short = "${c.packageName}/.${ScreenLinkService::class.java.simpleName}"
            return enabled.split(':').any { it.equals(mine, true) || it.equals(short, true) }
        }
    }
}
