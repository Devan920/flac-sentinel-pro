package com.flacsentinel.pro.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackUiModel
import java.util.Locale

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["document_uri"], unique = true),
        Index(value = ["tree_uri", "relative_path"]),
        Index(value = ["verdict"]),
        Index(value = ["sample_rate", "bit_depth"]),
        Index(value = ["album", "disc_number", "track_number"])
    ]
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "tree_uri")
    val treeUri: String,

    @ColumnInfo(name = "document_uri")
    val documentUri: String,

    @ColumnInfo(name = "relative_path")
    val relativePath: String,

    @ColumnInfo(name = "file_name")
    val fileName: String,

    @ColumnInfo(name = "file_size_bytes")
    val fileSizeBytes: Long,

    @ColumnInfo(name = "last_modified_ms")
    val lastModifiedMs: Long,

    @ColumnInfo(name = "header_hash")
    val headerHash: String,

    @ColumnInfo(name = "is_cue_virtual_track")
    val isCueVirtualTrack: Boolean = false,

    @ColumnInfo(name = "cue_sheet_id")
    val cueSheetId: Long? = null,

    @ColumnInfo(name = "cue_track_number")
    val cueTrackNumber: Int = 0,

    @ColumnInfo(name = "start_sample")
    val startSample: Long = 0L,

    @ColumnInfo(name = "end_sample")
    val endSample: Long = 0L,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "artist")
    val artist: String,

    @ColumnInfo(name = "album")
    val album: String,

    @ColumnInfo(name = "album_artist")
    val albumArtist: String,

    @ColumnInfo(name = "track_number")
    val trackNumber: Int = 0,

    @ColumnInfo(name = "total_tracks")
    val totalTracks: Int = 0,

    @ColumnInfo(name = "disc_number")
    val discNumber: Int = 1,

    @ColumnInfo(name = "year")
    val year: String = "",

    @ColumnInfo(name = "genre")
    val genre: String = "",

    @ColumnInfo(name = "catalog_number")
    val catalogNumber: String = "",

    @ColumnInfo(name = "label")
    val label: String = "",

    @ColumnInfo(name = "country")
    val country: String = "",

    @ColumnInfo(name = "musicbrainz_release_id")
    val musicBrainzReleaseId: String = "",

    @ColumnInfo(name = "acoust_id")
    val acoustId: String = "",

    @ColumnInfo(name = "chromaprint")
    val chromaprint: String = "",

    @ColumnInfo(name = "lrc_lyrics")
    val lrcLyrics: String = "",

    @ColumnInfo(name = "cover_art_uri")
    val coverArtUri: String = "",

    @ColumnInfo(name = "sample_rate")
    val sampleRate: Int = 0,

    @ColumnInfo(name = "bit_depth")
    val bitDepth: Int = 0,

    @ColumnInfo(name = "channels")
    val channels: Int = 2,

    @ColumnInfo(name = "total_samples")
    val totalSamples: Long = 0L,

    @ColumnInfo(name = "bitrate_kbps")
    val bitrateKbps: Int = 0,

    @ColumnInfo(name = "duration_ms")
    val durationMs: Long = 0L,

    @ColumnInfo(name = "streaminfo_md5")
    val streaminfoMd5: String = "",

    @ColumnInfo(name = "computed_md5")
    val computedMd5: String = "",

    @ColumnInfo(name = "md5_match")
    val md5Match: Boolean = false,

    @ColumnInfo(name = "crc_error_count")
    val crcErrorCount: Int = 0,

    @ColumnInfo(name = "roll_off_hz")
    val rollOffHz: Float = 0f,

    @ColumnInfo(name = "ultrasonic_noise_floor_db")
    val ultrasonicNoiseFloorDb: Float = -120f,

    @ColumnInfo(name = "high_freq_slope_db_per_oct")
    val highFreqSlopeDbPerOct: Float = 0f,

    @ColumnInfo(name = "integrated_lufs")
    val integratedLufs: Float = -14f,

    @ColumnInfo(name = "true_peak_dbtp")
    val truePeakDbtp: Float = 0f,

    @ColumnInfo(name = "dr_score")
    val drScore: Int = 0,

    @ColumnInfo(name = "dr_peak_to_rms_db")
    val drPeakToRmsDb: Float = 0f,

    @ColumnInfo(name = "verdict")
    val verdict: String = AuditVerdict.PENDING.name,

    @ColumnInfo(name = "codec")
    val codec: String = "",

    @ColumnInfo(name = "audited_at_ms")
    val auditedAtMs: Long = 0L
) {
    fun toUiModel(): TrackUiModel = TrackUiModel(
        id = id,
        documentUri = documentUri,
        relativePath = relativePath,
        fileName = fileName,
        fileSizeBytes = fileSizeBytes,
        title = title.ifBlank { fileName.substringBeforeLast('.') },
        artist = artist.ifBlank { "Unknown Artist" },
        album = album.ifBlank { "Unknown Album" },
        albumArtist = albumArtist,
        trackNumber = trackNumber,
        totalTracks = totalTracks,
        discNumber = discNumber,
        year = year,
        genre = genre,
        catalogNumber = catalogNumber,
        label = label,
        country = country,
        coverArtUri = coverArtUri,
        lrcLyrics = lrcLyrics,
        sampleRate = sampleRate,
        bitDepth = bitDepth,
        channels = channels,
        bitrateKbps = bitrateKbps,
        durationMs = durationMs,
        totalSamples = totalSamples,
        startSample = startSample,
        endSample = endSample,
        isCueVirtualTrack = isCueVirtualTrack,
        streaminfoMd5 = streaminfoMd5,
        computedMd5 = computedMd5,
        md5Match = md5Match,
        crcErrorCount = crcErrorCount,
        rollOffHz = rollOffHz,
        ultrasonicNoiseFloorDb = ultrasonicNoiseFloorDb,
        integratedLufs = integratedLufs,
        truePeakDbtp = truePeakDbtp,
        drScore = drScore,
        verdict = runCatching { AuditVerdict.valueOf(verdict) }.getOrDefault(AuditVerdict.PENDING),
        chromaprint = chromaprint,
        musicBrainzReleaseId = musicBrainzReleaseId,
        acoustId = acoustId,
        codec = codec.ifBlank { inferCodecFromFilename(fileName, documentUri) }
    )
}

internal fun inferCodecFromFilename(fileName: String, uri: String = ""): String {
    val candidate = (fileName.ifBlank { uri }).lowercase(Locale.US)
        .substringBefore('?')
        .substringBefore('#')
    return when {
        candidate.endsWith(".wav") || candidate.endsWith(".wave") -> "WAV"
        candidate.endsWith(".aiff") || candidate.endsWith(".aif") -> "AIFF"
        candidate.endsWith(".m4a") || candidate.endsWith(".mp4") -> "ALAC"
        else -> "FLAC"
    }
}

@Entity(
    tableName = "scan_roots",
    indices = [Index(value = ["tree_uri"], unique = true)]
)
data class ScanRootEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "tree_uri")
    val treeUri: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "is_usb_otg")
    val isUsbOtg: Boolean = false,
    @ColumnInfo(name = "last_scanned_ms")
    val lastScannedMs: Long = 0L,
    @ColumnInfo(name = "track_count")
    val trackCount: Int = 0
)

@Entity(
    tableName = "cue_sheets",
    indices = [Index(value = ["cue_uri"], unique = true)]
)
data class CueSheetEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "tree_uri")
    val treeUri: String,
    @ColumnInfo(name = "cue_uri")
    val cueUri: String,
    @ColumnInfo(name = "cue_file_name")
    val cueFileName: String,
    @ColumnInfo(name = "declared_audio_file")
    val declaredAudioFile: String,
    @ColumnInfo(name = "resolved_audio_uri")
    val resolvedAudioUri: String?,
    @ColumnInfo(name = "encoding_detected")
    val encodingDetected: String,
    @ColumnInfo(name = "issue_type")
    val issueType: String,
    @ColumnInfo(name = "issue_description")
    val issueDescription: String,
    @ColumnInfo(name = "can_auto_repair")
    val canAutoRepair: Boolean,
    @ColumnInfo(name = "track_count")
    val trackCount: Int,
    @ColumnInfo(name = "raw_json_tracks")
    val rawJsonTracks: String
)

@Entity(
    tableName = "enrichment_queue",
    indices = [Index(value = ["track_id"], unique = true)]
)
data class EnrichmentQueueEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "track_id")
    val trackId: Long,
    @ColumnInfo(name = "chromaprint")
    val chromaprint: String,
    @ColumnInfo(name = "duration_sec")
    val durationSec: Int,
    @ColumnInfo(name = "attempts")
    val attempts: Int = 0,
    @ColumnInfo(name = "last_error")
    val lastError: String? = null,
    @ColumnInfo(name = "queued_at_ms")
    val queuedAtMs: Long = 0L
)

@Entity(tableName = "remote_servers")
data class RemoteServerEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "base_url")
    val baseUrl: String,
    @ColumnInfo(name = "server_type")
    val serverType: String,
    @ColumnInfo(name = "auth_token")
    val authToken: String,
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = true
)

@Entity(
    tableName = "playlists",
    indices = [Index(value = ["updated_at_ms"])]
)
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long = 0L,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long = 0L
)

@Entity(
    tableName = "playlist_tracks",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlist_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["track_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["playlist_id", "position"]),
        Index(value = ["track_id"])
    ]
)
data class PlaylistTrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "playlist_id")
    val playlistId: Long,
    @ColumnInfo(name = "track_id")
    val trackId: Long,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "added_at_ms")
    val addedAtMs: Long = 0L
)
