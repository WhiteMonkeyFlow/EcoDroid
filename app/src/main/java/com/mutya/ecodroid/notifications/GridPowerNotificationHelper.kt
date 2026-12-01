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

class GridPowerNotificationHelper(private val context: Context) {
    fun show(status: EcoFlowStatus, online: Boolean) {
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java)) {
            "Notification service is unavailable"
        }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.grid_power_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val channel = manager.getNotificationChannel(CHANNEL_ID)
        if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) ||
            !manager.areNotificationsEnabled() ||
            channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            Log.w(TAG, "Grid power notification is blocked by system settings or permission")
            return
        }

        val title = context.getString(if (online) R.string.grid_power_restored_title else R.string.grid_power_lost_title)
        val text = if (online) {
            context.getString(R.string.grid_power_restored, status.wattsInSum, status.soc)
        } else {
            context.getString(R.string.grid_power_lost, status.soc, status.wattsOutSum)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(if (online) RESTORED_NOTIFICATION_ID else LOST_NOTIFICATION_ID, notification)
        } catch (exception: SecurityException) {
            Log.w(TAG, "Cannot post grid power notification", exception)
        }
    }

    private companion object {
        const val CHANNEL_ID = "grid_power_alerts"
        const val LOST_NOTIFICATION_ID = 2
        const val RESTORED_NOTIFICATION_ID = 3
        const val TAG = "GridPowerNotification"
    }
}
