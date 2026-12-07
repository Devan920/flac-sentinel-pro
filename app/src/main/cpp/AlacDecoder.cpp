#include "AlacDecoder.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <sys/stat.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#endif

#include <mp4file.h>
#include <mp4properties.h>
#include <mp4tag.h>
#include <tiostream.h>
#include <tstring.h>

#include "CommonUtils.h"

namespace flacsentinel {

namespace {

constexpr int32_t kAndroidPcm16 = 2;
constexpr int32_t kAndroidPcm8 = 3;
constexpr int32_t kAndroidPcmFloat = 4;
constexpr int32_t kAndroidPcm24Packed = 21;
constexpr int32_t kAndroidPcm32 = 22;

class ReadOnlyFdIOStream final : public TagLib::IOStream {
public:
    explicit ReadOnlyFdIOStream(int fd) noexcept : fd_(fd) {}

    TagLib::FileName name() const override { return "fd_stream.m4a"; }

    TagLib::ByteVector readBlock(unsigned long length) override {
        if (fd_ < 0 || length == 0) return TagLib::ByteVector();
        const long fileLen = this->length();
        if (cursor_ >= fileLen) return TagLib::ByteVector();
        const unsigned long toRead = std::min(length, static_cast<unsigned long>(fileLen - cursor_));
        TagLib::ByteVector vec(static_cast<unsigned int>(toRead), 0);
        unsigned long total = 0;
        while (total < toRead) {
            const ssize_t r = safePread(
                fd_,
                vec.data() + total,
                static_cast<size_t>(toRead - total),
                static_cast<off_t>(cursor_ + static_cast<long>(total)));
            if (r <= 0) break;
            total += static_cast<unsigned long>(r);
        }
        cursor_ += static_cast<long>(total);
        if (total < toRead) {
            vec.resize(static_cast<unsigned int>(total));
        }
        return vec;
    }

    void writeBlock(const TagLib::ByteVector&) override {}
    void insert(const TagLib::ByteVector&, unsigned long, unsigned long) override {}
    void removeBlock(unsigned long, unsigned long) override {}
    bool readOnly() const override { return true; }
    bool isOpen() const override { return fd_ >= 0; }
    void seek(long offset, Position p) override {
        const long len = this->length();
        long target = 0;
        switch (p) {
            case Beginning: target = offset; break;
            case Current: target = cursor_ + offset; break;
            case End: target = len + offset; break;
        }
        cursor_ = std::clamp(target, 0L, len);
    }
    void clear() override { cursor_ = 0; }
    long tell() const override { return cursor_; }
    long length() override {
        if (fd_ < 0) return 0;
        struct stat st{};
        if (::fstat(fd_, &st) == 0 && S_ISREG(st.st_mode)) {
            return static_cast<long>(st.st_size);
        }
        const off_t cur = ::lseek(fd_, 0, SEEK_CUR);
        const off_t endPos = ::lseek(fd_, 0, SEEK_END);
        if (cur >= 0) ::lseek(fd_, cur, SEEK_SET);
        return (endPos > 0) ? static_cast<long>(endPos) : 0L;
    }
    void truncate(long) override {}

private:
    int fd_ = -1;
    long cursor_ = 0;
};

uint64_t determineFdLength(int fd) noexcept {
    struct stat st{};
    if (::fstat(fd, &st) == 0 && S_ISREG(st.st_mode)) {
        return static_cast<uint64_t>(st.st_size);
    }
    const off_t cur = ::lseek(fd, 0, SEEK_CUR);
    const off_t endPos = ::lseek(fd, 0, SEEK_END);
    if (cur >= 0) ::lseek(fd, cur, SEEK_SET);
    return (endPos > 0) ? static_cast<uint64_t>(endPos) : 0ULL;
}

inline double bitDepthDivisor(int32_t bps) noexcept {
    if (bps <= 8) return 128.0;
    if (bps <= 16) return 32768.0;
    if (bps <= 24) return 8388608.0;
    return 2147483648.0;
}

inline int32_t clampToBitDepth(int64_t val, int32_t bps) noexcept {
    if (bps <= 8) return static_cast<int32_t>(std::clamp<int64_t>(val, -128LL, 127LL));
    if (bps <= 16) return static_cast<int32_t>(std::clamp<int64_t>(val, -32768LL, 32767LL));
    if (bps <= 24) return static_cast<int32_t>(std::clamp<int64_t>(val, -8388608LL, 8388607LL));
    return static_cast<int32_t>(std::clamp<int64_t>(val, INT32_MIN, INT32_MAX));
}

#ifdef __ANDROID__
bool parseAlacSpecificConfig(
    const uint8_t* raw,
    size_t len,
    int32_t& outBitsPerSample,
    int32_t& outChannels,
    int32_t& outSampleRate) noexcept {
    if (!raw || len < 24) return false;
    const uint8_t* cfg = nullptr;
    if (len >= 36 && raw[4] == 'a' && raw[5] == 'l' && raw[6] == 'a' && raw[7] == 'c') {
        cfg = raw + 12; // 8-byte atom hdr + 4-byte fullbox version/flags
    } else if (len >= 28 && raw[0] == 0 && raw[1] == 0 && raw[2] == 0 && raw[3] == 0) {
        cfg = raw + 4; // 4-byte fullbox version/flags
    } else {
        cfg = raw;
    }
    if (static_cast<size_t>((cfg - raw) + 24) > len) return false;

    const int32_t bitDepth = static_cast<int32_t>(cfg[5]);
    const int32_t channels = static_cast<int32_t>(cfg[9]);
    const uint32_t sr = (static_cast<uint32_t>(cfg[20]) << 24) |
                        (static_cast<uint32_t>(cfg[21]) << 16) |
                        (static_cast<uint32_t>(cfg[22]) << 8) |
                        static_cast<uint32_t>(cfg[23]);

    if (bitDepth == 8 || bitDepth == 16 || bitDepth == 20 || bitDepth == 24 || bitDepth == 32) {
        outBitsPerSample = bitDepth;
    }
    if (channels >= 1 && channels <= 8) {
        outChannels = channels;
    }
    if (sr >= 8000u && sr <= 384000u) {
        outSampleRate = static_cast<int32_t>(sr);
    }
    return true;
}

AMediaCodec* createCodecPreferSoftwareOrFallback(const char* mime, bool isAlac) {
    AMediaCodec* codec = AMediaCodec_createDecoderByType(mime);
    if (codec) return codec;
    if (isAlac) {
        static constexpr const char* kFallbackAlacDecoders[] = {
            "c2.vivo.alac.decoder",
            "c2.android.alac.decoder",
            "c2.qti.alac.sw.decoder"
        };
        for (const char* name : kFallbackAlacDecoders) {
            codec = AMediaCodec_createCodecByName(name);
            if (codec) return codec;
        }
    }
    return nullptr;
}

AMediaCodec* tryStartDecoder(
    const char* mime,
    bool isAlac,
    AMediaExtractor* extractor,
    size_t trackIdx,
    int32_t requestedPcmEncoding,
    int32_t& outActualEncoding) {
    AMediaCodec* codec = createCodecPreferSoftwareOrFallback(mime, isAlac);
    if (!codec) return nullptr;

    AMediaFormat* fmt = AMediaExtractor_getTrackFormat(extractor, trackIdx);
    if (!fmt) {
        AMediaCodec_delete(codec);
        return nullptr;
    }

    if (requestedPcmEncoding > 0) {
        AMediaFormat_setInt32(fmt, AMEDIAFORMAT_KEY_PCM_ENCODING, requestedPcmEncoding);
    }

    const media_status_t cfgSt = AMediaCodec_configure(codec, fmt, nullptr, nullptr, 0);
    AMediaFormat_delete(fmt);
    if (cfgSt != AMEDIA_OK) {
        AMediaCodec_delete(codec);
        return nullptr;
    }

    if (AMediaCodec_start(codec) != AMEDIA_OK) {
        AMediaCodec_delete(codec);
        return nullptr;
    }

    outActualEncoding = (requestedPcmEncoding > 0) ? requestedPcmEncoding : kAndroidPcm16;
    if (AMediaFormat* outFmt = AMediaCodec_getOutputFormat(codec)) {
        int32_t enc = 0;
        if (AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_PCM_ENCODING, &enc)) {
            outActualEncoding = enc;
        }
        AMediaFormat_delete(outFmt);
    }
    return codec;
}
#endif

} // namespace

AlacReader::~AlacReader() {
    close();
}

bool AlacReader::open(int fd) {
    close();
    if (fd < 0) return false;

    const AudioContainerType container = detectAudioContainerFd(fd);
    if (container != AudioContainerType::ALAC && container != AudioContainerType::MP4_LOSSY) {
        return false;
    }

    const uint64_t fileSize = determineFdLength(fd);
    if (fileSize == 0) return false;

    int32_t tagSampleRate = 0;
    int32_t tagChannels = 0;
    int32_t tagBitsPerSample = 0;
    int64_t tagDurationMs = 0;
    bool tagIsAlac = (container == AudioContainerType::ALAC);

    {
        ReadOnlyFdIOStream ioStream(fd);
        TagLib::MP4::File mp4File(&ioStream, true, TagLib::MP4::Properties::Average);
        if (mp4File.isValid()) {
            if (TagLib::MP4::Properties* props = mp4File.audioProperties()) {
                tagSampleRate = props->sampleRate();
                tagChannels = props->channels();
                tagBitsPerSample = props->bitsPerSample();
                tagDurationMs = static_cast<int64_t>(props->lengthInMilliseconds());
                if (props->codec() == TagLib::MP4::Properties::ALAC) {
                    tagIsAlac = true;
                } else if (props->codec() == TagLib::MP4::Properties::AAC) {
                    tagIsAlac = false;
                }
            }
            if (TagLib::Tag* t = mp4File.tag()) {
                info_.title = t->title().to8Bit(true);
                info_.artist = t->artist().to8Bit(true);
                info_.album = t->album().to8Bit(true);
                info_.trackNumber = static_cast<int32_t>(t->track());
                info_.year = t->year() > 0 ? std::to_string(t->year()) : "";
                info_.genre = t->genre().to8Bit(true);
                info_.comment = t->comment().to8Bit(true);
            }
        }
    }

    info_.container = tagIsAlac ? AudioContainerType::ALAC : AudioContainerType::MP4_LOSSY;
    codecName_ = tagIsAlac ? "ALAC" : "AAC";
    info_.fileSize = fileSize;

#ifdef __ANDROID__
    AMediaExtractor* extractor = AMediaExtractor_new();
    if (!extractor) return false;

    UniqueFd dupFd(::dup(fd));
    if (!dupFd.valid()) {
        AMediaExtractor_delete(extractor);
        return false;
    }

    const media_status_t dsStatus = AMediaExtractor_setDataSourceFd(
        extractor, dupFd.get(), 0, static_cast<off64_t>(fileSize));
    dupFd.reset();
    if (dsStatus != AMEDIA_OK) {
        AMediaExtractor_delete(extractor);
        return false;
    }

    const size_t trackCount = AMediaExtractor_getTrackCount(extractor);
    ssize_t selectedTrack = -1;
    std::string selectedMime;
    int32_t extSampleRate = 0;
    int32_t extChannels = 0;
    int64_t extDurationUs = 0;
    int32_t extBits = 0;
    int32_t csdBits = 0;
    int32_t csdCh = 0;
    int32_t csdSr = 0;

    for (size_t i = 0; i < trackCount; ++i) {
        AMediaFormat* fmt = AMediaExtractor_getTrackFormat(extractor, i);
        if (!fmt) continue;
        const char* mime = nullptr;
        if (AMediaFormat_getString(fmt, AMEDIAFORMAT_KEY_MIME, &mime) && mime) {
            const std::string mimeStr(mime);
            const bool isAlacMime = (mimeStr == "audio/alac");
            const bool isAudioMime = (mimeStr.rfind("audio/", 0) == 0);
            if (isAlacMime || (selectedTrack < 0 && isAudioMime)) {
                selectedTrack = static_cast<ssize_t>(i);
                selectedMime = mimeStr;
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_SAMPLE_RATE, &extSampleRate);
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &extChannels);
                AMediaFormat_getInt64(fmt, AMEDIAFORMAT_KEY_DURATION, &extDurationUs);
                AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_BITS_PER_SAMPLE, &extBits);
                void* csdBuf = nullptr;
                size_t csdLen = 0;
                if (isAlacMime && AMediaFormat_getBuffer(fmt, "csd-0", &csdBuf, &csdLen)) {
                    parseAlacSpecificConfig(
                        static_cast<const uint8_t*>(csdBuf), csdLen, csdBits, csdCh, csdSr);
                }
                if (isAlacMime) {
                    tagIsAlac = true;
                    info_.container = AudioContainerType::ALAC;
                    codecName_ = "ALAC";
                }
            }
        }
        AMediaFormat_delete(fmt);
        if (selectedMime == "audio/alac") break;
    }

    if (selectedTrack < 0 || selectedMime.empty()) {
        AMediaExtractor_delete(extractor);
        return false;
    }

    if (AMediaExtractor_selectTrack(extractor, static_cast<size_t>(selectedTrack)) != AMEDIA_OK) {
        AMediaExtractor_delete(extractor);
        return false;
    }

    const int32_t finalSr = (csdSr > 0) ? csdSr : ((extSampleRate > 0) ? extSampleRate : tagSampleRate);
    const int32_t finalCh = (csdCh > 0) ? csdCh : ((extChannels > 0) ? extChannels : tagChannels);
    int32_t finalBps = (csdBits > 0) ? csdBits : ((extBits > 0) ? extBits : tagBitsPerSample);
    if (finalBps != 8 && finalBps != 16 && finalBps != 20 && finalBps != 24 && finalBps != 32) {
        finalBps = 16;
    }

    if (finalSr <= 0 || finalCh <= 0) {
        AMediaExtractor_delete(extractor);
        return false;
    }

    int32_t actualEnc = kAndroidPcm16;
    AMediaCodec* codec = nullptr;
    if (finalBps > 16) {
        constexpr int32_t kHiResPrefs[] = {kAndroidPcm24Packed, kAndroidPcmFloat, kAndroidPcm32, -1};
        for (int32_t pref : kHiResPrefs) {
            codec = tryStartDecoder(
                selectedMime.c_str(), tagIsAlac, extractor, static_cast<size_t>(selectedTrack), pref, actualEnc);
            if (codec) break;
        }
    } else {
        constexpr int32_t kStdPrefs[] = {kAndroidPcm16, kAndroidPcmFloat, -1};
        for (int32_t pref : kStdPrefs) {
            codec = tryStartDecoder(
                selectedMime.c_str(), tagIsAlac, extractor, static_cast<size_t>(selectedTrack), pref, actualEnc);
            if (codec) break;
        }
    }

    if (!codec) {
        LOGW("AlacReader failed to start MediaCodec for mime=%s sr=%d ch=%d bps=%d",
             selectedMime.c_str(), finalSr, finalCh, finalBps);
        AMediaExtractor_delete(extractor);
        return false;
    }

    extractor_ = extractor;
    codec_ = codec;
    pcmEncoding_ = actualEnc;
    decodedChannels_ = finalCh;
    durationUs_ = (extDurationUs > 0) ? extDurationUs : (tagDurationMs > 0 ? tagDurationMs * 1000LL : 0LL);
    fd_ = fd;
    opened_ = true;
    inputEos_ = false;
    outputEos_ = false;
    outputFormatVerified_ = false;
    currentFrame_ = 0;
    skipFramesAfterSeek_ = 0;
    pendingPcm_.clear();
    pendingCursor_ = 0;

    info_.sampleRate = finalSr;
    info_.channels = finalCh;
    info_.bitsPerSample = (finalBps == 20) ? 24 : finalBps;
    info_.validBitsPerSample = finalBps;
    info_.blockAlign = finalCh * ((info_.bitsPerSample + 7) / 8);
    info_.isFloat = false;
    info_.isBigEndian = false;

    uint64_t totalFrames = 0;
    if (durationUs_ > 0) {
        totalFrames = (static_cast<uint64_t>(durationUs_) * static_cast<uint64_t>(finalSr)) / 1000000ULL;
    }
    info_.totalFrames = totalFrames;
    LOGI("AlacReader opened mime=%s codec=%s sr=%d ch=%d bps=%d durMs=%lld initEnc=%d",
         selectedMime.c_str(), codecName_.c_str(), finalSr, finalCh, info_.bitsPerSample,
         static_cast<long long>(durationUs_ / 1000LL), pcmEncoding_);
    return true;
#else
    return false;
#endif
}

void AlacReader::close() noexcept {
#ifdef __ANDROID__
    if (codec_) {
        AMediaCodec_stop(codec_);
        AMediaCodec_delete(codec_);
        codec_ = nullptr;
    }
    if (extractor_) {
        AMediaExtractor_delete(extractor_);
        extractor_ = nullptr;
    }
#endif
    fd_ = -1;
    opened_ = false;
    decodedChannels_ = 2;
    durationUs_ = 0;
    inputEos_ = false;
    outputEos_ = false;
    outputFormatVerified_ = false;
    skipFramesAfterSeek_ = 0;
    currentFrame_ = 0;
    pendingPcm_.clear();
    pendingCursor_ = 0;
    info_ = {};
}

bool AlacReader::seekUs(int64_t targetUs) noexcept {
    if (!opened_ || !extractor_ || !codec_ || info_.sampleRate <= 0) return false;
#ifdef __ANDROID__
    const int64_t maxUs = (durationUs_ > 0) ? durationUs_ : targetUs;
    const int64_t clampedUs = std::clamp<int64_t>(targetUs, 0LL, std::max<int64_t>(0LL, maxUs));
    const uint64_t targetFrame = (static_cast<uint64_t>(clampedUs) * static_cast<uint64_t>(info_.sampleRate)) / 1000000ULL;

    AMediaExtractor_seekTo(extractor_, clampedUs, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
    AMediaCodec_flush(codec_);
    pendingPcm_.clear();
    pendingCursor_ = 0;
    inputEos_ = false;
    outputEos_ = false;

    const int64_t sampleTimeUs = AMediaExtractor_getSampleTime(extractor_);
    if (sampleTimeUs >= 0 && sampleTimeUs < clampedUs) {
        const uint64_t decodedAt = (static_cast<uint64_t>(sampleTimeUs) * static_cast<uint64_t>(info_.sampleRate)) / 1000000ULL;
        skipFramesAfterSeek_ = (targetFrame > decodedAt) ? (targetFrame - decodedAt) : 0ULL;
    } else {
        skipFramesAfterSeek_ = 0ULL;
    }
    currentFrame_ = targetFrame;
    return true;
#else
    return false;
#endif
}

bool AlacReader::seekFrame(uint64_t frameIndex) noexcept {
    if (!opened_ || info_.sampleRate <= 0) return false;
    const uint64_t clamped = (info_.totalFrames > 0)
        ? std::min(frameIndex, info_.totalFrames)
        : frameIndex;
    const int64_t targetUs = static_cast<int64_t>(
        (clamped * 1000000ULL) / static_cast<uint64_t>(info_.sampleRate));
    if (!seekUs(targetUs)) return false;
    currentFrame_ = clamped;
    return true;
}

void AlacReader::appendDecodedOutput(const uint8_t* data, size_t bytes) {
    if (!data || bytes == 0 || info_.channels <= 0) return;

    const int ch = std::max(1, info_.channels);
    const int32_t targetBps = std::clamp<int32_t>(info_.bitsPerSample, 8, 32);

    size_t bytesPerSample = 2;
    switch (pcmEncoding_) {
        case kAndroidPcm8: bytesPerSample = 1; break;
        case kAndroidPcm16: bytesPerSample = 2; break;
        case kAndroidPcm24Packed: bytesPerSample = 3; break;
        case kAndroidPcm32:
        case kAndroidPcmFloat: bytesPerSample = 4; break;
        default: bytesPerSample = 2; break;
    }

    const size_t sampleCount = bytes / bytesPerSample;
    const size_t frameCount = sampleCount / static_cast<size_t>(ch);
    if (frameCount == 0) return;

    const size_t skipFrames = static_cast<size_t>(std::min<uint64_t>(skipFramesAfterSeek_, frameCount));
    skipFramesAfterSeek_ -= skipFrames;
    if (skipFrames >= frameCount) return;

    const size_t emitFrames = frameCount - skipFrames;
    const size_t emitSamples = emitFrames * static_cast<size_t>(ch);
    const size_t startSampleIdx = skipFrames * static_cast<size_t>(ch);

    if (pendingCursor_ >= pendingPcm_.size()) {
        pendingPcm_.clear();
        pendingCursor_ = 0;
    } else if (pendingCursor_ > 8192u) {
        pendingPcm_.erase(
            pendingPcm_.begin(),
            pendingPcm_.begin() + static_cast<std::ptrdiff_t>(pendingCursor_));
        pendingCursor_ = 0;
    }

    const size_t prevSize = pendingPcm_.size();
    pendingPcm_.resize(prevSize + emitSamples);
    int32_t* dst = pendingPcm_.data() + prevSize;
    const uint8_t* srcBase = data + startSampleIdx * bytesPerSample;
    const double targetDiv = bitDepthDivisor(targetBps);

    for (size_t i = 0; i < emitSamples; ++i) {
        const uint8_t* p = srcBase + i * bytesPerSample;
        int32_t outVal = 0;
        switch (pcmEncoding_) {
            case kAndroidPcm8: {
                const int32_t s8 = static_cast<int32_t>(p[0]) - 128;
                outVal = (targetBps > 8)
                    ? static_cast<int32_t>(static_cast<uint32_t>(s8) << (targetBps - 8))
                    : s8;
                break;
            }
            case kAndroidPcm16: {
                const int16_t s16 = static_cast<int16_t>(
                    static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8));
                outVal = (targetBps > 16)
                    ? static_cast<int32_t>(static_cast<uint32_t>(static_cast<int32_t>(s16)) << (targetBps - 16))
                    : (targetBps < 16 ? (s16 >> (16 - targetBps)) : s16);
                break;
            }
            case kAndroidPcm24Packed: {
                uint32_t raw = static_cast<uint32_t>(p[0]) |
                               (static_cast<uint32_t>(p[1]) << 8) |
                               (static_cast<uint32_t>(p[2]) << 16);
                if (raw & 0x00800000u) raw |= 0xFF000000u;
                const int32_t s24 = static_cast<int32_t>(raw);
                outVal = (targetBps > 24)
                    ? static_cast<int32_t>(static_cast<uint32_t>(s24) << (targetBps - 24))
                    : (targetBps < 24 ? (s24 >> (24 - targetBps)) : s24);
                break;
            }
            case kAndroidPcm32: {
                const uint32_t u32 = static_cast<uint32_t>(p[0]) |
                                     (static_cast<uint32_t>(p[1]) << 8) |
                                     (static_cast<uint32_t>(p[2]) << 16) |
                                     (static_cast<uint32_t>(p[3]) << 24);
                const int32_t s32 = static_cast<int32_t>(u32);
                outVal = (targetBps < 32) ? (s32 >> (32 - targetBps)) : s32;
                break;
            }
            case kAndroidPcmFloat: {
                float f = 0.0f;
                std::memcpy(&f, p, sizeof(float));
                const double clampedF = std::clamp(static_cast<double>(f), -1.0, 1.0);
                outVal = clampToBitDepth(std::llround(clampedF * targetDiv), targetBps);
                break;
            }
            default: {
                const int16_t s16 = static_cast<int16_t>(
                    static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8));
                outVal = s16;
                break;
            }
        }
        dst[i] = clampToBitDepth(outVal, targetBps);
    }
}

void AlacReader::refreshOutputFormatLocked() noexcept {
#ifdef __ANDROID__
    if (!codec_) return;
    if (AMediaFormat* outFmt = AMediaCodec_getOutputFormat(codec_)) {
        int32_t enc = 0;
        if (AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_PCM_ENCODING, &enc) && enc > 0) {
            pcmEncoding_ = enc;
        }
        int32_t ch = 0;
        if (AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch) && ch > 0) {
            decodedChannels_ = ch;
            info_.channels = ch;
        }
        AMediaFormat_delete(outFmt);
    }
    outputFormatVerified_ = true;
#endif
}

bool AlacReader::pumpCodecOnce(bool& outHadActivity) {
    outHadActivity = false;
#ifdef __ANDROID__
    if (!opened_ || !extractor_ || !codec_ || outputEos_) return false;

    for (int inp = 0; inp < 4 && !inputEos_; ++inp) {
        const int64_t waitUs = (inp == 0) ? 3000LL : 0LL;
        const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(codec_, waitUs);
        if (inIdx < 0) break;

        outHadActivity = true;
        size_t inCap = 0;
        uint8_t* inBuf = AMediaCodec_getInputBuffer(codec_, static_cast<size_t>(inIdx), &inCap);
        if (inBuf && inCap > 0) {
            const ssize_t sampleSize = AMediaExtractor_readSampleData(extractor_, inBuf, inCap);
            if (sampleSize < 0) {
                AMediaCodec_queueInputBuffer(
                    codec_, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                inputEos_ = true;
            } else {
                const int64_t pts = std::max<int64_t>(0, AMediaExtractor_getSampleTime(extractor_));
                AMediaCodec_queueInputBuffer(
                    codec_,
                    static_cast<size_t>(inIdx),
                    0,
                    static_cast<size_t>(sampleSize),
                    static_cast<uint64_t>(pts),
                    0);
                AMediaExtractor_advance(extractor_);
            }
        }
    }

    for (int outIter = 0; outIter < 8 && !outputEos_; ++outIter) {
        AMediaCodecBufferInfo bufInfo{};
        const int64_t waitUs = (outIter == 0) ? 8000LL : 0LL;
        const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(codec_, &bufInfo, waitUs);
        if (outIdx >= 0) {
            outHadActivity = true;
            if (!outputFormatVerified_) {
                refreshOutputFormatLocked();
            }
            size_t outCap = 0;
            const uint8_t* outBuf = AMediaCodec_getOutputBuffer(codec_, static_cast<size_t>(outIdx), &outCap);
            if (outBuf && bufInfo.size > 0) {
                const size_t offset = static_cast<size_t>(std::max<int32_t>(0, bufInfo.offset));
                const size_t avail = (offset < outCap) ? std::min<size_t>(bufInfo.size, outCap - offset) : 0;
                if (avail > 0) {
                    appendDecodedOutput(outBuf + offset, avail);
                }
            }
            AMediaCodec_releaseOutputBuffer(codec_, static_cast<size_t>(outIdx), false);
            if (bufInfo.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) {
                outputEos_ = true;
            }
        } else if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            outHadActivity = true;
            refreshOutputFormatLocked();
        } else if (outIdx == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            outHadActivity = true;
        } else {
            break;
        }
    }
    return !outputEos_;
#else
    return false;
#endif
}

size_t AlacReader::readFramesInt32(int32_t* outInterleaved, size_t maxFrames) {
    if (!opened_ || !outInterleaved || maxFrames == 0 || info_.channels <= 0) return 0;

    const size_t ch = static_cast<size_t>(info_.channels);
    const size_t wantSamples = maxFrames * ch;

    int stallCount = 0;
    while ((pendingPcm_.size() - pendingCursor_) < wantSamples && !outputEos_ && stallCount < 250) {
        const size_t before = pendingPcm_.size();
        bool hadActivity = false;
        const bool keepGoing = pumpCodecOnce(hadActivity);
        if (pendingPcm_.size() > before || hadActivity) {
            stallCount = 0;
        } else if (!keepGoing) {
            break;
        } else {
            ++stallCount;
        }
    }

    const size_t availSamples = pendingPcm_.size() - pendingCursor_;
    const size_t framesReady = std::min(maxFrames, availSamples / ch);
    if (framesReady == 0) return 0;

    const size_t copySamples = framesReady * ch;
    std::memcpy(outInterleaved, pendingPcm_.data() + pendingCursor_, copySamples * sizeof(int32_t));
    pendingCursor_ += copySamples;
    currentFrame_ += framesReady;
    return framesReady;
}

size_t AlacReader::readFramesFloat(float* outInterleaved, size_t maxFrames) {
    if (!opened_ || !outInterleaved || maxFrames == 0 || info_.channels <= 0) return 0;

    const size_t ch = static_cast<size_t>(info_.channels);
    std::vector<int32_t> tmp(maxFrames * ch);
    const size_t gotFrames = readFramesInt32(tmp.data(), maxFrames);
    if (gotFrames == 0) return 0;

    const float invScale = static_cast<float>(1.0 / bitDepthDivisor(info_.bitsPerSample));
    const size_t count = gotFrames * ch;
    for (size_t i = 0; i < count; ++i) {
        outInterleaved[i] = std::clamp(static_cast<float>(tmp[i]) * invScale, -1.0f, 1.0f);
    }
    return gotFrames;
}

} // namespace flacsentinel
