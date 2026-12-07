package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.service.SentinelPlaybackCoordinator
import com.flacsentinel.pro.service.SentinelPlaybackCoordinator.Companion.MediaHookClickAction
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V2FeaturesTest {

    private fun testTrack(
        id: Long,
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        albumArtist: String = "",
        relativePath: String = "Music/Album/01.flac",
        fileName: String = "01.flac",
        discNumber: Int = 1,
        trackNumber: Int = 1,
        year: String = "2024",
        codec: String = "FLAC",
        sampleRate: Int = 96_000,
        bitDepth: Int = 24
    ): TrackUiModel = TrackUiModel(
        id = id,
        documentUri = "content://test/$id/$fileName",
        relativePath = relativePath,
        fileName = fileName,
        fileSizeBytes = 25_000_000L,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        trackNumber = trackNumber,
        totalTracks = 10,
        discNumber = discNumber,
        year = year,
        genre = "Jazz",
        catalogNumber = "",
        label = "",
        country = "",
        coverArtUri = "file:///cache/cover_$id.jpg",
        lrcLyrics = "",
        sampleRate = sampleRate,
        bitDepth = bitDepth,
        channels = 2,
        bitrateKbps = 2800,
        durationMs = 210_000L,
        totalSamples = 20_160_000L,
        startSample = 0L,
        endSample = 0L,
        isCueVirtualTrack = false,
        streaminfoMd5 = "",
        computedMd5 = "",
        md5Match = true,
        crcErrorCount = 0,
        rollOffHz = 44_000f,
        ultrasonicNoiseFloorDb = -105f,
        integratedLufs = -14f,
        truePeakDbtp = -0.5f,
        drScore = 12,
        verdict = AuditVerdict.VERIFIED_LOSSLESS,
        chromaprint = "",
        musicBrainzReleaseId = "",
        acoustId = "",
        codec = codec
    )

    @Test
    fun `groupAlbums merges multi-disc subfolders and sorts tracks strictly by disc then track`() {
        val tracks = listOf(
            testTrack(
                id = 1L,
                title = "Second Disc Track",
                artist = "Miles Davis feat. John Coltrane",
                albumArtist = "Miles Davis",
                album = "Kind of Blue (Disc 2)",
                relativePath = "Music/Kind of Blue/CD 2/01.m4a",
                fileName = "01.m4a",
                discNumber = 2,
                trackNumber = 1,
                codec = "ALAC"
            ),
            testTrack(
                id = 2L,
                title = "Track Two",
                artist = "Miles Davis",
                albumArtist = "Miles Davis",
                album = "Kind of Blue",
                relativePath = "Music/Kind of Blue/CD 1/02.flac",
                fileName = "02.flac",
                discNumber = 1,
                trackNumber = 2
            ),
            testTrack(
                id = 3L,
                title = "Track One",
                artist = "Miles Davis",
                albumArtist = "Miles Davis",
                album = "Kind of Blue (Disc 1)",
                relativePath = "Music/Kind of Blue/CD 1/01.flac",
                fileName = "01.flac",
                discNumber = 1,
                trackNumber = 1
            )
        )

        val albums = AlbumGrouper.groupAlbums(tracks, smartGrouping = true)
        assertEquals(1, albums.size)
        val kindOfBlue = albums.first()
        assertEquals("Kind of Blue", kindOfBlue.title)
        assertEquals("Miles Davis", kindOfBlue.albumArtist)
        assertEquals(3, kindOfBlue.trackCount)
        assertEquals(listOf(3L, 2L, 1L), kindOfBlue.tracks.map { it.id })
    }

    @Test
    fun `groupAlbums falls back to parent folder when ALBUM tags are missing`() {
        val tracks = listOf(
            testTrack(
                id = 10L,
                title = "Live Set A",
                artist = "Artist A",
                album = "",
                relativePath = "USB/Session Alpha/01.flac"
            ),
            testTrack(
                id = 11L,
                title = "Live Set B",
                artist = "Artist B",
                album = "Unknown Album",
                relativePath = "USB/Session Beta/01.flac"
            )
        )

        val albums = AlbumGrouper.groupAlbums(tracks, smartGrouping = true)
        assertEquals(2, albums.size)
        assertEquals(setOf("Session Alpha", "Session Beta"), albums.map { it.title }.toSet())
    }

    @Test
    fun `headset multi-click resolver handles single double and triple presses accurately`() {
        assertEquals(
            MediaHookClickAction.NONE,
            SentinelPlaybackCoordinator.resolveMediaClickCountAction(0)
        )
        assertEquals(
            MediaHookClickAction.TOGGLE_PLAY_PAUSE,
            SentinelPlaybackCoordinator.resolveMediaClickCountAction(1)
        )
        assertEquals(
            MediaHookClickAction.SKIP_NEXT,
            SentinelPlaybackCoordinator.resolveMediaClickCountAction(2)
        )
        assertEquals(
            MediaHookClickAction.SKIP_PREVIOUS,
            SentinelPlaybackCoordinator.resolveMediaClickCountAction(3)
        )
        assertEquals(
            MediaHookClickAction.SKIP_PREVIOUS,
            SentinelPlaybackCoordinator.resolveMediaClickCountAction(5)
        )
    }

    @Test
    fun `detectSourceCodecLabel classifies ALAC FLAC WAV and AIFF extensions`() {
        assertEquals("ALAC", detectSourceCodecLabel("Track.m4a"))
        assertEquals("ALAC", detectSourceCodecLabel("Audio.mp4"))
        assertEquals("FLAC", detectSourceCodecLabel("Master.flac"))
        assertEquals("WAV", detectSourceCodecLabel("Studio.wav"))
        assertEquals("AIFF", detectSourceCodecLabel("Archive.aiff"))
    }

    @Test
    fun `OTA updater detects v2_0_0 as upgrade over v1_0_0`() {
        assertTrue(GitHubOtaParser.isNewerVersion("v2.0.0", "1.0.0"))
        assertFalse(GitHubOtaParser.isNewerVersion("v2.0.0", "2.0.0"))
    }
}
