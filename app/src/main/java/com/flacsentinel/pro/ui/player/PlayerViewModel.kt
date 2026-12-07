package com.flacsentinel.pro.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.flacsentinel.pro.core.di.SentinelContainer
import com.flacsentinel.pro.core.model.AbComparisonState
import com.flacsentinel.pro.core.model.HardwareVolumeHudEvent
import com.flacsentinel.pro.core.model.LrcLine
import com.flacsentinel.pro.core.model.PlaybackControlState
import com.flacsentinel.pro.core.model.PlaybackTelemetry
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.core.model.UsbDacInfo
import com.flacsentinel.pro.ui.components.parseLrcLyrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PlayerViewModel(
    private val container: SentinelContainer
) : ViewModel() {

    private val playbackCoordinator = container.playbackCoordinator
    private val libraryRepository = container.libraryRepository

    val telemetry: StateFlow<PlaybackTelemetry> = playbackCoordinator.telemetry
    val playbackState: StateFlow<PlaybackControlState> = playbackCoordinator.playbackState
    val positionMs: StateFlow<Long> = playbackCoordinator.positionMs
    val currentTrack: StateFlow<TrackUiModel?> = playbackCoordinator.currentTrack
    val queue: StateFlow<List<TrackUiModel>> = playbackCoordinator.queue
    val abState: StateFlow<AbComparisonState> = playbackCoordinator.abState
    val attachedDac: StateFlow<UsbDacInfo?> = playbackCoordinator.attachedDac
    val hardwareVolumeHud: StateFlow<HardwareVolumeHudEvent?> = playbackCoordinator.hardwareVolumeHud
    val shuffleEnabled: StateFlow<Boolean> = playbackCoordinator.shuffleEnabled
    val repeatMode: StateFlow<RepeatMode> = playbackCoordinator.repeatMode

    private var playTrackJob: Job? = null

    val availableTracks: StateFlow<List<TrackUiModel>> = libraryRepository
        .observeTracks(query = "", filter = TrackFilter.ALL)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val playlists: StateFlow<List<PlaylistUiModel>> = libraryRepository
        .observePlaylists()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    val parsedLyrics: StateFlow<List<LrcLine>> = currentTrack
        .map { track -> parseLrcLyrics(track?.lrcLyrics.orEmpty()) }
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = emptyList()
        )

    fun togglePlayPause() {
        runCatching { playbackCoordinator.togglePlayPause() }
    }

    fun seekToMs(positionMs: Long) {
        runCatching { playbackCoordinator.seekToMs(positionMs) }
    }

    fun skipNext() {
        runCatching { playbackCoordinator.skipNext() }
    }

    fun skipPrevious() {
        runCatching { playbackCoordinator.skipPrevious() }
    }

    fun toggleShuffle() {
        runCatching { playbackCoordinator.toggleShuffle() }
    }

    fun cycleRepeatMode() {
        runCatching { playbackCoordinator.cycleRepeatMode() }
    }

    fun setHardwareVolumeDb(volumeDb: Float) {
        runCatching { playbackCoordinator.setHardwareVolumeDb(volumeDb) }
    }

    fun playTrack(track: TrackUiModel) {
        playTrackJob?.cancel()
        playTrackJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val q = queue.value.ifEmpty { listOf(track) }
                playbackCoordinator.playTrack(track, q)
            }
        }
    }

    fun playNext(track: TrackUiModel) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { playbackCoordinator.playNext(track) }
        }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepository.addTracksToPlaylist(playlistId, listOf(trackId)) }
        }
    }

    fun createPlaylistWithTrack(name: String, trackId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { libraryRepository.createPlaylist(name, listOf(trackId)) }
        }
    }

    fun loadAbComparison(trackA: TrackUiModel, trackB: TrackUiModel, lufsMatched: Boolean = true) {
        playTrackJob?.cancel()
        playTrackJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { playbackCoordinator.loadAbComparison(trackA, trackB, lufsMatched) }
        }
    }

    fun toggleAbSlot() = playbackCoordinator.toggleAbSlot()

    fun setLufsMatching(enabled: Boolean) = playbackCoordinator.setLufsMatching(enabled)

    fun clearAbComparison() = playbackCoordinator.clearAbComparison()

    fun requestUsbDacPermission() = playbackCoordinator.requestUsbDacPermission()

    class Factory(private val container: SentinelContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return PlayerViewModel(container) as T
        }
    }
}
