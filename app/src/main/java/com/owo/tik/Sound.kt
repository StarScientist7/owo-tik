package com.owo.tik

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool

/** Media-lab sounds (made by tools/make_sounds.py). Quiet when the phone is on silent/vibrate, or switched off in About. */
object Sound {
    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private lateinit var am: AudioManager
    private lateinit var app: Context

    fun init(c: Context) {
        if (pool != null) return
        app = c.applicationContext
        am = app.getSystemService(AudioManager::class.java)
        pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
        for ((k, r) in listOf("paste" to R.raw.paste, "saved" to R.raw.saved, "shutter" to R.raw.shutter,
                "failed" to R.raw.failed, "queued" to R.raw.queued, "fresh" to R.raw.fresh, "saved_gold" to R.raw.saved_gold))
            ids[k] = pool!!.load(app, r, 1)
    }

    var on: Boolean
        get() = app.getSharedPreferences("sound", Context.MODE_PRIVATE).getBoolean("on", true)
        set(v) { app.getSharedPreferences("sound", Context.MODE_PRIVATE).edit().putBoolean("on", v).apply() }

    fun play(name: String, vol: Float = 1f) {
        if (pool == null || !on || am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        ids[if (name == "saved" && Perk.on) "saved_gold" else name]?.let { pool?.play(it, vol, vol, 1, 0, 1f) }
    }
}
