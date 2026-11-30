package com.mutya.ecodroid.ui

import com.mutya.ecodroid.data.BatteryRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistorySummaryTest {
    private fun record(soc: Int, wattsIn: Int, wattsOut: Int) =
        BatteryRecord(timestampMillis = 0, soc = soc, wattsIn = wattsIn, wattsOut = wattsOut, remainMinutes = 0)

    @Test
    fun findsLastDischargeBeforeCharging() {
        val records = listOf(
            record(90, 0, 100),
            record(80, 0, 100),
            record(85, 100, 0),
            record(85, 0, 200),
            record(70, 0, 200),
            record(72, 50, 0),
        )
        assertEquals(15, lastDischargeDrain(records))
    }

    @Test
    fun returnsNoDrainWithoutDischargeAndNeverReportsNegativeDrain() {
        assertNull(lastDischargeDrain(listOf(record(80, 100, 0))))
        assertEquals(0, lastDischargeDrain(listOf(record(50, 0, 20), record(52, 0, 20))))
    }
}
