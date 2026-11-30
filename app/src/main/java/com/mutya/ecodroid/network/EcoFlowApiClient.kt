package com.mutya.ecodroid.network

import com.mutya.ecodroid.data.UserSettings
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.ceil

data class EcoFlowStatus(
    val soc: Int,
    val wattsInSum: Int,
    val wattsOutSum: Int,
    val remainTimeMinutes: Int,
    val temperatureCelsius: Int?,
    val isOnline: Boolean,
    val updatedAtMillis: Long,
)

class EcoFlowApiClient(private val client: OkHttpClient = OkHttpClient()) {
    private val random = SecureRandom()
    private val requestClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun fetchDeviceQuota(
        accessKey: String,
        secretKey: String,
        sn: String,
        host: String,
    ): Result<EcoFlowStatus> = withContext(Dispatchers.IO) {
        try {
            require(accessKey.isNotBlank() && secretKey.isNotBlank() && sn.isNotBlank()) {
                "EcoFlow credentials and device serial must not be blank"
            }
            require(host == UserSettings.DEFAULT_API_HOST || host == UserSettings.GLOBAL_API_HOST) {
                "Unsupported EcoFlow API host"
            }
            val nonce = (100_000 + random.nextInt(900_000)).toString()
            val timestamp = System.currentTimeMillis().toString()
            val url = "$host/iot-open/sign/device/quota/all".toHttpUrl()
                .newBuilder()
                .addQueryParameter("sn", sn)
                .build()
            val request = Request.Builder()
                .url(url)
                .header("accessKey", accessKey)
                .header("nonce", nonce)
                .header("timestamp", timestamp)
                .header("sign", signQuotaRequest(sn, accessKey, nonce, timestamp, secretKey))
                .header("Content-Type", "application/json;charset=UTF-8")
                .build()
            requestClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("EcoFlow API returned HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("EcoFlow API returned an empty body")
                Result.success(parseQuotaResponse(body.string(), System.currentTimeMillis()))
            }
        } catch (exception: IOException) {
            Result.failure(exception)
        } catch (exception: IllegalArgumentException) {
            Result.failure(exception)
        } catch (exception: GeneralSecurityException) {
            Result.failure(exception)
        }
    }
}

internal fun signQuotaRequest(
    sn: String,
    accessKey: String,
    nonce: String,
    timestamp: String,
    secretKey: String,
): String {
    val payload = "sn=$sn&accessKey=$accessKey&nonce=$nonce&timestamp=$timestamp"
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun parseQuotaResponse(body: String, updatedAtMillis: Long): EcoFlowStatus {
    val root = Json.parseToJsonElement(body) as? JsonObject
        ?: throw IllegalArgumentException("EcoFlow response must be an object")
    val code = (root["code"] as? JsonPrimitive)?.contentOrNull
    require(code == "0") { "EcoFlow API returned code ${code ?: "missing"}" }
    val data = root["data"] as? JsonObject
        ?: throw IllegalArgumentException("EcoFlow response is missing its data object")
    if (data.isEmpty()) {
        return EcoFlowStatus(0, 0, 0, 0, null, false, updatedAtMillis)
    }

    fun readNumber(vararg keys: String): Double? {
        for (key in keys) {
            val value = (data[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
            if (value != null && value.isFinite() &&
                value >= Int.MIN_VALUE && value <= Int.MAX_VALUE
            ) {
                return value
            }
        }
        return null
    }

    val soc = requireNotNull(readNumber("pd.soc", "bmsMaster.soc", "ems.lcdShowSoc")) {
        "EcoFlow response is missing battery charge"
    }
    require(soc in 0.0..100.0) { "EcoFlow response has an invalid battery charge" }
    val wattsIn = requireNotNull(readNumber("pd.wattsInSum", "inv.inputWatts")) {
        "EcoFlow response is missing input power"
    }
    val wattsOut = requireNotNull(readNumber("pd.wattsOutSum", "inv.outputWatts")) {
        "EcoFlow response is missing output power"
    }
    val remaining = if (wattsIn > 0) {
        readNumber("pd.remainTime", "ems.chgRemainTime", "ems.dsgRemainTime")
    } else {
        readNumber("pd.remainTime", "ems.dsgRemainTime", "ems.chgRemainTime")
    }
    requireNotNull(remaining) { "EcoFlow response is missing remaining time" }
    require(wattsIn >= 0 && wattsOut >= 0 && remaining >= 0) {
        "EcoFlow response has invalid power or remaining time"
    }
    return EcoFlowStatus(
        soc = soc.toInt(),
        wattsInSum = ceil(wattsIn).toInt(),
        wattsOutSum = wattsOut.toInt(),
        remainTimeMinutes = remaining.toInt(),
        temperatureCelsius = readNumber("bmsMaster.temp", "pd.carTemp")?.toInt(),
        isOnline = true,
        updatedAtMillis = updatedAtMillis,
    )
}
