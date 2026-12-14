package com.mutya.ecodroid.ble

import android.util.Base64
import com.mutya.ecodroid.data.UserSettings
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * One-shot helper to retrieve the numeric EcoFlow account userId required for BLE authentication
 * (MD5(userId + serialNumber)). Credentials are never persisted.
 */
class EcoFlowAccountClient(private val client: OkHttpClient = OkHttpClient()) {
    private val requestClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun fetchUserId(
        email: String,
        password: String,
        host: String = UserSettings.DEFAULT_API_HOST,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val trimmedEmail = email.trim()
            require(trimmedEmail.isNotBlank() && password.isNotBlank()) {
                "Укажите email и пароль аккаунта EcoFlow"
            }
            require(host == UserSettings.DEFAULT_API_HOST || host == UserSettings.GLOBAL_API_HOST) {
                "Unsupported EcoFlow API host"
            }
            val encodedPassword = Base64.encodeToString(password.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val payload = buildJsonObject {
                put("scene", "IOT_APP")
                put("appVersion", "1.0.0")
                put("email", trimmedEmail)
                put("password", encodedPassword)
                putJsonObject("oauth") {
                    put("bundleId", "com.ef.EcoFlow")
                }
                put("userType", "ECOFLOW")
            }.toString()

            val request = Request.Builder()
                .url("$host/auth/login")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            requestClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("EcoFlow login returned HTTP ${response.code}")
                }
                val body = response.body?.string() ?: throw IOException("Empty login response")
                Result.success(parseLoginUserId(body))
            }
        } catch (exception: IOException) {
            Result.failure(exception)
        } catch (exception: IllegalArgumentException) {
            Result.failure(exception)
        }
    }
}

internal fun parseLoginUserId(body: String): String {
    val root = Json.parseToJsonElement(body) as? JsonObject
        ?: throw IllegalArgumentException("Некорректный ответ сервера EcoFlow")
    val code = (root["code"] as? JsonPrimitive)?.contentOrNull
    if (code != "0") {
        val message = (root["message"] as? JsonPrimitive)?.contentOrNull ?: "code=$code"
        throw IllegalArgumentException("Ошибка входа EcoFlow: $message")
    }
    val data = root["data"] as? JsonObject
        ?: throw IllegalArgumentException("Ответ входа не содержит данных пользователя")
    val user = data["user"] as? JsonObject
        ?: throw IllegalArgumentException("Ответ входа не содержит объект user")
    val userId = (user["userId"] as? JsonPrimitive)?.contentOrNull?.trim()
    require(!userId.isNullOrBlank()) { "Не удалось извлечь userId из ответа EcoFlow" }
    return userId
}
