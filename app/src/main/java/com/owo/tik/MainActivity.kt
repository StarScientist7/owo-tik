package com.owo.tik

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var link: EditText
    private lateinit var net: TextView
    private lateinit var panel: TextView
    private lateinit var status: TextView
    private lateinit var actions: LinearLayout
    private lateinit var btnGo: Button
    private lateinit var btnLower: Button
    private lateinit var btnQueue: Button
    private lateinit var ver: TextView
    private lateinit var progBox: LinearLayout
    private lateinit var progTitle: TextView
    private lateinit var bar: HudProgress
    private lateinit var progInfo: TextView
    private lateinit var btnOpen: Button
    private lateinit var btnPaste: Button
    private val buttons = mutableListOf<View>()
    private var lastClip = ""

    // the current choice
    private var kind = ""; private var h = 1080; private var url = ""; private var title = ""; private var key = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(hgt: Int = -2, top: Int = 10) = LinearLayout.LayoutParams(-1, hgt).apply { topMargin = dp(top) }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Hud.load(this)
        window.statusBarColor = Hud.BG; window.navigationBarColor = Hud.BG
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Hud.BG))
        val frame = FrameLayout(this)
        frame.addView(LiveBg(this))
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(28), dp(22), dp(20)) }
        val titleTv = Hud.text(this, "◢ OWO//TIK", 32f, Hud.CYAN, glow = true, bold = true)
        root.addView(titleTv); Fx.neon(titleTv, Hud.CYAN)
        val sub = Hud.text(this, "VIDEO · AUDIO · PICTURE DOWNLOADER", 11f, Hud.DIM).apply { letterSpacing = 0.15f }
        root.addView(sub)
        val rule = View(this).apply { setBackgroundColor(Hud.a(Hud.CYAN, 0x88)); pivotX = 0f }
        root.addView(rule, lp(dp(1), 12))
        net = Hud.text(this, "", 12f, Hud.MAGENTA).apply { letterSpacing = 0.08f }
        root.addView(net, lp(top = 8))

        link = EditText(this).apply {
            hint = "paste TikTok / YouTube link"; setHintTextColor(Hud.DIM); setTextColor(Hud.TEXT)
            typeface = Hud.MONO; textSize = 14f; isSingleLine = true
            inputType = InputType.TYPE_TEXT_VARIATION_URI; imeOptions = EditorInfo.IME_ACTION_DONE
            background = Hud.panel(context); setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        btnPaste = Hud.button(this, "PASTE", Hud.Style.NEON).apply { textSize = 12f; setPadding(0, 0, 0, 0)
            setOnClickListener { pasteOrClear() } }
        link.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) { btnPaste.text = if (e.isNullOrBlank()) "PASTE" else "✕" }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        val linkRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = android.view.Gravity.CENTER_VERTICAL }
        linkRow.addView(link, LinearLayout.LayoutParams(0, dp(50), 1f))
        linkRow.addView(btnPaste, LinearLayout.LayoutParams(dp(74), dp(50)).apply { marginStart = dp(8) })
        root.addView(linkRow, lp(top = 12))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Hud.button(this, "[1] VIDEO · 1080p MP4", Hud.Style.NEON).apply {
            setOnClickListener { check("video", 1080) } }, lp(dp(54), 12))
        col.addView(Hud.button(this, "[2] AUDIO · MP3 + COVER", Hud.Style.NEON).apply {
            setOnClickListener { check("audio", 0) } }, lp(dp(54)))
        col.addView(Hud.button(this, "[3] PICTURE · FULL QUALITY", Hud.Style.NEON).apply {
            setOnClickListener { check("picture", 0) } }, lp(dp(54)))
        btnQueue = Hud.button(this, "[Q] QUEUE FOR FREE WI-FI", Hud.Style.ACCENT).apply {
            textSize = 14f; setOnClickListener { queueIt() } }
        col.addView(btnQueue, lp(dp(48)))

        panel = Hud.text(this, "", 14f).apply {
            background = Hud.panel(context); setPadding(dp(14), dp(12), dp(14), dp(12)); visibility = View.GONE
            setLineSpacing(0f, 1.25f) }
        col.addView(panel, lp(top = 14))
        actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; visibility = View.GONE }
        btnGo = Hud.button(this, "DOWNLOAD", Hud.Style.SOLID).apply { textSize = 14f; setOnClickListener { go() } }
        btnLower = Hud.button(this, "LOWER", Hud.Style.NEON).apply { textSize = 14f; setOnClickListener { lower() } }
        val btnNo = Hud.button(this, "NO", Hud.Style.ACCENT).apply { textSize = 14f; setOnClickListener { cancelChoice("Cancelled - nothing downloaded.") } }
        for ((v, w) in listOf(btnGo to 1.4f, btnLower to 1f, btnNo to 0.8f))
            actions.addView(v, LinearLayout.LayoutParams(0, dp(50), w).apply { marginEnd = dp(6) })
        col.addView(actions, lp(top = 10))

        // live download progress
        progBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = Hud.panel(context); setPadding(dp(14), dp(10), dp(14), dp(12)) }
        progTitle = Hud.text(this, "", 12f, Hud.TEXT).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END }
        bar = HudProgress(this)
        progInfo = Hud.text(this, "", 12f, Hud.CYAN).apply { setPadding(0, dp(6), 0, 0) }
        progBox.addView(progTitle)
        progBox.addView(bar, lp(dp(22), 8))
        progBox.addView(progInfo)
        btnOpen = Hud.button(this, "▶ OPEN", Hud.Style.SOLID).apply { textSize = 14f; visibility = View.GONE
            setOnClickListener { Bus.saved?.let { s -> try { startActivity(DownloadService.openIntent(s)) }
                catch (e: Exception) { say("⚠ no app on this phone can open ${s.mime}") } } } }
        progBox.addView(btnOpen, lp(dp(46), 10))
        col.addView(progBox, lp(top = 14))

        status = Hud.text(this, "", 13f, Hud.CYAN).apply { setPadding(0, dp(10), 0, 0) }
        col.addView(status)
        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        bottom.addView(Hud.button(this, "HISTORY", Hud.Style.NEON).apply { textSize = 13f; setOnClickListener { showHistory() } },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        bottom.addView(Hud.button(this, "THEME", Hud.Style.ACCENT).apply { textSize = 13f; setOnClickListener { pickTheme() } },
            LinearLayout.LayoutParams(0, dp(46), 0.8f).apply { marginEnd = dp(8) })
        bottom.addView(Hud.button(this, "UPDATE yt-dlp", Hud.Style.NEON).apply { textSize = 13f; setOnClickListener { updateYtdlp() } },
            LinearLayout.LayoutParams(0, dp(46), 1.2f))
        root.addView(bottom, lp(top = 8))
        ver = Hud.text(this, "yt-dlp: booting engine…", 10f, Hud.DIM).apply { setPadding(0, dp(6), 0, 0) }
        root.addView(ver)
        frame.addView(root)
        setContentView(frame)

        for (i in 0 until col.childCount) (col.getChildAt(i) as? android.widget.Button)?.let { buttons += it }
        for (i in 0 until actions.childCount) buttons += actions.getChildAt(i)
        for (i in 0 until bottom.childCount) buttons += bottom.getChildAt(i)
        buttons += btnPaste; buttons += btnOpen
        buttons.forEach { Fx.press(it)
            (it as? Button)?.let { bt -> val sp = (bt.textSize / resources.displayMetrics.scaledDensity).toInt()
                bt.setAutoSizeTextTypeUniformWithConfiguration(8, sp.coerceAtLeast(9), 1, android.util.TypedValue.COMPLEX_UNIT_SP) } }
        Fx.enter(titleTv, sub, net, linkRow, *(0 until 4).map { col.getChildAt(it) }.toTypedArray(), bottom, ver)
        rule.scaleX = 0f; rule.animate().scaleX(1f).setStartDelay(150).setDuration(700).start()

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        // first start unpacks python + yt-dlp (a few seconds)
        thread { val v = Tik.version(this); runOnUiThread { ver.text = "yt-dlp $v" } }
        takeShared(intent)
        if (Tik.queue(this).isNotEmpty()) QueueJob.schedule(this)   // safety net: re-arm the queue
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); takeShared(i) }

    /** TikTok/YouTube Share button -> link goes straight into the box */
    private fun takeShared(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        Tik.findLink(i.getStringExtra(Intent.EXTRA_TEXT))?.let { link.setText(it); lastClip = it; cancelChoice("📥 link received - pick 1, 2 or 3") }
    }

    override fun onResume() {
        super.onResume()
        refreshNet()
        Bus.listener = { s -> say(s); endProgress(s) }
        Bus.onProgress = { p, info, t -> progress(p, info, t) }
        if (Bus.active) progress(Bus.lastP, Bus.lastInfo, Bus.lastTitle)
        else if (Bus.last.isNotBlank()) { say(Bus.last); progBox.visibility = View.GONE }
    }

    override fun onPause() { Bus.listener = null; Bus.onProgress = null; super.onPause() }

    private fun endProgress(s: String) {
        if (progBox.visibility != View.VISIBLE || progTitle.text.startsWith("🔎")) return
        val ok = s.startsWith("✅")
        bar.color = if (ok) Hud.CYAN else Hud.MAGENTA; bar.set(if (ok) 100f else bar.let { Bus.lastP.coerceAtLeast(0f) })
        progInfo.text = if (ok) "100%  ·  DONE ✓" else "stopped"
        if (ok && Bus.saved != null) { Fx.show(btnOpen)
            if (android.os.Build.VERSION.SDK_INT >= 30) progBox.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM) }
        progBox.animate().alpha(0.4f).setDuration(120).withEndAction { progBox.animate().alpha(1f).setDuration(120).start() }.start()
        if (!ok) progBox.postDelayed({ if (!Bus.active) Fx.hide(progBox) }, 3500)   // success: stays, with ▶ OPEN
    }

    /** Android only lets apps read the clipboard while focused */
    override fun onWindowFocusChanged(f: Boolean) {
        super.onWindowFocusChanged(f)
        if (!f) return
        val cm = getSystemService(ClipboardManager::class.java)
        val c = Tik.findLink(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString())
        if (c != null && c != lastClip && link.text.isBlank()) { link.setText(c); say("📋 link from your clipboard") }
        if (c != null) lastClip = c
    }

    private fun say(s: String) = Fx.type(status, s)

    private fun progress(p: Float, info: String, title: String) {
        Fx.show(progBox); bar.color = Hud.CYAN; bar.set(p); btnOpen.visibility = View.GONE
        progTitle.text = "⬇ $title"
        progInfo.text = if (p < 0) "starting…" else "%.0f%%".format(p) + if (info.isNotBlank()) "  ·  $info" else ""
    }

    private fun pasteOrClear() {
        if (link.text.isNotBlank()) { link.setText(""); cancelChoice(""); return }
        val cm = getSystemService(ClipboardManager::class.java)
        val c = Tik.findLink(cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString())
        if (c != null) { link.setText(c); lastClip = c; say("📋 pasted - pick 1, 2 or 3") } else say("⚠ no link on the clipboard")
    }

    private fun pickTheme() {
        val cur = Hud.theme.id
        val items = Themes.all.map { t ->
            android.text.SpannableStringBuilder().apply {
                append("■", android.text.style.ForegroundColorSpan(t.main), 0)
                append("■ ", android.text.style.ForegroundColorSpan(t.accent), 0)
                append((if (t.id == cur) "▸ " else "") + t.name, android.text.style.ForegroundColorSpan(t.main), 0)
                append("\n   " + t.tag, android.text.style.ForegroundColorSpan(t.dim), 0)
            } as CharSequence
        }.toMutableList()
        val live = Themes.live(this)
        items += android.text.SpannableString(if (live) "◐ Background: LIVE  (tap for STILL - saves battery)" else "◑ Background: STILL  (tap for LIVE)")
        Hud.show(AlertDialog.Builder(this, R.style.Theme_OwoTik_Dialog).setTitle("THEME PACK")
            .setItems(items.toTypedArray()) { _, w ->
                if (w < Themes.all.size) Themes.set(this, Themes.all[w].id) else Themes.setLive(this, !live)
                recreate()
            })
    }

    private fun refreshNet() {
        val m = Tik.isMetered(this)
        net.text = if (m) "NET ▸ METERED ⚠ downloads cost data" else "NET ▸ UNMETERED ✓"
        net.setTextColor(if (m) Hud.MAGENTA else Hud.CYAN)
        btnQueue.visibility = if (m) View.VISIBLE else View.GONE
    }

    private fun currentLink(): String? {
        val u = Tik.findLink(link.text.toString())
        if (u == null) say("⚠ paste a link first")
        return u
    }

    private fun cancelChoice(msg: String) {
        kind = ""; Fx.hide(panel); Fx.hide(actions); say(msg)
    }

    private var recheck = false

    private fun check(k: String, height: Int, lowering: Boolean = false) {
        recheck = lowering
        val u = currentLink() ?: return
        refreshNet()
        kind = k; h = height; url = u; title = ""; key = ""
        actions.visibility = View.GONE; panel.visibility = View.GONE
        say("🔎 checking how much data this will use…")
        if (!Bus.active) { Fx.show(progBox); bar.color = Hud.MAGENTA; bar.set(-1f)
            progTitle.text = "🔎 scanning link"; progInfo.text = "asking the site what it would send…" }
        thread {
            if (k == "picture") {
                val p = Tik.pictureCheck(u)
                val host = u.substringAfter("://").substringBefore('/').removePrefix("www.")
                val txt = if (p.url != null) buildString {
                    if (p.upgraded) append("⬆ found a bigger original of this picture\n")
                    append("🖼  Picture (${p.ctype})\n")
                    append("📶 Data: ${p.bytes?.let { "≈ " + Tik.fmtSize(it) } ?: "unknown"}")
                } else "ℹ no full picture found in the post -\n   will get the largest cover picture instead\n📶 Data: small (one picture)"
                runOnUiThread { title = host; key = Tik.urlKey(u); show(txt) }
            } else {
                val p = Tik.probe(this, k, height, u)
                val txt = if (p == null) "⚠ couldn't check the size\n   (a download may still work)" else buildString {
                    append("🎞  ${p.title}\n")
                    if (p.dur > 0) append("⏱  Length: ${Tik.fmtTime(p.dur)}\n")
                    if (k == "video" && p.height != null) append("📺 Quality: ${p.height}p\n")
                    append("📶 Data: ${p.bytes?.let { "≈ " + Tik.fmtSize(it) } ?: "unknown (site doesn't say)"}")
                    if (k == "audio" && p.dur > 0) append("\n💾 MP3 on disk: ≈ ${Tik.fmtSize(p.dur * 245000L / 8)}")
                }
                runOnUiThread { title = p?.title ?: u; key = p?.key?.ifBlank { null } ?: Tik.urlKey(u); show(txt) }
            }
        }
    }

    private fun show(txt: String) {
        if (kind.isBlank()) return
        panel.text = txt; Fx.show(panel)
        if (!Bus.active) Fx.hide(progBox)
        btnLower.visibility = if (kind == "video") View.VISIBLE else View.GONE
        btnGo.text = if (kind == "video") "GET ≤${h}p" else "DOWNLOAD"
        say("")
        val before = Tik.already(this, kind, key)
        if (before != null && !recheck) {
            AlertDialog.Builder(this, R.style.Theme_OwoTik_Dialog)
                .setTitle("⚠ Already downloaded")
                .setMessage("You got this $kind on $before\n\nDownload it again anyway?")
                .setPositiveButton("AGAIN") { _, _ -> Fx.show(actions) }
                .setNegativeButton("SKIP") { _, _ -> cancelChoice("Skipped - no data used.") }
                .setOnCancelListener { cancelChoice("Skipped - no data used.") }.let { Hud.show(it) }
        } else Fx.show(actions)
    }

    private fun lower() {
        val next = when (h) { 1080 -> 720; 720 -> 480; 480 -> 360; else -> 1080 }
        check("video", next, lowering = true)
    }

    private fun go() {
        if (kind.isBlank()) return
        DownloadService.start(this, kind, h, url, title.ifBlank { url }, key)
        val k = kind
        cancelChoice("⬇ started - you can leave the app; it finishes in the notification\n› saving to ${Tik.folderFor(k)}")
        link.setText("")
    }

    private fun queueIt() {
        val u = currentLink() ?: return
        val names = arrayOf("[1] Video", "[2] Audio", "[3] Picture", "[a] Whichever works")
        val kinds = arrayOf("video", "audio", "picture", "auto")
        AlertDialog.Builder(this, R.style.Theme_OwoTik_Dialog).setTitle("Queue for unmetered Wi-Fi as…")
            .setItems(names) { _, w ->
                Tik.enqueue(this, kinds[w], u); QueueJob.schedule(this)
                link.setText("")
                cancelChoice("🕓 queued (${Tik.queue(this).size} waiting) - downloads by itself on unmetered Wi-Fi, no data used now")
            }.let { Hud.show(it) }
    }

    private fun showHistory() {
        val rows = Tik.history(this).takeLast(20).reversed()
        val q = Tik.queue(this)
        val msg = buildString {
            if (q.isNotEmpty()) { append("🕓 QUEUED (${q.size})\n"); q.forEach { append("  ${it.first}  ${it.second.take(50)}\n") }; append("\n") }
            if (rows.isEmpty()) append("No downloads recorded yet.")
            rows.forEach { append("${it[0]}  ${it[1].padEnd(7)} ${it[3].take(60)}\n") }
        }
        AlertDialog.Builder(this, R.style.Theme_OwoTik_Dialog).setTitle("LAST 20 DOWNLOADS")
            .setMessage(msg).setPositiveButton("OK", null).let { Hud.show(it) }
    }

    private fun updateYtdlp() {
        say(if (Tik.isMetered(this)) "🔄 updating yt-dlp (≈ 3 MB on metered data)…" else "🔄 updating yt-dlp…")
        thread {
            val r = try { Tik.update(this) } catch (e: Exception) { "FAILED: ${e.message}" }
            runOnUiThread { say("🔄 yt-dlp update: $r"); ver.text = "yt-dlp ${Tik.version(this)}" }
        }
    }
}
