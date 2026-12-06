package com.flacsentinel.pro.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateManagerTest {

    @Test
    fun `isNewerVersion compares numeric components instead of lexical order`() {
        assertTrue(GitHubOtaParser.isNewerVersion("v1.0.12", "1.0.2"))
        assertTrue(GitHubOtaParser.isNewerVersion("v1.1.0", "1.0.99"))
        assertTrue(GitHubOtaParser.isNewerVersion("2.0", "1.9.9"))
        assertFalse(GitHubOtaParser.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(GitHubOtaParser.isNewerVersion("v1.0.1", "1.0.2"))
        assertFalse(GitHubOtaParser.isNewerVersion("invalid", "1.0.0"))
    }

    @Test
    fun `parseLatestRelease selects signed release apk over unsigned apk and extracts metadata`() {
        val sampleJson = """
            {
              "tag_name": "v1.0.15",
              "name": "FLAC Sentinel Pro v1.0.15",
              "body": "- Fixed track-switch static noise\n- Added OTA installer",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-04T14:00:00Z",
              "assets": [
                {
                  "name": "app-release-unsigned.apk",
                  "size": 24000000,
                  "browser_download_url": "https://github.com/Devan920/flac-sentinel-pro/releases/download/v1.0.15/app-release-unsigned.apk"
                },
                {
                  "name": "FLAC-Sentinel-Pro-v1.0.15.apk",
                  "size": 25123456,
                  "browser_download_url": "https://github.com/Devan920/flac-sentinel-pro/releases/download/v1.0.15/FLAC-Sentinel-Pro-v1.0.15.apk"
                },
                {
                  "name": "checksums.sha256",
                  "size": 128,
                  "browser_download_url": "https://github.com/Devan920/flac-sentinel-pro/releases/download/v1.0.15/checksums.sha256"
                }
              ]
            }
        """.trimIndent()

        val parsed = GitHubOtaParser.parseLatestRelease(sampleJson)
        assertNotNull(parsed)
        assertEquals("v1.0.15", parsed!!.tagName)
        assertEquals("1.0.15", parsed.versionName)
        assertEquals("FLAC-Sentinel-Pro-v1.0.15.apk", parsed.apkFileName)
        assertEquals(25123456L, parsed.apkSizeBytes)
        assertTrue(parsed.downloadUrl.endsWith("/FLAC-Sentinel-Pro-v1.0.15.apk"))
    }

    @Test
    fun `parseLatestRelease ignores drafts or releases without apk assets`() {
        val draftJson = """
            {
              "tag_name": "v1.0.16",
              "draft": true,
              "assets": [
                {
                  "name": "app.apk",
                  "size": 1000,
                  "browser_download_url": "https://example.com/app.apk"
                }
              ]
            }
        """.trimIndent()
        assertNull(GitHubOtaParser.parseLatestRelease(draftJson))

        val noApkJson = """
            {
              "tag_name": "v1.0.16",
              "draft": false,
              "assets": [
                {
                  "name": "source.tar.gz",
                  "size": 1000,
                  "browser_download_url": "https://example.com/source.tar.gz"
                }
              ]
            }
        """.trimIndent()
        assertNull(GitHubOtaParser.parseLatestRelease(noApkJson))
    }
}
