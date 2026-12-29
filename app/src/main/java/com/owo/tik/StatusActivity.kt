package com.owo.tik

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * STATUS SAVER: the WhatsApp Statuses the person has already watched sit in a hidden folder on the phone.
 * Android 11+ only lets an app in there if the person picks that folder once (the system's own folder picker).
 * Saving copies them into TIK's usual folders (videos get OWO's mark, same rule as every TIK video). No data used.
 */
class StatusActivity : Activity() {
    data class App(val name: String, val pkg: String, val path: String)
    private val apps = listOf(
        App("WhatsApp", "com.whatsapp", "Android/media/com.whatsapp/WhatsApp/Media/.Statuses"),
        App("WhatsApp Business", "com.whatsapp.w4b", "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses"),
    )
    data class Item(val uri: Uri, val name: String, val video: Boolean, val time: Long, val pkg: String = "com.whatsapp")

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    private val thumbs = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, b: Bitmap) = b.byteCount }
    private lateinit var body: LinearLayout
    private lateinit var saveBtn: TextView
    private val picked = LinkedHashSet<Item>()
    private var items = listOf<Item>()        // what the open tab shows
    private var all = listOf<Item>()          // every status found
    private var saving = false
    /** three tabs: 0 Pics, 1 Vids, 2 Saved (what TIK already kept: still there after WhatsApp deletes the status) */
    private var tab = 0
    private lateinit var tabs: LinearLayout
    private lateinit var content: LinearLayout
    private var grid: GridLayout? = null

    private fun prefs() = getSharedPreferences("status", MODE_PRIVATE)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Pal.load(this); Fonts.load(this); studioWindow()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.bg) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(10), dpi(8), dpi(16), dpi(4)) }
        bar.addView(label("✕", 22f, Pal.ink, Fonts.bold).apply {
            gravity = Gravity.CENTER; setPadding(dpi(12), dpi(6), dpi(12), dpi(6)); contentDescription = "Close"; setOnClickListener { finish() }
        })
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(label("Status saver", 20f, Pal.ink, Fonts.bold))
        head.addView(hand("statuses vanish in 24 h. TIK's copy doesn't.", 15f, Pal.muted))
        bar.addView(head, lin(0, WRAP, 1f))
        root.addView(bar)
        tabs = LinearLayout(this).apply { setPadding(dpi(4), dpi(4), dpi(4), dpi(4)); background = shape(Pal.card, dp(22f)); visibility = View.GONE }
        root.addView(tabs, lin(MATCH, WRAP).apply { setMargins(dpi(16), dpi(8), dpi(16), dpi(2)) })

        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(16), dpi(8), dpi(16), dpi(16)) }
        root.addView(ScrollView(this).apply { addView(body) }, lin(MATCH, 0, 1f))

        saveBtn = btn("Save", Btn.RED) { savePicked() }.apply { visibility = View.GONE }
        root.addView(saveBtn, lin(MATCH, WRAP).apply { setMargins(dpi(16), dpi(6), dpi(16), dpi(12)) })

        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins
        }
        setContentView(root)
        show()
    }

    // ---------- the folder grant ----------
    private fun granted(a: App): Uri? = contentResolver.persistedUriPermissions
        .firstOrNull { it.isReadPermission && Uri.decode(it.uri.toString()).endsWith(a.path) }?.uri

    private fun ask(a: App) {
        val start = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + a.path)
        @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, start)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 90 + apps.indexOf(a))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        val a = apps.getOrNull(req - 90) ?: return
        val u = data?.data
        if (res != RESULT_OK || u == null) return
        if (!Uri.decode(u.toString()).endsWith(a.path)) {
            show(wrong = "That wasn't the Statuses folder. Tap Allow again, and on the next screen just tap \"Use this folder\" at the bottom.")
            return
        }
        try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        Sound.play("paste"); show()
    }

    private fun installed(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    // ---------- screens ----------
    private fun show(wrong: String? = null) {
        body.removeAllViews(); picked.clear(); bindSave()
        val have = apps.filter { installed(it.pkg) }.ifEmpty { apps.take(1) }
        val open = have.mapNotNull { a -> granted(a)?.let { a to it } }
        have.filter { granted(it) == null }.forEach { a -> body.addView(allowCard(a, wrong), lin(MATCH, WRAP).apply { bottomMargin = dpi(12) }) }
        tabs.visibility = if (open.isEmpty()) View.GONE else View.VISIBLE
        if (open.isEmpty()) return
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(content, lin(MATCH, WRAP))
        content.addView(hand("loading…", 18f, Pal.muted).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(20) })
        pool.execute {
            val all = open.flatMap { (a, tree) -> list(tree, a.pkg) }.sortedByDescending { it.time }
            main.post { if (!isFinishing) { this.all = all; render() } }
        }
    }

    private fun allowCard(a: App, wrong: String?) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; card(this, 18)
        addView(hand(if (a.pkg == "com.whatsapp") "one tap to let TIK see them 👀" else "WhatsApp Business too?", 22f, Pal.ink))
        addView(label("Android keeps ${a.name}'s statuses in a hidden folder. Tap Allow, then \"Use this folder\" at the bottom of the next screen. " +
            "TIK only reads it, once, and nothing leaves your phone.", 14f, alpha(Pal.ink, 0.8f)).apply { setLineSpacing(0f, 1.25f) },
            lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        if (wrong != null) addView(label(wrong, 13.5f, Pal.red, Fonts.medium).apply { setLineSpacing(0f, 1.2f) }, lin(MATCH, WRAP).apply { topMargin = dpi(8) })
        addView(btn("Allow ${a.name}", Btn.RED) { ask(a) }, lin(MATCH, WRAP).apply { topMargin = dpi(14) })
    }

    private fun list(tree: Uri, pkg: String): List<Item> = try {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Item>()
        contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val ext = name.substringAfterLast('.', "").lowercase()
                val video = ext in setOf("mp4", "3gp", "mkv", "webm")
                if (!video && ext !in setOf("jpg", "jpeg", "png", "webp")) continue
                out += Item(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, video, c.getLong(2), pkg)
            }
        }
        out
    } catch (_: Exception) { emptyList() }

    private fun savedRows() = Tik.history(this).asReversed().filter { it.getOrNull(2)?.startsWith("status:") == true }
        .mapNotNull { r -> Tik.savedUri(this, r)?.takeIf { it.isNotEmpty() }?.let { r to Uri.parse(it) } }

    private fun bindTabs() {
        tabs.removeAllViews()
        val n = listOf(all.count { !it.video }, all.count { it.video }, savedRows().size)
        listOf("Pics", "Vids", "Saved").forEachIndexed { i, t ->
            val on = i == tab
            tabs.addView(label("$t  ${n[i]}", 14.5f, if (on) Pal.onInk else Pal.muted, if (on) Fonts.bold else Fonts.medium).apply {
                gravity = Gravity.CENTER; setPadding(0, dpi(9), 0, dpi(9))
                background = if (on) shape(Pal.ink, dp(18f)) else null
                setOnClickListener { if (tab != i && !saving) { tab = i; picked.clear(); bindSave(); Sound.play("paste", 0.4f); render() } }
            }, lin(0, WRAP, 1f))
        }
    }

    private fun render() {
        bindTabs(); content.removeAllViews(); grid = null
        if (tab == 2) { savedGrid(); return }
        val all = this.all.filter { it.video == (tab == 1) }
        items = all
        if (all.isEmpty()) {
            content.addView(hand(if (tab == 1) "no status videos yet 🙈" else "no status pics yet 🙈", 24f, Pal.ink).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(30) })
            content.addView(label("Watch a few in WhatsApp first, then come back. They show up here by themselves.", 14f, Pal.muted).apply { gravity = Gravity.CENTER },
                lin(MATCH, WRAP).apply { topMargin = dpi(6) })
            return
        }
        val done = prefs().getStringSet("saved", emptySet())!!
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(caps("${all.size} you've watched · tap to look, ◯ to pick"), lin(0, WRAP, 1f))
        top.addView(label("Pick all", 14f, Pal.red, Fonts.medium).apply {
            setPadding(dpi(8), dpi(6), 0, dpi(6))
            setOnClickListener { if (picked.size == items.size) picked.clear() else picked.addAll(items); refreshTicks(); bindSave() }
        })
        content.addView(top, lin(MATCH, WRAP).apply { bottomMargin = dpi(8) })
        val cols = 3
        val g = GridLayout(this).apply { columnCount = cols }
        val cell = (resources.displayMetrics.widthPixels - dpi(32) - dpi(6) * (cols - 1)) / cols
        all.forEachIndexed { i, it ->
            val f = FrameLayout(this).apply { tag = it; background = shape(Pal.card, dp(14f)); clipToOutline = true }
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            f.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            if (it.video) f.addView(label("▶", 14f, android.graphics.Color.WHITE, Fonts.bold).apply {
                setShadowLayer(6f, 0f, 0f, android.graphics.Color.BLACK); setPadding(dpi(8), dpi(6), dpi(8), dpi(6))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START))
            if (it.name in done) f.addView(label("saved", 11f, android.graphics.Color.WHITE, Fonts.bold).apply {
                background = shape(alpha(android.graphics.Color.BLACK, 0.55f), dp(8f)); setPadding(dpi(6), dpi(2), dpi(6), dpi(2))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dpi(6), dpi(6), 0, 0) })
            val toggle = { if (!saving) { if (!picked.remove(it)) picked += it; refreshTicks(); bindSave() } }
            f.addView(label("", 15f, android.graphics.Color.WHITE, Fonts.bold).apply { gravity = Gravity.CENTER; tag = "tick" },
                FrameLayout.LayoutParams(dpi(28), dpi(28), Gravity.TOP or Gravity.END).apply { setMargins(0, dpi(6), dpi(6), 0) })
            // a bigger invisible pad over the tick circle: easy to hit with a thumb
            f.addView(View(this).apply { setOnClickListener { toggle() }; contentDescription = "Pick" },
                FrameLayout.LayoutParams(dpi(48), dpi(48), Gravity.TOP or Gravity.END))
            // tap = look at it first (STAR: preview before saving). While picking, taps keep picking, like the gallery
            f.setOnClickListener { _ -> if (saving) return@setOnClickListener; if (picked.isNotEmpty()) toggle() else preview(it) }
            g.addView(f, GridLayout.LayoutParams().apply {
                width = cell; height = (cell * 1.5f).toInt()
                setMargins(if (i % cols == 0) 0 else dpi(6), if (i < cols) 0 else dpi(6), 0, 0)
            })
            thumb(it, img, cell)
        }
        content.addView(g); grid = g
        refreshTicks()
    }

    /** SAVED tab: TIK's own copies (tap = open in the gallery / player) */
    private fun savedGrid() {
        val rows = savedRows()
        if (rows.isEmpty()) {
            content.addView(hand("nothing saved yet", 24f, Pal.ink).apply { gravity = Gravity.CENTER }, lin(MATCH, WRAP).apply { topMargin = dpi(30) })
            content.addView(label("Pick a status in Pics or Vids and save it. It stays here even after it vanishes from WhatsApp.", 14f, Pal.muted).apply { gravity = Gravity.CENTER },
                lin(MATCH, WRAP).apply { topMargin = dpi(6) })
            return
        }
        content.addView(caps("${rows.size} kept by TIK · tap to open"), lin(MATCH, WRAP).apply { bottomMargin = dpi(8) })
        val cols = 3
        val g = GridLayout(this).apply { columnCount = cols }
        val cell = (resources.displayMetrics.widthPixels - dpi(32) - dpi(6) * (cols - 1)) / cols
        rows.forEachIndexed { i, (r, uri) ->
            val video = r[1] == "video"
            val f = FrameLayout(this).apply { background = shape(Pal.card, dp(14f)); clipToOutline = true }
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            f.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            if (video) f.addView(label("▶", 14f, android.graphics.Color.WHITE, Fonts.bold).apply {
                setShadowLayer(6f, 0f, 0f, android.graphics.Color.BLACK); setPadding(dpi(8), dpi(6), dpi(8), dpi(6))
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.START))
            f.setOnClickListener { showPreview(uri, video, null) { uri } }
            g.addView(f, GridLayout.LayoutParams().apply {
                width = cell; height = (cell * 1.5f).toInt()
                setMargins(if (i % cols == 0) 0 else dpi(6), if (i < cols) 0 else dpi(6), 0, 0)
            })
            val key = "kept:$uri"
            thumbs.get(key)?.let { img.setImageBitmap(it) } ?: pool.execute {
                val b = try { contentResolver.loadThumbnail(uri, android.util.Size(cell, (cell * 1.5f).toInt()), null) } catch (_: Throwable) { null } ?: return@execute
                thumbs.put(key, b); main.post { if (!isFinishing) img.setImageBitmap(b) }
            }
        }
        content.addView(g)
    }

    private fun refreshTicks() {
        val g = grid ?: return
        for (i in 0 until g.childCount) {
            val f = g.getChildAt(i) as FrameLayout; val it = f.tag as Item; val on = it in picked
            (f.findViewWithTag<TextView>("tick")).apply {
                text = if (on) "✓" else ""
                background = if (on) shape(Pal.red, dp(14f)) else shape(alpha(android.graphics.Color.BLACK, 0.25f), dp(14f), dpi(2), android.graphics.Color.WHITE)
            }
            f.foreground = if (on) shape(0, dp(14f), dpi(3), Pal.red) else null
        }
    }

    private fun bindSave() {
        saveBtn.visibility = if (picked.isEmpty() || saving) View.GONE else View.VISIBLE
        saveBtn.text = if (picked.size == 1) "Save it" else "Save ${picked.size}"
    }

    private fun thumb(it: Item, into: ImageView, px: Int) {
        thumbs.get(it.name)?.let { b -> into.setImageBitmap(b); return }
        pool.execute {
            val b = try {
                if (it.video) MediaMetadataRetriever().run {
                    setDataSource(this@StatusActivity, it.uri)
                    val f = getScaledFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, px, px * 2); release(); f
                } else {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(it.uri)?.use { s -> BitmapFactory.decodeStream(s, null, o) }
                    var k = 1; while (o.outWidth / (k * 2) >= px) k *= 2
                    contentResolver.openInputStream(it.uri)?.use { s -> BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply { inSampleSize = k }) }
                }
            } catch (_: Throwable) { null } ?: return@execute
            thumbs.put(it.name, b)
            main.post { if (!isFinishing) into.setImageBitmap(b) }
        }
    }

    // ---------- saving ----------
    private fun savePicked() {
        val list = picked.toList(); if (list.isEmpty() || saving) return
        saving = true; bindSave()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val note = hand("saving 1 of ${list.size}…", 20f, Pal.ink).apply { gravity = Gravity.CENTER }
        body.addView(note, 0, lin(MATCH, WRAP).apply { bottomMargin = dpi(10) })
        val app = applicationContext
        Thread {
            var ok = 0
            list.forEachIndexed { i, it ->
                main.post { note.text = "saving ${i + 1} of ${list.size}…" }
                if (save(app, it)) ok++
            }
            main.post {
                saving = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                Sound.play(if (ok > 0) "saved" else "failed", 0.6f)
                note.text = when {
                    ok == list.size && ok == 1 -> "saved! it's in your gallery 🎉"
                    ok == list.size -> "all $ok saved! they're in your gallery 🎉"
                    ok == 0 -> "couldn't save those 😕"
                    else -> "$ok of ${list.size} saved"
                }
                note.setTextColor(if (ok > 0) Pal.green else Pal.red)
                picked.clear(); refreshTicks(); bindSave()
                main.postDelayed({ if (!isFinishing && !saving) show() }, 1800)   // redraw with the "saved" tags
            }
        }.start()
    }

    /** copy out of WhatsApp's folder, then the usual TIK save (videos get OWO's mark until it's unlocked) */
    private fun save(c: Context, it: Item): Boolean = saveUri(c, it) != null

    /** the saved copy's link (null = it failed). Already saved before? reuse TIK's copy instead of saving twice */
    private fun saveUri(c: Context, it: Item): Uri? = savedCopy(it) ?: try {
        val stamp = java.text.SimpleDateFormat("d MMM yyyy HH.mm", java.util.Locale.US).format(java.util.Date(it.time))
        val ext = it.name.substringAfterLast('.', if (it.video) "mp4" else "jpg").lowercase()
        val dir = File(c.cacheDir, "status").apply { mkdirs() }
        val f = File(dir, "Status $stamp ${it.name.substringBeforeLast('.').takeLast(6)}.$ext")
        contentResolver.openInputStream(it.uri)!!.use { s -> f.outputStream().use { o -> s.copyTo(o) } }
        val kind = if (it.video) "video" else "picture"
        val saved = Tik.publish(c, f, kind)
        f.delete(); dir.listFiles()?.forEach { x -> x.delete() }
        Tik.labAdd(c, kind, saved.uri, waited = false)
        Tik.addHistory(c, kind, "status:${it.name}", "WhatsApp Status · $stamp", saved.uri)
        prefs().edit().putStringSet("saved", prefs().getStringSet("saved", emptySet())!! + it.name).apply()
        saved.uri
    } catch (e: Exception) { android.util.Log.w("OwoTik", "status save failed", e); null }

    private fun savedCopy(it: Item): Uri? = Tik.history(this).asReversed().firstOrNull { r -> r.getOrNull(2) == "status:${it.name}" }
        ?.let { r -> Tik.savedUri(this, r)?.takeIf { u -> u.isNotEmpty() }?.let { u -> Uri.parse(u) } }

    // ---------- look first, then save or repost ----------
    private fun preview(it: Item) = showPreview(it.uri, it.video, it) { saveUri(applicationContext, it) }

    /** full-screen look at one status. item = still in WhatsApp's folder (Save shown); null = TIK's own copy (Saved tab).
     *  copy() runs off the main thread and returns TIK's saved copy (saving it first if needed) */
    private fun showPreview(src: Uri, video: Boolean, item: Item?, copy: () -> Uri?) {
        val dlg = android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        var player: android.widget.VideoView? = null
        if (video) {
            val v = android.widget.VideoView(this)
            var loud = true                                              // starts with sound (STAR, 2026-12-28); the button mutes it
            fun volume(mp: android.media.MediaPlayer) = try { mp.setVolume(if (loud) 1f else 0f, if (loud) 1f else 0f) } catch (_: Exception) {}
            v.setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)      // their music comes back afterwards
            v.setOnPreparedListener { mp -> mp.isLooping = true; volume(mp); v.tag = mp; v.start() }
            v.setOnErrorListener { _, _, _ -> true }
            v.setVideoURI(src); player = v
            root.addView(v, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER))
            root.addView(label("🔊 tap to mute", 13f, android.graphics.Color.WHITE, Fonts.medium).apply {
                setPadding(dpi(12), dpi(8), dpi(12), dpi(8)); background = shape(alpha(android.graphics.Color.BLACK, 0.5f), dp(16f))
                setOnClickListener { val mp = v.tag as? android.media.MediaPlayer ?: return@setOnClickListener
                    loud = !loud; volume(mp); text = if (loud) "🔊 tap to mute" else "🔇 tap for sound" }
            }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { setMargins(0, dpi(14), dpi(14), 0) })
        } else {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            root.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            val w = resources.displayMetrics.widthPixels
            pool.execute {
                val b = try {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(src)?.use { st -> BitmapFactory.decodeStream(st, null, o) }
                    var k = 1; while (o.outWidth / (k * 2) >= w) k *= 2
                    contentResolver.openInputStream(src)?.use { st -> BitmapFactory.decodeStream(st, null, BitmapFactory.Options().apply { inSampleSize = k }) }
                } catch (_: Throwable) { null }
                main.post { if (b != null && dlg.isShowing) img.setImageBitmap(b) }
            }
        }
        root.addView(label("✕", 24f, android.graphics.Color.WHITE, Fonts.bold).apply {
            setShadowLayer(8f, 0f, 0f, android.graphics.Color.BLACK); setPadding(dpi(18), dpi(12), dpi(18), dpi(12))
            contentDescription = "Close"; setOnClickListener { dlg.dismiss() }
        }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START))
        val note = hand("", 18f, android.graphics.Color.WHITE).apply { gravity = Gravity.CENTER; setShadowLayer(8f, 0f, 0f, android.graphics.Color.BLACK) }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dpi(16), dpi(10), dpi(16), dpi(22)) }
        var busy = false
        fun work(start: String, then: (Uri) -> Unit) {
            if (busy) return; busy = true; note.text = start
            Thread {
                val u = copy()
                main.post {
                    busy = false
                    if (u == null) { note.text = "couldn't save that one 😕"; Sound.play("failed", 0.6f) } else then(u)
                }
            }.start()
        }
        if (item != null) {
            val already = item.name in prefs().getStringSet("saved", emptySet())!!
            row.addView(btn(if (already) "Saved ✓" else "Save", Btn.OUTLINE) {
                work("saving…") { note.text = "saved! it's in your gallery 🎉"; Sound.play("saved", 0.6f); main.postDelayed({ if (!isFinishing && !saving) show() }, 1200) }
            }.apply { setTextColor(android.graphics.Color.WHITE) }, lin(0, WRAP, 1f).apply { marginEnd = dpi(10) })
        }
        row.addView(btn("Repost to Status ↗", Btn.RED) {
            work(if (item != null) "getting it ready…" else "opening WhatsApp…") { u -> note.text = ""; repost(u, video, item?.pkg) }
        }, lin(0, WRAP, 1.4f))
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bottom.addView(note, lin(MATCH, WRAP))
        bottom.addView(row, lin(MATCH, WRAP))
        root.addView(bottom, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        dlg.setContentView(root)
        dlg.setOnDismissListener { try { player?.stopPlayback() } catch (_: Exception) {} }
        dlg.show()
    }

    /** hand TIK's copy (with OWO's mark on videos) to WhatsApp's share screen: "My status" sits at the top there.
     *  WhatsApp lets no other app open its status editor directly, so this is one tap away, not zero. */
    private fun repost(u: Uri, video: Boolean, pkg0: String?) {
        val pkg = (pkg0 ?: "com.whatsapp").takeIf { installed(it) } ?: apps.map { it.pkg }.firstOrNull { installed(it) }
        val send = Intent(Intent.ACTION_SEND).setType(if (video) "video/*" else "image/*")
            .putExtra(Intent.EXTRA_STREAM, u).putExtra(Intent.EXTRA_TEXT, Spread.caption(this)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            if (pkg != null) startActivity(Intent(send).setPackage(pkg)) else startActivity(Intent.createChooser(send, "Repost"))
            android.widget.Toast.makeText(this, "Tap \"My status\" at the top ✓", android.widget.Toast.LENGTH_LONG).show()
            Tour.used(this, "repost")
        } catch (_: Exception) { startActivity(Intent.createChooser(send, "Repost")) }
    }

    override fun onDestroy() { pool.shutdownNow(); super.onDestroy() }
}
