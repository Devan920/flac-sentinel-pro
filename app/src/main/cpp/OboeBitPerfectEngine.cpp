#include "BitPerfectPlayerEngine.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <vector>

#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <sched.h>
#include <sys/resource.h>
#include <unistd.h>

#include <FLAC/metadata.h>
#include <FLAC/stream_decoder.h>
#include <oboe/Oboe.h>

#include "AlacDecoder.h"
#include "CommonUtils.h"
#include "SimdOps.h"
#include "WavDecoder.h"
#include "kiss_fftr.h"

namespace flacsentinel {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int kLiveFftSize = 1024;
constexpr int kLiveFftBins = kLiveFftSize / 2 + 1;
constexpr int kMaxRenderChannels = 8;
constexpr int kMaxRenderFrames = 4096;

/**
 * Elevates audio/decoder C++ threads to ANDROID_PRIORITY_URGENT_AUDIO (-19) and requests
 * SCHED_FIFO real-time scheduling so background app switches never starve audio submission.
 */
inline void elevateRealtimeAudioThread(const char* threadTag) noexcept {
    ::setpriority(PRIO_PROCESS, 0, -19);

    struct sched_param sp{};
    const int minPrio = ::sched_get_priority_min(SCHED_FIFO);
    const int maxPrio = ::sched_get_priority_max(SCHED_FIFO);
    if (minPrio >= 0 && maxPrio >= minPrio) {
        sp.sched_priority = std::clamp(2, minPrio, maxPrio);
        const int rc = ::pthread_setschedparam(::pthread_self(), SCHED_FIFO, &sp);
        if (rc == 0) {
            LOGI("%s elevated to SCHED_FIFO (prio=%d) + nice=-19", threadTag, sp.sched_priority);
        } else {
            LOGD("%s SCHED_FIFO rejected (rc=%d), using nice=-19", threadTag, rc);
        }
    }
}

/**
 * Thread-safe circular byte pipe for remote Plex / Tailscale HTTP FLAC streams.
 */
class HttpBytePipe {
public:
    static constexpr size_t kPipeCapacity = 4u * 1024u * 1024u; // 4 MB

    HttpBytePipe() : buffer_(kPipeCapacity) {}

    void start(int64_t totalBytes) {
        std::lock_guard<std::mutex> lock(mutex_);
        head_ = 0;
        tail_ = 0;
        count_ = 0;
        totalBytes_ = totalBytes;
        eof_ = false;
        cancelled_ = false;
    }

    int32_t push(const uint8_t* data, int32_t length) {
        if (!data || length <= 0) return 0;
        std::unique_lock<std::mutex> lock(mutex_);
        int32_t written = 0;
        while (written < length) {
            if (cancelled_ || eof_) {
                return written > 0 ? written : -1;
            }
            if (count_ == kPipeCapacity) {
                cvNotFull_.wait_for(lock, std::chrono::milliseconds(500), [this]() {
                    return cancelled_ || eof_ || count_ < kPipeCapacity;
                });
                if (cancelled_ || eof_) {
                    return written > 0 ? written : -1;
                }
                if (count_ == kPipeCapacity) {
                    return written;
                }
            }
            size_t avail = kPipeCapacity - count_;
            size_t take = std::min(avail, static_cast<size_t>(length - written));
            size_t first = std::min(take, kPipeCapacity - head_);
            std::memcpy(buffer_.data() + head_, data + written, first);
            if (take > first) {
                std::memcpy(buffer_.data(), data + written + first, take - first);
            }
            head_ = (head_ + take) % kPipeCapacity;
            count_ += take;
            written += static_cast<int32_t>(take);
            cvNotEmpty_.notify_all();
        }
        return written;
    }

    void end() {
        std::lock_guard<std::mutex> lock(mutex_);
        eof_ = true;
        cvNotEmpty_.notify_all();
    }

    void cancel() {
        std::lock_guard<std::mutex> lock(mutex_);
        cancelled_ = true;
        cvNotEmpty_.notify_all();
        cvNotFull_.notify_all();
    }

    int64_t totalBytes() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return totalBytes_;
    }

    FLAC__StreamDecoderReadStatus flacRead(FLAC__byte out[], size_t* bytes) {
        if (!bytes) return FLAC__STREAM_DECODER_READ_STATUS_ABORT;
        const size_t requested = *bytes;
        if (requested == 0) return FLAC__STREAM_DECODER_READ_STATUS_CONTINUE;

        std::unique_lock<std::mutex> lock(mutex_);
        cvNotEmpty_.wait(lock, [this]() {
            return cancelled_ || eof_ || count_ > 0;
        });

        if (cancelled_) {
            *bytes = 0;
            return FLAC__STREAM_DECODER_READ_STATUS_ABORT;
        }
        if (count_ == 0 && eof_) {
            *bytes = 0;
            return FLAC__STREAM_DECODER_READ_STATUS_END_OF_STREAM;
        }

        size_t take = std::min(requested, count_);
        size_t first = std::min(take, kPipeCapacity - tail_);
        std::memcpy(out, buffer_.data() + tail_, first);
        if (take > first) {
            std::memcpy(out + first, buffer_.data(), take - first);
        }
        tail_ = (tail_ + take) % kPipeCapacity;
        count_ -= take;
        *bytes = take;
        cvNotFull_.notify_all();
        return FLAC__STREAM_DECODER_READ_STATUS_CONTINUE;
    }

    FLAC__bool flacEof() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return (eof_ && count_ == 0) ? 1 : 0;
    }

private:
    mutable std::mutex mutex_;
    std::condition_variable cvNotEmpty_;
    std::condition_variable cvNotFull_;
    std::vector<uint8_t> buffer_;
    size_t head_ = 0;
    size_t tail_ = 0;
    size_t count_ = 0;
    int64_t totalBytes_ = 0;
    bool eof_ = false;
    bool cancelled_ = false;
};

/**
 * Lock-free stereo 4x polyphase True Peak detector for real-time Oboe callback (zero allocations).
 */
struct RtTruePeakMeter {
    static constexpr int kTaps = 8;
    static constexpr int kMask = 7;

    RtTruePeakMeter() {
        for (int p = 0; p < 3; ++p) {
            const double delta = (p + 1) * 0.25;
            double sum = 0.0;
            double tmp[kTaps]{};
            for (int k = 0; k < kTaps; ++k) {
                const double u = static_cast<double>(k) - 3.0 - delta;
                const double s = (std::fabs(u) < 1e-9) ? 1.0 : std::sin(kPi * u) / (kPi * u);
                const double w = 0.54 - 0.46 * std::cos((2.0 * kPi * (u + 4.0)) / 8.0);
                tmp[k] = s * w;
                sum += tmp[k];
            }
            for (int k = 0; k < kTaps; ++k) {
                coeffs[p][k] = static_cast<float>(tmp[k] / sum);
            }
        }
    }

    void reset() noexcept {
        hist.fill({});
        head.fill(0);
    }

    inline float processSample(int ch, float x) noexcept {
        const int c = std::clamp(ch, 0, 1);
        float peak = std::fabs(x);
        int h = (head[c] + 1) & kMask;
        head[c] = h;
        hist[c][h] = x;

        for (int p = 0; p < 3; ++p) {
            float acc = 0.0f;
            for (int k = 0; k < kTaps; ++k) {
                acc += coeffs[p][k] * hist[c][(h - k) & kMask];
            }
            const float a = std::fabs(acc);
            if (a > peak) peak = a;
        }
        return peak;
    }

    std::array<std::array<float, kTaps>, 3> coeffs{};
    std::array<std::array<float, kTaps>, 2> hist{};
    std::array<int, 2> head{};
};

struct TrackSlotState {
    SpscPcmRingBuffer ring;
    UniqueFd fd;
    bool isHttpStream = false;
    HttpBytePipe* httpPipe = nullptr;
    int64_t startSample = 0;
    int64_t endSample = -1;
    std::atomic<float> gainDb{0.0f};

    std::atomic<int32_t> sampleRate{44100};
    std::atomic<int32_t> bitDepth{16};
    std::atomic<int32_t> channels{2};
    std::atomic<int32_t> frameSizeBytes{8};
    std::atomic<int64_t> streamTotalSamples{0};
    std::atomic<int64_t> effectiveTotalSamples{0};
    std::atomic<int32_t> bitrateKbps{0};
    std::atomic<bool> md5Present{false};
    std::atomic<bool> loaded{false};
    std::atomic<bool> headerReady{false};
    std::atomic<bool> decoderEof{false};

    std::atomic<int64_t> playedSamples{0};
    std::atomic<bool> seeking{false};
    std::atomic<bool> abortDecode{false};
    std::atomic<int64_t> pendingSeekSample{-1};
    std::atomic<int32_t> fadeInFramesLeft{0};

    std::atomic<bool> gaplessPending{false};
    std::atomic<int64_t> gaplessTriggerFrame{0};
    int64_t gaplessNextTotalSamples = 0;
    int32_t gaplessNextBitrateKbps = 0;
    float gaplessNextGainDb = 0.0f;
    bool gaplessNextMd5Present = false;

    FLAC__StreamDecoder* decoder = nullptr;
    BufferedFdStream fdStream;
    bool isRawPcmFile = false;
    WavAiffReader pcmReader;
    bool isAlacFile = false;
    AlacReader alacReader;
    bool eofNotified = false;
    int64_t decoderSampleCursor = 0;
    int64_t decoderPushedSinceOrigin = 0;
    std::vector<int32_t> decodeInterleaved;
    std::vector<int32_t> pcmRawScratch;
};

struct QueuedNextTrack {
    UniqueFd fd;
    int64_t startSample = 0;
    int64_t endSample = -1;
    float gainDb = 0.0f;
    bool queued = false;
};

} // namespace

struct BitPerfectPlayerEngine::Impl final
    : public oboe::AudioStreamDataCallback,
      public oboe::AudioStreamErrorCallback {

    Impl()
        : liveHann_(kLiveFftSize),
          liveTimeIn_(kLiveFftSize),
          liveFreqOut_(kLiveFftBins),
          livePower_(kLiveFftBins) {
        const double denom = static_cast<double>(kLiveFftSize - 1);
        for (int i = 0; i < kLiveFftSize; ++i) {
            liveHann_[static_cast<size_t>(i)] =
                static_cast<float>(0.5 * (1.0 - std::cos((2.0 * kPi * i) / denom)));
        }
        liveFftPlan_ = kiss_fftr_alloc(kLiveFftSize, 0, nullptr, nullptr);
    }

    ~Impl() override {
        shutdown();
        if (liveFftPlan_) {
            kiss_fftr_free(liveFftPlan_);
            liveFftPlan_ = nullptr;
        }
    }

    void init() {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        startDecoderThread();
        LOGI("OboeBitPerfectEngine initialized");
    }

    void shutdown() {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        shutdownLocked();
    }

    void configureBitPerfectOutput(
        bool usbConnected,
        bool halBitPerfectActive,
        bool usbPermissionGranted,
        int32_t usbFd,
        int32_t outputDeviceId,
        int32_t sampleRate,
        int32_t bitDepth,
        int32_t formatHint,
        const std::string& dacName) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        const bool deviceChanged =
            (usbConnected_.load() != usbConnected) ||
            (usbPermissionGranted_.load() != usbPermissionGranted) ||
            (usbFd_.load() != usbFd) ||
            (outputDeviceId_.load() != outputDeviceId) ||
            (androidHalActive_.load() != halBitPerfectActive) ||
            (androidHalFormatHint_.load() != formatHint);

        usbConnected_.store(usbConnected, std::memory_order_relaxed);
        androidHalActive_.store(halBitPerfectActive, std::memory_order_relaxed);
        usbPermissionGranted_.store(usbPermissionGranted, std::memory_order_relaxed);
        usbFd_.store(usbFd, std::memory_order_relaxed);
        outputDeviceId_.store(outputDeviceId, std::memory_order_relaxed);
        androidHalRate_.store(sampleRate, std::memory_order_relaxed);
        androidHalBits_.store(bitDepth, std::memory_order_relaxed);
        androidHalFormatHint_.store(formatHint, std::memory_order_relaxed);

        {
            std::lock_guard<std::mutex> lock(deviceMutex_);
            attachedDacName_ = dacName;
        }

        updateActiveTier();
        if (deviceChanged && !isSwitchingTrack_.load(std::memory_order_acquire)) {
            const TrackSlotState& slot = slots_[activeSlotIsB_.load() ? 1 : 0];
            if (slot.loaded.load() && isPlaying_.load()) {
                ensureOboeStreamMatchesActiveSlot();
            }
        }
    }

    void setDefaultStartupVolumePercent(int32_t percent) {
        const int32_t clamped = std::clamp(percent, 5, 100);
        defaultStartupVolumePercent_.store(clamped, std::memory_order_relaxed);
        const float safeDb = (clamped >= 100) ? 0.0f : (static_cast<float>(clamped) - 100.0f) * 0.4f;
        hardwareVolumeDb_.store(safeDb, std::memory_order_relaxed);
    }

    // ---- Track Loading, A/B Dual Slot, Gapless, HTTP Pipe ----

    bool loadAndPlay(int fd) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        if (!loadTrackFdLocked(fd, 0, -1, 0.0f, false)) {
            return false;
        }
        playLocked();
        return true;
    }

    bool loadTrackFd(
        int fd,
        int64_t startSample,
        int64_t endSample,
        float lufsNormalizeGainDb,
        bool isSlotB) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        return loadTrackFdLocked(fd, startSample, endSample, lufsNormalizeGainDb, isSlotB);
    }

    bool loadTrackFdLocked(
        int fd,
        int64_t startSample,
        int64_t endSample,
        float lufsNormalizeGainDb,
        bool isSlotB) {
        if (fd < 0) return false;
        UniqueFd fdOwner(fd);

        const int slotIdx = isSlotB ? 1 : 0;
        const int activeIdx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
        const bool isPrimaryOrActive = (!isSlotB) || (activeIdx == slotIdx);

        // Step 1: Atomic Stop & Oboe Teardown + Decoder Thread Join
        if (isPrimaryOrActive) {
            isPlaying_.store(false, std::memory_order_release);
            isSwitchingTrack_.store(true, std::memory_order_release);
            slots_[0].abortDecode.store(true, std::memory_order_release);
            slots_[1].abortDecode.store(true, std::memory_order_release);
            if (slots_[slotIdx].isHttpStream) {
                httpPipe_.cancel();
            }
            closeOboeStream();
            waitForConsumersExit();
        } else {
            slots_[slotIdx].abortDecode.store(true, std::memory_order_release);
            if (slots_[slotIdx].isHttpStream) {
                httpPipe_.cancel();
            }
        }

        // Join libFLAC decoder thread cleanly before modifying track fd or ring buffer
        stopDecoderThread();

        bool decoderReady = false;

        {
            std::lock_guard<std::mutex> lock(controlMutex_);
            if (!isSlotB) {
                nextTrack_.fd.reset();
                nextTrack_.queued = false;
                activeSlotIsB_.store(false, std::memory_order_release);
            }

            TrackSlotState& slot = slots_[slotIdx];
            slot.seeking.store(true, std::memory_order_release);
            destroyDecoderLocked(slot);
            slot.fdStream.attach(-1);
            slot.fd.reset();

            // Step 2: Zero-fill 4 MB SPSC ring buffer & reset DSP state
            slot.ring.clear();
            slot.decodeInterleaved.clear();
            if (isPrimaryOrActive) {
                rtTruePeak_.reset();
                truePeakLeftDbtp_.store(-96.0f, std::memory_order_relaxed);
                truePeakRightDbtp_.store(-96.0f, std::memory_order_relaxed);
                fftSnapBuf_.fill(0.0f);
                fftSnapCursor_ = 0;
            }

            // Step 3: Seek fresh fd to 0 and init clean FLAC__StreamDecoder for STREAMINFO
            ::lseek(fdOwner.get(), 0, SEEK_SET);
            slot.fd = std::move(fdOwner);
            slot.isHttpStream = false;
            slot.httpPipe = nullptr;
            slot.startSample = std::max<int64_t>(0, startSample);
            slot.endSample = endSample;
            slot.gainDb.store(lufsNormalizeGainDb);
            slot.sampleRate.store(44100);
            slot.bitDepth.store(16);
            slot.channels.store(2);
            slot.frameSizeBytes.store(8); // Canonical Q31 int32_t stereo frame = 8 bytes
            slot.streamTotalSamples.store(0);
            slot.effectiveTotalSamples.store(0);
            slot.bitrateKbps.store(0);
            slot.md5Present.store(false);
            slot.decoderSampleCursor = 0;
            slot.decoderPushedSinceOrigin = 0;
            slot.playedSamples.store(0);
            slot.pendingSeekSample.store(-1);
            slot.decoderEof.store(false);
            slot.eofNotified = false;
            slot.gaplessPending.store(false);
            slot.fadeInFramesLeft.store(64, std::memory_order_relaxed);
            slot.loaded.store(true);
            slot.headerReady.store(false);
            slot.abortDecode.store(false);

            decoderReady = initSlotFdDecoderLocked(slot);
            if (!decoderReady) {
                slot.fdStream.attach(-1);
                slot.fd.reset();
                slot.loaded.store(false);
                slot.seeking.store(false);
            } else {
                // Step 4: Pre-fill >= 32,768 stereo frames (>= 20% of 4 MB ring buffer, up to EOF)
                constexpr size_t kMinPrefillStereoFrames = 32768u;
                const size_t minFramesTarget = std::max<size_t>(
                    kMinPrefillStereoFrames,
                    (SpscPcmRingBuffer::kCapacitySamples / 2u) / 5u);
                const size_t prefillSamplesTarget = minFramesTarget * 2u;

                while (!slot.abortDecode.load() &&
                       !slot.decoderEof.load() &&
                       slot.ring.availableToRead() < prefillSamplesTarget) {
                    if (!processOneDecodeUnit(slot)) {
                        break;
                    }
                }
                slot.seeking.store(false, std::memory_order_release);
            }
        }

        if (!decoderReady) {
            if (isPrimaryOrActive) {
                isSwitchingTrack_.store(false, std::memory_order_release);
            }
            startDecoderThread();
            return false;
        }

        // Step 5: Open a fresh Oboe Exclusive stream matching the new track's sample rate
        if (isPrimaryOrActive) {
            updateActiveTier();
            isSwitchingTrack_.store(false, std::memory_order_release);
            ensureOboeStreamMatchesActiveSlot();
        }

        startDecoderThread();
        decoderCv_.notify_all();
        return true;
    }

    bool queueGaplessNextFd(
        int fd,
        int64_t startSample,
        int64_t endSample,
        float lufsNormalizeGainDb) {
        if (fd < 0) return false;
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        std::lock_guard<std::mutex> lock(controlMutex_);
        nextTrack_.fd.reset(fd);
        nextTrack_.startSample = std::max<int64_t>(0, startSample);
        nextTrack_.endSample = endSample;
        nextTrack_.gainDb = lufsNormalizeGainDb;
        nextTrack_.queued = true;
        decoderCv_.notify_all();
        return true;
    }

    void setActiveAbSlot(bool useSlotB, float targetGainDb) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        const int targetIdx = useSlotB ? 1 : 0;
        const int prevIdx = activeSlotIsB_.load() ? 1 : 0;
        slots_[targetIdx].gainDb.store(targetGainDb);

        if (prevIdx != targetIdx) {
            const bool rateChanged =
                slots_[targetIdx].headerReady.load() &&
                slots_[prevIdx].headerReady.load() &&
                (slots_[targetIdx].sampleRate.load() != slots_[prevIdx].sampleRate.load() ||
                 slots_[targetIdx].bitDepth.load() != slots_[prevIdx].bitDepth.load());
            activeSlotIsB_.store(useSlotB, std::memory_order_release);
            if (rateChanged) {
                reconfigureActiveOutputBackend();
            }
        }
    }

    bool startStreamSession(int64_t totalBytes, float lufsNormalizeGainDb) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        startDecoderThread();
        const int slotIdx = activeSlotIsB_.load() ? 1 : 0;
        slots_[slotIdx].abortDecode.store(true);
        httpPipe_.cancel();

        {
            std::lock_guard<std::mutex> lock(controlMutex_);
            TrackSlotState& slot = slots_[slotIdx];
            slot.seeking.store(true);
            destroyDecoderLocked(slot);
            slot.fdStream.attach(-1);
            slot.ring.clear();
            slot.fd.reset();
            slot.isHttpStream = true;
            slot.httpPipe = &httpPipe_;
            slot.startSample = 0;
            slot.endSample = -1;
            slot.gainDb.store(lufsNormalizeGainDb);
            slot.frameSizeBytes.store(8);
            slot.playedSamples.store(0);
            slot.pendingSeekSample.store(-1);
            slot.decoderEof.store(false);
            slot.eofNotified = false;
            slot.gaplessPending.store(false);
            slot.headerReady.store(false);
            slot.loaded.store(true);
            slot.abortDecode.store(false);

            httpPipe_.start(totalBytes);
            if (!initSlotHttpDecoderLocked(slot)) {
                slot.loaded.store(false);
                slot.seeking.store(false);
                return false;
            }
            slot.seeking.store(false);
        }
        decoderCv_.notify_all();
        return true;
    }

    int32_t pushStreamChunk(const uint8_t* data, int32_t length) {
        return httpPipe_.push(data, length);
    }

    void endStreamSession() {
        httpPipe_.end();
        decoderCv_.notify_all();
    }

    // ---- Transport ----

    void play() {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        playLocked();
    }

    void pause() {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        pauseLocked();
    }

    void stop() {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        stopLocked();
    }

    void seekToSample(int64_t sampleFrame) {
        std::lock_guard<std::recursive_mutex> engLock(engineMutex_);
        seekToSampleLocked(sampleFrame);
    }

    // ---- Telemetry & 512-Bin Live FFT ----

    bool pollTelemetry(PlaybackTelemetryNative& out, float* outFftBins512) {
        const int idx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
        const TrackSlotState& slot = slots_[idx];

        const int32_t sr = std::max(1, slot.sampleRate.load(std::memory_order_relaxed));
        const int64_t posSamples = slot.playedSamples.load(std::memory_order_relaxed);
        const int64_t totSamples = slot.effectiveTotalSamples.load(std::memory_order_relaxed);
        const float gainDb = slot.gainDb.load(std::memory_order_relaxed);

        out.isPlaying = isPlaying_.load(std::memory_order_relaxed) ? 1 : 0;
        out.sampleRate = sr;
        out.bitDepth = slot.bitDepth.load(std::memory_order_relaxed);
        out.channels = slot.channels.load(std::memory_order_relaxed);
        out.bitrateKbps = slot.bitrateKbps.load(std::memory_order_relaxed);
        out.activeTier = activeTier_.load(std::memory_order_relaxed);
        out.dacLocked = dacLocked_.load(std::memory_order_relaxed) ? 1 : 0;
        out.hwVolumeSupported = usbConnected_.load(std::memory_order_relaxed) ? 1 : 0;
        out.sourceMd5Verified = slot.md5Present.load(std::memory_order_relaxed) ? 1 : 0;
        out.activeSlotIsB = idx;
        out.dspBypassed = (std::fabs(gainDb) < 0.01f) ? 1 : 0;
        out.oboeExclusive = oboeIsExclusive_.load(std::memory_order_relaxed) ? 1 : 0;
        out.oboeFormatCode = oboeActualFormatCode_.load(std::memory_order_relaxed);
        out.oboeSampleRate = oboeActualSampleRate_.load(std::memory_order_relaxed);
        out.oboeFramesPerBurst = oboeFramesPerBurst_.load(std::memory_order_relaxed);
        out.halMixerBitPerfect = androidHalActive_.load(std::memory_order_relaxed) ? 1 : 0;

        out.positionSamples = posSamples;
        out.totalSamples = totSamples;
        out.positionMs = (posSamples * 1000LL) / sr;
        out.durationMs = (totSamples * 1000LL) / sr;

        out.bufferHealthPct = slot.ring.fillPercent();
        out.truePeakLeftDbtp = truePeakLeftDbtp_.load(std::memory_order_relaxed);
        out.truePeakRightDbtp = truePeakRightDbtp_.load(std::memory_order_relaxed);
        out.hardwareVolumeDb = hardwareVolumeDb_.load(std::memory_order_relaxed);
        out.lufsNormalizeGainDb = gainDb;
        out.gaplessTransitionSeq = gaplessTransitionSeq_.load(std::memory_order_acquire);
        out.naturalEofSeq = naturalEofSeq_.load(std::memory_order_acquire);

        if (outFftBins512 && liveFftPlan_) {
            if (out.isPlaying == 0) {
                std::fill_n(outFftBins512, 512, -120.0f);
            } else {
                std::array<float, kLiveFftSize> snap{};
                for (int attempt = 0; attempt < 4; ++attempt) {
                    uint32_t s1 = fftSnapSeq_.load(std::memory_order_acquire);
                    if (s1 & 1u) continue;
                    std::memcpy(snap.data(), fftSnapBuf_.data(), sizeof(snap));
                    uint32_t s2 = fftSnapSeq_.load(std::memory_order_acquire);
                    if (s1 == s2) break;
                }

                simd::applyWindow(snap.data(), liveHann_.data(), liveTimeIn_.data(), kLiveFftSize);
                kiss_fftr(liveFftPlan_, liveTimeIn_.data(), liveFreqOut_.data());

                const float invNormSq = 1.0f / ((kLiveFftSize * 0.25f) * (kLiveFftSize * 0.25f));
                simd::computeNormalizedPowerSpectrum(
                    liveFreqOut_.data(), livePower_.data(), kLiveFftBins, invNormSq);

                for (int i = 0; i < 512; ++i) {
                    float p = livePower_[static_cast<size_t>(i + 1)];
                    outFftBins512[i] = std::max(-120.0f, 10.0f * std::log10(std::max(p, 1e-12f)));
                }
            }
        }
        return true;
    }

    std::string getAttachedDacName() const {
        {
            std::lock_guard<std::mutex> lock(deviceMutex_);
            if (!attachedDacName_.empty()) {
                return attachedDacName_;
            }
        }
        if (androidHalActive_.load()) {
            return "Android 14+ Bit-Perfect USB HAL";
        }
        return "Oboe Exclusive";
    }

    // ---- Oboe AudioStreamDataCallback ----

    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* stream, void* audioData, int32_t numFrames) override {
        thread_local bool rtElevated = false;
        if (!rtElevated) {
            elevateRealtimeAudioThread("Oboe-Exclusive-RT");
            rtElevated = true;
        }

        const int channels = std::max(1, stream->getChannelCount());
        const oboe::AudioFormat fmt = stream->getFormat();
        const int32_t totalSamples = numFrames * channels;

        if (!isPlaying_.load(std::memory_order_relaxed) ||
            isSwitchingTrack_.load(std::memory_order_acquire)) {
            writeSilenceOboe(audioData, totalSamples, fmt);
            return oboe::DataCallbackResult::Continue;
        }

        int32_t framesLeft = numFrames;
        int32_t frameOffset = 0;
        std::array<int32_t, 512 * kMaxRenderChannels> chunkBuf{};

        while (framesLeft > 0) {
            const int32_t batchFrames = std::min(framesLeft, 512);
            const size_t readCount = renderFramesFromActiveSlot(
                chunkBuf.data(), static_cast<size_t>(batchFrames), channels);

            packOboeSamples(
                chunkBuf.data(),
                audioData,
                frameOffset * channels,
                batchFrames * channels,
                fmt,
                activeSlotBitDepth(),
                activeSlotLinearGain(),
                readCount > 0);

            framesLeft -= batchFrames;
            frameOffset += batchFrames;
        }

        return oboe::DataCallbackResult::Continue;
    }

    void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override {
        LOGW("Oboe stream error after close: %s", oboe::convertToText(error));
        dacLocked_.store(false);
        if (isPlaying_.load(std::memory_order_acquire) &&
            !isSwitchingTrack_.load(std::memory_order_acquire)) {
            ensureOboeStreamMatchesActiveSlot();
        }
    }

private:
    int32_t activeSlotBitDepth() const noexcept {
        const int idx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
        return std::clamp<int32_t>(slots_[idx].bitDepth.load(std::memory_order_relaxed), 8, 32);
    }

    static float bitDepthScaleDivisor(int32_t bitDepth) noexcept {
        if (bitDepth <= 16) return 32768.0f;      // 2^15 for 16-bit PCM
        if (bitDepth <= 24) return 8388608.0f;    // 2^23 for 24-bit PCM (never 2^31!)
        return 2147483648.0f;                     // 2^31 for 32-bit PCM
    }

    float activeSlotLinearGain() const noexcept {
        const int idx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
        const float gainDb = slots_[idx].gainDb.load(std::memory_order_relaxed);
        if (std::fabs(gainDb) < 0.01f) return 1.0f;
        return std::pow(10.0f, gainDb / 20.0f);
    }

    size_t renderFramesFromActiveSlot(int32_t* outInterleaved, size_t numFrames, int channels) noexcept {
        struct ConsumerScopeGuard {
            std::atomic<int32_t>& counter;
            explicit ConsumerScopeGuard(std::atomic<int32_t>& c) noexcept : counter(c) {
                counter.fetch_add(1, std::memory_order_acq_rel);
            }
            ~ConsumerScopeGuard() {
                counter.fetch_sub(1, std::memory_order_release);
            }
        } guard(activeConsumerCount_);

        const int idx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
        TrackSlotState& slot = slots_[idx];
        const size_t outCh = static_cast<size_t>(std::max(1, channels));
        const size_t totalSamples = numFrames * outCh;

        if (isSwitchingTrack_.load(std::memory_order_acquire) ||
            !slot.loaded.load(std::memory_order_acquire) ||
            slot.seeking.load(std::memory_order_acquire)) {
            std::fill_n(outInterleaved, totalSamples, 0);
            decayPeakMeters();
            return 0;
        }

        constexpr size_t kRingCh = 2;
        const size_t availFrames = slot.ring.availableToRead() / kRingCh;
        const size_t framesToRead = std::min(numFrames, availFrames);
        size_t gotSamples = 0;
        size_t framesRead = 0;

        if (framesToRead > 0) {
            if (outCh == kRingCh) {
                gotSamples = slot.ring.read(outInterleaved, framesToRead * kRingCh);
                framesRead = gotSamples / kRingCh;
            } else {
                std::array<int32_t, 512 * kRingCh> tmpSrc{};
                const size_t clampedFrames = std::min(framesToRead, size_t(512));
                const size_t srcGot = slot.ring.read(tmpSrc.data(), clampedFrames * kRingCh);
                framesRead = srcGot / kRingCh;
                for (size_t f = 0; f < framesRead; ++f) {
                    for (size_t c = 0; c < outCh; ++c) {
                        outInterleaved[f * outCh + c] = tmpSrc[f * kRingCh + (c % kRingCh)];
                    }
                }
                gotSamples = framesRead * outCh;
            }
        }
        if (gotSamples < totalSamples) {
            std::fill_n(outInterleaved + gotSamples, totalSamples - gotSamples, 0);
        }

        if (framesRead > 0) {
            int32_t fadeLeft = slot.fadeInFramesLeft.load(std::memory_order_relaxed);
            if (fadeLeft > 0) {
                const int32_t totalFade = 64;
                const size_t applyFrames = std::min(framesRead, static_cast<size_t>(fadeLeft));
                for (size_t f = 0; f < applyFrames; ++f) {
                    const float ramp = static_cast<float>(totalFade - fadeLeft + 1 + static_cast<int32_t>(f)) /
                                       static_cast<float>(totalFade);
                    for (size_t c = 0; c < outCh; ++c) {
                        outInterleaved[f * outCh + c] = static_cast<int32_t>(
                            static_cast<float>(outInterleaved[f * outCh + c]) * ramp);
                    }
                }
                slot.fadeInFramesLeft.store(
                    std::max(0, fadeLeft - static_cast<int32_t>(applyFrames)),
                    std::memory_order_relaxed);
            }

            int64_t prevPos = slot.playedSamples.fetch_add(
                static_cast<int64_t>(framesRead), std::memory_order_relaxed);
            int64_t newPos = prevPos + static_cast<int64_t>(framesRead);
            if (slot.gaplessPending.load(std::memory_order_acquire) &&
                newPos >= slot.gaplessTriggerFrame.load(std::memory_order_relaxed)) {
                int64_t overshoot = newPos - slot.gaplessTriggerFrame.load(std::memory_order_relaxed);
                slot.effectiveTotalSamples.store(slot.gaplessNextTotalSamples, std::memory_order_relaxed);
                slot.bitrateKbps.store(slot.gaplessNextBitrateKbps, std::memory_order_relaxed);
                slot.gainDb.store(slot.gaplessNextGainDb, std::memory_order_relaxed);
                slot.md5Present.store(slot.gaplessNextMd5Present, std::memory_order_relaxed);
                slot.playedSamples.store(overshoot, std::memory_order_relaxed);
                slot.gaplessPending.store(false, std::memory_order_release);
                gaplessTransitionSeq_.fetch_add(1, std::memory_order_release);
            }
        }

        const int32_t slotBps = std::clamp<int32_t>(slot.bitDepth.load(std::memory_order_relaxed), 8, 32);
        const float kInvFullScale = 1.0f / bitDepthScaleDivisor(slotBps);
        const float linGain = activeSlotLinearGain();

        float maxTpL = 0.0f;
        float maxTpR = 0.0f;

        uint32_t seq = fftSnapSeq_.load(std::memory_order_relaxed);
        fftSnapSeq_.store(seq + 1u, std::memory_order_release);

        for (size_t f = 0; f < numFrames; ++f) {
            const float xL = static_cast<float>(outInterleaved[f * static_cast<size_t>(channels)]) *
                             kInvFullScale * linGain;
            const float xR = (channels >= 2)
                ? static_cast<float>(outInterleaved[f * static_cast<size_t>(channels) + 1]) *
                  kInvFullScale * linGain
                : xL;

            const float tpL = rtTruePeak_.processSample(0, xL);
            const float tpR = rtTruePeak_.processSample(1, xR);
            if (tpL > maxTpL) maxTpL = tpL;
            if (tpR > maxTpR) maxTpR = tpR;

            fftSnapBuf_[fftSnapCursor_] = 0.5f * (xL + xR);
            fftSnapCursor_ = (fftSnapCursor_ + 1u) % kLiveFftSize;
        }

        fftSnapSeq_.store(seq + 2u, std::memory_order_release);

        const float dbL = 20.0f * std::log10(std::max(maxTpL, 1e-5f));
        const float dbR = 20.0f * std::log10(std::max(maxTpR, 1e-5f));
        const float prevL = truePeakLeftDbtp_.load(std::memory_order_relaxed);
        const float prevR = truePeakRightDbtp_.load(std::memory_order_relaxed);
        truePeakLeftDbtp_.store(std::max(dbL, prevL - 1.5f), std::memory_order_relaxed);
        truePeakRightDbtp_.store(std::max(dbR, prevR - 1.5f), std::memory_order_relaxed);

        return framesRead;
    }

    void decayPeakMeters() noexcept {
        truePeakLeftDbtp_.store(
            std::max(-96.0f, truePeakLeftDbtp_.load(std::memory_order_relaxed) - 1.5f),
            std::memory_order_relaxed);
        truePeakRightDbtp_.store(
            std::max(-96.0f, truePeakRightDbtp_.load(std::memory_order_relaxed) - 1.5f),
            std::memory_order_relaxed);
    }

    static void writeSilenceOboe(void* audioData, int32_t count, oboe::AudioFormat fmt) noexcept {
        if (fmt == oboe::AudioFormat::I16) {
            std::memset(audioData, 0, static_cast<size_t>(count) * 2);
        } else if (fmt == oboe::AudioFormat::I24) {
            std::memset(audioData, 0, static_cast<size_t>(count) * 3);
        } else {
            std::memset(audioData, 0, static_cast<size_t>(count) * 4);
        }
    }

    static void packOboeSamples(
        const int32_t* src,
        void* dstBase,
        int32_t dstSampleOffset,
        int32_t count,
        oboe::AudioFormat fmt,
        int32_t srcBitDepth,
        float linearGain,
        bool hasData) noexcept {
        if (!hasData) {
            if (fmt == oboe::AudioFormat::I16) {
                std::memset(static_cast<int16_t*>(dstBase) + dstSampleOffset, 0, static_cast<size_t>(count) * 2);
            } else if (fmt == oboe::AudioFormat::I24) {
                std::memset(static_cast<uint8_t*>(dstBase) + dstSampleOffset * 3, 0, static_cast<size_t>(count) * 3);
            } else {
                std::memset(static_cast<int32_t*>(dstBase) + dstSampleOffset, 0, static_cast<size_t>(count) * 4);
            }
            return;
        }

        const bool bypass = (std::fabs(linearGain - 1.0f) < 1e-4f);
        const int32_t bps = std::clamp<int32_t>(srcBitDepth, 8, 32);

        if (fmt == oboe::AudioFormat::I16) {
            int16_t* dst = static_cast<int16_t*>(dstBase) + dstSampleOffset;
            const int rShift = (bps > 16) ? (bps - 16) : 0;
            const int lShift = (bps < 16) ? (16 - bps) : 0;
            if (bypass) {
                for (int32_t i = 0; i < count; ++i) {
                    const int32_t s = (lShift > 0)
                        ? static_cast<int32_t>(static_cast<uint32_t>(src[i]) << lShift)
                        : (src[i] >> rShift);
                    dst[i] = static_cast<int16_t>(std::clamp<int32_t>(s, -32768, 32767));
                }
            } else {
                const double normTo16 = 32768.0 / static_cast<double>(bitDepthScaleDivisor(bps));
                for (int32_t i = 0; i < count; ++i) {
                    const double scaled = static_cast<double>(src[i]) * normTo16 * static_cast<double>(linearGain);
                    dst[i] = static_cast<int16_t>(
                        std::clamp<int32_t>(static_cast<int32_t>(std::llround(scaled)), -32768, 32767));
                }
            }
        } else if (fmt == oboe::AudioFormat::I24) {
            // Direct 24-bit packed integer PCM with ZERO floating-point conversion when bypass
            uint8_t* dst = static_cast<uint8_t*>(dstBase) + dstSampleOffset * 3;
            const int lShift = (bps < 24) ? (24 - bps) : 0;
            const int rShift = (bps > 24) ? (bps - 24) : 0;
            const double normTo24 = 8388608.0 / static_cast<double>(bitDepthScaleDivisor(bps));
            for (int32_t i = 0; i < count; ++i) {
                int32_t v24;
                if (bypass) {
                    v24 = (lShift > 0)
                        ? static_cast<int32_t>(static_cast<uint32_t>(src[i]) << lShift)
                        : (src[i] >> rShift);
                    v24 = std::clamp<int32_t>(v24, -8388608, 8388607);
                } else {
                    const double scaled = static_cast<double>(src[i]) * normTo24 * static_cast<double>(linearGain);
                    v24 = static_cast<int32_t>(std::clamp(std::llround(scaled), -8388608LL, 8388607LL));
                }
                const uint32_t u = static_cast<uint32_t>(v24);
                dst[i * 3 + 0] = static_cast<uint8_t>(u & 0xFFu);
                dst[i * 3 + 1] = static_cast<uint8_t>((u >> 8) & 0xFFu);
                dst[i * 3 + 2] = static_cast<uint8_t>((u >> 16) & 0xFFu);
            }
        } else if (fmt == oboe::AudioFormat::I32) {
            // Direct integer PCM (sample << 8 for 24-bit, sample << 16 for 16-bit) with ZERO float conversion
            int32_t* dst = static_cast<int32_t*>(dstBase) + dstSampleOffset;
            const int shiftTo32 = 32 - bps;
            if (bypass) {
                for (int32_t i = 0; i < count; ++i) {
                    dst[i] = static_cast<int32_t>(static_cast<uint32_t>(src[i]) << shiftTo32);
                }
            } else {
                const double scaleTo32 = 2147483648.0 / static_cast<double>(bitDepthScaleDivisor(bps));
                for (int32_t i = 0; i < count; ++i) {
                    const double scaled = static_cast<double>(src[i]) * scaleTo32 * static_cast<double>(linearGain);
                    dst[i] = static_cast<int32_t>(std::clamp(scaled, -2147483648.0, 2147483647.0));
                }
            }
        } else { // Float: strictly divide by exact bit-depth divisor (never / 2^31 for 24-bit!)
            float* dst = static_cast<float*>(dstBase) + dstSampleOffset;
            const float invScale = linearGain / bitDepthScaleDivisor(bps);
            for (int32_t i = 0; i < count; ++i) {
                dst[i] = static_cast<float>(src[i]) * invScale;
            }
        }
    }

    // ---- Oboe Exclusive + Android Bit-Perfect HAL Management ----

    void updateActiveTier() {
        if (usbConnected_.load() && usbPermissionGranted_.load() &&
            (androidHalActive_.load() || oboeIsExclusive_.load() || usbFd_.load() >= 0)) {
            activeTier_.store(static_cast<int32_t>(PlaybackTierNative::USB_UAC2_EXCLUSIVE));
        } else if (androidHalActive_.load() || usbConnected_.load()) {
            activeTier_.store(static_cast<int32_t>(PlaybackTierNative::ANDROID_BIT_PERFECT_HAL));
        } else {
            activeTier_.store(static_cast<int32_t>(PlaybackTierNative::OBOE_EXCLUSIVE_FALLBACK));
        }
    }

    void reconfigureActiveOutputBackend() {
        updateActiveTier();
        if (!isSwitchingTrack_.load(std::memory_order_acquire)) {
            ensureOboeStreamMatchesActiveSlot();
        }
    }

    void closeOboeStream() {
        std::lock_guard<std::mutex> lock(oboeMutex_);
        if (oboeStream_) {
            oboeStream_->requestStop();
            oboeStream_->close();
            oboeStream_.reset();
        }
        oboeConfiguredBits_ = 0;
        oboeConfiguredDeviceId_ = -1;
        oboeConfiguredFmtHint_ = -1;
        oboeIsExclusive_.store(false, std::memory_order_relaxed);
        oboeActualFormatCode_.store(0, std::memory_order_relaxed);
        oboeActualSampleRate_.store(0, std::memory_order_relaxed);
        oboeFramesPerBurst_.store(0, std::memory_order_relaxed);
        dacLocked_.store(false);
    }

    static oboe::AudioFormat mapFormatHint(int32_t hint) noexcept {
        switch (hint) {
            case 1: return oboe::AudioFormat::I16;
            case 2: return oboe::AudioFormat::I24;
            case 3: return oboe::AudioFormat::I32;
            case 4: return oboe::AudioFormat::Float;
            default: return oboe::AudioFormat::I32;
        }
    }

    static int32_t oboeFormatToCode(oboe::AudioFormat fmt) noexcept {
        switch (fmt) {
            case oboe::AudioFormat::I16: return 1;
            case oboe::AudioFormat::I24: return 2;
            case oboe::AudioFormat::I32: return 3;
            case oboe::AudioFormat::Float: return 4;
            default: return 0;
        }
    }

    void ensureOboeStreamMatchesActiveSlot() {
        const TrackSlotState& slot = slots_[activeSlotIsB_.load() ? 1 : 0];
        const int32_t targetRate = slot.headerReady.load()
            ? slot.sampleRate.load()
            : (androidHalRate_.load() > 0 ? androidHalRate_.load() : 44100);
        const int32_t targetBits = slot.headerReady.load()
            ? slot.bitDepth.load()
            : (androidHalBits_.load() > 0 ? androidHalBits_.load() : 16);
        constexpr int32_t targetCh = 2;
        const int32_t targetDevId = usbConnected_.load() ? outputDeviceId_.load() : 0;
        const int32_t fmtHint = androidHalFormatHint_.load();

        std::lock_guard<std::mutex> lock(oboeMutex_);
        if (oboeStream_ &&
            oboeStream_->getState() != oboe::StreamState::Closed &&
            oboeStream_->getSampleRate() == targetRate &&
            oboeStream_->getChannelCount() == targetCh &&
            oboeConfiguredBits_ == targetBits &&
            oboeConfiguredDeviceId_ == targetDevId &&
            oboeConfiguredFmtHint_ == fmtHint) {
            return;
        }

        if (oboeStream_) {
            oboeStream_->requestStop();
            oboeStream_->close();
            oboeStream_.reset();
            oboeConfiguredBits_ = 0;
            oboeConfiguredDeviceId_ = -1;
            oboeConfiguredFmtHint_ = -1;
            oboeIsExclusive_.store(false, std::memory_order_relaxed);
            oboeActualFormatCode_.store(0, std::memory_order_relaxed);
            oboeActualSampleRate_.store(0, std::memory_order_relaxed);
            oboeFramesPerBurst_.store(0, std::memory_order_relaxed);
        }

        auto tryOpen = [&](oboe::SharingMode sharing,
                           oboe::PerformanceMode perf,
                           oboe::AudioFormat fmt,
                           int32_t sr,
                           bool bindDev) -> oboe::Result {
            oboe::AudioStreamBuilder builder;
            builder.setDirection(oboe::Direction::Output)
                ->setPerformanceMode(perf)
                ->setSharingMode(sharing)
                ->setUsage(oboe::Usage::Media)
                ->setContentType(oboe::ContentType::Music)
                ->setInputPreset(oboe::InputPreset::Unprocessed)
                ->setSpatializationBehavior(oboe::SpatializationBehavior::Never)
                ->setIsContentSpatialized(false)
                ->setChannelCount(targetCh)
                ->setFormat(fmt)
                ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::None)
                ->setDataCallback(this)
                ->setErrorCallback(this);
            if (sr > 0) {
                builder.setSampleRate(sr);
            }
            if (bindDev && targetDevId > 0) {
                builder.setDeviceId(targetDevId);
            }
            return builder.openStream(oboeStream_);
        };

        oboe::Result r = oboe::Result::ErrorInternal;
        const bool halActive = androidHalActive_.load();
        const oboe::AudioFormat halFmt = mapFormatHint(fmtHint);

        // 1. If Android 14+ Bit-Perfect HAL selected an exact integer/float format, request
        //    Exclusive + LowLatency with that EXACT format first so mixer DRC/Dirac/SRC bypasses.
        if (halActive && fmtHint > 0) {
            r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, halFmt, targetRate, true);
        }

        // 2. Try Direct Integer PCM Exclusive + LowLatency (zero floating-point conversion)
        if (r != oboe::Result::OK) {
            if (targetBits >= 24) {
                r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::I32, targetRate, true);
                if (r != oboe::Result::OK) {
                    r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::I24, targetRate, true);
                }
            } else {
                r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::I16, targetRate, true);
                if (r != oboe::Result::OK) {
                    r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::I32, targetRate, true);
                }
            }
        }

        // 3. Exclusive + Float fallback
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::Float, targetRate, true);
        }

        // 4. Some Snapdragon/Android USB HALs expose Exclusive direct without Fast/LowLatency flag
        if (r != oboe::Result::OK && halActive && fmtHint > 0) {
            r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::None, halFmt, targetRate, true);
        }
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::None, oboe::AudioFormat::I32, targetRate, true);
        }

        // 5. Android 14 MIXER_BEHAVIOR_BIT_PERFECT direct Shared path matching negotiated HAL format
        if (r != oboe::Result::OK && halActive && fmtHint > 0) {
            r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::LowLatency, halFmt, targetRate, true);
            if (r != oboe::Result::OK) {
                r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::None, halFmt, targetRate, true);
            }
        }

        // 6. General Shared / Default Device Fallbacks
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::I32, targetRate, true);
        }
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::Float, targetRate, true);
        }
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Exclusive, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::Float, targetRate, false);
        }
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::Float, targetRate, false);
        }
        if (r != oboe::Result::OK) {
            r = tryOpen(oboe::SharingMode::Shared, oboe::PerformanceMode::LowLatency, oboe::AudioFormat::Float, 0, false);
        }

        if (r == oboe::Result::OK && oboeStream_) {
            oboeConfiguredBits_ = targetBits;
            oboeConfiguredDeviceId_ = targetDevId;
            oboeConfiguredFmtHint_ = fmtHint;

            const int32_t burst = oboeStream_->getFramesPerBurst();
            const int32_t cap = oboeStream_->getBufferCapacityInFrames();
            if (burst > 0 && cap > 0) {
                oboeStream_->setBufferSizeInFrames(std::min(cap, burst * 4));
            }

            const bool actualExclusive = (oboeStream_->getSharingMode() == oboe::SharingMode::Exclusive);
            const int32_t actualSr = oboeStream_->getSampleRate();
            const int32_t actualFmtCode = oboeFormatToCode(oboeStream_->getFormat());
            oboeIsExclusive_.store(actualExclusive, std::memory_order_relaxed);
            oboeActualFormatCode_.store(actualFmtCode, std::memory_order_relaxed);
            oboeActualSampleRate_.store(actualSr, std::memory_order_relaxed);
            oboeFramesPerBurst_.store(burst, std::memory_order_relaxed);

            const bool rateMatched = (actualSr == targetRate);
            dacLocked_.store(
                usbConnected_.load() &&
                usbPermissionGranted_.load() &&
                rateMatched &&
                (actualExclusive || androidHalActive_.load()));
            updateActiveTier();

            if (isPlaying_.load(std::memory_order_acquire) &&
                !isSwitchingTrack_.load(std::memory_order_acquire)) {
                oboeStream_->requestStart();
            }
            LOGI("Opened Oboe stream: dev=%d, usbFd=%d, usbPerm=%d, %d Hz, %d ch, burst=%d, fmt=%s, sharing=%s, bitPerfectHal=%d",
                 oboeStream_->getDeviceId(),
                 usbFd_.load(),
                 usbPermissionGranted_.load() ? 1 : 0,
                 actualSr,
                 oboeStream_->getChannelCount(),
                 burst,
                 oboe::convertToText(oboeStream_->getFormat()),
                 oboe::convertToText(oboeStream_->getSharingMode()),
                 androidHalActive_.load() ? 1 : 0);
        } else {
            LOGE("Failed to open Oboe output stream: %s", oboe::convertToText(r));
            oboeIsExclusive_.store(false, std::memory_order_relaxed);
            oboeActualFormatCode_.store(0, std::memory_order_relaxed);
            oboeActualSampleRate_.store(0, std::memory_order_relaxed);
            oboeFramesPerBurst_.store(0, std::memory_order_relaxed);
            dacLocked_.store(false);
        }
    }

    // ---- Decoder Thread ----

    static void slotMetaCb(
        const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
        auto* slot = static_cast<TrackSlotState*>(data);
        if (meta->type == FLAC__METADATA_TYPE_STREAMINFO && !slot->headerReady.load()) {
            const auto& si = meta->data.stream_info;
            slot->sampleRate.store(static_cast<int32_t>(si.sample_rate));
            slot->channels.store(static_cast<int32_t>(si.channels));
            slot->bitDepth.store(static_cast<int32_t>(si.bits_per_sample));
            slot->frameSizeBytes.store(8);
            slot->streamTotalSamples.store(static_cast<int64_t>(si.total_samples));

            bool hasMd5 = false;
            for (int i = 0; i < 16; ++i) {
                if (si.md5sum[i] != 0) {
                    hasMd5 = true;
                    break;
                }
            }
            slot->md5Present.store(hasMd5);

            int64_t endS = slot->endSample;
            if (endS <= 0 || (si.total_samples > 0 && endS > static_cast<int64_t>(si.total_samples))) {
                endS = static_cast<int64_t>(si.total_samples);
            }
            slot->endSample = endS;
            int64_t eff = (endS > slot->startSample) ? (endS - slot->startSample) : 0;
            slot->effectiveTotalSamples.store(eff);

            if (eff > 0 && si.sample_rate > 0) {
                int64_t durMs = (eff * 1000LL) / static_cast<int64_t>(si.sample_rate);
                if (durMs > 0) {
                    uint64_t byteLen = 0;
                    if (!slot->isHttpStream) {
                        byteLen = slot->fdStream.fileSize();
                    } else if (slot->httpPipe && slot->httpPipe->totalBytes() > 0) {
                        byteLen = static_cast<uint64_t>(slot->httpPipe->totalBytes());
                    }
                    if (byteLen > 0) {
                        slot->bitrateKbps.store(
                            static_cast<int32_t>((byteLen * 8ULL) / static_cast<uint64_t>(durMs)));
                    }
                }
            }
            slot->headerReady.store(true);
        }
    }

    static void slotErrCb(const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void*) {}

    static FLAC__StreamDecoderWriteStatus slotWriteCb(
        const FLAC__StreamDecoder*,
        const FLAC__Frame* frame,
        const FLAC__int32* const buffer[],
        void* data) {
        auto* slot = static_cast<TrackSlotState*>(data);
        if (!slot->headerReady.load()) {
            FLAC__StreamMetadata synth{};
            synth.type = FLAC__METADATA_TYPE_STREAMINFO;
            synth.data.stream_info.sample_rate = frame->header.sample_rate;
            synth.data.stream_info.channels = frame->header.channels;
            synth.data.stream_info.bits_per_sample = frame->header.bits_per_sample;
            synth.data.stream_info.total_samples = 0;
            slotMetaCb(nullptr, &synth, data);
        }

        const int64_t frameStart =
            (frame->header.number_type == FLAC__FRAME_NUMBER_TYPE_SAMPLE_NUMBER)
                ? static_cast<int64_t>(frame->header.number.sample_number)
                : slot->decoderSampleCursor;
        const int64_t blockSize = static_cast<int64_t>(frame->header.blocksize);
        const int64_t frameEnd = frameStart + blockSize;
        slot->decoderSampleCursor = frameEnd;

        const int64_t sliceMin = slot->startSample;
        const int64_t sliceMax = (slot->endSample > 0) ? slot->endSample : INT64_MAX;

        if (frameEnd <= sliceMin) {
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        }
        if (frameStart >= sliceMax) {
            slot->decoderEof.store(true);
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        }

        const int64_t beginOff = std::max(frameStart, sliceMin) - frameStart;
        const int64_t endOff = std::min(frameEnd, sliceMax) - frameStart;
        const int64_t sliceFrames = endOff - beginOff;
        if (sliceFrames <= 0) {
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        }

        // Store raw sign-extended libFLAC integers cleanly in SPSC ring buffer (unattenuated):
        // 16-bit: [-32768, 32767], 24-bit: [-8388608, 8388607], 32-bit: [INT32_MIN, INT32_MAX].
        const int srcCh = static_cast<int>(frame->header.channels);
        const int32_t slotBps = std::clamp<int32_t>(slot->bitDepth.load(std::memory_order_relaxed), 8, 32);
        const int32_t frameBps = std::clamp<int32_t>(
            static_cast<int32_t>(frame->header.bits_per_sample), 8, 32);
        const int relShift = slotBps - frameBps;
        constexpr size_t kRingCh = 2;
        const size_t totalSamples = static_cast<size_t>(sliceFrames) * kRingCh;
        slot->decodeInterleaved.resize(totalSamples);

        auto normToSlotBps = [relShift](FLAC__int32 s) noexcept -> int32_t {
            if (relShift == 0) return static_cast<int32_t>(s);
            if (relShift > 0) return static_cast<int32_t>(static_cast<uint32_t>(s) << relShift);
            return static_cast<int32_t>(s >> (-relShift));
        };

        size_t pos = 0;
        if (srcCh <= 1) {
            for (int64_t i = beginOff; i < endOff; ++i) {
                const int32_t v = normToSlotBps(buffer[0][i]);
                slot->decodeInterleaved[pos++] = v;
                slot->decodeInterleaved[pos++] = v;
            }
        } else {
            for (int64_t i = beginOff; i < endOff; ++i) {
                slot->decodeInterleaved[pos++] = normToSlotBps(buffer[0][i]);
                slot->decodeInterleaved[pos++] = normToSlotBps(buffer[1][i]);
            }
        }

        size_t written = 0;
        while (written < totalSamples) {
            if (slot->abortDecode.load() || !slot->loaded.load()) {
                return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
            }
            if (slot->pendingSeekSample.load() >= 0) {
                return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
            }
            const size_t availAligned = (slot->ring.availableToWrite() / kRingCh) * kRingCh;
            const size_t want = std::min(totalSamples - written, availAligned);
            size_t n = (want > 0) ? slot->ring.write(slot->decodeInterleaved.data() + written, want) : 0;
            written += n;
            if (written < totalSamples) {
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
            }
        }
        slot->decoderPushedSinceOrigin += sliceFrames;

        if (frameEnd >= sliceMax) {
            slot->decoderEof.store(true);
        }
        return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
    }

    static FLAC__StreamDecoderReadStatus httpReadCb(
        const FLAC__StreamDecoder*, FLAC__byte buf[], size_t* bytes, void* data) {
        auto* slot = static_cast<TrackSlotState*>(data);
        if (!slot || !slot->httpPipe || slot->abortDecode.load()) {
            return FLAC__STREAM_DECODER_READ_STATUS_ABORT;
        }
        return slot->httpPipe->flacRead(buf, bytes);
    }

    static FLAC__bool httpEofCb(const FLAC__StreamDecoder*, void* data) {
        auto* slot = static_cast<TrackSlotState*>(data);
        if (!slot || !slot->httpPipe) return 1;
        return slot->httpPipe->flacEof();
    }

    static FLAC__StreamDecoderReadStatus slotFdReadCb(
        const FLAC__StreamDecoder*, FLAC__byte buf[], size_t* bytes, void* data) noexcept {
        return static_cast<TrackSlotState*>(data)->fdStream.flacRead(buf, bytes);
    }

    static FLAC__StreamDecoderSeekStatus slotFdSeekCb(
        const FLAC__StreamDecoder*, FLAC__uint64 offset, void* data) noexcept {
        return static_cast<TrackSlotState*>(data)->fdStream.flacSeek(offset);
    }

    static FLAC__StreamDecoderTellStatus slotFdTellCb(
        const FLAC__StreamDecoder*, FLAC__uint64* offset, void* data) noexcept {
        return static_cast<TrackSlotState*>(data)->fdStream.flacTell(offset);
    }

    static FLAC__StreamDecoderLengthStatus slotFdLengthCb(
        const FLAC__StreamDecoder*, FLAC__uint64* length, void* data) noexcept {
        return static_cast<TrackSlotState*>(data)->fdStream.flacLength(length);
    }

    static FLAC__bool slotFdEofCb(
        const FLAC__StreamDecoder*, void* data) noexcept {
        return static_cast<TrackSlotState*>(data)->fdStream.flacEof();
    }

    bool initSlotFdDecoderLocked(TrackSlotState& slot) {
        const AudioContainerType kind = detectAudioContainerFd(slot.fd.get());
        if (kind == AudioContainerType::WAV ||
            kind == AudioContainerType::AIFF ||
            kind == AudioContainerType::ALAC ||
            kind == AudioContainerType::MP4_LOSSY) {
            const bool useAlac = (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY);
            const bool opened = useAlac ? slot.alacReader.open(slot.fd.get()) : slot.pcmReader.open(slot.fd.get());
            if (!opened) {
                return false;
            }
            const PcmStreamInfo& info = useAlac ? slot.alacReader.info() : slot.pcmReader.info();
            slot.isRawPcmFile = !useAlac;
            slot.isAlacFile = useAlac;
            slot.sampleRate.store(info.sampleRate);
            slot.channels.store(info.channels);
            slot.bitDepth.store(info.isFloat ? 32 : info.bitsPerSample);
            slot.frameSizeBytes.store(8);
            slot.streamTotalSamples.store(static_cast<int64_t>(info.totalFrames));
            slot.md5Present.store(false);

            int64_t endS = slot.endSample;
            if (endS <= 0 || (info.totalFrames > 0 && endS > static_cast<int64_t>(info.totalFrames))) {
                endS = static_cast<int64_t>(info.totalFrames);
            }
            slot.endSample = endS;
            const int64_t eff = (endS > slot.startSample) ? (endS - slot.startSample) : 0;
            slot.effectiveTotalSamples.store(eff);

            if (eff > 0 && info.sampleRate > 0 && info.fileSize > 0) {
                const int64_t durMs = (eff * 1000LL) / static_cast<int64_t>(info.sampleRate);
                if (durMs > 0) {
                    slot.bitrateKbps.store(
                        static_cast<int32_t>((info.fileSize * 8ULL) / static_cast<uint64_t>(durMs)));
                }
            }

            if (slot.startSample > 0) {
                if (useAlac) {
                    slot.alacReader.seekFrame(static_cast<uint64_t>(slot.startSample));
                } else {
                    slot.pcmReader.seekFrame(static_cast<uint64_t>(slot.startSample));
                }
            }
            slot.decoderSampleCursor = static_cast<int64_t>(
                useAlac ? slot.alacReader.currentFrame() : slot.pcmReader.currentFrame());
            slot.decoderPushedSinceOrigin = 0;
            slot.headerReady.store(true);
            return true;
        }

        slot.isRawPcmFile = false;
        slot.isAlacFile = false;
        slot.fdStream.attach(slot.fd.get());
        slot.decoder = FLAC__stream_decoder_new();
        if (!slot.decoder) return false;

        FLAC__stream_decoder_set_metadata_respond(slot.decoder, FLAC__METADATA_TYPE_STREAMINFO);
        if (FLAC__stream_decoder_init_stream(
                slot.decoder,
                slotFdReadCb,
                slotFdSeekCb,
                slotFdTellCb,
                slotFdLengthCb,
                slotFdEofCb,
                slotWriteCb,
                slotMetaCb,
                slotErrCb,
                &slot) != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            destroyDecoderLocked(slot);
            return false;
        }

        if (!FLAC__stream_decoder_process_until_end_of_metadata(slot.decoder) ||
            !slot.headerReady.load()) {
            destroyDecoderLocked(slot);
            return false;
        }

        slot.decoderSampleCursor = 0;
        slot.decoderPushedSinceOrigin = 0;
        if (slot.startSample > 0) {
            slot.decoderSampleCursor = slot.startSample;
            if (!FLAC__stream_decoder_seek_absolute(slot.decoder, static_cast<FLAC__uint64>(slot.startSample))) {
                slot.decoderSampleCursor = 0;
                slot.decoderPushedSinceOrigin = 0;
                FLAC__stream_decoder_reset(slot.decoder);
                FLAC__stream_decoder_process_until_end_of_metadata(slot.decoder);
            }
        }
        return true;
    }

    bool processOneDecodeUnit(TrackSlotState& slot) {
        if (slot.isRawPcmFile || slot.isAlacFile) {
            const bool isAlac = slot.isAlacFile;
            const bool isOpen = isAlac ? slot.alacReader.isOpen() : slot.pcmReader.isOpen();
            if (!isOpen) {
                slot.decoderEof.store(true);
                return false;
            }
            const PcmStreamInfo& info = isAlac ? slot.alacReader.info() : slot.pcmReader.info();
            const int64_t streamFrames = static_cast<int64_t>(info.totalFrames);
            const int64_t sliceMax = (slot.endSample > 0)
                ? (streamFrames > 0 ? std::min<int64_t>(slot.endSample, streamFrames) : slot.endSample)
                : (streamFrames > 0 ? streamFrames : INT64_MAX);
            if (slot.decoderSampleCursor >= sliceMax) {
                slot.decoderEof.store(true);
                return false;
            }

            const size_t maxFrames = (sliceMax == INT64_MAX)
                ? static_cast<size_t>(kMaxRenderFrames)
                : static_cast<size_t>(std::min<int64_t>(kMaxRenderFrames, sliceMax - slot.decoderSampleCursor));
            const int srcCh = std::max(1, info.channels);
            slot.pcmRawScratch.resize(maxFrames * static_cast<size_t>(srcCh));

            const size_t gotFrames = isAlac
                ? slot.alacReader.readFramesInt32(slot.pcmRawScratch.data(), maxFrames)
                : slot.pcmReader.readFramesInt32(slot.pcmRawScratch.data(), maxFrames);
            if (gotFrames == 0) {
                slot.decoderEof.store(true);
                return false;
            }

            constexpr size_t kRingCh = 2;
            const size_t totalSamples = gotFrames * kRingCh;
            slot.decodeInterleaved.resize(totalSamples);
            if (srcCh <= 1) {
                for (size_t i = 0; i < gotFrames; ++i) {
                    const int32_t v = slot.pcmRawScratch[i];
                    slot.decodeInterleaved[i * 2 + 0] = v;
                    slot.decodeInterleaved[i * 2 + 1] = v;
                }
            } else {
                for (size_t i = 0; i < gotFrames; ++i) {
                    slot.decodeInterleaved[i * 2 + 0] = slot.pcmRawScratch[i * static_cast<size_t>(srcCh) + 0];
                    slot.decodeInterleaved[i * 2 + 1] = slot.pcmRawScratch[i * static_cast<size_t>(srcCh) + 1];
                }
            }

            size_t written = 0;
            while (written < totalSamples) {
                if (slot.abortDecode.load() || !slot.loaded.load()) {
                    return false;
                }
                if (slot.pendingSeekSample.load() >= 0) {
                    return true;
                }
                const size_t availAligned = (slot.ring.availableToWrite() / kRingCh) * kRingCh;
                const size_t want = std::min(totalSamples - written, availAligned);
                const size_t n = (want > 0) ? slot.ring.write(slot.decodeInterleaved.data() + written, want) : 0;
                written += n;
                if (written < totalSamples) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(2));
                }
            }

            slot.decoderSampleCursor += static_cast<int64_t>(gotFrames);
            slot.decoderPushedSinceOrigin += static_cast<int64_t>(gotFrames);
            if (sliceMax != INT64_MAX && slot.decoderSampleCursor >= sliceMax) {
                slot.decoderEof.store(true);
            }
            return true;
        }

        if (!slot.decoder) {
            slot.decoderEof.store(true);
            return false;
        }
        if (!FLAC__stream_decoder_process_single(slot.decoder)) {
            slot.decoderEof.store(true);
            return false;
        }
        const FLAC__StreamDecoderState st = FLAC__stream_decoder_get_state(slot.decoder);
        if (st == FLAC__STREAM_DECODER_END_OF_STREAM ||
            st == FLAC__STREAM_DECODER_ABORTED) {
            slot.decoderEof.store(true);
            return false;
        }
        return true;
    }

    bool initSlotHttpDecoderLocked(TrackSlotState& slot) {
        slot.decoder = FLAC__stream_decoder_new();
        if (!slot.decoder) return false;
        FLAC__stream_decoder_set_metadata_respond(slot.decoder, FLAC__METADATA_TYPE_STREAMINFO);
        if (FLAC__stream_decoder_init_stream(
                slot.decoder,
                httpReadCb,
                nullptr,
                nullptr,
                nullptr,
                httpEofCb,
                slotWriteCb,
                slotMetaCb,
                slotErrCb,
                &slot) != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            destroyDecoderLocked(slot);
            return false;
        }
        return true;
    }

    void destroyDecoderLocked(TrackSlotState& slot) {
        slot.pcmReader.close();
        slot.isRawPcmFile = false;
        slot.alacReader.close();
        slot.isAlacFile = false;
        if (slot.decoder) {
            FLAC__stream_decoder_finish(slot.decoder);
            FLAC__stream_decoder_delete(slot.decoder);
            slot.decoder = nullptr;
        }
    }

    bool probeNextTrackMetadata(
        int fd,
        int64_t startSample,
        int64_t endSample,
        int32_t& outRate,
        int32_t& outBits,
        int32_t& outChannels,
        int64_t& outEffSamples,
        int32_t& outBitrateKbps,
        bool& outMd5Present) {
        if (fd < 0) return false;
        const AudioContainerType kind = detectAudioContainerFd(fd);
        if (kind == AudioContainerType::WAV ||
            kind == AudioContainerType::AIFF ||
            kind == AudioContainerType::ALAC ||
            kind == AudioContainerType::MP4_LOSSY) {
            WavAiffReader wavReader;
            AlacReader alacReader;
            const bool useAlac = (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY);
            const bool opened = useAlac ? alacReader.open(fd) : wavReader.open(fd);
            if (!opened) return false;
            const PcmStreamInfo& info = useAlac ? alacReader.info() : wavReader.info();
            outRate = info.sampleRate;
            outBits = info.isFloat ? 32 : info.bitsPerSample;
            outChannels = info.channels;
            outMd5Present = false;
            const int64_t total = static_cast<int64_t>(info.totalFrames);
            const int64_t effEnd = (endSample > 0 && (total <= 0 || endSample <= total))
                ? endSample
                : total;
            outEffSamples = std::max<int64_t>(0, effEnd - startSample);
            if (outEffSamples > 0 && outRate > 0 && info.fileSize > 0) {
                const int64_t durMs = (outEffSamples * 1000LL) / outRate;
                outBitrateKbps = (durMs > 0)
                    ? static_cast<int32_t>((info.fileSize * 8ULL) / static_cast<uint64_t>(durMs))
                    : 0;
            } else {
                outBitrateKbps = 0;
            }
            return true;
        }
        struct ProbeCtx {
            BufferedFdStream stream;
            int32_t sr = 0, bps = 0, ch = 0;
            int64_t total = 0;
            bool hasMd5 = false;
            bool ok = false;
        } pctx;
        pctx.stream.attach(fd);
        FLAC__StreamDecoder* dec = FLAC__stream_decoder_new();
        if (!dec) return false;
        FLAC__stream_decoder_set_metadata_respond(dec, FLAC__METADATA_TYPE_STREAMINFO);

        auto metaCb = [](const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
            auto* c = static_cast<ProbeCtx*>(data);
            if (meta->type == FLAC__METADATA_TYPE_STREAMINFO && !c->ok) {
                const auto& si = meta->data.stream_info;
                c->sr = static_cast<int32_t>(si.sample_rate);
                c->bps = static_cast<int32_t>(si.bits_per_sample);
                c->ch = static_cast<int32_t>(si.channels);
                c->total = static_cast<int64_t>(si.total_samples);
                for (int i = 0; i < 16; ++i) {
                    if (si.md5sum[i] != 0) {
                        c->hasMd5 = true;
                        break;
                    }
                }
                c->ok = (c->sr > 0 && c->ch > 0 && c->bps > 0);
            }
        };
        auto noopWrite = [](const FLAC__StreamDecoder*, const FLAC__Frame*,
                            const FLAC__int32* const[], void*) {
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        };
        auto noopErr = [](const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void*) {};

        if (FLAC__stream_decoder_init_stream(
                dec,
                BufferedFdStream::readCb,
                BufferedFdStream::seekCb,
                BufferedFdStream::tellCb,
                BufferedFdStream::lengthCb,
                BufferedFdStream::eofCb,
                noopWrite,
                metaCb,
                noopErr,
                &pctx) == FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            FLAC__stream_decoder_process_until_end_of_metadata(dec);
        }
        FLAC__stream_decoder_finish(dec);
        FLAC__stream_decoder_delete(dec);

        if (!pctx.ok) return false;
        outRate = pctx.sr;
        outBits = pctx.bps;
        outChannels = pctx.ch;
        outMd5Present = pctx.hasMd5;
        int64_t effEnd = (endSample > 0 && (pctx.total <= 0 || endSample <= pctx.total))
            ? endSample
            : pctx.total;
        outEffSamples = std::max<int64_t>(0, effEnd - startSample);
        if (outEffSamples > 0 && pctx.sr > 0 && pctx.stream.fileSize() > 0) {
            int64_t durMs = (outEffSamples * 1000LL) / pctx.sr;
            outBitrateKbps = (durMs > 0)
                ? static_cast<int32_t>((pctx.stream.fileSize() * 8ULL) / static_cast<uint64_t>(durMs))
                : 0;
        } else {
            outBitrateKbps = 0;
        }
        return true;
    }

    void decoderLoop() {
        elevateRealtimeAudioThread("FLAC-Decoder-RT");
        while (!decoderStopping_) {
            bool didWork = false;
            bool needOutputReconfig = false;

            {
                std::lock_guard<std::mutex> lock(controlMutex_);
                for (int i = 0; i < 2; ++i) {
                    TrackSlotState& slot = slots_[i];
                    if (!slot.loaded.load() || (!slot.decoder && !slot.isRawPcmFile && !slot.isAlacFile)) continue;

                    // Atomic Seek: Pause -> Wait Consumer Exit -> Flush -> Align -> Pre-fill >= 16,384 -> Resume
                    int64_t reqSeek = slot.pendingSeekSample.exchange(-1, std::memory_order_acq_rel);
                    if (reqSeek >= 0 && !slot.isHttpStream) {
                        slot.seeking.store(true, std::memory_order_release);
                        for (int waitIter = 0;
                             waitIter < 250 && activeConsumerCount_.load(std::memory_order_acquire) > 0;
                             ++waitIter) {
                            std::this_thread::sleep_for(std::chrono::microseconds(100));
                        }

                        slot.ring.clear();
                        rtTruePeak_.reset();

                        const int64_t absTarget = slot.startSample + reqSeek;
                        slot.decoderSampleCursor = absTarget;
                        slot.decoderPushedSinceOrigin = reqSeek;
                        slot.decoderEof.store(false, std::memory_order_relaxed);
                        slot.eofNotified = false;

                        if (slot.isAlacFile) {
                            slot.alacReader.seekFrame(static_cast<uint64_t>(std::max<int64_t>(0, absTarget)));
                        } else if (slot.isRawPcmFile) {
                            slot.pcmReader.seekFrame(static_cast<uint64_t>(std::max<int64_t>(0, absTarget)));
                        } else {
                            const FLAC__StreamDecoderState preState =
                                FLAC__stream_decoder_get_state(slot.decoder);
                            if (preState == FLAC__STREAM_DECODER_END_OF_STREAM ||
                                preState == FLAC__STREAM_DECODER_SEEK_ERROR ||
                                preState == FLAC__STREAM_DECODER_ABORTED) {
                                FLAC__stream_decoder_flush(slot.decoder);
                            }

                            if (!FLAC__stream_decoder_seek_absolute(
                                    slot.decoder, static_cast<FLAC__uint64>(absTarget))) {
                                slot.decoderSampleCursor = 0;
                                slot.decoderPushedSinceOrigin = 0;
                                FLAC__stream_decoder_reset(slot.decoder);
                                FLAC__stream_decoder_process_until_end_of_metadata(slot.decoder);
                                if (absTarget > 0) {
                                    slot.decoderSampleCursor = absTarget;
                                    slot.decoderPushedSinceOrigin = reqSeek;
                                    FLAC__stream_decoder_seek_absolute(
                                        slot.decoder, static_cast<FLAC__uint64>(absTarget));
                                }
                            }
                        }

                        constexpr size_t kMinSeekPrefillFrames = 32768u;
                        const size_t minFramesTarget = std::max<size_t>(
                            kMinSeekPrefillFrames,
                            (SpscPcmRingBuffer::kCapacitySamples / 2u) / 5u);
                        const size_t prefillTarget = minFramesTarget * 2u;
                        while (!decoderStopping_ &&
                               !slot.abortDecode.load() &&
                               !slot.decoderEof.load() &&
                               slot.pendingSeekSample.load(std::memory_order_acquire) < 0 &&
                               slot.ring.availableToRead() < prefillTarget) {
                            if (!processOneDecodeUnit(slot)) {
                                break;
                            }
                        }

                        if (slot.pendingSeekSample.load(std::memory_order_acquire) < 0) {
                            slot.playedSamples.store(reqSeek, std::memory_order_relaxed);
                            slot.fadeInFramesLeft.store(64, std::memory_order_release);
                            slot.seeking.store(false, std::memory_order_release);
                        }
                        didWork = true;
                    }

                    if (!slot.decoderEof.load() &&
                        slot.ring.availableToWrite() >= static_cast<size_t>(kMaxRenderFrames * 4)) {
                        const bool hadHeader = slot.headerReady.load();
                        processOneDecodeUnit(slot);
                        if (!hadHeader && slot.headerReady.load() &&
                            (activeSlotIsB_.load() ? 1 : 0) == i) {
                            needOutputReconfig = true;
                        }
                        didWork = true;
                    }

                    if (slot.decoderEof.load() &&
                        (activeSlotIsB_.load() ? 1 : 0) == i &&
                        nextTrack_.queued) {
                        const int32_t prevRate = slot.sampleRate.load();
                        const int32_t prevBits = slot.bitDepth.load();
                        const int32_t prevCh = slot.channels.load();

                        int32_t nextRate = 0, nextBits = 0, nextCh = 0, nextKbps = 0;
                        int64_t nextEff = 0;
                        bool nextMd5 = false;

                        if (probeNextTrackMetadata(
                                nextTrack_.fd.get(),
                                nextTrack_.startSample,
                                nextTrack_.endSample,
                                nextRate,
                                nextBits,
                                nextCh,
                                nextEff,
                                nextKbps,
                                nextMd5)) {
                            const bool sameFormat =
                                (nextRate == prevRate) &&
                                (nextBits == prevBits) &&
                                (nextCh == prevCh);

                            if (sameFormat) {
                                slot.gaplessTriggerFrame.store(
                                    slot.decoderPushedSinceOrigin, std::memory_order_relaxed);
                                slot.gaplessNextTotalSamples = nextEff;
                                slot.gaplessNextBitrateKbps = nextKbps;
                                slot.gaplessNextGainDb = nextTrack_.gainDb;
                                slot.gaplessNextMd5Present = nextMd5;
                                slot.gaplessPending.store(true, std::memory_order_release);

                                destroyDecoderLocked(slot);
                                slot.fdStream.attach(-1);
                                slot.fd = std::move(nextTrack_.fd);
                                ::lseek(slot.fd.get(), 0, SEEK_SET);
                                slot.isHttpStream = false;
                                slot.httpPipe = nullptr;
                                slot.startSample = nextTrack_.startSample;
                                slot.endSample = nextTrack_.endSample;
                                slot.decoderSampleCursor = 0;
                                slot.decoderPushedSinceOrigin = 0;
                                slot.decoderEof.store(false);
                                slot.headerReady.store(false);
                                nextTrack_.queued = false;
                                initSlotFdDecoderLocked(slot);
                            } else if (slot.ring.availableToRead() == 0) {
                                slot.seeking.store(true, std::memory_order_release);
                                destroyDecoderLocked(slot);
                                slot.fdStream.attach(-1);
                                slot.fd = std::move(nextTrack_.fd);
                                ::lseek(slot.fd.get(), 0, SEEK_SET);
                                slot.ring.clear();
                                slot.isHttpStream = false;
                                slot.httpPipe = nullptr;
                                slot.startSample = nextTrack_.startSample;
                                slot.endSample = nextTrack_.endSample;
                                slot.decoderSampleCursor = 0;
                                slot.decoderPushedSinceOrigin = 0;
                                slot.pendingSeekSample.store(-1, std::memory_order_relaxed);
                                slot.abortDecode.store(false, std::memory_order_relaxed);
                                slot.gainDb.store(nextTrack_.gainDb);
                                slot.playedSamples.store(0);
                                slot.decoderEof.store(false);
                                slot.eofNotified = false;
                                slot.headerReady.store(false);
                                nextTrack_.queued = false;
                                initSlotFdDecoderLocked(slot);

                                constexpr size_t kMinGaplessPrefillFrames = 32768u;
                                const size_t minGaplessTarget = std::max<size_t>(
                                    kMinGaplessPrefillFrames,
                                    (SpscPcmRingBuffer::kCapacitySamples / 2u) / 5u);
                                const size_t gaplessPrefillTarget = minGaplessTarget * 2u;
                                while (!decoderStopping_ &&
                                       !slot.abortDecode.load() &&
                                       !slot.decoderEof.load() &&
                                       slot.ring.availableToRead() < gaplessPrefillTarget) {
                                    if (!processOneDecodeUnit(slot)) {
                                        break;
                                    }
                                }
                                slot.fadeInFramesLeft.store(64, std::memory_order_release);
                                gaplessTransitionSeq_.fetch_add(1, std::memory_order_release);
                                needOutputReconfig = true;
                            }
                            didWork = true;
                        } else {
                            nextTrack_.fd.reset();
                            nextTrack_.queued = false;
                        }
                    }

                    // Deterministic Natural End-of-Stream notification once ring drains cleanly
                    if (slot.loaded.load() &&
                        (activeSlotIsB_.load() ? 1 : 0) == i &&
                        slot.decoderEof.load() &&
                        !slot.eofNotified &&
                        !slot.seeking.load() &&
                        !slot.gaplessPending.load() &&
                        !nextTrack_.queued &&
                        slot.ring.availableToRead() == 0 &&
                        isPlaying_.load(std::memory_order_acquire)) {
                        slot.eofNotified = true;
                        isPlaying_.store(false, std::memory_order_release);
                        naturalEofSeq_.fetch_add(1, std::memory_order_release);
                        didWork = true;
                    }
                }
            }

            if (needOutputReconfig) {
                reconfigureActiveOutputBackend();
                const int activeIdx = activeSlotIsB_.load(std::memory_order_acquire) ? 1 : 0;
                slots_[activeIdx].seeking.store(false, std::memory_order_release);
            }

            if (!didWork) {
                std::unique_lock<std::mutex> lock(controlMutex_);
                decoderCv_.wait_for(lock, std::chrono::milliseconds(10));
            }
        }
    }

    void shutdownLocked() {
        isPlaying_.store(false, std::memory_order_release);
        isSwitchingTrack_.store(true, std::memory_order_release);
        stopLocked();
        closeOboeStream();

        for (auto& slot : slots_) {
            slot.abortDecode.store(true, std::memory_order_release);
        }
        httpPipe_.cancel();

        stopDecoderThread();

        std::lock_guard<std::mutex> lock(controlMutex_);
        for (auto& slot : slots_) {
            destroyDecoderLocked(slot);
            slot.fdStream.attach(-1);
            slot.fd.reset();
            slot.ring.clear();
            slot.decodeInterleaved.clear();
            slot.loaded.store(false);
            slot.headerReady.store(false);
            slot.seeking.store(false);
            slot.abortDecode.store(false);
            slot.pendingSeekSample.store(-1);
            slot.decoderEof.store(false);
            slot.eofNotified = false;
            slot.gaplessPending.store(false);
            slot.playedSamples.store(0);
            slot.effectiveTotalSamples.store(0);
            slot.streamTotalSamples.store(0);
            slot.sampleRate.store(44100);
            slot.bitDepth.store(16);
            slot.channels.store(2);
            slot.frameSizeBytes.store(8);
            slot.bitrateKbps.store(0);
            slot.md5Present.store(false);
        }
        nextTrack_.fd.reset();
        nextTrack_.queued = false;
        activeSlotIsB_.store(false);
        isSwitchingTrack_.store(false, std::memory_order_release);
    }

    void playLocked() {
        startDecoderThread();
        isPlaying_.store(true);
        ensureOboeStreamMatchesActiveSlot();
        {
            std::lock_guard<std::mutex> lock(oboeMutex_);
            if (oboeStream_) {
                oboeStream_->requestStart();
            }
        }
        decoderCv_.notify_all();
    }

    void pauseLocked() {
        isPlaying_.store(false);
        std::lock_guard<std::mutex> lock(oboeMutex_);
        if (oboeStream_) {
            oboeStream_->requestPause();
        }
    }

    void stopLocked() {
        isPlaying_.store(false);
        {
            std::lock_guard<std::mutex> lock(oboeMutex_);
            if (oboeStream_) {
                oboeStream_->requestStop();
            }
        }
        seekToSampleLocked(0);
    }

    void seekToSampleLocked(int64_t sampleFrame) {
        std::lock_guard<std::mutex> lock(controlMutex_);
        for (int i = 0; i < 2; ++i) {
            TrackSlotState& slot = slots_[i];
            if (!slot.loaded.load() || slot.isHttpStream) continue;
            const int64_t maxS = std::max<int64_t>(0, slot.effectiveTotalSamples.load());
            const int64_t clamped = std::clamp<int64_t>(sampleFrame, 0, maxS);
            slot.seeking.store(true, std::memory_order_release);
            slot.pendingSeekSample.store(clamped, std::memory_order_release);
            slot.playedSamples.store(clamped, std::memory_order_relaxed);
            slot.decoderEof.store(false, std::memory_order_relaxed);
            slot.eofNotified = false;
        }
        decoderCv_.notify_all();
    }

    void startDecoderThread() {
        std::lock_guard<std::mutex> lock(controlMutex_);
        if (decoderRunning_) return;
        decoderStopping_ = false;
        decoderRunning_ = true;
        decoderThread_ = std::thread(&Impl::decoderLoop, this);
    }

    void stopDecoderThread() {
        if (decoderThread_.joinable() && decoderThread_.get_id() == std::this_thread::get_id()) {
            return;
        }
        std::thread toJoin;
        {
            std::lock_guard<std::mutex> lock(controlMutex_);
            if (!decoderRunning_ && !decoderThread_.joinable()) {
                return;
            }
            decoderStopping_ = true;
            toJoin = std::move(decoderThread_);
        }
        decoderCv_.notify_all();
        if (toJoin.joinable()) {
            toJoin.join();
        }
        std::lock_guard<std::mutex> lock(controlMutex_);
        decoderRunning_ = false;
        decoderStopping_ = false;
    }

    void waitForConsumersExit() const noexcept {
        for (int i = 0; i < 300 && activeConsumerCount_.load(std::memory_order_acquire) > 0; ++i) {
            std::this_thread::sleep_for(std::chrono::microseconds(100));
        }
    }

    std::array<TrackSlotState, 2> slots_;
    QueuedNextTrack nextTrack_;
    HttpBytePipe httpPipe_;

    std::atomic<int64_t> gaplessTransitionSeq_{0};
    std::atomic<int64_t> naturalEofSeq_{0};

    std::atomic<bool> activeSlotIsB_{false};
    std::atomic<bool> isPlaying_{false};
    std::atomic<bool> isSwitchingTrack_{false};
    std::atomic<int32_t> activeTier_{
        static_cast<int32_t>(PlaybackTierNative::OBOE_EXCLUSIVE_FALLBACK)};
    std::atomic<bool> dacLocked_{false};
    std::atomic<float> hardwareVolumeDb_{-30.0f};
    std::atomic<int32_t> defaultStartupVolumePercent_{25};
    std::atomic<int32_t> activeConsumerCount_{0};

    std::atomic<bool> usbConnected_{false};
    std::atomic<bool> androidHalActive_{false};
    std::atomic<bool> usbPermissionGranted_{false};
    std::atomic<int32_t> usbFd_{-1};
    std::atomic<int32_t> outputDeviceId_{0};
    std::atomic<int32_t> androidHalRate_{0};
    std::atomic<int32_t> androidHalBits_{0};
    std::atomic<int32_t> androidHalFormatHint_{0};
    mutable std::mutex deviceMutex_;
    std::string attachedDacName_;

    RtTruePeakMeter rtTruePeak_;
    std::atomic<float> truePeakLeftDbtp_{-96.0f};
    std::atomic<float> truePeakRightDbtp_{-96.0f};

    std::atomic<uint32_t> fftSnapSeq_{0};
    std::array<float, kLiveFftSize> fftSnapBuf_{};
    size_t fftSnapCursor_ = 0;

    std::vector<float> liveHann_;
    std::vector<float> liveTimeIn_;
    std::vector<kiss_fft_cpx> liveFreqOut_;
    std::vector<float> livePower_;
    kiss_fftr_cfg liveFftPlan_ = nullptr;

    std::recursive_mutex engineMutex_;
    std::mutex controlMutex_;
    std::condition_variable decoderCv_;
    std::thread decoderThread_;
    bool decoderRunning_ = false;
    bool decoderStopping_ = false;

    std::mutex oboeMutex_;
    std::shared_ptr<oboe::AudioStream> oboeStream_;
    int32_t oboeConfiguredBits_ = 0;
    int32_t oboeConfiguredDeviceId_ = -1;
    int32_t oboeConfiguredFmtHint_ = -1;
    std::atomic<bool> oboeIsExclusive_{false};
    std::atomic<int32_t> oboeActualFormatCode_{0};
    std::atomic<int32_t> oboeActualSampleRate_{0};
    std::atomic<int32_t> oboeFramesPerBurst_{0};
};

// ---- SpscPcmRingBuffer ----

SpscPcmRingBuffer::SpscPcmRingBuffer()
    : data_(std::make_unique<int32_t[]>(kCapacitySamples)) {}

size_t SpscPcmRingBuffer::availableToRead() const noexcept {
    const size_t h = head_.load(std::memory_order_acquire);
    const size_t t = tail_.load(std::memory_order_acquire);
    return h - t;
}

size_t SpscPcmRingBuffer::availableToWrite() const noexcept {
    return kCapacitySamples - availableToRead();
}

size_t SpscPcmRingBuffer::write(const int32_t* src, size_t count) noexcept {
    if (!src || count == 0) return 0;
    const size_t h = head_.load(std::memory_order_relaxed);
    const size_t t = tail_.load(std::memory_order_acquire);
    const size_t avail = kCapacitySamples - (h - t);
    const size_t toWrite = std::min(count, avail);
    if (toWrite == 0) return 0;

    const size_t idx = h & kMask;
    const size_t first = std::min(toWrite, kCapacitySamples - idx);
    std::memcpy(data_.get() + idx, src, first * sizeof(int32_t));
    if (toWrite > first) {
        std::memcpy(data_.get(), src + first, (toWrite - first) * sizeof(int32_t));
    }

    head_.store(h + toWrite, std::memory_order_release);
    return toWrite;
}

size_t SpscPcmRingBuffer::read(int32_t* dst, size_t count) noexcept {
    if (!dst || count == 0) return 0;
    const size_t t = tail_.load(std::memory_order_relaxed);
    const size_t h = head_.load(std::memory_order_acquire);
    const size_t avail = h - t;
    const size_t toRead = std::min(count, avail);
    if (toRead == 0) return 0;

    const size_t idx = t & kMask;
    const size_t first = std::min(toRead, kCapacitySamples - idx);
    std::memcpy(dst, data_.get() + idx, first * sizeof(int32_t));
    if (toRead > first) {
        std::memcpy(dst + first, data_.get(), (toRead - first) * sizeof(int32_t));
    }

    tail_.store(t + toRead, std::memory_order_release);
    return toRead;
}

void SpscPcmRingBuffer::clear() noexcept {
    head_.store(0, std::memory_order_release);
    tail_.store(0, std::memory_order_release);
    if (data_) {
        std::memset(data_.get(), 0, kCapacityBytes);
    }
}

float SpscPcmRingBuffer::fillPercent() const noexcept {
    return (100.0f * static_cast<float>(availableToRead())) / static_cast<float>(kCapacitySamples);
}

// ---- BitPerfectPlayerEngine Public Forwarding ----

BitPerfectPlayerEngine& BitPerfectPlayerEngine::instance() {
    static BitPerfectPlayerEngine inst;
    return inst;
}

BitPerfectPlayerEngine::BitPerfectPlayerEngine() : impl_(std::make_unique<Impl>()) {}
BitPerfectPlayerEngine::~BitPerfectPlayerEngine() = default;

void BitPerfectPlayerEngine::init() { impl_->init(); }
void BitPerfectPlayerEngine::shutdown() { impl_->shutdown(); }

void BitPerfectPlayerEngine::configureBitPerfectOutput(
    bool usbConnected,
    bool halBitPerfectActive,
    bool usbPermissionGranted,
    int32_t usbFd,
    int32_t outputDeviceId,
    int32_t sampleRate,
    int32_t bitDepth,
    int32_t formatHint,
    const std::string& dacName) {
    impl_->configureBitPerfectOutput(
        usbConnected,
        halBitPerfectActive,
        usbPermissionGranted,
        usbFd,
        outputDeviceId,
        sampleRate,
        bitDepth,
        formatHint,
        dacName);
}

void BitPerfectPlayerEngine::setDefaultStartupVolumePercent(int32_t percent) {
    impl_->setDefaultStartupVolumePercent(percent);
}

bool BitPerfectPlayerEngine::loadTrackFd(
    int fd, int64_t startSample, int64_t endSample, float lufsNormalizeGainDb, bool isSlotB) {
    return impl_->loadTrackFd(fd, startSample, endSample, lufsNormalizeGainDb, isSlotB);
}

bool BitPerfectPlayerEngine::loadAndPlay(int fd) {
    return impl_->loadAndPlay(fd);
}

bool BitPerfectPlayerEngine::queueGaplessNextFd(
    int fd, int64_t startSample, int64_t endSample, float lufsNormalizeGainDb) {
    return impl_->queueGaplessNextFd(fd, startSample, endSample, lufsNormalizeGainDb);
}

void BitPerfectPlayerEngine::setActiveAbSlot(bool useSlotB, float targetGainDb) {
    impl_->setActiveAbSlot(useSlotB, targetGainDb);
}

bool BitPerfectPlayerEngine::startStreamSession(int64_t totalBytes, float lufsNormalizeGainDb) {
    return impl_->startStreamSession(totalBytes, lufsNormalizeGainDb);
}

int32_t BitPerfectPlayerEngine::pushStreamChunk(const uint8_t* data, int32_t length) {
    return impl_->pushStreamChunk(data, length);
}

void BitPerfectPlayerEngine::endStreamSession() { impl_->endStreamSession(); }

void BitPerfectPlayerEngine::play() { impl_->play(); }
void BitPerfectPlayerEngine::pause() { impl_->pause(); }
void BitPerfectPlayerEngine::stop() { impl_->stop(); }
void BitPerfectPlayerEngine::seekToSample(int64_t sampleFrame) { impl_->seekToSample(sampleFrame); }

bool BitPerfectPlayerEngine::pollTelemetry(PlaybackTelemetryNative& outTelemetry, float* outFftBins512) {
    return impl_->pollTelemetry(outTelemetry, outFftBins512);
}

std::string BitPerfectPlayerEngine::getAttachedDacName() const {
    return impl_->getAttachedDacName();
}

} // namespace flacsentinel
