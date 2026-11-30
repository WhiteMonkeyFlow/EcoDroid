package com.mutya.ecodroid.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.mutya.ecodroid.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class AppUpdate(val versionCode: Int, val downloadUrl: String)

class InstallPermissionRequiredException : Exception("Installation permission is required")

class AppUpdater(private val client: OkHttpClient = OkHttpClient()) {
    suspend fun checkForUpdate(): AppUpdate? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "EcoDroid")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("GitHub returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("GitHub returned an empty response")
            val update = parseLatestRelease(body.string())
            update.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        }
    }

    suspend fun downloadAndInstallApk(context: Context, downloadUrl: String, onProgress: (Int) -> Unit) {
        downloadAndInstallApk(context, downloadUrl, null, onProgress)
    }

    suspend fun downloadAndInstallApk(context: Context, update: AppUpdate, onProgress: (Int) -> Unit) {
        downloadAndInstallApk(context, update.downloadUrl, update.versionCode, onProgress)
    }

    private suspend fun downloadAndInstallApk(
        context: Context,
        downloadUrl: String,
        expectedVersionCode: Int?,
        onProgress: (Int) -> Unit,
    ) {
        requireValidAssetUrl(downloadUrl)
        val appContext = context.applicationContext
        val apk = withContext(Dispatchers.IO) {
            val directory = File(appContext.cacheDir, "updates")
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw IOException("Cannot create update cache directory")
            }
            val temporary = File.createTempFile("download-", ".apk", directory)
            try {
                val request = Request.Builder().url(downloadUrl).header("User-Agent", "EcoDroid").build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("APK download returned HTTP ${response.code}")
                    if (!response.request.url.isHttps) throw IOException("APK download used an insecure redirect")
                    val body = response.body ?: throw IOException("APK download returned an empty body")
                    val length = body.contentLength()
                    if (length > MAX_APK_BYTES) throw IOException("APK is too large")
                    var written = 0L
                    var lastProgress = -2
                    suspend fun report(progress: Int) {
                        if (progress != lastProgress) {
                            lastProgress = progress
                            withContext(Dispatchers.Main) { onProgress(progress) }
                        }
                    }
                    report(if (length > 0) 0 else -1)
                    body.byteStream().use { input ->
                        temporary.outputStream().buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = input.read(buffer)
                                if (count == -1) break
                                written += count
                                if (written > MAX_APK_BYTES) throw IOException("APK is too large")
                                output.write(buffer, 0, count)
                                if (length > 0) report(((written * 100 / length).coerceIn(0, 99)).toInt())
                            }
                        }
                    }
                    if (written == 0L || (length >= 0 && written != length)) {
                        throw IOException("APK download was incomplete")
                    }
                    verifyApk(appContext, temporary, expectedVersionCode)
                    val destination = File(directory, "EcoDroid.apk")
                    if (destination.exists() && !destination.delete()) throw IOException("Cannot replace cached APK")
                    if (!temporary.renameTo(destination)) throw IOException("Cannot save downloaded APK")
                    report(100)
                    destination
                }
            } finally {
                if (temporary.exists() && !temporary.delete()) {
                    android.util.Log.w("AppUpdater", "Could not delete incomplete update download")
                }
            }
        }
        launchInstaller(context, apk)
    }

    suspend fun installDownloadedApk(context: Context) {
        val apk = File(context.cacheDir, "updates/EcoDroid.apk")
        withContext(Dispatchers.IO) { verifyApk(context.applicationContext, apk) }
        launchInstaller(context, apk)
    }

    private suspend fun launchInstaller(context: Context, apk: File) = withContext(Dispatchers.Main) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            throw InstallPermissionRequiredException()
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun verifyApk(context: Context, file: File, expectedVersionCode: Int? = null) {
        if (!file.isFile || file.length() == 0L) throw IOException("Downloaded APK is missing")
        val manager = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw IOException("Downloaded file is not a valid APK")
        if (archive.packageName != context.packageName) throw IOException("APK package name does not match")
        validateDownloadedVersion(PackageInfoCompat.getLongVersionCode(archive), BuildConfig.VERSION_CODE, expectedVersionCode)
        val installed = try {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(context.packageName, flags)
        } catch (exception: PackageManager.NameNotFoundException) {
            throw IOException("Installed app package could not be verified", exception)
        }
        if (signatures(archive) != signatures(installed)) {
            throw IOException("APK signing key does not match the installed app")
        }
    }

    @Suppress("DEPRECATION")
    private fun signatures(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        if (signatures.isNullOrEmpty()) throw IOException("APK signing certificate is missing")
        return signatures.map { it.toCharsString() }.toSet()
    }

    private companion object {
        const val RELEASE_URL = "https://api.github.com/repos/WhiteMonkeyFlow/EcoDroid/releases/tags/latest"
        const val MAX_APK_BYTES = 256L * 1024 * 1024
    }
}

internal fun validateDownloadedVersion(actual: Long, installed: Int, expected: Int?) {
    if (actual <= installed.toLong()) throw IOException("Downloaded APK is not newer than the installed app")
    if (expected != null && actual != expected.toLong()) {
        throw IOException("APK version does not match the GitHub release")
    }
}

internal fun parseLatestRelease(body: String): AppUpdate {
    val root = Json.parseToJsonElement(body) as? JsonObject
        ?: throw IllegalArgumentException("Invalid GitHub release")
    val name = (root["name"] as? JsonPrimitive)?.contentOrNull
        ?: throw IllegalArgumentException("Release name is missing")
    val version = Regex("""(?<!\d)1\.0\.(\d+)(?!\d)""").find(name)?.groupValues?.get(1)?.toIntOrNull()
        ?: throw IllegalArgumentException("Release version is invalid")
    require(version > 0) { "Release version is invalid" }
    val assets = root["assets"] as? JsonArray
        ?: throw IllegalArgumentException("Release assets are missing")
    val apk = assets.mapNotNull { it as? JsonObject }.firstOrNull {
        (it["name"] as? JsonPrimitive)?.contentOrNull == "EcoDroid.apk"
    } ?: throw IllegalArgumentException("EcoDroid.apk is missing from the release")
    val url = (apk["browser_download_url"] as? JsonPrimitive)?.contentOrNull
        ?: throw IllegalArgumentException("APK download URL is missing")
    requireValidAssetUrl(url)
    return AppUpdate(version, url)
}

internal fun requireValidAssetUrl(url: String) {
    val parsed = url.toHttpUrlOrNull()
    require(
        parsed != null && parsed.isHttps && parsed.host == "github.com" &&
            parsed.pathSegments == listOf("WhiteMonkeyFlow", "EcoDroid", "releases", "download", "latest", "EcoDroid.apk") &&
            parsed.query == null && parsed.fragment == null && parsed.username.isEmpty() && parsed.password.isEmpty(),
    ) { "Untrusted APK download URL" }
}
