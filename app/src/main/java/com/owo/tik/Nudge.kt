package com.owo.tik

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Calendar
import kotlin.random.Random

/**
 * DAILY NUDGE: at most one silly "come back" note a day, in the evening, and only on days TIK wasn't opened.
 * Seven ignored in a row and OWO stops (he gets the hint); opening TIK starts him again.
 * Region-fit: the data-bundle lines only where mobile data is a real cost (ShareApp.dataCostly).
 */
object Nudge {
    private const val JOB = 717171
    private const val CH = "nudge"
    private const val QUIET_AFTER = 7
    private fun prefs(c: Context) = c.getSharedPreferences("nudge", Context.MODE_PRIVATE)
    private fun today() = Calendar.getInstance().let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }

    private val ALL = listOf(
        "OWO has been staring at the door 🚪" to "A whole day. He's fine. He's totally fine. (Open TIK. He's not fine.)",
        "Statuses vanish in 24 h ⏳" to "Your friends posted stuff today. OWO can keep it before it disappears. Tick tock.",
        "DJ OWO needs a request 🎧" to "Type any song name in TIK and he'll find it. He has no other hobbies.",
        "Breaking news 📰" to "Local mascot practises dance moves for 6 hours. Still waiting for someone to watch.",
        "OWO polished every record on your shelf ✨" to "Twice. Come put something new on it.",
        "That video you liked yesterday? 👀" to "Still online. For now. Save it before it pulls a disappearing act.",
        "OWO tried to download a pizza 🍕" to "It didn't work. Videos, songs and pictures do, though.",
        "Your shelf called 📞" to "It says it feels a bit empty. OWO isn't judging. OK, a little.",
        "Someone you know deserves OWO TIK 🎁" to "Send them the app from the paper plane. OWO pinky-promises to behave.",
        "Today's forecast: 100% chance of good songs 🌤" to "Type a song in TIK and prove the weather right.",
        "OWO is rewinding the tape 📼" to "Give his headphones something new to play tonight.",
    )
    private val COSTLY = listOf(
        "Your data bundle called 📶" to "It wants a rest. Queue downloads for free Wi-Fi and TIK grabs them when you're on it.",
        "Free Wi-Fi nearby? 🛜" to "Anything you queued downloads by itself there. Your bundle sends its thanks.",
    )
    private val NEUTRAL = listOf(
        "OWO counted your downloads 🧮" to "Then lost count. Help him start again: save something today.",
    )

    /** TIK was opened: today needs no nudge, the quiet streak resets, and the next evening is booked */
    fun opened(c: Context) {
        prefs(c).edit().putInt("opened", today()).putInt("ignored", 0).apply()
        arm(c)
    }

    /** the next evening between 18:00 and 20:00 (always a later day than the last open) */
    fun arm(c: Context) = try {
        val at = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 18); set(Calendar.MINUTE, Random.nextInt(0, 120)); set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 60_000) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        val wait = at - System.currentTimeMillis()
        c.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(JOB, ComponentName(c, NudgeJob::class.java))
            .setMinimumLatency(wait).setOverrideDeadline(wait + 2 * 3_600_000L).setPersisted(true).build())
    } catch (_: Exception) { }

    /** the job's moment: send one, if today deserves it */
    fun fire(c: Context) {
        val p = prefs(c)
        val day = today()
        val ok = p.getInt("opened", 0) != day && p.getInt("sent", 0) != day && p.getInt("ignored", 0) < QUIET_AFTER &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            p.getInt("opened", 0) != 0                                   // never before the first open
        if (ok) {
            val pool = ALL + if (ShareApp.dataCostly(c)) COSTLY else NEUTRAL
            var used = p.getString("used", "").orEmpty().split(',').filter { it.isNotBlank() }.map { it.toInt() }.toSet()
            if (used.size >= pool.size) used = emptySet()                 // all heard: start over
            val i = (pool.indices - used).random()
            val (title, text) = pool[i]
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "OWO's daily hello", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "At most one silly note a day, only on days you didn't open TIK."
            })
            val open = PendingIntent.getActivity(c, 7171, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(7171, android.app.Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_stat_tik)
                .setContentTitle(title).setContentText(text).setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build())
            p.edit().putInt("sent", day).putInt("ignored", p.getInt("ignored", 0) + 1)
                .putString("used", (used + i).joinToString(",")).apply()
        }
        arm(c)
    }
}

class NudgeJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean { try { Nudge.fire(applicationContext) } catch (_: Exception) { }; return false }
    override fun onStopJob(p: JobParameters) = false
}
