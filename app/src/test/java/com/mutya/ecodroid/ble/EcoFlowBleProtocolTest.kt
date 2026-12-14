package com.mutya.ecodroid.ble

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcoFlowBleProtocolTest {

    @Test
    fun secp160r1EcdhProducesMatchingSharedSecrets() {
        val alice = Secp160r1Ecdh()
        val bob = Secp160r1Ecdh()
        alice.setPrivateKey(BigInteger("123456789ABCDEF0123456789ABCDEF012345678", 16))
        bob.setPrivateKey(BigInteger("0FEDCBA9876543210FEDCBA9876543210FEDCBA9", 16))

        val secretA = alice.computeSharedSecret(bob.publicKey)
        val secretB = bob.computeSharedSecret(alice.publicKey)
        assertNotNull(secretA)
        assertNotNull(secretB)
        assertEquals(20, secretA!!.size)
        assertArrayEquals(secretA, secretB)
    }

    @Test
    fun secp160r1RejectsPointNotOnCurve() {
        val alice = Secp160r1Ecdh()
        alice.setPrivateKey(BigInteger.TEN)
        val bogusKey = ByteArray(40) { 0x11 }
        assertNull(alice.computeSharedSecret(bogusKey))
    }

    @Test
    fun aes128CbcPkcs7RoundTrip() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16) { (0xA0 + it).toByte() }
        val cipher = Aes128CbcCipher().apply { setKey(key, iv, AesPadding.PKCS7) }

        val plain = "Hello River 2 Pro!".toByteArray(Charsets.UTF_8)
        val encrypted = cipher.encrypt(plain)
        assertEquals(32, encrypted.size)
        assertArrayEquals(plain, cipher.decrypt(encrypted))
    }

    @Test
    fun authHashMatchesUppercaseMd5Hex() {
        val hash = EcoFlowCrypto.authHashAscii("123456789", "R621ZAB4ZF001234")
        assertEquals(32, hash.size)
        val str = String(hash, Charsets.US_ASCII)
        assertTrue(str.all { it in '0'..'9' || it in 'A'..'F' })
    }

    @Test
    fun packetAndType7FrameAssemblerRoundTripAcrossChunks() {
        val key = ByteArray(16) { (it * 3 + 7).toByte() }
        val iv = ByteArray(16) { (it * 5 + 11).toByte() }
        val cipher = Aes128CbcCipher().apply { setKey(key, iv, AesPadding.PKCS7) }
        val assembler = FrameAssembler(encryptType = 7, cipher = cipher)

        val original = BlePacket(
            src = 0x21,
            dst = 0x35,
            cmdSet = 0x35,
            cmdId = 0x86,
            payload = EcoFlowCrypto.authHashAscii("98765", "R621TEST0001"),
        )
        val wire = assembler.encodePacket(original)

        // Feed in small 7-byte BLE MTU chunks
        val recovered = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < wire.size) {
            val end = minOf(offset + 7, wire.size)
            recovered += assembler.feed(wire.copyOfRange(offset, end))
            offset = end
        }
        assertEquals(1, recovered.size)
        val parsed = BlePacket.fromBytes(recovered.first())
        assertNotNull(parsed)
        assertEquals(original.src, parsed!!.src)
        assertEquals(original.dst, parsed.dst)
        assertEquals(original.cmdSet, parsed.cmdSet)
        assertEquals(original.cmdId, parsed.cmdId)
        assertArrayEquals(original.payload, parsed.payload)
    }

    @Test
    fun advertisementParserExtractsRiver2ProSerialAndEncryptType() {
        val payload = ByteArray(24)
        payload[0] = 0x01
        val sn = "R621ZEB4HFJC1234".toByteArray(Charsets.US_ASCII)
        System.arraycopy(sn, 0, payload, 1, sn.size)
        payload[22] = (7 shl 3).toByte()

        val adv = EcoFlowAdvertisement.parseManufacturerPayload(payload)
        assertNotNull(adv)
        assertEquals("R621ZEB4HFJC1234", adv!!.serialNumber)
        assertEquals(7, adv.encryptType)
        assertTrue(adv.isRiver2)
    }

    @Test
    fun river2TelemetryAccumulatorCombinesPdBmsAndEmsPackets() {
        val acc = River2TelemetryAccumulator()

        // BMS packet: soc=19.6f at offset 53, temp=27 at offset 20
        val bms = ByteArray(60)
        bms[20] = 27
        ByteBuffer.wrap(bms, 53, 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(19.6f)
        assertNull(acc.apply(BlePacket(0x03, 0x21, 0x20, 0x32, bms), 1000L))

        // EMS packet: chg_remain=90 min at 17, dsg_remain=45 min at 21
        val ems = ByteArray(30)
        ByteBuffer.wrap(ems, 17, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(90)
        ByteBuffer.wrap(ems, 21, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(45)
        assertNull(acc.apply(BlePacket(0x03, 0x21, 0x20, 0x02, ems), 1500L))

        // PD packet: watts_out=185 at 15, watts_in=0 at 17
        val pd = ByteArray(40)
        ByteBuffer.wrap(pd, 15, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(185)
        ByteBuffer.wrap(pd, 17, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(0)
        val status = acc.apply(BlePacket(0x02, 0x21, 0x20, 0x02, pd), 2000L)

        assertNotNull(status)
        assertEquals(20, status!!.soc)
        assertEquals(0, status.wattsInSum)
        assertEquals(185, status.wattsOutSum)
        assertEquals(45, status.remainTimeMinutes)
        assertEquals(27, status.temperatureCelsius)
        assertTrue(status.isOnline)

        // Now power returns: watts_in=320 -> uses chg_remain=90
        ByteBuffer.wrap(pd, 17, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(320)
        val charging = acc.apply(BlePacket(0x02, 0x21, 0x20, 0x02, pd), 3000L)
        assertNotNull(charging)
        assertEquals(320, charging!!.wattsInSum)
        assertEquals(90, charging.remainTimeMinutes)
    }

    @Test
    fun parseLoginUserIdExtractsNumericId() {
        val json = """{"code":"0","message":"Success","data":{"user":{"userId":"1234567890123456789"}}}"""
        assertEquals("1234567890123456789", parseLoginUserId(json))
    }
}
