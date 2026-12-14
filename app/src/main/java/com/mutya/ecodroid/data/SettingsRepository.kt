package com.mutya.ecodroid.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.mutya.ecodroid.network.EcoFlowStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

enum class ConnectionMode {
    BLE,
    CLOUD_API,
    AUTO;

    companion object {
        fun fromStored(value: String?, hasCloudCredentials: Boolean): ConnectionMode =
            entries.firstOrNull { it.name == value }
                ?: if (hasCloudCredentials) CLOUD_API else BLE
    }
}

data class UserSettings(
    val accessKey: String = "",
    val secretKey: String = "",
    val deviceSn: String = "",
    val apiHost: String = DEFAULT_API_HOST,
    val notificationsEnabled: Boolean = true,
    val powerGridNotifyEnabled: Boolean = true,
    val lastKnownGridOnline: Boolean? = null,
    val lowBatteryThreshold: Int = 20,
    val lowBatteryNotified: Boolean = false,
    val historyStartMillis: Long = 0,
    val isMonitoringEnabled: Boolean = true,
    val autoEcoIdleEnabled: Boolean = true,
    val currentPollIntervalMinutes: Long = 15L,
    val connectionMode: ConnectionMode = ConnectionMode.BLE,
    val bleDeviceAddress: String = "",
    val bleDeviceName: String = "",
    val bleUserId: String = "",
) {
    val isCloudConfigured: Boolean
        get() = accessKey.isNotBlank() && secretKey.isNotBlank() && deviceSn.isNotBlank()

    val isBleConfigured: Boolean
        get() = bleUserId.isNotBlank() && (bleDeviceAddress.isNotBlank() || deviceSn.isNotBlank())

    val usesBle: Boolean
        get() = connectionMode == ConnectionMode.BLE || connectionMode == ConnectionMode.AUTO

    val usesCloud: Boolean
        get() = connectionMode == ConnectionMode.CLOUD_API || connectionMode == ConnectionMode.AUTO

    val isConfiguredForCurrentMode: Boolean
        get() = when (connectionMode) {
            ConnectionMode.BLE -> isBleConfigured
            ConnectionMode.CLOUD_API -> isCloudConfigured
            ConnectionMode.AUTO -> isBleConfigured || isCloudConfigured
        }

    companion object {
        const val DEFAULT_API_HOST = "https://api-e.ecoflow.com"
        const val GLOBAL_API_HOST = "https://api.ecoflow.com"
    }
}

data class SyncSnapshot(
    val lastStatus: EcoFlowStatus? = null,
    val online: Boolean = false,
)

data class GridStateUpdate(
    val previousOnline: Boolean?,
    val notificationsEnabled: Boolean,
)

class SettingsRepository(context: Context) {
    private val dataStore = context.applicationContext.settingsDataStore

    val settings: Flow<UserSettings> = dataStore.data.map { preferences ->
        val accessKey = preferences[ACCESS_KEY] ?: ""
        val secretKey = preferences[SECRET_KEY] ?: ""
        val deviceSn = preferences[DEVICE_SN] ?: ""
        val hasCloud = accessKey.isNotBlank() && secretKey.isNotBlank() && deviceSn.isNotBlank()
        UserSettings(
            accessKey = accessKey,
            secretKey = secretKey,
            deviceSn = deviceSn,
            apiHost = preferences[API_HOST] ?: UserSettings.DEFAULT_API_HOST,
            notificationsEnabled = preferences[NOTIFICATIONS_ENABLED] ?: true,
            powerGridNotifyEnabled = preferences[POWER_GRID_NOTIFY_ENABLED] ?: true,
            lastKnownGridOnline = preferences[LAST_KNOWN_GRID_ONLINE],
            lowBatteryThreshold = preferences[LOW_BATTERY_THRESHOLD] ?: 20,
            lowBatteryNotified = preferences[LOW_BATTERY_NOTIFIED] ?: false,
            historyStartMillis = preferences[HISTORY_START] ?: 0,
            isMonitoringEnabled = preferences[MONITORING_ENABLED] ?: true,
            autoEcoIdleEnabled = preferences[AUTO_ECO_IDLE_ENABLED] ?: true,
            currentPollIntervalMinutes = preferences[POLL_INTERVAL] ?: 15L,
            connectionMode = ConnectionMode.fromStored(preferences[CONNECTION_MODE], hasCloud),
            bleDeviceAddress = preferences[BLE_DEVICE_ADDRESS] ?: "",
            bleDeviceName = preferences[BLE_DEVICE_NAME] ?: "",
            bleUserId = preferences[BLE_USER_ID] ?: "",
        )
    }

    val syncSnapshot: Flow<SyncSnapshot> = dataStore.data.map { preferences ->
        val updatedAt = preferences[LAST_UPDATED]
        SyncSnapshot(
            lastStatus = if (updatedAt != null) {
                EcoFlowStatus(
                    soc = requireNotNull(preferences[LAST_SOC]) { "Missing cached battery charge" },
                    wattsInSum = requireNotNull(preferences[LAST_WATTS_IN]) { "Missing cached input power" },
                    wattsOutSum = requireNotNull(preferences[LAST_WATTS_OUT]) { "Missing cached output power" },
                    remainTimeMinutes = requireNotNull(preferences[LAST_REMAINING]) { "Missing cached remaining time" },
                    temperatureCelsius = preferences[LAST_TEMPERATURE],
                    isOnline = preferences[LAST_ONLINE] ?: false,
                    updatedAtMillis = updatedAt,
                )
            } else {
                null
            },
            online = preferences[LAST_ONLINE] ?: false,
        )
    }

    suspend fun updateConnectionMode(mode: ConnectionMode) {
        dataStore.edit { preferences ->
            preferences[CONNECTION_MODE] = mode.name
        }
    }

    suspend fun updateBleConfig(
        deviceAddress: String,
        deviceName: String,
        deviceSn: String,
        userId: String,
    ) {
        dataStore.edit { preferences ->
            val previousSn = preferences[DEVICE_SN] ?: ""
            val previousAddr = preferences[BLE_DEVICE_ADDRESS] ?: ""
            val previousUserId = preferences[BLE_USER_ID] ?: ""
            val targetChanged = (deviceSn.isNotBlank() && previousSn.isNotBlank() && previousSn != deviceSn) ||
                (deviceAddress.isNotBlank() && previousAddr.isNotBlank() && previousAddr != deviceAddress)
            if (targetChanged) {
                preferences[HISTORY_START] = System.currentTimeMillis()
            }
            if (targetChanged || previousUserId != userId) {
                preferences[LOW_BATTERY_NOTIFIED] = false
                preferences.remove(LAST_KNOWN_GRID_ONLINE)
                preferences[LAST_ONLINE] = false
            }
            preferences[BLE_DEVICE_ADDRESS] = deviceAddress
            preferences[BLE_DEVICE_NAME] = deviceName
            if (deviceSn.isNotBlank()) {
                preferences[DEVICE_SN] = deviceSn
            }
            preferences[BLE_USER_ID] = userId
        }
    }

    suspend fun updateCredentials(
        accessKey: String,
        secretKey: String,
        deviceSn: String,
        apiHost: String,
    ) {
        require(apiHost == UserSettings.DEFAULT_API_HOST || apiHost == UserSettings.GLOBAL_API_HOST) {
            "Unsupported EcoFlow API host"
        }
        dataStore.edit { preferences ->
            if (preferences[DEVICE_SN] != deviceSn || preferences[API_HOST] != apiHost) {
                preferences[HISTORY_START] = System.currentTimeMillis()
            }
            if (preferences[DEVICE_SN] != deviceSn || preferences[API_HOST] != apiHost ||
                preferences[ACCESS_KEY] != accessKey || preferences[SECRET_KEY] != secretKey
            ) {
                preferences[LOW_BATTERY_NOTIFIED] = false
                preferences.remove(LAST_KNOWN_GRID_ONLINE)
                preferences.remove(LAST_UPDATED)
                preferences[LAST_ONLINE] = false
            }
            preferences[ACCESS_KEY] = accessKey
            preferences[SECRET_KEY] = secretKey
            preferences[DEVICE_SN] = deviceSn
            preferences[API_HOST] = apiHost
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[NOTIFICATIONS_ENABLED] = enabled }
    }

    suspend fun setPowerGridNotifyEnabled(enabled: Boolean) {
        dataStore.edit { it[POWER_GRID_NOTIFY_ENABLED] = enabled }
    }

    suspend fun updateGridState(online: Boolean, expected: UserSettings): GridStateUpdate? {
        var update: GridStateUpdate? = null
        dataStore.edit { preferences ->
            if ((preferences[MONITORING_ENABLED] ?: true) && matchesTarget(preferences, expected)) {
                update = GridStateUpdate(
                    previousOnline = preferences[LAST_KNOWN_GRID_ONLINE],
                    notificationsEnabled = preferences[POWER_GRID_NOTIFY_ENABLED] ?: true,
                )
                preferences[LAST_KNOWN_GRID_ONLINE] = online
            }
        }
        return update
    }

    suspend fun setLowBatteryThreshold(threshold: Int) {
        require(threshold in 5..50) { "Low battery threshold must be between 5 and 50" }
        dataStore.edit { it[LOW_BATTERY_THRESHOLD] = threshold }
    }

    suspend fun setLowBatteryNotified(notified: Boolean) {
        dataStore.edit { it[LOW_BATTERY_NOTIFIED] = notified }
    }

    suspend fun resetLowBatteryNotified() = setLowBatteryNotified(false)

    suspend fun setMonitoringEnabled(enabled: Boolean) {
        dataStore.edit { it[MONITORING_ENABLED] = enabled }
    }

    suspend fun setAutoEcoIdleEnabled(enabled: Boolean) {
        dataStore.edit { it[AUTO_ECO_IDLE_ENABLED] = enabled }
    }

    suspend fun setCurrentPollIntervalMinutes(minutes: Long) {
        require(minutes == 15L || minutes == 60L) { "Unsupported polling interval" }
        dataStore.edit { it[POLL_INTERVAL] = minutes }
    }

    suspend fun saveSyncStatus(status: EcoFlowStatus, expected: UserSettings): Boolean {
        var saved = false
        dataStore.edit { preferences ->
            if (matchesTarget(preferences, expected)) {
                preferences[LAST_SOC] = status.soc
                preferences[LAST_WATTS_IN] = status.wattsInSum
                preferences[LAST_WATTS_OUT] = status.wattsOutSum
                preferences[LAST_REMAINING] = status.remainTimeMinutes
                if (status.temperatureCelsius == null) {
                    preferences.remove(LAST_TEMPERATURE)
                } else {
                    preferences[LAST_TEMPERATURE] = status.temperatureCelsius
                }
                preferences[LAST_UPDATED] = status.updatedAtMillis
                preferences[LAST_ONLINE] = true
                saved = true
            }
        }
        return saved
    }

    suspend fun markSyncFailed(expected: UserSettings) {
        dataStore.edit { preferences ->
            if (matchesTarget(preferences, expected)) {
                preferences[LAST_ONLINE] = false
            }
        }
    }

    private fun matchesTarget(
        preferences: androidx.datastore.preferences.core.Preferences,
        expected: UserSettings,
    ): Boolean {
        val currentSn = preferences[DEVICE_SN] ?: ""
        val currentAddr = preferences[BLE_DEVICE_ADDRESS] ?: ""
        val currentUserId = preferences[BLE_USER_ID] ?: ""
        val currentAccess = preferences[ACCESS_KEY] ?: ""
        val currentSecret = preferences[SECRET_KEY] ?: ""
        val currentHost = preferences[API_HOST] ?: UserSettings.DEFAULT_API_HOST
        return currentSn == expected.deviceSn &&
            currentAddr == expected.bleDeviceAddress &&
            currentUserId == expected.bleUserId &&
            currentAccess == expected.accessKey &&
            currentSecret == expected.secretKey &&
            currentHost == expected.apiHost
    }

    private companion object {
        val ACCESS_KEY = stringPreferencesKey("access_key")
        val SECRET_KEY = stringPreferencesKey("secret_key")
        val DEVICE_SN = stringPreferencesKey("device_sn")
        val API_HOST = stringPreferencesKey("api_host")
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val BLE_DEVICE_ADDRESS = stringPreferencesKey("ble_device_address")
        val BLE_DEVICE_NAME = stringPreferencesKey("ble_device_name")
        val BLE_USER_ID = stringPreferencesKey("ble_user_id")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val POWER_GRID_NOTIFY_ENABLED = booleanPreferencesKey("power_grid_notify_enabled")
        val LAST_KNOWN_GRID_ONLINE = booleanPreferencesKey("last_known_grid_online")
        val LOW_BATTERY_THRESHOLD = intPreferencesKey("low_battery_threshold")
        val LOW_BATTERY_NOTIFIED = booleanPreferencesKey("low_battery_notified")
        val LAST_ONLINE = booleanPreferencesKey("last_online")
        val LAST_UPDATED = longPreferencesKey("last_updated")
        val HISTORY_START = longPreferencesKey("history_start")
        val LAST_SOC = intPreferencesKey("last_soc")
        val LAST_WATTS_IN = intPreferencesKey("last_watts_in")
        val LAST_WATTS_OUT = intPreferencesKey("last_watts_out")
        val LAST_REMAINING = intPreferencesKey("last_remaining")
        val LAST_TEMPERATURE = intPreferencesKey("last_temperature")
        val MONITORING_ENABLED = booleanPreferencesKey("monitoring_enabled")
        val AUTO_ECO_IDLE_ENABLED = booleanPreferencesKey("auto_eco_idle_enabled")
        val POLL_INTERVAL = longPreferencesKey("poll_interval_minutes")
    }
}
