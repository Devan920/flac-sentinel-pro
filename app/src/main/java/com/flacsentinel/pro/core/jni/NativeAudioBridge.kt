package com.flacsentinel.pro.core.jni

import com.flacsentinel.pro.core.model.AuditResult
import com.flacsentinel.pro.core.model.SpectrogramHandle
import com.flacsentinel.pro.core.model.TrackMetadata
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Strict JNI contract bridging Kotlin storage/UI layers with the C++17 NDK forensic DSP,
 * Chromaprint, TagLib, and Android Bit-Perfect HAL + Google Oboe Exclusive playback engines.
 */
object NativeAudioBridge {

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("flac_sentinel_native")
            isNativeLoaded = true
        } catch (t: UnsatisfiedLinkError) {
            isNativeLoaded = false
        }
    }

    // ---- Forensic Auditor & Spectrogram ----

    external fun nativeInitAuditor(numWorkers: Int = 4)

    external fun nativeShutdownAuditor()

    external fun nativeAuditFlacFd(fd: Int): AuditResult

    /**
     * Generates a 2D float32 magnitude matrix (dBFS) into a C++ allocated DirectByteBuffer.
     * outMetaInt4 receives [widthBins, heightBins, sampleRate, durationMsInt].
     */
    external fun nativeGenerateSpectrogramFd(
        fd: Int,
        targetTimeBins: Int,
        targetFreqBins: Int,
        outMetaInt4: IntArray
    ): ByteBuffer?

    external fun nativeFreeSpectrogramBuffer(buffer: ByteBuffer)

    fun generateSpectrogram(
        fd: Int,
        targetTimeBins: Int = 512,
        targetFreqBins: Int = 256
    ): SpectrogramHandle? {
        if (!isNativeLoaded || fd < 0) return null
        val meta = IntArray(4)
        val rawBuffer = nativeGenerateSpectrogramFd(fd, targetTimeBins, targetFreqBins, meta)
            ?: return null
        rawBuffer.order(ByteOrder.nativeOrder())
        val width = meta[0]
        val height = meta[1]
        val sampleRate = meta[2]
        val durationMs = meta[3].toLong() and 0xFFFFFFFFL
        if (width <= 0 || height <= 0) {
            nativeFreeSpectrogramBuffer(rawBuffer)
            return null
        }
        return SpectrogramHandle(
            widthBins = width,
            heightBins = height,
            sampleRate = sampleRate,
            nyquistHz = sampleRate / 2f,
            durationMs = durationMs,
            buffer = rawBuffer,
            onRelease = { buf -> nativeFreeSpectrogramBuffer(buf) }
        )
    }

    // ---- Chromaprint, TagLib & Lossless CUE Splitter ----

    external fun nativeComputeChromaprintFd(fd: Int, maxSeconds: Int = 120): String?

    external fun nativeReadFlacTagsFd(fd: Int): TrackMetadata?

    external fun nativeWriteFlacTagsFd(fd: Int, metadata: TrackMetadata): Boolean

    external fun nativeSplitFlacTrackFd(
        srcFd: Int,
        dstFd: Int,
        startSample: Long,
        endSample: Long,
        metadata: TrackMetadata
    ): Boolean

    external fun nativeExtractFlacArtworkFd(fd: Int): ByteArray?

    // ---- Bit-Perfect Player (Android HAL + Google Oboe Exclusive) ----

    external fun nativeInitPlayer()

    external fun nativeShutdownPlayer()

    /**
     * Configures the Android 14+ Bit-Perfect Audio HAL output target & device ID for Oboe Exclusive.
     */
    external fun nativeConfigureBitPerfectOutput(
        usbConnected: Boolean,
        halBitPerfectActive: Boolean,
        usbPermissionGranted: Boolean,
        usbFd: Int,
        outputDeviceId: Int,
        sampleRate: Int,
        bitDepth: Int,
        androidEncoding: Int,
        dacName: String
    )

    external fun nativeSetDefaultStartupVolumePercent(percent: Int)

    external fun nativeLoadTrackFd(
        fd: Int,
        startSample: Long,
        endSample: Long,
        lufsNormalizeGainDb: Float,
        isSlotB: Boolean
    ): Boolean

    external fun nativeLoadAndPlay(fd: Int): Boolean

    external fun nativeQueueGaplessNextFd(
        fd: Int,
        startSample: Long,
        endSample: Long,
        lufsNormalizeGainDb: Float
    ): Boolean

    external fun nativeSetActiveAbSlot(useSlotB: Boolean, targetGainDb: Float)

    external fun nativeStartStreamSession(
        totalBytes: Long,
        lufsNormalizeGainDb: Float
    ): Boolean

    external fun nativePushStreamChunk(data: ByteArray, length: Int): Int

    external fun nativeEndStreamSession()

    external fun nativePlay()

    external fun nativePause()

    external fun nativeStop()

    external fun nativeSeekToSample(sampleFrame: Long)

    /**
     * Zero-allocation 120 Hz telemetry poll.
     */
    external fun nativePollPlaybackTelemetry(
        outInts: IntArray,
        outLongs: LongArray,
        outFloats: FloatArray,
        outFftBins512: FloatArray
    ): Boolean

    external fun nativeGetAttachedDacName(): String
}
