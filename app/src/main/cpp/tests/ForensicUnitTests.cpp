#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <memory>
#include <random>
#include <string>
#include <sys/syscall.h>
#include <thread>
#include <unistd.h>
#include <vector>

#include <FLAC/metadata.h>
#include <FLAC/stream_encoder.h>
#include <flacfile.h>
#include <flacpicture.h>
#include <id3v2framefactory.h>
#include <tiostream.h>

#include "BitPerfectPlayerEngine.h"
#include "CommonUtils.h"
#include "FlacAuditorEngine.h"
#include "FlacMetadataTagEngine.h"
#include "WavDecoder.h"

using namespace flacsentinel;

namespace {

constexpr double kPi = 3.14159265358979323846;

int createInMemoryFd(const char* name) {
#ifdef __NR_memfd_create
    int mfd = static_cast<int>(::syscall(__NR_memfd_create, name, 0));
    if (mfd >= 0) return mfd;
#endif
    char tmpl[] = "/data/local/tmp/flac_test_XXXXXX";
    int tfd = ::mkstemp(tmpl);
    if (tfd >= 0) {
        ::unlink(tmpl);
        return tfd;
    }
    char fallback[] = "/tmp/flac_test_XXXXXX";
    tfd = ::mkstemp(fallback);
    if (tfd >= 0) {
        ::unlink(fallback);
    }
    return tfd;
}

/**
 * Generates dense harmonic sum from fMinHz to fMaxHz (deterministic phase) so spectral
 * energy is smooth, broadband, and cleanly bounded below fMaxHz.
 */
std::vector<int32_t> generateMultitonePcm(
    int sampleRate,
    int channels,
    int bitsPerSample,
    double durationSec,
    double fMinHz,
    double fMaxHz,
    double ampScale = 0.12) {
    const size_t numFrames = static_cast<size_t>(std::lround(sampleRate * durationSec));
    std::vector<int32_t> interleaved(numFrames * static_cast<size_t>(channels), 0);

    std::vector<double> freqs;
    for (double f = fMinHz; f <= fMaxHz; f += 175.0) {
        if (f < sampleRate * 0.495) {
            freqs.push_back(f);
        }
    }
    if (freqs.empty()) freqs.push_back(1000.0);

    std::vector<double> mono(numFrames, 0.0);
    double maxAbs = 0.0;
    for (size_t i = 0; i < numFrames; ++i) {
        const double t = static_cast<double>(i) / static_cast<double>(sampleRate);
        double val = 0.0;
        for (size_t k = 0; k < freqs.size(); ++k) {
            const double phase = static_cast<double>(k) * 1.61803398875;
            val += std::sin(2.0 * kPi * freqs[k] * t + phase);
        }
        mono[i] = val;
        maxAbs = std::max(maxAbs, std::fabs(val));
    }

    const double targetPeak = std::clamp(ampScale * 4.0, 0.25, 0.75);
    const double norm = (maxAbs > 1e-9) ? (targetPeak / maxAbs) : 0.0;
    const double fullScale = static_cast<double>((1ULL << (bitsPerSample - 1)) - 1ULL);

    for (size_t i = 0; i < numFrames; ++i) {
        const int32_t sampleInt = static_cast<int32_t>(std::lround(mono[i] * norm * fullScale));
        for (int ch = 0; ch < channels; ++ch) {
            interleaved[i * static_cast<size_t>(channels) + static_cast<size_t>(ch)] = sampleInt;
        }
    }
    return interleaved;
}

UniqueFd encodeFlacToFd(
    const char* name,
    const std::vector<int32_t>& interleaved,
    int sampleRate,
    int channels,
    int bitsPerSample) {
    UniqueFd fd(createInMemoryFd(name));
    if (!fd.valid()) return {};

    struct EncState {
        int fd = -1;
        off_t offset = 0;
    } state{fd.get(), 0};

    auto writeCb = [](const FLAC__StreamEncoder*, const FLAC__byte buf[], size_t bytes,
                      unsigned, unsigned, void* data) -> FLAC__StreamEncoderWriteStatus {
        auto* s = static_cast<EncState*>(data);
        ssize_t w = safePwrite(s->fd, buf, bytes, s->offset);
        if (w < 0 || static_cast<size_t>(w) != bytes) {
            return FLAC__STREAM_ENCODER_WRITE_STATUS_FATAL_ERROR;
        }
        s->offset += static_cast<off_t>(bytes);
        return FLAC__STREAM_ENCODER_WRITE_STATUS_OK;
    };

    auto seekCb = [](const FLAC__StreamEncoder*, FLAC__uint64 absOff,
                     void* data) -> FLAC__StreamEncoderSeekStatus {
        auto* s = static_cast<EncState*>(data);
        s->offset = static_cast<off_t>(absOff);
        return FLAC__STREAM_ENCODER_SEEK_STATUS_OK;
    };

    auto tellCb = [](const FLAC__StreamEncoder*, FLAC__uint64* absOff,
                     void* data) -> FLAC__StreamEncoderTellStatus {
        auto* s = static_cast<EncState*>(data);
        *absOff = static_cast<FLAC__uint64>(s->offset);
        return FLAC__STREAM_ENCODER_TELL_STATUS_OK;
    };

    FLAC__StreamEncoder* enc = FLAC__stream_encoder_new();
    if (!enc) return {};

    const uint64_t totalFrames = interleaved.size() / static_cast<size_t>(channels);
    FLAC__stream_encoder_set_channels(enc, static_cast<unsigned>(channels));
    FLAC__stream_encoder_set_bits_per_sample(enc, static_cast<unsigned>(bitsPerSample));
    FLAC__stream_encoder_set_sample_rate(enc, static_cast<unsigned>(sampleRate));
    FLAC__stream_encoder_set_compression_level(enc, 5);
    FLAC__stream_encoder_set_verify(enc, true);
    FLAC__stream_encoder_set_total_samples_estimate(enc, totalFrames);

    bool ok = FLAC__stream_encoder_init_stream(
        enc, writeCb, seekCb, tellCb, nullptr, &state) == FLAC__STREAM_ENCODER_INIT_STATUS_OK;

    if (ok) {
        ok = FLAC__stream_encoder_process_interleaved(
                 enc, interleaved.data(), static_cast<unsigned>(totalFrames)) != 0;
        if (ok) {
            ok = FLAC__stream_encoder_finish(enc) != 0;
        } else {
            FLAC__stream_encoder_finish(enc);
        }
    }

    FLAC__stream_encoder_delete(enc);
    if (!ok) return {};
    ::lseek(fd.get(), 0, SEEK_SET);
    return fd;
}

#define ASSERT_TRUE(cond, msg)                                                           \
    do {                                                                                 \
        if (!(cond)) {                                                                   \
            std::printf("  [FAIL] %s (line %d): %s\n", __func__, __LINE__, (msg));       \
            return false;                                                                \
        }                                                                                \
    } while (0)

bool testMd5Rfc1321() {
    uint8_t d1[16]{};
    Md5Hasher h1;
    h1.finalize(d1);
    ASSERT_TRUE(Md5Hasher::toHex(d1) == "d41d8cd98f00b204e9800998ecf8427e", "Empty MD5 mismatch");

    uint8_t d2[16]{};
    Md5Hasher h2;
    const char* abc = "abc";
    h2.update(reinterpret_cast<const uint8_t*>(abc), 3);
    h2.finalize(d2);
    ASSERT_TRUE(Md5Hasher::toHex(d2) == "900150983cd24fb0d6963f7d28e17f72", "'abc' MD5 mismatch");
    std::printf("[PASS] testMd5Rfc1321\n");
    return true;
}

bool testLossyTranscode16kLowpass44100() {
    auto pcm = generateMultitonePcm(44100, 2, 16, 2.5, 300.0, 15800.0);
    UniqueFd fd = encodeFlacToFd("lossy_16k", pcm, 44100, 2, 16);
    ASSERT_TRUE(fd.valid(), "Failed to create synthetic 16kHz low-pass FLAC");

    AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd.get(), false);
    std::printf("  [16k Transcode] rollOff=%.1f Hz, md5Match=%d, lufs=%.2f, tp=%.2f dBTP, DR=%d, verdict=%d\n",
                res.rollOffHz, res.md5Match ? 1 : 0, res.integratedLufs, res.truePeakDbtp,
                res.drScore, static_cast<int>(res.verdict));

    ASSERT_TRUE(res.md5Match, "Expected exact STREAMINFO MD5 match");
    ASSERT_TRUE(res.crcErrorCount == 0, "Expected zero CRC errors");
    ASSERT_TRUE(res.rollOffHz >= 14500.0f && res.rollOffHz <= 17000.0f, "Expected ~16 kHz roll-off");
    ASSERT_TRUE(res.verdict == AuditVerdictNative::LOSSY_TRANSCODE_SUSPECT,
                "Expected LOSSY_TRANSCODE_SUSPECT");
    std::printf("[PASS] testLossyTranscode16kLowpass44100\n");
    return true;
}

bool testFakeHiResUpsample96000() {
    auto pcm = generateMultitonePcm(96000, 2, 24, 2.5, 300.0, 21900.0);
    UniqueFd fd = encodeFlacToFd("fake_96k", pcm, 96000, 2, 24);
    ASSERT_TRUE(fd.valid(), "Failed to create synthetic fake-hires 96kHz FLAC");

    AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd.get(), false);
    std::printf("  [Fake HiRes 96k] rollOff=%.1f Hz, ultrasonicFloor=%.1f dB, md5Match=%d, verdict=%d\n",
                res.rollOffHz, res.ultrasonicNoiseFloorDb, res.md5Match ? 1 : 0,
                static_cast<int>(res.verdict));

    ASSERT_TRUE(res.md5Match, "Expected exact 24-bit STREAMINFO MD5 match");
    ASSERT_TRUE(res.crcErrorCount == 0, "Expected zero CRC errors");
    ASSERT_TRUE(res.ultrasonicNoiseFloorDb < -82.0f, "Expected empty ultrasonic noise floor");
    ASSERT_TRUE(res.verdict == AuditVerdictNative::FAKE_HIRES_UPSAMPLE,
                "Expected FAKE_HIRES_UPSAMPLE");
    std::printf("[PASS] testFakeHiResUpsample96000\n");
    return true;
}

bool testVerifiedLossless44100And96000() {
    {
        auto pcm44 = generateMultitonePcm(44100, 2, 16, 2.5, 300.0, 21600.0);
        UniqueFd fd44 = encodeFlacToFd("lossless_44k", pcm44, 44100, 2, 16);
        ASSERT_TRUE(fd44.valid(), "Failed to create full-band 44.1 kHz FLAC");

        AuditResultNative res44 = FlacAuditorEngine::instance().auditFlacFd(fd44.get(), false);
        std::printf("  [Lossless 44.1k] rollOff=%.1f Hz, md5Match=%d, lufs=%.2f, DR=%d, verdict=%d\n",
                    res44.rollOffHz, res44.md5Match ? 1 : 0, res44.integratedLufs,
                    res44.drScore, static_cast<int>(res44.verdict));

        ASSERT_TRUE(res44.md5Match, "Expected 44.1k MD5 match");
        ASSERT_TRUE(res44.rollOffHz >= 20900.0f, "Expected full-band 44.1k roll-off");
        ASSERT_TRUE(res44.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                    "Expected VERIFIED_LOSSLESS for 44.1k");
    }

    {
        auto pcm96 = generateMultitonePcm(96000, 2, 24, 2.5, 300.0, 44000.0);
        UniqueFd fd96 = encodeFlacToFd("lossless_96k", pcm96, 96000, 2, 24);
        ASSERT_TRUE(fd96.valid(), "Failed to create full-band 96 kHz FLAC");

        AuditResultNative res96 = FlacAuditorEngine::instance().auditFlacFd(fd96.get(), false);
        std::printf("  [Lossless 96k] rollOff=%.1f Hz, ultrasonic=%.1f dB, md5Match=%d, verdict=%d\n",
                    res96.rollOffHz, res96.ultrasonicNoiseFloorDb, res96.md5Match ? 1 : 0,
                    static_cast<int>(res96.verdict));

        ASSERT_TRUE(res96.md5Match, "Expected 96k MD5 match");
        ASSERT_TRUE(res96.ultrasonicNoiseFloorDb > -75.0f, "Expected real ultrasonic energy > 22.05 kHz");
        ASSERT_TRUE(res96.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                    "Expected VERIFIED_LOSSLESS for 96k");
    }

    std::printf("[PASS] testVerifiedLossless44100And96000\n");
    return true;
}

bool testCorruptedFrameDetectsCrcOrMd5Mismatch() {
    auto pcm = generateMultitonePcm(44100, 2, 16, 2.5, 300.0, 21000.0);
    UniqueFd fd = encodeFlacToFd("corrupt_flac", pcm, 44100, 2, 16);
    ASSERT_TRUE(fd.valid(), "Failed to create valid FLAC for corruption test");

    off_t len = ::lseek(fd.get(), 0, SEEK_END);
    ASSERT_TRUE(len > 2048, "Encoded FLAC too small");

    // Corrupt a byte 60% inside audio payload frames
    off_t corruptPos = (len * 6) / 10;
    uint8_t byteVal = 0;
    ASSERT_TRUE(safePread(fd.get(), &byteVal, 1, corruptPos) == 1, "Failed to read byte");
    byteVal ^= 0x5Au;
    ASSERT_TRUE(safePwrite(fd.get(), &byteVal, 1, corruptPos) == 1, "Failed to write corrupt byte");

    AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd.get(), false);
    std::printf("  [Corrupt FLAC] crcErrors=%d, md5Match=%d, verdict=%d\n",
                res.crcErrorCount, res.md5Match ? 1 : 0, static_cast<int>(res.verdict));

    ASSERT_TRUE(!res.md5Match, "Expected STREAMINFO MD5 mismatch on corrupted frame");
    ASSERT_TRUE(res.verdict == AuditVerdictNative::MD5_MISMATCH,
                "Expected immediate MD5_MISMATCH for corrupted FLAC frame");
    std::printf("[PASS] testCorruptedFrameDetectsCrcOrMd5Mismatch\n");
    return true;
}

bool testSpectrogramMatrixAndTaggingAndSplitAndChromaprint() {
    auto pcm = generateMultitonePcm(44100, 2, 16, 6.0, 200.0, 21500.0, 0.12);
    UniqueFd fd = encodeFlacToFd("full_ops", pcm, 44100, 2, 16);
    ASSERT_TRUE(fd.valid(), "Failed to create test FLAC");

    // 1. Spectrogram DirectByteBuffer payload generation
    SpectrogramResultNative spec = FlacAuditorEngine::instance().generateSpectrogramFd(
        fd.get(), 64, 32, false);
    ASSERT_TRUE(spec.data != nullptr, "Spectrogram generation returned null");
    ASSERT_TRUE(spec.widthBins == 64 && spec.heightBins == 32, "Unexpected spectrogram dims");
    ASSERT_TRUE(spec.sampleRate == 44100, "Unexpected spectrogram sampleRate");
    bool hasEnergy = false;
    for (int i = 0; i < 64 * 32; ++i) {
        ASSERT_TRUE(std::isfinite(spec.data[i]), "Non-finite spectrogram value");
        if (spec.data[i] > -80.0f) hasEnergy = true;
    }
    ASSERT_TRUE(hasEnergy, "Spectrogram matrix contains no signal energy");
    FlacAuditorEngine::freeSpectrogramBuffer(spec.data);

    // 2. TagLib custom FdIOStream read/write with Unicode + emoji
    TrackMetadataNative meta;
    meta.title = "Sentient Signal \xF0\x9F\x8E\xB5"; // UTF-8 music note emoji
    meta.artist = "FLAC Sentinel";
    meta.album = "Forensic Reference";
    meta.albumArtist = "FLAC Sentinel";
    meta.trackNumber = 3;
    meta.totalTracks = 10;
    meta.discNumber = 1;
    meta.year = "2026";
    meta.genre = "Electronic";
    meta.catalogNumber = "FSP-001";
    meta.label = "Sentinel Audio";
    meta.country = "JP";
    meta.musicBrainzReleaseId = "12345678-1234-1234-1234-1234567890ab";
    meta.acoustId = "abcd-1234";
    meta.lrcLyrics = "[00:01.00]Bit-perfect";
    meta.comment = "Verified";

    ASSERT_TRUE(FlacMetadataTagEngine::writeFlacTagsFd(fd.get(), meta, false),
                "TagLib writeFlacTagsFd failed");
    auto readBack = FlacMetadataTagEngine::readFlacTagsFd(fd.get(), false);
    ASSERT_TRUE(readBack.has_value(), "TagLib readFlacTagsFd failed");
    ASSERT_TRUE(readBack->title == meta.title, "Title UTF-8/emoji round-trip mismatch");
    ASSERT_TRUE(readBack->trackNumber == 3 && readBack->totalTracks == 10, "Track number mismatch");
    ASSERT_TRUE(readBack->musicBrainzReleaseId == meta.musicBrainzReleaseId, "MBID mismatch");

    // 3. Lossless CUE-to-FLAC split [44100, 88200) -> 1 second
    UniqueFd dstFd(createInMemoryFd("split_out"));
    ASSERT_TRUE(dstFd.valid(), "Failed to create split destination fd");
    ASSERT_TRUE(FlacMetadataTagEngine::splitFlacTrackFd(
                    fd.get(), dstFd.get(), 44100, 88200, meta, false),
                "splitFlacTrackFd failed");

    AuditResultNative splitAudit = FlacAuditorEngine::instance().auditFlacFd(dstFd.get(), false);
    ASSERT_TRUE(splitAudit.totalSamples == 44100, "Split sample count must be exact 44100");
    ASSERT_TRUE(splitAudit.md5Match, "Split FLAC STREAMINFO MD5 must verify");
    ASSERT_TRUE(splitAudit.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                "Split FLAC should be VERIFIED_LOSSLESS");

    auto splitTags = FlacMetadataTagEngine::readFlacTagsFd(dstFd.get(), false);
    ASSERT_TRUE(splitTags.has_value() && splitTags->title == meta.title,
                "Split FLAC Vorbis tags missing");

    // 4. Chromaprint fingerprint
    auto fp = FlacMetadataTagEngine::computeChromaprintFd(fd.get(), 10, false);
    ASSERT_TRUE(fp.has_value() && !fp->empty(), "Chromaprint fingerprint generation failed");
    std::printf("  [Chromaprint] len=%zu\n", fp->size());

    // 5. SPSC 2MB Ring Buffer wraparound integrity
    SpscPcmRingBuffer ring;
    std::vector<int32_t> chunk(200000);
    for (size_t i = 0; i < chunk.size(); ++i) chunk[i] = static_cast<int32_t>(i * 17 - 100000);
    std::vector<int32_t> out(200000);
    for (int iter = 0; iter < 6; ++iter) {
        ASSERT_TRUE(ring.write(chunk.data(), chunk.size()) == chunk.size(), "SPSC write failed");
        ASSERT_TRUE(ring.read(out.data(), out.size()) == out.size(), "SPSC read failed");
        ASSERT_TRUE(out == chunk, "SPSC ring wraparound data mismatch");
    }

    // 6. BitPerfectPlayerEngine dual-slot A/B + HTTP stream pipe + telemetry check
    {
        auto& player = BitPerfectPlayerEngine::instance();
        player.init();

        int dupA = ::dup(fd.get());
        int dupB = ::dup(dstFd.get());
        ASSERT_TRUE(dupA >= 0 && dupB >= 0, "dup failed");
        ASSERT_TRUE(player.loadTrackFd(dupA, 0, -1, 0.0f, false), "loadTrackFd slot A failed");
        ASSERT_TRUE(player.loadTrackFd(dupB, 0, -1, -3.5f, true), "loadTrackFd slot B failed");

        std::this_thread::sleep_for(std::chrono::milliseconds(50));
        PlaybackTelemetryNative tel{};
        std::array<float, 512> fft{};
        ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry failed");
        ASSERT_TRUE(tel.sampleRate == 44100 && tel.bitDepth == 16 && tel.channels == 2,
                    "Unexpected slot A telemetry format");
        ASSERT_TRUE(tel.dspBypassed == 1, "Slot A should have dspBypassed == 1");
        ASSERT_TRUE(tel.bufferHealthPct > 0.0f, "Slot A SPSC ring buffer should be pre-filled");

        player.setActiveAbSlot(true, -3.5f);
        ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry slot B failed");
        ASSERT_TRUE(tel.activeSlotIsB == 1 && tel.dspBypassed == 0, "Slot B switch failed");
        ASSERT_TRUE(tel.totalSamples == 44100, "Slot B sample count mismatch");

        // HTTP streaming pipe verification
        off_t flacBytesLen = ::lseek(dstFd.get(), 0, SEEK_END);
        std::vector<uint8_t> flacBytes(static_cast<size_t>(flacBytesLen));
        ASSERT_TRUE(safePread(dstFd.get(), flacBytes.data(), flacBytes.size(), 0) == flacBytesLen,
                    "Failed reading flac bytes for stream test");

        ASSERT_TRUE(player.startStreamSession(flacBytesLen, 0.0f), "startStreamSession failed");
        for (size_t off = 0; off < flacBytes.size(); off += 4096) {
            size_t n = std::min<size_t>(4096, flacBytes.size() - off);
            ASSERT_TRUE(player.pushStreamChunk(flacBytes.data() + off, static_cast<int32_t>(n)) ==
                            static_cast<int32_t>(n),
                        "pushStreamChunk mismatch");
        }
        player.endStreamSession();
        std::this_thread::sleep_for(std::chrono::milliseconds(60));
        ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry stream failed");
        ASSERT_TRUE(tel.sampleRate == 44100 && tel.bufferHealthPct > 0.0f,
                    "HTTP stream decode did not populate SPSC ring");

        player.shutdown();
    }

    std::printf("[PASS] testSpectrogramMatrixAndTaggingAndSplitAndChromaprint\n");
    return true;
}

bool testAtomicSeek24BitFrameAlignmentAndPrefill() {
    // Construct 24-bit 48 kHz stereo FLAC (8 seconds) where L = +val and R = -val
    const int sr = 48000;
    const int ch = 2;
    const int bps = 24;
    const size_t numFrames = static_cast<size_t>(sr * 8);
    std::vector<int32_t> pcm(numFrames * ch);
    for (size_t f = 0; f < numFrames; ++f) {
        const double t = static_cast<double>(f) / static_cast<double>(sr);
        const int32_t s = static_cast<int32_t>(std::lround(std::sin(2.0 * kPi * 997.0 * t) * 4000000.0));
        pcm[f * 2 + 0] = s;
        pcm[f * 2 + 1] = -s;
    }

    UniqueFd fd = encodeFlacToFd("seek_24bit", pcm, sr, ch, bps);
    ASSERT_TRUE(fd.valid(), "Failed to encode 24-bit stereo seek test FLAC");

    auto& player = BitPerfectPlayerEngine::instance();
    player.init();
    player.setDefaultStartupVolumePercent(25);

    int dupFd = ::dup(fd.get());
    ASSERT_TRUE(dupFd >= 0, "dup failed");
    ASSERT_TRUE(player.loadTrackFd(dupFd, 0, -1, 0.0f, false), "loadTrackFd 24-bit failed");
    std::this_thread::sleep_for(std::chrono::milliseconds(60));

    // Seek to 4.5 seconds (sample 216,000) and verify >= 20% ring pre-fill and exact sample pos
    const int64_t seekTarget = static_cast<int64_t>(sr) * 4 + sr / 2;
    player.seekToSample(seekTarget);
    std::this_thread::sleep_for(std::chrono::milliseconds(90));

    PlaybackTelemetryNative tel{};
    std::array<float, 512> fft{};
    ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry after seek failed");
    ASSERT_TRUE(tel.bitDepth == 24 && tel.sampleRate == 48000 && tel.channels == 2,
                "Unexpected 24-bit telemetry format after seek");
    ASSERT_TRUE(std::llabs(tel.positionSamples - seekTarget) <= 1024,
                "Position samples did not jump accurately to seek target");
    ASSERT_TRUE(tel.bufferHealthPct >= 19.5f,
                "Expected >= 20% SPSC ring buffer pre-fill after atomic seek");

    // Verify default startup volume never defaults to 0 dB blast
    ASSERT_TRUE(tel.hardwareVolumeDb <= -25.0f,
                "Expected safe attenuated default startup volume <= -25 dB");

    player.shutdown();
    std::printf("[PASS] testAtomicSeek24BitFrameAlignmentAndPrefill (fill=%.1f%%, vol=%.1f dB)\n",
                tel.bufferHealthPct, tel.hardwareVolumeDb);
    return true;
}

bool testEmbeddedPictureExtraction() {
    auto pcm = generateMultitonePcm(44100, 2, 16, 1.5, 250.0, 18000.0);
    UniqueFd fd(createInMemoryFd("embedded_art"));
    ASSERT_TRUE(fd.valid(), "Failed to create fd for picture embed test");

    FLAC__StreamMetadata* pic = FLAC__metadata_object_new(FLAC__METADATA_TYPE_PICTURE);
    ASSERT_TRUE(pic != nullptr, "Failed to alloc FLAC picture");
    pic->data.picture.type = FLAC__STREAM_METADATA_PICTURE_TYPE_FRONT_COVER;
    FLAC__metadata_object_picture_set_mime_type(pic, const_cast<char*>("image/png"), true);
    const std::vector<uint8_t> fakePng = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
    ASSERT_TRUE(FLAC__metadata_object_picture_set_data(
                    pic, const_cast<FLAC__byte*>(fakePng.data()),
                    static_cast<FLAC__uint32>(fakePng.size()), true) != 0,
                "Failed setting picture bytes");

    struct EncState {
        int fd = -1;
        off_t offset = 0;
    } state{fd.get(), 0};

    auto writeCb = [](const FLAC__StreamEncoder*, const FLAC__byte buf[], size_t bytes,
                      unsigned, unsigned, void* data) -> FLAC__StreamEncoderWriteStatus {
        auto* s = static_cast<EncState*>(data);
        ssize_t w = safePwrite(s->fd, buf, bytes, s->offset);
        if (w < 0 || static_cast<size_t>(w) != bytes) {
            return FLAC__STREAM_ENCODER_WRITE_STATUS_FATAL_ERROR;
        }
        s->offset += static_cast<off_t>(bytes);
        return FLAC__STREAM_ENCODER_WRITE_STATUS_OK;
    };
    auto seekCb = [](const FLAC__StreamEncoder*, FLAC__uint64 absOff,
                     void* data) -> FLAC__StreamEncoderSeekStatus {
        static_cast<EncState*>(data)->offset = static_cast<off_t>(absOff);
        return FLAC__STREAM_ENCODER_SEEK_STATUS_OK;
    };
    auto tellCb = [](const FLAC__StreamEncoder*, FLAC__uint64* absOff,
                     void* data) -> FLAC__StreamEncoderTellStatus {
        *absOff = static_cast<FLAC__uint64>(static_cast<EncState*>(data)->offset);
        return FLAC__STREAM_ENCODER_TELL_STATUS_OK;
    };

    FLAC__StreamEncoder* enc = FLAC__stream_encoder_new();
    ASSERT_TRUE(enc != nullptr, "Failed to alloc FLAC encoder");

    const uint64_t totalFrames = pcm.size() / 2u;
    FLAC__stream_encoder_set_channels(enc, 2);
    FLAC__stream_encoder_set_bits_per_sample(enc, 16);
    FLAC__stream_encoder_set_sample_rate(enc, 44100);
    FLAC__stream_encoder_set_compression_level(enc, 5);
    FLAC__stream_encoder_set_total_samples_estimate(enc, totalFrames);
    FLAC__StreamMetadata* metaArr[1] = {pic};
    ASSERT_TRUE(FLAC__stream_encoder_set_metadata(enc, metaArr, 1) != 0,
                "Failed attaching picture metadata to encoder");

    bool ok = FLAC__stream_encoder_init_stream(
        enc, writeCb, seekCb, tellCb, nullptr, &state) == FLAC__STREAM_ENCODER_INIT_STATUS_OK;
    if (ok) {
        ok = FLAC__stream_encoder_process_interleaved(
                 enc, pcm.data(), static_cast<unsigned>(totalFrames)) != 0;
        if (ok) ok = FLAC__stream_encoder_finish(enc) != 0;
        else FLAC__stream_encoder_finish(enc);
    }
    FLAC__stream_encoder_delete(enc);
    FLAC__metadata_object_delete(pic);
    ASSERT_TRUE(ok, "Failed encoding FLAC with embedded front cover picture");
    ::lseek(fd.get(), 0, SEEK_SET);

    auto extracted = FlacMetadataTagEngine::extractFlacArtworkFd(fd.get(), false);
    ASSERT_TRUE(extracted.has_value(), "extractFlacArtworkFd returned nullopt");
    ASSERT_TRUE(*extracted == fakePng, "Extracted embedded artwork bytes mismatch");
    std::printf("[PASS] testEmbeddedPictureExtraction (%zu bytes)\n", extracted->size());
    return true;
}

bool testTrackSwitchFullTeardownFlushAndClockRelock() {
    auto pcm16 = generateMultitonePcm(44100, 2, 16, 4.0, 220.0, 14000.0);
    auto pcm24 = generateMultitonePcm(96000, 2, 24, 3.0, 500.0, 32000.0);
    auto pcmMono24 = generateMultitonePcm(48000, 1, 24, 3.0, 440.0, 18000.0);

    UniqueFd fd1 = encodeFlacToFd("switch_t1_16_44k", pcm16, 44100, 2, 16);
    UniqueFd fd2 = encodeFlacToFd("switch_t2_24_96k", pcm24, 96000, 2, 24);
    UniqueFd fd3 = encodeFlacToFd("switch_t3_24_48k_mono", pcmMono24, 48000, 1, 24);
    ASSERT_TRUE(fd1.valid() && fd2.valid() && fd3.valid(), "Failed encoding track-switch fixtures");

    auto& player = BitPerfectPlayerEngine::instance();
    player.init();
    player.setDefaultStartupVolumePercent(25);

    int d1 = ::dup(fd1.get());
    ASSERT_TRUE(d1 >= 0, "dup fd1 failed");
    ASSERT_TRUE(player.loadAndPlay(d1), "loadAndPlay track 1 (16/44.1k) failed");
    std::this_thread::sleep_for(std::chrono::milliseconds(50));

    PlaybackTelemetryNative tel{};
    std::array<float, 512> fft{};
    ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry track 1 failed");
    ASSERT_TRUE(tel.sampleRate == 44100 && tel.bitDepth == 16 && tel.channels == 2,
                "Track 1 telemetry mismatch");
    ASSERT_TRUE(tel.bufferHealthPct >= 19.5f, "Track 1 ring buffer should be pre-filled");

    // Abrupt switch mid-stream to 24-bit 96 kHz stereo (different bit depth + sample rate)
    int d2 = ::dup(fd2.get());
    ASSERT_TRUE(d2 >= 0, "dup fd2 failed");
    ASSERT_TRUE(player.loadAndPlay(d2), "loadAndPlay track 2 (24/96k) failed");
    std::this_thread::sleep_for(std::chrono::milliseconds(50));

    ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry track 2 failed");
    ASSERT_TRUE(tel.sampleRate == 96000 && tel.bitDepth == 24 && tel.channels == 2,
                "Track 2 telemetry format mismatch after switch");
    ASSERT_TRUE(tel.totalSamples == 96000LL * 3LL, "Track 2 sample count mismatch");
    ASSERT_TRUE(tel.positionSamples <= 16384, "Track 2 position should reset near 0");
    // >= 16,384 stereo frames in a 262,144-frame ring (~6.25% min, >= 19.5% target)
    ASSERT_TRUE(tel.bufferHealthPct >= 19.5f, "Track 2 ring buffer should be pre-filled (>=16384 frames)");
    ASSERT_TRUE(tel.hardwareVolumeDb <= -25.0f, "Safe attenuated volume must persist across track switch");

    // Second abrupt switch to 24-bit 48 kHz mono (channel count change) & synchronous pre-fill check
    int d3 = ::dup(fd3.get());
    ASSERT_TRUE(d3 >= 0, "dup fd3 failed");
    ASSERT_TRUE(player.loadTrackFd(d3, 0, -1, 0.0f, false), "loadTrackFd track 3 (mono) failed");

    ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry track 3 failed");
    ASSERT_TRUE(tel.sampleRate == 48000 && tel.bitDepth == 24 && tel.channels == 1,
                "Track 3 mono telemetry mismatch after switch");
    ASSERT_TRUE(tel.isPlaying == 0 && tel.positionSamples == 0,
                "loadTrackFd without play() must hold paused clean position at 0");
    ASSERT_TRUE(tel.bufferHealthPct >= 19.5f, "Track 3 ring buffer should be synchronously pre-filled");

    // Rapid switch back to 16-bit 44.1 kHz stereo via loadAndPlay
    int d4 = ::dup(fd1.get());
    ASSERT_TRUE(d4 >= 0, "dup fd1 replay failed");
    ASSERT_TRUE(player.loadAndPlay(d4), "loadAndPlay track 4 (16/44.1k) failed");
    ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry track 4 failed");
    ASSERT_TRUE(tel.sampleRate == 44100 && tel.bitDepth == 16 && tel.channels == 2,
                "Track 4 format mismatch after rapid switch back to 16-bit");
    ASSERT_TRUE(tel.bufferHealthPct >= 19.5f, "Track 4 ring buffer should be synchronously pre-filled");

    player.shutdown();
    std::printf("[PASS] testTrackSwitchFullTeardownFlushAndClockRelock (24/96k fill=%.1f%%)\n",
                tel.bufferHealthPct);
    return true;
}

void appendLe16(std::vector<uint8_t>& out, uint16_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
}

void appendLe32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xFFu));
}

void appendBe16(std::vector<uint8_t>& out, uint16_t v) {
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
}

void appendBe32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFFu));
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
}

void appendFourCc(std::vector<uint8_t>& out, const char* cc) {
    out.push_back(static_cast<uint8_t>(cc[0]));
    out.push_back(static_cast<uint8_t>(cc[1]));
    out.push_back(static_cast<uint8_t>(cc[2]));
    out.push_back(static_cast<uint8_t>(cc[3]));
}

void appendInfoSubchunk(std::vector<uint8_t>& listPayload, const char* id, const std::string& text) {
    appendFourCc(listPayload, id);
    const uint32_t len = static_cast<uint32_t>(text.size() + 1);
    appendLe32(listPayload, len);
    for (char ch : text) {
        listPayload.push_back(static_cast<uint8_t>(ch));
    }
    listPayload.push_back(0);
    if ((len & 1u) != 0u) {
        listPayload.push_back(0);
    }
}

void appendExtended80Be(std::vector<uint8_t>& out, uint32_t value) {
    // IEEE 754 80-bit extended representation for positive integer sample rate
    uint64_t mantissa = static_cast<uint64_t>(value);
    int exp = 31;
    while ((mantissa & (1ULL << 63)) == 0 && mantissa != 0) {
        mantissa <<= 1;
        --exp;
    }
    const uint16_t biasedExp = static_cast<uint16_t>(16383 + 32 + exp);
    appendBe16(out, biasedExp);
    appendBe32(out, static_cast<uint32_t>(mantissa >> 32));
    appendBe32(out, static_cast<uint32_t>(mantissa & 0xFFFFFFFFu));
}

bool writeAllToFd(int fd, const std::vector<uint8_t>& bytes) {
    size_t offset = 0;
    while (offset < bytes.size()) {
        ssize_t w = safePwrite(fd, bytes.data() + offset, bytes.size() - offset, static_cast<off_t>(offset));
        if (w <= 0) return false;
        offset += static_cast<size_t>(w);
    }
    ::lseek(fd, 0, SEEK_SET);
    return true;
}

UniqueFd encodeWav24WithJunkAndInfo(
    const char* name,
    const std::vector<int32_t>& interleaved,
    int sampleRate,
    int channels) {
    UniqueFd fd(createInMemoryFd(name));
    if (!fd.valid()) return {};

    std::vector<uint8_t> body;
    appendFourCc(body, "WAVE");

    // Odd-sized JUNK chunk (5 bytes payload + 1 pad byte) to test chunk alignment skipping
    appendFourCc(body, "JUNK");
    appendLe32(body, 5u);
    body.insert(body.end(), {0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0x00});

    // fmt chunk (24-bit PCM)
    const uint16_t blockAlign = static_cast<uint16_t>(channels * 3);
    appendFourCc(body, "fmt ");
    appendLe32(body, 16u);
    appendLe16(body, 1u); // WAVE_FORMAT_PCM
    appendLe16(body, static_cast<uint16_t>(channels));
    appendLe32(body, static_cast<uint32_t>(sampleRate));
    appendLe32(body, static_cast<uint32_t>(sampleRate) * blockAlign);
    appendLe16(body, blockAlign);
    appendLe16(body, 24u);

    // LIST / INFO metadata chunk
    std::vector<uint8_t> listPayload;
    appendFourCc(listPayload, "INFO");
    appendInfoSubchunk(listPayload, "INAM", "Wav Master 24/48");
    appendInfoSubchunk(listPayload, "IART", "Sentinel Studio");
    appendInfoSubchunk(listPayload, "IALB", "PCM Reference");
    appendInfoSubchunk(listPayload, "ICRD", "2026");
    appendFourCc(body, "LIST");
    appendLe32(body, static_cast<uint32_t>(listPayload.size()));
    body.insert(body.end(), listPayload.begin(), listPayload.end());

    // data chunk
    const uint32_t dataBytes = static_cast<uint32_t>(interleaved.size() * 3u);
    appendFourCc(body, "data");
    appendLe32(body, dataBytes);
    body.reserve(body.size() + dataBytes);
    for (int32_t s : interleaved) {
        const uint32_t u = static_cast<uint32_t>(s);
        body.push_back(static_cast<uint8_t>(u & 0xFFu));
        body.push_back(static_cast<uint8_t>((u >> 8) & 0xFFu));
        body.push_back(static_cast<uint8_t>((u >> 16) & 0xFFu));
    }

    std::vector<uint8_t> riff;
    riff.reserve(8 + body.size());
    appendFourCc(riff, "RIFF");
    appendLe32(riff, static_cast<uint32_t>(body.size()));
    riff.insert(riff.end(), body.begin(), body.end());
    if (!writeAllToFd(fd.get(), riff)) return {};
    return fd;
}

UniqueFd encodeWavFloat32(
    const char* name,
    const std::vector<float>& interleaved,
    int sampleRate,
    int channels) {
    UniqueFd fd(createInMemoryFd(name));
    if (!fd.valid()) return {};

    std::vector<uint8_t> body;
    appendFourCc(body, "WAVE");

    const uint16_t blockAlign = static_cast<uint16_t>(channels * 4);
    appendFourCc(body, "fmt ");
    appendLe32(body, 16u);
    appendLe16(body, 3u); // WAVE_FORMAT_IEEE_FLOAT
    appendLe16(body, static_cast<uint16_t>(channels));
    appendLe32(body, static_cast<uint32_t>(sampleRate));
    appendLe32(body, static_cast<uint32_t>(sampleRate) * blockAlign);
    appendLe16(body, blockAlign);
    appendLe16(body, 32u);

    const uint32_t dataBytes = static_cast<uint32_t>(interleaved.size() * sizeof(float));
    appendFourCc(body, "data");
    appendLe32(body, dataBytes);
    const auto* raw = reinterpret_cast<const uint8_t*>(interleaved.data());
    body.insert(body.end(), raw, raw + dataBytes);

    std::vector<uint8_t> riff;
    riff.reserve(8 + body.size());
    appendFourCc(riff, "RIFF");
    appendLe32(riff, static_cast<uint32_t>(body.size()));
    riff.insert(riff.end(), body.begin(), body.end());
    if (!writeAllToFd(fd.get(), riff)) return {};
    return fd;
}

UniqueFd encodeAiffPcm16(
    const char* name,
    const std::vector<int32_t>& interleaved,
    int sampleRate,
    int channels) {
    UniqueFd fd(createInMemoryFd(name));
    if (!fd.valid()) return {};

    std::vector<uint8_t> body;
    appendFourCc(body, "AIFF");

    const uint32_t numFrames = static_cast<uint32_t>(interleaved.size() / static_cast<size_t>(channels));
    appendFourCc(body, "COMM");
    appendBe32(body, 18u);
    appendBe16(body, static_cast<uint16_t>(channels));
    appendBe32(body, numFrames);
    appendBe16(body, 16u);
    appendExtended80Be(body, static_cast<uint32_t>(sampleRate));

    const uint32_t sampleBytes = static_cast<uint32_t>(interleaved.size() * 2u);
    appendFourCc(body, "SSND");
    appendBe32(body, 8u + sampleBytes);
    appendBe32(body, 0u); // offset
    appendBe32(body, 0u); // blockSize
    body.reserve(body.size() + sampleBytes);
    for (int32_t s : interleaved) {
        appendBe16(body, static_cast<uint16_t>(static_cast<int16_t>(s)));
    }

    std::vector<uint8_t> form;
    form.reserve(8 + body.size());
    appendFourCc(form, "FORM");
    appendBe32(form, static_cast<uint32_t>(body.size()));
    form.insert(form.end(), body.begin(), body.end());
    if (!writeAllToFd(fd.get(), form)) return {};
    return fd;
}

bool testWavAndAiffAuditSeekSpectrogramAndTags() {
    // 1. 24-bit / 48 kHz Stereo WAV with odd-sized JUNK + LIST/INFO tags
    const int sr24 = 48000;
    const int ch24 = 2;
    auto pcm24 = generateMultitonePcm(sr24, ch24, 24, 6.0, 250.0, 23200.0);
    UniqueFd wav24Fd = encodeWav24WithJunkAndInfo("wav_24_48", pcm24, sr24, ch24);
    ASSERT_TRUE(wav24Fd.valid(), "Failed encoding synthetic 24-bit WAV");

    ASSERT_TRUE(detectAudioContainerFd(wav24Fd.get()) == AudioContainerType::WAV,
                "Expected WAV container detection");

    {
        WavAiffReader reader;
        ASSERT_TRUE(reader.open(wav24Fd.get()), "WavAiffReader failed on 24-bit WAV");
        const auto& info = reader.info();
        ASSERT_TRUE(info.sampleRate == 48000 && info.bitsPerSample == 24 && info.channels == 2,
                    "WAV PcmStreamInfo format mismatch");
        ASSERT_TRUE(info.blockAlign == 6 && info.totalFrames == static_cast<uint64_t>(sr24 * 6),
                    "WAV blockAlign or totalFrames mismatch");
        ASSERT_TRUE(info.title == "Wav Master 24/48" && info.artist == "Sentinel Studio",
                    "WAV RIFF INFO tag mismatch");

        ASSERT_TRUE(reader.seekFrame(48000), "WavAiffReader seekFrame failed");
        std::vector<int32_t> readBuf(512 * 2, 0);
        size_t got = reader.readFramesInt32(readBuf.data(), 512);
        ASSERT_TRUE(got == 512, "WavAiffReader short read after seek");
        for (size_t i = 0; i < 64; ++i) {
            ASSERT_TRUE(readBuf[i] == pcm24[static_cast<size_t>(48000 * 2) + i],
                        "WAV 24-bit PCM sample mismatch after seek");
        }
    }

    AuditResultNative wavAudit = FlacAuditorEngine::instance().auditFlacFd(wav24Fd.get(), false);
    ASSERT_TRUE(wavAudit.sampleRate == 48000 && wavAudit.bitDepth == 24 && wavAudit.channels == 2,
                "WAV audit stream metadata mismatch");
    ASSERT_TRUE(wavAudit.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                "Expected full-spectrum 24/48 WAV to audit as VERIFIED_LOSSLESS");
    ASSERT_TRUE(wavAudit.integratedLufs < 0.0f && wavAudit.drScore > 0,
                "WAV LUFS/DR forensic measurements invalid");

    SpectrogramResultNative wavSpec = FlacAuditorEngine::instance().generateSpectrogramFd(
        wav24Fd.get(), 320, 128, false);
    ASSERT_TRUE(wavSpec.widthBins > 0 && wavSpec.heightBins == 128 && wavSpec.data != nullptr,
                "WAV spectrogram generation failed");
    bool wavSpecEnergy = false;
    for (int i = 0; i < wavSpec.widthBins * wavSpec.heightBins; ++i) {
        if (wavSpec.data[i] > -80.0f) {
            wavSpecEnergy = true;
            break;
        }
    }
    FlacAuditorEngine::freeSpectrogramBuffer(wavSpec.data);
    ASSERT_TRUE(wavSpecEnergy, "WAV spectrogram contains no signal energy");

    auto wavTags = FlacMetadataTagEngine::readFlacTagsFd(wav24Fd.get(), false);
    ASSERT_TRUE(wavTags.has_value(), "readFlacTagsFd failed on WAV");
    ASSERT_TRUE(wavTags->title == "Wav Master 24/48" && wavTags->artist == "Sentinel Studio",
                "WAV tag read-back mismatch via FlacMetadataTagEngine");

    // 2. PlayerEngine load + atomic seek on 24/48 WAV
    {
        auto& player = BitPerfectPlayerEngine::instance();
        player.init();
        int dupWav = ::dup(wav24Fd.get());
        ASSERT_TRUE(dupWav >= 0, "dup wav24 failed");
        ASSERT_TRUE(player.loadTrackFd(dupWav, 0, -1, 0.0f, false), "loadTrackFd WAV failed");
        const int64_t seekTarget = static_cast<int64_t>(sr24) * 2;
        player.seekToSample(seekTarget);
        std::this_thread::sleep_for(std::chrono::milliseconds(80));

        PlaybackTelemetryNative tel{};
        std::array<float, 512> fft{};
        ASSERT_TRUE(player.pollTelemetry(tel, fft.data()), "pollTelemetry WAV failed");
        ASSERT_TRUE(tel.sampleRate == 48000 && tel.bitDepth == 24 && tel.channels == 2,
                    "Player WAV telemetry format mismatch");
        ASSERT_TRUE(std::llabs(tel.positionSamples - seekTarget) <= 1024,
                    "WAV player seekToSample drifted");
        ASSERT_TRUE(tel.bufferHealthPct >= 19.5f,
                    "WAV ring buffer should be pre-filled after seek");
        player.shutdown();
    }

    // 3. 32-bit IEEE Float WAV bandlimited at 15.8 kHz -> must trigger transcode suspect
    auto bandlimited24 = generateMultitonePcm(48000, 2, 24, 2.0, 200.0, 15800.0);
    std::vector<float> floatSamples(bandlimited24.size(), 0.0f);
    for (size_t i = 0; i < bandlimited24.size(); ++i) {
        floatSamples[i] = static_cast<float>(bandlimited24[i]) / 8388608.0f;
    }
    UniqueFd floatWavFd = encodeWavFloat32("wav_float32_16k", floatSamples, 48000, 2);
    ASSERT_TRUE(floatWavFd.valid(), "Failed encoding IEEE float32 WAV");
    AuditResultNative floatAudit = FlacAuditorEngine::instance().auditFlacFd(floatWavFd.get(), false);
    ASSERT_TRUE(floatAudit.bitDepth == 32 && floatAudit.sampleRate == 48000,
                "IEEE Float32 WAV format mismatch");
    ASSERT_TRUE(floatAudit.verdict == AuditVerdictNative::LOSSY_TRANSCODE_SUSPECT,
                "Expected 16k-bandlimited Float32 WAV to flag LOSSY_TRANSCODE_SUSPECT");

    // 4. 16-bit / 44.1 kHz AIFF (Big-Endian) decode + audit + spectrogram
    auto pcmAiff = generateMultitonePcm(44100, 2, 16, 2.0, 250.0, 21200.0);
    UniqueFd aiffFd = encodeAiffPcm16("aiff_16_441", pcmAiff, 44100, 2);
    ASSERT_TRUE(aiffFd.valid(), "Failed encoding synthetic AIFF");
    ASSERT_TRUE(detectAudioContainerFd(aiffFd.get()) == AudioContainerType::AIFF,
                "Expected AIFF container detection");

    AuditResultNative aiffAudit = FlacAuditorEngine::instance().auditFlacFd(aiffFd.get(), false);
    ASSERT_TRUE(aiffAudit.sampleRate == 44100 && aiffAudit.bitDepth == 16 && aiffAudit.channels == 2,
                "AIFF audit stream metadata mismatch");
    ASSERT_TRUE(aiffAudit.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                "Expected full-spectrum AIFF to audit as VERIFIED_LOSSLESS");

    std::printf("[PASS] testWavAndAiffAuditSeekSpectrogramAndTags (wavRolloff=%.0fHz, floatRolloff=%.0fHz, aiffRolloff=%.0fHz)\n",
                wavAudit.rollOffHz, floatAudit.rollOffHz, aiffAudit.rollOffHz);
    return true;
}

bool testSampleRateAwareRulesQuiet24BitAnd44kRollOff() {
    // 1. 44.1 kHz genuine lossless track with gentle high-end mastering roll-off whose 20.5-21.8 kHz
    //    content sits at -72 dB (well above -90 dB threshold) despite > 26 dB drop vs 18 kHz.
    {
        const int sr = 44100;
        const size_t nFrames = static_cast<size_t>(sr * 2.5);
        std::vector<float> buf(nFrames * 2u, 0.0f);
        for (size_t i = 0; i < nFrames; ++i) {
            double t = static_cast<double>(i) / sr;
            double v = 0.0;
            for (double f = 500.0; f <= 19200.0; f += 250.0) {
                v += 0.015 * std::sin(2.0 * kPi * f * t + f * 0.001);
            }
            // Genuine acoustic air at 20.6 - 21.6 kHz around ~ -68 dB
            for (double f = 20600.0; f <= 21600.0; f += 250.0) {
                v += 0.00055 * std::sin(2.0 * kPi * f * t + f * 0.002);
            }
            buf[i * 2u] = static_cast<float>(v);
            buf[i * 2u + 1u] = static_cast<float>(v);
        }
        UniqueFd fd = encodeWavFloat32("rolloff_441", buf, sr, 2);
        ASSERT_TRUE(fd.valid(), "Failed encoding 44.1kHz natural rolloff WAV");
        AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd.get(), false);
        std::printf("  [44.1k Gentle Rolloff] rollOff=%.1f Hz, verdict=%d\n",
                    res.rollOffHz, static_cast<int>(res.verdict));
        ASSERT_TRUE(res.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                    "44.1kHz lossless with >-90dB energy past 20.5kHz must be VERIFIED_LOSSLESS");
    }

    // 2. 24-bit / 96 kHz Hi-Res master with realistic quiet ultrasonic harmonic tail (-95 dB, > -105 dB)
    //    Previously falsely flagged UPSAMPLED under old -82 dB floor rule.
    {
        const int sr = 96000;
        const size_t nFrames = static_cast<size_t>(sr * 2.5);
        std::vector<int32_t> pcm(nFrames * 2u, 0);
        const double full24 = 8388607.0;
        for (size_t i = 0; i < nFrames; ++i) {
            double t = static_cast<double>(i) / sr;
            double v = 0.0;
            for (double f = 400.0; f <= 21000.0; f += 250.0) {
                v += 0.008 * std::sin(2.0 * kPi * f * t + f * 0.001);
            }
            // Quiet studio ultrasonic tail 24.5 - 38 kHz around ~ -90 to -96 dB
            for (double f = 24500.0; f <= 38000.0; f += 500.0) {
                v += 0.000045 * std::sin(2.0 * kPi * f * t + f * 0.003);
            }
            const int32_t s = static_cast<int32_t>(std::lround(std::clamp(v, -0.95, 0.95) * full24));
            pcm[i * 2u] = s;
            pcm[i * 2u + 1u] = s;
        }
        UniqueFd fd = encodeFlacToFd("hires_quiet_tail_96k", pcm, sr, 2, 24);
        ASSERT_TRUE(fd.valid(), "Failed encoding 24/96 quiet-tail FLAC");
        AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd.get(), false);
        std::printf("  [96k Quiet Tail] rollOff=%.1f Hz, ultrasonicFloor=%.1f dB, verdict=%d\n",
                    res.rollOffHz, res.ultrasonicNoiseFloorDb, static_cast<int>(res.verdict));
        ASSERT_TRUE(res.ultrasonicNoiseFloorDb >= -105.0f, "Expected ultrasonic tail >= -105 dB");
        ASSERT_TRUE(res.verdict == AuditVerdictNative::VERIFIED_LOSSLESS,
                    "24-bit 96kHz master with ultrasonic tail >= -105dB must be VERIFIED_LOSSLESS");
    }

    std::printf("[PASS] testSampleRateAwareRulesQuiet24BitAnd44kRollOff\n");
    return true;
}

} // namespace

int main(int argc, char** argv) {
    std::printf("=== FLAC Sentinel Pro C++17 NDK Forensic Unit Tests ===\n");
    FlacAuditorEngine::instance().init(4);

    if (argc > 1) {
        int fails = 0;
        for (int i = 1; i < argc; ++i) {
            int fd = ::open(argv[i], O_RDONLY);
            if (fd < 0) {
                std::printf("[FILE FAIL] Cannot open %s\n", argv[i]);
                ++fails;
                continue;
            }
            AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(fd, true);
            std::printf("[AUDIT] file=%s codec=%s sr=%d bps=%d ch=%d durMs=%lld rollOff=%.1fHz ultFloor=%.1fdB slope=%.2f DR=%d LUFS=%.2f verdict=%d err='%s'\n",
                        argv[i],
                        res.codec.c_str(),
                        res.sampleRate,
                        res.bitDepth,
                        res.channels,
                        static_cast<long long>(res.durationMs),
                        res.rollOffHz,
                        res.ultrasonicNoiseFloorDb,
                        res.highFreqSlopeDbPerOct,
                        res.drScore,
                        res.integratedLufs,
                        static_cast<int>(res.verdict),
                        res.errorMessage.c_str());
        }
        FlacAuditorEngine::instance().shutdown();
        return fails == 0 ? 0 : 1;
    }

    bool allOk = true;
    allOk &= testMd5Rfc1321();
    allOk &= testLossyTranscode16kLowpass44100();
    allOk &= testFakeHiResUpsample96000();
    allOk &= testVerifiedLossless44100And96000();
    allOk &= testCorruptedFrameDetectsCrcOrMd5Mismatch();
    allOk &= testSpectrogramMatrixAndTaggingAndSplitAndChromaprint();
    allOk &= testAtomicSeek24BitFrameAlignmentAndPrefill();
    allOk &= testEmbeddedPictureExtraction();
    allOk &= testTrackSwitchFullTeardownFlushAndClockRelock();
    allOk &= testWavAndAiffAuditSeekSpectrogramAndTags();
    allOk &= testSampleRateAwareRulesQuiet24BitAnd44kRollOff();

    FlacAuditorEngine::instance().shutdown();
    std::printf("=== Result: %s ===\n", allOk ? "ALL PASSED" : "FAILED");
    return allOk ? 0 : 1;
}
