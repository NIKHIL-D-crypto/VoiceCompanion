package com.example.voicecompanion

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import com.example.voicecompanion.engine.DurationParser
import com.example.voicecompanion.engine.TimerService

private const val TIMER_PREFS = "voice_companion_timer"
private const val KEY_END = "end_at_millis"
private const val KEY_SECONDS = "seconds"
private const val CHANNEL_ID = "timer"
private const val NOTIFICATION_ID = 1001
private const val ALARM_REQUEST_CODE = 7
private val IMMUTABLE_UPDATE = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

/** Shared by the timer service, the alarm receiver and the screen. Used on the main thread only. */
object TimerEvents {
    /** True while the app is visible: a finished timer is then announced in the chat, not as a notification. */
    @Volatile var appInForeground = false

    /** Called when the timer ends while the app is visible. Cleared when the timer is cancelled or ends. */
    @Volatile var onFinished: (() -> Unit)? = null
}

/**
 * A timer that Android's alarm system runs, so it still rings when the app is closed or the phone
 * is asleep. The end time is saved on the phone, so the app knows about a running timer after it
 * restarts. It does not survive a phone restart or the app being force-stopped.
 */
class AlarmTimerService(
    context: Context,
    private val askForNotifications: () -> Unit = {},
) : TimerService {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(TIMER_PREFS, Context.MODE_PRIVATE)
    private val alarms = app.getSystemService(AlarmManager::class.java)

    /** When the timer ends, or null if none is running. Reading never changes the saved state. */
    private fun endAtMillis(): Long? {
        val end = prefs.getLong(KEY_END, 0L)
        return if (end > System.currentTimeMillis()) end else null
    }

    private fun alarmIntent(): PendingIntent =
        PendingIntent.getBroadcast(app, ALARM_REQUEST_CODE, Intent(app, TimerReceiver::class.java), IMMUTABLE_UPDATE)

    private fun canUseExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    private fun notificationsAllowed(): Boolean =
        app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    override val isRunning: Boolean get() = endAtMillis() != null

    override fun start(seconds: Long, onFinished: () -> Unit): Boolean {
        if (endAtMillis() != null) return false
        val endMillis = System.currentTimeMillis() + seconds * 1000L
        if (!prefs.edit().putLong(KEY_END, endMillis).putLong(KEY_SECONDS, seconds).commit()) return false
        try {
            if (canUseExactAlarms()) {
                val showApp = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), IMMUTABLE_UPDATE)
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(endMillis, showApp), alarmIntent())
            } else {
                // Not allowed to be exact: Android may delay this one by a few minutes.
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, endMillis, alarmIntent())
            }
        } catch (e: SecurityException) {
            prefs.edit().remove(KEY_END).remove(KEY_SECONDS).commit()
            return false
        }
        TimerEvents.onFinished = onFinished
        if (!notificationsAllowed()) askForNotifications()
        return true
    }

    override fun cancel(): Boolean {
        val wasRunning = endAtMillis() != null
        alarms.cancel(alarmIntent())
        prefs.edit().remove(KEY_END).remove(KEY_SECONDS).commit()
        TimerEvents.onFinished = null
        return wasRunning
    }

    override fun remainingSeconds(): Long? {
        val end = endAtMillis() ?: return null
        return (end - System.currentTimeMillis() + 999L) / 1000L
    }

    override fun limitation(): String? {
        val notes = ArrayList<String>()
        if (!notificationsAllowed()) {
            notes += "Allow notifications so it can ring when the app is closed; without them it only rings while the app is open."
        }
        if (!canUseExactAlarms()) {
            notes += "This phone hasn't allowed exact alarms for the app, so it may ring a little late."
        }
        return if (notes.isEmpty()) null else "(" + notes.joinToString(" ") + ")"
    }

    override fun detach() {
        TimerEvents.onFinished = null
    }
}

/** Receives the alarm when the timer ends, even if the app is closed. */
class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences(TIMER_PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_END, 0L) == 0L) return // the timer was cancelled in the meantime
        val seconds = prefs.getLong(KEY_SECONDS, 0L)
        prefs.edit().remove(KEY_END).remove(KEY_SECONDS).commit()

        val announceInApp = TimerEvents.onFinished
        TimerEvents.onFinished = null
        if (TimerEvents.appInForeground && announceInApp != null) {
            announceInApp()
            return
        }
        showNotification(context, seconds)
    }

    private fun showNotification(context: Context, seconds: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Timer", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Rings when a timer you set finishes"
            enableVibration(true)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
        }
        manager.createNotificationChannel(channel)
        val openApp = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), IMMUTABLE_UPDATE)
        val length = if (seconds > 0) DurationParser.humanize(seconds) else "the set time"
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Timer finished")
            .setContentText("Your timer for $length is done.")
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}
