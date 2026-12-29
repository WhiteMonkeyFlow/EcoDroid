package com.mutya.ecodroid.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.updateAll
import com.mutya.ecodroid.BuildConfig
import com.mutya.ecodroid.data.VpnSettings
import com.mutya.ecodroid.data.VpnSettingsRepository
import com.mutya.ecodroid.data.parseWireGuardConfig
import com.mutya.ecodroid.updater.AppUpdater
import com.mutya.ecodroid.updater.InstallPermissionRequiredException
import com.mutya.ecodroid.vpn.VpnConnectionState
import com.mutya.ecodroid.vpn.VpnController
import com.mutya.ecodroid.vpn.VpnToggleResult
import com.mutya.ecodroid.vpn.VpnUiState
import com.mutya.ecodroid.vpn.formatBytes
import com.mutya.ecodroid.vpn.formatSessionDuration
import com.mutya.ecodroid.widget.VpnWidget
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    autoConnectToken: Int = 0,
    initialOpenSettings: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) { VpnSettingsRepository(context) }
    val settings by repository.settings.collectAsState(initial = null)
    val vpnState by VpnController.uiState.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(if (initialOpenSettings) 1 else 0) }
    var togglingAdGuard by remember { mutableStateOf(false) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                when (val connectResult = VpnController.connect(context)) {
                    is VpnToggleResult.Failed -> snackbar.showSnackbar(connectResult.message)
                    is VpnToggleResult.NotConfigured -> {
                        selectedTab = 1
                        snackbar.showSnackbar("Сначала добавьте конфиг WireGuard")
                    }
                    else -> Unit
                }
            }
        } else {
            scope.launch { snackbar.showSnackbar("Разрешение на VPN не предоставлено") }
        }
    }

    fun requestToggleVpn() {
        scope.launch {
            when (val result = VpnController.toggle(context)) {
                is VpnToggleResult.PermissionRequired -> vpnPermissionLauncher.launch(result.intent)
                is VpnToggleResult.NotConfigured -> {
                    selectedTab = 1
                    snackbar.showSnackbar("Добавьте конфигурацию WireGuard в Настройках")
                }
                is VpnToggleResult.Failed -> snackbar.showSnackbar(result.message)
                VpnToggleResult.Success -> Unit
            }
        }
    }

    LaunchedEffect(Unit) {
        VpnController.syncState(context)
    }

    LaunchedEffect(initialOpenSettings) {
        if (initialOpenSettings) selectedTab = 1
    }

    LaunchedEffect(autoConnectToken) {
        if (autoConnectToken > 0) {
            when (val result = VpnController.connect(context)) {
                is VpnToggleResult.PermissionRequired -> vpnPermissionLauncher.launch(result.intent)
                is VpnToggleResult.NotConfigured -> {
                    selectedTab = 1
                    snackbar.showSnackbar("Добавьте конфигурацию WireGuard в Настройках")
                }
                is VpnToggleResult.Failed -> snackbar.showSnackbar(result.message)
                VpnToggleResult.Success -> Unit
            }
        }
    }

    LaunchedEffect(vpnState.state) {
        while (vpnState.state == VpnConnectionState.CONNECTED) {
            VpnController.refreshStatistics(context)
            delay(1_000)
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            Text(
                "EcoDroid VPN",
                modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 16.dp),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            TabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("VPN") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Настройки") })
            }
            val currentSettings = settings
            if (currentSettings == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (selectedTab == 0) {
                VpnHomeTab(
                    settings = currentSettings,
                    vpnState = vpnState,
                    adGuardBusy = togglingAdGuard,
                    onToggle = ::requestToggleVpn,
                    onToggleAdGuard = {
                        if (!togglingAdGuard) {
                            togglingAdGuard = true
                            val next = !currentSettings.adGuardDnsEnabled
                            scope.launch {
                                try {
                                    when (val res = VpnController.setAdGuardDnsEnabled(context, next)) {
                                        is VpnToggleResult.Failed -> snackbar.showSnackbar(res.message)
                                        else -> snackbar.showSnackbar(
                                            if (next) "AdGuard DNS включён (94.140.14.14)" else "AdGuard DNS выключен",
                                        )
                                    }
                                } finally {
                                    togglingAdGuard = false
                                }
                            }
                        }
                    },
                    onExtendTimer = {
                        scope.launch {
                            VpnController.extendAutoDisconnect(context, 30)
                            snackbar.showSnackbar("Таймер продлён на 30 минут")
                        }
                    },
                    onOpenSettings = { selectedTab = 1 },
                )
            } else {
                VpnSettingsTab(
                    settings = currentSettings,
                    repository = repository,
                    snackbar = snackbar,
                )
            }
        }
    }
}

@Composable
private fun PowerIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 5.dp.toPx()
        val inset = strokeWidth / 2f + 2.dp.toPx()
        val diameter = size.minDimension - inset * 2f
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)

        // Open circle arc (gap at the top for the vertical power stem)
        drawArc(
            color = color,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = topLeft,
            size = Size(diameter, diameter),
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
        // Vertical power stem at top center
        val centerX = size.width / 2f
        drawLine(
            color = color,
            start = Offset(centerX, topLeft.y - 2.dp.toPx()),
            end = Offset(centerX, size.height / 2f),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun ShieldIcon(
    color: Color,
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = 2.6.dp.toPx()

        val shield = Path().apply {
            moveTo(w * 0.50f, h * 0.08f)
            lineTo(w * 0.86f, h * 0.22f)
            lineTo(w * 0.86f, h * 0.50f)
            cubicTo(w * 0.86f, h * 0.74f, w * 0.68f, h * 0.87f, w * 0.50f, h * 0.94f)
            cubicTo(w * 0.32f, h * 0.87f, w * 0.14f, h * 0.74f, w * 0.14f, h * 0.50f)
            lineTo(w * 0.14f, h * 0.22f)
            close()
        }
        drawPath(
            path = shield,
            color = color,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        if (checked) {
            val check = Path().apply {
                moveTo(w * 0.34f, h * 0.52f)
                lineTo(w * 0.46f, h * 0.64f)
                lineTo(w * 0.68f, h * 0.39f)
            }
            drawPath(
                path = check,
                color = color,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
private fun VpnHomeTab(
    settings: VpnSettings,
    vpnState: VpnUiState,
    adGuardBusy: Boolean,
    onToggle: () -> Unit,
    onToggleAdGuard: () -> Unit,
    onExtendTimer: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(vpnState.connectedSinceMillis, vpnState.disconnectAtMillis, vpnState.state) {
        while (vpnState.state == VpnConnectionState.CONNECTED) {
            nowMillis = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val parsed = remember(settings.configText, settings.adGuardDnsEnabled) {
        parseWireGuardConfig(settings.configText, settings.adGuardDnsEnabled).getOrNull()
    }

    val accentColor = when (vpnState.state) {
        VpnConnectionState.CONNECTED -> Mint
        VpnConnectionState.CONNECTING -> Amber
        VpnConnectionState.ERROR -> Coral
        VpnConnectionState.DISCONNECTED -> Color(0xFF4B5563)
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DarkCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        settings.profileName.ifBlank { VpnSettings.DEFAULT_PROFILE_NAME },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    val subtitle = when {
                        !settings.isConfigured -> "Конфигурация не добавлена"
                        vpnState.state == VpnConnectionState.CONNECTED -> "●  Подключён (WireGuard)"
                        vpnState.state == VpnConnectionState.CONNECTING -> "Подключение…"
                        vpnState.state == VpnConnectionState.ERROR -> "⚠  ${vpnState.errorMessage ?: "Ошибка"}"
                        else -> "○  Отключён"
                    }
                    Text(
                        subtitle,
                        color = if (vpnState.isConnected) Mint else if (vpnState.state == VpnConnectionState.ERROR) Coral else Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(184.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.16f))
                        .border(4.dp, accentColor, CircleShape)
                        .clickable(enabled = !vpnState.isBusy) { onToggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (vpnState.isBusy) {
                        CircularProgressIndicator(color = Amber, strokeWidth = 4.dp)
                    } else {
                        val iconTint = if (vpnState.isConnected) Mint else Color.White
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            PowerIcon(
                                color = iconTint,
                                modifier = Modifier.size(54.dp),
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = when {
                                    !settings.isConfigured -> "НАСТРОИТЬ"
                                    vpnState.isConnected -> "ОТКЛЮЧИТЬ"
                                    else -> "ПОДКЛЮЧИТЬ"
                                },
                                fontSize = 13.sp,
                                letterSpacing = 1.sp,
                                fontWeight = FontWeight.Bold,
                                color = iconTint,
                            )
                        }
                    }
                }
            }

            val remainingAutoMillis = vpnState.disconnectAtMillis?.let { (it - nowMillis).coerceAtLeast(0L) }
            if (vpnState.isConnected && remainingAutoMillis != null) {
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("АВТООТКЛЮЧЕНИЕ ЧЕРЕЗ", color = Muted, fontSize = 10.sp, letterSpacing = 0.5.sp)
                        Text(
                            formatSessionDuration(remainingAutoMillis),
                            color = Amber,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    OutlinedButton(onClick = onExtendTimer) {
                        Text("+30 мин")
                    }
                }
            } else if (!vpnState.isConnected && settings.autoDisconnectMinutes > 0) {
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        "Таймер автоотключения: ${settings.autoDisconnectMinutes} мин",
                        color = Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))
            HorizontalDivider(color = Color(0xFF30343B))
            Spacer(Modifier.height(16.dp))

            val durationText = vpnState.connectedSinceMillis?.let {
                formatSessionDuration(nowMillis - it)
            } ?: "—"

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric("СЕРВЕР", parsed?.endpoint ?: "—", Color.White)
                Metric("ВРЕМЯ", durationText, if (vpnState.isConnected) Mint else Muted)
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric("ПОЛУЧЕНО ↓", if (vpnState.isConnected) formatBytes(vpnState.rxBytes) else "—", Mint)
                Metric("ОТПРАВЛЕНО ↑", if (vpnState.isConnected) formatBytes(vpnState.txBytes) else "—", Color.White)
            }

            if (!settings.isConfigured) {
                Spacer(Modifier.height(16.dp))
                Button(modifier = Modifier.fillMaxWidth(), onClick = onOpenSettings) {
                    Text("Добавить конфиг WireGuard")
                }
            }
        }

        val adGuardColor = if (settings.adGuardDnsEnabled) Mint else Color(0xFF4B5563)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .border(
                    width = if (settings.adGuardDnsEnabled) 1.5.dp else 1.dp,
                    color = if (settings.adGuardDnsEnabled) Mint.copy(alpha = 0.7f) else Color(0xFF30343B),
                    shape = RoundedCornerShape(24.dp),
                )
                .clickable(enabled = !adGuardBusy && !vpnState.isBusy) { onToggleAdGuard() },
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Graphite),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(adGuardColor.copy(alpha = 0.16f))
                        .border(2.dp, adGuardColor, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (adGuardBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Mint, strokeWidth = 2.dp)
                    } else {
                        ShieldIcon(
                            color = if (settings.adGuardDnsEnabled) Mint else Color.White,
                            checked = settings.adGuardDnsEnabled,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("AdGuard · Блокировка рекламы", fontWeight = FontWeight.Bold)
                    Text(
                        if (settings.adGuardDnsEnabled) "Активна (DNS 94.140.14.14)" else "Выключена (DNS из конфига)",
                        color = if (settings.adGuardDnsEnabled) Mint else Muted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    text = if (settings.adGuardDnsEnabled) "ВКЛ" else "ВЫКЛ",
                    color = if (settings.adGuardDnsEnabled) Mint else Muted,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        DarkCard {
            Text("Быстрый доступ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "• Виджет: удерживайте пустое место на рабочем столе → Виджеты → EcoDroid.\n" +
                    "• Шторка Android: смахните шторку вниз → значок карандаша → перетащите плитку «EcoDroid VPN».",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun VpnSettingsTab(
    settings: VpnSettings,
    repository: VpnSettingsRepository,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profileName by rememberSaveable { mutableStateOf(settings.profileName) }
    var configText by rememberSaveable { mutableStateOf(settings.configText) }

    LaunchedEffect(settings.profileName, settings.configText) {
        profileName = settings.profileName
        configText = settings.configText
    }

    val parsedPreview = remember(configText) {
        if (configText.isBlank()) null else parseWireGuardConfig(configText)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IOException("Не удалось прочитать файл")
                configText = content.trim()
                val check = parseWireGuardConfig(configText)
                if (check.isSuccess) {
                    repository.saveConfig(profileName, configText)
                    VpnWidget().updateAll(context)
                    snackbar.showSnackbar("Конфиг импортирован и сохранён")
                } else {
                    snackbar.showSnackbar("Файл загружен, но есть ошибка: ${check.exceptionOrNull()?.localizedMessage}")
                }
            } catch (exception: IOException) {
                snackbar.showSnackbar("Ошибка чтения файла: ${exception.localizedMessage}")
            } catch (exception: Exception) {
                snackbar.showSnackbar("Некорректный конфиг: ${exception.localizedMessage}")
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DarkCard {
            Text("Автоотключение", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Автоматически выключать VPN через заданное время, чтобы не расходовать батарею",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Выкл", 15 to "15 м", 30 to "30 м", 60 to "60 м").forEach { (minutes, label) ->
                    FilterChip(
                        selected = settings.autoDisconnectMinutes == minutes,
                        onClick = {
                            scope.launch {
                                repository.setAutoDisconnectMinutes(minutes)
                                snackbar.showSnackbar(
                                    if (minutes == 0) "Автоотключение выключено" else "Таймер: $minutes мин",
                                )
                            }
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
        DarkCard {
            Text("Конфигурация WireGuard", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "Импортируйте файл ecodroid-phone.conf с вашего сервера или вставьте текст ниже",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = profileName,
                onValueChange = { profileName = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Название профиля") },
                singleLine = true,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { filePicker.launch(arrayOf("*/*")) },
            ) {
                Text("Импортировать .conf файл")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = configText,
                onValueChange = { configText = it },
                modifier = Modifier.fillMaxWidth().height(210.dp),
                label = { Text("Конфиг WireGuard ([Interface] / [Peer])") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
            if (parsedPreview != null) {
                Spacer(Modifier.height(8.dp))
                val info = parsedPreview.getOrNull()
                if (info != null) {
                    Text(
                        "✓ Конфиг валиден • Endpoint: ${info.endpoint} • IP: ${info.address}",
                        color = Mint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        "⚠ ${parsedPreview.exceptionOrNull()?.localizedMessage ?: "Ошибка формата"}",
                        color = Coral,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        try {
                            repository.saveConfig(profileName, configText)
                            VpnController.syncState(context)
                            snackbar.showSnackbar("Конфигурация сохранена")
                        } catch (exception: Exception) {
                            snackbar.showSnackbar("Ошибка конфига: ${exception.localizedMessage}")
                        }
                    }
                },
            ) { Text("Сохранить конфиг") }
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
