package com.flacsentinel.pro.data.repository

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Debug
import android.os.PowerManager
import android.provider.DocumentsContract
import android.util.LruCache
import androidx.room.RoomRawQuery
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.AuditResult
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.CueSheetValidation
import com.flacsentinel.pro.core.model.LibrarySummary
import com.flacsentinel.pro.core.model.PlaylistTrackItemUiModel
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.ScanProgress
import com.flacsentinel.pro.core.model.SpectrogramHandle
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackMetadata
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.local.FingerprintLookupRow
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.data.local.PlaylistEntity
import com.flacsentinel.pro.data.local.ScanRootEntity
import com.flacsentinel.pro.data.local.TrackEntity
import com.flacsentinel.pro.data.local.inferCodecFromFilename
import com.flacsentinel.pro.domain.CueSheetManager
import com.flacsentinel.pro.domain.LibraryRepository
import com.flacsentinel.pro.service.LibraryScanService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * SAF / USB-OTG incremental library repository backed by Room + FTS5,
 * C++ forensic auditing via [NativeAudioBridge], `.cue` sheet indexing, and
 * a bounded native [SpectrogramHandle] LRU cache.
 */
class SafLibraryRepository(
    private val context: Context,
    private val database: FlacSentinelDatabase,
    private val cueSheetManager: CueSheetManager = CueSheetManager(context.applicationContext, database)
) : LibraryRepository {

    private val appContext = context.applicationContext
    private val libraryDao = database.libraryDao()
    private val cueSheetDao = database.cueSheetDao()
    private val playlistDao = database.playlistDao()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val boundedIoDispatcher = Dispatchers.IO.limitedParallelism(DEFAULT_CONCURRENCY)

    private val _scanProgress = MutableStateFlow(ScanProgress())
    override val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val scanMutex = Mutex()

    @Volatile
    private var maxAuditConcurrency: Int = DEFAULT_CONCURRENCY

    @Volatile
    private var throttleCooldownMs: Long = 0L

    @Volatile
    private var externalThrottleReason: String? = null

    @Volatile
    private var autoVerifySpectralIntegrity: Boolean = true

    @Volatile
    private var includeLossyM4a: Boolean = false

    fun setAutoVerifySpectralIntegrity(enabled: Boolean) {
        autoVerifySpectralIntegrity = enabled
    }

    fun setIncludeLossyM4a(enabled: Boolean) {
        includeLossyM4a = enabled
    }

    private class CachedSpectrogramEntry(
        val backing: SpectrogramHandle
    ) {
        val refCount = AtomicInteger(1) // 1 held by the LRU cache itself

        fun acquireView(): SpectrogramHandle? {
            while (true) {
                val cur = refCount.get()
                if (cur <= 0 || backing.isClosed) return null
                if (refCount.compareAndSet(cur, cur + 1)) {
                    return SpectrogramHandle(
                        widthBins = backing.widthBins,
                        heightBins = backing.heightBins,
                        sampleRate = backing.sampleRate,
                        nyquistHz = backing.nyquistHz,
                        durationMs = backing.durationMs,
                        buffer = backing.buffer.duplicate().order(java.nio.ByteOrder.nativeOrder()),
                        onRelease = { releaseRef() }
                    )
                }
            }
        }

        fun releaseRef() {
            if (refCount.decrementAndGet() == 0) {
                backing.close()
            }
        }
    }

    private val spectrogramCacheLock = Any()
    private val spectrogramCache = object : LruCache<String, CachedSpectrogramEntry>(MAX_SPECTROGRAM_CACHE) {
        override fun entryRemoved(
            evicted: Boolean,
            key: String,
            oldValue: CachedSpectrogramEntry,
            newValue: CachedSpectrogramEntry?
        ) {
            if (oldValue !== newValue) {
                oldValue.releaseRef()
            }
        }
    }

    private data class DiscoveredFile(
        val uri: Uri,
        val fileName: String,
        val relativePath: String,
        val relativeDir: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long
    )

    private data class DiscoveredTreeSnapshot(
        val flacFiles: List<DiscoveredFile>,
        val cueFiles: List<DiscoveredFile>,
        val coverByDir: Map<String, String>
    )

    override fun observeTracks(query: String, filter: TrackFilter): Flow<List<TrackUiModel>> {
        val trimmed = query.trim()
        val ftsQuery = if (trimmed.isNotEmpty()) buildSanitizedFtsQuery(trimmed) else ""
        val filterClause = buildFilterSqlClause(filter)

        return if (ftsQuery.isNotEmpty()) {
            val sql = buildString {
                append("SELECT t.* FROM tracks t ")
                append("JOIN tracks_fts f ON t.id = f.rowid ")
                append("WHERE tracks_fts MATCH ? ")
                if (filterClause.isNotEmpty()) {
                    append("AND ")
                    append(filterClause)
                    append(' ')
                }
                append("ORDER BY t.album ASC, t.disc_number ASC, t.track_number ASC, t.file_name ASC")
            }
            val rawQuery = RoomRawQuery(sql) { stmt ->
                stmt.bindText(1, ftsQuery)
            }
            libraryDao.searchTracksFts(rawQuery)
                .map { rows -> rows.map { it.toUiModel() } }
                .flowOn(Dispatchers.Default)
        } else if (trimmed.isNotEmpty()) {
            // Query contained only punctuation/operators that stripped cleanly; fallback to LIKE search
            val likePattern = "%$trimmed%"
            val sql = buildString {
                append("SELECT t.* FROM tracks t WHERE (")
                append("t.title LIKE ? OR t.artist LIKE ? OR t.album LIKE ? OR t.file_name LIKE ?")
                append(") ")
                if (filterClause.isNotEmpty()) {
                    append("AND ")
                    append(filterClause)
                    append(' ')
                }
                append("ORDER BY t.album ASC, t.disc_number ASC, t.track_number ASC, t.file_name ASC")
            }
            val rawQuery = RoomRawQuery(sql) { stmt ->
                stmt.bindText(1, likePattern)
                stmt.bindText(2, likePattern)
                stmt.bindText(3, likePattern)
                stmt.bindText(4, likePattern)
            }
            libraryDao.searchTracksFts(rawQuery)
                .map { rows -> rows.map { it.toUiModel() } }
                .flowOn(Dispatchers.Default)
        } else if (filterClause.isNotEmpty()) {
            val sql = "SELECT t.* FROM tracks t WHERE $filterClause " +
                "ORDER BY t.album ASC, t.disc_number ASC, t.track_number ASC, t.file_name ASC"
            libraryDao.searchTracksFts(RoomRawQuery(sql))
                .map { rows -> rows.map { it.toUiModel() } }
                .flowOn(Dispatchers.Default)
        } else {
            libraryDao.observeAllTracks()
                .map { rows -> rows.map { it.toUiModel() } }
                .flowOn(Dispatchers.Default)
        }
    }

    override fun observeSummary(): Flow<LibrarySummary> {
        return libraryDao.observeSummary().map { row ->
            LibrarySummary(
                totalTracks = row.totalTracks,
                totalSizeBytes = row.totalSizeBytes,
                averageDr = row.averageDr,
                verifiedLosslessCount = row.verifiedLosslessCount,
                fakeOrTranscodeCount = row.fakeOrTranscodeCount,
                corruptOrCueCount = row.corruptOrCueCount,
                untaggedCount = row.untaggedCount
            )
        }.flowOn(Dispatchers.Default)
    }

    override fun observeScanRoots(): Flow<List<ScanRootEntity>> = libraryDao.observeScanRoots()

    override fun observeCueSheets(): Flow<List<CueSheetValidation>> {
        return cueSheetDao.observeAllCueSheets().map { entities ->
            entities.map { cueSheetManager.entityToValidation(it) }
        }.flowOn(Dispatchers.Default)
    }

    override fun observePlaylists(): Flow<List<PlaylistUiModel>> {
        return combine(
            playlistDao.observePlaylists(),
            playlistDao.observeAllPlaylistEntriesJoined()
        ) { playlists, joinedRows ->
            val rowsByPlaylist = joinedRows.groupBy { it.playlistId }
            playlists.map { playlist ->
                val rawEntries = rowsByPlaylist[playlist.id].orEmpty()
                val uiEntries = rawEntries.mapIndexed { idx, row ->
                    PlaylistTrackItemUiModel(
                        entryId = row.entryId,
                        position = idx,
                        track = row.track.toUiModel()
                    )
                }
                val mosaicCovers = uiEntries
                    .asSequence()
                    .map { it.track.coverArtUri }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(4)
                    .toList()
                PlaylistUiModel(
                    id = playlist.id,
                    name = playlist.name,
                    trackCount = uiEntries.size,
                    totalDurationMs = uiEntries.sumOf { it.track.durationMs.coerceAtLeast(0L) },
                    coverArtUris = mosaicCovers,
                    entries = uiEntries
                )
            }
        }.flowOn(Dispatchers.Default)
    }

    override suspend fun createPlaylist(name: String, initialTrackIds: List<Long>): Long =
        withContext(Dispatchers.IO) {
            val cleanName = name.trim().ifBlank { "Untitled Playlist" }
            val now = System.currentTimeMillis()
            val id = playlistDao.upsertPlaylist(
                PlaylistEntity(
                    name = cleanName,
                    createdAtMs = now,
                    updatedAtMs = now
                )
            )
            if (initialTrackIds.isNotEmpty()) {
                playlistDao.appendTracks(id, initialTrackIds, now)
            }
            id
        }

    override suspend fun renamePlaylist(playlistId: Long, newName: String) =
        withContext(Dispatchers.IO) {
            val clean = newName.trim()
            if (clean.isNotEmpty()) {
                playlistDao.renamePlaylist(playlistId, clean, System.currentTimeMillis())
            }
        }

    override suspend fun deletePlaylist(playlistId: Long) =
        withContext(Dispatchers.IO) {
            playlistDao.deletePlaylist(playlistId)
        }

    override suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) =
        withContext(Dispatchers.IO) {
            if (trackIds.isNotEmpty()) {
                playlistDao.appendTracks(playlistId, trackIds, System.currentTimeMillis())
            }
        }

    override suspend fun removeTrackFromPlaylist(entryId: Long) =
        withContext(Dispatchers.IO) {
            playlistDao.removeEntryAndReindex(entryId, System.currentTimeMillis())
        }

    override suspend fun movePlaylistTrack(playlistId: Long, fromIndex: Int, toIndex: Int) =
        withContext(Dispatchers.IO) {
            playlistDao.moveTrack(playlistId, fromIndex, toIndex, System.currentTimeMillis())
        }

    override suspend fun addScanRootAndScan(treeUri: Uri) {
        withContext(boundedIoDispatcher) {
            persistTreePermissions(treeUri)
            val treeStr = treeUri.toString()
            val displayName = resolveTreeDisplayName(treeUri)
            val isUsbOtg = isLikelyUsbOtgUri(treeUri)

            libraryDao.upsertScanRoot(
                ScanRootEntity(
                    treeUri = treeStr,
                    displayName = displayName,
                    isUsbOtg = isUsbOtg,
                    lastScannedMs = System.currentTimeMillis(),
                    trackCount = 0
                )
            )
        }
        rescanRoot(treeUri)
    }

    override suspend fun rescanRoot(treeUri: Uri) {
        LibraryScanService.startMonitor(appContext)
        scanMutex.withLock {
            performScanForRoot(treeUri)
        }
    }

    override suspend fun rescanAllRoots() {
        LibraryScanService.startMonitor(appContext)
        scanMutex.withLock {
            val roots = withContext(boundedIoDispatcher) {
                database.libraryDao().getAllTracksSnapshot()
                    .map { it.treeUri }
                    .toSet()
            }
            // Collect from persisted scan_roots table as primary list
            val scanRoots = withContext(boundedIoDispatcher) { collectScanRootsSnapshot() }
            val targetUris = (scanRoots.map { it.treeUri } + roots).distinct()
            for (rootStr in targetUris) {
                performScanForRoot(Uri.parse(rootStr))
            }
        }
    }

    /**
     * Automatically re-audits cached `.m4a` / `.mp4` / `ALAC` tracks in Room once on v2.0.1+ upgrade
     * so tracks falsely flagged as `UPSAMPLED` under pre-v2.0.1 spectral thresholds refresh seamlessly
     * without delaying initial UI load or wiping user-edited tags/covers.
     */
    suspend fun reauditCachedAlacTracksIfNeeded() = withContext(boundedIoDispatcher) {
        val prefs = appContext.getSharedPreferences(PREFS_SETTINGS_NAME, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_ALAC_SPECTRAL_AUDIT_VERSION, 1) >= CURRENT_ALAC_SPECTRAL_AUDIT_VERSION) {
            return@withContext
        }
        if (!NativeAudioBridge.isNativeLoaded) {
            return@withContext
        }
        NativeAudioBridge.nativeInitAuditor(DEFAULT_CONCURRENCY)

        scanMutex.withLock {
            if (prefs.getInt(KEY_ALAC_SPECTRAL_AUDIT_VERSION, 1) >= CURRENT_ALAC_SPECTRAL_AUDIT_VERSION) {
                return@withLock
            }
            val candidates = libraryDao.getCachedM4aTracksSnapshot()
            if (candidates.isEmpty()) {
                prefs.edit().putInt(KEY_ALAC_SPECTRAL_AUDIT_VERSION, CURRENT_ALAC_SPECTRAL_AUDIT_VERSION).apply()
                return@withLock
            }

            _scanProgress.update {
                ScanProgress(
                    isScanning = true,
                    totalDiscovered = candidates.size,
                    scannedCount = 0,
                    currentFileName = "Re-auditing ALAC spectral integrity..."
                )
            }

            try {
                val updated = mutableListOf<TrackEntity>()
                val toDeleteIds = mutableListOf<Long>()
                val nowMs = System.currentTimeMillis()
                var done = 0
                var allProcessed = true

                for (existing in candidates) {
                    val uri = runCatching { Uri.parse(existing.documentUri) }.getOrNull()
                    if (uri == null) {
                        done++
                        continue
                    }
                    val audit = try {
                        appContext.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            NativeAudioBridge.nativeAuditFlacFd(pfd.detachFd())
                        }
                    } catch (_: Exception) {
                        null
                    }
                    done++

                    if (audit != null && audit.errorMessage.isNullOrBlank()) {
                        val detectedCodec = audit.codec.ifBlank { inferCodecFromFilename(existing.fileName, existing.documentUri) }
                        if (detectedCodec == "AAC" && !includeLossyM4a) {
                            toDeleteIds += existing.id
                        } else {
                            val resolvedVerdict = if (!autoVerifySpectralIntegrity &&
                                (audit.verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE ||
                                    audit.verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT)
                            ) {
                                AuditVerdict.VERIFIED_LOSSLESS
                            } else {
                                audit.verdict
                            }
                            updated += existing.copy(
                                codec = detectedCodec,
                                sampleRate = audit.sampleRate.takeIf { it > 0 } ?: existing.sampleRate,
                                bitDepth = audit.bitDepth.takeIf { it > 0 } ?: existing.bitDepth,
                                channels = audit.channels.takeIf { it > 0 } ?: existing.channels,
                                totalSamples = audit.totalSamples.takeIf { it > 0L } ?: existing.totalSamples,
                                bitrateKbps = audit.bitrateKbps.takeIf { it > 0 } ?: existing.bitrateKbps,
                                durationMs = audit.durationMs.takeIf { it > 0L } ?: existing.durationMs,
                                rollOffHz = audit.rollOffHz,
                                ultrasonicNoiseFloorDb = audit.ultrasonicNoiseFloorDb,
                                highFreqSlopeDbPerOct = audit.highFreqSlopeDbPerOct,
                                integratedLufs = audit.integratedLufs,
                                truePeakDbtp = audit.truePeakDbtp,
                                drScore = audit.drScore.takeIf { it > 0 } ?: existing.drScore,
                                drPeakToRmsDb = audit.drPeakToRmsDb,
                                verdict = resolvedVerdict.name,
                                auditedAtMs = nowMs
                            )
                        }
                    } else if (audit == null) {
                        allProcessed = false
                    }

                    if (updated.size >= UPSERT_BATCH_SIZE) {
                        libraryDao.upsertTracks(updated.toList())
                        updated.clear()
                    }
                    _scanProgress.update { p ->
                        p.copy(
                            scannedCount = done,
                            auditedCount = done,
                            currentFileName = existing.fileName
                        )
                    }
                }

                if (updated.isNotEmpty()) {
                    libraryDao.upsertTracks(updated.toList())
                }
                if (toDeleteIds.isNotEmpty()) {
                    toDeleteIds.chunked(500).forEach { chunk ->
                        libraryDao.deleteTracksByIds(chunk)
                    }
                }
                if (allProcessed) {
                    prefs.edit().putInt(KEY_ALAC_SPECTRAL_AUDIT_VERSION, CURRENT_ALAC_SPECTRAL_AUDIT_VERSION).apply()
                }
            } finally {
                _scanProgress.update {
                    it.copy(isScanning = false, currentFileName = "", throttledReason = null)
                }
            }
        }
    }

    override suspend fun removeScanRoot(treeUri: Uri) = withContext(boundedIoDispatcher) {
        val treeStr = treeUri.toString()
        val cueSheets = cueSheetDao.observeAllCueSheetsSnapshotOrEmpty(treeStr)
        cueSheets.forEach { sheet ->
            libraryDao.deleteCueVirtualTracks(sheet.id)
            cueSheetDao.deleteCueSheet(sheet.id)
        }
        libraryDao.deleteAllPhysicalTracksForRoot(treeStr)
        libraryDao.deleteScanRoot(treeStr)
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        Unit
    }

    override suspend fun getTrackById(trackId: Long): TrackUiModel? = withContext(boundedIoDispatcher) {
        libraryDao.getTrackById(trackId)?.toUiModel()
    }

    override suspend fun loadSpectrogram(
        track: TrackUiModel,
        timeBins: Int,
        freqBins: Int
    ): SpectrogramHandle? = withContext(boundedIoDispatcher) {
        val cacheKey = "${track.id}:${timeBins}x${freqBins}"
        synchronized(spectrogramCacheLock) {
            val existing = spectrogramCache.get(cacheKey)?.acquireView()
            if (existing != null) {
                return@withContext existing
            }
        }

        if (!NativeAudioBridge.isNativeLoaded) return@withContext null
        val cleanUri = Uri.parse(track.documentUri.substringBefore('#'))
        val backing = try {
            appContext.contentResolver.openFileDescriptor(cleanUri, "r")?.use { pfd ->
                NativeAudioBridge.generateSpectrogram(
                    fd = pfd.detachFd(),
                    targetTimeBins = timeBins,
                    targetFreqBins = freqBins
                )
            }
        } catch (_: Exception) {
            null
        } ?: return@withContext null

        val entry = CachedSpectrogramEntry(backing)
        val view = synchronized(spectrogramCacheLock) {
            val raceWinner = spectrogramCache.get(cacheKey)?.acquireView()
            if (raceWinner != null) {
                backing.close()
                raceWinner
            } else {
                spectrogramCache.put(cacheKey, entry)
                entry.acquireView()
            }
        }
        view ?: backing
    }

    @Suppress("DEPRECATION")
    override fun trimSpectrogramCache(level: Int) {
        synchronized(spectrogramCacheLock) {
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> spectrogramCache.evictAll()
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> spectrogramCache.evictAll()
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> spectrogramCache.trimToSize(2)
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> spectrogramCache.trimToSize(3)
            }
        }
    }

    internal fun updateBackpressure(
        maxConcurrency: Int,
        cooldownMs: Long,
        throttledReason: String?
    ) {
        maxAuditConcurrency = maxConcurrency.coerceIn(1, 4)
        throttleCooldownMs = cooldownMs.coerceAtLeast(0L)
        externalThrottleReason = throttledReason
        _scanProgress.update { current ->
            if (current.isScanning) {
                current.copy(throttledReason = throttledReason)
            } else {
                current
            }
        }
    }

    private suspend fun performScanForRoot(treeUri: Uri) = withContext(boundedIoDispatcher) {
        val treeStr = treeUri.toString()
        val displayName = resolveTreeDisplayName(treeUri)
        val isUsbOtg = isLikelyUsbOtgUri(treeUri)

        _scanProgress.value = ScanProgress(
            isScanning = true,
            rootUri = treeStr,
            currentFileName = "Indexing directories..."
        )

        if (NativeAudioBridge.isNativeLoaded) {
            NativeAudioBridge.nativeInitAuditor(DEFAULT_CONCURRENCY)
        }

        try {
            val snapshot = traverseSafTree(treeUri)
            val totalDiscovered = snapshot.flacFiles.size
            val existingIndex = libraryDao.getFingerprintIndexForRoot(treeStr)
            val existingByUri = existingIndex.associateBy { it.documentUri }
            val existingByRelPath = existingIndex.associateBy { it.relativePath }

            val existingTracksMap = libraryDao.getAllTracksSnapshot()
                .filter { it.treeUri == treeStr && !it.isCueVirtualTrack }
                .associateBy { it.documentUri }

            _scanProgress.update {
                it.copy(
                    totalDiscovered = totalDiscovered,
                    currentFileName = if (totalDiscovered == 0) "" else "Checking incremental cache..."
                )
            }

            val scannedCounter = AtomicInteger(0)
            val skippedCounter = AtomicInteger(0)
            val auditedCounter = AtomicInteger(0)
            val failedCounter = AtomicInteger(0)

            val pendingToAudit = mutableListOf<Pair<DiscoveredFile, String>>()
            val unchangedTracksToRefreshCover = mutableListOf<TrackEntity>()
            val activeUris = ArrayList<String>(totalDiscovered)

            // Fast fixed-worker 8 KB header hashing + cache comparison (zero 15k coroutine bloat)
            val hashIndex = AtomicInteger(0)
            val fileHashes = arrayOfNulls<String>(snapshot.flacFiles.size)

            coroutineScope {
                List(HEADER_HASH_CONCURRENCY) {
                    launch {
                        while (true) {
                            val idx = hashIndex.getAndIncrement()
                            if (idx >= snapshot.flacFiles.size) break
                            val file = snapshot.flacFiles[idx]
                            val cached = existingByUri[file.uri.toString()]
                                ?: existingByRelPath[file.relativePath]
                            val canFastSkipByTimestamp = cached != null &&
                                file.lastModifiedMs > 0L &&
                                cached.relativePath == file.relativePath &&
                                cached.fileSizeBytes == file.sizeBytes &&
                                cached.lastModifiedMs == file.lastModifiedMs &&
                                cached.headerHash.isNotEmpty()
                            val hash = if (canFastSkipByTimestamp) {
                                cached!!.headerHash
                            } else {
                                computeHeaderSha256Hex(file.uri)
                            }
                            fileHashes[idx] = hash
                            if (cached != null &&
                                cached.relativePath == file.relativePath &&
                                cached.fileSizeBytes == file.sizeBytes &&
                                cached.lastModifiedMs == file.lastModifiedMs &&
                                cached.headerHash.isNotEmpty() &&
                                cached.headerHash == hash
                            ) {
                                skippedCounter.incrementAndGet()
                                val done = scannedCounter.incrementAndGet()
                                if (done % 64 == 0 || done == totalDiscovered) {
                                    _scanProgress.update { p ->
                                        p.copy(
                                            scannedCount = done,
                                            skippedCachedCount = skippedCounter.get(),
                                            currentFileName = file.fileName
                                        )
                                    }
                                }
                            }
                        }
                    }
                }.joinAll()
            }

            val prefs = appContext.getSharedPreferences(PREFS_SETTINGS_NAME, Context.MODE_PRIVATE)
            val needsAlacReaudit = prefs.getInt(KEY_ALAC_SPECTRAL_AUDIT_VERSION, 1) < CURRENT_ALAC_SPECTRAL_AUDIT_VERSION

            for (idx in snapshot.flacFiles.indices) {
                val file = snapshot.flacFiles[idx]
                val uriStr = file.uri.toString()
                activeUris.add(uriStr)

                val headerHash = fileHashes[idx].orEmpty()
                val cached = existingByUri[uriStr] ?: existingByRelPath[file.relativePath]
                val isUnchanged = cached != null &&
                    cached.relativePath == file.relativePath &&
                    cached.fileSizeBytes == file.sizeBytes &&
                    cached.lastModifiedMs == file.lastModifiedMs &&
                    cached.headerHash.isNotEmpty() &&
                    cached.headerHash == headerHash

                if (isUnchanged) {
                    val existingEntity = existingTracksMap[cached!!.documentUri]
                    val isM4aFile = file.fileName.lowercase(Locale.US).let { it.endsWith(".m4a") || it.endsWith(".mp4") }
                    val forceReauditAlac = needsAlacReaudit && existingEntity != null &&
                        (isM4aFile || existingEntity.codec.equals("ALAC", ignoreCase = true)) &&
                        (existingEntity.verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE.name ||
                            existingEntity.verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT.name)
                    val dirCover = snapshot.coverByDir[file.relativeDir].orEmpty()
                    if (forceReauditAlac) {
                        pendingToAudit += file to headerHash
                    } else if (existingEntity != null && existingEntity.codec == "AAC" && !includeLossyM4a) {
                        // Drop previously indexed lossy M4A if user disabled lossy M4A inclusion
                        activeUris.remove(uriStr)
                    } else if (existingEntity != null) {
                        val currentCover = existingEntity.coverArtUri
                        val isDownsampledThumb = currentCover.contains("/thumb_") && currentCover.endsWith(".webp")
                        val currentCoverValid = isDownsampledThumb && isCoverUriAccessible(currentCover)
                        val resolvedCover = when {
                            currentCoverValid -> currentCover
                            dirCover.isNotBlank() -> dirCover
                            else -> extractAndCacheEmbeddedArtwork(file.uri)
                        }
                        if (existingEntity.documentUri != uriStr || existingEntity.coverArtUri != resolvedCover) {
                            unchangedTracksToRefreshCover += existingEntity.copy(
                                documentUri = uriStr,
                                coverArtUri = resolvedCover
                            )
                        }
                    }
                } else {
                    pendingToAudit += file to headerHash
                }
            }

            if (unchangedTracksToRefreshCover.isNotEmpty()) {
                unchangedTracksToRefreshCover.chunked(UPSERT_BATCH_SIZE).forEach { batch ->
                    libraryDao.upsertTracks(batch)
                }
            }

            // Fixed worker pool auditing changed/new files with dynamic thermal & memory backpressure
            val batchMutex = Mutex()
            val upsertBuffer = mutableListOf<TrackEntity>()
            val nextAuditIndex = AtomicInteger(0)

            coroutineScope {
                List(DEFAULT_CONCURRENCY) { workerId ->
                    launch {
                        while (true) {
                            while (workerId >= maxAuditConcurrency.coerceIn(1, DEFAULT_CONCURRENCY) &&
                                nextAuditIndex.get() < pendingToAudit.size
                            ) {
                                delay(50L)
                            }
                            val idx = nextAuditIndex.getAndIncrement()
                            if (idx >= pendingToAudit.size) break

                            applyBackpressureGate()

                            val (file, headerHash) = pendingToAudit[idx]
                            val dirCover = snapshot.coverByDir[file.relativeDir].orEmpty()
                            val entity = auditSingleFlacFile(
                                treeUri = treeStr,
                                file = file,
                                headerHash = headerHash,
                                coverArtUri = dirCover
                            )
                            val scannedNow = scannedCounter.incrementAndGet()
                            if (entity != null) {
                                if (entity.verdict == AuditVerdict.CRC_ERROR.name ||
                                    entity.verdict == AuditVerdict.MD5_MISMATCH.name
                                ) {
                                    failedCounter.incrementAndGet()
                                }
                                auditedCounter.incrementAndGet()

                                var batchToWrite: List<TrackEntity>? = null
                                batchMutex.withLock {
                                    upsertBuffer += entity
                                    if (upsertBuffer.size >= UPSERT_BATCH_SIZE) {
                                        batchToWrite = upsertBuffer.toList()
                                        upsertBuffer.clear()
                                    }
                                }
                                batchToWrite?.let { libraryDao.upsertTracks(it) }
                            }

                            _scanProgress.update { p ->
                                p.copy(
                                    scannedCount = scannedNow,
                                    skippedCachedCount = skippedCounter.get(),
                                    auditedCount = auditedCounter.get(),
                                    failedCount = failedCounter.get(),
                                    currentFileName = file.fileName,
                                    throttledReason = evaluateLocalAndExternalThrottleReason()
                                )
                            }
                        }
                    }
                }.joinAll()
            }

            if (upsertBuffer.isNotEmpty()) {
                libraryDao.upsertTracks(upsertBuffer.toList())
                upsertBuffer.clear()
            }

            // Delete physical tracks removed from storage (chunked to stay well under SQLite host param limits)
            if (activeUris.isEmpty()) {
                libraryDao.deleteAllPhysicalTracksForRoot(treeStr)
            } else {
                val activeSet = activeUris.toHashSet()
                val missingUris = existingIndex
                    .asSequence()
                    .map { it.documentUri }
                    .filter { it !in activeSet }
                    .distinct()
                    .toList()
                missingUris.chunked(500).forEach { chunk ->
                    libraryDao.deleteTracksByUrisForRoot(treeStr, chunk)
                }
            }

            // Process & validate discovered .cue sheets per directory
            indexCueSheetsForRoot(treeStr, snapshot)

            val finalTrackCount = libraryDao.getAllTracksSnapshot()
                .count { it.treeUri == treeStr }

            libraryDao.upsertScanRoot(
                ScanRootEntity(
                    treeUri = treeStr,
                    displayName = displayName,
                    isUsbOtg = isUsbOtg,
                    lastScannedMs = System.currentTimeMillis(),
                    trackCount = finalTrackCount
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            _scanProgress.update {
                it.copy(
                    isScanning = false,
                    currentFileName = "",
                    throttledReason = null
                )
            }
        }
    }

    private suspend fun applyBackpressureGate() {
        val pssMb = getProcessPssMb()
        val powerManager = appContext.getSystemService(PowerManager::class.java)
        val thermalStatus = powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        val memInfo = ActivityManager.MemoryInfo()
        appContext.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memInfo)

        when {
            pssMb >= HARD_PSS_LIMIT_MB || memInfo.lowMemory -> {
                trimSpectrogramCache(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                delay(500L)
            }
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> {
                delay(400L)
            }
            throttleCooldownMs > 0L -> {
                delay(throttleCooldownMs)
            }
        }
    }

    private fun evaluateLocalAndExternalThrottleReason(): String? {
        externalThrottleReason?.let { return it }
        val pssMb = getProcessPssMb()
        if (pssMb >= SOFT_PSS_LIMIT_MB) {
            return "Memory guard (${pssMb} MB PSS)"
        }
        val thermal = appContext.getSystemService(PowerManager::class.java)?.currentThermalStatus
            ?: PowerManager.THERMAL_STATUS_NONE
        if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) {
            return "Thermal guard (status $thermal)"
        }
        return null
    }

    private fun getProcessPssMb(): Long {
        return try {
            val memInfo = Debug.MemoryInfo()
            Debug.getMemoryInfo(memInfo)
            memInfo.totalPss / 1024L
        } catch (_: Exception) {
            (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)
        }
    }

    private fun auditSingleFlacFile(
        treeUri: String,
        file: DiscoveredFile,
        headerHash: String,
        coverArtUri: String
    ): TrackEntity? {
        val audit: AuditResult = if (NativeAudioBridge.isNativeLoaded) {
            try {
                appContext.contentResolver.openFileDescriptor(file.uri, "r")?.use { pfd ->
                    NativeAudioBridge.nativeAuditFlacFd(pfd.detachFd())
                } ?: AuditResult(errorMessage = "Cannot open fd")
            } catch (e: Exception) {
                AuditResult(errorMessage = e.message)
            }
        } else {
            AuditResult(verdict = AuditVerdict.PENDING)
        }

        val lowerName = file.fileName.lowercase(Locale.US)
        val detectedCodec = audit.codec.ifBlank { inferCodecFromFilename(file.fileName, file.uri.toString()) }
        val isM4aContainer = lowerName.endsWith(".m4a") || lowerName.endsWith(".mp4")
        if (isM4aContainer && detectedCodec == "AAC" && !includeLossyM4a) {
            return null
        }

        // Open a fresh detached fd for Vorbis tag extraction because nativeAuditFlacFd closes its fd
        val tags: TrackMetadata? = if (NativeAudioBridge.isNativeLoaded) {
            try {
                appContext.contentResolver.openFileDescriptor(file.uri, "r")?.use { pfd ->
                    NativeAudioBridge.nativeReadFlacTagsFd(pfd.detachFd())
                }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        // Extract embedded FLAC__METADATA_TYPE_PICTURE first, fallback to folder-level cover art
        val resolvedCoverArtUri = extractAndCacheEmbeddedArtwork(file.uri).ifBlank { coverArtUri }

        val effectiveAuditVerdict = if (!autoVerifySpectralIntegrity &&
            (audit.verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE || audit.verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT)
        ) {
            AuditVerdict.VERIFIED_LOSSLESS
        } else {
            audit.verdict
        }

        val resolvedVerdict = if (effectiveAuditVerdict == AuditVerdict.VERIFIED_LOSSLESS &&
            tags?.title.isNullOrBlank() &&
            tags?.artist.isNullOrBlank()
        ) {
            // Keep VERIFIED_LOSSLESS or allow untagged filter/summary (Daos checks title='' OR artist='')
            AuditVerdict.VERIFIED_LOSSLESS
        } else {
            effectiveAuditVerdict
        }

        return TrackEntity(
            treeUri = treeUri,
            documentUri = file.uri.toString(),
            relativePath = file.relativePath,
            fileName = file.fileName,
            fileSizeBytes = file.sizeBytes,
            lastModifiedMs = file.lastModifiedMs,
            headerHash = headerHash,
            isCueVirtualTrack = false,
            title = tags?.title?.ifBlank { file.fileName.substringBeforeLast('.') }
                ?: file.fileName.substringBeforeLast('.'),
            artist = tags?.artist.orEmpty(),
            album = tags?.album.orEmpty(),
            albumArtist = tags?.albumArtist.orEmpty(),
            trackNumber = tags?.trackNumber ?: 0,
            totalTracks = tags?.totalTracks ?: 0,
            discNumber = tags?.discNumber ?: 1,
            year = tags?.year.orEmpty(),
            genre = tags?.genre.orEmpty(),
            catalogNumber = tags?.catalogNumber.orEmpty(),
            label = tags?.label.orEmpty(),
            country = tags?.country.orEmpty(),
            musicBrainzReleaseId = tags?.musicBrainzReleaseId.orEmpty(),
            acoustId = tags?.acoustId.orEmpty(),
            lrcLyrics = tags?.lrcLyrics.orEmpty(),
            coverArtUri = resolvedCoverArtUri,
            sampleRate = audit.sampleRate,
            bitDepth = audit.bitDepth,
            channels = audit.channels,
            totalSamples = audit.totalSamples,
            bitrateKbps = audit.bitrateKbps,
            durationMs = audit.durationMs,
            streaminfoMd5 = audit.streaminfoMd5Hex,
            computedMd5 = audit.computedMd5Hex,
            md5Match = audit.md5Match,
            crcErrorCount = audit.crcErrorCount,
            rollOffHz = audit.rollOffHz,
            ultrasonicNoiseFloorDb = audit.ultrasonicNoiseFloorDb,
            highFreqSlopeDbPerOct = audit.highFreqSlopeDbPerOct,
            integratedLufs = audit.integratedLufs,
            truePeakDbtp = audit.truePeakDbtp,
            drScore = audit.drScore,
            drPeakToRmsDb = audit.drPeakToRmsDb,
            verdict = resolvedVerdict.name,
            codec = detectedCodec,
            auditedAtMs = System.currentTimeMillis()
        )
    }

    private suspend fun indexCueSheetsForRoot(treeUri: String, snapshot: DiscoveredTreeSnapshot) {
        val activeCueUris = snapshot.cueFiles.map { it.uri.toString() }.toHashSet()
        val existingSheets = cueSheetDao.observeAllCueSheetsSnapshotOrEmpty(treeUri)
        for (oldSheet in existingSheets) {
            if (oldSheet.cueUri !in activeCueUris) {
                libraryDao.deleteCueVirtualTracks(oldSheet.id)
                cueSheetDao.deleteCueSheet(oldSheet.id)
            }
        }

        if (snapshot.cueFiles.isEmpty()) return

        val allPhysicalTracks = libraryDao.getAllTracksSnapshot()
            .filter { it.treeUri == treeUri && !it.isCueVirtualTrack }
        val tracksByDir = allPhysicalTracks.groupBy { entity ->
            entity.relativePath.substringBeforeLast('/', "")
        }

        for (cueFile in snapshot.cueFiles) {
            val dirTracks = tracksByDir[cueFile.relativeDir].orEmpty().map { t ->
                CueSheetManager.DirectoryFlacCandidate(
                    documentUri = t.documentUri,
                    fileName = t.fileName,
                    relativePath = t.relativePath,
                    fileSizeBytes = t.fileSizeBytes,
                    lastModifiedMs = t.lastModifiedMs,
                    headerHash = t.headerHash,
                    sampleRate = t.sampleRate,
                    bitDepth = t.bitDepth,
                    channels = t.channels,
                    totalSamples = t.totalSamples,
                    bitrateKbps = t.bitrateKbps,
                    durationMs = t.durationMs,
                    streaminfoMd5 = t.streaminfoMd5,
                    computedMd5 = t.computedMd5,
                    md5Match = t.md5Match,
                    crcErrorCount = t.crcErrorCount,
                    rollOffHz = t.rollOffHz,
                    ultrasonicNoiseFloorDb = t.ultrasonicNoiseFloorDb,
                    highFreqSlopeDbPerOct = t.highFreqSlopeDbPerOct,
                    integratedLufs = t.integratedLufs,
                    truePeakDbtp = t.truePeakDbtp,
                    drScore = t.drScore,
                    drPeakToRmsDb = t.drPeakToRmsDb,
                    verdict = t.verdict,
                    coverArtUri = t.coverArtUri
                )
            }
            val coverUri = snapshot.coverByDir[cueFile.relativeDir].orEmpty()
            cueSheetManager.validateAndStoreCueSheet(
                input = CueSheetManager.DiscoveredCueInput(
                    treeUri = treeUri,
                    cueUri = cueFile.uri.toString(),
                    cueFileName = cueFile.fileName,
                    relativeDir = cueFile.relativeDir,
                    coverArtUri = coverUri
                ),
                directoryFlacs = dirTracks
            )
        }
    }

    private fun traverseSafTree(treeUri: Uri): DiscoveredTreeSnapshot {
        val flacs = mutableListOf<DiscoveredFile>()
        val cues = mutableListOf<DiscoveredFile>()
        val coverCandidatesByDir = mutableMapOf<String, MutableList<Pair<String, String>>>()

        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val stack = ArrayDeque<Pair<String, String>>()
        stack.addLast(rootDocId to "")

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        while (stack.isNotEmpty()) {
            val (dirDocId, relDir) = stack.removeLast()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            try {
                appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                    val modCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idCol) ?: continue
                        val name = cursor.getString(nameCol) ?: continue
                        val mime = cursor.getString(mimeCol) ?: ""
                        val size = if (cursor.isNull(sizeCol)) 0L else cursor.getLong(sizeCol)
                        val modified = if (cursor.isNull(modCol)) 0L else cursor.getLong(modCol)

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!isIgnoredDirectory(name)) {
                                val nextRel = if (relDir.isEmpty()) name else "$relDir/$name"
                                stack.addLast(docId to nextRel)
                            }
                            continue
                        }

                        val lower = name.lowercase()
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val relPath = if (relDir.isEmpty()) name else "$relDir/$name"

                        when {
                            isSupportedAudioFile(name, mime) -> {
                                flacs += DiscoveredFile(
                                    uri = docUri,
                                    fileName = name,
                                    relativePath = relPath,
                                    relativeDir = relDir,
                                    sizeBytes = size,
                                    lastModifiedMs = modified
                                )
                            }
                            lower.endsWith(".cue") -> {
                                cues += DiscoveredFile(
                                    uri = docUri,
                                    fileName = name,
                                    relativePath = relPath,
                                    relativeDir = relDir,
                                    sizeBytes = size,
                                    lastModifiedMs = modified
                                )
                            }
                            isCoverArtFilename(lower) -> {
                                coverCandidatesByDir
                                    .getOrPut(relDir) { mutableListOf() }
                                    .add(lower to docUri.toString())
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Skip unreadable subdirectories gracefully (e.g. USB permission hiccup on system folder)
            }
        }

        val resolvedCovers = coverCandidatesByDir.mapValues { (_, candidates) ->
            val pickedUri = candidates.minByOrNull { (name, _) -> coverPriority(name) }?.second.orEmpty()
            if (pickedUri.isNotBlank()) cacheDownsampledCoverFromUri(pickedUri) else ""
        }

        return DiscoveredTreeSnapshot(
            flacFiles = flacs,
            cueFiles = cues,
            coverByDir = resolvedCovers
        )
    }

    private fun computeHeaderSha256Hex(uri: Uri): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(HEADER_HASH_BYTES)
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                var totalRead = 0
                while (totalRead < HEADER_HASH_BYTES) {
                    val read = input.read(buffer, totalRead, HEADER_HASH_BYTES - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }
                digest.update(buffer, 0, totalRead)
            } ?: return ""
            digest.digest().joinToString("") { b -> "%02x".format(b) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun persistTreePermissions(treeUri: Uri) {
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            appContext.contentResolver.takePersistableUriPermission(treeUri, rwFlags)
        } catch (_: SecurityException) {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }

    private fun resolveTreeDisplayName(treeUri: Uri): String {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            appContext.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: docId.substringAfterLast(':').ifBlank { treeUri.lastPathSegment ?: "Music Library" }
        } catch (_: Exception) {
            treeUri.lastPathSegment ?: "Music Library"
        }
    }

    private fun isLikelyUsbOtgUri(treeUri: Uri): Boolean {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
        val volume = docId.substringBefore(':', "")
        val authority = treeUri.authority.orEmpty()
        return (authority == "com.android.externalstorage.documents" &&
            volume.isNotBlank() &&
            !volume.equals("primary", ignoreCase = true) &&
            !volume.equals("home", ignoreCase = true)) ||
            authority.contains("usb", ignoreCase = true)
    }

    private fun isIgnoredDirectory(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith(".trash") ||
            lower == ".spotlight-v100" ||
            lower == ".fseventsd" ||
            lower == "\$recycle.bin" ||
            lower == "system volume information" ||
            lower == ".android_secure"
    }

    private fun isCoverUriAccessible(coverUri: String): Boolean {
        if (coverUri.isBlank()) return false
        return if (coverUri.startsWith("file://")) {
            runCatching {
                val path = Uri.parse(coverUri).path ?: return false
                java.io.File(path).let { it.exists() && it.length() > 0L }
            }.getOrDefault(false)
        } else {
            true
        }
    }

    private fun extractAndCacheEmbeddedArtwork(fileUri: Uri): String {
        val artBytes: ByteArray? = if (NativeAudioBridge.isNativeLoaded) {
            try {
                appContext.contentResolver.openFileDescriptor(fileUri, "r")?.use { pfd ->
                    NativeAudioBridge.nativeExtractFlacArtworkFd(pfd.detachFd())
                }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        } ?: try {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(appContext, fileUri)
                retriever.embeddedPicture
            } finally {
                runCatching { retriever.release() }
            }
        } catch (_: Exception) {
            null
        }

        if (artBytes == null || artBytes.isEmpty()) return ""
        return writeDownsampledArtPair(artBytes)
    }

    private fun cacheDownsampledCoverFromUri(uriStr: String): String {
        val parsed = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return uriStr
        val rawBytes = runCatching {
            appContext.contentResolver.openInputStream(parsed)?.use { input ->
                val cap = 12 * 1024 * 1024
                val read = input.readBytes()
                if (read.size <= cap) read else null
            }
        }.getOrNull()
        if (rawBytes == null || rawBytes.isEmpty()) return uriStr
        return writeDownsampledArtPair(rawBytes).ifBlank { uriStr }
    }

    private fun writeDownsampledArtPair(rawBytes: ByteArray): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawBytes)
            val hashPrefix = digest.take(12).joinToString("") { b -> "%02x".format(b) }
            val coversDir = File(appContext.cacheDir, "covers").apply { mkdirs() }
            val thumbFile = File(coversDir, "${THUMB_PREFIX}${hashPrefix}.webp")
            val fullFile = File(coversDir, "${ART800_PREFIX}${hashPrefix}.webp")

            if (thumbFile.exists() && thumbFile.length() > 0L && fullFile.exists() && fullFile.length() > 0L) {
                return Uri.fromFile(thumbFile).toString()
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) return ""

            val sampleSize = computeInSampleSize(srcW, srcH, NOW_PLAYING_ART_PX, NOW_PLAYING_ART_PX)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return ""
            try {
                if (!fullFile.exists() || fullFile.length() == 0L) {
                    val art800 = scaleBitmapToMaxDim(decoded, NOW_PLAYING_ART_PX)
                    try {
                        fullFile.outputStream().buffered().use { out ->
                            art800.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, out)
                        }
                    } finally {
                        if (art800 !== decoded) art800.recycle()
                    }
                }
                if (!thumbFile.exists() || thumbFile.length() == 0L) {
                    val thumb = scaleBitmapToMaxDim(decoded, LIST_THUMB_PX)
                    try {
                        thumbFile.outputStream().buffered().use { out ->
                            thumb.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, out)
                        }
                    } finally {
                        if (thumb !== decoded) thumb.recycle()
                    }
                }
            } finally {
                decoded.recycle()
            }
            Uri.fromFile(thumbFile).toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfH = height / 2
            val halfW = width / 2
            while ((halfH / inSampleSize) >= reqHeight && (halfW / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun scaleBitmapToMaxDim(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        val maxSide = maxOf(w, h)
        if (maxSide <= maxDim || w <= 0 || h <= 0) return src
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val dstW = (w * ratio).toInt().coerceAtLeast(1)
        val dstH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, dstW, dstH, true)
    }

    private fun isCoverArtFilename(lower: String): Boolean {
        return lower == "cover.jpg" || lower == "cover.jpeg" || lower == "cover.png" ||
            lower == "folder.jpg" || lower == "folder.jpeg" || lower == "folder.png" ||
            lower == "front.jpg" || lower == "front.jpeg" || lower == "front.png" ||
            lower == "album.jpg" || lower == "album.jpeg" || lower == "album.png"
    }

    private fun coverPriority(lower: String): Int = when (lower) {
        "cover.jpg", "cover.jpeg", "cover.png" -> 0
        "front.jpg", "front.jpeg", "front.png" -> 1
        "album.jpg", "album.jpeg", "album.png" -> 2
        "folder.jpg", "folder.jpeg", "folder.png" -> 3
        else -> 4
    }

    private suspend fun collectScanRootsSnapshot(): List<ScanRootEntity> {
        val dbRoots = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                libraryDao.observeScanRoots().first()
            }
        }.getOrNull().orEmpty()

        return dbRoots.ifEmpty {
            appContext.contentResolver.persistedUriPermissions.map { perm ->
                ScanRootEntity(
                    treeUri = perm.uri.toString(),
                    displayName = resolveTreeDisplayName(perm.uri),
                    isUsbOtg = isLikelyUsbOtgUri(perm.uri)
                )
            }
        }
    }

    private suspend fun com.flacsentinel.pro.data.local.CueSheetDao.observeAllCueSheetsSnapshotOrEmpty(
        treeUri: String
    ): List<com.flacsentinel.pro.data.local.CueSheetEntity> {
        return runCatching {
            kotlinx.coroutines.withTimeoutOrNull(1000L) {
                observeAllCueSheets().first().filter { it.treeUri == treeUri }
            }
        }.getOrNull().orEmpty()
    }

    companion object {
        private const val HEADER_HASH_BYTES = 8192
        private const val HEADER_HASH_CONCURRENCY = 4
        private const val DEFAULT_CONCURRENCY = 4
        private const val UPSERT_BATCH_SIZE = 64
        private const val MAX_SPECTROGRAM_CACHE = 4
        private const val SOFT_PSS_LIMIT_MB = 175L
        private const val HARD_PSS_LIMIT_MB = 205L
        private const val LIST_THUMB_PX = 256
        private const val NOW_PLAYING_ART_PX = 800
        private const val THUMB_PREFIX = "thumb_"
        private const val ART800_PREFIX = "art800_"
        private const val PREFS_SETTINGS_NAME = "flac_sentinel_settings"
        private const val KEY_ALAC_SPECTRAL_AUDIT_VERSION = "alac_spectral_reaudit_version"
        private const val CURRENT_ALAC_SPECTRAL_AUDIT_VERSION = 2

        fun resolveNowPlayingArtUri(coverArtUri: String): String {
            if (coverArtUri.isBlank()) return ""
            val fileMarker = "/$THUMB_PREFIX"
            if (coverArtUri.startsWith("file://") && coverArtUri.contains(fileMarker)) {
                val candidate = coverArtUri.replace(fileMarker, "/$ART800_PREFIX")
                val candidatePath = runCatching { Uri.parse(candidate).path }.getOrNull()
                if (!candidatePath.isNullOrBlank() && File(candidatePath).let { it.exists() && it.length() > 0L }) {
                    return candidate
                }
            }
            return coverArtUri
        }

        private val SUPPORTED_AUDIO_EXTENSIONS = setOf(
            ".flac", ".wav", ".wave", ".aiff", ".aif", ".m4a", ".mp4"
        )
        private val SUPPORTED_AUDIO_MIME_TYPES = setOf(
            "audio/flac",
            "audio/x-flac",
            "application/x-flac",
            "audio/wav",
            "audio/x-wav",
            "audio/wave",
            "audio/vnd.wave",
            "audio/aiff",
            "audio/x-aiff",
            "audio/mp4",
            "audio/x-m4a",
            "audio/m4a",
            "audio/alac"
        )

        internal fun isSupportedAudioFile(fileName: String, mimeType: String = ""): Boolean {
            val lower = fileName.lowercase(Locale.US)
            if (SUPPORTED_AUDIO_EXTENSIONS.any { lower.endsWith(it) }) {
                return true
            }
            val normalizedMime = mimeType.trim().lowercase(Locale.US)
            return normalizedMime in SUPPORTED_AUDIO_MIME_TYPES
        }

        internal fun buildSanitizedFtsQuery(rawQuery: String): String {
            val tokens = rawQuery
                .split(Regex("[^\\p{L}\\p{N}_]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return ""
            return tokens.joinToString(" ") { token ->
                val escaped = token.replace("\"", "\"\"")
                "\"$escaped\"*"
            }
        }

        internal fun buildFilterSqlClause(filter: TrackFilter): String = when (filter) {
            TrackFilter.ALL -> ""
            TrackFilter.VERIFIED_LOSSLESS -> "t.verdict = 'VERIFIED_LOSSLESS'"
            TrackFilter.FAKE_OR_TRANSCODE ->
                "t.verdict IN ('FAKE_HIRES_UPSAMPLE', 'LOSSY_TRANSCODE_SUSPECT')"
            TrackFilter.CORRUPT_OR_CUE ->
                "t.verdict IN ('MD5_MISMATCH', 'CRC_ERROR', 'BROKEN_CUE')"
            TrackFilter.UNTAGGED ->
                "(t.verdict = 'UNTAGGED' OR t.title = '' OR t.artist = '')"
            TrackFilter.HI_RES_24_BIT ->
                "(t.bit_depth >= 24)"
            TrackFilter.HI_RES_24_192 ->
                "(t.bit_depth >= 24 AND t.sample_rate >= 176400)"
            TrackFilter.HI_RES_24_96 ->
                "(t.bit_depth >= 24 AND t.sample_rate >= 88200 AND t.sample_rate < 176400)"
            TrackFilter.CD_16_44 ->
                "(t.bit_depth <= 16 AND t.sample_rate <= 48000)"
        }
    }
}
