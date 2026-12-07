#include "FlacAuditorEngine.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <mutex>
#include <numeric>
#include <vector>

#include <sched.h>
#include <unistd.h>

#include <FLAC/metadata.h>
#include <FLAC/stream_decoder.h>

#include "AlacDecoder.h"
#include "CommonUtils.h"
#include "SimdOps.h"
#include "WavDecoder.h"
#include "kiss_fftr.h"

namespace flacsentinel {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int kAuditFftSize = 4096;
constexpr int kAuditFftBins = kAuditFftSize / 2 + 1; // 2049
constexpr int kNumAuditWindows = 12;

// Serialize ALAC MediaCodec instances in background auditor/spectrogram calls so Qualcomm C2
// max-concurrent-instances=2 limit always reserves a clean slot for live playback.
std::mutex gAlacCodecMutex;

thread_local bool t_isPoolWorker = false;

struct KissFftrPlan {
    int nfft = 0;
    kiss_fftr_cfg cfg = nullptr;

    explicit KissFftrPlan(int n) : nfft(n), cfg(kiss_fftr_alloc(n, 0, nullptr, nullptr)) {}
    ~KissFftrPlan() {
        if (cfg) {
            kiss_fftr_free(cfg);
            cfg = nullptr;
        }
    }
    KissFftrPlan(const KissFftrPlan&) = delete;
    KissFftrPlan& operator=(const KissFftrPlan&) = delete;
};

struct FlacDecoderDeleter {
    void operator()(FLAC__StreamDecoder* d) const noexcept {
        if (d) {
            FLAC__stream_decoder_finish(d);
            FLAC__stream_decoder_delete(d);
        }
    }
};

using UniqueFlacDecoder = std::unique_ptr<FLAC__StreamDecoder, FlacDecoderDeleter>;

std::vector<float> makeHannWindow(int n) {
    std::vector<float> win(static_cast<size_t>(n));
    const double denom = static_cast<double>(n - 1);
    for (int i = 0; i < n; ++i) {
        win[static_cast<size_t>(i)] =
            static_cast<float>(0.5 * (1.0 - std::cos((2.0 * kPi * i) / denom)));
    }
    return win;
}

/**
 * ITU-R BS.1770-4 two-stage K-weighting biquad filter state per channel.
 */
struct KWeightFilter {
    struct Biquad {
        double b0 = 1.0, b1 = 0.0, b2 = 0.0;
        double a1 = 0.0, a2 = 0.0;
    };

    struct ChannelState {
        double s1z1 = 0.0, s1z2 = 0.0;
        double s2z1 = 0.0, s2z2 = 0.0;
    };

    Biquad stage1;
    Biquad stage2;
    std::vector<ChannelState> chStates;

    void init(int sampleRate, int channels) {
        chStates.assign(static_cast<size_t>(std::max(1, channels)), ChannelState{});
        const double fs = static_cast<double>(std::max(8000, sampleRate));

        // Stage 1: Head-effect high-shelf (+3.9998 dB at 1681.974 Hz)
        {
            const double f0 = std::min(1681.974450955533, fs * 0.45);
            const double G = 3.999843853973347;
            const double Q = 0.7071752369554196;
            const double K = std::tan(kPi * f0 / fs);
            const double Vh = std::pow(10.0, G / 20.0);
            const double Vb = std::pow(Vh, 0.4996667741545416);
            const double a0 = 1.0 + K / Q + K * K;
            stage1.b0 = (Vh + Vb * K / Q + K * K) / a0;
            stage1.b1 = 2.0 * (K * K - Vh) / a0;
            stage1.b2 = (Vh - Vb * K / Q + K * K) / a0;
            stage1.a1 = 2.0 * (K * K - 1.0) / a0;
            stage1.a2 = (1.0 - K / Q + K * K) / a0;
        }

        // Stage 2: Revised Low-frequency B-weighting (RLB) high-pass (~38.135 Hz)
        {
            const double f0 = 38.13547087602444;
            const double Q = 0.5003270373238773;
            const double K = std::tan(kPi * f0 / fs);
            const double a0 = 1.0 + K / Q + K * K;
            stage2.b0 = 1.0 / a0;
            stage2.b1 = -2.0 / a0;
            stage2.b2 = 1.0 / a0;
            stage2.a1 = 2.0 * (K * K - 1.0) / a0;
            stage2.a2 = (1.0 - K / Q + K * K) / a0;
        }
    }

    inline double processSample(int ch, float x) noexcept {
        ChannelState& st = chStates[static_cast<size_t>(ch)];
        const double xd = static_cast<double>(x);

        const double y1 = stage1.b0 * xd + st.s1z1;
        st.s1z1 = stage1.b1 * xd - stage1.a1 * y1 + st.s1z2;
        st.s1z2 = stage1.b2 * xd - stage1.a2 * y1;

        const double y2 = stage2.b0 * y1 + st.s2z1;
        st.s2z1 = stage2.b1 * y1 - stage2.a1 * y2 + st.s2z2;
        st.s2z2 = stage2.b2 * y1 - stage2.a2 * y2;
        return y2;
    }
};

/**
 * 4x oversampled polyphase windowed-sinc FIR True Peak detector (ITU-R BS.1770-4 Annex 2).
 */
class TruePeakDetector {
public:
    static constexpr int kTaps = 12;
    static constexpr int kHistMask = 15; // 16-entry circular buffer per channel

    TruePeakDetector() {
        buildPolyphaseCoeffs();
    }

    void reset(int channels) {
        channels_ = std::max(1, channels);
        history_.assign(static_cast<size_t>(channels_) * 16u, 0.0f);
        head_.assign(static_cast<size_t>(channels_), 0);
        maxPeak_ = 0.0f;
    }

    inline void processSample(int ch, float x) noexcept {
        const float absX = std::fabs(x);
        if (absX > maxPeak_) maxPeak_ = absX;

        int& h = head_[static_cast<size_t>(ch)];
        h = (h + 1) & kHistMask;
        float* ring = history_.data() + static_cast<size_t>(ch) * 16u;
        ring[h] = x;

        for (int p = 0; p < 3; ++p) {
            const float* coeff = coeffs_[p].data();
            float acc = 0.0f;
            for (int k = 0; k < kTaps; ++k) {
                acc += coeff[k] * ring[(h - k) & kHistMask];
            }
            const float absAcc = std::fabs(acc);
            if (absAcc > maxPeak_) {
                maxPeak_ = absAcc;
            }
        }
    }

    float maxTruePeak() const noexcept { return maxPeak_; }

private:
    static double besselI0(double x) noexcept {
        double sum = 1.0;
        double term = 1.0;
        const double halfX = 0.5 * x;
        for (int k = 1; k <= 20; ++k) {
            term *= (halfX / k);
            sum += term * term;
        }
        return sum;
    }

    void buildPolyphaseCoeffs() noexcept {
        constexpr double kBeta = 6.5;
        const double i0Beta = besselI0(kBeta);
        for (int p = 0; p < 3; ++p) {
            const double delta = (p + 1) * 0.25;
            double sum = 0.0;
            double tmp[kTaps]{};
            for (int k = 0; k < kTaps; ++k) {
                const double u = static_cast<double>(k) - 5.0 - delta;
                const double sincVal = (std::fabs(u) < 1e-9)
                    ? 1.0
                    : std::sin(kPi * u) / (kPi * u);
                const double ratio = u / 6.0;
                const double wArg = std::max(0.0, 1.0 - ratio * ratio);
                const double win = besselI0(kBeta * std::sqrt(wArg)) / i0Beta;
                tmp[k] = sincVal * win;
                sum += tmp[k];
            }
            for (int k = 0; k < kTaps; ++k) {
                coeffs_[p][static_cast<size_t>(k)] = static_cast<float>(tmp[k] / sum);
            }
        }
    }

    int channels_ = 0;
    std::array<std::array<float, kTaps>, 3> coeffs_{};
    std::vector<float> history_;
    std::vector<int> head_;
    float maxPeak_ = 0.0f;
};

struct SpectralAnalysisOutput {
    float rollOffHz = 0.0f;
    float ultrasonicNoiseFloorDb = -120.0f;
    float highFreqSlopeDbPerOct = 0.0f;
    float above205PeakDb = -140.0f;
    float ultrasonicPeakDb = -140.0f;
    bool hasSharpCdShelf = false;
    bool isLossyTranscodeSuspect = false;
    bool isFakeHiResUpsample = false;
};

SpectralAnalysisOutput analyzePowerSpectrum(
    const std::vector<float>& avgPower,
    int sampleRate) {
    SpectralAnalysisOutput out;
    if (sampleRate <= 0 || avgPower.size() < static_cast<size_t>(kAuditFftBins)) {
        return out;
    }

    const float binHz = static_cast<float>(sampleRate) / static_cast<float>(kAuditFftSize);
    const float nyquist = static_cast<float>(sampleRate) * 0.5f;

    auto bandMeanDb = [&](float fStartHz, float fEndHz) -> float {
        if (fEndHz <= fStartHz) return -140.0f;
        int b0 = std::max(1, static_cast<int>(std::ceil(fStartHz / binHz)));
        int b1 = std::min(kAuditFftBins - 1, static_cast<int>(std::floor(fEndHz / binHz)));
        if (b1 < b0) {
            int center = std::clamp(
                static_cast<int>(std::lround(0.5f * (fStartHz + fEndHz) / binHz)),
                1, kAuditFftBins - 1);
            b0 = b1 = center;
        }
        double sum = 0.0;
        for (int b = b0; b <= b1; ++b) {
            sum += static_cast<double>(avgPower[static_cast<size_t>(b)]);
        }
        double mean = sum / static_cast<double>(b1 - b0 + 1);
        return static_cast<float>(10.0 * std::log10(std::max(mean, 1e-15)));
    };

    auto bandPeakSubbandDb = [&](float fStartHz, float fEndHz, float bandWidthHz) -> float {
        if (fEndHz <= fStartHz) return -140.0f;
        float best = -140.0f;
        const float step = std::max(250.0f, bandWidthHz * 0.5f);
        for (float f = fStartHz; f < fEndHz; f += step) {
            float top = std::min(fEndHz, f + bandWidthHz);
            if (top > f) {
                best = std::max(best, bandMeanDb(f, top));
            }
        }
        return best;
    };

    const float audibleEnergyDb = bandMeanDb(1000.0f, std::min(20000.0f, nyquist - 300.0f));
    const float midEnergyDb = bandMeanDb(1000.0f, std::min(14000.0f, nyquist * 0.65f));

    if (nyquist > 24500.0f) {
        const float ultEnd = std::min(nyquist - 500.0f, 48000.0f);
        out.ultrasonicNoiseFloorDb = bandMeanDb(24000.0f, ultEnd);
        out.ultrasonicPeakDb = bandPeakSubbandDb(24000.0f, ultEnd, 1000.0f);
    } else {
        out.ultrasonicNoiseFloorDb = -120.0f;
        out.ultrasonicPeakDb = -120.0f;
    }

    if (nyquist > 20750.0f) {
        const float hiEnd = std::min(nyquist - 250.0f, 23200.0f);
        out.above205PeakDb = std::max(
            bandMeanDb(20500.0f, hiEnd),
            bandPeakSubbandDb(20500.0f, hiEnd, 400.0f));
    }

    // High-frequency slope via linear regression of band dB vs log2(f) across [8 kHz, min(0.95*Nyq, 22 kHz)]
    {
        const float slopeTop = std::min(nyquist * 0.95f, 22000.0f);
        if (slopeTop > 9000.0f) {
            double sumX = 0.0, sumY = 0.0, sumXX = 0.0, sumXY = 0.0;
            int count = 0;
            for (float f = 8000.0f; f + 500.0f <= slopeTop; f += 500.0f) {
                float db = bandMeanDb(f, f + 500.0f);
                double x = std::log2(static_cast<double>(f + 250.0f));
                sumX += x;
                sumY += static_cast<double>(db);
                sumXX += x * x;
                sumXY += x * static_cast<double>(db);
                ++count;
            }
            if (count >= 3) {
                double denom = count * sumXX - sumX * sumX;
                if (std::fabs(denom) > 1e-9) {
                    out.highFreqSlopeDbPerOct =
                        static_cast<float>((count * sumXY - sumX * sumY) / denom);
                }
            }
        }
    }

    // If track/window is silent, don't misclassify silence/noise floor as transcode/upsample.
    if (audibleEnergyDb < -78.0f) {
        out.rollOffHz = nyquist;
        return out;
    }

    // Scan downward to determine active upper frequency extent.
    const float activeThresholdDb = std::max(-90.0f, midEnergyDb - 40.0f);
    float detectedRollOff = 0.0f;
    int consecutiveActive = 0;
    for (float f = nyquist - 500.0f; f >= 1000.0f; f -= 250.0f) {
        float bDb = bandMeanDb(f, f + 500.0f);
        if (bDb >= activeThresholdDb) {
            ++consecutiveActive;
            if (consecutiveActive >= 2) {
                detectedRollOff = f + 750.0f; // top edge of confirmed active band
                break;
            }
        } else {
            consecutiveActive = 0;
        }
    }
    if (detectedRollOff <= 0.0f) {
        detectedRollOff = nyquist;
    }

    // For 44.1 kHz / 48 kHz lossless: if energy extends cleanly past 20.5 kHz (> -90 dB), strictly LOSSLESS.
    if (sampleRate < 88200 && out.above205PeakDb >= -90.0f) {
        out.isLossyTranscodeSuspect = false;
        out.rollOffHz = std::min(nyquist, std::max(detectedRollOff, 20500.0f));
        return out;
    }

    // Detect brick-wall low-pass shelf cutoff strictly below 20.1 kHz (16 kHz / 19-20 kHz lossy MP3/AAC).
    float bestShelfFreq = 0.0f;
    float bestShelfDrop = 0.0f;
    const float maxShelfSearch = std::min(nyquist - 450.0f, 20100.0f);
    for (float fc = 14000.0f; fc <= maxShelfSearch; fc += 250.0f) {
        float eBelow = bandMeanDb(fc - 2500.0f, fc - 350.0f);
        float eAboveLocal = bandMeanDb(fc + 450.0f, std::min(nyquist - 200.0f, fc + 2500.0f));
        float eAboveWide = bandMeanDb(fc + 450.0f, std::min(nyquist - 200.0f, 21800.0f));
        float drop = eBelow - eAboveLocal;
        float wideDrop = eBelow - eAboveWide;
        if (eBelow > -72.0f && drop >= 26.0f && wideDrop >= 26.0f && eAboveWide < -82.0f) {
            if (drop > bestShelfDrop) {
                bestShelfDrop = drop;
                bestShelfFreq = fc;
            }
        }
    }

    if (sampleRate >= 88200) {
        out.rollOffHz = (bestShelfFreq > 0.0f && bestShelfFreq < 20100.0f)
            ? bestShelfFreq
            : std::min(detectedRollOff, nyquist);

        const float cdBelowDb = bandMeanDb(15000.0f, 21500.0f);
        const float shelfDropDb = cdBelowDb - out.ultrasonicNoiseFloorDb;
        const bool sharpCdShelf =
            (out.rollOffHz <= 24500.0f && cdBelowDb > -76.0f && shelfDropDb >= 30.0f);
        const bool zeroUltrasonicTail =
            (out.ultrasonicNoiseFloorDb < -105.0f && out.ultrasonicPeakDb < -98.0f);
        out.hasSharpCdShelf = sharpCdShelf;

        if (bestShelfFreq > 0.0f && bestShelfFreq < 20100.0f && zeroUltrasonicTail) {
            out.isLossyTranscodeSuspect = true;
            return out;
        }
        if (sharpCdShelf && zeroUltrasonicTail) {
            out.isFakeHiResUpsample = true;
            return out;
        }
        // Track highest ultrasonic tail extent (>= -105 dB) for verified 24-bit Hi-Res telemetry
        if (!zeroUltrasonicTail) {
            for (float uf = std::min(nyquist - 500.0f, 96000.0f); uf >= 24000.0f; uf -= 500.0f) {
                if (bandMeanDb(uf - 1000.0f, uf) >= -105.0f) {
                    out.rollOffHz = std::max(out.rollOffHz, std::min(nyquist, uf));
                    break;
                }
            }
        }
        return out;
    }

    if (bestShelfFreq > 0.0f && bestShelfFreq <= 20100.0f) {
        out.isLossyTranscodeSuspect = true;
        out.rollOffHz = bestShelfFreq;
        return out;
    }

    out.rollOffHz = std::min(detectedRollOff, nyquist);
    return out;
}

SpectralAnalysisOutput analyzeWindowsConsensus(
    const std::vector<std::vector<float>>& windowPowers,
    const std::vector<float>& combinedAvgPower,
    int sampleRate) {
    SpectralAnalysisOutput combined = analyzePowerSpectrum(combinedAvgPower, sampleRate);
    if (windowPowers.empty() || sampleRate <= 0) {
        return combined;
    }

    int activeCount = 0;
    int cdLossyHits = 0;
    int hiResFakeHits = 0;
    bool anyCleanAbove205 = false;
    bool anyUltrasonicTail = false;
    float peakRollOff = 0.0f;
    float bestUltrasonicDb = -140.0f;

    const float nyquist = static_cast<float>(sampleRate) * 0.5f;
    for (const auto& wp : windowPowers) {
        if (wp.size() < static_cast<size_t>(kAuditFftBins)) continue;
        // Skip silent windows when judging active frequency response
        double lowPowSum = 0.0;
        const int bEnd = std::min(kAuditFftBins - 1, static_cast<int>(10000.0f * kAuditFftSize / sampleRate));
        const int bStart = std::max(1, static_cast<int>(300.0f * kAuditFftSize / sampleRate));
        if (bEnd > bStart) {
            for (int b = bStart; b <= bEnd; ++b) lowPowSum += wp[static_cast<size_t>(b)];
            double meanDb = 10.0 * std::log10(std::max(lowPowSum / static_cast<double>(bEnd - bStart + 1), 1e-15));
            if (meanDb < -82.0) continue;
        }

        SpectralAnalysisOutput wOut = analyzePowerSpectrum(wp, sampleRate);
        ++activeCount;
        peakRollOff = std::max(peakRollOff, wOut.rollOffHz);
        bestUltrasonicDb = std::max(bestUltrasonicDb, wOut.ultrasonicNoiseFloorDb);

        if (wOut.above205PeakDb >= -90.0f) anyCleanAbove205 = true;
        if (wOut.ultrasonicNoiseFloorDb >= -105.0f || wOut.ultrasonicPeakDb >= -98.0f) {
            anyUltrasonicTail = true;
        }
        if (wOut.isLossyTranscodeSuspect) ++cdLossyHits;
        if (wOut.isFakeHiResUpsample) ++hiResFakeHits;
    }

    if (activeCount == 0) {
        return combined;
    }

    SpectralAnalysisOutput result = combined;
    result.rollOffHz = std::min(nyquist, std::max(combined.rollOffHz, peakRollOff));
    if (sampleRate >= 88200) {
        result.ultrasonicNoiseFloorDb = std::max(combined.ultrasonicNoiseFloorDb, bestUltrasonicDb);
        // Only flag UPSAMPLED when ALL active sampled windows show the 22.05/24 kHz shelf with zero ultrasonic tail.
        if (anyUltrasonicTail) {
            result.isFakeHiResUpsample = false;
            result.isLossyTranscodeSuspect = false;
        } else {
            result.isFakeHiResUpsample = (hiResFakeHits == activeCount);
            result.isLossyTranscodeSuspect = (cdLossyHits == activeCount);
        }
    } else {
        if (anyCleanAbove205) {
            result.isLossyTranscodeSuspect = false;
            result.rollOffHz = std::min(nyquist, std::max(result.rollOffHz, 20500.0f));
        } else {
            result.isLossyTranscodeSuspect = (cdLossyHits == activeCount);
        }
        result.isFakeHiResUpsample = false;
    }
    return result;
}

struct AuditDecodeContext {
    BufferedFdStream stream;
    Md5Hasher md5;
    KWeightFilter kFilter;
    TruePeakDetector truePeak;

    int32_t sampleRate = 0;
    int32_t channels = 0;
    int32_t bitsPerSample = 0;
    uint64_t totalSamplesHeader = 0;
    uint64_t decodedSamples = 0;
    uint8_t streaminfoMd5[16]{};
    bool hasStreaminfo = false;
    bool streaminfoMd5AllZero = true;
    bool sampledAuditMode = false;
    int32_t crcErrorCount = 0;
    std::string errorMessage;
    std::vector<std::vector<float>> sampledWindowPowers;

    // 12 evenly spaced 4096-sample windows (Left and Right channels for cancellation-free FFT)
    std::array<uint64_t, kNumAuditWindows> winStarts{};
    bool fixedWindowSchedule = false;
    std::vector<std::array<float, kAuditFftSize>> winCh0;
    std::vector<std::array<float, kAuditFftSize>> winCh1;
    std::array<size_t, kNumAuditWindows> winFilled{};
    uint64_t fallbackStride = 4096;
    uint64_t nextFallbackStart = 0;
    int nextFallbackSlot = 0;

    // ITU-R BS.1770-4 sub-block accumulators (100 ms sub-blocks -> 400 ms 75% overlap blocks)
    uint64_t subBlockLen = 4800;
    uint64_t subBlockCount = 0;
    std::vector<double> subChEnergyAccum;
    std::array<std::vector<double>, 4> subHistory;
    size_t subHistoryCount = 0;
    std::vector<double> gatingBlockPowers;
    double totalFilteredEnergy = 0.0;

    // Official TT DR (3-second non-overlapping blocks)
    uint64_t drBlockLen = 144000;
    uint64_t drBlockCount = 0;
    std::vector<double> drChSumSq;
    std::vector<float> drChPeak;
    std::vector<std::vector<double>> drBlockRmsPerCh;
    std::vector<std::vector<float>> drBlockPeakPerCh;

    std::vector<uint8_t> md5Scratch;
};

void initContextStreamFormat(AuditDecodeContext* ctx, const FLAC__StreamMetadata_StreamInfo& si) {
    ctx->hasStreaminfo = true;
    ctx->sampleRate = static_cast<int32_t>(si.sample_rate);
    ctx->channels = static_cast<int32_t>(si.channels);
    ctx->bitsPerSample = static_cast<int32_t>(si.bits_per_sample);
    ctx->totalSamplesHeader = si.total_samples;
    std::memcpy(ctx->streaminfoMd5, si.md5sum, 16);

    bool allZero = true;
    for (int i = 0; i < 16; ++i) {
        if (ctx->streaminfoMd5[i] != 0) {
            allZero = false;
            break;
        }
    }
    ctx->streaminfoMd5AllZero = allZero;

    ctx->kFilter.init(ctx->sampleRate, ctx->channels);
    ctx->truePeak.reset(ctx->channels);

    ctx->subBlockLen = static_cast<uint64_t>(std::max(1, ctx->sampleRate / 10));
    ctx->subChEnergyAccum.assign(static_cast<size_t>(ctx->channels), 0.0);
    for (auto& v : ctx->subHistory) {
        v.assign(static_cast<size_t>(ctx->channels), 0.0);
    }

    ctx->drBlockLen = static_cast<uint64_t>(std::max(1, ctx->sampleRate * 3));
    ctx->drChSumSq.assign(static_cast<size_t>(ctx->channels), 0.0);
    ctx->drChPeak.assign(static_cast<size_t>(ctx->channels), 0.0f);
    ctx->drBlockRmsPerCh.resize(static_cast<size_t>(ctx->channels));
    ctx->drBlockPeakPerCh.resize(static_cast<size_t>(ctx->channels));

    ctx->winCh0.assign(kNumAuditWindows, {});
    ctx->winCh1.assign(kNumAuditWindows, {});
    ctx->winFilled.fill(0);

    if (ctx->totalSamplesHeader >= static_cast<uint64_t>(kAuditFftSize)) {
        ctx->fixedWindowSchedule = true;
        const uint64_t maxStart = ctx->totalSamplesHeader - static_cast<uint64_t>(kAuditFftSize);
        for (int k = 0; k < kNumAuditWindows; ++k) {
            ctx->winStarts[static_cast<size_t>(k)] =
                (maxStart * static_cast<uint64_t>(k)) / static_cast<uint64_t>(kNumAuditWindows - 1);
        }
    } else if (ctx->totalSamplesHeader > 0) {
        ctx->fixedWindowSchedule = true;
        ctx->winStarts.fill(0);
    } else {
        ctx->fixedWindowSchedule = false;
        ctx->fallbackStride = static_cast<uint64_t>(std::max(kAuditFftSize, ctx->sampleRate * 5));
        ctx->nextFallbackStart = 0;
        ctx->nextFallbackSlot = 0;
    }
}

void auditMetadataCb(
    const FLAC__StreamDecoder*,
    const FLAC__StreamMetadata* metadata,
    void* clientData) {
    auto* ctx = static_cast<AuditDecodeContext*>(clientData);
    if (metadata->type == FLAC__METADATA_TYPE_STREAMINFO && !ctx->hasStreaminfo) {
        initContextStreamFormat(ctx, metadata->data.stream_info);
    }
}

void auditErrorCb(
    const FLAC__StreamDecoder*,
    FLAC__StreamDecoderErrorStatus status,
    void* clientData) {
    auto* ctx = static_cast<AuditDecodeContext*>(clientData);
    ++ctx->crcErrorCount;
    if (ctx->errorMessage.empty()) {
        ctx->errorMessage = FLAC__StreamDecoderErrorStatusString[status];
    }
}

inline double channelLufsWeight(int ch, int totalChannels) noexcept {
    if (totalChannels == 6 && ch == 3) return 0.0; // LFE excluded in BS.1770-4
    if (totalChannels >= 5 && (ch == 4 || ch == 5)) return 1.4125375446227544; // +1.5 dB surround
    return 1.0;
}

inline void processAuditNormalizedSamples(
    AuditDecodeContext* ctx,
    const float* interleaved,
    uint32_t blockSize,
    int channels) {
    const uint64_t frameStartSample = ctx->decodedSamples;

    for (uint32_t i = 0; i < blockSize; ++i) {
        const uint64_t sampleIndex = frameStartSample + i;

        float ch0Sample = 0.0f;
        float ch1Sample = 0.0f;

        for (int ch = 0; ch < channels; ++ch) {
            const float x = interleaved[static_cast<size_t>(i) * static_cast<size_t>(channels) + static_cast<size_t>(ch)];
            if (ch == 0) ch0Sample = x;
            if (ch == 1) ch1Sample = x;

            ctx->truePeak.processSample(ch, x);

            const double yk = ctx->kFilter.processSample(ch, x);
            const double ykSq = yk * yk;
            ctx->subChEnergyAccum[static_cast<size_t>(ch)] += ykSq;
            ctx->totalFilteredEnergy += channelLufsWeight(ch, channels) * ykSq;

            ctx->drChSumSq[static_cast<size_t>(ch)] += static_cast<double>(x) * static_cast<double>(x);
            const float absX = std::fabs(x);
            if (absX > ctx->drChPeak[static_cast<size_t>(ch)]) {
                ctx->drChPeak[static_cast<size_t>(ch)] = absX;
            }
        }
        if (channels == 1) {
            ch1Sample = ch0Sample;
        }

        if (ctx->fixedWindowSchedule) {
            for (int w = 0; w < kNumAuditWindows; ++w) {
                const uint64_t ws = ctx->winStarts[static_cast<size_t>(w)];
                if (sampleIndex >= ws && sampleIndex < ws + static_cast<uint64_t>(kAuditFftSize)) {
                    const size_t offset = static_cast<size_t>(sampleIndex - ws);
                    ctx->winCh0[static_cast<size_t>(w)][offset] = ch0Sample;
                    ctx->winCh1[static_cast<size_t>(w)][offset] = ch1Sample;
                    if (offset + 1 > ctx->winFilled[static_cast<size_t>(w)]) {
                        ctx->winFilled[static_cast<size_t>(w)] = offset + 1;
                    }
                }
            }
        } else {
            if (sampleIndex >= ctx->nextFallbackStart && ctx->nextFallbackSlot < kNumAuditWindows) {
                const size_t offset = static_cast<size_t>(sampleIndex - ctx->nextFallbackStart);
                if (offset < static_cast<size_t>(kAuditFftSize)) {
                    ctx->winCh0[static_cast<size_t>(ctx->nextFallbackSlot)][offset] = ch0Sample;
                    ctx->winCh1[static_cast<size_t>(ctx->nextFallbackSlot)][offset] = ch1Sample;
                    ctx->winFilled[static_cast<size_t>(ctx->nextFallbackSlot)] = offset + 1;
                }
                if (offset + 1 == static_cast<size_t>(kAuditFftSize)) {
                    ++ctx->nextFallbackSlot;
                    ctx->nextFallbackStart += ctx->fallbackStride;
                }
            }
        }

        // 100 ms LUFS sub-block boundary
        ++ctx->subBlockCount;
        if (ctx->subBlockCount >= ctx->subBlockLen) {
            const size_t histIdx = ctx->subHistoryCount % 4;
            for (int ch = 0; ch < channels; ++ch) {
                ctx->subHistory[histIdx][static_cast<size_t>(ch)] =
                    ctx->subChEnergyAccum[static_cast<size_t>(ch)] / static_cast<double>(ctx->subBlockCount);
                ctx->subChEnergyAccum[static_cast<size_t>(ch)] = 0.0;
            }
            ctx->subBlockCount = 0;
            ++ctx->subHistoryCount;

            if (ctx->subHistoryCount >= 4) {
                double zBlock = 0.0;
                for (int ch = 0; ch < channels; ++ch) {
                    double chMean400 = 0.25 * (
                        ctx->subHistory[0][static_cast<size_t>(ch)] +
                        ctx->subHistory[1][static_cast<size_t>(ch)] +
                        ctx->subHistory[2][static_cast<size_t>(ch)] +
                        ctx->subHistory[3][static_cast<size_t>(ch)]);
                    zBlock += channelLufsWeight(ch, channels) * chMean400;
                }
                if (zBlock > 0.0) {
                    double lBlock = -0.691 + 10.0 * std::log10(zBlock);
                    if (lBlock > -70.0) {
                        ctx->gatingBlockPowers.push_back(zBlock);
                    }
                }
            }
        }

        // 3-second TT/DR block boundary
        ++ctx->drBlockCount;
        if (ctx->drBlockCount >= ctx->drBlockLen) {
            for (int ch = 0; ch < channels; ++ch) {
                double rms = std::sqrt(
                    2.0 * ctx->drChSumSq[static_cast<size_t>(ch)] / static_cast<double>(ctx->drBlockCount));
                ctx->drBlockRmsPerCh[static_cast<size_t>(ch)].push_back(rms);
                ctx->drBlockPeakPerCh[static_cast<size_t>(ch)].push_back(
                    ctx->drChPeak[static_cast<size_t>(ch)]);
                ctx->drChSumSq[static_cast<size_t>(ch)] = 0.0;
                ctx->drChPeak[static_cast<size_t>(ch)] = 0.0f;
            }
            ctx->drBlockCount = 0;
        }
    }

    ctx->decodedSamples += blockSize;
}

FLAC__StreamDecoderWriteStatus auditWriteCb(
    const FLAC__StreamDecoder*,
    const FLAC__Frame* frame,
    const FLAC__int32* const buffer[],
    void* clientData) {
    auto* ctx = static_cast<AuditDecodeContext*>(clientData);

    const int channels = static_cast<int>(frame->header.channels);
    const int bitsPerSample = static_cast<int>(frame->header.bits_per_sample);
    const uint32_t blockSize = frame->header.blocksize;

    if (!ctx->hasStreaminfo) {
        FLAC__StreamMetadata_StreamInfo synth{};
        synth.sample_rate = frame->header.sample_rate;
        synth.channels = frame->header.channels;
        synth.bits_per_sample = frame->header.bits_per_sample;
        synth.total_samples = 0;
        initContextStreamFormat(ctx, synth);
    }

    if (channels != ctx->channels || bitsPerSample != ctx->bitsPerSample) {
        return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
    }

    // 1. Exact FLAC spec little-endian packed PCM MD5 update
    const int bytesPerSample = (bitsPerSample + 7) / 8;
    const size_t frameByteCount =
        static_cast<size_t>(blockSize) * static_cast<size_t>(channels) * static_cast<size_t>(bytesPerSample);
    if (ctx->md5Scratch.size() < frameByteCount) {
        ctx->md5Scratch.resize(frameByteCount);
    }
    uint8_t* dst = ctx->md5Scratch.data();
    size_t writePos = 0;
    for (uint32_t i = 0; i < blockSize; ++i) {
        for (int ch = 0; ch < channels; ++ch) {
            const uint32_t u = static_cast<uint32_t>(buffer[ch][i]);
            for (int b = 0; b < bytesPerSample; ++b) {
                dst[writePos++] = static_cast<uint8_t>((u >> (8 * b)) & 0xFFu);
            }
        }
    }
    ctx->md5.update(dst, writePos);

    // 2. Normalized float32 scale: 2^(bitsPerSample - 1)
    const float invFullScale = 1.0f / static_cast<float>(1ULL << (bitsPerSample - 1));
    thread_local std::vector<float> normScratch;
    const size_t needed = static_cast<size_t>(blockSize) * static_cast<size_t>(channels);
    if (normScratch.size() < needed) {
        normScratch.resize(needed);
    }
    for (uint32_t i = 0; i < blockSize; ++i) {
        for (int ch = 0; ch < channels; ++ch) {
            normScratch[static_cast<size_t>(i) * static_cast<size_t>(channels) + static_cast<size_t>(ch)] =
                static_cast<float>(buffer[ch][i]) * invFullScale;
        }
    }

    processAuditNormalizedSamples(ctx, normScratch.data(), blockSize, channels);
    return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
}

} // namespace

FlacAuditorEngine& FlacAuditorEngine::instance() {
    static FlacAuditorEngine inst;
    return inst;
}

FlacAuditorEngine::~FlacAuditorEngine() {
    shutdown();
}

void FlacAuditorEngine::init(int numWorkers) {
    std::lock_guard<std::mutex> lock(poolMutex_);
    if (initialized_) return;

    const int count = std::clamp(numWorkers, 1, 8);
    stopping_ = false;
    initialized_ = true;
    workers_.reserve(static_cast<size_t>(count));
    for (int i = 0; i < count; ++i) {
        workers_.emplace_back(&FlacAuditorEngine::workerLoop, this, i);
    }
    LOGI("FlacAuditorEngine initialized with %d worker threads", count);
}

void FlacAuditorEngine::shutdown() {
    std::vector<std::thread> toJoin;
    {
        std::lock_guard<std::mutex> lock(poolMutex_);
        if (!initialized_) return;
        stopping_ = true;
        initialized_ = false;
    }
    poolCv_.notify_all();
    toJoin.swap(workers_);
    for (auto& t : toJoin) {
        if (t.joinable()) t.join();
    }
    std::lock_guard<std::mutex> lock(poolMutex_);
    while (!tasks_.empty()) tasks_.pop();
}

void FlacAuditorEngine::ensureInitialized() {
    std::lock_guard<std::mutex> lock(poolMutex_);
    if (!initialized_) {
        stopping_ = false;
        initialized_ = true;
        for (int i = 0; i < 4; ++i) {
            workers_.emplace_back(&FlacAuditorEngine::workerLoop, this, i);
        }
    }
}

void FlacAuditorEngine::workerLoop(int workerIndex) {
    t_isPoolWorker = true;

#ifdef __linux__
    long numCores = ::sysconf(_SC_NPROCESSORS_CONF);
    if (numCores >= 8) {
        cpu_set_t cpuset;
        CPU_ZERO(&cpuset);
        const int targetCore = 4 + (workerIndex % 4);
        CPU_SET(targetCore, &cpuset);
        ::sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
    }
#endif

    while (true) {
        std::function<void()> task;
        {
            std::unique_lock<std::mutex> lock(poolMutex_);
            poolCv_.wait(lock, [this]() { return stopping_ || !tasks_.empty(); });
            if (stopping_ && tasks_.empty()) {
                return;
            }
            task = std::move(tasks_.front());
            tasks_.pop();
        }
        task();
    }
}

template <typename Fn>
auto FlacAuditorEngine::runOnPoolOrInline(Fn&& fn) -> std::future<decltype(fn())> {
    using Ret = decltype(fn());
    auto taskPtr = std::make_shared<std::packaged_task<Ret()>>(std::forward<Fn>(fn));
    std::future<Ret> fut = taskPtr->get_future();

    if (t_isPoolWorker) {
        (*taskPtr)();
        return fut;
    }

    ensureInitialized();
    {
        std::lock_guard<std::mutex> lock(poolMutex_);
        if (stopping_ || workers_.empty()) {
            (*taskPtr)();
            return fut;
        }
        tasks_.emplace([taskPtr]() { (*taskPtr)(); });
    }
    poolCv_.notify_one();
    return fut;
}

AuditResultNative FlacAuditorEngine::auditFlacFd(int fd, bool closeFd) {
    if (fd < 0) {
        AuditResultNative res;
        res.verdict = AuditVerdictNative::CRC_ERROR;
        res.errorMessage = "Invalid file descriptor";
        return res;
    }
    auto fut = runOnPoolOrInline([this, fd, closeFd]() {
        return auditFlacFdImpl(fd, closeFd);
    });
    return fut.get();
}

AuditResultNative FlacAuditorEngine::auditFlacFdImpl(int fd, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    AuditResultNative result;

    auto ctx = std::make_unique<AuditDecodeContext>();
    ctx->stream.attach(fd);

    const AudioContainerType container = detectAudioContainerFd(fd);
    result.codec = [&]() -> std::string {
        switch (container) {
            case AudioContainerType::WAV: return "WAV";
            case AudioContainerType::AIFF: return "AIFF";
            case AudioContainerType::ALAC: return "ALAC";
            case AudioContainerType::MP4_LOSSY: return "AAC";
            default: return "FLAC";
        }
    }();
    FLAC__bool ok = 1;
    FLAC__StreamDecoderState decState = FLAC__STREAM_DECODER_END_OF_STREAM;

    if (container == AudioContainerType::WAV || container == AudioContainerType::AIFF) {
        WavAiffReader reader;
        if (!reader.open(fd)) {
            result.verdict = AuditVerdictNative::CRC_ERROR;
            result.errorMessage = "Corrupt or unsupported WAV/AIFF PCM header";
            return result;
        }
        const PcmStreamInfo& info = reader.info();
        FLAC__StreamMetadata_StreamInfo synth{};
        synth.sample_rate = static_cast<unsigned>(info.sampleRate);
        synth.channels = static_cast<unsigned>(info.channels);
        synth.bits_per_sample = static_cast<unsigned>(info.isFloat ? 32 : info.bitsPerSample);
        synth.total_samples = info.totalFrames;
        initContextStreamFormat(ctx.get(), synth);
        ctx->streaminfoMd5AllZero = true;

        std::vector<float> floatBlock(4096u * static_cast<size_t>(info.channels));
        while (true) {
            const size_t got = reader.readFramesFloat(floatBlock.data(), 4096u);
            if (got == 0) break;
            processAuditNormalizedSamples(ctx.get(), floatBlock.data(), static_cast<uint32_t>(got), info.channels);
        }
    } else if (container == AudioContainerType::ALAC || container == AudioContainerType::MP4_LOSSY) {
        std::lock_guard<std::mutex> alacGuard(gAlacCodecMutex);
        AlacReader reader;
        if (!reader.open(fd)) {
            result.verdict = AuditVerdictNative::CRC_ERROR;
            result.errorMessage = "Corrupt or unsupported ALAC/M4A stream";
            return result;
        }
        const PcmStreamInfo& info = reader.info();
        result.codec = reader.codecName();
        FLAC__StreamMetadata_StreamInfo synth{};
        synth.sample_rate = static_cast<unsigned>(info.sampleRate);
        synth.channels = static_cast<unsigned>(info.channels);
        synth.bits_per_sample = static_cast<unsigned>(info.bitsPerSample);
        synth.total_samples = info.totalFrames;
        initContextStreamFormat(ctx.get(), synth);
        ctx->streaminfoMd5AllZero = true;
        ctx->sampledAuditMode = true;

        const int32_t ch = std::max(1, info.channels);
        const int32_t sr = std::max(8000, info.sampleRate);
        const int64_t durUs = reader.durationUs() > 0
            ? reader.durationUs()
            : (info.totalFrames > 0 ? static_cast<int64_t>((info.totalFrames * 1000000ULL) / static_cast<uint64_t>(sr)) : 0LL);

        const std::vector<float> hann = makeHannWindow(kAuditFftSize);
        std::vector<float> tempWin(kAuditFftSize, 0.0f);
        std::vector<float> ch0Buf(kAuditFftSize, 0.0f);
        std::vector<float> ch1Buf(kAuditFftSize, 0.0f);
        std::vector<kiss_fft_cpx> fftOut(kAuditFftBins);
        KissFftrPlan fftPlan(kAuditFftSize);
        const float invNormSq = 1.0f / ((kAuditFftSize * 0.25f) * (kAuditFftSize * 0.25f));

        std::vector<float> floatBlock(static_cast<size_t>(kAuditFftSize) * static_cast<size_t>(ch));

        auto decodeAndSampleWindow = [&](int64_t maxFramesToRead) {
            std::vector<float> winPow(kAuditFftBins, 0.0f);
            int winAccum = 0;
            int64_t readSoFar = 0;
            while (readSoFar < maxFramesToRead) {
                const size_t want = static_cast<size_t>(std::min<int64_t>(kAuditFftSize, maxFramesToRead - readSoFar));
                const size_t got = reader.readFramesFloat(floatBlock.data(), want);
                if (got == 0) break;
                readSoFar += static_cast<int64_t>(got);
                processAuditNormalizedSamples(ctx.get(), floatBlock.data(), static_cast<uint32_t>(got), ch);

                if (got == static_cast<size_t>(kAuditFftSize)) {
                    for (size_t s = 0; s < got; ++s) {
                        ch0Buf[s] = floatBlock[s * static_cast<size_t>(ch)];
                        ch1Buf[s] = (ch >= 2) ? floatBlock[s * static_cast<size_t>(ch) + 1u] : ch0Buf[s];
                    }
                    float pk = 0.0f;
                    double sq = 0.0;
                    simd::computePeakAndSumSq(ch0Buf.data(), kAuditFftSize, pk, sq);
                    const double rmsDb = 10.0 * std::log10(std::max(sq / kAuditFftSize, 1e-15));
                    if (rmsDb >= -78.0) {
                        simd::applyWindow(ch0Buf.data(), hann.data(), tempWin.data(), kAuditFftSize);
                        kiss_fftr(fftPlan.cfg, tempWin.data(), fftOut.data());
                        simd::accumulatePowerSpectrum(fftOut.data(), winPow.data(), kAuditFftBins);
                        if (ch >= 2) {
                            simd::applyWindow(ch1Buf.data(), hann.data(), tempWin.data(), kAuditFftSize);
                            kiss_fftr(fftPlan.cfg, tempWin.data(), fftOut.data());
                            simd::accumulatePowerSpectrum(fftOut.data(), winPow.data(), kAuditFftBins);
                            winAccum += 2;
                        } else {
                            winAccum += 1;
                        }
                    }
                }
            }
            if (winAccum > 0) {
                const float scale = invNormSq / static_cast<float>(winAccum);
                for (int b = 0; b < kAuditFftBins; ++b) {
                    winPow[static_cast<size_t>(b)] *= scale;
                }
                ctx->sampledWindowPowers.push_back(std::move(winPow));
            }
        };

        // Sample 5 distinct 2-second active musical windows across 15%, 30%, 50%, 70%, 85% of durationUs
        if (durUs >= 4000000LL) {
            constexpr int kPcts[5] = {15, 30, 50, 70, 85};
            const int64_t framesPerWindow = static_cast<int64_t>(sr) * 2LL;
            const int64_t maxStartUs = std::max<int64_t>(0LL, durUs - 2000000LL);
            for (int pct : kPcts) {
                const int64_t targetUs = std::min<int64_t>((durUs * pct) / 100LL, maxStartUs);
                if (reader.seekUs(targetUs)) {
                    decodeAndSampleWindow(framesPerWindow);
                }
            }
        } else {
            // Short clip (< 4s): decode full clip linearly cleanly
            const int64_t maxFrames = std::max<int64_t>(static_cast<int64_t>(info.totalFrames), static_cast<int64_t>(sr) * 4LL);
            decodeAndSampleWindow(maxFrames);
        }
    } else {
        UniqueFlacDecoder decoder(FLAC__stream_decoder_new());
        if (!decoder) {
            result.verdict = AuditVerdictNative::CRC_ERROR;
            result.errorMessage = "Failed to allocate FLAC decoder";
            return result;
        }

        FLAC__stream_decoder_set_md5_checking(decoder.get(), false);
        FLAC__stream_decoder_set_metadata_respond(decoder.get(), FLAC__METADATA_TYPE_STREAMINFO);

        FLAC__StreamDecoderInitStatus initStatus = FLAC__stream_decoder_init_stream(
            decoder.get(),
            BufferedFdStream::readCb,
            BufferedFdStream::seekCb,
            BufferedFdStream::tellCb,
            BufferedFdStream::lengthCb,
            BufferedFdStream::eofCb,
            auditWriteCb,
            auditMetadataCb,
            auditErrorCb,
            ctx.get());

        if (initStatus != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            result.verdict = AuditVerdictNative::CRC_ERROR;
            result.errorMessage = FLAC__StreamDecoderInitStatusString[initStatus];
            return result;
        }

        ok = FLAC__stream_decoder_process_until_end_of_stream(decoder.get());
        decState = FLAC__stream_decoder_get_state(decoder.get());
        decoder.reset(); // finish + delete cleanly
    }

    if (!ctx->hasStreaminfo || ctx->sampleRate <= 0 || ctx->channels <= 0 || ctx->bitsPerSample <= 0) {
        result.verdict = AuditVerdictNative::CRC_ERROR;
        result.errorMessage = ctx->errorMessage.empty() ? "Missing or invalid audio stream header" : ctx->errorMessage;
        return result;
    }

    const uint64_t effectiveSamples = (ctx->sampledAuditMode && ctx->totalSamplesHeader > 0)
        ? ctx->totalSamplesHeader
        : ((ctx->decodedSamples > 0) ? ctx->decodedSamples : ctx->totalSamplesHeader);

    result.sampleRate = ctx->sampleRate;
    result.bitDepth = ctx->bitsPerSample;
    result.channels = ctx->channels;
    result.totalSamples = static_cast<int64_t>(effectiveSamples);
    result.durationMs = (ctx->sampleRate > 0)
        ? static_cast<int64_t>((effectiveSamples * 1000ULL) / static_cast<uint64_t>(ctx->sampleRate))
        : 0;
    result.bitrateKbps = (result.durationMs > 0 && ctx->stream.fileSize() > 0)
        ? static_cast<int32_t>((ctx->stream.fileSize() * 8ULL) / static_cast<uint64_t>(result.durationMs))
        : 0;

    uint8_t computedMd5[16]{};
    ctx->md5.finalize(computedMd5);
    result.streaminfoMd5Hex = Md5Hasher::toHex(ctx->streaminfoMd5);
    result.computedMd5Hex = Md5Hasher::toHex(computedMd5);
    result.md5Match = (!ctx->streaminfoMd5AllZero) &&
                      (std::memcmp(ctx->streaminfoMd5, computedMd5, 16) == 0);
    result.crcErrorCount = ctx->crcErrorCount;
    result.errorMessage = ctx->errorMessage;

    // 4x True Peak (dBTP)
    result.truePeakDbtp = 20.0f * std::log10(std::max(ctx->truePeak.maxTruePeak(), 1e-10f));

    // ITU-R BS.1770-4 Integrated LUFS
    if (!ctx->gatingBlockPowers.empty()) {
        double sumAbs = 0.0;
        for (double z : ctx->gatingBlockPowers) sumAbs += z;
        const double meanAbs = sumAbs / static_cast<double>(ctx->gatingBlockPowers.size());
        const double gammaR = -0.691 + 10.0 * std::log10(std::max(meanAbs, 1e-15)) - 10.0;

        double sumRel = 0.0;
        size_t relCount = 0;
        for (double z : ctx->gatingBlockPowers) {
            const double l = -0.691 + 10.0 * std::log10(std::max(z, 1e-15));
            if (l > gammaR) {
                sumRel += z;
                ++relCount;
            }
        }
        if (relCount > 0) {
            const double meanRel = sumRel / static_cast<double>(relCount);
            result.integratedLufs = static_cast<float>(
                std::max(-96.0, -0.691 + 10.0 * std::log10(std::max(meanRel, 1e-15))));
        } else {
            result.integratedLufs = -70.0f;
        }
    } else if (ctx->decodedSamples > 0) {
        const double meanE = ctx->totalFilteredEnergy / static_cast<double>(ctx->decodedSamples);
        result.integratedLufs = static_cast<float>(
            std::max(-96.0, -0.691 + 10.0 * std::log10(std::max(meanE, 1e-15))));
    } else {
        result.integratedLufs = -96.0f;
    }

    // Official TT/DR (DR1 - DR20)
    if (ctx->drBlockRmsPerCh[0].empty() && ctx->drBlockCount > 0) {
        for (int ch = 0; ch < ctx->channels; ++ch) {
            double rms = std::sqrt(
                2.0 * ctx->drChSumSq[static_cast<size_t>(ch)] / static_cast<double>(ctx->drBlockCount));
            ctx->drBlockRmsPerCh[static_cast<size_t>(ch)].push_back(rms);
            ctx->drBlockPeakPerCh[static_cast<size_t>(ch)].push_back(
                ctx->drChPeak[static_cast<size_t>(ch)]);
        }
    }
    if (!ctx->drBlockRmsPerCh[0].empty()) {
        double sumChannelDr = 0.0;
        int activeChannels = 0;
        for (int ch = 0; ch < ctx->channels; ++ch) {
            if (ctx->channels == 6 && ch == 3) continue; // Skip LFE
            auto& rmsVec = ctx->drBlockRmsPerCh[static_cast<size_t>(ch)];
            auto& peakVec = ctx->drBlockPeakPerCh[static_cast<size_t>(ch)];
            if (rmsVec.empty()) continue;

            std::sort(rmsVec.begin(), rmsVec.end(), std::greater<double>());
            std::sort(peakVec.begin(), peakVec.end(), std::greater<float>());

            const size_t topCount = std::max<size_t>(1, (rmsVec.size() * 2 + 5) / 10);
            double sumTopSq = 0.0;
            for (size_t i = 0; i < topCount; ++i) {
                sumTopSq += rmsVec[i] * rmsVec[i];
            }
            const double rmsTop20 = std::sqrt(sumTopSq / static_cast<double>(topCount));
            const double effPeak = (peakVec.size() >= 2) ? peakVec[1] : peakVec[0];
            if (rmsTop20 > 1e-9 && effPeak > 1e-9) {
                sumChannelDr += 20.0 * std::log10(effPeak / rmsTop20);
                ++activeChannels;
            }
        }
        if (activeChannels > 0) {
            result.drPeakToRmsDb = static_cast<float>(sumChannelDr / activeChannels);
            result.drScore = std::clamp(static_cast<int32_t>(std::lround(result.drPeakToRmsDb)), 1, 20);
        } else {
            result.drPeakToRmsDb = 0.0f;
            result.drScore = 1;
        }
    }

    // Batch 4096-pt Hann KissFFT across active sampled windows (NEON accelerated)
    {
        SpectralAnalysisOutput spectral;

        if (!ctx->sampledWindowPowers.empty()) {
            std::vector<float> avgPower(kAuditFftBins, 0.0f);
            const float invWinCount = 1.0f / static_cast<float>(ctx->sampledWindowPowers.size());
            for (const auto& wp : ctx->sampledWindowPowers) {
                for (int b = 0; b < kAuditFftBins; ++b) {
                    avgPower[static_cast<size_t>(b)] += wp[static_cast<size_t>(b)] * invWinCount;
                }
            }
            spectral = analyzeWindowsConsensus(ctx->sampledWindowPowers, avgPower, ctx->sampleRate);
        } else {
            const std::vector<float> hann = makeHannWindow(kAuditFftSize);
            std::vector<float> avgPower(kAuditFftBins, 0.0f);
            std::vector<float> tempWin(kAuditFftSize, 0.0f);
            std::vector<kiss_fft_cpx> fftOut(kAuditFftBins);
            KissFftrPlan fftPlan(kAuditFftSize);

            const float invNormSq = 1.0f / ((kAuditFftSize * 0.25f) * (kAuditFftSize * 0.25f));
            int activeWindows = 0;
            int totalValidWindows = 0;
            std::vector<std::vector<float>> perWindowPowers;

            for (int w = 0; w < kNumAuditWindows; ++w) {
                if (ctx->winFilled[static_cast<size_t>(w)] == 0) continue;
                ++totalValidWindows;

                float ch0Peak = 0.0f;
                double ch0Sq = 0.0;
                simd::computePeakAndSumSq(
                    ctx->winCh0[static_cast<size_t>(w)].data(), kAuditFftSize, ch0Peak, ch0Sq);
                double rmsDb = 10.0 * std::log10(std::max(ch0Sq / kAuditFftSize, 1e-15));
                if (rmsDb < -80.0) continue;

                std::vector<float> wp(kAuditFftBins, 0.0f);
                // Accumulate Ch0
                simd::applyWindow(
                    ctx->winCh0[static_cast<size_t>(w)].data(), hann.data(), tempWin.data(), kAuditFftSize);
                kiss_fftr(fftPlan.cfg, tempWin.data(), fftOut.data());
                simd::accumulatePowerSpectrum(fftOut.data(), wp.data(), kAuditFftBins);

                int chCount = 1;
                // Accumulate Ch1 (avoids anti-phase stereo cancellation)
                if (ctx->channels >= 2) {
                    simd::applyWindow(
                        ctx->winCh1[static_cast<size_t>(w)].data(), hann.data(), tempWin.data(), kAuditFftSize);
                    kiss_fftr(fftPlan.cfg, tempWin.data(), fftOut.data());
                    simd::accumulatePowerSpectrum(fftOut.data(), wp.data(), kAuditFftBins);
                    chCount = 2;
                }
                activeWindows += chCount;
                const float wScale = invNormSq / static_cast<float>(chCount);
                for (int b = 0; b < kAuditFftBins; ++b) {
                    avgPower[static_cast<size_t>(b)] += wp[static_cast<size_t>(b)];
                    wp[static_cast<size_t>(b)] *= wScale;
                }
                perWindowPowers.push_back(std::move(wp));
            }

            // Fallback if track is quieter than -80 dBFS
            if (activeWindows == 0 && totalValidWindows > 0) {
                for (int w = 0; w < kNumAuditWindows; ++w) {
                    if (ctx->winFilled[static_cast<size_t>(w)] == 0) continue;
                    simd::applyWindow(
                        ctx->winCh0[static_cast<size_t>(w)].data(), hann.data(), tempWin.data(), kAuditFftSize);
                    kiss_fftr(fftPlan.cfg, tempWin.data(), fftOut.data());
                    simd::accumulatePowerSpectrum(fftOut.data(), avgPower.data(), kAuditFftBins);
                    activeWindows += 1;
                }
            }

            if (activeWindows > 0) {
                const float scale = invNormSq / static_cast<float>(activeWindows);
                for (int b = 0; b < kAuditFftBins; ++b) {
                    avgPower[static_cast<size_t>(b)] *= scale;
                }
            }

            spectral = perWindowPowers.empty()
                ? analyzePowerSpectrum(avgPower, ctx->sampleRate)
                : analyzeWindowsConsensus(perWindowPowers, avgPower, ctx->sampleRate);
        }

        result.rollOffHz = spectral.rollOffHz;
        result.ultrasonicNoiseFloorDb = spectral.ultrasonicNoiseFloorDb;
        result.highFreqSlopeDbPerOct = spectral.highFreqSlopeDbPerOct;

        if (!ok && decState == FLAC__STREAM_DECODER_ABORTED && result.crcErrorCount == 0) {
            result.crcErrorCount = 1;
        }

        if (!ctx->streaminfoMd5AllZero && !result.md5Match) {
            result.verdict = AuditVerdictNative::MD5_MISMATCH;
        } else if (result.crcErrorCount > 0) {
            result.verdict = AuditVerdictNative::CRC_ERROR;
        } else if (container == AudioContainerType::MP4_LOSSY || result.codec == "AAC") {
            result.verdict = AuditVerdictNative::LOSSY_TRANSCODE_SUSPECT;
        } else if (spectral.isLossyTranscodeSuspect) {
            result.verdict = AuditVerdictNative::LOSSY_TRANSCODE_SUSPECT;
        } else if (spectral.isFakeHiResUpsample) {
            result.verdict = AuditVerdictNative::FAKE_HIRES_UPSAMPLE;
        } else {
            result.verdict = AuditVerdictNative::VERIFIED_LOSSLESS;
        }
    }

    return result;
}

SpectrogramResultNative FlacAuditorEngine::generateSpectrogramFd(
    int fd, int targetTimeBins, int targetFreqBins, bool closeFd) {
    if (fd < 0 || targetTimeBins <= 0 || targetFreqBins <= 0) {
        if (closeFd && fd >= 0) ::close(fd);
        return {};
    }
    auto fut = runOnPoolOrInline([this, fd, targetTimeBins, targetFreqBins, closeFd]() {
        return generateSpectrogramFdImpl(fd, targetTimeBins, targetFreqBins, closeFd);
    });
    return fut.get();
}

SpectrogramResultNative FlacAuditorEngine::generateSpectrogramFdImpl(
    int fd, int targetTimeBins, int targetFreqBins, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    const int width = std::clamp(targetTimeBins, 16, 4096);
    const int height = std::clamp(targetFreqBins, 16, 2048);

    constexpr int kSpecFftSize = 4096;
    constexpr int kSpecBins = kSpecFftSize / 2 + 1;

    struct SpecCtx {
        BufferedFdStream stream;
        int32_t sampleRate = 0;
        int32_t channels = 0;
        int32_t bitsPerSample = 0;
        uint64_t totalSamplesHeader = 0;
        uint64_t decodedSamples = 0;
        bool hasStreaminfo = false;

        int width = 0;
        int height = 0;
        float* matrix = nullptr;
        std::vector<float> hann;
        KissFftrPlan fftPlan{kSpecFftSize};

        std::array<float, kSpecFftSize> ring{};
        size_t ringWrite = 0;
        std::vector<uint64_t> winEnds;
        size_t nextWindowIdx = 0;

        // Reusable scratch buffers
        std::vector<float> timeBuf;
        std::vector<kiss_fft_cpx> freqOut;
        std::vector<float> powerBuf;

        // Fallback when total_samples == 0
        std::vector<std::vector<float>> dynamicColumns;
        uint64_t nextDynamicSample = kSpecFftSize;

        void emitColumnFromRing(float* dstCol) {
            const size_t start = ringWrite; // oldest sample
            for (int i = 0; i < kSpecFftSize; ++i) {
                timeBuf[static_cast<size_t>(i)] =
                    ring[(start + static_cast<size_t>(i)) % kSpecFftSize] * hann[static_cast<size_t>(i)];
            }
            kiss_fftr(fftPlan.cfg, timeBuf.data(), freqOut.data());
            const float invNormSq = 1.0f / ((kSpecFftSize * 0.25f) * (kSpecFftSize * 0.25f));
            simd::computeNormalizedPowerSpectrum(freqOut.data(), powerBuf.data(), kSpecBins, invNormSq);

            for (int f = 0; f < height; ++f) {
                const int k0 = (f * (kSpecBins - 1)) / height;
                const int k1 = std::max(k0 + 1, ((f + 1) * (kSpecBins - 1)) / height);
                float maxP = 0.0f;
                for (int k = k0; k < k1 && k < kSpecBins; ++k) {
                    if (powerBuf[static_cast<size_t>(k)] > maxP) {
                        maxP = powerBuf[static_cast<size_t>(k)];
                    }
                }
                dstCol[f] = std::max(-120.0f, 10.0f * std::log10(std::max(maxP, 1e-12f)));
            }
        }
    };

    auto ctx = std::make_unique<SpecCtx>();
    ctx->width = width;
    ctx->height = height;
    ctx->hann = makeHannWindow(kSpecFftSize);
    ctx->timeBuf.resize(kSpecFftSize);
    ctx->freqOut.resize(kSpecBins);
    ctx->powerBuf.resize(kSpecBins);
    ctx->stream.attach(fd);

    float* outMatrix = new (std::nothrow) float[static_cast<size_t>(width) * static_cast<size_t>(height)];
    if (!outMatrix) {
        return {};
    }
    std::fill_n(outMatrix, static_cast<size_t>(width) * static_cast<size_t>(height), -120.0f);
    ctx->matrix = outMatrix;

    auto initSpecWindows = [](SpecCtx* c, int32_t sr, int32_t ch, int32_t bps, uint64_t totalS) {
        c->hasStreaminfo = true;
        c->sampleRate = sr;
        c->channels = ch;
        c->bitsPerSample = bps;
        c->totalSamplesHeader = totalS;

        if (c->totalSamplesHeader > 0) {
            c->winEnds.resize(static_cast<size_t>(c->width));
            if (c->totalSamplesHeader <= static_cast<uint64_t>(kSpecFftSize)) {
                for (int t = 0; t < c->width; ++t) {
                    c->winEnds[static_cast<size_t>(t)] = c->totalSamplesHeader;
                }
            } else {
                const uint64_t maxStart = c->totalSamplesHeader - static_cast<uint64_t>(kSpecFftSize);
                for (int t = 0; t < c->width; ++t) {
                    uint64_t start = (c->width > 1)
                        ? (maxStart * static_cast<uint64_t>(t)) / static_cast<uint64_t>(c->width - 1)
                        : 0ULL;
                    c->winEnds[static_cast<size_t>(t)] = start + static_cast<uint64_t>(kSpecFftSize);
                }
            }
        }
    };

    auto pushSpecNormalizedFrames = [](SpecCtx* c, const float* interleaved, uint32_t frameCount, int channels) {
        const float invCh = 1.0f / static_cast<float>(std::max(1, channels));
        for (uint32_t i = 0; i < frameCount; ++i) {
            float sum = 0.0f;
            for (int ch = 0; ch < channels; ++ch) {
                sum += interleaved[static_cast<size_t>(i) * static_cast<size_t>(channels) + static_cast<size_t>(ch)];
            }
            c->ring[c->ringWrite] = sum * invCh;
            c->ringWrite = (c->ringWrite + 1) % kSpecFftSize;
            ++c->decodedSamples;

            if (!c->winEnds.empty()) {
                while (c->nextWindowIdx < c->winEnds.size() &&
                       c->decodedSamples >= c->winEnds[c->nextWindowIdx]) {
                    float* col = c->matrix + c->nextWindowIdx * static_cast<size_t>(c->height);
                    c->emitColumnFromRing(col);
                    ++c->nextWindowIdx;
                }
            } else {
                if (c->decodedSamples >= c->nextDynamicSample) {
                    std::vector<float> col(static_cast<size_t>(c->height));
                    c->emitColumnFromRing(col.data());
                    c->dynamicColumns.push_back(std::move(col));
                    c->nextDynamicSample += 2048;
                }
            }
        }
    };

    const AudioContainerType specContainer = detectAudioContainerFd(fd);
    if (specContainer == AudioContainerType::WAV || specContainer == AudioContainerType::AIFF) {
        WavAiffReader reader;
        if (!reader.open(fd)) {
            delete[] outMatrix;
            return {};
        }
        const PcmStreamInfo& info = reader.info();
        initSpecWindows(
            ctx.get(),
            info.sampleRate,
            info.channels,
            info.isFloat ? 32 : info.bitsPerSample,
            info.totalFrames);

        std::vector<float> floatBlock(4096u * static_cast<size_t>(info.channels));
        while (true) {
            const size_t got = reader.readFramesFloat(floatBlock.data(), 4096u);
            if (got == 0) break;
            pushSpecNormalizedFrames(ctx.get(), floatBlock.data(), static_cast<uint32_t>(got), info.channels);
        }
    } else if (specContainer == AudioContainerType::ALAC || specContainer == AudioContainerType::MP4_LOSSY) {
        std::lock_guard<std::mutex> alacGuard(gAlacCodecMutex);
        AlacReader reader;
        if (!reader.open(fd)) {
            delete[] outMatrix;
            return {};
        }
        const PcmStreamInfo& info = reader.info();
        initSpecWindows(
            ctx.get(),
            info.sampleRate,
            info.channels,
            info.bitsPerSample,
            info.totalFrames);

        std::vector<float> floatBlock(4096u * static_cast<size_t>(info.channels));
        while (true) {
            const size_t got = reader.readFramesFloat(floatBlock.data(), 4096u);
            if (got == 0) break;
            pushSpecNormalizedFrames(ctx.get(), floatBlock.data(), static_cast<uint32_t>(got), info.channels);
        }
    } else {
        auto metaCb = [](const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
            auto* c = static_cast<SpecCtx*>(data);
            if (meta->type == FLAC__METADATA_TYPE_STREAMINFO && !c->hasStreaminfo) {
                c->hasStreaminfo = true;
                c->sampleRate = static_cast<int32_t>(meta->data.stream_info.sample_rate);
                c->channels = static_cast<int32_t>(meta->data.stream_info.channels);
                c->bitsPerSample = static_cast<int32_t>(meta->data.stream_info.bits_per_sample);
                c->totalSamplesHeader = meta->data.stream_info.total_samples;

                if (c->totalSamplesHeader > 0) {
                    c->winEnds.resize(static_cast<size_t>(c->width));
                    if (c->totalSamplesHeader <= static_cast<uint64_t>(kSpecFftSize)) {
                        for (int t = 0; t < c->width; ++t) {
                            c->winEnds[static_cast<size_t>(t)] = c->totalSamplesHeader;
                        }
                    } else {
                        const uint64_t maxStart = c->totalSamplesHeader - static_cast<uint64_t>(kSpecFftSize);
                        for (int t = 0; t < c->width; ++t) {
                            uint64_t start = (c->width > 1)
                                ? (maxStart * static_cast<uint64_t>(t)) / static_cast<uint64_t>(c->width - 1)
                                : 0ULL;
                            c->winEnds[static_cast<size_t>(t)] = start + static_cast<uint64_t>(kSpecFftSize);
                        }
                    }
                }
            }
        };

        auto errCb = [](const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void*) {};

        auto writeCb = [](const FLAC__StreamDecoder*, const FLAC__Frame* frame,
                          const FLAC__int32* const buffer[], void* data) -> FLAC__StreamDecoderWriteStatus {
            auto* c = static_cast<SpecCtx*>(data);
            const int channels = static_cast<int>(frame->header.channels);
            const int bps = static_cast<int>(frame->header.bits_per_sample);
            if (!c->hasStreaminfo) {
                c->hasStreaminfo = true;
                c->sampleRate = static_cast<int32_t>(frame->header.sample_rate);
                c->channels = channels;
                c->bitsPerSample = bps;
            }
            const float invFullScale = 1.0f / static_cast<float>(1ULL << (bps - 1));
            const float invCh = 1.0f / static_cast<float>(std::max(1, channels));
            const uint32_t n = frame->header.blocksize;

            for (uint32_t i = 0; i < n; ++i) {
                float sum = 0.0f;
                for (int ch = 0; ch < channels; ++ch) {
                    sum += static_cast<float>(buffer[ch][i]) * invFullScale;
                }
                c->ring[c->ringWrite] = sum * invCh;
                c->ringWrite = (c->ringWrite + 1) % kSpecFftSize;
                ++c->decodedSamples;

                if (!c->winEnds.empty()) {
                    while (c->nextWindowIdx < c->winEnds.size() &&
                           c->decodedSamples >= c->winEnds[c->nextWindowIdx]) {
                        float* col = c->matrix + c->nextWindowIdx * static_cast<size_t>(c->height);
                        c->emitColumnFromRing(col);
                        ++c->nextWindowIdx;
                    }
                } else {
                    if (c->decodedSamples >= c->nextDynamicSample) {
                        std::vector<float> col(static_cast<size_t>(c->height));
                        c->emitColumnFromRing(col.data());
                        c->dynamicColumns.push_back(std::move(col));
                        c->nextDynamicSample += 2048;
                    }
                }
            }
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        };

        UniqueFlacDecoder decoder(FLAC__stream_decoder_new());
        if (!decoder) {
            delete[] outMatrix;
            return {};
        }
        FLAC__stream_decoder_set_metadata_respond(decoder.get(), FLAC__METADATA_TYPE_STREAMINFO);

        if (FLAC__stream_decoder_init_stream(
                decoder.get(),
                BufferedFdStream::readCb,
                BufferedFdStream::seekCb,
                BufferedFdStream::tellCb,
                BufferedFdStream::lengthCb,
                BufferedFdStream::eofCb,
                writeCb,
                metaCb,
                errCb,
                ctx.get()) != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            delete[] outMatrix;
            return {};
        }

        FLAC__stream_decoder_process_until_end_of_stream(decoder.get());
        decoder.reset();
    }

    if (!ctx->hasStreaminfo || ctx->sampleRate <= 0 || ctx->decodedSamples == 0) {
        delete[] outMatrix;
        return {};
    }

    if (!ctx->winEnds.empty()) {
        // Fill any remaining tail columns if file was slightly shorter than header
        while (ctx->nextWindowIdx < static_cast<size_t>(width)) {
            float* col = outMatrix + ctx->nextWindowIdx * static_cast<size_t>(height);
            ctx->emitColumnFromRing(col);
            ++ctx->nextWindowIdx;
        }
    } else if (!ctx->dynamicColumns.empty()) {
        const size_t srcCols = ctx->dynamicColumns.size();
        for (int t = 0; t < width; ++t) {
            size_t srcIdx = (srcCols > 1 && width > 1)
                ? (static_cast<size_t>(t) * (srcCols - 1)) / static_cast<size_t>(width - 1)
                : 0;
            std::memcpy(
                outMatrix + static_cast<size_t>(t) * static_cast<size_t>(height),
                ctx->dynamicColumns[srcIdx].data(),
                static_cast<size_t>(height) * sizeof(float));
        }
    } else {
        std::vector<float> singleCol(static_cast<size_t>(height));
        ctx->emitColumnFromRing(singleCol.data());
        for (int t = 0; t < width; ++t) {
            std::memcpy(
                outMatrix + static_cast<size_t>(t) * static_cast<size_t>(height),
                singleCol.data(),
                static_cast<size_t>(height) * sizeof(float));
        }
    }

    SpectrogramResultNative res;
    res.data = outMatrix;
    res.widthBins = width;
    res.heightBins = height;
    res.sampleRate = ctx->sampleRate;
    res.durationMs = static_cast<int64_t>(
        (ctx->decodedSamples * 1000ULL) / static_cast<uint64_t>(ctx->sampleRate));
    return res;
}

void FlacAuditorEngine::freeSpectrogramBuffer(float* ptr) noexcept {
    delete[] ptr;
}

} // namespace flacsentinel
