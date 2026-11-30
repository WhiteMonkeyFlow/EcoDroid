package com.mutya.ecodroid.worker

import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class EcoFlowSyncWorkerTest {
    private val status = EcoFlowStatus(20, 0, 100, 30, null, true, 1L)

    @Test
    fun hourlyPollingRequiresFullIdleAndEcoMode() {
        val idle = status.copy(soc = 98, wattsInSum = 0, wattsOutSum = 0)
        assertEquals(60L, pollIntervalForStatus(true, idle))
        assertEquals(15L, pollIntervalForStatus(false, idle))
        assertEquals(15L, pollIntervalForStatus(true, idle.copy(soc = 97)))
        assertEquals(15L, pollIntervalForStatus(true, idle.copy(wattsInSum = 1)))
        assertEquals(15L, pollIntervalForStatus(true, idle.copy(wattsOutSum = 1)))
    }

    @Test
    fun alertsOnlyAtOrBelowThresholdWhenDischargingAndNotAlreadyNotified() {
        val settings = UserSettings()
        assertEquals(BatteryAlertAction.NOTIFY, lowBatteryAction(settings, status))
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings, status.copy(soc = 21)))
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings, status.copy(wattsInSum = 1)))
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings.copy(notificationsEnabled = false), status))
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings.copy(lowBatteryNotified = true), status))
    }

    @Test
    fun resetsOnlyAtHysteresisBoundaryEvenIfNotificationsAreDisabled() {
        val settings = UserSettings(lowBatteryNotified = true, notificationsEnabled = false)
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings, status.copy(soc = 24)))
        assertEquals(BatteryAlertAction.RESET, lowBatteryAction(settings, status.copy(soc = 25)))
        assertEquals(BatteryAlertAction.NONE, lowBatteryAction(settings.copy(lowBatteryNotified = false), status.copy(soc = 25)))
    }
}
