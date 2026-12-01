package com.mutya.ecodroid.worker

import com.mutya.ecodroid.data.UserSettings
import com.mutya.ecodroid.network.EcoFlowStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun gridStateIgnoresOnlyFullBatteryZeroLoadStandby() {
        val standby = status.copy(soc = 98, wattsInSum = 0, wattsOutSum = 0)
        assertNull(gridOnlineForStatus(standby))
        assertNull(gridOnlineForStatus(standby.copy(soc = 100)))
        assertEquals(false, gridOnlineForStatus(standby.copy(soc = 97)))
        assertEquals(false, gridOnlineForStatus(standby.copy(wattsOutSum = 1)))
        assertEquals(true, gridOnlineForStatus(standby.copy(wattsInSum = 1)))
    }

    @Test
    fun gridAlertsRequireAnEnabledRealTransition() {
        assertEquals(GridAlertAction.NONE, gridAlertAction(true, null, false))
        assertEquals(GridAlertAction.NONE, gridAlertAction(true, null, true))
        assertEquals(GridAlertAction.NONE, gridAlertAction(true, true, true))
        assertEquals(GridAlertAction.NONE, gridAlertAction(true, false, false))
        assertEquals(GridAlertAction.NONE, gridAlertAction(false, true, false))
        assertEquals(GridAlertAction.NONE, gridAlertAction(false, false, true))
        assertEquals(GridAlertAction.LOST, gridAlertAction(true, true, false))
        assertEquals(GridAlertAction.RESTORED, gridAlertAction(true, false, true))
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
