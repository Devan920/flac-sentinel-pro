#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace flacsentinel {

enum class AudioContainerType : int32_t {
    UNKNOWN = 0,
    FLAC = 1,
    WAV = 2,
    AIFF = 3,
    ALAC = 4,
    MP4_LOSSY = 5
};

struct PcmStreamInfo {
    AudioContainerType container = AudioContainerType::UNKNOWN;
    int32_t sampleRate = 0;
    int32_t channels = 0;
    int32_t bitsPerSample = 0;      // Storage bit depth: 8, 16, 24, 32
    int32_t validBitsPerSample = 0; // Valid bits (e.g. 24 in 32-bit extensible)
    int32_t blockAlign = 0;         // Bytes per sample frame (channels * bytesPerSample)
    bool isFloat = false;
    bool isBigEndian = false;
    uint64_t dataOffset = 0;
    uint64_t dataSizeBytes = 0;
    uint64_t totalFrames = 0;
    uint64_t fileSize = 0;

    // Optional container-native RIFF INFO / AIFF header tags
    std::string title;
    std::string artist;
    std::string album;
    std::string year;
    std::string genre;
    std::string comment;
    int32_t trackNumber = 0;
};

/**
 * Inspects file magic bytes at offset 0 (zero-copy pread) to classify FLAC, WAV, or AIFF.
 */
AudioContainerType detectAudioContainerFd(int fd) noexcept;

/**
 * Zero-copy streaming RIFF/WAV (PCM + IEEE Float + WAVE_FORMAT_EXTENSIBLE + RF64) and
 * AIFF/AIFC (NONE / sowt / fl32) parser & frame reader operating directly on POSIX fds.
 */
class WavAiffReader {
public:
    static constexpr size_t kMaxIoChunkBytes = 65536;

    WavAiffReader() = default;

    bool open(int fd);
    void close() noexcept;

    bool isOpen() const noexcept { return opened_; }
    const PcmStreamInfo& info() const noexcept { return info_; }

    /**
     * Seeks strictly on blockAlign frame boundaries within the audio data chunk.
     */
    bool seekFrame(uint64_t frameIndex) noexcept;
    uint64_t currentFrame() const noexcept { return currentFrame_; }

    /**
     * Decodes up to [maxFrames] interleaved signed integer samples:
     *   - 8-bit: [-128, 127]
     *   - 16-bit: [-32768, 32767]
     *   - 24-bit: [-8388608, 8388607]
     *   - 32-bit PCM / 32-bit IEEE Float: [INT32_MIN, INT32_MAX]
     */
    size_t readFramesInt32(int32_t* outInterleaved, size_t maxFrames);

    /**
     * Decodes up to [maxFrames] interleaved normalized float32 samples in [-1.0, 1.0].
     */
    size_t readFramesFloat(float* outInterleaved, size_t maxFrames);

private:
    bool parseWav(uint64_t fileSize);
    bool parseAiff(uint64_t fileSize);

    int fd_ = -1;
    bool opened_ = false;
    PcmStreamInfo info_{};
    uint64_t currentFrame_ = 0;
    std::vector<uint8_t> ioBuf_;
};

} // namespace flacsentinel
