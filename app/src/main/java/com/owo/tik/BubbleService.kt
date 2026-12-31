package com.owo.tik

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * Foreground service keeping the TIK floating ball alive across all apps.
 * The ball is TIK's vinyl record (same disc as the launcher icon / Audio card):
 * disc + grooves + red OWO label. It gently bobs via a view animator, so
 * drawing it costs nothing while it sits still — no per-frame redraws.
 * Tap the ball -> Video / Audio / Picture. The link comes first from the
 * clipboard.
 */
class BubbleService : Service() {

    private var wm: WindowManager? = null
    private var handle: TikBall? = null
    private var menu: View? = null
    private var hlp: WindowManager.LayoutParams? = null
    private var bin: Bin? = null
    private var expanded = false

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("bubble", Context.MODE_PRIVATE)
        fun wanted(c: Context) = prefs(c).getBoolean("enabled", false)
        fun allowed(c: Context) = Settings.canDrawOverlays(c)
        fun setWanted(c: Context, on: Boolean) {
            prefs(c).edit().putBoolean("enabled", on).apply()
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.getStringExtra("cmd")) {
            "stop" -> { stopBubble(); stopSelf(); return START_NOT_STICKY }
            "menu" -> { if (handle != null && !expanded) showMenu(i.getStringExtra("clip"), i.getLongExtra("clip_at", 0L), i.getBooleanExtra("strict", false)) }
            "start", null -> {
                if (!wanted(this)) { stopSelf(); return START_NOT_STICKY }
                try { startBubble() } catch (_: IllegalStateException) { stopBubble(); stopSelf(); return START_NOT_STICKY }   // Android 12+ restarted us in the background and won't allow it
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopBubble()
        super.onDestroy()
    }

    private fun startBubble() {
        if (!wanted(this) || handle != null) return
        Pal.load(this)
        Fonts.load(this)
        val nm = getSystemService(NotificationManager::class.java) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("bubble", "TIK bubble", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "bubble")
            .setSmallIcon(R.drawable.ic_stat_tik)
            .setContentTitle("OWO TIK floating ball")
            .setContentText("Tap to grab from any app")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        startForeground(200, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        try {
            wm = getSystemService(WindowManager::class.java)
            val h = TikBall(this)
            val sz = dpi(46)
            val dm = resources.displayMetrics
            val maxX = (dm.widthPixels - sz - dpi(8)).coerceAtLeast(0)
            val p = prefs(this)
            val lp = WindowManager.LayoutParams(
                sz, sz, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.END or Gravity.TOP
                x = p.getInt("x", dpi(8)).coerceIn(0, maxX)
                y = p.getInt("y", (dm.heightPixels * 0.35f).toInt()).coerceIn(0, (dm.heightPixels - sz).coerceAtLeast(0))
            }
            wm?.addView(h, lp)
            handle = h
            hlp = lp
        } catch (e: Exception) {}
    }

    private fun stopBubble() {
        closeMenu()
        hideBin()
        handle?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        handle = null
        hlp = null
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun closeMenu() {
        menu?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        menu = null
        expanded = false
    }

    private var menuClosedAt = 0L

    private fun toggleMenu() {
        if (expanded) { closeMenu(); return }
        // the tap on the ball that just closed the menu (outside touch) must not reopen it
        if (android.os.SystemClock.uptimeMillis() - menuClosedAt < 500) return
        grab(0L)
    }

    private fun grab(after: Long, strict: Boolean = false) {
        // the clipboard opens only to the app in focus: a blink of TIK reads it, then the menu opens
        try {
            startActivity(Intent(this, GrabActivity::class.java).putExtra("after", after).putExtra("strict", strict)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (_: Exception) { showMenu(null, 0L, false) }
    }

    private fun showMenu(clipText: String?, clipAt: Long, strict: Boolean) {
        if (expanded) return

        Pal.load(this)
        Fonts.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dpi(12), dpi(14), dpi(12), dpi(14))
            background = shape(Pal.card, dp(24f), if (Pal.dark) dpi(1) else 0, Pal.line)
            elevation = dp(16f)
        }

        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dpi(8))
        }
        head.addView(TextView(this).apply {
            text = "●"
            textSize = 14f
            setTextColor(Pal.red)
            setPadding(0, 0, dpi(6), 0)
        })
        head.addView(TextView(this).apply {
            text = "OWO TIK"
            textSize = 15f
            setTextColor(Pal.ink)
            typeface = Fonts.bold
            letterSpacing = -0.02f
        })
        root.addView(head, lin(WRAP, WRAP))

        // link: from the clipboard
        // couldn't copy this app's video: an old link from earlier is not what the user means
        val copied = Tik.findLink(clipText)?.takeUnless { Spread.ours(it) }?.takeUnless { strict && System.currentTimeMillis() - clipAt > 30_000L }
        val link = copied
        val hasLink = link != null
        var grown: () -> Unit = {}                                        // the menu got taller or shorter: keep all of it on screen
        val src = ""
        var first = true

        fun option(iconStr: String, labelStr: String, subStr: String, kindStr: String, colorVal: Int) {
            val cell = LinearLayout(this@BubbleService).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpi(14), dpi(11), dpi(14), dpi(11))
                isClickable = hasLink
                alpha = if (hasLink) 1f else 0.45f
                background = ripple(shape(0, dp(16f)), dp(16f))
                setOnClickListener {
                    closeMenu()
                    if (hasLink && link != null) {
                        Sound.play("paste")
                        startDownload(kindStr, link)
                    } else {
                        Toast.makeText(this@BubbleService, "Copy a link from TikTok/YouTube first!", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val iconBox = TextView(this@BubbleService).apply {
                text = iconStr
                textSize = 18f
                setTextColor(colorVal)
                typeface = Fonts.bold
                gravity = Gravity.CENTER
                background = shape(alpha(colorVal, 0.12f), dp(12f))
                layoutParams = LinearLayout.LayoutParams(dpi(36), dpi(36))
            }

            val textBox = LinearLayout(this@BubbleService).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dpi(12), 0, 0, 0)
            }
            textBox.addView(TextView(this@BubbleService).apply {
                text = labelStr
                textSize = 14.5f
                setTextColor(Pal.ink)
                typeface = Fonts.medium
            })
            textBox.addView(TextView(this@BubbleService).apply {
                text = if (hasLink) src + subStr else "no link found — copy one first"
                textSize = 11.5f
                setTextColor(if (hasLink) Pal.muted else Pal.red)
            })

            cell.addView(iconBox)
            cell.addView(textBox, lin(0, WRAP, 1f))
            root.addView(cell, lin(MATCH, WRAP).apply { if (!first) topMargin = dpi(4) })
            if (kindStr == "video" && hasLink) {
                // QUALITY: a drop-down on the Video row; the row itself still grabs the best one
                val list = LinearLayout(this@BubbleService).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
                    background = shape(alpha(Pal.ink, 0.06f), dp(14f)); setPadding(dpi(4), dpi(4), dpi(4), dpi(4)) }
                for ((name, height) in listOf("1080p" to 1080, "720p" to 720, "480p" to 480, "360p  ·  least data" to 360))
                    list.addView(label(name, 14f, Pal.ink, Fonts.medium).apply { setPadding(dpi(54), dpi(10), dpi(12), dpi(10)); background = ripple(null, dp(12f))
                        contentDescription = "Video in $name"
                        setOnClickListener { closeMenu(); Sound.play("paste"); startDownload("video", link!!, height) } }, lin(MATCH, WRAP))
                val chip = label("Best ▾", 12.5f, Pal.red, Fonts.bold).apply { gravity = Gravity.CENTER; setPadding(dpi(11), dpi(8), dpi(11), dpi(8))
                    contentDescription = "Choose the quality"
                    background = ripple(shape(alpha(Pal.red, 0.12f), dp(14f)), dp(14f)) }
                chip.setOnClickListener { val open = list.visibility != View.VISIBLE
                    list.visibility = if (open) View.VISIBLE else View.GONE; chip.text = if (open) "Best ▴" else "Best ▾"; grown() }
                cell.addView(chip, lin(WRAP, WRAP))
                root.addView(list, lin(MATCH, WRAP).apply { topMargin = dpi(2) })
            }
            first = false
        }

        option("▶", "Video", "Best MP4", "video", Pal.red)
        option("♪", "Audio", "MP3 + cover art", "audio", Pal.gold)
        option("📸", "Picture", "Full resolution", "picture", Pal.blue)

        // menu opens beside the ball, kept fully on screen
        val dm = resources.displayMetrics
        val onRight = (hlp?.x ?: dpi(8)) * 2 <= dm.widthPixels
        val lp = WindowManager.LayoutParams(
            dpi(240), WRAP, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = (if (onRight) Gravity.END else Gravity.START) or Gravity.TOP
            // sit NEXT to the ball, never on top of it
            val ballX = hlp?.x ?: dpi(8)
            val ballW = handle?.width?.takeIf { it > 0 } ?: dpi(46)
            x = if (onRight) ballX + ballW + dpi(8) else dm.widthPixels - ballX + dpi(8)
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            y = ((hlp?.y ?: 0) + dpi(8)).coerceIn(dpi(8), (dm.heightPixels - dpi(240)).coerceAtLeast(dpi(8)))
            windowAnimations = android.R.style.Animation_Toast
        }

        try {
            // tap anywhere outside the menu closes it
            root.setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) { closeMenu(); menuClosedAt = android.os.SystemClock.uptimeMillis() }
                false
            }
            wm?.addView(root, lp)
            grown = { root.measure(View.MeasureSpec.makeMeasureSpec(dpi(240), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                val was = lp.y; lp.y = lp.y.coerceAtMost((dm.heightPixels - root.measuredHeight - dpi(8)).coerceAtLeast(dpi(8)))
                if (lp.y != was) try { wm?.updateViewLayout(root, lp) } catch (_: Exception) {} }
            grown()
            menu = root
            expanded = true
            root.translationX = dp(if (onRight) 30f else -30f)
            root.alpha = 0f
            root.animate().translationX(0f).alpha(1f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        } catch (_: Exception) {}
    }

    private fun startDownload(kind: String, url: String, quality: Int = Tik.BEST) {
        val height = if (kind == "video") quality else 0
        if (kind == "video") Tik.forget(this, url, kind)                  // an earlier look may have picked another size
        val key = Tik.urlKey(url)
        val title = url
        Bus.kind = kind
        Bus.thumb = null
        DownloadService.start(this, kind, height, url, title, key)
        Toast.makeText(this, "Grabbing $kind…", Toast.LENGTH_SHORT).show()
    }

    /** hold the ball: this X rises at the bottom. Let go on it = the ball is switched off */
    private fun showBin() {
        if (bin != null) return
        val b = Bin(this); val s = dpi(96)
        val lp = WindowManager.LayoutParams(s, s, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)      // NOT_TOUCHABLE would make Android 12+ draw it see-through
            .apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dpi(28) }
        try { wm?.addView(b, lp); bin = b } catch (_: Exception) {}
    }
    private fun hideBin() { bin?.let { try { wm?.removeView(it) } catch (_: Exception) {} }; bin = null }
    private fun switchOff() {
        setWanted(this, false)
        stopBubble()
        Toast.makeText(this, "Ball's off duty. Want it back? Open TIK › ⓘ › Bubble.", Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private class Bin(private val c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private var grow = 0f          // 0 waiting, 1 the ball is on it
        private var anim: ValueAnimator? = null
        var hot = false
            set(v) {
                if (field == v) return
                field = v; anim?.cancel()
                anim = ValueAnimator.ofFloat(grow, if (v) 1f else 0f).apply { duration = 140; addUpdateListener { grow = it.animatedValue as Float; invalidate() }; start() }
            }
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            alpha = 0f; translationY = c.dp(24f)
            animate().alpha(1f).translationY(0f).setDuration(170).setInterpolator(DecelerateInterpolator()).start()
        }
        override fun onDraw(cv: Canvas) {
            val x = width / 2f; val y = height / 2f; val r = c.dp(27f + 11f * grow)
            val hole = c.dp(22f) * grow       // the ball lies under this window: a ring lets it show
            p.style = Paint.Style.STROKE; p.strokeWidth = r - hole; p.color = if (hot) Pal.red else 0xF2161616.toInt(); cv.drawCircle(x, y, (r + hole) / 2, p)
            p.color = Color.WHITE; p.strokeWidth = c.dp(1.5f); cv.drawCircle(x, y, r, p)
            if (grow < 1f) { p.strokeWidth = c.dp(3f); p.alpha = ((1f - grow) * 255).toInt(); val k = c.dp(8f); cv.drawLine(x - k, y - k, x + k, y + k, p); cv.drawLine(x - k, y + k, x + k, y - k, p) }
        }
    }

    private inner class TikBall(private val c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slop = ViewConfiguration.get(c).scaledTouchSlop
        // own short hold: the phone-wide long-press delay can be 1.5 s (accessibility), too slow for a ball
        private val longMs = 400L
        private var x0 = 0f
        private var y0 = 0f
        private var moving = false
        private var dragging = false
        private var lpX0 = 0
        private var lpY0 = 0
        private var bob: ValueAnimator? = null
        private val at0 = IntArray(2)      // where the ball was on the screen when the hold began
        private val binAt = IntArray(2)

        private val longPress = Runnable {
            dragging = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            stopBob()
            getLocationOnScreen(at0)
            if (expanded) closeMenu()
            showBin()
            invalidate()
        }

        private fun startBob() {
            if (bob?.isRunning == true) return
            // three little bobs, then it rests. It used to bob forever: 60 pictures a second, half a processor core, all day long
            bob = ValueAnimator.ofFloat(0f, -c.dp(2f), 0f, c.dp(2f), 0f).apply {
                duration = 3200
                repeatCount = 2
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { translationY = it.animatedValue as Float }
                start()
            }
        }

        private fun stopBob() {
            bob?.cancel()
            bob = null
            translationY = 0f
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            startBob()
        }

        override fun onDetachedFromWindow() {
            stopBob()
            super.onDetachedFromWindow()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val sz = c.dpi(46)
            setMeasuredDimension(sz, sz)
        }

        /** The true TIK record: disc + grooves + red OWO label + spindle hole (like Art.vinyl). */
        override fun onDraw(cv: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = c.dp(20f)

            if (dragging) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = c.dp(2f)
                p.color = alpha(Pal.red, 0.85f)
                cv.drawCircle(cx, cy, r * 1.16f, p)
                p.style = Paint.Style.FILL
            }

            // exact launcher-icon colours (ic_launcher_fg.xml), same in light and dark theme
            val ICON_DISC = 0xFF161616.toInt(); val ICON_GROOVE = 0xFF3A3A3A.toInt()
            val ICON_RED = 0xFFFF4A2B.toInt(); val ICON_CREAM = 0xFFF3F1EC.toInt()

            // cream rim = the icon's white tile, keeps the black disc visible on dark wallpapers
            p.setShadowLayer(c.dp(4f), 0f, c.dp(2f), 0x55000000)
            p.color = ICON_CREAM
            cv.drawCircle(cx, cy, r, p)
            p.clearShadowLayer()
            val dr = r - c.dp(1.8f)
            p.color = ICON_DISC
            cv.drawCircle(cx, cy, dr, p)

            // grooves
            p.style = Paint.Style.STROKE
            p.strokeWidth = c.dp(0.8f)
            p.color = ICON_GROOVE
            var gr = dr * 0.92f
            while (gr > dr * 0.48f) { cv.drawCircle(cx, cy, gr, p); gr -= dr * 0.13f }
            // light reflection, top-left (icon: #40FFFFFF)
            p.strokeWidth = c.dp(2f)
            p.color = 0x40FFFFFF
            p.strokeCap = Paint.Cap.ROUND
            cv.drawArc(RectF(cx - dr * 0.83f, cy - dr * 0.83f, cx + dr * 0.83f, cy + dr * 0.83f), -150f, 45f, false, p)
            p.style = Paint.Style.FILL

            // red label with OWO, cream spindle hole in the middle
            val lr = dr * 0.42f
            p.color = ICON_RED
            cv.drawCircle(cx, cy, lr, p)
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            p.typeface = Fonts.bold
            p.textSize = lr * 0.46f
            cv.drawText("OWO", cx, cy - lr * 0.30f, p)
            p.color = ICON_CREAM
            cv.drawCircle(cx, cy, c.dp(1.4f), p)
        }

        private fun snapToEdge() {
            val lp = this@BubbleService.hlp ?: return
            val dm = resources.displayMetrics
            val maxX = (dm.widthPixels - width - c.dpi(8)).coerceAtLeast(0)
            val target = if (lp.x * 2 <= maxX) c.dpi(8) else maxX - c.dpi(8)
            c.getSharedPreferences("bubble", Context.MODE_PRIVATE).edit()
                .putInt("x", target).putInt("y", lp.y).apply()
            if (lp.x == target) return
            ValueAnimator.ofInt(lp.x, target).apply {
                duration = 180
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    lp.x = it.animatedValue as Int
                    try { this@BubbleService.wm?.updateViewLayout(this@TikBall, lp) } catch (_: Exception) {}
                }
                start()
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val lp = this@BubbleService.hlp ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY
                    moving = false; dragging = false
                    lpX0 = lp.x; lpY0 = lp.y
                    postDelayed(longPress, longMs)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (!moving && (abs(dx) > slop || abs(dy) > slop)) {
                        moving = true
                        if (!dragging) removeCallbacks(longPress)
                    }
                    if (dragging) {
                        if (expanded) closeMenu()
                        val dm = resources.displayMetrics
                        val maxX = (dm.widthPixels - width - c.dpi(6)).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - height).coerceAtLeast(0)
                        // gravity END: x is distance from the right edge, so finger-right shrinks x
                        lp.x = (lpX0 - dx.toInt()).coerceIn(0, maxX)
                        lp.y = (lpY0 + dy.toInt()).coerceIn(0, maxY)
                        bin?.let { b ->
                            b.getLocationOnScreen(binAt)
                            val bx = binAt[0] + b.width / 2; val by = binAt[1] + b.height / 2 - b.translationY.toInt()
                            val near = b.width > 0 && kotlin.math.hypot(e.rawX - bx, e.rawY - by) < c.dp(60f)
                            if (near != b.hot) { b.hot = near; if (near) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
                            if (near) { lp.x = lpX0 - (bx - width / 2 - at0[0]); lp.y = lpY0 + (by - height / 2 - at0[1]) }   // the X pulls the ball in
                        }
                        try { this@BubbleService.wm?.updateViewLayout(this, lp) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (dragging) {
                        dragging = false
                        if (bin?.hot == true && e.actionMasked == MotionEvent.ACTION_UP) { switchOff(); return true }
                        hideBin()
                        snapToEdge()
                        startBob()
                        invalidate()
                        return true
                    }
                    if (e.actionMasked == MotionEvent.ACTION_CANCEL) return true
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
                    if (!moving || dist < c.dp(12f)) toggleMenu()
                }
            }
            return true
        }
    }
}

object BubbleCmd {
    fun start(c: Context) {
        if (!BubbleService.wanted(c)) return
        val i = Intent(c, BubbleService::class.java).putExtra("cmd", "start")
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
    }
    fun stop(c: Context) {
        c.stopService(Intent(c, BubbleService::class.java))
    }
}
