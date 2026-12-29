package com.owo.tik

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.IBinder
import android.util.Log

/** THE SHOW GOES ON: a preview that was playing keeps playing when TIK leaves the screen or the screen goes off.
 *  Only there while they're away: Pause and Stop sit in the notification and on the lock screen. Coming back ends it, the player carries on. */
class ShowService : Service() {
    private var session: MediaSession? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val bored = Runnable { end() }                          // paused for ten minutes: nobody is listening, free the phone

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val l = look
        if (session == null) session = MediaSession(this, "owo-show").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { look?.playOn(true) }
                override fun onPause() { look?.playOn(false) }
                override fun onStop() { end() }
                override fun onSeekTo(pos: Long) { look?.goTo(pos) }
                override fun onCustomAction(a: String, e: Bundle?) { if (a == STOP) end() }
            }); isActive = true }
        me = this
        try { startForeground(NOTE, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }     // Android wants this first, whatever comes next
        catch (e: Exception) { Log.w("OwoTik", "show can't go on", e); l?.playOn(false); stopSelf(); return START_NOT_STICKY }
        when { look == null -> stopSelf(); l == null -> {}; i?.action == TOGGLE -> l.playOn(!l.playing()); i?.action == STOP -> end() }
        return START_NOT_STICKY
    }

    private fun end() { look?.playOn(false); look = null; stopSelf() }
    /** TIK swiped out of the recent apps: that's a goodbye */
    override fun onTaskRemoved(i: Intent?) { end(); super.onTaskRemoved(i) }
    override fun onDestroy() { main.removeCallbacks(bored); if (me === this) me = null; session?.run { isActive = false; release() }; session = null; super.onDestroy() }

    private fun fresh() {
        val l = look ?: return
        main.removeCallbacks(bored); if (!l.playing()) main.postDelayed(bored, 10 * 60_000L)
        getSystemService(NotificationManager::class.java).notify(NOTE, note())
    }

    private fun note(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("show", "Preview playing", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val l = look; val on = l?.playing() == true
        fun act(a: String, n: Int) = PendingIntent.getService(this, n, Intent(this, ShowService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        session?.run {
            setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, l?.name.orEmpty()).putString(MediaMetadata.METADATA_KEY_ARTIST, l?.say().orEmpty())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, l?.long() ?: -1L).apply { l?.art()?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }.build())
            setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
                .setState(if (l?.waiting() == true) PlaybackState.STATE_BUFFERING else if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, l?.position() ?: 0L, if (l?.moving() == true) 1f else 0f)      // a call took the sound: the bar stands still too
                .addCustomAction(PlaybackState.CustomAction.Builder(STOP, "Stop", android.R.drawable.ic_menu_close_clear_cancel).build()).build())
        }
        return Notification.Builder(this, "show").setSmallIcon(R.drawable.ic_stat_tik).setContentTitle(l?.name ?: "OWO TIK").setContentText(l?.say() ?: "")
            .setLargeIcon(l?.art()).setOngoing(on).setOnlyAlertOnce(true).setShowWhen(false).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).setDeleteIntent(act(STOP, 2))
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, if (on) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play), if (on) "Pause" else "Play", act(TOGGLE, 1)).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", act(STOP, 2)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1)).build()
    }

    companion object {
        private const val NOTE = 40; private const val TOGGLE = "com.owo.tik.show.TOGGLE"; private const val STOP = "com.owo.tik.show.STOP"
        private var look: Preview? = null; private var me: ShowService? = null
        /** true = it may go on without the screen */
        fun start(c: Context, l: Preview): Boolean = try { look = l; c.startForegroundService(Intent(c, ShowService::class.java)); true }
            catch (e: Exception) { Log.w("OwoTik", "show can't go on", e); look = null; false }
        fun tell(l: Preview) { if (look === l) me?.fresh() }
        fun stop(c: Context, l: Preview) { if (look === l) { look = null
            if (me != null) c.stopService(Intent(c, ShowService::class.java)) } }      // not up yet: it finds nobody to play for and leaves by itself
    }
}
