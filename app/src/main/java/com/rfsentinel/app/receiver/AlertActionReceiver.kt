package com.rfsentinel.app.receiver

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rfsentinel.app.util.Prefs
import com.rfsentinel.app.util.Voice

/**
 * The button on an alert: "Mute N min" (car) / "Snooze all N min" (phone) silences alert sound and voice for the
 * snooze length set under Alerts.
 */
class AlertActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_SNOOZE -> snooze(app)
            else -> return
        }
        val id = intent.getIntExtra(EXTRA_NOTIFICATION, 0)
        if (id != 0) runCatching { app.getSystemService(NotificationManager::class.java).cancel(id) }
    }

    companion object {
        const val ACTION_SNOOZE = "com.rfsentinel.app.action.SNOOZE_ALERTS"
        private const val EXTRA_NOTIFICATION = "notification"

        fun snoozeIntent(context: Context, notificationId: Int): PendingIntent = PendingIntent.getBroadcast(
            context, notificationId,
            Intent(context, AlertActionReceiver::class.java).setAction(ACTION_SNOOZE)
                .putExtra(EXTRA_NOTIFICATION, notificationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /** Silences alert sound and voice for [minutes] (the snooze length set under Alerts unless given). */
        fun snooze(context: Context, now: Long = System.currentTimeMillis(), minutes: Int = Prefs.snoozeMinutes(context)) {
            Prefs.setAlertsSnoozedUntil(context, now + minutes * 60_000L)
            Voice.silence()
        }
    }
}
