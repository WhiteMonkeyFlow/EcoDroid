package com.mutya.ecodroid.ble

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object EcoFlowCrc {
    fun crc8(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
        }
        return crc
    }

    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0
        for (i in offset until offset + length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) {
                    ((crc ushr 1) xor 0xA001) and 0xFFFF
                } else {
                    (crc ushr 1) and 0xFFFF
                }
            }
        }
        return crc
    }
}

internal object EcoFlowCrypto {
    const val KEYDATA_SIZE = 65280

    fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

    fun authHashAscii(userId: String, serialNumber: String): ByteArray {
        val digest = md5((userId + serialNumber).toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        return hex.toByteArray(Charsets.US_ASCII)
    }

    fun deriveSessionKey(keyData: ByteArray, seed: ByteArray, sRand: ByteArray): ByteArray? {
        if (seed.size < 2 || sRand.size < 16) return null
        val pos = (seed[0].toInt() and 0xFF) * 0x10 + (((seed[1].toInt() and 0xFF) - 1) and 0xFF) * 0x100
        if (pos < 0 || pos + 16 > keyData.size) return null
        val material = ByteArray(32)
        System.arraycopy(keyData, pos, material, 0, 16)
        System.arraycopy(sRand, 0, material, 16, 16)
        return md5(material)
    }
}

internal enum class AesPadding { PKCS7, ZERO }

internal class Aes128CbcCipher {
    private var key: ByteArray = ByteArray(16)
    private var iv: ByteArray = ByteArray(16)
    private var padding: AesPadding = AesPadding.PKCS7

    fun setKey(newKey: ByteArray, newIv: ByteArray, newPadding: AesPadding) {
        require(newKey.size >= 16 && newIv.size >= 16) { "AES-128-CBC requires 16-byte key and IV" }
        key = newKey.copyOf(16)
        iv = newIv.copyOf(16)
        padding = newPadding
    }

    fun encrypt(plain: ByteArray): ByteArray {
        val paddedLen = when (padding) {
            AesPadding.PKCS7 -> (plain.size / 16 + 1) * 16
            AesPadding.ZERO -> ((plain.size + 15) / 16).coerceAtLeast(1) * 16
        }
        val padByte: Byte = when (padding) {
            AesPadding.PKCS7 -> (paddedLen - plain.size).toByte()
            AesPadding.ZERO -> 0
        }
        val padded = ByteArray(paddedLen) { idx -> if (idx < plain.size) plain[idx] else padByte }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(padded)
    }

    fun decrypt(cipherText: ByteArray): ByteArray {
        val aligned = cipherText.size - (cipherText.size % 16)
        if (aligned == 0) return cipherText.copyOf()
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val out = cipher.doFinal(cipherText, 0, aligned)
        if (padding == AesPadding.ZERO) return out

        val pad = out[aligned - 1].toInt() and 0xFF
        if (pad in 1..16 && pad <= aligned) {
            for (i in aligned - pad until aligned) {
                if ((out[i].toInt() and 0xFF) != pad) return out
            }
            return out.copyOf(aligned - pad)
        }
        return out
    }
}

/**
 * Pure-Kotlin SECP160r1 ECDH implementation (20-byte coordinates, 40-byte raw X||Y public keys).
 * Avoids requiring an external JCA provider for secp160r1 on Android.
 */
internal class Secp160r1Ecdh(
    private val random: SecureRandom = SecureRandom(),
) {
    data class EcPoint(val x: BigInteger, val y: BigInteger)

    var privateKey: BigInteger = BigInteger.ONE
        private set
    var publicKey: ByteArray = ByteArray(PUBLIC_KEY_SIZE)
        private set

    fun generateKeypair() {
        val d = randomPrivateKey()
        setPrivateKey(d)
    }

    internal fun setPrivateKey(d: BigInteger) {
        require(d > BigInteger.ZERO && d < N) { "Private key out of range" }
        privateKey = d
        val q = multiply(G, d) ?: error("Failed to derive public key")
        publicKey = encodePoint(q)
    }

    fun computeSharedSecret(peerPublicKey: ByteArray): ByteArray? {
        if (peerPublicKey.size < PUBLIC_KEY_SIZE) return null
        val peerX = BigInteger(1, peerPublicKey.copyOfRange(0, COORD_SIZE))
        val peerY = BigInteger(1, peerPublicKey.copyOfRange(COORD_SIZE, PUBLIC_KEY_SIZE))
        val peer = EcPoint(peerX, peerY)
        if (!isOnCurve(peer)) return null
        val shared = multiply(peer, privateKey) ?: return null
        return toFixedBytes(shared.x, SHARED_SECRET_SIZE)
    }

    private fun randomPrivateKey(): BigInteger {
        val bytes = ByteArray(21)
        while (true) {
            random.nextBytes(bytes)
            val candidate = BigInteger(1, bytes).mod(N - BigInteger.ONE) + BigInteger.ONE
            if (candidate > BigInteger.ZERO && candidate < N) return candidate
        }
    }

    companion object {
        const val COORD_SIZE = 20
        const val PUBLIC_KEY_SIZE = 40
        const val SHARED_SECRET_SIZE = 20

        // Standard SECP160r1 domain parameters (SEC 2 v1.0)
        private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF7FFFFFFF", 16)
        private val A = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF7FFFFFFC", 16)
        private val B = BigInteger("1C97BEFC54BD7A8B65ACF89F81D4D4ADC565FA45", 16)
        private val GX = BigInteger("4A96B5688EF573284664698968C38BB913CBFC82", 16)
        private val GY = BigInteger("23A628553168947D59DCC912042351377AC5FB32", 16)
        private val N = BigInteger("0100000000000000000001F4C8F927AED3CA752257", 16)
        private val TWO = BigInteger.valueOf(2)
        private val THREE = BigInteger.valueOf(3)
        private val G = EcPoint(GX, GY)

        internal fun isOnCurve(point: EcPoint): Boolean {
            if (point.x < BigInteger.ZERO || point.x >= P || point.y < BigInteger.ZERO || point.y >= P) {
                return false
            }
            val lhs = point.y.modPow(TWO, P)
            val rhs = (point.x.modPow(THREE, P) + A * point.x + B).mod(P)
            return lhs == rhs
        }

        private fun add(p1: EcPoint?, p2: EcPoint?): EcPoint? {
            if (p1 == null) return p2
            if (p2 == null) return p1
            if (p1.x == p2.x) {
                if ((p1.y + p2.y).mod(P) == BigInteger.ZERO) return null
                return doublePoint(p1)
            }
            val num = (p2.y - p1.y).mod(P)
            val den = (p2.x - p1.x).mod(P).modInverse(P)
            val lambda = (num * den).mod(P)
            val x3 = (lambda * lambda - p1.x - p2.x).mod(P)
            val y3 = (lambda * (p1.x - x3) - p1.y).mod(P)
            return EcPoint(x3, y3)
        }

        private fun doublePoint(p: EcPoint?): EcPoint? {
            if (p == null || p.y == BigInteger.ZERO) return null
            val num = (THREE * p.x * p.x + A).mod(P)
            val den = (TWO * p.y).mod(P).modInverse(P)
            val lambda = (num * den).mod(P)
            val x3 = (lambda * lambda - TWO * p.x).mod(P)
            val y3 = (lambda * (p.x - x3) - p.y).mod(P)
            return EcPoint(x3, y3)
        }

        private fun multiply(base: EcPoint, scalar: BigInteger): EcPoint? {
            var result: EcPoint? = null
            var addend: EcPoint? = base
            for (bit in 0 until scalar.bitLength()) {
                if (scalar.testBit(bit)) {
                    result = add(result, addend)
                }
                addend = doublePoint(addend)
            }
            return result
        }

        private fun encodePoint(point: EcPoint): ByteArray {
            val out = ByteArray(PUBLIC_KEY_SIZE)
            System.arraycopy(toFixedBytes(point.x, COORD_SIZE), 0, out, 0, COORD_SIZE)
            System.arraycopy(toFixedBytes(point.y, COORD_SIZE), 0, out, COORD_SIZE, COORD_SIZE)
            return out
        }

        internal fun toFixedBytes(value: BigInteger, size: Int): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(size)
            if (raw.size >= size) {
                System.arraycopy(raw, raw.size - size, out, 0, size)
            } else {
                System.arraycopy(raw, 0, out, size - raw.size, raw.size)
            }
            return out
        }
    }
}
