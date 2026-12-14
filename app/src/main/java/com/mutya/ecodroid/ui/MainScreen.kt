package com.mutya.ecodroid.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.BuildConfig
import com.mutya.ecodroid.ble.BleConnectionPhase
import com.mutya.ecodroid.ble.BleConnectionState
import com.mutya.ecodroid.ble.DiscoveredEcoFlowDevice
import com.mutya.ecodroid.ble.EcoFlowAccountClient
import com.mutya.ecodroid.ble.EcoFlowBleMonitorService
import com.mutya.ecodroid.ble.EcoFlowBlePermissions
import com.mutya.ecodroid.data.BatteryHistoryDb
import com.mutya.ecodroid.data.BatteryRecord
import com.mutya.ecodroid.data.ConnectionMode
import com.mutya.ecodroid.data.SettingsRepository
import com.mutya.ecodroid.data.SyncSnapshot
import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowApiClient
import com.mutya.ecodroid.updater.AppUpdater
import com.mutya.ecodroid.updater.InstallPermissionRequiredException
import com.mutya.ecodroid.widget.EcoFlowWidget
import com.mutya.ecodroid.worker.EcoFlowSyncWorker
import java.io.IOException
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

@Composable
fun MainScreen() {
    val context = LocalContext.current
    val repository = remember(context) { SettingsRepository(context) }
    val dao = remember(context) { BatteryHistoryDb.getInstance(context).batteryHistoryDao() }
    val settings by repository.settings.collectAsState(initial = null)
    val snapshot by repository.syncSnapshot.collectAsState(initial = SyncSnapshot())
    val bleState by EcoFlowBleMonitorService.connectionState.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    val historyStart = settings?.historyStartMillis ?: 0L
    val historyFlow = remember(dao, now / 60_000, historyStart) {
        dao.getRecordsSince(maxOf(now - 7 * DAY_MILLIS, historyStart))
    }
    val history by historyFlow.collectAsState(initial = emptyList())
    val snackbar = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(
        settings?.accessKey,
        settings?.secretKey,
        settings?.deviceSn,
        settings?.apiHost,
        settings?.connectionMode,
        settings?.bleDeviceAddress,
        settings?.bleUserId,
        settings?.isMonitoringEnabled,
    ) {
        val current = settings ?: return@LaunchedEffect
        try {
            EcoFlowSyncWorker.schedulePeriodicSync(context)
        } catch (exception: IOException) {
            snackbar.showSnackbar("Не удалось запланировать синхронизацию: ${exception.localizedMessage}")
        }
        EcoFlowBleMonitorService.syncServiceState(context, current)
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Text(
                "EcoDroid",
                modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 16.dp),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            TabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Статус и История") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Настройки") })
            }
            val currentSettings = settings
            if (currentSettings == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (selectedTab == 0) {
                StatusTab(currentSettings, snapshot, bleState, history, now, snackbar)
            } else {
                SettingsTab(currentSettings, bleState, repository, snackbar)
            }
        }
    }
}

@Composable
private fun StatusTab(
    settings: UserSettings,
    snapshot: SyncSnapshot,
    bleState: BleConnectionState,
    history: List<BatteryRecord>,
    now: Long,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var periodDays by rememberSaveable { mutableIntStateOf(1) }
    val status = snapshot.lastStatus
    val records = remember(history, now, periodDays) {
        history.filter { it.timestampMillis in (now - periodDays * DAY_MILLIS)..now }
    }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DarkCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val title = settings.bleDeviceName.ifBlank { "RIVER 2 PRO" }
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val (stateText, isPositive) = statusLabel(settings, snapshot, bleState)
                    Text(stateText, color = if (isPositive) Mint else Muted, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    enabled = settings.isMonitoringEnabled,
                    onClick = {
                        scope.launch {
                            try {
                                if (settings.usesBle && settings.isBleConfigured) {
                                    if (!EcoFlowBlePermissions.hasAll(context)) {
                                        snackbar.showSnackbar("Выдайте разрешения Bluetooth в разделе Настройки")
                                    } else {
                                        EcoFlowBleMonitorService.syncServiceState(context, settings, reconnect = true)
                                    }
                                }
                                if (settings.usesCloud && settings.isCloudConfigured) {
                                    EcoFlowSyncWorker.triggerImmediateSync(context)
                                }
                            } catch (exception: IOException) {
                                snackbar.showSnackbar("Не удалось запустить синхронизацию: ${exception.localizedMessage}")
                            }
                        }
                    },
                ) { Text("↻") }
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = 12.dp.toPx()
                        drawArc(Color(0xFF343941), -90f, 360f, false, style = Stroke(stroke, cap = StrokeCap.Round))
                        if (status != null) {
                            val color = batteryColor(status.soc, settings.lowBatteryThreshold)
                            drawArc(color, -90f, 360f * status.soc / 100f, false, style = Stroke(stroke, cap = StrokeCap.Round))
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(status?.let { "${it.soc}%" } ?: "—", fontSize = 34.sp, fontWeight = FontWeight.Bold)
                        Text("ЗАРЯД", color = Muted, fontSize = 10.sp, letterSpacing = 1.sp)
                    }
                }
                Spacer(Modifier.width(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Metric("ВХОД", status?.let { "${it.wattsInSum} W" } ?: "—", Mint)
                    Metric("ВЫХОД", status?.let { "${it.wattsOutSum} W" } ?: "—", Color.White)
                }
            }
            if (status != null) {
                Spacer(Modifier.height(18.dp))
                val remaining = "${status.remainTimeMinutes / 60} ч ${status.remainTimeMinutes % 60} мин"
                Text(
                    if (status.wattsInSum > 0) "Зарядится через $remaining" else "Осталось ~$remaining",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.updatedAtMillis))
                Text("Обновлено $time", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        DarkCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("История заряда", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Уровень батареи, %", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                FilterChip(selected = periodDays == 1, onClick = { periodDays = 1 }, label = { Text("24ч") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = periodDays == 7, onClick = { periodDays = 7 }, label = { Text("7д") })
            }
            Spacer(Modifier.height(16.dp))
            if (records.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    Text("Пока нет данных", color = Muted)
                }
            } else {
                HistoryChart(records, now - periodDays * DAY_MILLIS, now, periodDays)
            }
            HorizontalDivider(color = Color(0xFF30343B), modifier = Modifier.padding(vertical = 16.dp))
            val average = if (records.isEmpty()) "—" else "${records.map { it.wattsOut }.average().roundToInt()} W"
            val drain = lastDischargeDrain(history)?.let { "$it%" } ?: "—"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric("СРЕДНИЙ РАСХОД", average, Color.White)
                Metric("ПОСЛЕДНИЙ РАЗРЯД", drain, Color.White)
            }
        }
    }
}

@Composable
private fun HistoryChart(records: List<BatteryRecord>, start: Long, end: Long, days: Int) {
    val axisColor = Color(0xFF343941)
    val labelColor = android.graphics.Color.rgb(156, 163, 175)
    Canvas(Modifier.fillMaxWidth().height(190.dp)) {
        val left = 32.dp.toPx()
        val top = 10.dp.toPx()
        val right = size.width - 6.dp.toPx()
        val bottom = size.height - 26.dp.toPx()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = labelColor
            textSize = 10.sp.toPx()
        }
        for (percent in listOf(0, 50, 100)) {
            val y = bottom - (bottom - top) * percent / 100f
            drawLine(axisColor, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
            drawContext.canvas.nativeCanvas.drawText("$percent%", 0f, y + 3.dp.toPx(), paint)
        }
        val format = SimpleDateFormat(if (days == 1) "HH:mm" else "dd.MM", Locale.getDefault())
        val beginLabel = format.format(Date(start))
        val endLabel = format.format(Date(end))
        drawContext.canvas.nativeCanvas.drawText(beginLabel, left, size.height - 4.dp.toPx(), paint)
        drawContext.canvas.nativeCanvas.drawText(endLabel, right - paint.measureText(endLabel), size.height - 4.dp.toPx(), paint)
        val points = records.map {
            Offset(
                left + (right - left) * ((it.timestampMillis - start).toFloat() / (end - start)),
                bottom - (bottom - top) * it.soc.coerceIn(0, 100) / 100f,
            )
        }
        val path = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (index in 1 until points.size) {
                val previous = points[index - 1]
                val current = points[index]
                val middleX = (previous.x + current.x) / 2f
                cubicTo(middleX, previous.y, middleX, current.y, current.x, current.y)
            }
        }
        drawPath(path, Mint, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        points.forEach { drawCircle(Mint, radius = 3.dp.toPx(), center = it) }
    }
}

internal fun lastDischargeDrain(records: List<BatteryRecord>): Int? {
    val discharge = records.asReversed().dropWhile { it.wattsIn != 0 || it.wattsOut <= 0 }
        .takeWhile { it.wattsIn == 0 && it.wattsOut > 0 }
    return if (discharge.isEmpty()) null else (discharge.last().soc - discharge.first().soc).coerceAtLeast(0)
}

private fun statusLabel(
    settings: UserSettings,
    snapshot: SyncSnapshot,
    bleState: BleConnectionState,
): Pair<String, Boolean> {
    if (!settings.isMonitoringEnabled) return "На паузе" to false
    if (!settings.isConfiguredForCurrentMode) return "Настройте подключение" to false
    if (settings.usesBle && settings.isBleConfigured) {
        when (bleState.phase) {
            BleConnectionPhase.CONNECTED -> return "●  BLE подключено" to true
            BleConnectionPhase.SCANNING -> return "Поиск по Bluetooth…" to false
            BleConnectionPhase.CONNECTING -> return "Подключение по BLE…" to false
            BleConnectionPhase.HANDSHAKING -> return "Авторизация BLE…" to false
            BleConnectionPhase.NO_PERMISSION -> return "⚠  Нет разрешений Bluetooth" to false
            BleConnectionPhase.BLUETOOTH_OFF -> return "⚠  Bluetooth выключен" to false
            BleConnectionPhase.AUTH_REJECTED -> return "⚠  Неверный EcoFlow User ID" to false
            BleConnectionPhase.OUT_OF_RANGE -> {
                if (settings.usesCloud && settings.isCloudConfigured && snapshot.online) {
                    return "●  В сети (Cloud API)" to true
                }
                return "⚠  Вне зоны Bluetooth" to false
            }
            BleConnectionPhase.STOPPED -> Unit
        }
    }
    return if (snapshot.online) "●  В сети (API)" to true else "⚠  Не в сети" to false
}

@Composable
private fun SettingsTab(
    settings: UserSettings,
    bleState: BleConnectionState,
    repository: SettingsRepository,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var accessKey by rememberSaveable { mutableStateOf(settings.accessKey) }
    var secretKey by rememberSaveable { mutableStateOf(settings.secretKey) }
    var deviceSn by rememberSaveable { mutableStateOf(settings.deviceSn) }
    var host by rememberSaveable { mutableStateOf(settings.apiHost) }
    var bleAddress by rememberSaveable { mutableStateOf(settings.bleDeviceAddress) }
    var bleName by rememberSaveable { mutableStateOf(settings.bleDeviceName) }
    var bleUserId by rememberSaveable { mutableStateOf(settings.bleUserId) }
    var threshold by remember { mutableFloatStateOf(settings.lowBatteryThreshold.toFloat()) }
    var testing by remember { mutableStateOf(false) }

    var hasBlePermissions by remember { mutableStateOf(EcoFlowBlePermissions.hasAll(context)) }
    var scanningBle by remember { mutableStateOf(false) }
    var discoveredDevices by remember { mutableStateOf<List<DiscoveredEcoFlowDevice>>(emptyList()) }

    var showLoginLookup by rememberSaveable { mutableStateOf(false) }
    var loginEmail by rememberSaveable { mutableStateOf("") }
    var loginPassword by remember { mutableStateOf("") }
    var fetchingUserId by remember { mutableStateOf(false) }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBlePermissions = EcoFlowBlePermissions.hasAll(context)
        if (hasBlePermissions) {
            scope.launch {
                EcoFlowBleMonitorService.syncServiceState(context, repository.settings.first(), reconnect = true)
            }
        } else {
            scope.launch { snackbar.showSnackbar("Для BLE нужны разрешения Bluetooth") }
        }
    }

    LaunchedEffect(
        settings.accessKey,
        settings.secretKey,
        settings.deviceSn,
        settings.apiHost,
        settings.bleDeviceAddress,
        settings.bleDeviceName,
        settings.bleUserId,
    ) {
        accessKey = settings.accessKey
        secretKey = settings.secretKey
        deviceSn = settings.deviceSn
        host = settings.apiHost
        bleAddress = settings.bleDeviceAddress
        bleName = settings.bleDeviceName
        bleUserId = settings.bleUserId
    }
    LaunchedEffect(settings.lowBatteryThreshold) { threshold = settings.lowBatteryThreshold.toFloat() }

    fun update(successMessage: String? = null, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                EcoFlowWidget().updateAll(context)
                if (successMessage != null) snackbar.showSnackbar(successMessage)
            } catch (exception: IOException) {
                snackbar.showSnackbar("Не удалось сохранить настройки: ${exception.localizedMessage}")
            } catch (exception: IllegalArgumentException) {
                snackbar.showSnackbar("Некорректные настройки: ${exception.localizedMessage}")
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DarkCard {
            Text("Режим подключения", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Bluetooth работает локально без API-ключей, Cloud API — через сервер EcoFlow, Авто — оба канала",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.connectionMode == ConnectionMode.BLE,
                    onClick = {
                        update {
                            repository.updateConnectionMode(ConnectionMode.BLE)
                            val updated = repository.settings.first()
                            EcoFlowSyncWorker.schedulePeriodicSync(context)
                            EcoFlowBleMonitorService.syncServiceState(context, updated, reconnect = true)
                        }
                    },
                    label = { Text("Bluetooth") },
                )
                FilterChip(
                    selected = settings.connectionMode == ConnectionMode.CLOUD_API,
                    onClick = {
                        update {
                            repository.updateConnectionMode(ConnectionMode.CLOUD_API)
                            val updated = repository.settings.first()
                            EcoFlowBleMonitorService.syncServiceState(context, updated)
                            EcoFlowSyncWorker.schedulePeriodicSync(context)
                        }
                    },
                    label = { Text("Cloud API") },
                )
                FilterChip(
                    selected = settings.connectionMode == ConnectionMode.AUTO,
                    onClick = {
                        update {
                            repository.updateConnectionMode(ConnectionMode.AUTO)
                            val updated = repository.settings.first()
                            EcoFlowSyncWorker.schedulePeriodicSync(context)
                            EcoFlowBleMonitorService.syncServiceState(context, updated, reconnect = true)
                        }
                    },
                    label = { Text("Авто") },
                )
            }
        }

        if (settings.usesBle) {
            DarkCard {
                Text("Bluetooth (River 2 Pro)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Постоянное BLE-соединение рядом со станцией: мгновенные уведомления о заряде и появлении света",
                    color = Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (bleState.detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Статус BLE: ${bleState.detail}",
                        color = if (bleState.phase == BleConnectionPhase.CONNECTED) Mint else Amber,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (!hasBlePermissions) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { blePermissionLauncher.launch(EcoFlowBlePermissions.requiredPermissions()) },
                    ) { Text("Разрешить доступ к Bluetooth") }
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !scanningBle,
                    onClick = {
                        if (!EcoFlowBlePermissions.hasAll(context)) {
                            blePermissionLauncher.launch(EcoFlowBlePermissions.requiredPermissions())
                            return@OutlinedButton
                        }
                        scanningBle = true
                        discoveredDevices = emptyList()
                        scope.launch {
                            try {
                                val devices = EcoFlowBleMonitorService.scanNearbyDevices(context) { partial ->
                                    discoveredDevices = partial
                                }
                                discoveredDevices = devices
                                if (devices.isEmpty()) {
                                    snackbar.showSnackbar("Станции EcoFlow рядом не найдены (закройте официальное приложение EcoFlow)")
                                }
                            } finally {
                                scanningBle = false
                            }
                        }
                    },
                ) {
                    if (scanningBle) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (scanningBle) "Поиск станций (8 сек)..." else "Найти станцию по Bluetooth")
                }

                if (discoveredDevices.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Найденные устройства (нажмите для выбора):", color = Muted, style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(6.dp))
                    discoveredDevices.forEach { device ->
                        val selected = bleAddress.equals(device.address, ignoreCase = true)
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            onClick = {
                                bleAddress = device.address
                                bleName = device.name
                                deviceSn = device.serialNumber
                                scope.launch { snackbar.showSnackbar("Выбрана станция ${device.name} (${device.serialNumber})") }
                            },
                        ) {
                            Text(
                                (if (selected) "✓ " else "") +
                                    "${device.name} • ${device.serialNumber} (${device.rssi} dBm)",
                            )
                        }
                    }
                }

                if (bleAddress.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Выбрано: ${bleName.ifBlank { "EcoFlow" }} ($bleAddress)",
                        color = Mint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = deviceSn,
                    onValueChange = { deviceSn = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Серийный номер (Device SN)") },
                    singleLine = true,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = bleUserId,
                    onValueChange = { bleUserId = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("EcoFlow User ID (для BLE)") },
                    supportingText = { Text("Числовой ID аккаунта EcoFlow, к которому привязана станция") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { showLoginLookup = !showLoginLookup },
                ) {
                    Text(if (showLoginLookup) "Скрыть получение User ID" else "Получить User ID по логину EcoFlow")
                }

                if (showLoginLookup) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Разовый вход для получения числового User ID (пароль не сохраняется)",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = loginEmail,
                        onValueChange = { loginEmail = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Email аккаунта EcoFlow") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = loginPassword,
                        onValueChange = { loginPassword = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Пароль аккаунта EcoFlow") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = host == UserSettings.DEFAULT_API_HOST,
                            onClick = { host = UserSettings.DEFAULT_API_HOST },
                            label = { Text("EU (api-e)") },
                        )
                        FilterChip(
                            selected = host == UserSettings.GLOBAL_API_HOST,
                            onClick = { host = UserSettings.GLOBAL_API_HOST },
                            label = { Text("Global (api)") },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !fetchingUserId,
                        onClick = {
                            fetchingUserId = true
                            scope.launch {
                                try {
                                    val result = EcoFlowAccountClient().fetchUserId(loginEmail, loginPassword, host)
                                    val id = result.getOrNull()
                                    if (id != null) {
                                        bleUserId = id
                                        loginPassword = ""
                                        showLoginLookup = false
                                        snackbar.showSnackbar("User ID получен: $id")
                                    } else {
                                        snackbar.showSnackbar(
                                            result.exceptionOrNull()?.localizedMessage ?: "Не удалось получить User ID",
                                        )
                                    }
                                } finally {
                                    fetchingUserId = false
                                }
                            }
                        },
                    ) { Text(if (fetchingUserId) "Получение..." else "Получить User ID") }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        update("Настройки Bluetooth сохранены") {
                            repository.updateBleConfig(
                                deviceAddress = bleAddress.trim(),
                                deviceName = bleName.trim(),
                                deviceSn = deviceSn.trim(),
                                userId = bleUserId.trim(),
                            )
                            val updated = repository.settings.first()
                            if (EcoFlowBlePermissions.hasAll(context)) {
                                EcoFlowBleMonitorService.syncServiceState(context, updated, reconnect = true)
                            } else {
                                blePermissionLauncher.launch(EcoFlowBlePermissions.requiredPermissions())
                            }
                        }
                    },
                ) { Text("Сохранить и подключить BLE") }
            }
        }

        if (settings.usesCloud) {
            DarkCard {
                Text("Cloud API", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Данные EcoFlow Open API", color = Muted, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(accessKey, { accessKey = it }, Modifier.fillMaxWidth(), label = { Text("AccessKey") }, singleLine = true)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    secretKey, { secretKey = it }, Modifier.fillMaxWidth(), label = { Text("SecretKey") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(deviceSn, { deviceSn = it }, Modifier.fillMaxWidth(), label = { Text("Device SN") }, singleLine = true)
                Spacer(Modifier.height(12.dp))
                Text("API Host", style = MaterialTheme.typography.labelLarge)
                Column {
                    FilterChip(selected = host == UserSettings.DEFAULT_API_HOST, onClick = { host = UserSettings.DEFAULT_API_HOST }, label = { Text("api-e.ecoflow.com") })
                    FilterChip(selected = host == UserSettings.GLOBAL_API_HOST, onClick = { host = UserSettings.GLOBAL_API_HOST }, label = { Text("api.ecoflow.com") })
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        update("Настройки сохранены") {
                            repository.updateCredentials(accessKey.trim(), secretKey.trim(), deviceSn.trim(), host)
                            val updated = repository.settings.first()
                            if (updated.isMonitoringEnabled && updated.isCloudConfigured) {
                                EcoFlowSyncWorker.schedulePeriodicSync(context)
                                EcoFlowSyncWorker.triggerImmediateSync(context)
                            }
                        }
                    },
                ) { Text("Сохранить") }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !testing,
                    onClick = {
                        testing = true
                        scope.launch {
                            try {
                                val result = EcoFlowApiClient().fetchDeviceQuota(accessKey.trim(), secretKey.trim(), deviceSn.trim(), host)
                                val status = result.getOrNull()
                                val message = if (status?.isOnline == true) {
                                    "Подключение успешно: заряд ${status.soc}%"
                                } else {
                                    "Ошибка подключения: ${result.exceptionOrNull()?.localizedMessage ?: "нет данных"}"
                                }
                                snackbar.showSnackbar(message)
                            } finally {
                                testing = false
                            }
                        }
                    },
                ) { Text(if (testing) "Проверка..." else "Проверить подключение") }
            }
        }
        DarkCard {
            Text("Мониторинг и экономия батареи", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Фоновый мониторинг", modifier = Modifier.weight(1f))
                Switch(
                    checked = settings.isMonitoringEnabled,
                    onCheckedChange = { enabled -> update { EcoFlowSyncWorker.setMonitoringEnabled(context, enabled) } },
                )
            }
            if (settings.usesCloud) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Авто-пауза при полном заряде")
                        Text(
                            "Снижать частоту проверок Cloud API до 1 раза в час при 98–100% в режиме ожидания",
                            color = Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = settings.autoEcoIdleEnabled,
                        onCheckedChange = { enabled -> update { EcoFlowSyncWorker.setAutoEcoIdleEnabled(context, enabled) } },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                when {
                    !settings.isMonitoringEnabled -> "На паузе"
                    settings.connectionMode == ConnectionMode.BLE -> "Постоянный BLE-мониторинг (рядом со станцией)"
                    settings.connectionMode == ConnectionMode.AUTO -> "BLE (рядом) + Cloud API (${settings.currentPollIntervalMinutes} мин)"
                    settings.currentPollIntervalMinutes == 60L -> "Режим ожидания: 1 раз в час"
                    else -> "Интервал: 15 мин"
                },
                color = Mint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        DarkCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Уведомление о разряде", fontWeight = FontWeight.SemiBold)
                    Text("Предупредим о низком заряде", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = settings.notificationsEnabled, onCheckedChange = { enabled ->
                    update { repository.setNotificationsEnabled(enabled) }
                })
            }
            Spacer(Modifier.height(12.dp))
            Text("Порог уведомления: ${threshold.roundToInt()}%")
            Slider(
                value = threshold,
                onValueChange = { threshold = it },
                onValueChangeFinished = { update { repository.setLowBatteryThreshold(threshold.roundToInt()) } },
                valueRange = 5f..50f,
                steps = 44,
                enabled = settings.notificationsEnabled,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("5%", color = Muted, style = MaterialTheme.typography.labelSmall)
                Text("50%", color = Muted, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Уведомления о наличии света", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Сообщать, когда пропадает или появляется входное питание (IN Вт)",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = settings.powerGridNotifyEnabled, onCheckedChange = { enabled ->
                    update { repository.setPowerGridNotifyEnabled(enabled) }
                })
            }
        }
        DarkCard {
            Text("Оптимизация батареи", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Отключите ограничения батареи для более надёжной фоновой синхронизации. Android может задерживать запуск.", color = Muted)
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = {
                val manager = context.getSystemService(PowerManager::class.java)
                if (manager?.isIgnoringBatteryOptimizations(context.packageName) == true) {
                    scope.launch { snackbar.showSnackbar("Оптимизация уже отключена") }
                } else {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${context.packageName}")),
                        )
                    } catch (exception: ActivityNotFoundException) {
                        scope.launch { snackbar.showSnackbar("Настройки оптимизации недоступны на этом устройстве") }
                    } catch (exception: SecurityException) {
                        scope.launch { snackbar.showSnackbar("Не удалось открыть настройки оптимизации") }
                    }
                }
            }) { Text("Настроить") }
        }
        UpdateCard(snackbar)
    }
}

@Composable
private fun UpdateCard(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember { AppUpdater() }
    var updating by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var awaitingPermission by rememberSaveable { mutableStateOf(false) }

    fun installDownloaded() {
        scope.launch {
            try {
                updater.installDownloadedApk(context)
            } catch (exception: IOException) {
                snackbar.showSnackbar("Не удалось установить обновление: ${exception.localizedMessage}")
            } catch (exception: InstallPermissionRequiredException) {
                snackbar.showSnackbar("Разрешите установку из этого источника")
            } catch (exception: ActivityNotFoundException) {
                snackbar.showSnackbar("Установщик приложений недоступен")
            } catch (exception: SecurityException) {
                snackbar.showSnackbar("Установка приложений запрещена")
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (awaitingPermission) {
            awaitingPermission = false
            if (context.packageManager.canRequestPackageInstalls()) {
                installDownloaded()
            } else {
                scope.launch { snackbar.showSnackbar("Разрешение на установку не предоставлено") }
            }
        }
    }

    DarkCard {
        Text("Обновление приложения", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Текущая версия: ${BuildConfig.VERSION_NAME}", color = Muted)
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            enabled = !updating && !awaitingPermission,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                updating = true
                progress = -1
                scope.launch {
                    try {
                        val update = updater.checkForUpdate()
                        if (update == null) {
                            snackbar.showSnackbar("Установлена последняя версия")
                        } else {
                            updater.downloadAndInstallApk(context, update) { progress = it }
                        }
                    } catch (exception: InstallPermissionRequiredException) {
                        try {
                            awaitingPermission = true
                            permissionLauncher.launch(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                    .setData(Uri.parse("package:${context.packageName}")),
                            )
                        } catch (error: ActivityNotFoundException) {
                            awaitingPermission = false
                            snackbar.showSnackbar("Настройки установки недоступны")
                        } catch (error: SecurityException) {
                            awaitingPermission = false
                            snackbar.showSnackbar("Не удалось открыть настройки установки")
                        }
                    } catch (exception: IOException) {
                        snackbar.showSnackbar("Ошибка обновления: ${exception.localizedMessage}")
                    } catch (exception: IllegalArgumentException) {
                        snackbar.showSnackbar("Некорректный выпуск: ${exception.localizedMessage}")
                    } catch (exception: ActivityNotFoundException) {
                        snackbar.showSnackbar("Установщик приложений недоступен")
                    } catch (exception: SecurityException) {
                        snackbar.showSnackbar("Установка приложений запрещена")
                    } finally {
                        updating = false
                    }
                }
            },
        ) {
            if (updating) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
            }
            Text(if (updating) "Проверка и загрузка..." else "Проверить обновления")
        }
        if (updating) {
            if (progress < 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                Text("$progress%", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun DarkCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Graphite),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), content = content)
    }
}

@Composable
private fun Metric(label: String, value: String, color: Color) {
    Column {
        Text(label, color = Muted, fontSize = 10.sp, letterSpacing = 0.5.sp)
        Text(value, color = color, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

private fun batteryColor(soc: Int, threshold: Int): Color = when {
    soc <= threshold -> Coral
    soc > 50 -> Mint
    else -> Amber
}
