package com.mutya.ecodroid.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.ble.BleConnectionPhase
import com.mutya.ecodroid.ble.EcoFlowBleMonitorService
import com.mutya.ecodroid.data.BatteryHistoryDb
import com.mutya.ecodroid.data.BatteryRecord
import com.mutya.ecodroid.data.ConnectionMode
import com.mutya.ecodroid.data.SettingsRepository
import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowApiClient
import com.mutya.ecodroid.network.EcoFlowStatus
import com.mutya.ecodroid.notifications.BatteryNotificationHelper
import com.mutya.ecodroid.notifications.GridPowerNotificationHelper
import com.mutya.ecodroid.widget.EcoFlowWidget
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class EcoFlowSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = syncMutex.withLock {
        try {
            val repository = SettingsRepository(applicationContext)
            val settings = repository.settings.first()
            if (!settings.isMonitoringEnabled) {
                cancelPeriodicIfDisabled(applicationContext)
                EcoFlowBleMonitorService.stop(applicationContext)
                EcoFlowWidget().updateAll(applicationContext)
                return@withLock Result.success()
            }
            if (!settings.usesCloud || !settings.isCloudConfigured) {
                if (!settings.usesCloud) {
                    WorkManager.getInstance(applicationContext)
                        .cancelUniqueWork(PERIODIC_WORK_NAME).awaitCompletion()
                }
                EcoFlowWidget().updateAll(applicationContext)
                return@withLock Result.success()
            }
            if (settings.connectionMode == ConnectionMode.AUTO &&
                EcoFlowBleMonitorService.connectionState.value.phase == BleConnectionPhase.CONNECTED
            ) {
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
            if (!currentSettings.isMonitoringEnabled ||
                settings.accessKey != currentSettings.accessKey ||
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
            val isGridOnline = gridOnlineForStatus(status)
            if (isGridOnline != null) {
                val gridUpdate = repository.updateGridState(isGridOnline, settings)
                if (gridUpdate == null) {
                    Log.i(TAG, "EcoFlow settings changed during sync; discarding stale data")
                    return@withLock Result.success()
                }
                when (gridAlertAction(gridUpdate.notificationsEnabled, gridUpdate.previousOnline, isGridOnline)) {
                    GridAlertAction.LOST -> GridPowerNotificationHelper(applicationContext).show(status, false)
                    GridAlertAction.RESTORED -> GridPowerNotificationHelper(applicationContext).show(status, true)
                    GridAlertAction.NONE -> Unit
                }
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
            updateIntervalForStatus(applicationContext, settings, status)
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
        private const val IMMEDIATE_WORK_TAG = "ecoflow_immediate_sync"
        private val syncMutex = Mutex()
        private val scheduleMutex = Mutex()
        private val networkConstraint = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        suspend fun schedulePeriodicSync(context: Context) = scheduleMutex.withLock {
            val settings = SettingsRepository(context).settings.first()
            if (settings.isMonitoringEnabled && settings.usesCloud && settings.isCloudConfigured) {
                enqueuePeriodic(context, settings.currentPollIntervalMinutes, ExistingPeriodicWorkPolicy.UPDATE)
            } else {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(PERIODIC_WORK_NAME).awaitCompletion()
            }
        }

        suspend fun setMonitoringEnabled(context: Context, enabled: Boolean) = scheduleMutex.withLock {
            val repository = SettingsRepository(context)
            repository.setMonitoringEnabled(enabled)
            val settings = repository.settings.first()
            val manager = WorkManager.getInstance(context.applicationContext)
            if (enabled) {
                if (settings.usesCloud && settings.isCloudConfigured) {
                    repository.setCurrentPollIntervalMinutes(15L)
                    enqueuePeriodic(context, 15L, ExistingPeriodicWorkPolicy.UPDATE)
                    triggerImmediateSync(context)
                }
                EcoFlowBleMonitorService.syncServiceState(context, settings, reconnect = true)
            } else {
                manager.cancelUniqueWork(PERIODIC_WORK_NAME).awaitCompletion()
                manager.cancelAllWorkByTag(IMMEDIATE_WORK_TAG).awaitCompletion()
                EcoFlowBleMonitorService.stop(context)
            }
        }

        suspend fun setAutoEcoIdleEnabled(context: Context, enabled: Boolean) = scheduleMutex.withLock {
            val repository = SettingsRepository(context)
            repository.setAutoEcoIdleEnabled(enabled)
            val settings = repository.settings.first()
            if (settings.isMonitoringEnabled && settings.usesCloud && settings.isCloudConfigured) {
                if (!enabled) {
                    enqueuePeriodic(context, 15L, ExistingPeriodicWorkPolicy.UPDATE)
                    repository.setCurrentPollIntervalMinutes(15L)
                }
                triggerImmediateSync(context)
            }
        }

        private suspend fun cancelPeriodicIfDisabled(context: Context) = scheduleMutex.withLock {
            if (!SettingsRepository(context).settings.first().isMonitoringEnabled) {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(PERIODIC_WORK_NAME).awaitCompletion()
            }
        }

        private suspend fun updateIntervalForStatus(context: Context, expected: UserSettings, status: EcoFlowStatus) =
            scheduleMutex.withLock {
                val repository = SettingsRepository(context)
                val settings = repository.settings.first()
                if (settings.isMonitoringEnabled && settings.accessKey == expected.accessKey &&
                    settings.secretKey == expected.secretKey && settings.deviceSn == expected.deviceSn &&
                    settings.apiHost == expected.apiHost
                ) {
                    val interval = pollIntervalForStatus(settings.autoEcoIdleEnabled, status)
                    if (settings.currentPollIntervalMinutes != interval) {
                        enqueuePeriodic(context, interval, ExistingPeriodicWorkPolicy.UPDATE)
                        repository.setCurrentPollIntervalMinutes(interval)
                    }
                }
            }

        private suspend fun enqueuePeriodic(context: Context, interval: Long, policy: ExistingPeriodicWorkPolicy) {
            val request = PeriodicWorkRequestBuilder<EcoFlowSyncWorker>(interval, TimeUnit.MINUTES)
                .setConstraints(networkConstraint)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, policy, request).awaitCompletion()
        }

        suspend fun triggerImmediateSync(context: Context) {
            val request = OneTimeWorkRequestBuilder<EcoFlowSyncWorker>()
                .setConstraints(networkConstraint)
                .addTag(IMMEDIATE_WORK_TAG)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueue(request).awaitCompletion()
        }
    }
}

private suspend fun Operation.awaitCompletion() = withContext(Dispatchers.IO) {
    try {
        result.get()
    } catch (exception: ExecutionException) {
        throw IOException("WorkManager could not update the sync schedule", exception.cause ?: exception)
    }
}

private fun isFullBatteryStandby(status: EcoFlowStatus): Boolean =
    status.soc >= 98 && status.wattsInSum == 0 && status.wattsOutSum == 0

internal fun pollIntervalForStatus(autoEcoIdleEnabled: Boolean, status: EcoFlowStatus): Long =
    if (autoEcoIdleEnabled && isFullBatteryStandby(status)) 60L else 15L

internal fun gridOnlineForStatus(status: EcoFlowStatus): Boolean? =
    if (isFullBatteryStandby(status)) null else status.wattsInSum > 0

internal enum class GridAlertAction { LOST, RESTORED, NONE }

internal fun gridAlertAction(enabled: Boolean, previousOnline: Boolean?, online: Boolean): GridAlertAction =
    when {
        !enabled || previousOnline == null || previousOnline == online -> GridAlertAction.NONE
        online -> GridAlertAction.RESTORED
        else -> GridAlertAction.LOST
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
