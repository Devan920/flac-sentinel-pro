#include "FlacMetadataTagEngine.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include <chromaprint.h>
#include <FLAC/metadata.h>
#include <FLAC/stream_decoder.h>
#include <FLAC/stream_encoder.h>

#include <aifffile.h>
#include <attachedpictureframe.h>
#include <flacfile.h>
#include <id3v2framefactory.h>
#include <id3v2tag.h>
#include <infotag.h>
#include <mp4coverart.h>
#include <mp4file.h>
#include <mp4item.h>
#include <mp4properties.h>
#include <mp4tag.h>
#include <tiostream.h>
#include <tstring.h>
#include <wavfile.h>
#include <xiphcomment.h>

#include "AlacDecoder.h"
#include "CommonUtils.h"
#include "WavDecoder.h"

namespace flacsentinel {

namespace {

/**
 * Custom TagLib::IOStream directly wrapping a raw POSIX file descriptor via pread/pwrite/ftruncate.
 * Allows TagLib::FLAC::File to operate directly on Android SAF ParcelFileDescriptors without file paths.
 */
class FdIOStream final : public TagLib::IOStream {
public:
    FdIOStream(int fd, bool readOnly) noexcept
        : fd_(fd), readOnly_(readOnly) {}

    TagLib::FileName name() const override {
        return "fd_stream.flac";
    }

    TagLib::ByteVector readBlock(unsigned long length) override {
        if (fd_ < 0 || length == 0) return TagLib::ByteVector();
        const long fileLen = this->length();
        if (cursor_ >= fileLen) return TagLib::ByteVector();

        const unsigned long avail = static_cast<unsigned long>(fileLen - cursor_);
        const unsigned long toRead = std::min(length, avail);
        TagLib::ByteVector vec(static_cast<unsigned int>(toRead), 0);

        unsigned long total = 0;
        while (total < toRead) {
            ssize_t r = safePread(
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

    void writeBlock(const TagLib::ByteVector& data) override {
        if (fd_ < 0 || readOnly_ || data.isEmpty()) return;
        ssize_t w = safePwrite(fd_, data.data(), data.size(), static_cast<off_t>(cursor_));
        if (w > 0) {
            cursor_ += static_cast<long>(w);
        }
    }

    void insert(const TagLib::ByteVector& data, unsigned long start, unsigned long replace) override {
        if (fd_ < 0 || readOnly_) return;
        const long curLen = this->length();
        const long clampedStart = std::clamp(static_cast<long>(start), 0L, curLen);
        const long replaceBytes = std::min<long>(
            static_cast<long>(replace), curLen - clampedStart);
        const long dataSize = static_cast<long>(data.size());
        const long delta = dataSize - replaceBytes;

        constexpr size_t kChunk = 65536;
        std::vector<uint8_t> buf(kChunk);

        if (delta > 0) {
            // Shift tail right, copying backward
            long tailStart = clampedStart + replaceBytes;
            long remaining = curLen - tailStart;
            while (remaining > 0) {
                size_t step = static_cast<size_t>(std::min<long>(remaining, kChunk));
                long srcOff = tailStart + remaining - static_cast<long>(step);
                ssize_t r = safePread(fd_, buf.data(), step, static_cast<off_t>(srcOff));
                if (r <= 0) break;
                safePwrite(fd_, buf.data(), static_cast<size_t>(r), static_cast<off_t>(srcOff + delta));
                remaining -= static_cast<long>(r);
            }
        } else if (delta < 0) {
            // Shift tail left, copying forward
            long srcOff = clampedStart + replaceBytes;
            long dstOff = clampedStart + dataSize;
            long remaining = curLen - srcOff;
            while (remaining > 0) {
                size_t step = static_cast<size_t>(std::min<long>(remaining, kChunk));
                ssize_t r = safePread(fd_, buf.data(), step, static_cast<off_t>(srcOff));
                if (r <= 0) break;
                safePwrite(fd_, buf.data(), static_cast<size_t>(r), static_cast<off_t>(dstOff));
                srcOff += static_cast<long>(r);
                dstOff += static_cast<long>(r);
                remaining -= static_cast<long>(r);
            }
            truncate(curLen + delta);
        }

        if (dataSize > 0) {
            safePwrite(fd_, data.data(), data.size(), static_cast<off_t>(clampedStart));
        }
        cursor_ = clampedStart + dataSize;
    }

    void removeBlock(unsigned long start, unsigned long length) override {
        if (fd_ < 0 || readOnly_ || length == 0) return;
        const long curLen = this->length();
        const long startOff = static_cast<long>(start);
        if (startOff >= curLen) return;
        const long toRemove = std::min<long>(
            static_cast<long>(length), curLen - startOff);

        constexpr size_t kChunk = 65536;
        std::vector<uint8_t> buf(kChunk);
        long srcOff = startOff + toRemove;
        long dstOff = startOff;
        long remaining = curLen - srcOff;

        while (remaining > 0) {
            size_t step = static_cast<size_t>(std::min<long>(remaining, kChunk));
            ssize_t r = safePread(fd_, buf.data(), step, static_cast<off_t>(srcOff));
            if (r <= 0) break;
            safePwrite(fd_, buf.data(), static_cast<size_t>(r), static_cast<off_t>(dstOff));
            srcOff += static_cast<long>(r);
            dstOff += static_cast<long>(r);
            remaining -= static_cast<long>(r);
        }
        truncate(curLen - toRemove);
        if (cursor_ > curLen - toRemove) {
            cursor_ = curLen - toRemove;
        }
    }

    bool readOnly() const override { return readOnly_; }
    bool isOpen() const override { return fd_ >= 0; }

    void seek(long offset, Position p) override {
        if (fd_ < 0) return;
        long base = 0;
        if (p == Current) base = cursor_;
        else if (p == End) base = length();
        cursor_ = std::max<long>(0L, base + offset);
    }

    void clear() override {}

    long tell() const override { return cursor_; }

    long length() override {
        if (fd_ < 0) return 0;
        struct stat st{};
        if (::fstat(fd_, &st) == 0 && S_ISREG(st.st_mode)) {
            return static_cast<long>(st.st_size);
        }
        off_t endPos = ::lseek(fd_, 0, SEEK_END);
        return endPos >= 0 ? static_cast<long>(endPos) : 0L;
    }

    void truncate(long length) override {
        if (fd_ < 0 || readOnly_) return;
        if (::ftruncate(fd_, static_cast<off_t>(std::max<long>(0L, length))) == 0) {
            if (cursor_ > length) cursor_ = length;
        }
    }

private:
    int fd_ = -1;
    bool readOnly_ = true;
    long cursor_ = 0;
};

std::string getVorbisFirst(const TagLib::Ogg::FieldListMap& map, const char* key) {
    auto it = map.find(key);
    if (it == map.end() || it->second.isEmpty()) return {};
    return it->second.front().to8Bit(true);
}

std::string getVorbisFirstAny(
    const TagLib::Ogg::FieldListMap& map, std::initializer_list<const char*> keys) {
    for (const char* k : keys) {
        std::string val = getVorbisFirst(map, k);
        if (!val.empty()) return val;
    }
    return {};
}

int32_t parseIntSafe(const std::string& s, int32_t fallback) {
    if (s.empty()) return fallback;
    char* end = nullptr;
    long v = std::strtol(s.c_str(), &end, 10);
    if (end == s.c_str()) return fallback;
    return static_cast<int32_t>(v);
}

void setOrRemoveVorbis(TagLib::Ogg::XiphComment* xiph, const char* key, const std::string& value) {
    if (!xiph) return;
    if (value.empty()) {
        xiph->removeFields(key);
    } else {
        xiph->addField(key, TagLib::String(value, TagLib::String::UTF8), true);
    }
}

void appendFlacVorbisComment(FLAC__StreamMetadata* vc, const char* key, const std::string& val) {
    if (!vc || val.empty()) return;
    FLAC__StreamMetadata_VorbisComment_Entry entry;
    if (FLAC__metadata_object_vorbiscomment_entry_from_name_value_pair(
            &entry, key, val.c_str())) {
        FLAC__metadata_object_vorbiscomment_append_comment(vc, entry, false);
    }
}

} // namespace

std::optional<std::string> FlacMetadataTagEngine::computeChromaprintFd(
    int fd, int maxSeconds, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    if (fd < 0) return std::nullopt;

    const int clampedSec = std::clamp(maxSeconds, 5, 600);

    struct ChromaCtx {
        BufferedFdStream stream;
        ChromaprintContext* chroma = nullptr;
        int32_t sampleRate = 0;
        int32_t channels = 0;
        int32_t bitsPerSample = 0;
        uint64_t fedSamples = 0;
        uint64_t maxSamples = 0;
        int32_t maxSeconds = 120;
        bool started = false;
        bool abortedAtLimit = false;
        bool error = false;
        std::vector<int16_t> pcm16;
    };

    auto ctx = std::make_unique<ChromaCtx>();
    ctx->maxSeconds = clampedSec;
    ctx->stream.attach(fd);
    ctx->chroma = chromaprint_new(CHROMAPRINT_ALGORITHM_DEFAULT);
    if (!ctx->chroma) return std::nullopt;

    auto freeChroma = [](ChromaprintContext* c) {
        if (c) chromaprint_free(c);
    };
    std::unique_ptr<ChromaprintContext, decltype(freeChroma)> chromaGuard(ctx->chroma, freeChroma);

    const AudioContainerType kind = detectAudioContainerFd(fd);
    if (kind == AudioContainerType::WAV ||
        kind == AudioContainerType::AIFF ||
        kind == AudioContainerType::ALAC ||
        kind == AudioContainerType::MP4_LOSSY) {
        WavAiffReader wavReader;
        AlacReader alacReader;
        const bool isAlac = (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY);
        const bool opened = isAlac ? alacReader.open(fd) : wavReader.open(fd);
        if (!opened) return std::nullopt;
        const PcmStreamInfo& info = isAlac ? alacReader.info() : wavReader.info();
        if (info.sampleRate <= 0 || info.channels <= 0) return std::nullopt;
        if (chromaprint_start(ctx->chroma, info.sampleRate, info.channels) != 1) {
            return std::nullopt;
        }
        const uint64_t maxFrames = static_cast<uint64_t>(info.sampleRate) * static_cast<uint64_t>(clampedSec);
        const int effBps = info.isFloat ? 32 : info.bitsPerSample;
        std::vector<int32_t> i32Scratch(4096u * static_cast<size_t>(info.channels));
        std::vector<int16_t> i16Scratch(4096u * static_cast<size_t>(info.channels));
        uint64_t fed = 0;

        while (fed < maxFrames) {
            const size_t want = static_cast<size_t>(std::min<uint64_t>(4096ULL, maxFrames - fed));
            const size_t got = isAlac
                ? alacReader.readFramesInt32(i32Scratch.data(), want)
                : wavReader.readFramesInt32(i32Scratch.data(), want);
            if (got == 0) break;
            const size_t count = got * static_cast<size_t>(info.channels);
            if (effBps > 16) {
                const int shift = effBps - 16;
                for (size_t k = 0; k < count; ++k) {
                    i16Scratch[k] = static_cast<int16_t>(
                        std::clamp<int32_t>(i32Scratch[k] >> shift, -32768, 32767));
                }
            } else if (effBps == 16) {
                for (size_t k = 0; k < count; ++k) {
                    i16Scratch[k] = static_cast<int16_t>(i32Scratch[k]);
                }
            } else {
                const int shift = 16 - effBps;
                for (size_t k = 0; k < count; ++k) {
                    i16Scratch[k] = static_cast<int16_t>(i32Scratch[k] << shift);
                }
            }
            if (chromaprint_feed(ctx->chroma, i16Scratch.data(), static_cast<int>(count)) != 1) {
                return std::nullopt;
            }
            fed += got;
        }
        if (fed == 0 || chromaprint_finish(ctx->chroma) != 1) return std::nullopt;
        char* fpRaw = nullptr;
        if (chromaprint_get_fingerprint(ctx->chroma, &fpRaw) != 1 || !fpRaw) return std::nullopt;
        std::string fp(fpRaw);
        chromaprint_dealloc(fpRaw);
        return fp.empty() ? std::nullopt : std::optional<std::string>(std::move(fp));
    }

    auto metaCb = [](const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
        auto* c = static_cast<ChromaCtx*>(data);
        if (meta->type == FLAC__METADATA_TYPE_STREAMINFO && !c->started) {
            c->sampleRate = static_cast<int32_t>(meta->data.stream_info.sample_rate);
            c->channels = static_cast<int32_t>(meta->data.stream_info.channels);
            c->bitsPerSample = static_cast<int32_t>(meta->data.stream_info.bits_per_sample);
            if (c->sampleRate > 0 && c->channels > 0) {
                c->maxSamples = static_cast<uint64_t>(c->sampleRate) *
                                static_cast<uint64_t>(c->maxSeconds);
                if (chromaprint_start(c->chroma, c->sampleRate, c->channels) == 1) {
                    c->started = true;
                } else {
                    c->error = true;
                }
            }
        }
    };

    auto errCb = [](const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void*) {};

    auto writeCb = [](const FLAC__StreamDecoder*, const FLAC__Frame* frame,
                      const FLAC__int32* const buffer[], void* data) -> FLAC__StreamDecoderWriteStatus {
        auto* c = static_cast<ChromaCtx*>(data);
        if (c->error) return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;

        if (!c->started) {
            c->sampleRate = static_cast<int32_t>(frame->header.sample_rate);
            c->channels = static_cast<int32_t>(frame->header.channels);
            c->bitsPerSample = static_cast<int32_t>(frame->header.bits_per_sample);
            if (c->sampleRate <= 0 || c->channels <= 0) {
                c->error = true;
                return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
            }
            c->maxSamples = static_cast<uint64_t>(c->sampleRate) *
                            static_cast<uint64_t>(c->maxSeconds);
            if (chromaprint_start(c->chroma, c->sampleRate, c->channels) != 1) {
                c->error = true;
                return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
            }
            c->started = true;
        }

        if (c->fedSamples >= c->maxSamples) {
            c->abortedAtLimit = true;
            return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
        }

        const uint64_t remaining = c->maxSamples - c->fedSamples;
        const uint32_t take = static_cast<uint32_t>(
            std::min<uint64_t>(frame->header.blocksize, remaining));
        const int chCount = static_cast<int>(frame->header.channels);
        const int bps = static_cast<int>(frame->header.bits_per_sample);

        c->pcm16.resize(static_cast<size_t>(take) * static_cast<size_t>(chCount));
        size_t idx = 0;
        if (bps > 16) {
            const int shift = bps - 16;
            for (uint32_t i = 0; i < take; ++i) {
                for (int ch = 0; ch < chCount; ++ch) {
                    c->pcm16[idx++] = static_cast<int16_t>(
                        std::clamp<int32_t>(buffer[ch][i] >> shift, -32768, 32767));
                }
            }
        } else if (bps == 16) {
            for (uint32_t i = 0; i < take; ++i) {
                for (int ch = 0; ch < chCount; ++ch) {
                    c->pcm16[idx++] = static_cast<int16_t>(buffer[ch][i]);
                }
            }
        } else {
            const int shift = 16 - bps;
            for (uint32_t i = 0; i < take; ++i) {
                for (int ch = 0; ch < chCount; ++ch) {
                    c->pcm16[idx++] = static_cast<int16_t>(buffer[ch][i] << shift);
                }
            }
        }

        if (chromaprint_feed(c->chroma, c->pcm16.data(), static_cast<int>(idx)) != 1) {
            c->error = true;
            return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
        }
        c->fedSamples += take;

        if (c->fedSamples >= c->maxSamples) {
            c->abortedAtLimit = true;
            return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
        }
        return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
    };

    FLAC__StreamDecoder* dec = FLAC__stream_decoder_new();
    if (!dec) return std::nullopt;
    FLAC__stream_decoder_set_metadata_respond(dec, FLAC__METADATA_TYPE_STREAMINFO);

    bool ok = FLAC__stream_decoder_init_stream(
        dec,
        BufferedFdStream::readCb,
        BufferedFdStream::seekCb,
        BufferedFdStream::tellCb,
        BufferedFdStream::lengthCb,
        BufferedFdStream::eofCb,
        writeCb,
        metaCb,
        errCb,
        ctx.get()) == FLAC__STREAM_DECODER_INIT_STATUS_OK;

    if (ok) {
        FLAC__stream_decoder_process_until_end_of_stream(dec);
    }
    FLAC__stream_decoder_finish(dec);
    FLAC__stream_decoder_delete(dec);

    if (!ok || ctx->error || !ctx->started || ctx->fedSamples == 0) {
        return std::nullopt;
    }

    if (chromaprint_finish(ctx->chroma) != 1) {
        return std::nullopt;
    }

    char* fpRaw = nullptr;
    if (chromaprint_get_fingerprint(ctx->chroma, &fpRaw) != 1 || !fpRaw) {
        return std::nullopt;
    }
    std::string fp(fpRaw);
    chromaprint_dealloc(fpRaw);
    return fp.empty() ? std::nullopt : std::optional<std::string>(std::move(fp));
}

std::optional<TrackMetadataNative> FlacMetadataTagEngine::readFlacTagsFd(
    int fd, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    if (fd < 0) return std::nullopt;

    const AudioContainerType kind = detectAudioContainerFd(fd);
    if (kind == AudioContainerType::WAV) {
        TrackMetadataNative meta;
        FdIOStream ioStream(fd, true);
        TagLib::RIFF::WAV::File wavFile(&ioStream, true, TagLib::RIFF::WAV::Properties::Average);
        if (wavFile.isValid()) {
            if (TagLib::Tag* t = wavFile.tag()) {
                meta.title = t->title().to8Bit(true);
                meta.artist = t->artist().to8Bit(true);
                meta.album = t->album().to8Bit(true);
                meta.trackNumber = static_cast<int32_t>(t->track());
                meta.year = t->year() > 0 ? std::to_string(t->year()) : "";
                meta.genre = t->genre().to8Bit(true);
                meta.comment = t->comment().to8Bit(true);
            }
            if (TagLib::RIFF::Info::Tag* infoTag = wavFile.InfoTag()) {
                if (meta.title.empty()) meta.title = infoTag->title().to8Bit(true);
                if (meta.artist.empty()) meta.artist = infoTag->artist().to8Bit(true);
                if (meta.album.empty()) meta.album = infoTag->album().to8Bit(true);
                if (meta.trackNumber == 0) meta.trackNumber = static_cast<int32_t>(infoTag->track());
                if (meta.year.empty() && infoTag->year() > 0) meta.year = std::to_string(infoTag->year());
                if (meta.genre.empty()) meta.genre = infoTag->genre().to8Bit(true);
                if (meta.comment.empty()) meta.comment = infoTag->comment().to8Bit(true);
            }
        }
        WavAiffReader infoReader;
        if (infoReader.open(fd)) {
            const PcmStreamInfo& info = infoReader.info();
            if (meta.title.empty()) meta.title = info.title;
            if (meta.artist.empty()) meta.artist = info.artist;
            if (meta.album.empty()) meta.album = info.album;
            if (meta.year.empty()) meta.year = info.year;
            if (meta.genre.empty()) meta.genre = info.genre;
            if (meta.comment.empty()) meta.comment = info.comment;
            if (meta.trackNumber == 0) meta.trackNumber = info.trackNumber;
        }
        return meta;
    }

    if (kind == AudioContainerType::AIFF) {
        TrackMetadataNative meta;
        FdIOStream ioStream(fd, true);
        TagLib::RIFF::AIFF::File aiffFile(&ioStream, true, TagLib::RIFF::AIFF::Properties::Average);
        if (aiffFile.isValid() && aiffFile.tag()) {
            TagLib::Tag* t = aiffFile.tag();
            meta.title = t->title().to8Bit(true);
            meta.artist = t->artist().to8Bit(true);
            meta.album = t->album().to8Bit(true);
            meta.trackNumber = static_cast<int32_t>(t->track());
            meta.year = t->year() > 0 ? std::to_string(t->year()) : "";
            meta.genre = t->genre().to8Bit(true);
            meta.comment = t->comment().to8Bit(true);
        }
        WavAiffReader infoReader;
        if (infoReader.open(fd)) {
            const PcmStreamInfo& info = infoReader.info();
            if (meta.title.empty()) meta.title = info.title;
            if (meta.artist.empty()) meta.artist = info.artist;
            if (meta.comment.empty()) meta.comment = info.comment;
        }
        return meta;
    }

    if (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY) {
        TrackMetadataNative meta;
        FdIOStream ioStream(fd, true);
        TagLib::MP4::File mp4File(&ioStream, true, TagLib::MP4::Properties::Average);
        if (!mp4File.isValid()) {
            return std::nullopt;
        }
        if (TagLib::MP4::Tag* t = mp4File.tag()) {
            meta.title = t->title().to8Bit(true);
            meta.artist = t->artist().to8Bit(true);
            meta.album = t->album().to8Bit(true);
            meta.trackNumber = static_cast<int32_t>(t->track());
            meta.year = t->year() > 0 ? std::to_string(t->year()) : "";
            meta.genre = t->genre().to8Bit(true);
            meta.comment = t->comment().to8Bit(true);

            auto itemStr = [t](const char* key) -> std::string {
                if (!t->contains(key)) return "";
                const TagLib::StringList sl = t->item(key).toStringList();
                return sl.isEmpty() ? "" : sl.front().to8Bit(true);
            };
            const std::string aArt = itemStr("aART");
            if (!aArt.empty()) meta.albumArtist = aArt;

            if (t->contains("trkn")) {
                const auto pair = t->item("trkn").toIntPair();
                if (pair.first > 0) meta.trackNumber = pair.first;
                if (pair.second > 0) meta.totalTracks = pair.second;
            }
            if (t->contains("disk")) {
                const auto pair = t->item("disk").toIntPair();
                if (pair.first > 0) meta.discNumber = pair.first;
            }
            const std::string dayStr = itemStr("\251day");
            if (!dayStr.empty()) meta.year = dayStr;
            const std::string lyrStr = itemStr("\251lyr");
            if (!lyrStr.empty()) meta.lrcLyrics = lyrStr;
        }
        return meta;
    }

    FdIOStream ioStream(fd, true);
    TagLib::FLAC::File flacFile(&ioStream, TagLib::ID3v2::FrameFactory::instance(), false);
    if (!flacFile.isValid()) {
        return std::nullopt;
    }

    TrackMetadataNative meta;
    TagLib::Ogg::XiphComment* xiph = flacFile.xiphComment(false);
    if (xiph) {
        const auto& map = xiph->fieldListMap();
        meta.title = getVorbisFirst(map, "TITLE");
        meta.artist = getVorbisFirst(map, "ARTIST");
        meta.album = getVorbisFirst(map, "ALBUM");
        meta.albumArtist = getVorbisFirstAny(map, {"ALBUMARTIST", "ALBUM ARTIST"});

        std::string trkStr = getVorbisFirst(map, "TRACKNUMBER");
        auto slashPos = trkStr.find('/');
        if (slashPos != std::string::npos) {
            meta.trackNumber = parseIntSafe(trkStr.substr(0, slashPos), 0);
            meta.totalTracks = parseIntSafe(trkStr.substr(slashPos + 1), 0);
        } else {
            meta.trackNumber = parseIntSafe(trkStr, 0);
            meta.totalTracks = parseIntSafe(
                getVorbisFirstAny(map, {"TRACKTOTAL", "TOTALTRACKS"}), 0);
        }

        std::string discStr = getVorbisFirst(map, "DISCNUMBER");
        auto discSlash = discStr.find('/');
        meta.discNumber = parseIntSafe(
            discSlash != std::string::npos ? discStr.substr(0, discSlash) : discStr, 1);

        meta.year = getVorbisFirstAny(map, {"DATE", "YEAR"});
        meta.genre = getVorbisFirst(map, "GENRE");
        meta.catalogNumber = getVorbisFirstAny(map, {"CATALOGNUMBER", "CATALOG"});
        meta.label = getVorbisFirstAny(map, {"LABEL", "ORGANIZATION", "PUBLISHER"});
        meta.country = getVorbisFirstAny(map, {"RELEASECOUNTRY", "COUNTRY"});
        meta.musicBrainzReleaseId = getVorbisFirst(map, "MUSICBRAINZ_ALBUMID");
        meta.acoustId = getVorbisFirst(map, "ACOUSTID_ID");
        meta.lrcLyrics = getVorbisFirstAny(map, {"LYRICS", "UNSYNCEDLYRICS"});
        meta.coverArtUrl = getVorbisFirstAny(map, {"COVERARTURL", "ARTWORKURL"});
        meta.comment = getVorbisFirstAny(map, {"COMMENT", "DESCRIPTION"});
    } else if (flacFile.tag()) {
        TagLib::Tag* t = flacFile.tag();
        meta.title = t->title().to8Bit(true);
        meta.artist = t->artist().to8Bit(true);
        meta.album = t->album().to8Bit(true);
        meta.trackNumber = static_cast<int32_t>(t->track());
        meta.year = t->year() > 0 ? std::to_string(t->year()) : "";
        meta.genre = t->genre().to8Bit(true);
        meta.comment = t->comment().to8Bit(true);
    }

    return meta;
}

bool FlacMetadataTagEngine::writeFlacTagsFd(
    int fd, const TrackMetadataNative& metadata, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    if (fd < 0) return false;

    const AudioContainerType kind = detectAudioContainerFd(fd);
    if (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY) {
        FdIOStream ioStream(fd, false);
        TagLib::MP4::File mp4File(&ioStream, false);
        if (!mp4File.isValid()) return false;
        TagLib::MP4::Tag* t = mp4File.tag();
        if (!t) return false;
        t->setTitle(TagLib::String(metadata.title, TagLib::String::UTF8));
        t->setArtist(TagLib::String(metadata.artist, TagLib::String::UTF8));
        t->setAlbum(TagLib::String(metadata.album, TagLib::String::UTF8));
        t->setGenre(TagLib::String(metadata.genre, TagLib::String::UTF8));
        t->setComment(TagLib::String(metadata.comment, TagLib::String::UTF8));
        if (!metadata.albumArtist.empty()) {
            t->setItem("aART", TagLib::StringList(TagLib::String(metadata.albumArtist, TagLib::String::UTF8)));
        } else {
            t->removeItem("aART");
        }
        if (metadata.trackNumber > 0) {
            t->setItem("trkn", TagLib::MP4::Item(metadata.trackNumber, std::max(0, metadata.totalTracks)));
        }
        if (metadata.discNumber > 0) {
            t->setItem("disk", TagLib::MP4::Item(metadata.discNumber, 0));
        }
        if (!metadata.year.empty()) {
            t->setItem("\251day", TagLib::StringList(TagLib::String(metadata.year, TagLib::String::UTF8)));
        } else {
            t->removeItem("\251day");
        }
        if (!metadata.lrcLyrics.empty()) {
            t->setItem("\251lyr", TagLib::StringList(TagLib::String(metadata.lrcLyrics, TagLib::String::UTF8)));
        }
        if (!mp4File.save()) return false;
        ::fsync(fd);
        return true;
    }
    if (kind == AudioContainerType::WAV || kind == AudioContainerType::AIFF) {
        FdIOStream ioStream(fd, false);
        auto applyCommonTag = [&metadata](TagLib::Tag* t) {
            if (!t) return;
            t->setTitle(TagLib::String(metadata.title, TagLib::String::UTF8));
            t->setArtist(TagLib::String(metadata.artist, TagLib::String::UTF8));
            t->setAlbum(TagLib::String(metadata.album, TagLib::String::UTF8));
            if (metadata.trackNumber > 0) t->setTrack(static_cast<unsigned int>(metadata.trackNumber));
            if (!metadata.year.empty()) {
                t->setYear(static_cast<unsigned int>(std::max(0, parseIntSafe(metadata.year, 0))));
            }
            t->setGenre(TagLib::String(metadata.genre, TagLib::String::UTF8));
            t->setComment(TagLib::String(metadata.comment, TagLib::String::UTF8));
        };
        if (kind == AudioContainerType::WAV) {
            TagLib::RIFF::WAV::File wavFile(&ioStream, false);
            if (!wavFile.isValid()) return false;
            applyCommonTag(wavFile.ID3v2Tag());
            applyCommonTag(wavFile.InfoTag());
            if (!wavFile.save()) return false;
        } else {
            TagLib::RIFF::AIFF::File aiffFile(&ioStream, false);
            if (!aiffFile.isValid()) return false;
            applyCommonTag(aiffFile.tag());
            if (!aiffFile.save()) return false;
        }
        ::fsync(fd);
        return true;
    }

    FdIOStream ioStream(fd, false);
    TagLib::FLAC::File flacFile(&ioStream, TagLib::ID3v2::FrameFactory::instance(), false);
    if (!flacFile.isValid()) {
        return false;
    }

    TagLib::Ogg::XiphComment* xiph = flacFile.xiphComment(true);
    if (!xiph) return false;

    setOrRemoveVorbis(xiph, "TITLE", metadata.title);
    setOrRemoveVorbis(xiph, "ARTIST", metadata.artist);
    setOrRemoveVorbis(xiph, "ALBUM", metadata.album);
    setOrRemoveVorbis(xiph, "ALBUMARTIST", metadata.albumArtist);
    setOrRemoveVorbis(
        xiph, "TRACKNUMBER",
        metadata.trackNumber > 0 ? std::to_string(metadata.trackNumber) : "");
    setOrRemoveVorbis(
        xiph, "TRACKTOTAL",
        metadata.totalTracks > 0 ? std::to_string(metadata.totalTracks) : "");
    setOrRemoveVorbis(
        xiph, "DISCNUMBER",
        metadata.discNumber > 0 ? std::to_string(metadata.discNumber) : "");
    setOrRemoveVorbis(xiph, "DATE", metadata.year);
    setOrRemoveVorbis(xiph, "GENRE", metadata.genre);
    setOrRemoveVorbis(xiph, "CATALOGNUMBER", metadata.catalogNumber);
    setOrRemoveVorbis(xiph, "LABEL", metadata.label);
    setOrRemoveVorbis(xiph, "RELEASECOUNTRY", metadata.country);
    setOrRemoveVorbis(xiph, "MUSICBRAINZ_ALBUMID", metadata.musicBrainzReleaseId);
    setOrRemoveVorbis(xiph, "ACOUSTID_ID", metadata.acoustId);
    setOrRemoveVorbis(xiph, "LYRICS", metadata.lrcLyrics);
    setOrRemoveVorbis(xiph, "COVERARTURL", metadata.coverArtUrl);
    setOrRemoveVorbis(xiph, "COMMENT", metadata.comment);

    if (!flacFile.save()) {
        return false;
    }
    ::fsync(fd);
    return true;
}

bool FlacMetadataTagEngine::splitFlacTrackFd(
    int srcFd,
    int dstFd,
    int64_t startSample,
    int64_t endSample,
    const TrackMetadataNative& metadata,
    bool closeFds) {
    UniqueFd srcOwner(closeFds ? srcFd : -1);
    UniqueFd dstOwner(closeFds ? dstFd : -1);
    if (srcFd < 0 || dstFd < 0) return false;

    if (::ftruncate(dstFd, 0) != 0) {
        // Ignore ESPIPE if non-regular, otherwise log
    }

    struct SplitCtx {
        BufferedFdStream inStream;
        int dstFd = -1;
        off_t dstWriteOffset = 0;
        FLAC__StreamEncoder* encoder = nullptr;

        uint32_t sampleRate = 0;
        uint32_t channels = 0;
        uint32_t bitsPerSample = 0;
        uint64_t totalSamples = 0;
        bool hasStreaminfo = false;

        uint64_t startSample = 0;
        uint64_t endSample = 0;
        uint64_t currentSample = 0;
        uint64_t encodedSamples = 0;
        bool encoderError = false;
        bool finished = false;
    };

    auto ctx = std::make_unique<SplitCtx>();
    ctx->inStream.attach(srcFd);
    ctx->dstFd = dstFd;

    auto decMetaCb = [](const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
        auto* c = static_cast<SplitCtx*>(data);
        if (meta->type == FLAC__METADATA_TYPE_STREAMINFO && !c->hasStreaminfo) {
            c->hasStreaminfo = true;
            c->sampleRate = meta->data.stream_info.sample_rate;
            c->channels = meta->data.stream_info.channels;
            c->bitsPerSample = meta->data.stream_info.bits_per_sample;
            c->totalSamples = meta->data.stream_info.total_samples;
        }
    };

    auto decErrCb = [](const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void* data) {
        auto* c = static_cast<SplitCtx*>(data);
        c->encoderError = true;
    };

    auto decWriteCb = [](const FLAC__StreamDecoder*, const FLAC__Frame* frame,
                         const FLAC__int32* const buffer[], void* data) -> FLAC__StreamDecoderWriteStatus {
        auto* c = static_cast<SplitCtx*>(data);
        if (c->encoderError) return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;

        const uint64_t frameStart = frame->header.number_type == FLAC__FRAME_NUMBER_TYPE_SAMPLE_NUMBER
            ? frame->header.number.sample_number
            : c->currentSample;
        const uint32_t blockSize = frame->header.blocksize;
        const uint64_t frameEnd = frameStart + blockSize;
        c->currentSample = frameEnd;

        if (frameEnd <= c->startSample) {
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        }
        if (frameStart >= c->endSample) {
            c->finished = true;
            return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
        }

        const uint32_t sliceBegin = static_cast<uint32_t>(
            std::max(frameStart, c->startSample) - frameStart);
        const uint32_t sliceEnd = static_cast<uint32_t>(
            std::min(frameEnd, c->endSample) - frameStart);
        const uint32_t sliceLen = sliceEnd - sliceBegin;

        if (sliceLen > 0) {
            std::array<const FLAC__int32*, FLAC__MAX_CHANNELS> chPtrs{};
            for (uint32_t ch = 0; ch < c->channels && ch < FLAC__MAX_CHANNELS; ++ch) {
                chPtrs[ch] = buffer[ch] + sliceBegin;
            }
            if (!FLAC__stream_encoder_process(c->encoder, chPtrs.data(), sliceLen)) {
                c->encoderError = true;
                return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
            }
            c->encodedSamples += sliceLen;
        }

        if (frameEnd >= c->endSample) {
            c->finished = true;
        }
        return FLAC__STREAM_DECODER_WRITE_STATUS_CONTINUE;
    };

    FLAC__StreamDecoder* dec = FLAC__stream_decoder_new();
    if (!dec) return false;
    FLAC__stream_decoder_set_metadata_respond(dec, FLAC__METADATA_TYPE_STREAMINFO);

    if (FLAC__stream_decoder_init_stream(
            dec,
            BufferedFdStream::readCb,
            BufferedFdStream::seekCb,
            BufferedFdStream::tellCb,
            BufferedFdStream::lengthCb,
            BufferedFdStream::eofCb,
            decWriteCb,
            decMetaCb,
            decErrCb,
            ctx.get()) != FLAC__STREAM_DECODER_INIT_STATUS_OK) {
        FLAC__stream_decoder_delete(dec);
        return false;
    }

    if (!FLAC__stream_decoder_process_until_end_of_metadata(dec) || !ctx->hasStreaminfo ||
        ctx->sampleRate == 0 || ctx->channels == 0 || ctx->bitsPerSample == 0) {
        FLAC__stream_decoder_finish(dec);
        FLAC__stream_decoder_delete(dec);
        return false;
    }

    const uint64_t clampedStart = static_cast<uint64_t>(std::max<int64_t>(0, startSample));
    uint64_t effectiveEnd = (endSample > 0)
        ? static_cast<uint64_t>(endSample)
        : (ctx->totalSamples > 0 ? ctx->totalSamples : UINT64_MAX);
    if (ctx->totalSamples > 0 && effectiveEnd > ctx->totalSamples) {
        effectiveEnd = ctx->totalSamples;
    }
    if (clampedStart >= effectiveEnd) {
        FLAC__stream_decoder_finish(dec);
        FLAC__stream_decoder_delete(dec);
        return false;
    }

    ctx->startSample = clampedStart;
    ctx->endSample = effectiveEnd;

    FLAC__StreamEncoder* enc = FLAC__stream_encoder_new();
    if (!enc) {
        FLAC__stream_decoder_finish(dec);
        FLAC__stream_decoder_delete(dec);
        return false;
    }
    ctx->encoder = enc;

    FLAC__stream_encoder_set_channels(enc, ctx->channels);
    FLAC__stream_encoder_set_bits_per_sample(enc, ctx->bitsPerSample);
    FLAC__stream_encoder_set_sample_rate(enc, ctx->sampleRate);
    FLAC__stream_encoder_set_compression_level(enc, 5);
    FLAC__stream_encoder_set_verify(enc, true);
    if (effectiveEnd != UINT64_MAX) {
        FLAC__stream_encoder_set_total_samples_estimate(enc, effectiveEnd - clampedStart);
    }

    FLAC__StreamMetadata* vc = FLAC__metadata_object_new(FLAC__METADATA_TYPE_VORBIS_COMMENT);
    FLAC__StreamMetadata* pad = FLAC__metadata_object_new(FLAC__METADATA_TYPE_PADDING);
    std::array<FLAC__StreamMetadata*, 2> metaBlocks{};
    unsigned numMetaBlocks = 0;

    if (vc) {
        appendFlacVorbisComment(vc, "TITLE", metadata.title);
        appendFlacVorbisComment(vc, "ARTIST", metadata.artist);
        appendFlacVorbisComment(vc, "ALBUM", metadata.album);
        appendFlacVorbisComment(vc, "ALBUMARTIST", metadata.albumArtist);
        if (metadata.trackNumber > 0) {
            appendFlacVorbisComment(vc, "TRACKNUMBER", std::to_string(metadata.trackNumber));
        }
        if (metadata.totalTracks > 0) {
            appendFlacVorbisComment(vc, "TRACKTOTAL", std::to_string(metadata.totalTracks));
        }
        if (metadata.discNumber > 0) {
            appendFlacVorbisComment(vc, "DISCNUMBER", std::to_string(metadata.discNumber));
        }
        appendFlacVorbisComment(vc, "DATE", metadata.year);
        appendFlacVorbisComment(vc, "GENRE", metadata.genre);
        appendFlacVorbisComment(vc, "CATALOGNUMBER", metadata.catalogNumber);
        appendFlacVorbisComment(vc, "LABEL", metadata.label);
        appendFlacVorbisComment(vc, "RELEASECOUNTRY", metadata.country);
        appendFlacVorbisComment(vc, "MUSICBRAINZ_ALBUMID", metadata.musicBrainzReleaseId);
        appendFlacVorbisComment(vc, "ACOUSTID_ID", metadata.acoustId);
        appendFlacVorbisComment(vc, "LYRICS", metadata.lrcLyrics);
        appendFlacVorbisComment(vc, "COVERARTURL", metadata.coverArtUrl);
        appendFlacVorbisComment(vc, "COMMENT", metadata.comment);
        metaBlocks[numMetaBlocks++] = vc;
    }
    if (pad) {
        pad->length = 4096;
        metaBlocks[numMetaBlocks++] = pad;
    }
    if (numMetaBlocks > 0) {
        FLAC__stream_encoder_set_metadata(enc, metaBlocks.data(), numMetaBlocks);
    }

    auto encWriteCb = [](const FLAC__StreamEncoder*, const FLAC__byte buffer[], size_t bytes,
                         unsigned, unsigned, void* data) -> FLAC__StreamEncoderWriteStatus {
        auto* c = static_cast<SplitCtx*>(data);
        ssize_t w = safePwrite(c->dstFd, buffer, bytes, c->dstWriteOffset);
        if (w < 0 || static_cast<size_t>(w) != bytes) {
            return FLAC__STREAM_ENCODER_WRITE_STATUS_FATAL_ERROR;
        }
        c->dstWriteOffset += static_cast<off_t>(bytes);
        return FLAC__STREAM_ENCODER_WRITE_STATUS_OK;
    };

    auto encSeekCb = [](const FLAC__StreamEncoder*, FLAC__uint64 absoluteOffset,
                        void* data) -> FLAC__StreamEncoderSeekStatus {
        auto* c = static_cast<SplitCtx*>(data);
        c->dstWriteOffset = static_cast<off_t>(absoluteOffset);
        return FLAC__STREAM_ENCODER_SEEK_STATUS_OK;
    };

    auto encTellCb = [](const FLAC__StreamEncoder*, FLAC__uint64* absoluteOffset,
                        void* data) -> FLAC__StreamEncoderTellStatus {
        auto* c = static_cast<SplitCtx*>(data);
        *absoluteOffset = static_cast<FLAC__uint64>(c->dstWriteOffset);
        return FLAC__STREAM_ENCODER_TELL_STATUS_OK;
    };

    const bool encInitOk = FLAC__stream_encoder_init_stream(
        enc, encWriteCb, encSeekCb, encTellCb, nullptr, ctx.get()) == FLAC__STREAM_ENCODER_INIT_STATUS_OK;

    bool success = false;
    if (encInitOk) {
        if (clampedStart > 0) {
            ctx->currentSample = clampedStart;
            if (!FLAC__stream_decoder_seek_absolute(dec, clampedStart)) {
                // Fallback: seek resets to 0 or decode sequentially if seek unsupported
                ctx->currentSample = 0;
                FLAC__stream_decoder_reset(dec);
                FLAC__stream_decoder_process_until_end_of_metadata(dec);
            }
        }

        while (!ctx->finished && !ctx->encoderError) {
            if (!FLAC__stream_decoder_process_single(dec)) {
                break;
            }
            FLAC__StreamDecoderState st = FLAC__stream_decoder_get_state(dec);
            if (st == FLAC__STREAM_DECODER_END_OF_STREAM ||
                st == FLAC__STREAM_DECODER_ABORTED) {
                break;
            }
        }

        if (!ctx->encoderError && ctx->encodedSamples > 0) {
            success = FLAC__stream_encoder_finish(enc) != 0;
        } else {
            FLAC__stream_encoder_finish(enc);
        }
    }

    if (vc) FLAC__metadata_object_delete(vc);
    if (pad) FLAC__metadata_object_delete(pad);
    FLAC__stream_encoder_delete(enc);
    FLAC__stream_decoder_finish(dec);
    FLAC__stream_decoder_delete(dec);

    if (success) {
        ::fsync(dstFd);
    }
    return success;
}

std::optional<std::vector<uint8_t>> FlacMetadataTagEngine::extractFlacArtworkFd(
    int fd, bool closeFd) {
    UniqueFd fdOwner(closeFd ? fd : -1);
    if (fd < 0) return std::nullopt;

    auto extractFromId3v2 = [](TagLib::ID3v2::Tag* tag) -> std::optional<std::vector<uint8_t>> {
        if (!tag) return std::nullopt;
        const auto& frames = tag->frameListMap()["APIC"];
        if (frames.isEmpty()) return std::nullopt;
        const TagLib::ID3v2::AttachedPictureFrame* chosen = nullptr;
        for (auto it = frames.begin(); it != frames.end(); ++it) {
            const auto* pic = dynamic_cast<const TagLib::ID3v2::AttachedPictureFrame*>(*it);
            if (!pic || pic->picture().isEmpty()) continue;
            if (pic->type() == TagLib::ID3v2::AttachedPictureFrame::FrontCover) {
                chosen = pic;
                break;
            }
            if (!chosen) chosen = pic;
        }
        if (!chosen || chosen->picture().isEmpty()) return std::nullopt;
        const auto& bv = chosen->picture();
        std::vector<uint8_t> bytes(bv.size());
        std::memcpy(bytes.data(), bv.data(), bv.size());
        return bytes;
    };

    const AudioContainerType kind = detectAudioContainerFd(fd);
    if (kind == AudioContainerType::WAV) {
        FdIOStream ioStream(fd, true);
        TagLib::RIFF::WAV::File wavFile(&ioStream, false);
        if (wavFile.isValid()) {
            auto art = extractFromId3v2(wavFile.ID3v2Tag());
            if (art.has_value()) return art;
        }
        return std::nullopt;
    }
    if (kind == AudioContainerType::AIFF) {
        FdIOStream ioStream(fd, true);
        TagLib::RIFF::AIFF::File aiffFile(&ioStream, false);
        if (aiffFile.isValid()) {
            auto art = extractFromId3v2(aiffFile.tag());
            if (art.has_value()) return art;
        }
        return std::nullopt;
    }
    if (kind == AudioContainerType::ALAC || kind == AudioContainerType::MP4_LOSSY) {
        FdIOStream ioStream(fd, true);
        TagLib::MP4::File mp4File(&ioStream, false);
        if (mp4File.isValid() && mp4File.tag() && mp4File.tag()->contains("covr")) {
            const TagLib::MP4::CoverArtList covers = mp4File.tag()->item("covr").toCoverArtList();
            for (auto it = covers.begin(); it != covers.end(); ++it) {
                const TagLib::ByteVector& bv = it->data();
                if (!bv.isEmpty()) {
                    std::vector<uint8_t> bytes(bv.size());
                    std::memcpy(bytes.data(), bv.data(), bv.size());
                    return bytes;
                }
            }
        }
        return std::nullopt;
    }

    // Primary: TagLib pictureList() via custom POSIX FdIOStream (handles zero-copy SAF fds)
    {
        FdIOStream ioStream(fd, true);
        TagLib::FLAC::File flacFile(&ioStream, TagLib::ID3v2::FrameFactory::instance(), false);
        if (flacFile.isValid()) {
            const auto& pics = flacFile.pictureList();
            if (!pics.isEmpty()) {
                const TagLib::FLAC::Picture* chosen = nullptr;
                for (auto it = pics.begin(); it != pics.end(); ++it) {
                    const auto* pic = *it;
                    if (!pic || pic->data().isEmpty()) continue;
                    if (pic->type() == TagLib::FLAC::Picture::FrontCover) {
                        chosen = pic;
                        break;
                    }
                    if (!chosen) chosen = pic;
                }
                if (chosen && !chosen->data().isEmpty()) {
                    const auto& bv = chosen->data();
                    std::vector<uint8_t> bytes(bv.size());
                    std::memcpy(bytes.data(), bv.data(), bv.size());
                    return bytes;
                }
            }
        }
    }

    // Fallback: libFLAC stream decoder metadata callback for FLAC__METADATA_TYPE_PICTURE
    struct PicCtx {
        BufferedFdStream stream;
        std::vector<uint8_t> bestBytes;
        bool foundFrontCover = false;
    } pctx;
    pctx.stream.attach(fd);

    auto metaCb = [](const FLAC__StreamDecoder*, const FLAC__StreamMetadata* meta, void* data) {
        auto* c = static_cast<PicCtx*>(data);
        if (meta->type != FLAC__METADATA_TYPE_PICTURE) return;
        const auto& pic = meta->data.picture;
        if (!pic.data || pic.data_length == 0 || pic.data_length > 24u * 1024u * 1024u) return;
        const bool isFront = (pic.type == FLAC__STREAM_METADATA_PICTURE_TYPE_FRONT_COVER);
        if (c->bestBytes.empty() || (isFront && !c->foundFrontCover)) {
            c->bestBytes.assign(pic.data, pic.data + pic.data_length);
            c->foundFrontCover = isFront;
        }
    };
    auto writeCb = [](const FLAC__StreamDecoder*, const FLAC__Frame*,
                      const FLAC__int32* const[], void*) {
        return FLAC__STREAM_DECODER_WRITE_STATUS_ABORT;
    };
    auto errCb = [](const FLAC__StreamDecoder*, FLAC__StreamDecoderErrorStatus, void*) {};

    FLAC__StreamDecoder* dec = FLAC__stream_decoder_new();
    if (dec) {
        FLAC__stream_decoder_set_metadata_respond(dec, FLAC__METADATA_TYPE_PICTURE);
        if (FLAC__stream_decoder_init_stream(
                dec,
                BufferedFdStream::readCb,
                BufferedFdStream::seekCb,
                BufferedFdStream::tellCb,
                BufferedFdStream::lengthCb,
                BufferedFdStream::eofCb,
                writeCb,
                metaCb,
                errCb,
                &pctx) == FLAC__STREAM_DECODER_INIT_STATUS_OK) {
            FLAC__stream_decoder_process_until_end_of_metadata(dec);
        }
        FLAC__stream_decoder_finish(dec);
        FLAC__stream_decoder_delete(dec);
    }

    if (pctx.bestBytes.empty()) {
        return std::nullopt;
    }
    return pctx.bestBytes;
}

} // namespace flacsentinel
