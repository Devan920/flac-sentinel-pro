package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackUiModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditReportExporterTest {

    private fun sampleTracks(): List<TrackUiModel> = listOf(
        TrackUiModel(
            id = 1L,
            documentUri = "content://com.android.externalstorage/1",
            relativePath = "Miles Davis/Kind of Blue/01 - So What.flac",
            fileName = "01 - So What.flac",
            fileSizeBytes = 120_000_000L,
            title = "So What, \"Live\" Edition",
            artist = "Miles Davis",
            album = "Kind of Blue <Remaster>",
            albumArtist = "Miles Davis",
            trackNumber = 1,
            totalTracks = 5,
            discNumber = 1,
            year = "1959",
            genre = "Jazz",
            catalogNumber = "CS 8163",
            label = "Columbia",
            country = "US",
            coverArtUri = "",
            lrcLyrics = "",
            sampleRate = 192000,
            bitDepth = 24,
            channels = 2,
            bitrateKbps = 5240,
            durationMs = 562_000L,
            totalSamples = 107_904_000L,
            startSample = 0L,
            endSample = 0L,
            isCueVirtualTrack = false,
            streaminfoMd5 = "0123456789abcdef0123456789abcdef",
            computedMd5 = "0123456789abcdef0123456789abcdef",
            md5Match = true,
            crcErrorCount = 0,
            rollOffHz = 84200f,
            ultrasonicNoiseFloorDb = -98.5f,
            integratedLufs = -18.2f,
            truePeakDbtp = -1.1f,
            drScore = 14,
            verdict = AuditVerdict.VERIFIED_LOSSLESS,
            chromaprint = "",
            musicBrainzReleaseId = "",
            acoustId = ""
        ),
        TrackUiModel(
            id = 2L,
            documentUri = "content://com.android.externalstorage/2",
            relativePath = "Suspect/Upsampled/02 - Fake & Loud\nMix.flac",
            fileName = "02 - Fake.flac",
            fileSizeBytes = 48_000_000L,
            title = "Fake & \"Brickwalled\"",
            artist = "Test <Artist>",
            album = "Test Album",
            albumArtist = "Test Artist",
            trackNumber = 2,
            totalTracks = 2,
            discNumber = 1,
            year = "2024",
            genre = "Electronic",
            catalogNumber = "",
            label = "",
            country = "",
            coverArtUri = "",
            lrcLyrics = "",
            sampleRate = 96000,
            bitDepth = 24,
            channels = 2,
            bitrateKbps = 3100,
            durationMs = 200_000L,
            totalSamples = 19_200_000L,
            startSample = 0L,
            endSample = 0L,
            isCueVirtualTrack = false,
            streaminfoMd5 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            computedMd5 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            md5Match = false,
            crcErrorCount = 2,
            rollOffHz = 19800f,
            ultrasonicNoiseFloorDb = -118f,
            integratedLufs = -6.5f,
            truePeakDbtp = 0.2f,
            drScore = 5,
            verdict = AuditVerdict.FAKE_HIRES_UPSAMPLE,
            chromaprint = "",
            musicBrainzReleaseId = "",
            acoustId = ""
        )
    )

    @Test
    fun `computeSummary aggregates track verdicts and DR correctly`() {
        val summary = AuditReportExporter.computeSummary(sampleTracks())
        assertEquals(2, summary.totalTracks)
        assertEquals(168_000_000L, summary.totalSizeBytes)
        assertEquals(1, summary.verifiedLosslessCount)
        assertEquals(1, summary.fakeOrTranscodeCount)
        assertEquals(0, summary.corruptOrCueCount)
        assertEquals(9.5f, summary.averageDr, 0.01f)
    }

    @Test
    fun `formatJson produces valid JSON with escaped strings`() {
        val tracks = sampleTracks()
        val jsonStr = AuditReportExporter.formatJson(
            tracks = tracks,
            generatedAtUtc = "2026-12-03T10:00:00Z"
        )
        val parsed = Json.parseToJsonElement(jsonStr).jsonObject

        assertEquals("FLAC Sentinel Pro", parsed["generator"]?.jsonPrimitive?.content)
        val summary = parsed["summary"]!!.jsonObject
        assertEquals(2, summary["totalTracks"]!!.jsonPrimitive.int)
        assertEquals(1, summary["verifiedLosslessCount"]!!.jsonPrimitive.int)

        val jsonTracks = parsed["tracks"]!!.jsonArray
        assertEquals(2, jsonTracks.size)
        assertEquals("So What, \"Live\" Edition", jsonTracks[0].jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals("FAKE_HIRES_UPSAMPLE", jsonTracks[1].jsonObject["verdict"]!!.jsonPrimitive.content)
    }

    @Test
    fun `formatCsv escapes commas quotes and newlines per RFC 4180`() {
        val csv = AuditReportExporter.formatCsv(sampleTracks())
        val lines = csv.lines()

        assertTrue(lines.first().startsWith("id,title,artist,album,track_number,sample_rate_hz"))
        // Comma & quotes inside title must be wrapped in "..." with internal quotes doubled
        assertTrue(csv.contains("\"So What, \"\"Live\"\" Edition\""))
        assertTrue(csv.contains("\"Fake & \"\"Brickwalled\"\"\""))
        // Embedded newline in relativePath must be quoted
        assertTrue(csv.contains("\"Suspect/Upsampled/02 - Fake & Loud\nMix.flac\""))
    }

    @Test
    fun `formatHtml renders dark mode report with escaped HTML entities`() {
        val html = AuditReportExporter.formatHtml(
            tracks = sampleTracks(),
            generatedAtUtc = "2026-12-03T10:00:00Z"
        )

        assertTrue(html.contains("<!DOCTYPE html>"))
        assertTrue(html.contains("background: #0B0E14"))
        assertTrue(html.contains("VERIFIED_LOSSLESS"))
        assertTrue(html.contains("FAKE_HIRES_UPSAMPLE"))
        // Raw unescaped script-like angle brackets in user metadata must be escaped
        assertFalse(html.contains("Test <Artist>"))
        assertTrue(html.contains("Test &lt;Artist&gt;"))
        assertTrue(html.contains("Kind of Blue &lt;Remaster&gt;"))
        assertTrue(html.contains("Fake &amp; &quot;Brickwalled&quot;"))
    }
}
