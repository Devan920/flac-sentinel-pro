package com.flacsentinel.pro.domain

import android.net.Uri
import com.flacsentinel.pro.core.model.AbComparisonState
import com.flacsentinel.pro.core.model.CueSheetValidation
import com.flacsentinel.pro.core.model.ExportFormat
import com.flacsentinel.pro.core.model.HardwareVolumeHudEvent
import com.flacsentinel.pro.core.model.LibrarySummary
import com.flacsentinel.pro.core.model.OtaReleaseInfo
import com.flacsentinel.pro.core.model.OtaUpdateState
import com.flacsentinel.pro.core.model.PlaybackControlState
import com.flacsentinel.pro.core.model.PlaybackTelemetry
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.RemoteServerConfig
import com.flacsentinel.pro.core.model.RemoteTrackItem
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.ScanProgress
import com.flacsentinel.pro.core.model.SpectrogramHandle
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackMetadata
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.core.model.UsbDacInfo
import com.flacsentinel.pro.core.model.UserSettingsState
import com.flacsentinel.pro.data.local.ScanRootEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface LibraryRepository {
    fun observeTracks(query: String, filter: TrackFilter): Flow<List<TrackUiModel>>
    fun observeSummary(): Flow<LibrarySummary>
    fun observeScanRoots(): Flow<List<ScanRootEntity>>
    fun observeCueSheets(): Flow<List<CueSheetValidation>>
    val scanProgress: StateFlow<ScanProgress>

    suspend fun addScanRootAndScan(treeUri: Uri)
    suspend fun rescanRoot(treeUri: Uri)
    suspend fun rescanAllRoots()
    suspend fun removeScanRoot(treeUri: Uri)
    suspend fun getTrackById(trackId: Long): TrackUiModel?
    suspend fun loadSpectrogram(track: TrackUiModel, timeBins: Int = 512, freqBins: Int = 256): SpectrogramHandle?
    fun trimSpectrogramCache(level: Int)

    fun observePlaylists(): Flow<List<PlaylistUiModel>>
    suspend fun createPlaylist(name: String, initialTrackIds: List<Long> = emptyList()): Long
    suspend fun renamePlaylist(playlistId: Long, newName: String)
    suspend fun deletePlaylist(playlistId: Long)
    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>)
    suspend fun removeTrackFromPlaylist(entryId: Long)
    suspend fun movePlaylistTrack(playlistId: Long, fromIndex: Int, toIndex: Int)
}

interface CueWorkflowController {
    suspend fun autoRepairCueSheet(cueUri: String): Result<CueSheetValidation>
    suspend fun splitCueAlbumToTracks(cueUri: String, outputDirectoryUri: Uri): Result<Int>
}

interface MetadataEnrichmentController {
    val pendingQueueCount: Flow<Int>
    suspend fun fingerprintAndEnqueueTrack(trackId: Long): Result<String>
    suspend fun processOfflineEnrichmentQueue(): Result<Int>
    suspend fun applyBatchTagsAndNormalizeFilenames(
        trackIds: List<Long>,
        metadataOverride: TrackMetadata?,
        renamePattern: String = "%tracknumber% - %title%"
    ): Result<Int>
}

interface PlaybackCoordinator {
    val telemetry: StateFlow<PlaybackTelemetry>
    val playbackState: StateFlow<PlaybackControlState>
    val positionMs: StateFlow<Long>
    val currentTrack: StateFlow<TrackUiModel?>
    val queue: StateFlow<List<TrackUiModel>>
    val abState: StateFlow<AbComparisonState>
    val attachedDac: StateFlow<UsbDacInfo?>
    val hardwareVolumeHud: StateFlow<HardwareVolumeHudEvent?>
    val shuffleEnabled: StateFlow<Boolean>
    val repeatMode: StateFlow<RepeatMode>

    suspend fun playTrack(track: TrackUiModel, queueTracks: List<TrackUiModel> = listOf(track))
    suspend fun playNext(track: TrackUiModel)
    suspend fun playRemoteTrack(remoteTrack: RemoteTrackItem)
    fun togglePlayPause()
    fun pause()
    fun play()
    fun seekToMs(positionMs: Long)
    fun skipNext()
    fun skipPrevious()
    fun toggleShuffle()
    fun cycleRepeatMode()
    fun setHardwareVolumeDb(volumeDb: Float)
    fun adjustUsbVolumeStep(deltaDb: Float): Boolean

    suspend fun loadAbComparison(trackA: TrackUiModel, trackB: TrackUiModel, lufsMatched: Boolean = true)
    fun toggleAbSlot()
    fun setLufsMatching(enabled: Boolean)
    fun clearAbComparison()

    fun requestUsbDacPermission()
    fun handleMediaButtonKeyEvent(keyCode: Int, repeatCount: Int = 0): Boolean
}

interface SettingsController {
    val settings: StateFlow<UserSettingsState>
    fun setUsbExclusiveModeEnabled(enabled: Boolean)
    fun setSampleRatePassthroughEnabled(enabled: Boolean)
    fun setMaxOutputSampleRateHz(sampleRateHz: Int)
    fun setFloatPrecisionEnabled(enabled: Boolean)
    fun setGaplessPlaybackEnabled(enabled: Boolean)
    fun setReplayGainEnabled(enabled: Boolean)
    fun setKeepScreenOnEnabled(enabled: Boolean)
    fun setAutoVerifySpectralIntegrity(enabled: Boolean)
    fun setDefaultStartupVolumePercent(percent: Int)
    fun setOtaRepository(owner: String, repo: String)
    fun markBatteryPromptDismissed()
    fun setOnboardingCompleted(completed: Boolean)
    fun setSpectralThresholdKhz(thresholdKhz: Float)
    fun setAutoGroupAlbums(enabled: Boolean)
    fun setIncludeLossyM4a(enabled: Boolean)
}

interface UpdateController {
    val state: StateFlow<OtaUpdateState>
    suspend fun checkForUpdates(silent: Boolean = false)
    suspend fun downloadAndInstallUpdate(release: OtaReleaseInfo)
    fun triggerInstall(apkPath: String): Boolean
    fun dismissPrompt()
}

interface RemoteLibraryController {
    fun observeServers(): Flow<List<RemoteServerConfig>>
    suspend fun saveServer(config: RemoteServerConfig): Long
    suspend fun deleteServer(serverId: Long)
    suspend fun fetchRemoteTracks(serverId: Long): Result<List<RemoteTrackItem>>
    suspend fun auditRemoteTrackHeader(remoteTrack: RemoteTrackItem): Result<String>
}

interface ReportExporter {
    suspend fun exportAuditReport(format: ExportFormat): Result<File>
}
