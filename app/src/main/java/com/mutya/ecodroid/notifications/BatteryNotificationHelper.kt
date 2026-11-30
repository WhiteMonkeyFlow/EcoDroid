package com.mutya.ecodroid.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.R
import com.mutya.ecodroid.network.EcoFlowStatus

class BatteryNotificationHelper(private val context: Context) {
    fun showLowBattery(status: EcoFlowStatus): Boolean {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java)) {
            "Notification service is unavailable"
        }
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.low_battery_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        val channel = manager.getNotificationChannel(CHANNEL_ID)
        if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) ||
            !manager.areNotificationsEnabled() ||
            channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            Log.w(TAG, "Low-battery notification is blocked by system settings or permission")
            return false
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val formattedTime = if (status.remainTimeMinutes >= 60) {
            context.getString(
                R.string.remaining_hours_minutes,
                status.remainTimeMinutes / 60,
                status.remainTimeMinutes % 60,
            )
        } else {
            context.getString(R.string.remaining_minutes, status.remainTimeMinutes)
        }
        val text = context.getString(
            R.string.low_battery_notification,
            status.soc,
            formattedTime,
            status.wattsOutSum,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        return try {
            manager.notify(NOTIFICATION_ID, notification)
            true
        } catch (exception: SecurityException) {
            Log.w(TAG, "Cannot post low-battery notification", exception)
            false
        }
    }

    private companion object {
        const val CHANNEL_ID = "ecoflow_low_battery"
        const val NOTIFICATION_ID = 1
        const val TAG = "BatteryNotification"
    }
}
