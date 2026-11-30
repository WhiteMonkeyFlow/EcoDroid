package com.mutya.ecodroid.updater

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppUpdaterTest {
    private val url = "https://github.com/WhiteMonkeyFlow/EcoDroid/releases/download/latest/EcoDroid.apk"

    @Test
    fun parsesPublishedReleaseAndFindsApk() {
        val release = """{"name":"EcoDroid v1.0.123","assets":[{"name":"notes.txt","browser_download_url":"https://example.com/notes"},{"name":"EcoDroid.apk","browser_download_url":"$url"}]}"""
        assertEquals(AppUpdate(123, url), parseLatestRelease(release))
    }

    @Test
    fun rejectsInvalidVersionsAndUntrustedAssets() {
        assertThrows(IllegalArgumentException::class.java) {
            parseLatestRelease("""{"name":"EcoDroid v1.0.x","assets":[]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseLatestRelease("""{"name":"EcoDroid v1.0.2","assets":[{"name":"EcoDroid.apk","browser_download_url":"https://example.com/EcoDroid.apk"}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            requireValidAssetUrl("https://github.com/WhiteMonkeyFlow/EcoDroid/releases/download/latest/EcoDroid.apk?redirect=1")
        }

        @Test
        fun rejectsOldOrMismatchedDownloadedVersions() {
            validateDownloadedVersion(actual = 3, installed = 1, expected = 3)
            assertThrows(IOException::class.java) {
                validateDownloadedVersion(actual = 1, installed = 1, expected = 1)
            }
            assertThrows(IOException::class.java) {
                validateDownloadedVersion(actual = 2, installed = 1, expected = 3)
            }
        }
    }
}
