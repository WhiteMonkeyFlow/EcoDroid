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
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.mutya.ecodroid.MainActivity
import com.mutya.ecodroid.R
import com.mutya.ecodroid.ble.EcoFlowBleMonitorService
import com.mutya.ecodroid.data.SettingsRepository
import com.mutya.ecodroid.data.SyncSnapshot
import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.worker.EcoFlowSyncWorker
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.first

class EcoFlowWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = SettingsRepository(context)
        provideContent {
            val settings by repository.settings.collectAsState(initial = null)
            val snapshot by repository.syncSnapshot.collectAsState(initial = SyncSnapshot())
            WidgetContent(settings, snapshot)
        }
    }
}

@Composable
private fun WidgetContent(settings: UserSettings?, snapshot: SyncSnapshot) {
    val configured = settings != null && settings.isConfiguredForCurrentMode
    val status = snapshot.lastStatus
    val compact = LocalSize.current.width < 160.dp || LocalSize.current.height < 140.dp
    val background = if (configured && snapshot.online) R.drawable.widget_background else R.drawable.widget_background_offline
    Column(
        modifier = GlanceModifier.fillMaxSize().background(ImageProvider(background))
            .padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 10.dp),
    ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "◈ RIVER PRO",
                modifier = GlanceModifier.defaultWeight(),
                style = widgetText(if (compact) 8 else 10, Color.White, true),
                maxLines = 1,
            )
            if (configured && status != null && !snapshot.online) {
                Text("Offline", style = widgetText(if (compact) 7 else 9, Color(0xFFF87171), true))
            }
            Text(
                "↻",
                modifier = GlanceModifier.clickable(actionRunCallback<RefreshWidgetAction>()).padding(horizontal = 4.dp),
                style = widgetText(18, Color.White, true),
            )
        }
        if (!configured || status == null) {
            Spacer(modifier = GlanceModifier.defaultWeight())
            Text(
                if (!configured) "Настройте EcoDroid" else "Offline",
                modifier = GlanceModifier.clickable(actionStartActivity<MainActivity>()),
                style = widgetText(13, Color.LightGray, true),
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
            if (settings != null && !settings.isMonitoringEnabled) {
                Text("На паузе", style = widgetText(8, Color(0xFF9CA3AF)))
            }
        } else {
            val currentSettings = requireNotNull(settings)
            Text("${status.soc}%", style = widgetText(if (compact) 24 else 32, Color.White, true), maxLines = 1)
            val barWidth = (LocalSize.current.width.value - 20).coerceAtLeast(0f)
            val barDrawable = when {
                status.soc <= currentSettings.lowBatteryThreshold -> R.drawable.widget_bar_red
                status.soc > 50 -> R.drawable.widget_bar_green
                else -> R.drawable.widget_bar_amber
            }
            Box(
                modifier = GlanceModifier.fillMaxWidth().height(6.dp)
                    .background(ImageProvider(R.drawable.widget_bar_track)),
            ) {
                if (status.soc > 0) {
                    Box(
                        modifier = GlanceModifier.width((barWidth * status.soc / 100f).dp)
                            .height(6.dp).background(ImageProvider(barDrawable)),
                    ) {}
                }
            }
            Spacer(modifier = GlanceModifier.height(3.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    "⚡ IN ${status.wattsInSum}W",
                    modifier = GlanceModifier.defaultWeight().background(ImageProvider(R.drawable.widget_badge_green))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    style = widgetText(if (compact) 7 else 9, Color(0xFFBBF7D0), true),
                    maxLines = 1,
                )
                Spacer(modifier = GlanceModifier.width(4.dp))
                Text(
                    "🔌 OUT ${status.wattsOutSum}W",
                    modifier = GlanceModifier.defaultWeight().background(ImageProvider(R.drawable.widget_badge_gray))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    style = widgetText(if (compact) 7 else 9, Color.White, true),
                    maxLines = 1,
                )
            }
            val time = "${status.remainTimeMinutes / 60}ч ${status.remainTimeMinutes % 60}м"
            val label = if (status.wattsInSum > 0) "Зарядится через $time" else "⏱ $time"
            Text(label, style = widgetText(if (compact) 7 else 9, Color.White), maxLines = 1)
            val updated = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.updatedAtMillis))
            val footer = when {
                !currentSettings.isMonitoringEnabled -> "На паузе"
                currentSettings.usesBle && !currentSettings.usesCloud -> "обновлено $updated • BLE"
                currentSettings.currentPollIntervalMinutes == 60L -> "обновлено $updated • эко (1ч)"
                else -> "обновлено $updated"
            }
            Text(footer, style = widgetText(if (compact) 7 else 8, Color(0xFF9CA3AF)), maxLines = 1)
        }
    }
}

private fun widgetText(size: Int, color: Color, bold: Boolean = false) = TextStyle(
    color = ColorProvider(color),
    fontSize = size.sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
)

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: androidx.glance.action.ActionParameters,
    ) {
        val settings = SettingsRepository(context).settings.first()
        if (!settings.isMonitoringEnabled) return
        if (settings.usesBle && settings.isBleConfigured) {
            EcoFlowBleMonitorService.syncServiceState(context, settings, reconnect = true)
        }
        if (settings.usesCloud && settings.isCloudConfigured) {
            EcoFlowSyncWorker.triggerImmediateSync(context)
        }
    }
}
