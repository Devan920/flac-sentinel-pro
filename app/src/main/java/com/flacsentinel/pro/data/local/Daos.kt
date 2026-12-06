package com.flacsentinel.pro.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import kotlinx.coroutines.flow.Flow

data class LibrarySummaryRow(
    val totalTracks: Int,
    val totalSizeBytes: Long,
    val averageDr: Float,
    val verifiedLosslessCount: Int,
    val fakeOrTranscodeCount: Int,
    val corruptOrCueCount: Int,
    val untaggedCount: Int
)

data class FingerprintLookupRow(
    val id: Long,
    val documentUri: String,
    val relativePath: String,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val headerHash: String
)

@Dao
interface LibraryDao {

    @Query("SELECT * FROM tracks ORDER BY album ASC, disc_number ASC, track_number ASC, file_name ASC")
    fun observeAllTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE document_uri = :documentUri AND is_cue_virtual_track = 0 LIMIT 1")
    suspend fun getTrackByUri(documentUri: String): TrackEntity?

    @Query("SELECT id, document_uri AS documentUri, relative_path AS relativePath, file_size_bytes AS fileSizeBytes, last_modified_ms AS lastModifiedMs, header_hash AS headerHash FROM tracks WHERE tree_uri = :treeUri AND is_cue_virtual_track = 0")
    suspend fun getFingerprintIndexForRoot(treeUri: String): List<FingerprintLookupRow>

    @Query(
        """
        SELECT
            COUNT(*) AS totalTracks,
            COALESCE(SUM(file_size_bytes), 0) AS totalSizeBytes,
            COALESCE(AVG(CASE WHEN dr_score > 0 THEN CAST(dr_score AS REAL) ELSE NULL END), 0.0) AS averageDr,
            COALESCE(SUM(CASE WHEN verdict = 'VERIFIED_LOSSLESS' THEN 1 ELSE 0 END), 0) AS verifiedLosslessCount,
            COALESCE(SUM(CASE WHEN verdict IN ('FAKE_HIRES_UPSAMPLE', 'LOSSY_TRANSCODE_SUSPECT') THEN 1 ELSE 0 END), 0) AS fakeOrTranscodeCount,
            COALESCE(SUM(CASE WHEN verdict IN ('MD5_MISMATCH', 'CRC_ERROR', 'BROKEN_CUE') THEN 1 ELSE 0 END), 0) AS corruptOrCueCount,
            COALESCE(SUM(CASE WHEN verdict = 'UNTAGGED' OR title = '' OR artist = '' THEN 1 ELSE 0 END), 0) AS untaggedCount
        FROM tracks
        """
    )
    fun observeSummary(): Flow<LibrarySummaryRow>

    @RawQuery(observedEntities = [TrackEntity::class])
    fun searchTracksFts(query: RoomRawQuery): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrack(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE tree_uri = :treeUri AND document_uri IN (:missingUris) AND is_cue_virtual_track = 0")
    suspend fun deleteTracksByUrisForRoot(treeUri: String, missingUris: List<String>)

    @Query("DELETE FROM tracks WHERE tree_uri = :treeUri AND document_uri NOT IN (:activeUris) AND is_cue_virtual_track = 0")
    suspend fun deleteMissingTracksForRoot(treeUri: String, activeUris: List<String>)

    @Query("DELETE FROM tracks WHERE tree_uri = :treeUri AND is_cue_virtual_track = 0")
    suspend fun deleteAllPhysicalTracksForRoot(treeUri: String)

    @Query("DELETE FROM tracks WHERE cue_sheet_id = :cueSheetId")
    suspend fun deleteCueVirtualTracks(cueSheetId: Long)

    @Query("SELECT * FROM tracks")
    suspend fun getAllTracksSnapshot(): List<TrackEntity>

    @Query("SELECT * FROM scan_roots ORDER BY last_scanned_ms DESC")
    fun observeScanRoots(): Flow<List<ScanRootEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScanRoot(root: ScanRootEntity): Long

    @Query("DELETE FROM scan_roots WHERE tree_uri = :treeUri")
    suspend fun deleteScanRoot(treeUri: String)
}

@Dao
interface CueSheetDao {
    @Query("SELECT * FROM cue_sheets ORDER BY cue_file_name ASC")
    fun observeAllCueSheets(): Flow<List<CueSheetEntity>>

    @Query("SELECT * FROM cue_sheets WHERE id = :id LIMIT 1")
    suspend fun getCueSheetById(id: Long): CueSheetEntity?

    @Query("SELECT * FROM cue_sheets WHERE cue_uri = :cueUri LIMIT 1")
    suspend fun getCueSheetByUri(cueUri: String): CueSheetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCueSheet(cueSheet: CueSheetEntity): Long

    @Query("DELETE FROM cue_sheets WHERE id = :id")
    suspend fun deleteCueSheet(id: Long)
}

@Dao
interface EnrichmentQueueDao {
    @Query("SELECT * FROM enrichment_queue ORDER BY queued_at_ms ASC")
    fun observeQueue(): Flow<List<EnrichmentQueueEntity>>

    @Query("SELECT * FROM enrichment_queue ORDER BY queued_at_ms ASC LIMIT :limit")
    suspend fun getPendingBatch(limit: Int = 20): List<EnrichmentQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(item: EnrichmentQueueEntity)

    @Query("DELETE FROM enrichment_queue WHERE track_id = :trackId")
    suspend fun removeByTrackId(trackId: Long)

    @Query("UPDATE enrichment_queue SET attempts = attempts + 1, last_error = :error WHERE track_id = :trackId")
    suspend fun markFailed(trackId: Long, error: String)
}

@Dao
interface RemoteServerDao {
    @Query("SELECT * FROM remote_servers ORDER BY id ASC")
    fun observeServers(): Flow<List<RemoteServerEntity>>

    @Query("SELECT * FROM remote_servers WHERE id = :id LIMIT 1")
    suspend fun getServer(id: Long): RemoteServerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertServer(server: RemoteServerEntity): Long

    @Query("DELETE FROM remote_servers WHERE id = :id")
    suspend fun deleteServer(id: Long)
}
