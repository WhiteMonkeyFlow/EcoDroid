package com.mutya.ecodroid.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.TileService
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.data.VpnSettingsRepository
import com.mutya.ecodroid.data.parseWireGuardConfig
import com.mutya.ecodroid.widget.VpnWidget
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class VpnConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

data class VpnUiState(
    val state: VpnConnectionState = VpnConnectionState.DISCONNECTED,
    val profileName: String = "",
    val endpoint: String = "",
    val connectedSinceMillis: Long? = null,
    val disconnectAtMillis: Long? = null,
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val errorMessage: String? = null,
) {
    val isConnected: Boolean
        get() = state == VpnConnectionState.CONNECTED

    val isBusy: Boolean
        get() = state == VpnConnectionState.CONNECTING
}

sealed interface VpnToggleResult {
    data object Success : VpnToggleResult
    data class PermissionRequired(val intent: Intent) : VpnToggleResult
    data object NotConfigured : VpnToggleResult
    data class Failed(val message: String) : VpnToggleResult
}

object VpnController {
    private const val TAG = "VpnController"
    private const val TUNNEL_NAME = "ecodroid"
    private const val AUTO_DISCONNECT_REQUEST_CODE = 401

    private val mutex = Mutex()
    private val timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var backend: GoBackend? = null

    @Volatile
    private var autoDisconnectJob: Job? = null

    private val _uiState = MutableStateFlow(VpnUiState())
    val uiState: StateFlow<VpnUiState> = _uiState.asStateFlow()

    private val tunnel = object : Tunnel {
        override fun getName(): String = TUNNEL_NAME

        override fun onStateChange(newState: Tunnel.State) {
            val current = _uiState.value
            val mapped = when (newState) {
                Tunnel.State.UP -> VpnConnectionState.CONNECTED
                Tunnel.State.DOWN -> VpnConnectionState.DISCONNECTED
                Tunnel.State.TOGGLE -> current.state
            }
            if (mapped == VpnConnectionState.DISCONNECTED) {
                autoDisconnectJob?.cancel()
                autoDisconnectJob = null
            }
            _uiState.value = current.copy(
                state = mapped,
                connectedSinceMillis = if (mapped == VpnConnectionState.CONNECTED) {
                    current.connectedSinceMillis ?: System.currentTimeMillis()
                } else {
                    null
                },
                disconnectAtMillis = if (mapped == VpnConnectionState.CONNECTED) current.disconnectAtMillis else null,
                rxBytes = if (mapped == VpnConnectionState.CONNECTED) current.rxBytes else 0L,
                txBytes = if (mapped == VpnConnectionState.CONNECTED) current.txBytes else 0L,
                errorMessage = if (mapped == VpnConnectionState.CONNECTED) null else current.errorMessage,
            )
        }
    }

    private fun getBackend(context: Context): GoBackend {
        return backend ?: synchronized(this) {
            backend ?: GoBackend(context.applicationContext).also { backend = it }
        }
    }

    fun isTunnelUp(context: Context): Boolean = try {
        getBackend(context).getState(tunnel) == Tunnel.State.UP
    } catch (_: Exception) {
        false
    }

    suspend fun syncState(context: Context) {
        val appContext = context.applicationContext
        val up = withContext(Dispatchers.IO) { isTunnelUp(appContext) }
        val settings = VpnSettingsRepository(appContext).settings.first()
        val parsed = parseWireGuardConfig(settings.configText, settings.adGuardDnsEnabled).getOrNull()
        val current = _uiState.value
        _uiState.value = current.copy(
            state = if (up) VpnConnectionState.CONNECTED else VpnConnectionState.DISCONNECTED,
            profileName = settings.profileName,
            endpoint = parsed?.endpoint ?: current.endpoint,
            connectedSinceMillis = if (up) current.connectedSinceMillis ?: System.currentTimeMillis() else null,
            disconnectAtMillis = if (up) current.disconnectAtMillis else null,
            rxBytes = if (up) current.rxBytes else 0L,
            txBytes = if (up) current.txBytes else 0L,
        )
        notifySystemSurfaces(appContext)
    }

    suspend fun refreshStatistics(context: Context) {
        val appContext = context.applicationContext
        if (_uiState.value.state != VpnConnectionState.CONNECTED) return
        val stats = withContext(Dispatchers.IO) {
            runCatching {
                val b = getBackend(appContext)
                if (b.getState(tunnel) != Tunnel.State.UP) return@runCatching null
                b.getStatistics(tunnel)
            }.getOrNull()
        }
        if (stats == null) {
            if (!withContext(Dispatchers.IO) { isTunnelUp(appContext) }) {
                cancelAutoDisconnect(appContext)
                _uiState.value = _uiState.value.copy(
                    state = VpnConnectionState.DISCONNECTED,
                    connectedSinceMillis = null,
                    disconnectAtMillis = null,
                    rxBytes = 0L,
                    txBytes = 0L,
                )
                notifySystemSurfaces(appContext)
            }
            return
        }
        _uiState.value = _uiState.value.copy(
            rxBytes = stats.totalRx(),
            txBytes = stats.totalTx(),
        )
    }

    suspend fun connect(context: Context): VpnToggleResult = mutex.withLock {
        val appContext = context.applicationContext
        val settings = VpnSettingsRepository(appContext).settings.first()
        if (!settings.isConfigured) {
            return@withLock VpnToggleResult.NotConfigured
        }
        val parsed = parseWireGuardConfig(settings.configText, settings.adGuardDnsEnabled).getOrElse { error ->
            val msg = error.localizedMessage ?: "Некорректная конфигурация WireGuard"
            _uiState.value = _uiState.value.copy(state = VpnConnectionState.ERROR, errorMessage = msg)
            notifySystemSurfaces(appContext)
            return@withLock VpnToggleResult.Failed(msg)
        }

        val prepareIntent = VpnService.prepare(appContext)
        if (prepareIntent != null) {
            return@withLock VpnToggleResult.PermissionRequired(prepareIntent)
        }

        _uiState.value = VpnUiState(
            state = VpnConnectionState.CONNECTING,
            profileName = settings.profileName,
            endpoint = parsed.endpoint,
        )
        notifySystemSurfaces(appContext)

        return@withLock try {
            withContext(Dispatchers.IO) {
                getBackend(appContext).setState(tunnel, Tunnel.State.UP, parsed.config)
            }
            val now = System.currentTimeMillis()
            val disconnectAt = if (settings.autoDisconnectMinutes > 0) {
                now + settings.autoDisconnectMinutes * 60_000L
            } else {
                null
            }
            _uiState.value = VpnUiState(
                state = VpnConnectionState.CONNECTED,
                profileName = settings.profileName,
                endpoint = parsed.endpoint,
                connectedSinceMillis = now,
                disconnectAtMillis = disconnectAt,
            )
            if (disconnectAt != null) {
                scheduleAutoDisconnect(appContext, disconnectAt)
            } else {
                cancelAutoDisconnect(appContext)
            }
            notifySystemSurfaces(appContext)
            VpnToggleResult.Success
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to bring WireGuard tunnel UP", exception)
            cancelAutoDisconnect(appContext)
            val msg = exception.localizedMessage ?: "Не удалось подключиться к VPN"
            _uiState.value = VpnUiState(
                state = VpnConnectionState.ERROR,
                profileName = settings.profileName,
                endpoint = parsed.endpoint,
                errorMessage = msg,
            )
            notifySystemSurfaces(appContext)
            VpnToggleResult.Failed(msg)
        }
    }

    suspend fun setAdGuardDnsEnabled(context: Context, enabled: Boolean): VpnToggleResult = mutex.withLock {
        val appContext = context.applicationContext
        val repository = VpnSettingsRepository(appContext)
        repository.setAdGuardDnsEnabled(enabled)

        val wasUp = withContext(Dispatchers.IO) { isTunnelUp(appContext) }
        if (!wasUp) return@withLock VpnToggleResult.Success

        val settings = repository.settings.first()
        val parsed = parseWireGuardConfig(settings.configText, enabled).getOrElse { error ->
            return@withLock VpnToggleResult.Failed(error.localizedMessage ?: "Ошибка конфига")
        }
        val previous = _uiState.value
        return@withLock try {
            withContext(Dispatchers.IO) {
                val b = getBackend(appContext)
                b.setState(tunnel, Tunnel.State.DOWN, null)
                b.setState(tunnel, Tunnel.State.UP, parsed.config)
            }
            _uiState.value = previous.copy(
                state = VpnConnectionState.CONNECTED,
                endpoint = parsed.endpoint,
                errorMessage = null,
            )
            notifySystemSurfaces(appContext)
            VpnToggleResult.Success
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to apply AdGuard DNS on active tunnel", exception)
            val msg = exception.localizedMessage ?: "Не удалось применить AdGuard DNS"
            _uiState.value = previous.copy(state = VpnConnectionState.ERROR, errorMessage = msg)
            notifySystemSurfaces(appContext)
            VpnToggleResult.Failed(msg)
        }
    }

    suspend fun disconnect(context: Context): VpnToggleResult = mutex.withLock {
        val appContext = context.applicationContext
        cancelAutoDisconnect(appContext)
        val current = _uiState.value
        return@withLock try {
            withContext(Dispatchers.IO) {
                getBackend(appContext).setState(tunnel, Tunnel.State.DOWN, null)
            }
            _uiState.value = current.copy(
                state = VpnConnectionState.DISCONNECTED,
                connectedSinceMillis = null,
                disconnectAtMillis = null,
                rxBytes = 0L,
                txBytes = 0L,
                errorMessage = null,
            )
            notifySystemSurfaces(appContext)
            VpnToggleResult.Success
        } catch (exception: Exception) {
            Log.e(TAG, "Failed to bring WireGuard tunnel DOWN", exception)
            val msg = exception.localizedMessage ?: "Не удалось отключить VPN"
            _uiState.value = current.copy(state = VpnConnectionState.ERROR, errorMessage = msg)
            notifySystemSurfaces(appContext)
            VpnToggleResult.Failed(msg)
        }
    }

    suspend fun extendAutoDisconnect(context: Context, extraMinutes: Int = 30) {
        val appContext = context.applicationContext
        val current = _uiState.value
        if (current.state != VpnConnectionState.CONNECTED) return
        val base = maxOf(current.disconnectAtMillis ?: System.currentTimeMillis(), System.currentTimeMillis())
        val nextAt = base + extraMinutes * 60_000L
        _uiState.value = current.copy(disconnectAtMillis = nextAt)
        scheduleAutoDisconnect(appContext, nextAt)
        notifySystemSurfaces(appContext)
    }

    suspend fun disconnectIfTimerExpired(context: Context) {
        val appContext = context.applicationContext
        val target = _uiState.value.disconnectAtMillis
        val now = System.currentTimeMillis()
        if (target == null || now + 1_000L >= target) {
            if (withContext(Dispatchers.IO) { isTunnelUp(appContext) }) {
                Log.i(TAG, "Auto-disconnect timer expired; turning VPN off")
                disconnect(appContext)
            }
        }
    }

    suspend fun toggle(context: Context): VpnToggleResult {
        val up = withContext(Dispatchers.IO) { isTunnelUp(context.applicationContext) }
        return if (up) disconnect(context) else connect(context)
    }

    suspend fun toggleFromBackground(context: Context) {
        val appContext = context.applicationContext
        when (toggle(appContext)) {
            is VpnToggleResult.PermissionRequired -> {
                val intent = Intent(appContext, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_AUTO_CONNECT, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                appContext.startActivity(intent)
            }
            is VpnToggleResult.NotConfigured -> {
                val intent = Intent(appContext, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                appContext.startActivity(intent)
            }
            else -> Unit
        }
    }

    private fun scheduleAutoDisconnect(appContext: Context, disconnectAtMillis: Long) {
        cancelAutoDisconnect(appContext)
        val delayMs = (disconnectAtMillis - System.currentTimeMillis()).coerceAtLeast(1_000L)
        autoDisconnectJob = timerScope.launch {
            delay(delayMs)
            disconnectIfTimerExpired(appContext)
        }
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        if (alarmManager != null) {
            val pi = autoDisconnectPendingIntent(appContext)
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, disconnectAtMillis, pi)
            }
        }
    }

    private fun cancelAutoDisconnect(appContext: Context) {
        autoDisconnectJob?.cancel()
        autoDisconnectJob = null
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        if (alarmManager != null) {
            runCatching {
                alarmManager.cancel(autoDisconnectPendingIntent(appContext))
            }
        }
    }

    private fun autoDisconnectPendingIntent(appContext: Context): PendingIntent {
        val intent = Intent(appContext, VpnAutoDisconnectReceiver::class.java)
            .setAction(VpnAutoDisconnectReceiver.ACTION_AUTO_DISCONNECT)
        return PendingIntent.getBroadcast(
            appContext,
            AUTO_DISCONNECT_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private suspend fun notifySystemSurfaces(appContext: Context) {
        runCatching { VpnWidget().updateAll(appContext) }
        runCatching {
            TileService.requestListeningState(
                appContext,
                ComponentName(appContext, EcoDroidVpnTileService::class.java),
            )
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes Б"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f КБ", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.2f МБ", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f ГБ", gb)
}

fun formatSessionDuration(durationMillis: Long): String {
    val totalSeconds = (durationMillis / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
