package com.mutya.ecodroid.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vpnSettingsDataStore by preferencesDataStore(name = "vpn_settings")

data class VpnSettings(
    val profileName: String = DEFAULT_PROFILE_NAME,
    val configText: String = "",
    val autoDisconnectMinutes: Int = DEFAULT_AUTO_DISCONNECT_MINUTES,
) {
    val isConfigured: Boolean
        get() = configText.isNotBlank()

    companion object {
        const val DEFAULT_PROFILE_NAME = "Germany MVPS"
        const val DEFAULT_AUTO_DISCONNECT_MINUTES = 30
    }
}

data class ParsedVpnConfig(
    val config: Config,
    val endpoint: String,
    val address: String,
    val dns: String,
)

fun parseWireGuardConfig(rawText: String): Result<ParsedVpnConfig> = runCatching {
    val normalized = rawText.replace("\r\n", "\n").trim()
    require(normalized.isNotBlank()) { "Конфигурация WireGuard пуста" }
    val config = Config.parse(BufferedReader(StringReader(normalized)))
    val endpoint = config.peers.firstOrNull()?.endpoint?.map { it.toString() }?.orElse("—") ?: "—"
    val address = config.`interface`.addresses.joinToString(", ") { it.toString() }.ifBlank { "—" }
    val dns = config.`interface`.dnsServers.joinToString(", ") { it.hostAddress ?: it.toString() }.ifBlank { "—" }
    ParsedVpnConfig(
        config = config,
        endpoint = endpoint,
        address = address,
        dns = dns,
    )
}

class VpnSettingsRepository(context: Context) {
    private val dataStore = context.applicationContext.vpnSettingsDataStore

    val settings: Flow<VpnSettings> = dataStore.data.map { prefs ->
        VpnSettings(
            profileName = prefs[PROFILE_NAME]?.ifBlank { VpnSettings.DEFAULT_PROFILE_NAME }
                ?: VpnSettings.DEFAULT_PROFILE_NAME,
            configText = prefs[CONFIG_TEXT] ?: "",
            autoDisconnectMinutes = prefs[AUTO_DISCONNECT_MINUTES]
                ?: VpnSettings.DEFAULT_AUTO_DISCONNECT_MINUTES,
        )
    }

    suspend fun saveConfig(profileName: String, configText: String) {
        val cleanedName = profileName.trim().ifBlank { VpnSettings.DEFAULT_PROFILE_NAME }
        val cleanedConfig = configText.replace("\r\n", "\n").trim()
        if (cleanedConfig.isNotBlank()) {
            parseWireGuardConfig(cleanedConfig).getOrThrow()
        }
        dataStore.edit { prefs ->
            prefs[PROFILE_NAME] = cleanedName
            prefs[CONFIG_TEXT] = cleanedConfig
        }
    }

    suspend fun setAutoDisconnectMinutes(minutes: Int) {
        require(minutes in listOf(0, 15, 30, 60)) { "Unsupported auto-disconnect duration" }
        dataStore.edit { prefs ->
            prefs[AUTO_DISCONNECT_MINUTES] = minutes
        }
    }

    suspend fun clearConfig() {
        dataStore.edit { prefs ->
            prefs.remove(CONFIG_TEXT)
        }
    }

    private companion object {
        val PROFILE_NAME = stringPreferencesKey("vpn_profile_name")
        val CONFIG_TEXT = stringPreferencesKey("vpn_config_text")
        val AUTO_DISCONNECT_MINUTES = androidx.datastore.preferences.core.intPreferencesKey("vpn_auto_disconnect_minutes")
    }
}
