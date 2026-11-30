package com.mutya.ecodroid.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EcoFlowApiClientTest {
    @Test
    fun signsTheDocumentedQuotaParameters() {
        assertEquals(
            "aa0c526d1deef7da00700b1db3e5165a76e7543fed22f1260c36431fb16a487f",
            signQuotaRequest("RIVER123", "access", "123456", "1700000000000", "secret"),
        )
    }

    @Test
    fun parsesPrimaryKeysAndPrefersThemToFallbacks() {
        val status = parseQuotaResponse(
            """{"code":"0","data":{"pd.soc":19,"bmsMaster.soc":80,"pd.wattsInSum":0,"pd.wattsOutSum":120,"pd.remainTime":42,"bmsMaster.temp":24}}""",
            123L,
        )
        assertEquals(EcoFlowStatus(19, 0, 120, 42, 24, true, 123L), status)
    }

    @Test
    fun parsesFallbacksAndUsesDischargeTimeWhenNotCharging() {
        val status = parseQuotaResponse(
            """{"code":"0","data":{"ems.lcdShowSoc":"30","inv.inputWatts":"0","inv.outputWatts":"99.5","ems.chgRemainTime":12,"ems.dsgRemainTime":90,"pd.carTemp":"23"}}""",
            456L,
        )
        assertEquals(EcoFlowStatus(30, 0, 99, 90, 23, true, 456L), status)
    }

    @Test
    fun fractionalInputIsNotMistakenForDischarging() {
        val status = parseQuotaResponse(
            """{"code":"0","data":{"bmsMaster.soc":20,"inv.inputWatts":0.1,"inv.outputWatts":0,"ems.chgRemainTime":30,"ems.dsgRemainTime":40}}""",
            1L,
        )
        assertEquals(1, status.wattsInSum)
        assertEquals(30, status.remainTimeMinutes)
        assertNull(status.temperatureCelsius)
    }

    @Test
    fun emptyDataIsOfflineAndMalformedOrIncompleteDataFails() {
        assertFalse(parseQuotaResponse("""{"code":"0","data":{}}""", 1L).isOnline)
        assertThrows(IllegalArgumentException::class.java) {
            parseQuotaResponse("""{"code":"1","data":{}}""", 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseQuotaResponse("""{"code":"0","data":{"pd.soc":20}}""", 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseQuotaResponse("""{"code":"0","data":{"pd.soc":101,"pd.wattsInSum":0,"pd.wattsOutSum":1,"pd.remainTime":2}}""", 1L)
        }
        assertTrue(parseQuotaResponse(
            """{"code":"0","data":{"pd.soc":20,"pd.wattsInSum":0,"pd.wattsOutSum":1,"pd.remainTime":2}}""",
            1L,
        ).isOnline)
    }
}
