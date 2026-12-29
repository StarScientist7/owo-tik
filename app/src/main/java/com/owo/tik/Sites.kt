package com.owo.tik

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ADD A SITE: sites yt-dlp doesn't know yet. For an added site, OWO's sniffer opens the page in an
 * invisible WebView, catches the media file the page itself plays (player src, HLS/DASH manifest,
 * og:video) and hands THAT to yt-dlp, with the page as Referer + the page's cookies.
 * Every link from an added site goes this way, not just the one that failed.
 */
object Sites {
    private fun prefs(c: Context) = c.getSharedPreferences("sites", Context.MODE_PRIVATE)

    /** "https://www.m.example.com/v/1" or "example.com" -> "example.com" */
    fun host(s: String): String {
        val h = s.trim().lowercase().substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':')
        return h.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
    }

    fun list(c: Context): List<String> = prefs(c).getStringSet("added", emptySet())!!.sorted()
    fun add(c: Context, site: String): String? {
        val h = host(site).takeIf { it.contains('.') && it.length in 4..80 } ?: return null
        prefs(c).edit().putStringSet("added", list(c).toSet() + h).apply(); return h
    }
    fun remove(c: Context, site: String) = prefs(c).edit().putStringSet("added", list(c).toSet() - site).apply()
    fun added(c: Context, url: String): Boolean {
        val h = host(url); return list(c).any { h == it || h.endsWith(".$it") }
    }

    // ---------------------------------------------------------------- the sniffer
    private data class Found(val media: String, val title: String, val time: Long = System.currentTimeMillis())
    private val cache = ConcurrentHashMap<String, Found>()           // page -> media (10 min: probe then download)
    private val headers = ConcurrentHashMap<String, List<String>>()  // media -> extra yt-dlp headers

    /** yt-dlp "--add-header" values for a sniffed media link (Referer, cookies, same browser) */
    fun headersFor(url: String): List<String> = headers[url].orEmpty()
    fun titleFor(page: String): String? = cache[page]?.title?.takeIf { it.isNotBlank() }

    /** the media OWO's sniffer caught on this page lately (10 min: covers preview then download), else null */
    fun cached(page: String): String? = cache[page]?.takeIf { System.currentTimeMillis() - it.time < 600_000 }?.media

    /** OPEN IN TIK: the person watched the page in TIK's own browser and it caught the media; remember it for this page */
    fun remember(page: String, media: String, title: String, hdrs: List<String>) { headers[media] = hdrs; cache[page] = Found(media, title) }

    /** sniff an added site's page now: the media link the page plays, or null */
    fun sniffNow(c: Context, page: String, kind: String): String? {
        cached(page)?.let { return it }
        val f = sniff(c.applicationContext, page, kind) ?: return null
        cache[page] = f; return f.media
    }

    val MEDIA = Regex("""\.(m3u8|mpd|mp4|m4v|webm|mov|mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)|[?&]format=mp4(&|$)""", RegexOption.IGNORE_CASE)
    val AUDIO = Regex("""\.(mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)""", RegexOption.IGNORE_CASE)

    /** what the page's own players point at + og/twitter tags; also mutes and nudges every player so it starts loading */
    private const val PROBE_JS = """(function(){var o=[];
      function all(r){var a=[];r.querySelectorAll('*').forEach(function(e){if(e.tagName==='VIDEO'||e.tagName==='AUDIO')a.push(e);if(e.shadowRoot)a=a.concat(all(e.shadowRoot))});return a}
      all(document).forEach(function(m){try{m.muted=true;m.volume=0;
        var s=m.currentSrc||m.src;if(s&&s.indexOf('blob:')!==0)o.push('P'+s);
        m.querySelectorAll('source').forEach(function(x){if(x.src)o.push('P'+x.src)});
        if(m.paused){var p=m.play();if(p&&p.catch)p.catch(function(){})}}catch(e){}});
      ['og:video:secure_url','og:video:url','og:video','og:audio','twitter:player:stream'].forEach(function(k){
        var e=document.querySelector('meta[property="'+k+'"],meta[name="'+k+'"]');if(e&&e.content)o.push('M'+e.content)});
      return JSON.stringify(o)})()"""

    @SuppressLint("SetJavaScriptEnabled")
    private fun sniff(c: Context, page: String, kind: String): Found? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null      // never block the screen
        val main = Handler(Looper.getMainLooper())
        val net = java.util.Collections.synchronizedList(mutableListOf<String>())
        val tagged = java.util.Collections.synchronizedList(mutableListOf<String>())
        var title = ""; var ua = ""
        val done = CountDownLatch(1)
        var wv: WebView? = null
        val poll = object : Runnable {
            var n = 0
            override fun run() {
                val v = wv ?: return
                v.evaluateJavascript(PROBE_JS) { r ->
                    try { val a = JSONArray(JSONArray("[$r]").getString(0)); for (i in 0 until a.length()) a.getString(i).let { if (it !in tagged) tagged += it } } catch (_: Exception) {}
                    title = v.title.orEmpty()
                }
                n++
                // a real player link, or a manifest on the wire: give it 1.5 s more for better ones, then stop
                val enough = tagged.any { it.startsWith("P") } || net.any { "m3u8" in it || "mpd" in it }
                if (enough && n >= 4) main.postDelayed({ done.countDown() }, 1500)
                else main.postDelayed(this, 500)
            }
        }
        main.post {
            try {
                wv = WebView(c).apply {
                    settings.javaScriptEnabled = true; settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false; settings.loadsImagesAutomatically = false
                    ua = settings.userAgentString
                    measure(1080, 1920); layout(0, 0, 1080, 1920)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                            val u = req.url.toString()
                            if (MEDIA.containsMatchIn(u) && u !in net) net += u
                            return null
                        }
                    }
                    loadUrl(page)
                }
                main.postDelayed(poll, 1200)
            } catch (e: Exception) { Log.w("OwoTik", "sniffer", e); done.countDown() }
        }
        done.await(22, TimeUnit.SECONDS)
        val cookieSrc = page
        main.post { main.removeCallbacks(poll); wv?.apply { stopLoading(); loadUrl("about:blank"); destroy() }; wv = null }

        val player = tagged.filter { it.startsWith("P") }.map { it.drop(1) }
        val meta = tagged.filter { it.startsWith("M") }.map { it.drop(1) }
        val wire = net.toList()
        fun audioFirst(l: List<String>) = if (kind == "audio") l.sortedBy { if (AUDIO.containsMatchIn(it)) 0 else 1 } else l
        // the page's own player first (ads rarely sit there), then manifests (whole stream), then tags, then any file on the wire
        val pick = (audioFirst(player) + wire.filter { "m3u8" in it.lowercase() } + wire.filter { ".mpd" in it.lowercase() } +
            audioFirst(meta.filter { MEDIA.containsMatchIn(it) }) + audioFirst(wire)).firstOrNull { it.startsWith("http") }
        Log.i("OwoTik", "sniffer ${host(page)}: player=${player.size} wire=${wire.size} meta=${meta.size} -> ${pick?.take(80)}")
        pick ?: return null
        val h = mutableListOf("Referer:$page", "Origin:${page.substringBefore("://")}://${page.substringAfter("://").substringBefore('/')}", "Accept:*/*")
        if (ua.isNotBlank()) h += "User-Agent:$ua"
        CookieManager.getInstance().getCookie(pick)?.takeIf { it.isNotBlank() }?.let { h += "Cookie:$it" }
            ?: CookieManager.getInstance().getCookie(cookieSrc)?.takeIf { it.isNotBlank() }?.let { h += "Cookie:$it" }
        headers[pick] = h
        return Found(pick, title)
    }
}
