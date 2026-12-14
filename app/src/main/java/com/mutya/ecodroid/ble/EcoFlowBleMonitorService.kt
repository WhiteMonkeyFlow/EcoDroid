package com.mutya.ecodroid.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.R
import com.mutya.ecodroid.data.BatteryHistoryDb
import com.mutya.ecodroid.data.BatteryRecord
import com.mutya.ecodroid.data.SettingsRepository
import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowStatus
import com.mutya.ecodroid.notifications.BatteryNotificationHelper
import com.mutya.ecodroid.notifications.GridPowerNotificationHelper
import com.mutya.ecodroid.widget.EcoFlowWidget
import com.mutya.ecodroid.worker.BatteryAlertAction
import com.mutya.ecodroid.worker.EcoFlowSyncWorker
import com.mutya.ecodroid.worker.GridAlertAction
import com.mutya.ecodroid.worker.gridAlertAction
import com.mutya.ecodroid.worker.gridOnlineForStatus
import com.mutya.ecodroid.worker.lowBatteryAction
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class BleConnectionPhase {
    STOPPED,
    NO_PERMISSION,
    BLUETOOTH_OFF,
    SCANNING,
    CONNECTING,
    HANDSHAKING,
    CONNECTED,
    OUT_OF_RANGE,
    AUTH_REJECTED,
}

data class BleConnectionState(
    val phase: BleConnectionPhase = BleConnectionPhase.STOPPED,
    val detail: String = "",
    val deviceName: String = "",
    val deviceSn: String = "",
)

data class DiscoveredEcoFlowDevice(
    val address: String,
    val name: String,
    val serialNumber: String,
    val encryptType: Int,
    val rssi: Int,
)

class EcoFlowBleMonitorService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null
    private val keyData by lazy { loadKeyData() }

    private var activeGatt: BluetoothGatt? = null
    private var activeScanCallback: ScanCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            serviceScope.launch {
                EcoFlowSyncWorker.setMonitoringEnabled(applicationContext, false)
                stopSelf()
            }
            return START_NOT_STICKY
        }

        ensureServiceChannel()
        startAsForeground(buildNotification("Запуск Bluetooth-мониторинга…"))

        if (intent?.action == ACTION_RECONNECT || monitorJob?.isActive != true) {
            monitorJob?.cancel()
            monitorJob = serviceScope.launch { runMonitorLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        stopBleScan()
        closeGatt()
        updateState(BleConnectionPhase.STOPPED)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun ensureServiceChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                SERVICE_CHANNEL_ID,
                getString(R.string.ble_service_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
            },
        )
    }

    private fun updateForegroundNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(FOREGROUND_NOTIFICATION_ID, buildNotification(text))
        } catch (exception: SecurityException) {
            Log.w(TAG, "Cannot update BLE foreground notification", exception)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, EcoFlowBleMonitorService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.ble_pause_action), pauseIntent)
            .build()
    }

    private suspend fun runMonitorLoop() {
        val repository = SettingsRepository(applicationContext)
        var backoffMs = BACKOFF_MIN_MS

        while (true) {
            val settings = repository.settings.first()
            if (!settings.isMonitoringEnabled || !settings.usesBle || !settings.isBleConfigured) {
                updateState(BleConnectionPhase.STOPPED)
                stopSelf()
                return
            }
            if (!EcoFlowBlePermissions.hasAll(applicationContext)) {
                updateState(BleConnectionPhase.NO_PERMISSION, "Нет разрешений Bluetooth")
                updateForegroundNotification("Нужны разрешения Bluetooth в настройках")
                delay(15_000)
                continue
            }
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) {
                updateState(BleConnectionPhase.BLUETOOTH_OFF, "Bluetooth выключен")
                updateForegroundNotification("Bluetooth выключен — ожидание…")
                delay(15_000)
                continue
            }

            updateState(BleConnectionPhase.SCANNING, "Поиск станции по Bluetooth…")
            updateForegroundNotification("Поиск River 2 Pro по Bluetooth…")
            val found = scanForTarget(adapter, settings)
            if (found == null) {
                if (!settings.usesCloud || !settings.isCloudConfigured) {
                    repository.markSyncFailed(settings)
                    runCatching { EcoFlowWidget().updateAll(applicationContext) }
                }
                updateState(BleConnectionPhase.OUT_OF_RANGE, "Вне зоны Bluetooth")
                updateForegroundNotification("Станция вне зоны Bluetooth — повтор через ${backoffMs / 1000}с")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                continue
            }

            val outcome = runBleSession(adapter, found, settings, repository)
            when (outcome) {
                SessionOutcome.AUTH_REJECTED -> {
                    updateState(
                        BleConnectionPhase.AUTH_REJECTED,
                        "Станция отклонила User ID — проверьте ID аккаунта EcoFlow",
                        found.name,
                        found.serialNumber,
                    )
                    updateForegroundNotification("Ошибка авторизации BLE — проверьте User ID")
                    delay(60_000)
                }
                SessionOutcome.SETTINGS_CHANGED -> {
                    backoffMs = BACKOFF_MIN_MS
                }
                SessionOutcome.DISCONNECTED -> {
                    if (!settings.usesCloud || !settings.isCloudConfigured) {
                        repository.markSyncFailed(settings)
                        runCatching { EcoFlowWidget().updateAll(applicationContext) }
                    }
                    updateState(BleConnectionPhase.OUT_OF_RANGE, "Связь по Bluetooth прервана", found.name, found.serialNumber)
                    updateForegroundNotification("Переподключение к ${found.name.ifBlank { "River 2 Pro" }}…")
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanForTarget(
        adapter: BluetoothAdapter,
        settings: UserSettings,
    ): DiscoveredEcoFlowDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        val foundChannel = Channel<DiscoveredEcoFlowDevice>(Channel.CONFLATED)
        val targetAddr = settings.bleDeviceAddress.trim()
        val targetSn = settings.deviceSn.trim()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = parseScanResult(result) ?: return
                val addrMatches = targetAddr.isNotBlank() && device.address.equals(targetAddr, ignoreCase = true)
                val snMatches = targetSn.isNotBlank() && device.serialNumber.equals(targetSn, ignoreCase = true)
                val fallbackMatch = targetAddr.isBlank() && targetSn.isBlank() &&
                    EcoFlowAdvertisement(device.serialNumber, device.encryptType).isRiver2
                if (addrMatches || snMatches || fallbackMatch) {
                    foundChannel.trySend(device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed with errorCode=$errorCode")
                foundChannel.close()
            }
        }

        activeScanCallback = callback
        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(null, scanSettings, callback)
            return withTimeoutOrNull(SCAN_TIMEOUT_MS) { foundChannel.receiveCatching().getOrNull() }
        } catch (exception: SecurityException) {
            Log.w(TAG, "BLE scan permission error", exception)
            return null
        } finally {
            stopBleScan()
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScan() {
        val cb = activeScanCallback ?: return
        activeScanCallback = null
        runCatching {
            getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(cb)
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val gatt = activeGatt ?: return
        activeGatt = null
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
    }

    private enum class SessionOutcome { DISCONNECTED, AUTH_REJECTED, SETTINGS_CHANGED }

    @SuppressLint("MissingPermission")
    private suspend fun runBleSession(
        adapter: BluetoothAdapter,
        target: DiscoveredEcoFlowDevice,
        initialSettings: UserSettings,
        repository: SettingsRepository,
    ): SessionOutcome {
        val device = runCatching { adapter.getRemoteDevice(target.address) }.getOrNull()
            ?: return SessionOutcome.DISCONNECTED

        updateState(BleConnectionPhase.CONNECTING, "Подключение к ${target.name}…", target.name, target.serialNumber)
        updateForegroundNotification("Подключение к ${target.name.ifBlank { "River 2 Pro" }}…")

        val events = Channel<GattEvent>(Channel.BUFFERED)
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    events.trySend(GattEvent.Disconnected)
                } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                    events.trySend(GattEvent.Connected)
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                events.trySend(GattEvent.MtuReady)
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    events.trySend(GattEvent.ServicesDiscovered)
                } else {
                    events.trySend(GattEvent.Disconnected)
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    events.trySend(GattEvent.NotificationsEnabled)
                } else {
                    events.trySend(GattEvent.Disconnected)
                }
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    characteristic.value?.let { events.trySend(GattEvent.Notify(it.copyOf())) }
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                events.trySend(GattEvent.Notify(value.copyOf()))
            }
        }

        val gatt = try {
            device.connectGatt(applicationContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (exception: SecurityException) {
            Log.w(TAG, "connectGatt permission error", exception)
            return SessionOutcome.DISCONNECTED
        } ?: return SessionOutcome.DISCONNECTED
        activeGatt = gatt

        try {
            // 1. Wait for GATT connected
            if (!awaitEvent<GattEvent.Connected>(events, 10_000)) return SessionOutcome.DISCONNECTED

            // 2. Request larger MTU (best-effort) then discover services
            if (gatt.requestMtu(517)) {
                awaitEvent<GattEvent.MtuReady>(events, 3_000)
            }
            if (!gatt.discoverServices()) return SessionOutcome.DISCONNECTED
            if (!awaitEvent<GattEvent.ServicesDiscovered>(events, 8_000)) return SessionOutcome.DISCONNECTED

            // 3. Locate write & notify characteristics
            val pair = findCharacteristicPair(gatt) ?: run {
                Log.w(TAG, "EcoFlow BLE characteristics not found on ${target.address}")
                return SessionOutcome.DISCONNECTED
            }
            if (!enableNotifications(gatt, pair.notify)) return SessionOutcome.DISCONNECTED
            if (!awaitEvent<GattEvent.NotificationsEnabled>(events, 5_000)) return SessionOutcome.DISCONNECTED

            // 4. Handshake & authentication
            updateState(BleConnectionPhase.HANDSHAKING, "Авторизация BLE…", target.name, target.serialNumber)
            val cipher = Aes128CbcCipher()
            val assembler = FrameAssembler(target.encryptType, cipher)
            val simpleParser = SimplePacketParser()
            val accumulator = River2TelemetryAccumulator()

            val authPackets = performHandshake(
                gatt = gatt,
                writeChar = pair.write,
                events = events,
                encryptType = target.encryptType,
                serialNumber = target.serialNumber,
                userId = initialSettings.bleUserId.trim(),
                cipher = cipher,
                assembler = assembler,
                simpleParser = simpleParser,
            ) ?: return SessionOutcome.DISCONNECTED

            if (authPackets === AUTH_REJECTED_MARKER) return SessionOutcome.AUTH_REJECTED

            updateState(BleConnectionPhase.CONNECTED, "Подключено по BLE", target.name, target.serialNumber)

            var lastSavedUiMillis = 0L
            var lastHistoryMillis = 0L
            var lastHistorySoc: Int? = null
            var lastWidgetMillis = 0L
            var lastGridOnline: Boolean? = null

            suspend fun handleTelemetryPacket(pkt: BlePacket) {
                val now = System.currentTimeMillis()
                val status = accumulator.apply(pkt, now) ?: return
                val currentSettings = repository.settings.first()
                if (!currentSettings.isMonitoringEnabled || !currentSettings.usesBle) return

                val gridNow = gridOnlineForStatus(status)
                val gridChanged = gridNow != null && lastGridOnline != null && gridNow != lastGridOnline
                val socChanged = lastHistorySoc == null || kotlin.math.abs(status.soc - (lastHistorySoc ?: status.soc)) >= 2
                val shouldSaveUi = (now - lastSavedUiMillis) >= UI_UPDATE_INTERVAL_MS || gridChanged || socChanged

                if (shouldSaveUi) {
                    if (!repository.saveSyncStatus(status, currentSettings)) return
                    lastSavedUiMillis = now
                    val powerText = if (status.wattsInSum > 0) {
                        "⚡+${status.wattsInSum}W / ${status.wattsOutSum}W"
                    } else {
                        "🔌 ${status.wattsOutSum}W"
                    }
                    updateForegroundNotification("${target.name.ifBlank { "River 2 Pro" }} · ${status.soc}% · $powerText")
                }

                // Instant grid power alert
                if (gridNow != null) {
                    val gridUpdate = repository.updateGridState(gridNow, currentSettings)
                    if (gridUpdate != null) {
                        lastGridOnline = gridNow
                        when (gridAlertAction(gridUpdate.notificationsEnabled, gridUpdate.previousOnline, gridNow)) {
                            GridAlertAction.LOST -> GridPowerNotificationHelper(applicationContext).show(status, false)
                            GridAlertAction.RESTORED -> GridPowerNotificationHelper(applicationContext).show(status, true)
                            GridAlertAction.NONE -> Unit
                        }
                    }
                }

                // Instant low-battery alert
                val freshSettings = repository.settings.first()
                when (lowBatteryAction(freshSettings, status)) {
                    BatteryAlertAction.RESET -> repository.resetLowBatteryNotified()
                    BatteryAlertAction.NOTIFY -> {
                        if (BatteryNotificationHelper(applicationContext).showLowBattery(status)) {
                            repository.setLowBatteryNotified(true)
                        }
                    }
                    BatteryAlertAction.NONE -> Unit
                }

                // Record Room history every 5 minutes (or immediately on first sample / significant change)
                if ((now - lastHistoryMillis) >= HISTORY_INTERVAL_MS || lastHistorySoc == null || gridChanged) {
                    BatteryHistoryDb.getInstance(applicationContext).batteryHistoryDao().recordAndPrune(
                        BatteryRecord(
                            timestampMillis = status.updatedAtMillis,
                            soc = status.soc,
                            wattsIn = status.wattsInSum,
                            wattsOut = status.wattsOutSum,
                            remainMinutes = status.remainTimeMinutes,
                        ),
                    )
                    lastHistoryMillis = now
                    lastHistorySoc = status.soc
                }

                // Refresh Glance widget periodically or on notable change
                if ((now - lastWidgetMillis) >= WIDGET_UPDATE_INTERVAL_MS || gridChanged || socChanged) {
                    runCatching { EcoFlowWidget().updateAll(applicationContext) }
                    lastWidgetMillis = now
                }
            }

            // Process any telemetry packets that arrived during auth
            for (pkt in authPackets) {
                handleTelemetryPacket(pkt)
            }

            // 5. Continuous telemetry loop
            while (true) {
                val current = repository.settings.first()
                if (!current.isMonitoringEnabled || !current.usesBle ||
                    current.bleUserId != initialSettings.bleUserId ||
                    current.bleDeviceAddress != initialSettings.bleDeviceAddress
                ) {
                    return SessionOutcome.SETTINGS_CHANGED
                }

                val event = withTimeoutOrNull(TELEMETRY_DEAD_MS) { events.receiveCatching().getOrNull() }
                    ?: return SessionOutcome.DISCONNECTED

                when (event) {
                    is GattEvent.Disconnected -> return SessionOutcome.DISCONNECTED
                    is GattEvent.Notify -> {
                        for (raw in assembler.feed(event.data)) {
                            val pkt = BlePacket.fromBytes(raw) ?: continue
                            handleTelemetryPacket(pkt)
                        }
                    }
                    else -> Unit
                }
            }
        } finally {
            closeGatt()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun performHandshake(
        gatt: BluetoothGatt,
        writeChar: BluetoothGattCharacteristic,
        events: Channel<GattEvent>,
        encryptType: Int,
        serialNumber: String,
        userId: String,
        cipher: Aes128CbcCipher,
        assembler: FrameAssembler,
        simpleParser: SimplePacketParser,
    ): List<BlePacket>? {
        val earlyTelemetry = mutableListOf<BlePacket>()

        if (encryptType == 0 || encryptType == 1) {
            if (encryptType == 1) {
                val key = EcoFlowCrypto.md5(serialNumber.toByteArray(Charsets.UTF_8))
                val iv = EcoFlowCrypto.md5(serialNumber.reversed().toByteArray(Charsets.UTF_8))
                cipher.setKey(key, iv, AesPadding.ZERO)
            }
            if (!writeCharacteristic(gatt, writeChar, assembler.encodePacket(buildAuthStatusPacket()), withResponse = false)) {
                return null
            }
            delay(100)
            if (!writeCharacteristic(gatt, writeChar, assembler.encodePacket(buildAuthSubmitPacket(userId, serialNumber)), withResponse = false)) {
                return null
            }
        } else {
            // Encrypt type 7: ECDH SECP160r1 -> KeyInfo -> AuthStatus -> AuthSubmit
            val ecdh = Secp160r1Ecdh()
            ecdh.generateKeypair()
            val pubPayload = ByteArray(2 + Secp160r1Ecdh.PUBLIC_KEY_SIZE)
            pubPayload[0] = 0x01
            pubPayload[1] = 0x00
            System.arraycopy(ecdh.publicKey, 0, pubPayload, 2, Secp160r1Ecdh.PUBLIC_KEY_SIZE)

            if (!writeCharacteristic(gatt, writeChar, EncPacketCodec.encode(EncPacketCodec.FRAME_HANDSHAKE, pubPayload), withResponse = true)) {
                return null
            }

            // Wait for device public key frame
            val pubReply = awaitSimpleFrame(events, simpleParser, HANDSHAKE_TIMEOUT_MS) ?: return null
            if (pubReply.size < 3 + Secp160r1Ecdh.PUBLIC_KEY_SIZE) return null
            val shared = ecdh.computeSharedSecret(pubReply.copyOfRange(3, 3 + Secp160r1Ecdh.PUBLIC_KEY_SIZE))
                ?: return null
            val iv = EcoFlowCrypto.md5(shared)
            cipher.setKey(shared.copyOf(16), iv, AesPadding.PKCS7)

            // Request key info (0x02)
            if (!writeCharacteristic(gatt, writeChar, EncPacketCodec.encode(EncPacketCodec.FRAME_HANDSHAKE, byteArrayOf(0x02)), withResponse = true)) {
                return null
            }
            val keyInfoReply = awaitSimpleFrame(events, simpleParser, HANDSHAKE_TIMEOUT_MS) ?: return null
            if (keyInfoReply.isEmpty() || (keyInfoReply[0].toInt() and 0xFF) != 0x02) return null
            val decrypted = cipher.decrypt(keyInfoReply.copyOfRange(1, keyInfoReply.size))
            if (decrypted.size < 18) return null
            val sRand = decrypted.copyOfRange(0, 16)
            val seed = decrypted.copyOfRange(16, 18)
            val sessionKey = EcoFlowCrypto.deriveSessionKey(keyData, seed, sRand) ?: return null
            cipher.setKey(sessionKey, iv, AesPadding.PKCS7)

            // Request auth status
            if (!writeCharacteristic(gatt, writeChar, assembler.encodePacket(buildAuthStatusPacket()), withResponse = true)) {
                return null
            }
            // Wait for any packet response before submitting auth hash
            val statusPkt = awaitInnerPacket(events, assembler, HANDSHAKE_TIMEOUT_MS) ?: return null
            earlyTelemetry += statusPkt

            // Submit auth hash
            if (!writeCharacteristic(gatt, writeChar, assembler.encodePacket(buildAuthSubmitPacket(userId, serialNumber)), withResponse = true)) {
                return null
            }
        }

        // Wait for auth confirmation (or flowing telemetry)
        val deadline = System.currentTimeMillis() + HANDSHAKE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(100)
            val pkt = awaitInnerPacket(events, assembler, remaining) ?: return null
            val isAuthReply = pkt.src == AUTH_DST && pkt.cmdSet == AUTH_CMD_SET && pkt.cmdId == AUTH_CMD_SUBMIT
            if (isAuthReply) {
                return if (pkt.payload.size == 1 && pkt.payload[0] == 0.toByte()) {
                    earlyTelemetry
                } else {
                    Log.w(TAG, "BLE auth rejected with code=${pkt.payload.firstOrNull()?.toInt()?.and(0xFF)}")
                    AUTH_REJECTED_MARKER
                }
            }
            earlyTelemetry += pkt
            return earlyTelemetry
        }
        return null
    }

    private suspend fun awaitSimpleFrame(
        events: Channel<GattEvent>,
        parser: SimplePacketParser,
        timeoutMs: Long,
    ): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val event = withTimeoutOrNull(remaining) { events.receiveCatching().getOrNull() } ?: return null
            when (event) {
                is GattEvent.Disconnected -> return null
                is GattEvent.Notify -> {
                    val frames = parser.feed(event.data)
                    if (frames.isNotEmpty()) return frames.first()
                }
                else -> Unit
            }
        }
        return null
    }

    private suspend fun awaitInnerPacket(
        events: Channel<GattEvent>,
        assembler: FrameAssembler,
        timeoutMs: Long,
    ): BlePacket? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val event = withTimeoutOrNull(remaining) { events.receiveCatching().getOrNull() } ?: return null
            when (event) {
                is GattEvent.Disconnected -> return null
                is GattEvent.Notify -> {
                    for (raw in assembler.feed(event.data)) {
                        val pkt = BlePacket.fromBytes(raw)
                        if (pkt != null) return pkt
                    }
                }
                else -> Unit
            }
        }
        return null
    }

    private suspend inline fun <reified T : GattEvent> awaitEvent(
        events: Channel<GattEvent>,
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val event = withTimeoutOrNull(remaining) { events.receiveCatching().getOrNull() } ?: return false
            if (event is GattEvent.Disconnected) return false
            if (event is T) return true
        }
        return false
    }

    private data class CharPair(
        val write: BluetoothGattCharacteristic,
        val notify: BluetoothGattCharacteristic,
    )

    private fun findCharacteristicPair(gatt: BluetoothGatt): CharPair? {
        for (service in gatt.services) {
            for ((writeUuid, notifyUuid) in CHARACTERISTIC_PAIRS) {
                val writeChar = service.getCharacteristic(writeUuid)
                val notifyChar = service.getCharacteristic(notifyUuid)
                if (writeChar != null && notifyChar != null) {
                    return CharPair(writeChar, notifyChar)
                }
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(
        gatt: BluetoothGatt,
        notifyChar: BluetoothGattCharacteristic,
    ): Boolean {
        if (!gatt.setCharacteristicNotification(notifyChar, true)) return false
        val cccd = notifyChar.getDescriptor(CCCD_UUID) ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }
    }

    @SuppressLint("MissingPermission")
    private fun writeCharacteristic(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        withResponse: Boolean,
    ): Boolean {
        val writeType = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(characteristic, payload, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = writeType
            @Suppress("DEPRECATION")
            characteristic.value = payload
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(characteristic)
        }
    }

    private fun loadKeyData(): ByteArray = try {
        applicationContext.assets.open(KEYDATA_ASSET).use { it.readBytes() }
    } catch (exception: IOException) {
        Log.e(TAG, "Failed to load $KEYDATA_ASSET", exception)
        ByteArray(0)
    }

    private sealed interface GattEvent {
        data object Connected : GattEvent
        data object MtuReady : GattEvent
        data object ServicesDiscovered : GattEvent
        data object NotificationsEnabled : GattEvent
        data object Disconnected : GattEvent
        data class Notify(val data: ByteArray) : GattEvent
    }

    companion object {
        private const val TAG = "EcoFlowBleService"
        private const val SERVICE_CHANNEL_ID = "ecoflow_ble_monitor"
        private const val FOREGROUND_NOTIFICATION_ID = 4
        private const val KEYDATA_ASSET = "ef_keydata.bin"

        private const val ACTION_START = "com.mutya.ecodroid.ble.START"
        private const val ACTION_RECONNECT = "com.mutya.ecodroid.ble.RECONNECT"
        private const val ACTION_PAUSE = "com.mutya.ecodroid.ble.PAUSE"

        private const val AUTH_DST = 0x35
        private const val AUTH_CMD_SET = 0x35
        private const val AUTH_CMD_STATUS = 0x89
        private const val AUTH_CMD_SUBMIT = 0x86

        private const val SCAN_TIMEOUT_MS = 15_000L
        private const val HANDSHAKE_TIMEOUT_MS = 8_000L
        private const val TELEMETRY_DEAD_MS = 25_000L
        private const val BACKOFF_MIN_MS = 15_000L
        private const val BACKOFF_MAX_MS = 60_000L
        private const val UI_UPDATE_INTERVAL_MS = 2_000L
        private const val HISTORY_INTERVAL_MS = 5 * 60 * 1000L
        private const val WIDGET_UPDATE_INTERVAL_MS = 15_000L

        private val AUTH_REJECTED_MARKER = listOf(BlePacket(0, 0, 0, 0, ByteArray(0)))

        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val CHARACTERISTIC_PAIRS = listOf(
            UUID.fromString("00000002-0000-1000-8000-00805f9b34fb") to
                UUID.fromString("00000003-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e") to
                UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"),
        )

        private val _connectionState = MutableStateFlow(BleConnectionState())
        val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

        private fun updateState(
            phase: BleConnectionPhase,
            detail: String = "",
            deviceName: String = "",
            deviceSn: String = "",
        ) {
            _connectionState.value = BleConnectionState(phase, detail, deviceName, deviceSn)
        }

        private fun buildAuthStatusPacket(): BlePacket =
            BlePacket(src = 0x21, dst = AUTH_DST, cmdSet = AUTH_CMD_SET, cmdId = AUTH_CMD_STATUS, payload = ByteArray(0))

        private fun buildAuthSubmitPacket(userId: String, serialNumber: String): BlePacket =
            BlePacket(
                src = 0x21,
                dst = AUTH_DST,
                cmdSet = AUTH_CMD_SET,
                cmdId = AUTH_CMD_SUBMIT,
                payload = EcoFlowCrypto.authHashAscii(userId, serialNumber),
            )

        fun start(context: Context, reconnect: Boolean = false) {
            val intent = Intent(context.applicationContext, EcoFlowBleMonitorService::class.java)
                .setAction(if (reconnect) ACTION_RECONNECT else ACTION_START)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, EcoFlowBleMonitorService::class.java),
            )
            updateState(BleConnectionPhase.STOPPED)
        }

        fun syncServiceState(context: Context, settings: UserSettings, reconnect: Boolean = false) {
            if (settings.isMonitoringEnabled && settings.usesBle && settings.isBleConfigured &&
                EcoFlowBlePermissions.hasAll(context)
            ) {
                start(context, reconnect)
            } else {
                stop(context)
            }
        }

        @SuppressLint("MissingPermission")
        internal fun parseScanResult(result: ScanResult): DiscoveredEcoFlowDevice? {
            val record = result.scanRecord ?: return null
            val mfgData = record.getManufacturerSpecificData(EcoFlowAdvertisement.MANUFACTURER_ID) ?: return null
            val adv = EcoFlowAdvertisement.parseManufacturerPayload(mfgData) ?: return null
            val name = record.deviceName ?: result.device?.name ?: "EcoFlow ${adv.serialNumber}"
            return DiscoveredEcoFlowDevice(
                address = result.device.address,
                name = name,
                serialNumber = adv.serialNumber,
                encryptType = adv.encryptType,
                rssi = result.rssi,
            )
        }

        /**
         * Scans nearby BLE devices for EcoFlow advertisements (company ID 0xB5B5) for UI device selection.
         */
        @SuppressLint("MissingPermission")
        suspend fun scanNearbyDevices(
            context: Context,
            durationMillis: Long = 8_000L,
            onUpdate: (List<DiscoveredEcoFlowDevice>) -> Unit,
        ): List<DiscoveredEcoFlowDevice> {
            if (!EcoFlowBlePermissions.hasAll(context)) return emptyList()
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) return emptyList()
            val scanner = adapter.bluetoothLeScanner ?: return emptyList()

            val mutex = Mutex()
            val found = linkedMapOf<String, DiscoveredEcoFlowDevice>()
            val stopped = AtomicBoolean(false)

            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    if (stopped.get()) return
                    val device = parseScanResult(result) ?: return
                    synchronized(found) {
                        found[device.address] = device
                        onUpdate(found.values.sortedByDescending { it.rssi })
                    }
                }
            }
            val scanSettings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            return mutex.withLock {
                try {
                    scanner.startScan(null, scanSettings, callback)
                    delay(durationMillis)
                } catch (exception: SecurityException) {
                    Log.w(TAG, "Nearby BLE scan permission error", exception)
                } finally {
                    stopped.set(true)
                    runCatching { scanner.stopScan(callback) }
                }
                synchronized(found) { found.values.sortedByDescending { it.rssi } }
            }
        }
    }
}
