#pragma once

#include <cmath>
#include <cstddef>
#include <cstdint>

#include "kiss_fft.h"
#include "kiss_fftr.h"

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#define FLAC_SENTINEL_HAS_NEON 1
#else
#define FLAC_SENTINEL_HAS_NEON 0
#endif

namespace flacsentinel::simd {

/**
 * Applies a precomputed Hann window to mono samples: out[i] = in[i] * window[i].
 */
inline void applyWindow(const float* in, const float* window, float* out, size_t n) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    for (; i + 4 <= n; i += 4) {
        float32x4_t vIn = vld1q_f32(in + i);
        float32x4_t vWin = vld1q_f32(window + i);
        vst1q_f32(out + i, vmulq_f32(vIn, vWin));
    }
#endif
    for (; i < n; ++i) {
        out[i] = in[i] * window[i];
    }
}

/**
 * Downmixes stereo left/right into mono while applying a precomputed Hann window:
 * outMono[i] = 0.5f * (left[i] + right[i]) * window[i].
 */
inline void applyHannWindowStereoToMono(
    const float* left, const float* right, const float* window, float* outMono, size_t n) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    const float32x4_t vHalf = vdupq_n_f32(0.5f);
    for (; i + 4 <= n; i += 4) {
        float32x4_t vL = vld1q_f32(left + i);
        float32x4_t vR = vld1q_f32(right + i);
        float32x4_t vWin = vld1q_f32(window + i);
        float32x4_t vMid = vmulq_f32(vaddq_f32(vL, vR), vHalf);
        vst1q_f32(outMono + i, vmulq_f32(vMid, vWin));
    }
#endif
    for (; i < n; ++i) {
        outMono[i] = 0.5f * (left[i] + right[i]) * window[i];
    }
}

/**
 * Accumulates real+imag magnitude squared power into powerAccum[0..numBins-1].
 */
inline void accumulatePowerSpectrum(
    const kiss_fft_cpx* fftOut, float* powerAccum, size_t numBins) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    for (; i + 4 <= numBins; i += 4) {
        float32x4x2_t cpx = vld2q_f32(reinterpret_cast<const float*>(fftOut + i));
        float32x4_t acc = vld1q_f32(powerAccum + i);
        float32x4_t pwr = vmlaq_f32(vmulq_f32(cpx.val[0], cpx.val[0]), cpx.val[1], cpx.val[1]);
        vst1q_f32(powerAccum + i, vaddq_f32(acc, pwr));
    }
#endif
    for (; i < numBins; ++i) {
        const float r = fftOut[i].r;
        const float im = fftOut[i].i;
        powerAccum[i] += r * r + im * im;
    }
}

/**
 * Computes normalized float32 power spectrum directly into dst[0..numBins-1]:
 * dst[i] = (r*r + i*i) * invNormSq.
 */
inline void computeNormalizedPowerSpectrum(
    const kiss_fft_cpx* fftOut, float* dst, size_t numBins, float invNormSq) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    const float32x4_t vScale = vdupq_n_f32(invNormSq);
    for (; i + 4 <= numBins; i += 4) {
        float32x4x2_t cpx = vld2q_f32(reinterpret_cast<const float*>(fftOut + i));
        float32x4_t pwr = vmlaq_f32(vmulq_f32(cpx.val[0], cpx.val[0]), cpx.val[1], cpx.val[1]);
        vst1q_f32(dst + i, vmulq_f32(pwr, vScale));
    }
#endif
    for (; i < numBins; ++i) {
        const float r = fftOut[i].r;
        const float im = fftOut[i].i;
        dst[i] = (r * r + im * im) * invNormSq;
    }
}

/**
 * Computes maximum absolute sample value and sum of squares for a block of float32 samples.
 */
inline void computePeakAndSumSq(
    const float* samples, size_t count, float& outMaxAbs, double& outSumSq) noexcept {
    float maxAbs = 0.0f;
    double sumSq = 0.0;
    size_t i = 0;

#if defined(__aarch64__)
    float32x4_t vMax = vdupq_n_f32(0.0f);
    float64x2_t vSumLo = vdupq_n_f64(0.0);
    float64x2_t vSumHi = vdupq_n_f64(0.0);
    for (; i + 4 <= count; i += 4) {
        float32x4_t v = vld1q_f32(samples + i);
        vMax = vmaxq_f32(vMax, vabsq_f32(v));
        float64x2_t lo = vcvt_f64_f32(vget_low_f32(v));
        float64x2_t hi = vcvt_high_f64_f32(v);
        vSumLo = vfmaq_f64(vSumLo, lo, lo);
        vSumHi = vfmaq_f64(vSumHi, hi, hi);
    }
    maxAbs = vmaxvq_f32(vMax);
    float64x2_t vSum = vaddq_f64(vSumLo, vSumHi);
    sumSq = vgetq_lane_f64(vSum, 0) + vgetq_lane_f64(vSum, 1);
#elif FLAC_SENTINEL_HAS_NEON
    float32x4_t vMax = vdupq_n_f32(0.0f);
    for (; i + 4 <= count; i += 4) {
        float32x4_t v = vld1q_f32(samples + i);
        vMax = vmaxq_f32(vMax, vabsq_f32(v));
        float32x4_t sq = vmulq_f32(v, v);
        float tmp[4];
        vst1q_f32(tmp, sq);
        sumSq += static_cast<double>(tmp[0]) + tmp[1] + tmp[2] + tmp[3];
    }
    float m[4];
    vst1q_f32(m, vMax);
    maxAbs = std::fmax(std::fmax(m[0], m[1]), std::fmax(m[2], m[3]));
#endif

    for (; i < count; ++i) {
        const float s = samples[i];
        const float a = std::fabs(s);
        if (a > maxAbs) maxAbs = a;
        sumSq += static_cast<double>(s) * static_cast<double>(s);
    }

    if (maxAbs > outMaxAbs) outMaxAbs = maxAbs;
    outSumSq += sumSq;
}

/**
 * Converts int32 PCM samples (sign-extended from bitsPerSample) into normalized [-1.0, 1.0] float32.
 */
inline void int32PcmToFloat(const int32_t* src, float* dst, size_t count, float invFullScale) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    const float32x4_t vScale = vdupq_n_f32(invFullScale);
    for (; i + 4 <= count; i += 4) {
        int32x4_t s = vld1q_s32(src + i);
        float32x4_t f = vcvtq_f32_s32(s);
        vst1q_f32(dst + i, vmulq_f32(f, vScale));
    }
#endif
    for (; i < count; ++i) {
        dst[i] = static_cast<float>(src[i]) * invFullScale;
    }
}

/**
 * Applies a linear gain scalar in-place to float32 PCM samples.
 */
inline void applyGainInPlace(float* samples, size_t count, float gain) noexcept {
    size_t i = 0;
#if FLAC_SENTINEL_HAS_NEON
    const float32x4_t vGain = vdupq_n_f32(gain);
    for (; i + 4 <= count; i += 4) {
        float32x4_t v = vld1q_f32(samples + i);
        vst1q_f32(samples + i, vmulq_f32(v, vGain));
    }
#endif
    for (; i < count; ++i) {
        samples[i] *= gain;
    }
}

} // namespace flacsentinel::simd
