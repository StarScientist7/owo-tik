package com.owo.tik

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** "Share with a friend": Android's share sheet with one line and the app's card on the download page */
object ShareApp {
    const val NAME = "OWO TIK"
    private const val LINE = "OWO TIK saves videos, songs and pictures from a link in almost any app, in the best quality, and shows the data cost first. Free, no ads:"
    fun send(a: Activity) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, NAME).putExtra(Intent.EXTRA_TEXT, "$LINE\n${Spread.link(a)}" + codeLine(a))
        try { a.startActivity(Intent.createChooser(i, "Share $NAME")) } catch (e: Exception) { }
    }

    /** "my invite code" line for share messages (empty until this phone has claimed one) */
    private fun codeLine(c: Context) = Love.myCode(c)?.let { "\nMy invite code: $it (type it in OWO, under Share)" } ?: ""

    /** countries where mobile data is a real cost: the bundle joke only lands there */
    private val COSTLY = setOf("UG","KE","TZ","RW","BI","SS","ET","SO","DJ","ER","SD","CD","CG","CM","CF","TD","GA","GQ","NG","GH","CI","SN","ML","BF","NE",
        "GN","SL","LR","TG","BJ","GM","GW","MR","CV","ZM","ZW","MW","MZ","AO","NA","BW","LS","SZ","MG","KM","MU","ZA","EG","LY","TN","DZ","MA",
        "IN","PK","BD","NP","LK","MM","KH","LA","PH","ID","VN","AF","YE","HT","BO","PG")
    fun dataCostly(c: Context): Boolean = try {
        val t = c.getSystemService(android.telephony.TelephonyManager::class.java)
        val cc = listOf(t?.networkCountryIso, t?.simCountryIso, java.util.Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() }?.uppercase()
        cc == null || cc in COSTLY
    } catch (_: Exception) { true }
    /** the line under "Send the app itself", fitted to where the phone is */
    fun offlineLine(c: Context) = if (dataCostly(c)) "Goes by OWO DROP, Bluetooth or WhatsApp. Your friend's data bundle will thank you."
        else "Goes by OWO DROP, Quick Share, Bluetooth or any chat app. Works even in a basement with zero bars."

    /** send this installed app's own APK (no download needed on the other side); false if this phone can't */
    fun sendApk(a: Activity): Boolean = try {
        val info = a.applicationInfo
        if (!info.splitSourceDirs.isNullOrEmpty()) false else {
            val ver = a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: ""
            val dir = java.io.File(a.cacheDir, "apk").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val out = java.io.File(dir, NAME.replace(' ', '-') + (if (ver.isNotBlank()) "-$ver" else "") + ".apk")
            java.io.File(info.sourceDir).copyTo(out, overwrite = true)
            val uri = android.net.Uri.parse("content://${a.packageName}.apkshare/${out.name}")
            val i = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TEXT, "$NAME, the app itself. Open the file to install it (allow installs from this app if Android asks). If it won't install: ${Spread.link(a)}" + codeLine(a))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = android.content.ClipData.newRawUri(out.name, uri)
            a.startActivity(Intent.createChooser(i, "Send $NAME").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); true
        }
    } catch (e: Exception) { false }
}

/** hands the copied APK (cache/apk/<name>.apk) or a card (cache/card/<name>.png or .mp4) to the app the user picked; read-only, nothing else is reachable */
class ApkProvider : android.content.ContentProvider() {
    private fun file(uri: android.net.Uri): java.io.File? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains('/')) return null
        val dir = when { name.endsWith(".apk") -> "apk"; name.endsWith(".png") || name.endsWith(".mp4") -> "card"; else -> return null }
        return java.io.File(java.io.File(context!!.cacheDir, dir), name).takeIf { it.isFile }
    }
    override fun onCreate() = true
    override fun getType(uri: android.net.Uri) = when (uri.lastPathSegment?.substringAfterLast('.')) { "png" -> "image/png"; "mp4" -> "video/mp4"; else -> "application/vnd.android.package-archive" }
    override fun openFile(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val f = file(uri) ?: throw java.io.FileNotFoundException()
        return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: android.net.Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): android.database.Cursor? {
        val f = file(uri) ?: return null
        val cols = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE)
        return android.database.MatrixCursor(cols, 1).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }
    override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = null
    override fun delete(uri: android.net.Uri, sel: String?, args: Array<out String>?) = 0
    override fun update(uri: android.net.Uri, values: android.content.ContentValues?, sel: String?, args: Array<out String>?) = 0
}

/** the share button: a paper plane that flies off when tapped and glides back in */
class ShareGlyph(ctx: Context, var color: Int, private val strokeDp: Float) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    private var t = 0f                  // 0..1 flying out, 1..2 gliding back in
    fun fly() {
        android.animation.ValueAnimator.ofFloat(0f, 2f).apply {
            duration = 760; interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
        }.start()
    }
    override fun onDraw(c: Canvas) {
        val u = context.dp(1f)
        val d = 18 * u
        val (dx, a) = if (t <= 1f) d * t to (1 - t) else -d * (2 - t) to (t - 1)
        val cx = width / 2f + dx - u * 0.5f; val cy = height / 2f - dx + u * 0.5f
        p.color = color; p.alpha = (255 * a).toInt(); p.strokeWidth = context.dp(strokeDp)
        path.reset()
        path.moveTo(cx - 9 * u, cy - 1 * u); path.lineTo(cx + 8 * u, cy - 8 * u); path.lineTo(cx + 1 * u, cy + 9 * u)   // body
        path.lineTo(cx - 2 * u, cy + 2 * u); path.close()
        path.moveTo(cx - 2 * u, cy + 2 * u); path.lineTo(cx + 8 * u, cy - 8 * u)                                          // the fold
        c.drawPath(path, p)
    }
}
