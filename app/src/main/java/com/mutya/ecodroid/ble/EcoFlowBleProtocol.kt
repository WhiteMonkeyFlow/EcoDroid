package com.mutya.ecodroid.ble

import com.mutya.ecodroid.network.EcoFlowStatus
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class BlePacket(
    val src: Int,
    val dst: Int,
    val cmdSet: Int,
    val cmdId: Int,
    val payload: ByteArray,
    val version: Int = 2,
    val seq: ByteArray = ByteArray(4),
    val dsrc: Int = 0,
    val ddst: Int = 0,
) {
    fun toBytes(): ByteArray {
        val out = ByteArrayOutputStream(20 + payload.size)
        out.write(PACKET_PREFIX)
        out.write(version and 0xFF)
        out.write(payload.size and 0xFF)
        out.write((payload.size ushr 8) and 0xFF)
        val header = out.toByteArray()
        out.write(EcoFlowCrc.crc8(header))
        out.write(0x0D)
        out.write(if (seq.size == 4) seq else ByteArray(4))
        out.write(0x00)
        out.write(0x00)
        out.write(src and 0xFF)
        out.write(dst and 0xFF)
        if ((version and 0x0F) >= 3) {
            out.write(dsrc and 0xFF)
            out.write(ddst and 0xFF)
        }
        out.write(cmdSet and 0xFF)
        out.write(cmdId and 0xFF)
        out.write(payload)
        val body = out.toByteArray()
        val crc = EcoFlowCrc.crc16(body)
        out.write(crc and 0xFF)
        out.write((crc ushr 8) and 0xFF)
        return out.toByteArray()
    }

    companion object {
        const val PACKET_PREFIX = 0xAA

        fun fromBytes(data: ByteArray): BlePacket? {
            if (data.size < 5 || (data[0].toInt() and 0xFF) != PACKET_PREFIX) return null
            val versionByte = data[1].toInt() and 0xFF
            if (versionByte == 4) return null
            val version = versionByte and 0x0F
            val sentinelFormat = (versionByte and 0x10) != 0
            if (version != 2 && version != 3) return null
            if ((version == 2 && data.size < 18) || (version == 3 && data.size < 20)) return null

            val payloadLen = rdU16(data, 2)
            if (!sentinelFormat) {
                val expectedCrc = rdU16(data, data.size - 2)
                if (EcoFlowCrc.crc16(data, 0, data.size - 2) != expectedCrc) return null
            }
            if (EcoFlowCrc.crc8(data, 0, 4) != (data[4].toInt() and 0xFF)) return null

            val payloadStart = if (version == 2) 16 else 18
            if (payloadStart + payloadLen > data.size) return null

            val seq = data.copyOfRange(6, 10)
            val src = data[12].toInt() and 0xFF
            val dst = data[13].toInt() and 0xFF
            val dsrc: Int
            val ddst: Int
            val cmdSet: Int
            val cmdId: Int
            if (version == 2) {
                dsrc = 0
                ddst = 0
                cmdSet = data[14].toInt() and 0xFF
                cmdId = data[15].toInt() and 0xFF
            } else {
                dsrc = data[14].toInt() and 0xFF
                ddst = data[15].toInt() and 0xFF
                cmdSet = data[16].toInt() and 0xFF
                cmdId = data[17].toInt() and 0xFF
            }

            var payload = data.copyOfRange(payloadStart, payloadStart + payloadLen)
            if (sentinelFormat && payload.size >= 2 &&
                (payload[payload.size - 2].toInt() and 0xFF) == 0xBB &&
                (payload[payload.size - 1].toInt() and 0xFF) == 0xBB
            ) {
                payload = payload.copyOf(payload.size - 2)
            }
            return BlePacket(src, dst, cmdSet, cmdId, payload, versionByte, seq, dsrc, ddst)
        }
    }
}

internal object EncPacketCodec {
    private const val PREFIX_0 = 0x5A
    private const val PREFIX_1 = 0x5A
    const val FRAME_HANDSHAKE = 0x00
    const val FRAME_PROTOCOL = 0x01

    fun encode(frameType: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        out.write(PREFIX_0)
        out.write(PREFIX_1)
        out.write((frameType shl 4) and 0xFF)
        out.write(0x01)
        val totalLen = payload.size + 2
        out.write(totalLen and 0xFF)
        out.write((totalLen ushr 8) and 0xFF)
        out.write(payload)
        val body = out.toByteArray()
        val crc = EcoFlowCrc.crc16(body)
        out.write(crc and 0xFF)
        out.write((crc ushr 8) and 0xFF)
        return out.toByteArray()
    }
}

internal class SimplePacketParser {
    private var buffer = ByteArray(0)

    fun reset() {
        buffer = ByteArray(0)
    }

    fun feed(chunk: ByteArray): List<ByteArray> {
        val frames = mutableListOf<ByteArray>()
        if (buffer.size + chunk.size > MAX_BUFFER) {
            buffer = ByteArray(0)
        }
        buffer += chunk

        while (buffer.isNotEmpty()) {
            val start = findEncPrefix(buffer, 0)
            if (start < 0) {
                buffer = ByteArray(0)
                break
            }
            if (start > 0) {
                buffer = buffer.copyOfRange(start, buffer.size)
            }
            if (buffer.size < 8) break

            val dataEnd = 6 + rdU16(buffer, 4)
            if (dataEnd > buffer.size) {
                val next = findEncPrefix(buffer, 2)
                if (next >= 0) {
                    buffer = buffer.copyOfRange(next, buffer.size)
                    continue
                }
                break
            }
            if (dataEnd < 8) {
                buffer = buffer.copyOfRange(2, buffer.size)
                continue
            }
            val expectedCrc = rdU16(buffer, dataEnd - 2)
            if (EcoFlowCrc.crc16(buffer, 0, dataEnd - 2) != expectedCrc) {
                buffer = buffer.copyOfRange(2, buffer.size)
                continue
            }
            frames += buffer.copyOfRange(6, dataEnd - 2)
            buffer = buffer.copyOfRange(dataEnd, buffer.size)
        }
        return frames
    }

    companion object {
        private const val MAX_BUFFER = 8192

        private fun findEncPrefix(data: ByteArray, from: Int): Int {
            for (i in from until data.size - 1) {
                if ((data[i].toInt() and 0xFF) == 0x5A && (data[i + 1].toInt() and 0xFF) == 0x5A) {
                    return i
                }
            }
            return -1
        }
    }
}

internal class FrameAssembler(
    private val encryptType: Int,
    private val cipher: Aes128CbcCipher,
) {
    private val encParser = SimplePacketParser()
    private var rawBuffer = ByteArray(0)

    fun reset() {
        encParser.reset()
        rawBuffer = ByteArray(0)
    }

    fun encodePacket(packet: BlePacket): ByteArray {
        val raw = packet.toBytes()
        return when (encryptType) {
            0 -> raw
            1 -> {
                val encrypted = cipher.encrypt(raw.copyOfRange(5, raw.size))
                raw.copyOfRange(0, 5) + encrypted
            }
            else -> {
                val encrypted = cipher.encrypt(raw)
                EncPacketCodec.encode(EncPacketCodec.FRAME_PROTOCOL, encrypted)
            }
        }
    }

    fun feed(chunk: ByteArray): List<ByteArray> {
        return when (encryptType) {
            0 -> feedRaw(chunk, encrypted = false)
            1 -> feedRaw(chunk, encrypted = true)
            else -> {
                val frames = encParser.feed(chunk)
                val packets = mutableListOf<ByteArray>()
                for (frame in frames) {
                    val decrypted = cipher.decrypt(frame)
                    extractInnerPackets(decrypted, packets)
                }
                packets
            }
        }
    }

    private fun feedRaw(chunk: ByteArray, encrypted: Boolean): List<ByteArray> {
        if (rawBuffer.size + chunk.size > 8192) rawBuffer = ByteArray(0)
        rawBuffer += chunk
        val packets = mutableListOf<ByteArray>()
        while (rawBuffer.size >= 5) {
            val start = rawBuffer.indexOfFirst { (it.toInt() and 0xFF) == BlePacket.PACKET_PREFIX }
            if (start < 0) {
                rawBuffer = ByteArray(0)
                break
            }
            if (start > 0) rawBuffer = rawBuffer.copyOfRange(start, rawBuffer.size)
            if (rawBuffer.size < 5) break
            if (EcoFlowCrc.crc8(rawBuffer, 0, 4) != (rawBuffer[4].toInt() and 0xFF)) {
                rawBuffer = rawBuffer.copyOfRange(1, rawBuffer.size)
                continue
            }
            val version = rawBuffer[1].toInt() and 0x0F
            val headerLen = if (version == 3) 18 else 16
            val payloadLen = rdU16(rawBuffer, 2)
            val plainTotal = headerLen + payloadLen + 2
            val frameLen = if (encrypted) {
                5 + (((plainTotal - 5) + 15) / 16) * 16
            } else {
                plainTotal
            }
            if (rawBuffer.size < frameLen) break
            val frame = rawBuffer.copyOfRange(0, frameLen)
            rawBuffer = rawBuffer.copyOfRange(frameLen, rawBuffer.size)
            val packetBytes = if (encrypted) {
                val dec = cipher.decrypt(frame.copyOfRange(5, frame.size))
                val combined = frame.copyOfRange(0, 5) + dec
                combined.copyOf(minOf(combined.size, plainTotal))
            } else {
                frame
            }
            packets += packetBytes
        }
        return packets
    }

    private fun extractInnerPackets(decrypted: ByteArray, out: MutableList<ByteArray>) {
        var pos = 0
        while (pos + 5 <= decrypted.size) {
            if ((decrypted[pos].toInt() and 0xFF) != BlePacket.PACKET_PREFIX) {
                pos++
                continue
            }
            if (EcoFlowCrc.crc8(decrypted, pos, 4) != (decrypted[pos + 4].toInt() and 0xFF)) {
                pos++
                continue
            }
            val versionByte = decrypted[pos + 1].toInt() and 0xFF
            val version = versionByte and 0x0F
            val sentinel = (versionByte and 0x10) != 0
            val headerLen = if (version == 3) 18 else 16
            val payloadLen = rdU16(decrypted, pos + 2)
            val totalLen = headerLen + payloadLen + (if (sentinel) 0 else 2)
            if (pos + totalLen > decrypted.size) {
                // Fallback: try whole slice from pos
                out += decrypted.copyOfRange(pos, decrypted.size)
                break
            }
            out += decrypted.copyOfRange(pos, pos + totalLen)
            pos += totalLen
        }
    }
}

internal data class EcoFlowAdvertisement(
    val serialNumber: String,
    val encryptType: Int,
) {
    val isRiver2: Boolean
        get() = RIVER2_SN_PREFIXES.any { serialNumber.startsWith(it, ignoreCase = true) }

    companion object {
        const val MANUFACTURER_ID = 0xB5B5
        private val RIVER2_SN_PREFIXES = listOf("R601", "R603", "R611", "R613", "R621", "R623")

        /**
         * Parses EcoFlow BLE manufacturer-specific data (payload AFTER the 2-byte company ID 0xB5B5,
         * matching Android's ScanRecord.getManufacturerSpecificData(0xB5B5)).
         */
        fun parseManufacturerPayload(data: ByteArray): EcoFlowAdvertisement? {
            if (data.size < 17) return null
            val snBytes = data.copyOfRange(1, 17)
            val snEnd = snBytes.indexOfFirst { it == 0.toByte() }.let { if (it < 0) snBytes.size else it }
            val sn = String(snBytes, 0, snEnd, Charsets.US_ASCII).trim()
            if (sn.isBlank()) return null
            val encryptType = if (data.size > 22) {
                ((data[22].toInt() and 0b0111000) ushr 3)
            } else {
                7
            }
            return EcoFlowAdvertisement(serialNumber = sn, encryptType = encryptType)
        }
    }
}

internal class River2TelemetryAccumulator {
    private var soc: Int? = null
    private var wattsIn: Int? = null
    private var wattsOut: Int? = null
    private var invInputWatts: Int? = null
    private var invOutputWatts: Int? = null
    private var chgRemainMinutes: Int? = null
    private var dsgRemainMinutes: Int? = null
    private var temperatureCelsius: Int? = null

    fun reset() {
        soc = null
        wattsIn = null
        wattsOut = null
        invInputWatts = null
        invOutputWatts = null
        chgRemainMinutes = null
        dsgRemainMinutes = null
        temperatureCelsius = null
    }

    fun apply(packet: BlePacket, nowMillis: Long): EcoFlowStatus? {
        val p = packet.payload
        var updated = false
        when {
            packet.src == 0x02 && packet.cmdSet == 0x20 && packet.cmdId == 0x02 -> {
                // DirectPdHeartbeatPack
                rdU16OrNull(p, 15)?.let { wattsOut = it }
                rdU16OrNull(p, 17)?.let { wattsIn = it }
                updated = true
            }
            packet.src == 0x03 && packet.cmdSet == 0x20 && packet.cmdId == 0x02 -> {
                // DirectEmsDeltaHeartbeatPack
                rdU32OrNull(p, 17)?.let { chgRemainMinutes = it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
                rdU32OrNull(p, 21)?.let { dsgRemainMinutes = it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
                updated = true
            }
            packet.src == 0x03 && packet.cmdSet == 0x20 && packet.cmdId == 0x32 -> {
                // DirectBmsMDeltaHeartbeatPack
                rdF32OrNull(p, 53)?.let { rawSoc ->
                    if (rawSoc.isFinite() && rawSoc in 0f..100f) {
                        soc = rawSoc.roundToInt().coerceIn(0, 100)
                    }
                }
                rdU8OrNull(p, 20)?.let { temperatureCelsius = it }
                updated = true
            }
            packet.src == 0x04 && packet.cmdId == 0x02 -> {
                // DirectInvDeltaHeartbeatPack
                rdU16OrNull(p, 9)?.let { invInputWatts = it }
                rdU16OrNull(p, 11)?.let { invOutputWatts = it }
                updated = true
            }
        }
        if (!updated) return null
        return currentStatus(nowMillis)
    }

    fun currentStatus(nowMillis: Long): EcoFlowStatus? {
        val currentSoc = soc ?: return null
        val inW = wattsIn ?: invInputWatts ?: return null
        val outW = wattsOut ?: invOutputWatts ?: return null
        val remain = if (inW > 0) {
            chgRemainMinutes ?: dsgRemainMinutes ?: 0
        } else {
            dsgRemainMinutes ?: chgRemainMinutes ?: 0
        }.coerceAtLeast(0)
        return EcoFlowStatus(
            soc = currentSoc,
            wattsInSum = inW.coerceAtLeast(0),
            wattsOutSum = outW.coerceAtLeast(0),
            remainTimeMinutes = remain,
            temperatureCelsius = temperatureCelsius,
            isOnline = true,
            updatedAtMillis = nowMillis,
        )
    }
}

private fun rdU8OrNull(data: ByteArray, offset: Int): Int? =
    if (offset + 1 <= data.size) data[offset].toInt() and 0xFF else null

private fun rdU16(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

private fun rdU16OrNull(data: ByteArray, offset: Int): Int? =
    if (offset + 2 <= data.size) rdU16(data, offset) else null

private fun rdU32OrNull(data: ByteArray, offset: Int): Long? {
    if (offset + 4 > data.size) return null
    return (data[offset].toLong() and 0xFFL) or
        ((data[offset + 1].toLong() and 0xFFL) shl 8) or
        ((data[offset + 2].toLong() and 0xFFL) shl 16) or
        ((data[offset + 3].toLong() and 0xFFL) shl 24)
}

private fun rdF32OrNull(data: ByteArray, offset: Int): Float? {
    if (offset + 4 > data.size) return null
    return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float
}
