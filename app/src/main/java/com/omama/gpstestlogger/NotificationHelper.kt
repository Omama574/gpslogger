package com.omama.gpstestlogger

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

class NotificationHelper(private val context: Context) {

    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val FOREGROUND_ID = 1
        const val WATCHDOG_ID = 2
        private const val CH_ONGOING = "gps_logger_ongoing"
        private const val CH_WATCHDOG = "gps_logger_watchdog"
    }

    fun createChannels() {
        nm.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "GPS Logger", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while GPS logging is active"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_WATCHDOG, "GPS Watchdog", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Alerts when GPS signal is lost or stalled"
            }
        )
    }

    fun buildForeground(text: String): Notification {
        val tapIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                PendingIntent.FLAG_MUTABLE
            else PendingIntent.FLAG_IMMUTABLE
        )

        // "Stop" action — lets the user kill the logger from the notification
        // shade without needing to open the app, same as StationAlarm's "Stop all".
        val stopIntent = PendingIntent.getService(
            context, 1,
            Intent(context, GpsLoggerService::class.java).apply {
                action = GpsLoggerService.ACTION_STOP
            },
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            else PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return androidx.core.app.NotificationCompat.Builder(context, CH_ONGOING)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("GPS Test Logger")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)   // prevents sound/vibration on every text update
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
            .setContentIntent(tapIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    fun notifyForeground(notif: Notification) {
        nm.notify(FOREGROUND_ID, notif)
    }

    fun cancelForeground() {
        nm.cancel(FOREGROUND_ID)
    }

    fun showWatchdog(title: String, body: String) {
        val tapIntent = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java),
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                PendingIntent.FLAG_MUTABLE
            else PendingIntent.FLAG_IMMUTABLE
        )
        val notif = androidx.core.app.NotificationCompat.Builder(context, CH_WATCHDOG)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW)
            .setContentIntent(tapIntent)
            .build()
        nm.notify(WATCHDOG_ID, notif)
    }

    fun cancelWatchdog() {
        nm.cancel(WATCHDOG_ID)
    }
}
