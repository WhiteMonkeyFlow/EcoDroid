package com.mutya.ecodroid.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.R
import com.mutya.ecodroid.data.VpnSettings
import com.mutya.ecodroid.data.VpnSettingsRepository
import com.mutya.ecodroid.vpn.VpnConnectionState
import com.mutya.ecodroid.vpn.VpnController
import com.mutya.ecodroid.vpn.VpnUiState

class VpnWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = VpnSettingsRepository(context)
        provideContent {
            val settings by repository.settings.collectAsState(initial = VpnSettings())
            val vpnState by VpnController.uiState.collectAsState()
            VpnWidgetContent(settings, vpnState)
        }
    }
}

@Composable
private fun VpnWidgetContent(settings: VpnSettings, vpnState: VpnUiState) {
    val compact = LocalSize.current.width < 160.dp || LocalSize.current.height < 130.dp
    val connected = vpnState.state == VpnConnectionState.CONNECTED
    val connecting = vpnState.state == VpnConnectionState.CONNECTING
    val background = if (connected) R.drawable.widget_background else R.drawable.widget_background_offline

    Column(
        modifier = GlanceModifier.fillMaxSize()
            .background(ImageProvider(background))
            .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "◈ ${settings.profileName.ifBlank { "EcoDroid VPN" }}",
                modifier = GlanceModifier.defaultWeight(),
                style = widgetText(if (compact) 10 else 12, Color.White, bold = true),
                maxLines = 1,
            )
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        val remainingMin = vpnState.disconnectAtMillis?.let {
            ((it - System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L + 1L)
        }
        val statusText = when {
            !settings.isConfigured -> "Настройте конфиг"
            connected && remainingMin != null -> "● Подключён • ${remainingMin}м"
            connected -> "● Подключён"
            connecting -> "Подключение…"
            vpnState.state == VpnConnectionState.ERROR -> "⚠ Ошибка"
            else -> "○ Выключен"
        }
        val statusColor = when {
            connected -> Color(0xFF4ADE80)
            connecting -> Color(0xFFFBBF24)
            vpnState.state == VpnConnectionState.ERROR -> Color(0xFFF87171)
            else -> Color(0xFF9CA3AF)
        }
        Text(
            text = statusText,
            style = widgetText(if (compact) 11 else 13, statusColor, bold = true),
            maxLines = 1,
        )
        Spacer(modifier = GlanceModifier.defaultWeight())
        val buttonBg = if (connected) R.drawable.widget_badge_green else R.drawable.widget_badge_gray
        val buttonLabel = when {
            !settings.isConfigured -> "ОТКРЫТЬ"
            connected -> "ВЫКЛЮЧИТЬ"
            connecting -> "…"
            else -> "ВКЛЮЧИТЬ"
        }
        Box(
            modifier = GlanceModifier.fillMaxWidth()
                .background(ImageProvider(buttonBg))
                .clickable(actionRunCallback<ToggleVpnWidgetAction>())
                .padding(vertical = if (compact) 6.dp else 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = buttonLabel,
                style = widgetText(if (compact) 11 else 13, Color.White, bold = true),
                maxLines = 1,
            )
        }
    }
}

private fun widgetText(size: Int, color: Color, bold: Boolean = false) = TextStyle(
    color = ColorProvider(color),
    fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
)

class ToggleVpnWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: androidx.glance.action.ActionParameters,
    ) {
        VpnController.toggleFromBackground(context)
    }
}
