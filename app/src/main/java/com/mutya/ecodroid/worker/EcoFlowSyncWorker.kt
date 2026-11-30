package com.mutya.ecodroid.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.data.BatteryHistoryDb
import com.mutya.ecodroid.data.BatteryRecord
import com.mutya.ecodroid.data.SettingsRepository
import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowApiClient
import com.mutya.ecodroid.network.EcoFlowStatus
import com.mutya.ecodroid.notifications.BatteryNotificationHelper
import com.mutya.ecodroid.widget.EcoFlowWidget
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class EcoFlowSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = syncMutex.withLock {
        try {
            val repository = SettingsRepository(applicationContext)
            val settings = repository.settings.first()
            if (settings.accessKey.isBlank() || settings.secretKey.isBlank() || settings.deviceSn.isBlank()) {
                EcoFlowWidget().updateAll(applicationContext)
                return@withLock Result.success()
            }
            val result = EcoFlowApiClient().fetchDeviceQuota(
                settings.accessKey,
                settings.secretKey,
                settings.deviceSn,
                settings.apiHost,
            )
            val status = result.getOrElse {
                Log.w(TAG, "EcoFlow quota fetch failed", it)
                repository.markSyncFailed(settings)
                EcoFlowWidget().updateAll(applicationContext)
                return@withLock Result.retry()
            }
            if (!status.isOnline) {
                Log.w(TAG, "EcoFlow returned no device data")
                repository.markSyncFailed(settings)
                EcoFlowWidget().updateAll(applicationContext)
                return@withLock Result.retry()
            }
            val currentSettings = repository.settings.first()
            if (settings.accessKey != currentSettings.accessKey ||
                settings.secretKey != currentSettings.secretKey ||
                settings.deviceSn != currentSettings.deviceSn ||
                settings.apiHost != currentSettings.apiHost
            ) {
                Log.i(TAG, "EcoFlow settings changed during sync; discarding stale data")
                return@withLock Result.success()
            }
            if (!repository.saveSyncStatus(status, settings)) {
                Log.i(TAG, "EcoFlow settings changed during sync; discarding stale data")
                return@withLock Result.success()
            }
            BatteryHistoryDb.getInstance(applicationContext).batteryHistoryDao().recordAndPrune(
                BatteryRecord(
                    timestampMillis = status.updatedAtMillis,
                    soc = status.soc,
                    wattsIn = status.wattsInSum,
                    wattsOut = status.wattsOutSum,
                    remainMinutes = status.remainTimeMinutes,
                ),
            )
            when (lowBatteryAction(currentSettings, status)) {
                BatteryAlertAction.RESET -> repository.resetLowBatteryNotified()
                BatteryAlertAction.NOTIFY -> {
                    if (BatteryNotificationHelper(applicationContext).showLowBattery(status)) {
                        repository.setLowBatteryNotified(true)
                    }
                }
                BatteryAlertAction.NONE -> Unit
            }

            EcoFlowWidget().updateAll(applicationContext)
            Result.success()
        } catch (exception: IOException) {
            Log.w(TAG, "Failed to read or update EcoFlow settings", exception)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "EcoFlowSyncWorker"
        private const val PERIODIC_WORK_NAME = "ecoflow_periodic_sync"
        private val syncMutex = Mutex()
        private val networkConstraint = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedulePeriodicSync(context: Context) {
            val request = PeriodicWorkRequestBuilder<EcoFlowSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(networkConstraint)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun triggerImmediateSync(context: Context) {
            val request = OneTimeWorkRequestBuilder<EcoFlowSyncWorker>()
                .setConstraints(networkConstraint)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }
    }
}

internal enum class BatteryAlertAction { NOTIFY, RESET, NONE }

internal fun lowBatteryAction(settings: UserSettings, status: EcoFlowStatus): BatteryAlertAction =
    when {
        status.soc >= settings.lowBatteryThreshold + 5 && settings.lowBatteryNotified ->
            BatteryAlertAction.RESET
        settings.notificationsEnabled && !settings.lowBatteryNotified &&
            status.soc <= settings.lowBatteryThreshold && status.wattsInSum == 0 ->
            BatteryAlertAction.NOTIFY
        else -> BatteryAlertAction.NONE
    }
