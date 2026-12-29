package com.owo.tik

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/** OWO's sticker packs for WhatsApp (pictures made by tools/make_stickers.py). WhatsApp asks "Add to WhatsApp?" itself. */
object Stickers {
    const val MAIN = "owo_tik_1"; const val LUGANDA = "owo_tik_lg"
    val PACKS = mapOf(MAIN to "OWO", LUGANDA to "OWO Luganda")
    fun tray(pack: String) = if (pack == LUGANDA) "tray_luganda.png" else "tray.png"
    // STAR approved every line of these on 2026-12-29
    private val LG = listOf("lg_lookat" to "🫵", "lg_banange" to "😱", "lg_hello" to "👋", "lg_thanks" to "🙏", "lg_yes" to "👂", "lg_coming" to "🏃", "lg_hungry" to "🍽️", "lg_broke" to "💸", "lg_sorry" to "🥺", "lg_bambi" to "🥹", "lg_love" to "😍", "lg_morning" to "🌞", "lg_night" to "🌙")
    private const val DATA_JOKE = "bundle"
    // the everyday ones first; WhatsApp takes at most 30 in a pack
    private val ALL = listOf("rofl" to "🤣", "weak" to "😂", "okay" to "👍", "thanks" to "🙏", "morning" to "🌞", "night" to "🌙", "coming" to "🏃", "sorry" to "🥺", "please" to "🙏", "sure" to "🙄", "nope" to "🙅", "reply" to "📱", "excuse" to "😤",
        "hug" to "🤗", "hungry" to "🍽️", "broke" to "💸", "popcorn" to "🍿", "birthday" to "🎂", "hey" to "👋", "sendit" to "👀", DATA_JOKE to "😭", "saved" to "🎉", "dead" to "😂", "jam" to "🎧", "love" to "😍", "bruh" to "🤦", "what" to "😱", "sleep" to "😴", "show" to "🎬")
    private val SAYS = mapOf("rofl" to "OWO rolls on the floor laughing: HAHAHAHA!", "weak" to "OWO cries with laughter: I can't breathe", "okay" to "OWO gives a thumbs up: okay!", "thanks" to "OWO says thank you",
        "morning" to "OWO in the sunshine: good morning", "night" to "OWO under the moon: good night", "coming" to "OWO runs: on my way", "sorry" to "OWO says I'm sorry", "please" to "OWO begs: pleeease", "sure" to "OWO isn't convinced: hmm, sure",
        "nope" to "OWO crosses his arms: nope", "reply" to "OWO stares at his phone: reply me!", "excuse" to "OWO fumes: excuse me?!", "hug" to "OWO opens his arms: come here", "hungry" to "OWO with an empty plate: so hungry",
        "broke" to "OWO with an empty wallet: I'm broke", "popcorn" to "OWO with popcorn: tell me everything", "birthday" to "OWO with a cake: happy birthday!",
        "hey" to "OWO waves: hey you!", "sendit" to "OWO begs: send me that video", DATA_JOKE to "OWO cries: who finished my bundle?", "saved" to "OWO cheers: saved it!",
        "dead" to "OWO laughs to tears: I'm dead", "jam" to "OWO dances: this is my jam", "love" to "OWO with heart eyes: need this", "bruh" to "OWO facepalms: not again", "lg_lookat" to "OWO points and laughs: Kale nolaba", "lg_banange" to "OWO holds his head: Banange!", "lg_hello" to "OWO waves: Oli otya?", "lg_thanks" to "OWO says Webale nyo!",
        "lg_yes" to "OWO listens: Wangi?", "lg_coming" to "OWO runs: Nzija!", "lg_hungry" to "OWO with an empty plate: Enjala ennuma", "lg_broke" to "OWO with an empty wallet: Ssente ziweddewo", "lg_sorry" to "OWO says Nsonyiwa",
        "lg_bambi" to "OWO is touched: Bambi", "lg_love" to "OWO with heart eyes: Nkwagala", "lg_morning" to "OWO in the sunshine: Wasuze otya?", "lg_night" to "OWO under the moon: Sula bulungi",
        "what" to "OWO in shock: WHAT", "sleep" to "OWO naps: 5 more minutes", "show" to "OWO with a clapperboard: one more episode")
    /** the bundle joke only where mobile data is a real cost */
    fun list(c: Context, pack: String = MAIN) = if (pack == LUGANDA) LG else ALL.filter { it.first != DATA_JOKE || ShareApp.dataCostly(c) }
    fun says(n: String) = SAYS[n] ?: ""

    private val APPS = listOf("com.whatsapp", "com.whatsapp.w4b")
    private fun ask(c: Context, app: String, pack: String = MAIN) = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").setPackage(app).putExtra("sticker_pack_id", pack)
        .putExtra("sticker_pack_authority", "${c.packageName}.stickers").putExtra("sticker_pack_name", PACKS[pack])
    private fun app(c: Context) = APPS.firstOrNull { c.packageManager.resolveActivity(ask(c, it), 0) != null }
    /** shown only on phones with a WhatsApp that takes stickers */
    fun can(c: Context) = app(c) != null
    /** the Luganda pack is offered only where it's spoken */
    fun luganda(c: Context) = try { val t = c.getSystemService(android.telephony.TelephonyManager::class.java); listOf(t?.networkCountryIso, t?.simCountryIso).firstOrNull { !it.isNullOrBlank() }.equals("ug", true) } catch (_: Exception) { false }
    fun add(a: android.app.Activity, pack: String = MAIN): Boolean = try { app(a)?.let { a.startActivityForResult(ask(a, it, pack), 200); true } ?: false } catch (_: Exception) { false }
}

/** what WhatsApp reads: the pack, its stickers and their pictures. Read-only, and only WhatsApp holds the permission. */
class StickerProvider : ContentProvider() {
    private fun row(cols: Array<String>, vararg v: List<Any>) = MatrixCursor(cols, v.size).apply { v.forEach { addRow(it) } }
    private fun parts(u: Uri) = u.pathSegments
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, sel: String?, args: Array<out String>?, sort: String?): Cursor? {
        val s = parts(uri); val c = context ?: return null
        if (s.size > 1 && s[1] !in Stickers.PACKS) return null
        return when {
            s.firstOrNull() == "metadata" && s.size <= 2 -> row(arrayOf("sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher", "sticker_pack_icon", "android_play_store_link", "ios_app_download_link",
                "sticker_pack_publisher_email", "sticker_pack_publisher_website", "sticker_pack_privacy_policy_website", "sticker_pack_license_agreement_website", "image_data_version", "whatsapp_will_not_cache_stickers", "animated_sticker_pack"),
                *(if (s.size > 1) listOf(s[1]) else listOf(Stickers.MAIN) + (if (Stickers.luganda(c)) listOf(Stickers.LUGANDA) else emptyList()))
                    .map { listOf<Any>(it, Stickers.PACKS[it]!!, "OWO TIK", Stickers.tray(it), "", "", "", "https://starscientist7.github.io/owo/", "", "", "2", 0, 0) }.toTypedArray())
            s.firstOrNull() == "stickers" && s.size == 2 -> row(arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text"),
                *Stickers.list(c, s[1]).map { (n, e) -> listOf<Any>("$n.webp", e, Stickers.says(n)) }.toTypedArray())
            else -> null
        }
    }
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        val s = parts(uri); if (mode != "r" || s.size != 3 || s[0] != "stickers_asset" || s[1] !in Stickers.PACKS) return null
        val c = context ?: return null
        if (s[2] != Stickers.tray(s[1]) && Stickers.list(c, s[1]).none { "${it.first}.webp" == s[2] }) return null         // only names from the list, so no path can wander off
        return c.assets.openFd("stickers/${s[2]}")
    }
    override fun getType(uri: Uri): String? { val a = "${context?.packageName}.stickers"; val s = parts(uri)
        return when (s.firstOrNull()) { "metadata" -> "vnd.android.cursor.${if (s.size == 1) "dir" else "item"}/vnd.$a.metadata"; "stickers" -> "vnd.android.cursor.dir/vnd.$a.stickers"
            "stickers_asset" -> if (s.last().endsWith(".png")) "image/png" else "image/webp"; else -> null } }
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, sel: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, sel: String?, args: Array<out String>?) = 0
}
