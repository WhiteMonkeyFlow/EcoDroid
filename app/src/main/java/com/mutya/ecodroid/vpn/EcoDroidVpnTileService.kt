package com.mutya.ecodroid.vpn

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.data.VpnSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class EcoDroidVpnTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        serviceScope.launch {
            VpnController.syncState(applicationContext)
            refreshTile()
        }
    }

    override fun onClick() {
        super.onClick()
        serviceScope.launch {
            val result = VpnController.toggle(applicationContext)
            refreshTile()
            when (result) {
                is VpnToggleResult.PermissionRequired -> {
                    val intent = Intent(applicationContext, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_AUTO_CONNECT, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    launchActivityFromTile(intent)
                }
                is VpnToggleResult.NotConfigured -> {
                    val intent = Intent(applicationContext, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    launchActivityFromTile(intent)
                }
                else -> Unit
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun launchActivityFromTile(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                applicationContext,
                201,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private suspend fun refreshTile() {
        val tile = qsTile ?: return
        val settings = VpnSettingsRepository(applicationContext).settings.first()
        val uiState = VpnController.uiState.value

        tile.label = settings.profileName.ifBlank { "EcoDroid VPN" }
        tile.state = when {
            !settings.isConfigured -> Tile.STATE_INACTIVE
            uiState.state == VpnConnectionState.CONNECTED -> Tile.STATE_ACTIVE
            uiState.state == VpnConnectionState.CONNECTING -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !settings.isConfigured -> "Не настроен"
                uiState.state == VpnConnectionState.CONNECTED -> "Подключён"
                uiState.state == VpnConnectionState.CONNECTING -> "Подключение…"
                uiState.state == VpnConnectionState.ERROR -> "Ошибка"
                else -> "Выключен"
            }
        }
        tile.updateTile()
    }
}
