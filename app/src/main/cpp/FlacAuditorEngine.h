#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <functional>
#include <future>
#include <memory>
#include <mutex>
#include <queue>
#include <string>
#include <thread>
#include <vector>

namespace flacsentinel {

enum class AuditVerdictNative : int32_t {
    PENDING = 0,
    VERIFIED_LOSSLESS = 1,
    LOSSY_TRANSCODE_SUSPECT = 2,
    FAKE_HIRES_UPSAMPLE = 3,
    MD5_MISMATCH = 4,
    CRC_ERROR = 5,
    BROKEN_CUE = 6,
    UNTAGGED = 7
};

struct AuditResultNative {
    int32_t sampleRate = 0;
    int32_t bitDepth = 0;
    int32_t channels = 0;
    int64_t totalSamples = 0;
    int32_t bitrateKbps = 0;
    int64_t durationMs = 0;
    std::string streaminfoMd5Hex;
    std::string computedMd5Hex;
    bool md5Match = false;
    int32_t crcErrorCount = 0;
    float rollOffHz = 0.0f;
    float ultrasonicNoiseFloorDb = -120.0f;
    float highFreqSlopeDbPerOct = 0.0f;
    AuditVerdictNative verdict = AuditVerdictNative::PENDING;
    float integratedLufs = -14.0f;
    float truePeakDbtp = 0.0f;
    int32_t drScore = 0;
    float drPeakToRmsDb = 0.0f;
    std::string codec = "FLAC";
    std::string errorMessage;
};

struct SpectrogramResultNative {
    float* data = nullptr; // Allocated with new float[width * height]; caller owns via freeSpectrogramBuffer
    int32_t widthBins = 0;
    int32_t heightBins = 0;
    int32_t sampleRate = 0;
    int64_t durationMs = 0;
};

class FlacAuditorEngine {
public:
    static FlacAuditorEngine& instance();

    void init(int numWorkers = 4);
    void shutdown();

    /**
     * Audits a FLAC stream from POSIX fd.
     * Takes ownership of fd when closeFd == true (default for JNI calls).
     */
    AuditResultNative auditFlacFd(int fd, bool closeFd = true);

    /**
     * Generates a 2D row-major float32 dBFS spectrogram matrix [timeBin * freqBins + freqBin].
     * Takes ownership of fd when closeFd == true.
     */
    SpectrogramResultNative generateSpectrogramFd(
        int fd, int targetTimeBins, int targetFreqBins, bool closeFd = true);

    static void freeSpectrogramBuffer(float* ptr) noexcept;

private:
    FlacAuditorEngine() = default;
    ~FlacAuditorEngine();

    FlacAuditorEngine(const FlacAuditorEngine&) = delete;
    FlacAuditorEngine& operator=(const FlacAuditorEngine&) = delete;

    void workerLoop(int workerIndex);
    void ensureInitialized();

    template <typename Fn>
    auto runOnPoolOrInline(Fn&& fn) -> std::future<decltype(fn())>;

    AuditResultNative auditFlacFdImpl(int fd, bool closeFd);
    SpectrogramResultNative generateSpectrogramFdImpl(
        int fd, int targetTimeBins, int targetFreqBins, bool closeFd);

    std::mutex poolMutex_;
    std::condition_variable poolCv_;
    std::vector<std::thread> workers_;
    std::queue<std::function<void()>> tasks_;
    bool stopping_ = false;
    bool initialized_ = false;
};

} // namespace flacsentinel
