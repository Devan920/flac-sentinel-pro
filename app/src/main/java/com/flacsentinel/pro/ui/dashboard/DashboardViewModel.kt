package com.flacsentinel.pro.ui.dashboard

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.AlbumUiModel
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.CueIssueType
import com.flacsentinel.pro.core.model.ExportFormat
import com.flacsentinel.pro.core.model.LibrarySummary
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.ScanProgress
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.local.ScanRootEntity
import com.flacsentinel.pro.domain.AlbumGrouper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class TrackSortOption(val label: String) {
    ALBUM("Album"),
    DR_SCORE("DR Score"),
    SAMPLE_RATE("Sample Rate"),
    VERDICT("Verdict")
}

enum class LibraryViewSection {
    ALL_SONGS,
    ALBUMS,
    PLAYLISTS,
    HI_RES,
    VERIFIED,
    SUSPECT
}

@Immutable
data class DashboardUiState(
    val searchQuery: String = "",
    val selectedFilter: TrackFilter = TrackFilter.ALL,
    val selectedSection: LibraryViewSection = LibraryViewSection.ALL_SONGS,
    val sortOption: TrackSortOption = TrackSortOption.ALBUM,
    val sortAscending: Boolean = true,
    val tracks: List<TrackUiModel> = emptyList(),
    val albums: List<AlbumUiModel> = emptyList(),
    val playlists: List<PlaylistUiModel> = emptyList(),
    val summary: LibrarySummary = LibrarySummary(),
    val scanProgress: ScanProgress = ScanProgress(),
    val scanRoots: List<ScanRootEntity> = emptyList(),
    val cueIssueCount: Int = 0,
    val cueTotalCount: Int = 0,
    val pendingQueueCount: Int = 0,
    val selectedTrackIds: Set<Long> = emptySet(),
    val isMultiSelectMode: Boolean = false,
    val isExporting: Boolean = false,
    val isProcessingEnrichment: Boolean = false
)

sealed interface DashboardEvent {
    data class ShareReportFile(val file: File, val format: ExportFormat) : DashboardEvent
    data class ShowMessage(val message: String) : DashboardEvent
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class DashboardViewModel(
    private val container: SentinelContainer
) : ViewModel() {

    private val libraryRepository = container.libraryRepository
    private val metadataController = container.metadataEnrichmentController
    private val playbackCoordinator = container.playbackCoordinator
    private val reportExporter = container.reportExporter
    private val settingsController = container.settingsController

    private val searchQuery = MutableStateFlow("")
    private val selectedFilter = MutableStateFlow(TrackFilter.ALL)
    private val selectedSection = MutableStateFlow(LibraryViewSection.ALL_SONGS)
    private val sortState = MutableStateFlow(TrackSortOption.ALBUM to true)
    private val selectedTrackIds = MutableStateFlow<Set<Long>>(emptySet())
    private val isMultiSelectMode = MutableStateFlow(false)
    private val isExporting = MutableStateFlow(false)
    private val isProcessingEnrichment = MutableStateFlow(false)

    private val _events = MutableSharedFlow<DashboardEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<DashboardEvent> = _events.asSharedFlow()

    private val queriedTracksFlow = combine(
        searchQuery.debounce(110L),
        selectedFilter
    ) { query, filter -> query.trim() to filter }
        .flatMapLatest { (query, filter) ->
            libraryRepository.observeTracks(query = query, filter = filter)
        }

    private val allTracksForGroupingFlow = combine(
        searchQuery.debounce(110L),
        settingsController.settings.map { it.autoGroupAlbums }
    ) { q, smartGrouping -> q.trim() to smartGrouping }
        .flatMapLatest { (q, smartGrouping) ->
            libraryRepository.observeTracks(query = q, filter = TrackFilter.ALL)
                .map { rows -> AlbumGrouper.groupAlbums(rows, smartGrouping = smartGrouping) }
        }.flowOn(Dispatchers.Default)

    private val playlistsFilteredFlow = combine(
        searchQuery.debounce(110L),
        libraryRepository.observePlaylists()
    ) { q, playlists ->
        val trimmed = q.trim()
        if (trimmed.isBlank()) playlists
        else playlists.filter { it.name.contains(trimmed, ignoreCase = true) }
    }.flowOn(Dispatchers.Default)

    private val sortedTracksFlow = combine(
        queriedTracksFlow,
        sortState
    ) { tracks, (option, ascending) ->
        sortTracks(tracks, option, ascending)
    }.flowOn(Dispatchers.Default)

    private val cueCountsFlow = libraryRepository.observeCueSheets().map { sheets ->
        val issues = sheets.count { it.issueType != CueIssueType.NONE }
        issues to sheets.size
    }

    private val baseCollectionState = combine(
        sortedTracksFlow,
        allTracksForGroupingFlow,
        playlistsFilteredFlow,
        libraryRepository.observeSummary(),
        libraryRepository.scanProgress
    ) { tracks, albums, playlists, summary, scanProg ->
        Tuple5(tracks, albums, playlists, summary, scanProg)
    }

    private val controlCollectionState = combine(
        searchQuery,
        selectedFilter,
        selectedSection,
        sortState,
        libraryRepository.observeScanRoots()
    ) { q, filter, section, sort, roots ->
        Tuple5(q, filter, section, sort, roots)
    }

    private val auxCollectionState = combine(
        cueCountsFlow,
        metadataController.pendingQueueCount,
        selectedTrackIds,
        isMultiSelectMode,
        combine(isExporting, isProcessingEnrichment) { e, p -> e to p }
    ) { cueCounts, pending, ids, multi, (exp, proc) ->
        Tuple5(cueCounts, pending, ids, multi, exp to proc)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        baseCollectionState,
        controlCollectionState,
        auxCollectionState
    ) { base, ctrl, aux ->
        DashboardUiState(
            searchQuery = ctrl.first,
            selectedFilter = ctrl.second,
            selectedSection = ctrl.third,
            sortOption = ctrl.fourth.first,
            sortAscending = ctrl.fourth.second,
            tracks = base.first,
            albums = base.second,
            playlists = base.third,
            summary = base.fourth,
            scanProgress = base.fifth,
            scanRoots = ctrl.fifth,
            cueIssueCount = aux.first.first,
            cueTotalCount = aux.first.second,
            pendingQueueCount = aux.second,
            selectedTrackIds = aux.third,
            isMultiSelectMode = aux.fourth,
            isExporting = aux.fifth.first,
            isProcessingEnrichment = aux.fifth.second
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = DashboardUiState()
        )

    fun onSectionSelect(section: LibraryViewSection) {
        selectedSection.value = section
        selectedFilter.value = when (section) {
            LibraryViewSection.ALL_SONGS,
            LibraryViewSection.ALBUMS,
            LibraryViewSection.PLAYLISTS -> TrackFilter.ALL
            LibraryViewSection.HI_RES -> TrackFilter.HI_RES_24_BIT
            LibraryViewSection.VERIFIED -> TrackFilter.VERIFIED_LOSSLESS
            LibraryViewSection.SUSPECT -> TrackFilter.FAKE_OR_TRANSCODE
        }
    }

    fun onSearchQueryChange(query: String) {
        searchQuery.value = query
    }

    fun onFilterSelect(filter: TrackFilter) {
        selectedFilter.value = filter
    }

    fun onStatusCounterClick(filter: TrackFilter) {
        selectedFilter.update { current ->
            if (current == filter) TrackFilter.ALL else filter
        }
    }

    fun onSortSelect(option: TrackSortOption) {
        sortState.update { (currentOpt, currentAsc) ->
            if (currentOpt == option) {
                option to !currentAsc
            } else {
                val defaultAsc = when (option) {
                    TrackSortOption.ALBUM -> true
                    TrackSortOption.VERDICT -> true
                    TrackSortOption.DR_SCORE -> false
                    TrackSortOption.SAMPLE_RATE -> false
                }
                option to defaultAsc
            }
        }
    }

    fun addScanRoot(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                libraryRepository.addScanRootAndScan(treeUri)
            }.onFailure { err ->
                _events.tryEmit(DashboardEvent.ShowMessage("Failed to add library root: ${err.message ?: "Unknown error"}"))
            }
        }
    }

    fun rescanRoot(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                libraryRepository.rescanRoot(treeUri)
            }.onFailure { err ->
                _events.tryEmit(DashboardEvent.ShowMessage("Rescan failed: ${err.message ?: "Unknown error"}"))
            }
        }
    }

    fun rescanAllRoots() {
        viewModelScope.launch {
            if (uiState.value.scanRoots.isEmpty()) {
                _events.tryEmit(DashboardEvent.ShowMessage("Add a music folder or USB OTG SSD first"))
                return@launch
            }
            runCatching {
                libraryRepository.rescanAllRoots()
            }.onFailure { err ->
                _events.tryEmit(DashboardEvent.ShowMessage("Rescan all failed: ${err.message ?: "Unknown error"}"))
            }
        }
    }

    fun removeScanRoot(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                libraryRepository.removeScanRoot(treeUri)
            }.onSuccess {
                _events.tryEmit(DashboardEvent.ShowMessage("Library root removed"))
            }.onFailure { err ->
                _events.tryEmit(DashboardEvent.ShowMessage("Remove failed: ${err.message ?: "Unknown error"}"))
            }
        }
    }

    private var playTrackJob: kotlinx.coroutines.Job? = null

    fun playTrack(track: TrackUiModel, customQueue: List<TrackUiModel>? = null) {
        playTrackJob?.cancel()
        playTrackJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val queue = customQueue?.ifEmpty { listOf(track) }
                    ?: uiState.value.tracks.ifEmpty { listOf(track) }
                playbackCoordinator.playTrack(track = track, queueTracks = queue)
            }.onFailure { err ->
                if (err !is kotlinx.coroutines.CancellationException) {
                    _events.tryEmit(
                        DashboardEvent.ShowMessage("Unable to play track: ${err.message ?: "File unavailable"}")
                    )
                }
            }
        }
    }

    fun playAll(shuffle: Boolean = false, overrideTracks: List<TrackUiModel>? = null) {
        val list = overrideTracks?.ifEmpty { null } ?: uiState.value.tracks
        if (list.isEmpty()) return
        val ordered = if (shuffle) list.shuffled() else list
        playTrack(ordered.first(), ordered)
    }

    fun playAlbum(album: AlbumUiModel, shuffle: Boolean = false) {
        if (album.tracks.isEmpty()) return
        val ordered = if (shuffle) album.tracks.shuffled() else album.tracks
        playTrack(ordered.first(), ordered)
    }

    fun playPlaylist(playlist: PlaylistUiModel, shuffle: Boolean = false) {
        val list = playlist.tracks
        if (list.isEmpty()) return
        val ordered = if (shuffle) list.shuffled() else list
        playTrack(ordered.first(), ordered)
    }

    fun playNext(track: TrackUiModel) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                playbackCoordinator.playNext(track)
                _events.tryEmit(DashboardEvent.ShowMessage("Queued \"${track.title}\" to play next"))
            }
        }
    }

    fun createPlaylist(name: String, initialTrackIds: List<Long> = emptyList()) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                libraryRepository.createPlaylist(name, initialTrackIds)
                _events.tryEmit(DashboardEvent.ShowMessage("Playlist \"$name\" created"))
            }.onFailure { err ->
                _events.tryEmit(DashboardEvent.ShowMessage("Could not create playlist: ${err.message}"))
            }
        }
    }

    fun renamePlaylist(playlistId: Long, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepository.renamePlaylist(playlistId, newName) }
        }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                libraryRepository.deletePlaylist(playlistId)
                _events.tryEmit(DashboardEvent.ShowMessage("Playlist deleted"))
            }
        }
    }

    fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                libraryRepository.addTracksToPlaylist(playlistId, trackIds)
                _events.tryEmit(DashboardEvent.ShowMessage("Added to playlist"))
            }
        }
    }

    fun removeTrackFromPlaylist(entryId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepository.removeTrackFromPlaylist(entryId) }
        }
    }

    fun movePlaylistTrack(playlistId: Long, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepository.movePlaylistTrack(playlistId, fromIndex, toIndex) }
        }
    }

    fun enterMultiSelect(initialTrackId: Long? = null) {
        isMultiSelectMode.value = true
        if (initialTrackId != null) {
            selectedTrackIds.update { it + initialTrackId }
        }
    }

    fun toggleTrackSelection(trackId: Long) {
        selectedTrackIds.update { current ->
            val next = if (trackId in current) current - trackId else current + trackId
            if (next.isEmpty() && isMultiSelectMode.value) {
                isMultiSelectMode.value = false
            }
            next
        }
    }

    fun selectAllVisible() {
        isMultiSelectMode.value = true
        selectedTrackIds.value = uiState.value.tracks.mapTo(LinkedHashSet()) { it.id }
    }

    fun clearSelection() {
        selectedTrackIds.value = emptySet()
        isMultiSelectMode.value = false
    }

    fun fingerprintTrack(trackId: Long) {
        viewModelScope.launch {
            isProcessingEnrichment.value = true
            metadataController.fingerprintAndEnqueueTrack(trackId)
                .onSuccess { fp ->
                    val preview = fp.take(16)
                    _events.tryEmit(DashboardEvent.ShowMessage("Chromaprint queued ($preview…)"))
                }
                .onFailure { err ->
                    _events.tryEmit(DashboardEvent.ShowMessage("Fingerprint failed: ${err.message ?: "Unknown"}"))
                }
            isProcessingEnrichment.value = false
        }
    }

    fun fingerprintSelectedTracks() {
        val ids = selectedTrackIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            isProcessingEnrichment.value = true
            var queued = 0
            for (id in ids) {
                if (metadataController.fingerprintAndEnqueueTrack(id).isSuccess) {
                    queued++
                }
            }
            _events.tryEmit(DashboardEvent.ShowMessage("Fingerprinted & queued $queued of ${ids.size} tracks"))
            isProcessingEnrichment.value = false
        }
    }

    fun processOfflineEnrichmentQueue() {
        viewModelScope.launch {
            isProcessingEnrichment.value = true
            metadataController.processOfflineEnrichmentQueue()
                .onSuccess { processed ->
                    _events.tryEmit(DashboardEvent.ShowMessage("Enriched $processed tracks from offline queue"))
                }
                .onFailure { err ->
                    _events.tryEmit(DashboardEvent.ShowMessage("Enrichment sync failed: ${err.message ?: "Offline"}"))
                }
            isProcessingEnrichment.value = false
        }
    }

    fun exportReport(format: ExportFormat) {
        viewModelScope.launch {
            isExporting.value = true
            reportExporter.exportAuditReport(format)
                .onSuccess { file ->
                    _events.tryEmit(DashboardEvent.ShareReportFile(file, format))
                }
                .onFailure { err ->
                    _events.tryEmit(DashboardEvent.ShowMessage("Export failed: ${err.message ?: "Unknown error"}"))
                }
            isExporting.value = false
        }
    }

    private fun sortTracks(
        tracks: List<TrackUiModel>,
        option: TrackSortOption,
        ascending: Boolean
    ): List<TrackUiModel> {
        if (tracks.size <= 1) return tracks
        val comparator: Comparator<TrackUiModel> = when (option) {
            TrackSortOption.ALBUM -> compareBy<TrackUiModel>(
                { it.album.lowercase() },
                { it.discNumber },
                { it.trackNumber },
                { it.title.lowercase() }
            )
            TrackSortOption.DR_SCORE -> compareBy<TrackUiModel>(
                { it.drScore },
                { it.album.lowercase() },
                { it.trackNumber }
            )
            TrackSortOption.SAMPLE_RATE -> compareBy<TrackUiModel>(
                { it.sampleRate },
                { it.bitDepth },
                { it.album.lowercase() },
                { it.trackNumber }
            )
            TrackSortOption.VERDICT -> compareBy<TrackUiModel>(
                { verdictSeverityRank(it.verdict) },
                { it.album.lowercase() },
                { it.trackNumber }
            )
        }
        val effectiveComparator = if (ascending) comparator else comparator.reversed()
        return tracks.sortedWith(effectiveComparator)
    }

    private fun verdictSeverityRank(verdict: AuditVerdict): Int = when (verdict) {
        AuditVerdict.MD5_MISMATCH -> 0
        AuditVerdict.CRC_ERROR -> 1
        AuditVerdict.FAKE_HIRES_UPSAMPLE -> 2
        AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> 3
        AuditVerdict.BROKEN_CUE -> 4
        AuditVerdict.UNTAGGED -> 5
        AuditVerdict.PENDING -> 6
        AuditVerdict.VERIFIED_LOSSLESS -> 7
    }

    class Factory(private val container: SentinelContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DashboardViewModel(container) as T
        }
    }
}

private data class Tuple5<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E
)
