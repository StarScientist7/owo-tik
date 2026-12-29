package com.owo.tik

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray

/**
 * OPEN IN TIK: some sites (Reddit, at times Instagram/X/Facebook) only show a public post to a real browser.
 * This is a plain, VISIBLE browser: the person sees the post, presses play (or signs in if the site asks),
 * and TIK notes the video file the page itself plays. "Save with TIK" hands it to the usual download.
 * Nothing is clicked or solved for the person; sign-ins stay in this phone's browser storage.
 */
class WatchActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var save: TextView
    private val main = Handler(Looper.getMainLooper())
    private val wire = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var tagged = listOf<String>()                       // the page's players as they are right now, the watched one first
    private var good: String? = null; private var spot = ""               // the last one seen on this page
    private var page = ""; private var kind = "video"; private var caught = false

    /** what the page's players point at, the one being watched first, + its share tags (read only: nothing is pressed or muted).
     *  Many sites (Reddit) keep the player in a closed-off box inside the page ("shadow root"), so those are looked into as well */
    private val probeJs = """(function(){var o=[],l=[];
      function url(s){try{return s?new URL(s,location.href).href:''}catch(e){return ''}}
      function ok(s){s=url(s);return s.indexOf('http')===0?s:''}
      function walk(r,host){r.querySelectorAll('*').forEach(function(e){try{
        if(e.shadowRoot)walk(e.shadowRoot,e);
        if(e.tagName!=='VIDEO'&&e.tagName!=='AUDIO')return;
        var s=ok(e.currentSrc)||ok(e.src);
        if(!s)e.querySelectorAll('source').forEach(function(x){s=s||ok(x.src)});
        if(!s&&host)s=ok(host.getAttribute('src'));
        var b=(host||e).getBoundingClientRect(),h=Math.max(0,Math.min(b.bottom,innerHeight)-Math.max(b.top,0)),w=Math.max(0,Math.min(b.right,innerWidth)-Math.max(b.left,0));
        if(s)l.push([s,h*w+(!e.paused&&e.currentTime>0?1e9:0)])}catch(x){}})}
      walk(document,null);l.sort(function(a,b){return b[1]-a[1]});l.forEach(function(x){o.push('P'+x[0])});
      ['og:video:secure_url','og:video:url','og:video','twitter:player:stream'].forEach(function(k){
        var e=document.querySelector('meta[property="'+k+'"],meta[name="'+k+'"]');if(e&&e.content)o.push('M'+e.content)});
      return JSON.stringify(o)})()"""

    private val poll = object : Runnable {
        override fun run() {
            if (isFinishing) return
            web.evaluateJavascript(probeJs) { r ->
                try { val a = JSONArray(JSONArray("[$r]").getString(0)); tagged = (0 until a.length()).map { a.getString(it) } } catch (_: Exception) {}
                best()?.let { good = it; if (!caught) gotIt() }
            }
            main.postDelayed(this, 800)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Pal.load(this); Fonts.load(this); studioWindow()
        page = intent.getStringExtra("url").orEmpty(); kind = intent.getStringExtra("kind") ?: "video"
        if (!page.startsWith("http")) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Pal.bg) }
        // top bar: close + where we are
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(10), dpi(6), dpi(16), dpi(6)) }
        bar.addView(label("✕", 22f, Pal.ink, Fonts.bold).apply {
            gravity = Gravity.CENTER; setPadding(dpi(12), dpi(6), dpi(12), dpi(6)); contentDescription = "Close"
            setOnClickListener { finish() }
        })
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(label("Open in TIK", 16f, Pal.ink, Fonts.bold))
        head.addView(label(Sites.host(page), 12.5f, Pal.muted))
        bar.addView(head, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true          // the person presses play, not TIK
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                    heard(req.url.toString()); return null
                }
                /** moved on to another post: what the last one played doesn't count any more */
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    val now = url.orEmpty().substringBefore('#').substringBefore('?')
                    if (spot.isNotEmpty() && now != spot) { wire.clear(); tagged = emptyList(); good = null; if (caught) { caught = false; save.visibility = View.GONE
                        status.text = "press play ▶  OWO's watching for the video"; status.setTextColor(Pal.ink) } }
                    spot = now
                }
                // keep links inside TIK's browser (a post often hops to its full page or a sign-in page)
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = !req.url.scheme.orEmpty().startsWith("http")
            }
        }
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // bottom card: what to do, then the save button once a video shows up
        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dpi(18), dpi(12), dpi(18), dpi(14))
            background = shape(Pal.card, 0f, dpi(1), Pal.line)
        }
        status = hand("press play ▶  OWO's watching for the video", 19f, Pal.ink).apply { gravity = Gravity.CENTER }
        foot.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        foot.addView(label("If the site asks you to sign in, that stays in TIK on this phone.", 12f, Pal.muted).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dpi(4) })
        save = btn(if (kind == "audio") "Save the sound with TIK" else "Save with TIK", Btn.RED) { finishWith() }.apply { visibility = View.GONE }
        foot.addView(save, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dpi(10) })
        root.addView(foot)

        // edge to edge: keep the bars clear of the status bar and the nav bar / keyboard
        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins
        }
        setContentView(root)
        // some sites fetch their video through a helper of their own (a service worker): listen there too
        try { android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
            override fun shouldInterceptRequest(req: WebResourceRequest): WebResourceResponse? { heard(req.url.toString()); return null } }) } catch (_: Exception) {}
        web.loadUrl(page)
        main.postDelayed(poll, 1500)
    }

    /** the best file the page has shown: its own player, then a whole stream (HLS/DASH), then share tags, then any file */
    private fun pick() = best() ?: good
    private fun best(): String? {
        val player = tagged.filter { it.startsWith("P") }.map { it.drop(1) }
        val meta = tagged.filter { it.startsWith("M") }.map { it.drop(1) }.filter { Sites.MEDIA.containsMatchIn(it) }
        val net = wire.toList()
        fun audioFirst(l: List<String>) = if (kind == "audio") l.sortedBy { if (Sites.AUDIO.containsMatchIn(it)) 0 else 1 } else l
        return (audioFirst(player) + net.filter { "m3u8" in it.lowercase() } + net.filter { ".mpd" in it.lowercase() } +
            audioFirst(meta) + audioFirst(net)).firstOrNull { it.startsWith("http") }
    }

    private fun heard(u: String) {
        if (Sites.MEDIA.containsMatchIn(u) && u !in wire) { wire += u; if (!caught) main.post { if (!caught && best() != null) gotIt() } }
    }

    private fun gotIt() {
        caught = true
        status.text = "got it! 🎬"; status.setTextColor(Pal.green)
        save.visibility = View.VISIBLE
        Sound.play("saved", 0.5f)
    }

    private fun finishWith() {
        val media = pick() ?: return
        val at = web.url?.takeIf { it.startsWith("http") } ?: page        // the page that played it (after any redirect)
        val h = mutableListOf("Referer:$at", "Origin:${at.substringBefore("://")}://${at.substringAfter("://").substringBefore('/')}",
            "Accept:*/*")                                                 // "a file, please": Reddit answers a browser-like request with a web page around it
        web.settings.userAgentString?.takeIf { it.isNotBlank() }?.let { h += "User-Agent:$it" }
        val cm = CookieManager.getInstance()
        (cm.getCookie(media)?.takeIf { it.isNotBlank() } ?: cm.getCookie(at)?.takeIf { it.isNotBlank() })?.let { h += "Cookie:$it" }
        Sites.remember(page, media, web.title.orEmpty().takeIf { it.isNotBlank() && !it.startsWith("http") } ?: Sites.host(page), h)
        setResult(RESULT_OK, Intent().putExtra("url", page).putExtra("kind", kind))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        try { android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(null) } catch (_: Exception) {}
        if (::web.isInitialized) web.apply { stopLoading(); loadUrl("about:blank"); destroy() }
        super.onDestroy()
    }
}
