#pragma once

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

#include <FLAC/stream_decoder.h>
#include <FLAC/stream_encoder.h>

#ifdef __ANDROID__
#include <android/log.h>
#define FLAC_LOG_TAG "FlacSentinelNative"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, FLAC_LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, FLAC_LOG_TAG, __VA_ARGS__)
#ifndef NDEBUG
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, FLAC_LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, FLAC_LOG_TAG, __VA_ARGS__)
#else
#define LOGI(...) ((void)0)
#define LOGD(...) ((void)0)
#endif
#else
#define LOGI(...) std::fprintf(stdout, "[I] " __VA_ARGS__), std::fprintf(stdout, "\n")
#define LOGW(...) std::fprintf(stderr, "[W] " __VA_ARGS__), std::fprintf(stderr, "\n")
#define LOGE(...) std::fprintf(stderr, "[E] " __VA_ARGS__), std::fprintf(stderr, "\n")
#define LOGD(...) std::fprintf(stdout, "[D] " __VA_ARGS__), std::fprintf(stdout, "\n")
#endif

namespace flacsentinel {

/**
 * Move-only RAII POSIX file descriptor owner.
 */
class UniqueFd {
public:
    UniqueFd() noexcept = default;
    explicit UniqueFd(int fd) noexcept : fd_(fd) {}
    ~UniqueFd() { reset(); }

    UniqueFd(const UniqueFd&) = delete;
    UniqueFd& operator=(const UniqueFd&) = delete;

    UniqueFd(UniqueFd&& other) noexcept : fd_(other.release()) {}
    UniqueFd& operator=(UniqueFd&& other) noexcept {
        if (this != &other) {
            reset(other.release());
        }
        return *this;
    }

    int get() const noexcept { return fd_; }
    bool valid() const noexcept { return fd_ >= 0; }

    int release() noexcept {
        int tmp = fd_;
        fd_ = -1;
        return tmp;
    }

    void reset(int newFd = -1) noexcept {
        if (fd_ >= 0) {
            ::close(fd_);
        }
        fd_ = newFd;
    }

private:
    int fd_ = -1;
};

inline ssize_t safePread(int fd, void* buf, size_t count, off_t offset) noexcept {
    while (true) {
        ssize_t r = ::pread(fd, buf, count, offset);
        if (r < 0 && errno == EINTR) continue;
        return r;
    }
}

inline ssize_t safePwrite(int fd, const void* buf, size_t count, off_t offset) noexcept {
    size_t total = 0;
    const auto* ptr = static_cast<const uint8_t*>(buf);
    while (total < count) {
        ssize_t w = ::pwrite(fd, ptr + total, count - total, offset + static_cast<off_t>(total));
        if (w < 0) {
            if (errno == EINTR) continue;
            return total > 0 ? static_cast<ssize_t>(total) : -1;
        }
        if (w == 0) break;
        total += static_cast<size_t>(w);
    }
    return static_cast<ssize_t>(total);
}

inline ssize_t safeWrite(int fd, const void* buf, size_t count) noexcept {
    size_t total = 0;
    const auto* ptr = static_cast<const uint8_t*>(buf);
    while (total < count) {
        ssize_t w = ::write(fd, ptr + total, count - total);
        if (w < 0) {
            if (errno == EINTR) continue;
            return total > 0 ? static_cast<ssize_t>(total) : -1;
        }
        if (w == 0) break;
        total += static_cast<size_t>(w);
    }
    return static_cast<ssize_t>(total);
}

/**
 * Standard RFC 1321 MD5 incremental hasher used to verify FLAC STREAMINFO PCM checksums.
 */
class Md5Hasher {
public:
    Md5Hasher() noexcept { reset(); }

    void reset() noexcept {
        state_[0] = 0x67452301u;
        state_[1] = 0xefcdab89u;
        state_[2] = 0x98badcfeu;
        state_[3] = 0x10325476u;
        totalBytes_ = 0;
        bufLen_ = 0;
    }

    void update(const uint8_t* data, size_t len) noexcept {
        if (!data || len == 0) return;
        totalBytes_ += len;

        size_t idx = 0;
        if (bufLen_ > 0) {
            size_t need = 64 - bufLen_;
            if (len < need) {
                std::memcpy(buffer_.data() + bufLen_, data, len);
                bufLen_ += len;
                return;
            }
            std::memcpy(buffer_.data() + bufLen_, data, need);
            transformBlock(buffer_.data());
            bufLen_ = 0;
            idx += need;
        }

        while (idx + 64 <= len) {
            transformBlock(data + idx);
            idx += 64;
        }

        if (idx < len) {
            bufLen_ = len - idx;
            std::memcpy(buffer_.data(), data + idx, bufLen_);
        }
    }

    void finalize(uint8_t digest[16]) noexcept {
        uint64_t totalBits = totalBytes_ * 8ULL;

        uint8_t pad = 0x80;
        updateRaw(&pad, 1);

        static const uint8_t zeros[64] = {};
        if (bufLen_ > 56) {
            updateRaw(zeros, 64 - bufLen_);
        }
        if (bufLen_ < 56) {
            updateRaw(zeros, 56 - bufLen_);
        }

        uint8_t lenBytes[8];
        for (int i = 0; i < 8; ++i) {
            lenBytes[i] = static_cast<uint8_t>((totalBits >> (8 * i)) & 0xFFu);
        }
        updateRaw(lenBytes, 8);

        for (int i = 0; i < 4; ++i) {
            digest[i * 4 + 0] = static_cast<uint8_t>(state_[i] & 0xFFu);
            digest[i * 4 + 1] = static_cast<uint8_t>((state_[i] >> 8) & 0xFFu);
            digest[i * 4 + 2] = static_cast<uint8_t>((state_[i] >> 16) & 0xFFu);
            digest[i * 4 + 3] = static_cast<uint8_t>((state_[i] >> 24) & 0xFFu);
        }
    }

    static std::string toHex(const uint8_t digest[16]) {
        static constexpr char kHex[] = "0123456789abcdef";
        std::string out(32, '0');
        for (int i = 0; i < 16; ++i) {
            out[i * 2] = kHex[(digest[i] >> 4) & 0x0F];
            out[i * 2 + 1] = kHex[digest[i] & 0x0F];
        }
        return out;
    }

private:
    uint32_t state_[4]{};
    uint64_t totalBytes_ = 0;
    size_t bufLen_ = 0;
    std::array<uint8_t, 64> buffer_{};

    void updateRaw(const uint8_t* data, size_t len) noexcept {
        size_t idx = 0;
        if (bufLen_ > 0) {
            size_t need = 64 - bufLen_;
            if (len < need) {
                std::memcpy(buffer_.data() + bufLen_, data, len);
                bufLen_ += len;
                return;
            }
            std::memcpy(buffer_.data() + bufLen_, data, need);
            transformBlock(buffer_.data());
            bufLen_ = 0;
            idx += need;
        }
        while (idx + 64 <= len) {
            transformBlock(data + idx);
            idx += 64;
        }
        if (idx < len) {
            bufLen_ = len - idx;
            std::memcpy(buffer_.data(), data + idx, bufLen_);
        }
    }

    static inline uint32_t rotl(uint32_t x, uint32_t n) noexcept {
        return (x << n) | (x >> (32u - n));
    }

    void transformBlock(const uint8_t block[64]) noexcept {
        static constexpr uint32_t kS[64] = {
            7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
            5,  9, 14, 20, 5,  9, 14, 20, 5,  9, 14, 20, 5,  9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
            6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
        };
        static constexpr uint32_t kK[64] = {
            0xd76aa478u, 0xe8c7b756u, 0x242070dbu, 0xc1bdceeeu,
            0xf57c0fafu, 0x4787c62au, 0xa8304613u, 0xfd469501u,
            0x698098d8u, 0x8b44f7afu, 0xffff5bb1u, 0x895cd7beu,
            0x6b901122u, 0xfd987193u, 0xa679438eu, 0x49b40821u,
            0xf61e2562u, 0xc040b340u, 0x265e5a51u, 0xe9b6c7aau,
            0xd62f105du, 0x02441453u, 0xd8a1e681u, 0xe7d3fbc8u,
            0x21e1cde6u, 0xc33707d6u, 0xf4d50d87u, 0x455a14edu,
            0xa9e3e905u, 0xfcefa3f8u, 0x676f02d9u, 0x8d2a4c8au,
            0xfffa3942u, 0x8771f681u, 0x6d9d6122u, 0xfde5380cu,
            0xa4beea44u, 0x4bdecfa9u, 0xf6bb4b60u, 0xbebfbc70u,
            0x289b7ec6u, 0xeaa127fau, 0xd4ef3085u, 0x04881d05u,
            0xd9d4d039u, 0xe6db99e5u, 0x1fa27cf8u, 0xc4ac5665u,
            0xf4292244u, 0x432aff97u, 0xab9423a7u, 0xfc93a039u,
            0x655b59c3u, 0x8f0ccc92u, 0xffeff47du, 0x85845dd1u,
            0x6fa87e4fu, 0xfe2ce6e0u, 0xa3014314u, 0x4e0811a1u,
            0xf7537e82u, 0xbd3af235u, 0x2ad7d2bbu, 0xeb86d391u
        };

        uint32_t m[16];
        for (int i = 0; i < 16; ++i) {
            m[i] = static_cast<uint32_t>(block[i * 4 + 0]) |
                   (static_cast<uint32_t>(block[i * 4 + 1]) << 8) |
                   (static_cast<uint32_t>(block[i * 4 + 2]) << 16) |
                   (static_cast<uint32_t>(block[i * 4 + 3]) << 24);
        }

        uint32_t a = state_[0];
        uint32_t b = state_[1];
        uint32_t c = state_[2];
        uint32_t d = state_[3];

        for (uint32_t i = 0; i < 64; ++i) {
            uint32_t f = 0;
            uint32_t g = 0;
            if (i < 16) {
                f = (b & c) | ((~b) & d);
                g = i;
            } else if (i < 32) {
                f = (d & b) | ((~d) & c);
                g = (5u * i + 1u) & 15u;
            } else if (i < 48) {
                f = b ^ c ^ d;
                g = (3u * i + 5u) & 15u;
            } else {
                f = c ^ (b | (~d));
                g = (7u * i) & 15u;
            }
            uint32_t temp = d;
            d = c;
            c = b;
            b = b + rotl(a + f + kK[i] + m[g], kS[i]);
            a = temp;
        }

        state_[0] += a;
        state_[1] += b;
        state_[2] += c;
        state_[3] += d;
    }
};

/**
 * Streaming 64 KB buffered POSIX FD reader for libFLAC stream decoder callbacks.
 * Performs zero full-file heap allocations and supports in-buffer cache hits on seek.
 */
class BufferedFdStream {
public:
    static constexpr size_t kBufferSize = 65536;

    void attach(int fd) noexcept {
        fd_ = fd;
        logicalPos_ = 0;
        bufStartOffset_ = 0;
        bufLen_ = 0;
        bufCursor_ = 0;
        fileSize_ = 0;
        seekable_ = false;

        if (fd_ < 0) return;

        struct stat st{};
        if (::fstat(fd_, &st) == 0 && S_ISREG(st.st_mode)) {
            fileSize_ = static_cast<uint64_t>(st.st_size);
            seekable_ = true;
            ::lseek(fd_, 0, SEEK_SET);
        } else {
            off_t endOff = ::lseek(fd_, 0, SEEK_END);
            if (endOff >= 0) {
                fileSize_ = static_cast<uint64_t>(endOff);
                seekable_ = true;
                ::lseek(fd_, 0, SEEK_SET);
            }
        }
    }

    uint64_t fileSize() const noexcept { return fileSize_; }
    bool isSeekable() const noexcept { return seekable_; }

    FLAC__StreamDecoderReadStatus flacRead(FLAC__byte buffer[], size_t* bytes) noexcept {
        if (fd_ < 0 || !bytes) {
            return FLAC__STREAM_DECODER_READ_STATUS_ABORT;
        }
        size_t requested = *bytes;
        if (requested == 0) {
            return FLAC__STREAM_DECODER_READ_STATUS_CONTINUE;
        }

        size_t totalCopied = 0;
        while (totalCopied < requested) {
            if (bufCursor_ < bufLen_) {
                size_t avail = bufLen_ - bufCursor_;
                size_t take = std::min(avail, requested - totalCopied);
                std::memcpy(buffer + totalCopied, ring_.data() + bufCursor_, take);
                bufCursor_ += take;
                logicalPos_ += take;
                totalCopied += take;
                continue;
            }

            bufStartOffset_ = logicalPos_;
            bufCursor_ = 0;
            bufLen_ = 0;

            ssize_t n = 0;
            if (seekable_) {
                n = safePread(fd_, ring_.data(), kBufferSize, static_cast<off_t>(logicalPos_));
                if (n < 0 && errno == ESPIPE) {
                    seekable_ = false;
                }
            }
            if (!seekable_) {
                while (true) {
                    n = ::read(fd_, ring_.data(), kBufferSize);
                    if (n < 0 && errno == EINTR) continue;
                    break;
                }
            }

            if (n < 0) {
                *bytes = totalCopied;
                return totalCopied > 0 ? FLAC__STREAM_DECODER_READ_STATUS_CONTINUE
                                       : FLAC__STREAM_DECODER_READ_STATUS_ABORT;
            }
            if (n == 0) {
                break; // EOF
            }
            bufLen_ = static_cast<size_t>(n);
        }

        *bytes = totalCopied;
        return totalCopied > 0 ? FLAC__STREAM_DECODER_READ_STATUS_CONTINUE
                               : FLAC__STREAM_DECODER_READ_STATUS_END_OF_STREAM;
    }

    FLAC__StreamDecoderSeekStatus flacSeek(FLAC__uint64 absoluteOffset) noexcept {
        if (!seekable_) return FLAC__STREAM_DECODER_SEEK_STATUS_UNSUPPORTED;
        if (absoluteOffset > fileSize_) {
            return FLAC__STREAM_DECODER_SEEK_STATUS_ERROR;
        }

        if (absoluteOffset >= bufStartOffset_ &&
            absoluteOffset <= bufStartOffset_ + bufLen_) {
            bufCursor_ = static_cast<size_t>(absoluteOffset - bufStartOffset_);
            logicalPos_ = absoluteOffset;
            return FLAC__STREAM_DECODER_SEEK_STATUS_OK;
        }

        bufStartOffset_ = absoluteOffset;
        bufLen_ = 0;
        bufCursor_ = 0;
        logicalPos_ = absoluteOffset;
        return FLAC__STREAM_DECODER_SEEK_STATUS_OK;
    }

    FLAC__StreamDecoderTellStatus flacTell(FLAC__uint64* absoluteOffset) const noexcept {
        if (!seekable_ || !absoluteOffset) {
            return FLAC__STREAM_DECODER_TELL_STATUS_UNSUPPORTED;
        }
        *absoluteOffset = logicalPos_;
        return FLAC__STREAM_DECODER_TELL_STATUS_OK;
    }

    FLAC__StreamDecoderLengthStatus flacLength(FLAC__uint64* streamLength) const noexcept {
        if (!seekable_ || !streamLength) {
            return FLAC__STREAM_DECODER_LENGTH_STATUS_UNSUPPORTED;
        }
        *streamLength = fileSize_;
        return FLAC__STREAM_DECODER_LENGTH_STATUS_OK;
    }

    FLAC__bool flacEof() const noexcept {
        return (seekable_ && logicalPos_ >= fileSize_) ? 1 : 0;
    }

    static FLAC__StreamDecoderReadStatus readCb(
        const FLAC__StreamDecoder*, FLAC__byte buffer[], size_t* bytes, void* clientData) noexcept {
        return static_cast<BufferedFdStream*>(clientData)->flacRead(buffer, bytes);
    }

    static FLAC__StreamDecoderSeekStatus seekCb(
        const FLAC__StreamDecoder*, FLAC__uint64 offset, void* clientData) noexcept {
        return static_cast<BufferedFdStream*>(clientData)->flacSeek(offset);
    }

    static FLAC__StreamDecoderTellStatus tellCb(
        const FLAC__StreamDecoder*, FLAC__uint64* offset, void* clientData) noexcept {
        return static_cast<BufferedFdStream*>(clientData)->flacTell(offset);
    }

    static FLAC__StreamDecoderLengthStatus lengthCb(
        const FLAC__StreamDecoder*, FLAC__uint64* length, void* clientData) noexcept {
        return static_cast<BufferedFdStream*>(clientData)->flacLength(length);
    }

    static FLAC__bool eofCb(
        const FLAC__StreamDecoder*, void* clientData) noexcept {
        return static_cast<BufferedFdStream*>(clientData)->flacEof();
    }

private:
    int fd_ = -1;
    bool seekable_ = false;
    uint64_t fileSize_ = 0;
    uint64_t logicalPos_ = 0;
    uint64_t bufStartOffset_ = 0;
    size_t bufLen_ = 0;
    size_t bufCursor_ = 0;
    std::array<uint8_t, kBufferSize> ring_{};
};

} // namespace flacsentinel
