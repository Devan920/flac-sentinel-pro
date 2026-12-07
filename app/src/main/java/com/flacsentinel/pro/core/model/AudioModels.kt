package com.flacsentinel.pro.core.model

import androidx.compose.runtime.Immutable
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

enum class AuditVerdict {
    PENDING,
    VERIFIED_LOSSLESS,
    LOSSY_TRANSCODE_SUSPECT,
    FAKE_HIRES_UPSAMPLE,
    MD5_MISMATCH,
    CRC_ERROR,
    BROKEN_CUE,
    UNTAGGED
}

enum class PlaybackTier {
    USB_UAC2_EXCLUSIVE,
    ANDROID_BIT_PERFECT_HAL,
    OBOE_EXCLUSIVE_FALLBACK
}

enum class ColormapType {
    SOX,
    INFERNO,
    VIRIDIS,
    MONOCHROME
}

enum class ExportFormat {
    JSON,
    CSV,
    HTML
}

enum class TrackFilter {
    ALL,
    VERIFIED_LOSSLESS,
    FAKE_OR_TRANSCODE,
    CORRUPT_OR_CUE,
    UNTAGGED,
    HI_RES_24_BIT,
    HI_RES_24_192,
    HI_RES_24_96,
    CD_16_44
}

@Immutable
data class AuditResult(
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val totalSamples: Long = 0L,
    val bitrateKbps: Int = 0,
    val durationMs: Long = 0L,
    val streaminfoMd5Hex: String = "",
    val computedMd5Hex: String = "",
    val md5Match: Boolean = false,
    val crcErrorCount: Int = 0,
    val rollOffHz: Float = 0f,
    val ultrasonicNoiseFloorDb: Float = -120f,
    val highFreqSlopeDbPerOct: Float = 0f,
    val verdict: AuditVerdict = AuditVerdict.PENDING,
    val integratedLufs: Float = -14f,
    val truePeakDbtp: Float = 0f,
    val drScore: Int = 0,
    val drPeakToRmsDb: Float = 0f,
    val codec: String = "FLAC",
    val errorMessage: String? = null
)

/**
 * Wraps a C++ allocated DirectByteBuffer holding widthBins * heightBins float32 dBFS magnitudes
 * in row-major order [timeBin * heightBins + freqBin].
 */
class SpectrogramHandle(
    val widthBins: Int,
    val heightBins: Int,
    val sampleRate: Int,
    val nyquistHz: Float,
    val durationMs: Long,
    val buffer: ByteBuffer,
    private val onRelease: (ByteBuffer) -> Unit
) : Closeable {
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean
        get() = closed.get()

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            onRelease(buffer)
        }
    }
}

@Immutable
data class PlaybackTelemetry(
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val positionSamples: Long = 0L,
    val totalSamples: Long = 0L,
    val sampleRate: Int = 44100,
    val bitDepth: Int = 16,
    val channels: Int = 2,
    val bitrateKbps: Int = 0,
    val activeTier: PlaybackTier = PlaybackTier.OBOE_EXCLUSIVE_FALLBACK,
    val dacName: String = "Internal Audio (Oboe Exclusive)",
    val dacLocked: Boolean = false,
    val bufferHealthPct: Float = 0f,
    val truePeakLeftDbtp: Float = -96f,
    val truePeakRightDbtp: Float = -96f,
    val hardwareVolumeSupported: Boolean = false,
    val hardwareVolumeDb: Float = 0f,
    val lufsNormalizeGainDb: Float = 0f,
    val sourceMd5Verified: Boolean = false,
    val activeSlotIsB: Boolean = false,
    val dspBypassed: Boolean = true,
    val oboeExclusive: Boolean = false,
    val oboeFormatCode: Int = 0,
    val oboeSampleRate: Int = 0,
    val oboeFramesPerBurst: Int = 0,
    val halMixerBitPerfect: Boolean = false,
    val halActiveMixerSummary: String = "",
    val usbPermissionGranted: Boolean = false,
    val fftBins512: FloatArray = FloatArray(512) { -120f }
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PlaybackTelemetry) return false
        return isPlaying == other.isPlaying &&
            positionMs == other.positionMs &&
            durationMs == other.durationMs &&
            sampleRate == other.sampleRate &&
            bitDepth == other.bitDepth &&
            activeTier == other.activeTier &&
            dacName == other.dacName &&
            dacLocked == other.dacLocked &&
            bufferHealthPct == other.bufferHealthPct &&
            truePeakLeftDbtp == other.truePeakLeftDbtp &&
            truePeakRightDbtp == other.truePeakRightDbtp &&
            hardwareVolumeDb == other.hardwareVolumeDb &&
            lufsNormalizeGainDb == other.lufsNormalizeGainDb &&
            activeSlotIsB == other.activeSlotIsB &&
            oboeExclusive == other.oboeExclusive &&
            oboeFormatCode == other.oboeFormatCode &&
            oboeSampleRate == other.oboeSampleRate &&
            oboeFramesPerBurst == other.oboeFramesPerBurst &&
            halMixerBitPerfect == other.halMixerBitPerfect &&
            halActiveMixerSummary == other.halActiveMixerSummary &&
            fftBins512.contentEquals(other.fftBins512)
    }

    override fun hashCode(): Int {
        var result = isPlaying.hashCode()
        result = 31 * result + positionMs.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + bitDepth
        result = 31 * result + activeTier.hashCode()
        result = 31 * result + activeSlotIsB.hashCode()
        return result
    }
}

/**
 * Immutable discrete playback control & hardware lock state without fast-ticking progress fields,
 * preventing unnecessary recomposition of NowPlaying artwork, chrome, and transport controls.
 */
@Immutable
data class PlaybackControlState(
    val isPlaying: Boolean = false,
    val durationMs: Long = 0L,
    val totalSamples: Long = 0L,
    val sampleRate: Int = 44100,
    val bitDepth: Int = 16,
    val channels: Int = 2,
    val bitrateKbps: Int = 0,
    val activeTier: PlaybackTier = PlaybackTier.OBOE_EXCLUSIVE_FALLBACK,
    val dacName: String = "Internal Audio (Oboe Exclusive)",
    val dacLocked: Boolean = false,
    val hardwareVolumeSupported: Boolean = false,
    val lufsNormalizeGainDb: Float = 0f,
    val sourceMd5Verified: Boolean = false,
    val activeSlotIsB: Boolean = false,
    val dspBypassed: Boolean = true,
    val oboeExclusive: Boolean = false,
    val oboeFormatCode: Int = 0,
    val oboeSampleRate: Int = 0,
    val oboeFramesPerBurst: Int = 0,
    val halMixerBitPerfect: Boolean = false,
    val halActiveMixerSummary: String = "",
    val usbPermissionGranted: Boolean = false
)

@Immutable
data class TrackMetadata(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val trackNumber: Int = 0,
    val totalTracks: Int = 0,
    val discNumber: Int = 1,
    val year: String = "",
    val genre: String = "",
    val catalogNumber: String = "",
    val label: String = "",
    val country: String = "",
    val musicBrainzReleaseId: String = "",
    val acoustId: String = "",
    val lrcLyrics: String = "",
    val coverArtUrl: String = "",
    val comment: String = ""
)

@Immutable
data class UsbDacInfo(
    val deviceId: Int = -1,
    val vendorId: Int = 0,
    val productId: Int = 0,
    val productName: String = "",
    val supportedSampleRates: List<Int> = emptyList(),
    val supportedBitDepths: List<Int> = emptyList(),
    val hasPermission: Boolean = false,
    val permissionDenied: Boolean = false,
    val isAttached: Boolean = false,
    val isExclusiveClaimed: Boolean = false,
    val interfaceClaimed: Boolean = false,
    val isUac2: Boolean = false,
    val usbFileDescriptor: Int = -1,
    val clockSourceId: Int = 0,
    val featureUnitId: Int = 0
)

enum class CueIssueType {
    NONE,
    MISSING_FILE,
    WRONG_EXTENSION,
    SAMPLE_COUNT_MISMATCH,
    INVALID_INDEX,
    ENCODING_WARNING
}

@Immutable
data class CueTrackEntry(
    val trackNumber: Int,
    val title: String,
    val performer: String,
    val index00Ms: Long?,
    val index01Ms: Long,
    val startSample: Long,
    val endSample: Long
)

@Immutable
data class CueSheetValidation(
    val cueUri: String,
    val cueFileName: String,
    val encodingDetected: String,
    val declaredAudioFile: String,
    val resolvedAudioUri: String?,
    val albumTitle: String,
    val albumPerformer: String,
    val genre: String,
    val date: String,
    val discId: String,
    val issueType: CueIssueType,
    val issueDescription: String,
    val canAutoRepair: Boolean,
    val tracks: List<CueTrackEntry>
)

@Immutable
data class ScanProgress(
    val isScanning: Boolean = false,
    val rootUri: String = "",
    val totalDiscovered: Int = 0,
    val scannedCount: Int = 0,
    val skippedCachedCount: Int = 0,
    val auditedCount: Int = 0,
    val failedCount: Int = 0,
    val currentFileName: String = "",
    val throttledReason: String? = null
)

@Immutable
data class LibrarySummary(
    val totalTracks: Int = 0,
    val totalSizeBytes: Long = 0L,
    val averageDr: Float = 0f,
    val verifiedLosslessCount: Int = 0,
    val fakeOrTranscodeCount: Int = 0,
    val corruptOrCueCount: Int = 0,
    val untaggedCount: Int = 0
)

@Immutable
data class TrackUiModel(
    val id: Long,
    val documentUri: String,
    val relativePath: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val trackNumber: Int,
    val totalTracks: Int,
    val discNumber: Int,
    val year: String,
    val genre: String,
    val catalogNumber: String,
    val label: String,
    val country: String,
    val coverArtUri: String,
    val lrcLyrics: String,
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val durationMs: Long,
    val totalSamples: Long,
    val startSample: Long,
    val endSample: Long,
    val isCueVirtualTrack: Boolean,
    val streaminfoMd5: String,
    val computedMd5: String,
    val md5Match: Boolean,
    val crcErrorCount: Int,
    val rollOffHz: Float,
    val ultrasonicNoiseFloorDb: Float,
    val integratedLufs: Float,
    val truePeakDbtp: Float,
    val drScore: Int,
    val verdict: AuditVerdict,
    val chromaprint: String,
    val musicBrainzReleaseId: String,
    val acoustId: String,
    val codec: String = ""
)

@Immutable
data class AlbumUiModel(
    val albumKey: String,
    val title: String,
    val albumArtist: String,
    val year: String,
    val coverArtUri: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val maxSampleRate: Int,
    val maxBitDepth: Int,
    val primaryCodec: String,
    val verifiedCount: Int,
    val tracks: List<TrackUiModel>
)

@Immutable
data class PlaylistTrackItemUiModel(
    val entryId: Long,
    val position: Int,
    val track: TrackUiModel
)

@Immutable
data class PlaylistUiModel(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val totalDurationMs: Long,
    val coverArtUris: List<String>,
    val entries: List<PlaylistTrackItemUiModel>
) {
    val tracks: List<TrackUiModel> get() = entries.map { it.track }
}

@Immutable
data class LrcLine(
    val timestampMs: Long,
    val text: String
)

@Immutable
data class AbComparisonState(
    val trackA: TrackUiModel? = null,
    val trackB: TrackUiModel? = null,
    val activeIsB: Boolean = false,
    val lufsMatched: Boolean = true,
    val targetLufs: Float = -16f,
    val gainADb: Float = 0f,
    val gainBDb: Float = 0f
)

@Immutable
data class RemoteServerConfig(
    val id: Long = 0L,
    val name: String,
    val baseUrl: String,
    val serverType: String = "PLEX",
    val authToken: String = "",
    val isEnabled: Boolean = true
)

@Immutable
data class RemoteTrackItem(
    val id: String,
    val serverId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val bitrateKbps: Int,
    val streamUrl: String,
    val coverUrl: String,
    val fileSizeBytes: Long
)

enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

@Immutable
data class UserSettingsState(
    val usbExclusiveModeEnabled: Boolean = true,
    val sampleRatePassthroughEnabled: Boolean = true,
    val maxOutputSampleRateHz: Int = 0, // 0 = Native (Auto), 96000, 192000, 384000
    val floatPrecisionEnabled: Boolean = true,
    val gaplessPlaybackEnabled: Boolean = true,
    val replayGainEnabled: Boolean = false,
    val keepScreenOnEnabled: Boolean = false,
    val autoVerifySpectralIntegrity: Boolean = true,
    val defaultStartupVolumePercent: Int = 25,
    val otaOwner: String = "",
    val otaRepo: String = "",
    val batteryOptimizationPromptDismissed: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val spectralThresholdKhz: Float = 19.5f,
    val autoGroupAlbums: Boolean = true,
    val includeLossyM4a: Boolean = false
)

@Immutable
data class HardwareVolumeHudEvent(
    val eventId: Long,
    val volumeDb: Float,
    val dacName: String,
    val volumePercent: Int = 25
)

@Immutable
data class OtaReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val downloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val publishedAt: String
)

sealed interface OtaUpdateState {
    data object Idle : OtaUpdateState
    data object Checking : OtaUpdateState
    data class UpToDate(val currentVersion: String) : OtaUpdateState
    data class UpdateAvailable(val release: OtaReleaseInfo) : OtaUpdateState
    data class Downloading(
        val release: OtaReleaseInfo,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : OtaUpdateState
    data class ReadyToInstall(
        val release: OtaReleaseInfo,
        val apkPath: String,
        val needsInstallPermission: Boolean = false
    ) : OtaUpdateState
    data class Error(val message: String) : OtaUpdateState
}
