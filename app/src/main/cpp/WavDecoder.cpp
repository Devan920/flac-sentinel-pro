#include "WavDecoder.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <sys/stat.h>
#include <unistd.h>

#include "CommonUtils.h"

namespace flacsentinel {

namespace {

inline uint16_t readU16LE(const uint8_t* p) noexcept {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t readU32LE(const uint8_t* p) noexcept {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

inline uint64_t readU64LE(const uint8_t* p) noexcept {
    return static_cast<uint64_t>(readU32LE(p)) |
           (static_cast<uint64_t>(readU32LE(p + 4)) << 32);
}

inline uint16_t readU16BE(const uint8_t* p) noexcept {
    return (static_cast<uint16_t>(p[0]) << 8) | static_cast<uint16_t>(p[1]);
}

inline uint32_t readU32BE(const uint8_t* p) noexcept {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

inline bool fourccEq(const uint8_t* p, const char (&tag)[5]) noexcept {
    return p[0] == static_cast<uint8_t>(tag[0]) &&
           p[1] == static_cast<uint8_t>(tag[1]) &&
           p[2] == static_cast<uint8_t>(tag[2]) &&
           p[3] == static_cast<uint8_t>(tag[3]);
}

std::string trimRiffText(const uint8_t* data, size_t len) {
    while (len > 0 && (data[len - 1] == 0 || data[len - 1] == ' ' || data[len - 1] == '\n' || data[len - 1] == '\r')) {
        --len;
    }
    return len > 0 ? std::string(reinterpret_cast<const char*>(data), len) : std::string();
}

/**
 * Decodes Apple 80-bit IEEE 754 extended float used in AIFF COMM sampleRate field.
 */
double parseIeee80Extended(const uint8_t p[10]) noexcept {
    const uint16_t signExp = readU16BE(p);
    const int sign = (signExp & 0x8000u) ? -1 : 1;
    const int exp = static_cast<int>(signExp & 0x7FFFu);
    const uint64_t mantissa =
        (static_cast<uint64_t>(readU32BE(p + 2)) << 32) |
        static_cast<uint64_t>(readU32BE(p + 6));
    if (exp == 0 && mantissa == 0) return 0.0;
    if (exp == 0x7FFF) return 0.0;
    const double val = std::ldexp(static_cast<double>(mantissa), exp - 16383 - 63);
    return sign * val;
}

uint64_t determineFdFileSize(int fd) noexcept {
    struct stat st{};
    if (::fstat(fd, &st) == 0 && S_ISREG(st.st_mode)) {
        return static_cast<uint64_t>(st.st_size);
    }
    const off_t cur = ::lseek(fd, 0, SEEK_CUR);
    const off_t endPos = ::lseek(fd, 0, SEEK_END);
    if (cur >= 0) {
        ::lseek(fd, cur, SEEK_SET);
    }
    return (endPos > 0) ? static_cast<uint64_t>(endPos) : 0ULL;
}

} // namespace

AudioContainerType detectAudioContainerFd(int fd) noexcept {
    if (fd < 0) return AudioContainerType::UNKNOWN;
    uint8_t hdr[12]{};
    const ssize_t r = safePread(fd, hdr, sizeof(hdr), 0);
    if (r < 4) return AudioContainerType::UNKNOWN;

    if (fourccEq(hdr, "fLaC")) {
        return AudioContainerType::FLAC;
    }
    if (r >= 12) {
        if ((fourccEq(hdr, "RIFF") || fourccEq(hdr, "RF64")) && fourccEq(hdr + 8, "WAVE")) {
            return AudioContainerType::WAV;
        }
        if (fourccEq(hdr, "FORM") && (fourccEq(hdr + 8, "AIFF") || fourccEq(hdr + 8, "AIFC"))) {
            return AudioContainerType::AIFF;
        }
    }
    if (hdr[0] == 'I' && hdr[1] == 'D' && hdr[2] == '3' && r >= 10) {
        const uint64_t id3Size =
            (static_cast<uint64_t>(hdr[6] & 0x7Fu) << 21) |
            (static_cast<uint64_t>(hdr[7] & 0x7Fu) << 14) |
            (static_cast<uint64_t>(hdr[8] & 0x7Fu) << 7) |
            static_cast<uint64_t>(hdr[9] & 0x7Fu);
        uint8_t magic[4]{};
        if (safePread(fd, magic, 4, static_cast<off_t>(10ULL + id3Size)) == 4 && fourccEq(magic, "fLaC")) {
            return AudioContainerType::FLAC;
        }
    }
    if (r >= 8 && fourccEq(hdr + 4, "ftyp")) {
        const uint64_t fileSize = determineFdFileSize(fd);
        auto scanBoxes = [&](auto& self, uint64_t startOff, uint64_t endOff, int depth) noexcept -> AudioContainerType {
            if (depth > 8 || endOff > fileSize) return AudioContainerType::UNKNOWN;
            uint64_t off = startOff;
            while (off + 8ULL <= endOff) {
                uint8_t boxHdr[16]{};
                if (safePread(fd, boxHdr, 8, static_cast<off_t>(off)) != 8) break;
                uint64_t boxSize = static_cast<uint64_t>(readU32BE(boxHdr));
                uint64_t headerLen = 8ULL;
                if (boxSize == 1ULL) {
                    if (off + 16ULL > endOff) break;
                    if (safePread(fd, boxHdr + 8, 8, static_cast<off_t>(off + 8ULL)) != 8) break;
                    boxSize = (static_cast<uint64_t>(readU32BE(boxHdr + 8)) << 32) |
                              static_cast<uint64_t>(readU32BE(boxHdr + 12));
                    headerLen = 16ULL;
                } else if (boxSize == 0ULL) {
                    boxSize = endOff - off;
                }
                if (boxSize < headerLen || off + boxSize > endOff) break;
                const uint8_t* cc = boxHdr + 4;
                if (fourccEq(cc, "moov") || fourccEq(cc, "trak") ||
                    fourccEq(cc, "mdia") || fourccEq(cc, "minf") || fourccEq(cc, "stbl")) {
                    const AudioContainerType inner = self(self, off + headerLen, off + boxSize, depth + 1);
                    if (inner == AudioContainerType::ALAC) return inner;
                    if (inner == AudioContainerType::MP4_LOSSY) {
                        // Keep scanning in case another track in moov is ALAC, otherwise remember AAC/MP4
                        return AudioContainerType::MP4_LOSSY;
                    }
                } else if (fourccEq(cc, "stsd") && boxSize >= headerLen + 16ULL) {
                    uint8_t stsdMeta[8]{};
                    if (safePread(fd, stsdMeta, 8, static_cast<off_t>(off + headerLen)) == 8) {
                        const uint32_t entryCount = std::min<uint32_t>(readU32BE(stsdMeta + 4), 16u);
                        uint64_t entryOff = off + headerLen + 8ULL;
                        AudioContainerType found = AudioContainerType::UNKNOWN;
                        for (uint32_t e = 0; e < entryCount && entryOff + 8ULL <= off + boxSize; ++e) {
                            uint8_t entryHdr[8]{};
                            if (safePread(fd, entryHdr, 8, static_cast<off_t>(entryOff)) != 8) break;
                            const uint64_t eSize = readU32BE(entryHdr);
                            if (fourccEq(entryHdr + 4, "alac")) {
                                return AudioContainerType::ALAC;
                            }
                            if (fourccEq(entryHdr + 4, "mp4a")) {
                                found = AudioContainerType::MP4_LOSSY;
                            }
                            if (eSize < 8ULL) break;
                            entryOff += eSize;
                        }
                        if (found != AudioContainerType::UNKNOWN) return found;
                    }
                }
                off += boxSize;
            }
            return AudioContainerType::UNKNOWN;
        };

        const AudioContainerType probed = scanBoxes(scanBoxes, 0ULL, fileSize, 0);
        return (probed != AudioContainerType::UNKNOWN) ? probed : AudioContainerType::MP4_LOSSY;
    }
    return AudioContainerType::UNKNOWN;
}

bool WavAiffReader::open(int fd) {
    close();
    if (fd < 0) return false;

    const AudioContainerType kind = detectAudioContainerFd(fd);
    if (kind != AudioContainerType::WAV && kind != AudioContainerType::AIFF) {
        return false;
    }

    const uint64_t fileSize = determineFdFileSize(fd);
    if (fileSize < 12) return false;

    fd_ = fd;
    info_ = PcmStreamInfo{};
    info_.container = kind;
    info_.fileSize = fileSize;

    const bool ok = (kind == AudioContainerType::WAV) ? parseWav(fileSize) : parseAiff(fileSize);
    if (!ok) {
        close();
        return false;
    }

    opened_ = true;
    currentFrame_ = 0;
    return true;
}

void WavAiffReader::close() noexcept {
    fd_ = -1;
    opened_ = false;
    info_ = PcmStreamInfo{};
    currentFrame_ = 0;
}

bool WavAiffReader::parseWav(uint64_t fileSize) {
    uint8_t hdr[12]{};
    if (safePread(fd_, hdr, 12, 0) != 12) return false;
    const bool isRf64 = fourccEq(hdr, "RF64");

    bool hasFmt = false;
    bool hasData = false;
    uint64_t ds64DataSize = 0;
    uint64_t offset = 12;

    std::vector<uint8_t> chunkBuf;

    while (offset + 8 <= fileSize) {
        uint8_t chHdr[8]{};
        if (safePread(fd_, chHdr, 8, static_cast<off_t>(offset)) != 8) break;
        const uint64_t rawSize = static_cast<uint64_t>(readU32LE(chHdr + 4));
        const uint64_t payloadOffset = offset + 8;

        if (fourccEq(chHdr, "ds64") && rawSize >= 24 && payloadOffset + 24 <= fileSize) {
            uint8_t ds[24]{};
            if (safePread(fd_, ds, 24, static_cast<off_t>(payloadOffset)) == 24) {
                ds64DataSize = readU64LE(ds + 8);
            }
        } else if (fourccEq(chHdr, "fmt ") && rawSize >= 16 && payloadOffset + 16 <= fileSize) {
            const size_t readLen = static_cast<size_t>(std::min<uint64_t>(rawSize, 64ULL));
            chunkBuf.resize(readLen);
            if (safePread(fd_, chunkBuf.data(), readLen, static_cast<off_t>(payloadOffset)) ==
                static_cast<ssize_t>(readLen)) {
                uint16_t formatTag = readU16LE(chunkBuf.data() + 0);
                const uint16_t channels = readU16LE(chunkBuf.data() + 2);
                const uint32_t sampleRate = readU32LE(chunkBuf.data() + 4);
                const uint16_t blockAlign = readU16LE(chunkBuf.data() + 12);
                const uint16_t bitsPerSample = readU16LE(chunkBuf.data() + 14);

                bool isFloat = (formatTag == 3);
                bool supportedFmt = (formatTag == 1 || formatTag == 3);
                uint16_t validBits = bitsPerSample;

                if (formatTag == 0xFFFE && readLen >= 40) {
                    static constexpr uint8_t kSubformatTail[14] = {
                        0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x80,
                        0x00, 0x00, 0xAA, 0x00, 0x38, 0x9B, 0x71
                    };
                    const uint16_t extValid = readU16LE(chunkBuf.data() + 18);
                    const uint16_t subTag = readU16LE(chunkBuf.data() + 24);
                    if (std::memcmp(chunkBuf.data() + 26, kSubformatTail, 14) == 0 &&
                        (subTag == 1 || subTag == 3)) {
                        supportedFmt = true;
                        isFloat = (subTag == 3);
                        if (extValid > 0 && extValid <= bitsPerSample) {
                            validBits = extValid;
                        }
                    }
                }

                if (supportedFmt &&
                    channels >= 1 && channels <= 8 &&
                    sampleRate >= 8000 && sampleRate <= 768000 &&
                    (bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32) &&
                    (!isFloat || bitsPerSample == 32)) {
                    const uint16_t minAlign = static_cast<uint16_t>(channels * ((bitsPerSample + 7) / 8));
                    info_.channels = static_cast<int32_t>(channels);
                    info_.sampleRate = static_cast<int32_t>(sampleRate);
                    info_.bitsPerSample = static_cast<int32_t>(bitsPerSample);
                    info_.validBitsPerSample = static_cast<int32_t>(validBits);
                    info_.blockAlign = static_cast<int32_t>(std::max(blockAlign, minAlign));
                    info_.isFloat = isFloat;
                    info_.isBigEndian = false;
                    hasFmt = true;
                }
            }
        } else if (fourccEq(chHdr, "data")) {
            uint64_t effectiveDataBytes = rawSize;
            if (isRf64 && rawSize == 0xFFFFFFFFULL && ds64DataSize > 0) {
                effectiveDataBytes = ds64DataSize;
            }
            if (payloadOffset <= fileSize) {
                info_.dataOffset = payloadOffset;
                info_.dataSizeBytes = std::min(effectiveDataBytes, fileSize - payloadOffset);
                hasData = true;
            }
        } else if (fourccEq(chHdr, "LIST") && rawSize >= 4 && rawSize <= 1048576 &&
                   payloadOffset + rawSize <= fileSize) {
            chunkBuf.resize(static_cast<size_t>(rawSize));
            if (safePread(fd_, chunkBuf.data(), chunkBuf.size(), static_cast<off_t>(payloadOffset)) ==
                static_cast<ssize_t>(chunkBuf.size())) {
                if (fourccEq(chunkBuf.data(), "INFO")) {
                    size_t pos = 4;
                    while (pos + 8 <= chunkBuf.size()) {
                        const uint8_t* subId = chunkBuf.data() + pos;
                        const uint32_t subLen = readU32LE(chunkBuf.data() + pos + 4);
                        pos += 8;
                        if (pos + subLen > chunkBuf.size()) break;
                        const std::string val = trimRiffText(chunkBuf.data() + pos, subLen);
                        if (fourccEq(subId, "INAM") && info_.title.empty()) info_.title = val;
                        else if (fourccEq(subId, "IART") && info_.artist.empty()) info_.artist = val;
                        else if (fourccEq(subId, "IPRD") && info_.album.empty()) info_.album = val;
                        else if (fourccEq(subId, "ICRD") && info_.year.empty()) info_.year = val;
                        else if (fourccEq(subId, "IGNR") && info_.genre.empty()) info_.genre = val;
                        else if (fourccEq(subId, "ICMT") && info_.comment.empty()) info_.comment = val;
                        else if ((fourccEq(subId, "ITRK") || fourccEq(subId, "TRCK")) && info_.trackNumber == 0) {
                            info_.trackNumber = static_cast<int32_t>(std::strtol(val.c_str(), nullptr, 10));
                        }
                        pos += static_cast<size_t>(subLen) + (subLen & 1u);
                    }
                }
            }
        }

        uint64_t payloadAdvance = rawSize;
        if (fourccEq(chHdr, "data") && isRf64 && rawSize == 0xFFFFFFFFULL && ds64DataSize > 0) {
            payloadAdvance = ds64DataSize;
        }
        const uint64_t padded = payloadAdvance + (payloadAdvance & 1ULL);
        if (payloadOffset > UINT64_MAX - padded) break;
        const uint64_t nextOffset = payloadOffset + padded;
        if (nextOffset <= offset) break;
        offset = nextOffset;
    }

    if (!hasFmt || !hasData || info_.blockAlign <= 0 || info_.dataSizeBytes == 0) {
        return false;
    }
    info_.totalFrames = info_.dataSizeBytes / static_cast<uint64_t>(info_.blockAlign);
    return info_.totalFrames > 0;
}

bool WavAiffReader::parseAiff(uint64_t fileSize) {
    uint8_t hdr[12]{};
    if (safePread(fd_, hdr, 12, 0) != 12) return false;
    const bool isAifc = fourccEq(hdr + 8, "AIFC");

    bool hasComm = false;
    bool hasSsnd = false;
    uint64_t offset = 12;
    std::vector<uint8_t> chunkBuf;

    while (offset + 8 <= fileSize) {
        uint8_t chHdr[8]{};
        if (safePread(fd_, chHdr, 8, static_cast<off_t>(offset)) != 8) break;
        const uint64_t rawSize = static_cast<uint64_t>(readU32BE(chHdr + 4));
        const uint64_t payloadOffset = offset + 8;

        if (fourccEq(chHdr, "COMM") && rawSize >= 18 && payloadOffset + 18 <= fileSize) {
            const size_t readLen = static_cast<size_t>(std::min<uint64_t>(rawSize, 64ULL));
            chunkBuf.resize(readLen);
            if (safePread(fd_, chunkBuf.data(), readLen, static_cast<off_t>(payloadOffset)) ==
                static_cast<ssize_t>(readLen)) {
                const uint16_t channels = readU16BE(chunkBuf.data() + 0);
                const uint16_t bitsPerSample = readU16BE(chunkBuf.data() + 6);
                const double srDouble = parseIeee80Extended(chunkBuf.data() + 8);
                const int32_t sampleRate = static_cast<int32_t>(std::llround(srDouble));

                bool isFloat = false;
                bool isBigEndian = true;
                bool supported = true;

                if (isAifc && readLen >= 22) {
                    const uint8_t* comp = chunkBuf.data() + 18;
                    if (fourccEq(comp, "NONE") || fourccEq(comp, "twos") ||
                        fourccEq(comp, "in24") || fourccEq(comp, "in32")) {
                        isBigEndian = true;
                    } else if (fourccEq(comp, "sowt")) {
                        isBigEndian = false;
                    } else if (fourccEq(comp, "fl32") || fourccEq(comp, "FL32")) {
                        isBigEndian = true;
                        isFloat = true;
                    } else {
                        supported = false;
                    }
                }

                if (supported &&
                    channels >= 1 && channels <= 8 &&
                    sampleRate >= 8000 && sampleRate <= 768000 &&
                    (bitsPerSample == 8 || bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32) &&
                    (!isFloat || bitsPerSample == 32)) {
                    const int32_t bytesPerSample = (bitsPerSample + 7) / 8;
                    info_.channels = static_cast<int32_t>(channels);
                    info_.sampleRate = sampleRate;
                    info_.bitsPerSample = static_cast<int32_t>(bitsPerSample);
                    info_.validBitsPerSample = static_cast<int32_t>(bitsPerSample);
                    info_.blockAlign = info_.channels * bytesPerSample;
                    info_.isFloat = isFloat;
                    info_.isBigEndian = isBigEndian;
                    hasComm = true;
                }
            }
        } else if (fourccEq(chHdr, "SSND") && rawSize >= 8 && payloadOffset + 8 <= fileSize) {
            uint8_t ssndHdr[8]{};
            if (safePread(fd_, ssndHdr, 8, static_cast<off_t>(payloadOffset)) == 8) {
                const uint64_t ssndOffset = static_cast<uint64_t>(readU32BE(ssndHdr + 0));
                const uint64_t pcmStart = payloadOffset + 8ULL + ssndOffset;
                const uint64_t pcmLen = (rawSize > 8ULL + ssndOffset)
                    ? (rawSize - 8ULL - ssndOffset)
                    : 0ULL;
                if (pcmStart <= fileSize) {
                    info_.dataOffset = pcmStart;
                    info_.dataSizeBytes = std::min(pcmLen, fileSize - pcmStart);
                    hasSsnd = true;
                }
            }
        } else if ((fourccEq(chHdr, "NAME") || fourccEq(chHdr, "AUTH") || fourccEq(chHdr, "ANNO")) &&
                   rawSize > 0 && rawSize <= 4096 && payloadOffset + rawSize <= fileSize) {
            chunkBuf.resize(static_cast<size_t>(rawSize));
            if (safePread(fd_, chunkBuf.data(), chunkBuf.size(), static_cast<off_t>(payloadOffset)) ==
                static_cast<ssize_t>(chunkBuf.size())) {
                const std::string val = trimRiffText(chunkBuf.data(), chunkBuf.size());
                if (fourccEq(chHdr, "NAME") && info_.title.empty()) info_.title = val;
                else if (fourccEq(chHdr, "AUTH") && info_.artist.empty()) info_.artist = val;
                else if (fourccEq(chHdr, "ANNO") && info_.comment.empty()) info_.comment = val;
            }
        }

        const uint64_t padded = rawSize + (rawSize & 1ULL);
        if (payloadOffset > UINT64_MAX - padded) break;
        const uint64_t nextOffset = payloadOffset + padded;
        if (nextOffset <= offset) break;
        offset = nextOffset;
    }

    if (!hasComm || !hasSsnd || info_.blockAlign <= 0 || info_.dataSizeBytes == 0) {
        return false;
    }
    info_.totalFrames = info_.dataSizeBytes / static_cast<uint64_t>(info_.blockAlign);
    return info_.totalFrames > 0;
}

bool WavAiffReader::seekFrame(uint64_t frameIndex) noexcept {
    if (!opened_) return false;
    currentFrame_ = std::min(frameIndex, info_.totalFrames);
    return true;
}

size_t WavAiffReader::readFramesInt32(int32_t* outInterleaved, size_t maxFrames) {
    if (!opened_ || !outInterleaved || maxFrames == 0 || currentFrame_ >= info_.totalFrames) {
        return 0;
    }
    const size_t align = static_cast<size_t>(info_.blockAlign);
    const size_t maxChunkFrames = std::max<size_t>(1, kMaxIoChunkBytes / align);
    const size_t remainingFrames = static_cast<size_t>(
        std::min<uint64_t>(info_.totalFrames - currentFrame_, static_cast<uint64_t>(maxFrames)));
    const size_t targetFrames = std::min(remainingFrames, maxChunkFrames);
    const size_t bytesNeeded = targetFrames * align;

    if (ioBuf_.size() < bytesNeeded) {
        ioBuf_.resize(bytesNeeded);
    }

    const uint64_t byteOffset = info_.dataOffset + currentFrame_ * static_cast<uint64_t>(align);
    const ssize_t n = safePread(fd_, ioBuf_.data(), bytesNeeded, static_cast<off_t>(byteOffset));
    if (n <= 0) {
        return 0;
    }

    const size_t framesRead = static_cast<size_t>(n) / align;
    if (framesRead == 0) return 0;

    const int ch = info_.channels;
    const int bps = info_.bitsPerSample;
    const int bytesPerSample = (bps + 7) / 8;
    const bool be = info_.isBigEndian;
    const bool isFl = info_.isFloat;
    const bool isUnsignedWav8 = (!be && bps == 8);

    size_t outIdx = 0;
    for (size_t f = 0; f < framesRead; ++f) {
        const uint8_t* framePtr = ioBuf_.data() + f * align;
        for (int c = 0; c < ch; ++c) {
            const uint8_t* sPtr = framePtr + static_cast<size_t>(c) * static_cast<size_t>(bytesPerSample);
            int32_t sample = 0;
            if (isFl && bps == 32) {
                const uint32_t bits = be ? readU32BE(sPtr) : readU32LE(sPtr);
                float fv = 0.0f;
                std::memcpy(&fv, &bits, sizeof(float));
                if (!std::isfinite(fv)) fv = 0.0f;
                fv = std::clamp(fv, -1.0f, 1.0f);
                sample = static_cast<int32_t>(std::llround(static_cast<double>(fv) * 2147483647.0));
            } else if (bps == 16) {
                const uint16_t raw = be ? readU16BE(sPtr) : readU16LE(sPtr);
                sample = static_cast<int32_t>(static_cast<int16_t>(raw));
            } else if (bps == 24) {
                uint32_t u = be
                    ? ((static_cast<uint32_t>(sPtr[0]) << 16) |
                       (static_cast<uint32_t>(sPtr[1]) << 8) |
                       static_cast<uint32_t>(sPtr[2]))
                    : (static_cast<uint32_t>(sPtr[0]) |
                       (static_cast<uint32_t>(sPtr[1]) << 8) |
                       (static_cast<uint32_t>(sPtr[2]) << 16));
                if (u & 0x800000u) {
                    u |= 0xFF000000u;
                }
                sample = static_cast<int32_t>(u); // Range [-8388608, 8388607]
            } else if (bps == 32) {
                const uint32_t u = be ? readU32BE(sPtr) : readU32LE(sPtr);
                sample = static_cast<int32_t>(u);
            } else { // 8-bit
                sample = isUnsignedWav8
                    ? (static_cast<int32_t>(sPtr[0]) - 128)
                    : static_cast<int32_t>(static_cast<int8_t>(sPtr[0]));
            }
            outInterleaved[outIdx++] = sample;
        }
    }

    currentFrame_ += framesRead;
    return framesRead;
}

size_t WavAiffReader::readFramesFloat(float* outInterleaved, size_t maxFrames) {
    if (!opened_ || !outInterleaved || maxFrames == 0 || currentFrame_ >= info_.totalFrames) {
        return 0;
    }
    const size_t align = static_cast<size_t>(info_.blockAlign);
    const size_t maxChunkFrames = std::max<size_t>(1, kMaxIoChunkBytes / align);
    const size_t remainingFrames = static_cast<size_t>(
        std::min<uint64_t>(info_.totalFrames - currentFrame_, static_cast<uint64_t>(maxFrames)));
    const size_t targetFrames = std::min(remainingFrames, maxChunkFrames);
    const size_t bytesNeeded = targetFrames * align;

    if (ioBuf_.size() < bytesNeeded) {
        ioBuf_.resize(bytesNeeded);
    }

    const uint64_t byteOffset = info_.dataOffset + currentFrame_ * static_cast<uint64_t>(align);
    const ssize_t n = safePread(fd_, ioBuf_.data(), bytesNeeded, static_cast<off_t>(byteOffset));
    if (n <= 0) {
        return 0;
    }

    const size_t framesRead = static_cast<size_t>(n) / align;
    if (framesRead == 0) return 0;

    const int ch = info_.channels;
    const int bps = info_.bitsPerSample;
    const int bytesPerSample = (bps + 7) / 8;
    const bool be = info_.isBigEndian;
    const bool isFl = info_.isFloat;
    const bool isUnsignedWav8 = (!be && bps == 8);
    const float invScale =
        (bps <= 8) ? (1.0f / 128.0f) :
        (bps <= 16) ? (1.0f / 32768.0f) :
        (bps <= 24) ? (1.0f / 8388608.0f) :
        (1.0f / 2147483648.0f);

    size_t outIdx = 0;
    for (size_t f = 0; f < framesRead; ++f) {
        const uint8_t* framePtr = ioBuf_.data() + f * align;
        for (int c = 0; c < ch; ++c) {
            const uint8_t* sPtr = framePtr + static_cast<size_t>(c) * static_cast<size_t>(bytesPerSample);
            float sampleF = 0.0f;
            if (isFl && bps == 32) {
                const uint32_t bits = be ? readU32BE(sPtr) : readU32LE(sPtr);
                std::memcpy(&sampleF, &bits, sizeof(float));
                if (!std::isfinite(sampleF)) sampleF = 0.0f;
            } else if (bps == 16) {
                const uint16_t raw = be ? readU16BE(sPtr) : readU16LE(sPtr);
                sampleF = static_cast<float>(static_cast<int16_t>(raw)) * invScale;
            } else if (bps == 24) {
                uint32_t u = be
                    ? ((static_cast<uint32_t>(sPtr[0]) << 16) |
                       (static_cast<uint32_t>(sPtr[1]) << 8) |
                       static_cast<uint32_t>(sPtr[2]))
                    : (static_cast<uint32_t>(sPtr[0]) |
                       (static_cast<uint32_t>(sPtr[1]) << 8) |
                       (static_cast<uint32_t>(sPtr[2]) << 16));
                if (u & 0x800000u) u |= 0xFF000000u;
                sampleF = static_cast<float>(static_cast<int32_t>(u)) * invScale;
            } else if (bps == 32) {
                const uint32_t u = be ? readU32BE(sPtr) : readU32LE(sPtr);
                sampleF = static_cast<float>(static_cast<int32_t>(u)) * invScale;
            } else {
                const int32_t v = isUnsignedWav8
                    ? (static_cast<int32_t>(sPtr[0]) - 128)
                    : static_cast<int32_t>(static_cast<int8_t>(sPtr[0]));
                sampleF = static_cast<float>(v) * invScale;
            }
            outInterleaved[outIdx++] = sampleF;
        }
    }

    currentFrame_ += framesRead;
    return framesRead;
}

} // namespace flacsentinel
