package com.mutya.ecodroid.vpn

import com.mutya.ecodroid.data.parseWireGuardConfig
import com.wireguard.crypto.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnConfigTest {

    @Test
    fun parsesValidWireGuardConfig() {
        val clientKey = KeyPair().privateKey.toBase64()
        val serverPub = KeyPair().publicKey.toBase64()
        val sample = """
            [Interface]
            PrivateKey = $clientKey
            Address = 10.66.66.2/32
            DNS = 1.1.1.1, 8.8.8.8

            [Peer]
            PublicKey = $serverPub
            Endpoint = 198.51.100.10:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 25
        """.trimIndent()

        val result = parseWireGuardConfig(sample)
        assertTrue(result.isSuccess)
        val parsed = result.getOrThrow()
        assertEquals("198.51.100.10:51820", parsed.endpoint)
        assertEquals("10.66.66.2/32", parsed.address)
        assertTrue(parsed.dns.contains("1.1.1.1"))
    }

    @Test
    fun rejectsEmptyOrInvalidConfig() {
        assertTrue(parseWireGuardConfig("").isFailure)
        assertTrue(parseWireGuardConfig("[Interface]\nPrivateKey = not-a-key").isFailure)
    }

    @Test
    fun formatsBytesAndDuration() {
        assertEquals("512 Б", formatBytes(512))
        assertEquals("1.5 КБ", formatBytes(1536))
        assertEquals("2.00 МБ", formatBytes(2L * 1024 * 1024))
        assertEquals("01:05", formatSessionDuration(65_000L))
        assertEquals("1:02:03", formatSessionDuration(3_723_000L))
    }
}
