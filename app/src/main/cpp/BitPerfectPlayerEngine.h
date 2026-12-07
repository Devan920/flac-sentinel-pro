#pragma once

#include <array>
#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace flacsentinel {

enum class PlaybackTierNative : int32_t {
    USB_UAC2_EXCLUSIVE = 0,
    ANDROID_BIT_PERFECT_HAL = 1,
    OBOE_EXCLUSIVE_FALLBACK = 2
};

struct PlaybackTelemetryNative {
    int32_t isPlaying = 0;
    int32_t sampleRate = 44100;
    int32_t bitDepth = 16;
    int32_t channels = 2;
    int32_t bitrateKbps = 0;
    int32_t activeTier = static_cast<int32_t>(PlaybackTierNative::OBOE_EXCLUSIVE_FALLBACK);
    int32_t dacLocked = 0;
    int32_t hwVolumeSupported = 0;
    int32_t sourceMd5Verified = 0;
    int32_t activeSlotIsB = 0;
    int32_t dspBypassed = 1;
    int32_t oboeExclusive = 0;      // 1 if Oboe SharingMode::Exclusive
    int32_t oboeFormatCode = 0;     // 0=Unset, 1=I16, 2=I24, 3=I32, 4=Float
    int32_t oboeSampleRate = 0;     // Actual stream->getSampleRate()
    int32_t oboeFramesPerBurst = 0; // Actual stream->getFramesPerBurst()
    int32_t halMixerBitPerfect = 0; // 1 if MIXER_BEHAVIOR_BIT_PERFECT verified

    int64_t positionMs = 0;
    int64_t durationMs = 0;
    int64_t positionSamples = 0;
    int64_t totalSamples = 0;

    float bufferHealthPct = 0.0f;
    float truePeakLeftDbtp = -96.0f;
    float truePeakRightDbtp = -96.0f;
    float hardwareVolumeDb = 0.0f;
    float lufsNormalizeGainDb = 0.0f;
    int64_t gaplessTransitionSeq = 0;
    int64_t naturalEofSeq = 0;
};

/**
 * Lock-free 4 MB SPSC PCM sample ring buffer (1,048,576 int32 samples / 524,288 stereo frames)
 * supporting canonical Q31 16/24/32-bit lossless streaming with zero heap allocations on RT threads.
 */
class SpscPcmRingBuffer {
public:
    static constexpr size_t kCapacityBytes = 4u * 1024u * 1024u;
    static constexpr size_t kCapacitySamples = kCapacityBytes / sizeof(int32_t); // 1,048,576 (2^20)
    static constexpr size_t kMask = kCapacitySamples - 1u;

    SpscPcmRingBuffer();

    size_t availableToRead() const noexcept;
    size_t availableToWrite() const noexcept;
    size_t write(const int32_t* src, size_t count) noexcept;
    size_t read(int32_t* dst, size_t count) noexcept;
    void clear() noexcept;
    float fillPercent() const noexcept;

private:
    std::unique_ptr<int32_t[]> data_;
    alignas(64) std::atomic<size_t> head_{0};
    alignas(64) std::atomic<size_t> tail_{0};
};

class BitPerfectPlayerEngine {
public:
    static BitPerfectPlayerEngine& instance();

    void init();
    void shutdown();

    /**
     * Configures the Android 14+ Bit-Perfect Audio HAL output target and device ID
     * for Google Oboe Exclusive playback (`oboe::SharingMode::Exclusive`).
     */
    void configureBitPerfectOutput(
        bool usbConnected,
        bool halBitPerfectActive,
        bool usbPermissionGranted,
        int32_t usbFd,
        int32_t outputDeviceId,
        int32_t sampleRate,
        int32_t bitDepth,
        int32_t formatHint,
        const std::string& dacName);

    void setDefaultStartupVolumePercent(int32_t percent);

    bool loadTrackFd(
        int fd,
        int64_t startSample,
        int64_t endSample,
        float lufsNormalizeGainDb,
        bool isSlotB);

    bool loadAndPlay(int fd);

    bool queueGaplessNextFd(
        int fd,
        int64_t startSample,
        int64_t endSample,
        float lufsNormalizeGainDb);

    void setActiveAbSlot(bool useSlotB, float targetGainDb);

    bool startStreamSession(int64_t totalBytes, float lufsNormalizeGainDb);
    int32_t pushStreamChunk(const uint8_t* data, int32_t length);
    void endStreamSession();

    void play();
    void pause();
    void stop();
    void seekToSample(int64_t sampleFrame);

    bool pollTelemetry(PlaybackTelemetryNative& outTelemetry, float* outFftBins512);
    std::string getAttachedDacName() const;

private:
    struct Impl;
    BitPerfectPlayerEngine();
    ~BitPerfectPlayerEngine();

    BitPerfectPlayerEngine(const BitPerfectPlayerEngine&) = delete;
    BitPerfectPlayerEngine& operator=(const BitPerfectPlayerEngine&) = delete;

    std::unique_ptr<Impl> impl_;
};

} // namespace flacsentinel
