package com.movelock.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** App-limit warning notifications. */
object Notifier {
    private const val CHANNEL = "app_limits"

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun show(context: Context, alert: UsageLockRules.Alert) {
        if (!canNotify(context)) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val (title, text) = when (alert.kind) {
            UsageLockRules.AlertKind.WARNING ->
                context.getString(R.string.notif_warning_title, alert.label, alert.minutesLeft) to
                    context.getString(R.string.notif_warning_text)
            UsageLockRules.AlertKind.REACHED ->
                context.getString(R.string.notif_reached_title, alert.label) to
                    context.getString(R.string.notif_reached_text)
            UsageLockRules.AlertKind.NIGHT_SOON ->
                context.getString(R.string.notif_night_title) to
                    context.getString(R.string.notif_night_text)
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(alert.key.hashCode(), n) }
    }
}
