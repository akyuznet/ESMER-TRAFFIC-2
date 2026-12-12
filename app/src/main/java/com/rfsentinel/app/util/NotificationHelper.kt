package com.rfsentinel.app.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarNotificationManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.rfsentinel.app.MainActivity
import com.rfsentinel.app.R
import com.rfsentinel.app.detect.Hit
import com.rfsentinel.app.service.ScanForegroundService

object NotificationHelper {
    const val CHANNEL_SERVICE = "rf_sentinel_service"
    const val CHANNEL_ALERTS = "rf_sentinel_alerts"
    const val CHANNEL_NAV = "rf_sentinel_navigation"
    private const val ALERT_NOTIFICATION_ID_BASE = 1000
    const val SERVICE_NOTIFICATION_ID = 1

    fun createChannels(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return // Android 7: no channels
        val nm = context.getSystemService(NotificationManager::class.java)

        val serviceChannel = NotificationChannel(
            CHANNEL_SERVICE, "Scanner status", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Ongoing notification while ESMER TRAFFIC watches for cameras" }

        val alertChannel = NotificationChannel(
            CHANNEL_ALERTS, "Alerts", NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Camera, speed limit and Waze alerts"
            // Sound/vibration come from AlertPlayer (tier-coded patterns), not the channel.
            setSound(null, null)
            enableVibration(false)
        }

        val downloadChannel = NotificationChannel(
            CHANNEL_DOWNLOADS, "Camera downloads", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Progress while known cameras are downloaded from OpenStreetMap" }

        val navChannel = NotificationChannel(
            CHANNEL_NAV, "Navigation", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "The next turn and your arrival time while you are being guided" }

        nm.createNotificationChannel(serviceChannel)
        nm.createNotificationChannel(alertChannel)
        nm.createNotificationChannel(navChannel)
        nm.createNotificationChannel(downloadChannel)
    }

    const val CHANNEL_DOWNLOADS = "rf_sentinel_downloads"
    private const val DOWNLOAD_NOTIFICATION_ID = 2

    /**
     * Progress of a camera download: a bar while [ongoing] (silent, can't be
     * swiped away), then the result, which can. Tapping opens the map.
     */
    fun showCameraDownload(context: Context, title: String, text: String, done: Int, total: Int, ongoing: Boolean) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val open = PendingIntent.getActivity(
            context, DOWNLOAD_NOTIFICATION_ID,
            Intent(context, com.rfsentinel.app.ui.MapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(if (ongoing) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (ongoing) b.setProgress(total, done, total == 0)
        runCatching { nm.notify(DOWNLOAD_NOTIFICATION_ID, b.build()) } // no-op without the notification permission
    }

    /** Clears a progress notification left behind when the app was killed mid-download. */
    fun clearStaleCameraDownload(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val stale = runCatching { nm.activeNotifications.any { it.id == DOWNLOAD_NOTIFICATION_ID && it.isOngoing } }.getOrDefault(false)
        if (stale) nm.cancel(DOWNLOAD_NOTIFICATION_ID)
    }

    /**
     * Brings the app back exactly like tapping its launcher icon: the existing
     * task comes to the front on whatever screen you left, or MainActivity
     * starts fresh if the app isn't open.
     */
    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * The ongoing "Passive scan active" notification. Tapping it returns to the
     * app; the Stop action ends scanning without opening it.
     */
    fun buildServiceNotification(context: Context, text: String): Notification {
        val discreet = Prefs.discreetMode(context)
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, ScanForegroundService::class.java).setAction(ScanForegroundService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setContentTitle(if (discreet) "Scanner active" else "Passive scan active")
            .setContentText(if (discreet) "Tap to open" else text)
            .setSmallIcon(R.drawable.ic_tile_scan)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent(context))
            .addAction(0, "Stop", stop)
            .build()
    }

    fun updateServiceNotification(context: Context, text: String) {
        try {
            context.getSystemService(NotificationManager::class.java)
                .notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(context, text))
        } catch (e: SecurityException) {
            // Notifications denied.
        }
    }

    /**
     * Posts an alert (a known camera, a Waze report, a cell or GPS warning...): tapping it opens the map or the
     * screen given. Sound/vibration/voice are played by the caller.
     */
    fun sendMapAlert(
        context: Context, key: String, hit: Hit,
        target: Class<out android.app.Activity> = com.rfsentinel.app.ui.MapActivity::class.java,
        /** Where the thing is (a camera); else where you were. */
        lat: Double? = null, lon: Double? = null,
        /** An internet alert's key ("air:..." aircraft, "waze:..." report): tapping opens the map on it ([lat] / [lon] where it was). */
        online: String? = null,
        /** False: only logged (its category's banner is turned off). */
        banner: Boolean = true,
        /** Shown in place of the evidence on this notification only, never logged (a page's text). */
        shown: String? = null
    ) {
        recordAlert(context, key, null, hit, null, false, lat, lon, card = banner)
        if (!banner) return
        val evidence = shown ?: hit.evidence
        val discreet = Prefs.discreetMode(context)
        com.rfsentinel.app.ui.ThreatBubble.popup(context, if (discreet) "New alert" else hit.label,
            if (discreet) null else hit.category.shortTag, hit.category.colorArgb)
        if (toCar(context, if (discreet) "New alert" else "${hit.label}. $evidence")) return
        val open = PendingIntent.getActivity(
            context, key.hashCode(),
            (online?.let { com.rfsentinel.app.ui.MapActivity.onlineIntent(context, it, lat, lon) } ?: Intent(context, target))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setContentTitle(if (discreet) "ESMER TRAFFIC" else hit.label)
            .setContentText(if (discreet) "New alert - tap to view" else evidence)
            .setStyle(if (discreet) null else NotificationCompat.BigTextStyle().bigText(evidence))
            .setSmallIcon(R.drawable.ic_tile_scan)
            .setColor(hit.category.colorArgb)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(open)
            .setVisibility(if (discreet) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "Snooze all ${Prefs.snoozeMinutes(context)} min",
                com.rfsentinel.app.receiver.AlertActionReceiver.snoozeIntent(context, ALERT_NOTIFICATION_ID_BASE + key.hashCode()))
            .extend(
                CarAppExtender.Builder()
                    .setContentTitle(if (discreet) "ESMER TRAFFIC" else hit.label)
                    .setContentText(if (discreet) "New alert" else evidence)
                    .setSmallIcon(R.drawable.ic_tile_scan)
                    .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
                    .addAction(R.drawable.ic_car_volume_off, "Mute ${Prefs.snoozeMinutes(context)} min",
                        com.rfsentinel.app.receiver.AlertActionReceiver.snoozeIntent(context, ALERT_NOTIFICATION_ID_BASE + key.hashCode()))
                    .build()
            )
        try {
            // Through CarNotificationManager: Android Auto shows CarAppExtender alerts only
            // when they're posted this way (it also posts the normal phone notification).
            CarNotificationManager.from(context).notify(ALERT_NOTIFICATION_ID_BASE + key.hashCode(), builder)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS denied - sound and voice still alert.
        }
    }

    /**
     * Adds the alert to the recent-alerts list (Android Auto). Positions are kept only
     * with Settings > GPS tagging on, like the match history.
     */
    private fun recordAlert(
        context: Context, key: String, mac: String?, hit: Hit, rssi: Int?, following: Boolean,
        lat: Double?, lon: Double?, card: Boolean = true
    ) {
        runCatching {
            val tag = Prefs.gpsTaggingEnabled(context)
            val here = ScanForegroundService.lastFix
            com.rfsentinel.app.data.AlertLog.add(
                context, key, mac, hit, rssi, following,
                if (tag) lat ?: here?.latitude else null, if (tag) lon ?: here?.longitude else null
            )
        }
        // The full screen map shows it as a card (nothing is stored there: it is gone when the card is).
        if (card) runCatching {
            com.rfsentinel.app.ui.AlertCards.publish(com.rfsentinel.app.ui.AlertCards.Card(
                key, mac, hit.label, hit.evidence, hit.category, hit.confidence, following, rssi, lat, lon, System.currentTimeMillis()))
        }
    }

    /**
     * On Android Auto the alert goes into the car's message conversation ([CarMessages])
     * instead of a phone notification: that's what reaches a real car from the GitHub
     * APK. Nothing is posted while alerts are muted. True when handled.
     */
    private fun toCar(context: Context, text: String): Boolean {
        if (!com.rfsentinel.app.car.CarState.connected) return false
        if (Prefs.carMessages(context) && System.currentTimeMillis() >= Prefs.alertsSnoozedUntil(context)) CarMessages.post(context, text)
        return true
    }
}
