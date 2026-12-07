#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

#include "WavDecoder.h"

struct AMediaExtractor;
struct AMediaCodec;

namespace flacsentinel {

/**
 * Lossless Apple ALAC (and optional M4A/MP4 audio) streaming decoder backed by Android NDK
 * AMediaExtractor + AMediaCodec + TagLib::MP4 container metadata inspection.
 * Operates directly on POSIX file descriptors (never takes ownership / never closes caller fd).
 */
class AlacReader {
public:
    AlacReader() = default;
    ~AlacReader();

    AlacReader(const AlacReader&) = delete;
    AlacReader& operator=(const AlacReader&) = delete;

    bool open(int fd);
    void close() noexcept;

    bool isOpen() const noexcept { return opened_; }
    const PcmStreamInfo& info() const noexcept { return info_; }
    const std::string& codecName() const noexcept { return codecName_; }
    int64_t durationUs() const noexcept { return durationUs_; }
    int32_t outputPcmEncoding() const noexcept { return pcmEncoding_; }

    bool seekFrame(uint64_t frameIndex) noexcept;
    bool seekUs(int64_t targetUs) noexcept;
    uint64_t currentFrame() const noexcept { return currentFrame_; }

    /**
     * Decodes up to [maxFrames] interleaved signed integer samples aligned to info().bitsPerSample:
     *   - 16-bit: [-32768, 32767]
     *   - 24-bit: [-8388608, 8388607]
     *   - 32-bit: [INT32_MIN, INT32_MAX]
     */
    size_t readFramesInt32(int32_t* outInterleaved, size_t maxFrames);

    /**
     * Decodes up to [maxFrames] interleaved normalized float32 samples in [-1.0, 1.0].
     */
    size_t readFramesFloat(float* outInterleaved, size_t maxFrames);

private:
    bool pumpCodecOnce(bool& outHadActivity);
    void refreshOutputFormatLocked() noexcept;
    void appendDecodedOutput(const uint8_t* data, size_t bytes);

    int fd_ = -1;
    bool opened_ = false;
    PcmStreamInfo info_{};
    std::string codecName_ = "ALAC";

    AMediaExtractor* extractor_ = nullptr;
    AMediaCodec* codec_ = nullptr;
    int32_t pcmEncoding_ = 2; // 2=I16, 3=U8, 4=FLOAT, 21=I24_PACKED, 22=I32
    int32_t decodedChannels_ = 2;
    int64_t durationUs_ = 0;
    bool inputEos_ = false;
    bool outputEos_ = false;
    bool outputFormatVerified_ = false;
    uint64_t skipFramesAfterSeek_ = 0;

    uint64_t currentFrame_ = 0;
    std::vector<int32_t> pendingPcm_;
    size_t pendingCursor_ = 0;
};

} // namespace flacsentinel
