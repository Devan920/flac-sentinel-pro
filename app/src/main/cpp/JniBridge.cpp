#include <jni.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "BitPerfectPlayerEngine.h"
#include "CommonUtils.h"
#include "FlacAuditorEngine.h"
#include "FlacMetadataTagEngine.h"

namespace {

using namespace flacsentinel;

/**
 * Safely converts UTF-8 std::string into Java String via UTF-16 (avoids ART Modified-UTF-8 aborts
 * on 4-byte supplementary characters such as emojis in Vorbis comments).
 */
jstring utf8ToJString(JNIEnv* env, const std::string& utf8) {
    if (utf8.empty()) {
        static const jchar empty = 0;
        return env->NewString(&empty, 0);
    }

    std::vector<jchar> utf16;
    utf16.reserve(utf8.size());

    const auto* bytes = reinterpret_cast<const uint8_t*>(utf8.data());
    const size_t len = utf8.size();
    size_t i = 0;

    while (i < len) {
        uint32_t cp = 0xFFFDu;
        uint8_t b0 = bytes[i];
        if (b0 < 0x80u) {
            cp = b0;
            i += 1;
        } else if ((b0 & 0xE0u) == 0xC0u && i + 1 < len && (bytes[i + 1] & 0xC0u) == 0x80u) {
            uint32_t c = ((b0 & 0x1Fu) << 6) | (bytes[i + 1] & 0x3Fu);
            cp = (c >= 0x80u) ? c : 0xFFFDu;
            i += 2;
        } else if ((b0 & 0xF0u) == 0xE0u && i + 2 < len &&
                   (bytes[i + 1] & 0xC0u) == 0x80u &&
                   (bytes[i + 2] & 0xC0u) == 0x80u) {
            uint32_t c = ((b0 & 0x0Fu) << 12) |
                         ((bytes[i + 1] & 0x3Fu) << 6) |
                         (bytes[i + 2] & 0x3Fu);
            cp = (c >= 0x800u && !(c >= 0xD800u && c <= 0xDFFFu)) ? c : 0xFFFDu;
            i += 3;
        } else if ((b0 & 0xF8u) == 0xF0u && i + 3 < len &&
                   (bytes[i + 1] & 0xC0u) == 0x80u &&
                   (bytes[i + 2] & 0xC0u) == 0x80u &&
                   (bytes[i + 3] & 0xC0u) == 0x80u) {
            uint32_t c = ((b0 & 0x07u) << 18) |
                         ((bytes[i + 1] & 0x3Fu) << 12) |
                         ((bytes[i + 2] & 0x3Fu) << 6) |
                         (bytes[i + 3] & 0x3Fu);
            cp = (c >= 0x10000u && c <= 0x10FFFFu) ? c : 0xFFFDu;
            i += 4;
        } else {
            i += 1;
        }

        if (cp <= 0xFFFFu) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            uint32_t v = cp - 0x10000u;
            utf16.push_back(static_cast<jchar>(0xD800u + (v >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00u + (v & 0x3FFu)));
        }
    }

    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

std::string jStringToUtf8(JNIEnv* env, jstring jstr) {
    if (!jstr) return {};
    const jsize len = env->GetStringLength(jstr);
    if (len <= 0) return {};
    const jchar* chars = env->GetStringChars(jstr, nullptr);
    if (!chars) return {};

    std::string out;
    out.reserve(static_cast<size_t>(len) * 2u);

    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < len) {
            uint32_t low = chars[i + 1];
            if (low >= 0xDC00u && low <= 0xDFFFu) {
                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
                ++i;
            }
        }
        if (cp < 0x80u) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800u) {
            out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else if (cp < 0x10000u) {
            out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        } else {
            out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
        }
    }

    env->ReleaseStringChars(jstr, chars);
    return out;
}

const char* verdictEnumFieldName(AuditVerdictNative v) noexcept {
    switch (v) {
        case AuditVerdictNative::PENDING: return "PENDING";
        case AuditVerdictNative::VERIFIED_LOSSLESS: return "VERIFIED_LOSSLESS";
        case AuditVerdictNative::LOSSY_TRANSCODE_SUSPECT: return "LOSSY_TRANSCODE_SUSPECT";
        case AuditVerdictNative::FAKE_HIRES_UPSAMPLE: return "FAKE_HIRES_UPSAMPLE";
        case AuditVerdictNative::MD5_MISMATCH: return "MD5_MISMATCH";
        case AuditVerdictNative::CRC_ERROR: return "CRC_ERROR";
        case AuditVerdictNative::BROKEN_CUE: return "BROKEN_CUE";
        case AuditVerdictNative::UNTAGGED: return "UNTAGGED";
    }
    return "PENDING";
}

jobject createJavaAuditResult(JNIEnv* env, const AuditResultNative& res) {
    jclass verdictCls = env->FindClass("com/flacsentinel/pro/core/model/AuditVerdict");
    jclass resultCls = env->FindClass("com/flacsentinel/pro/core/model/AuditResult");
    if (!verdictCls || !resultCls) return nullptr;

    jfieldID verdictFid = env->GetStaticFieldID(
        verdictCls,
        verdictEnumFieldName(res.verdict),
        "Lcom/flacsentinel/pro/core/model/AuditVerdict;");
    jobject verdictObj = verdictFid ? env->GetStaticObjectField(verdictCls, verdictFid) : nullptr;
    if (!verdictObj) return nullptr;

    jmethodID ctor = env->GetMethodID(
        resultCls,
        "<init>",
        "(IIIJIJLjava/lang/String;Ljava/lang/String;ZIFFFLcom/flacsentinel/pro/core/model/AuditVerdict;FFIFLjava/lang/String;Ljava/lang/String;)V");
    if (!ctor) return nullptr;

    jstring jStreamMd5 = utf8ToJString(env, res.streaminfoMd5Hex);
    jstring jCompMd5 = utf8ToJString(env, res.computedMd5Hex);
    jstring jCodec = utf8ToJString(env, res.codec);
    jstring jErr = res.errorMessage.empty() ? nullptr : utf8ToJString(env, res.errorMessage);

    jobject obj = env->NewObject(
        resultCls,
        ctor,
        static_cast<jint>(res.sampleRate),
        static_cast<jint>(res.bitDepth),
        static_cast<jint>(res.channels),
        static_cast<jlong>(res.totalSamples),
        static_cast<jint>(res.bitrateKbps),
        static_cast<jlong>(res.durationMs),
        jStreamMd5,
        jCompMd5,
        static_cast<jboolean>(res.md5Match ? JNI_TRUE : JNI_FALSE),
        static_cast<jint>(res.crcErrorCount),
        static_cast<jfloat>(res.rollOffHz),
        static_cast<jfloat>(res.ultrasonicNoiseFloorDb),
        static_cast<jfloat>(res.highFreqSlopeDbPerOct),
        verdictObj,
        static_cast<jfloat>(res.integratedLufs),
        static_cast<jfloat>(res.truePeakDbtp),
        static_cast<jint>(res.drScore),
        static_cast<jfloat>(res.drPeakToRmsDb),
        jCodec,
        jErr);

    env->DeleteLocalRef(jStreamMd5);
    env->DeleteLocalRef(jCompMd5);
    env->DeleteLocalRef(jCodec);
    if (jErr) env->DeleteLocalRef(jErr);
    env->DeleteLocalRef(verdictObj);
    env->DeleteLocalRef(verdictCls);
    env->DeleteLocalRef(resultCls);
    return obj;
}

jobject createJavaTrackMetadata(JNIEnv* env, const TrackMetadataNative& meta) {
    jclass cls = env->FindClass("com/flacsentinel/pro/core/model/TrackMetadata");
    if (!cls) return nullptr;

    jmethodID ctor = env->GetMethodID(
        cls,
        "<init>",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;IIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    if (!ctor) return nullptr;

    jstring jTitle = utf8ToJString(env, meta.title);
    jstring jArtist = utf8ToJString(env, meta.artist);
    jstring jAlbum = utf8ToJString(env, meta.album);
    jstring jAlbumArtist = utf8ToJString(env, meta.albumArtist);
    jstring jYear = utf8ToJString(env, meta.year);
    jstring jGenre = utf8ToJString(env, meta.genre);
    jstring jCat = utf8ToJString(env, meta.catalogNumber);
    jstring jLabel = utf8ToJString(env, meta.label);
    jstring jCountry = utf8ToJString(env, meta.country);
    jstring jMbId = utf8ToJString(env, meta.musicBrainzReleaseId);
    jstring jAcoust = utf8ToJString(env, meta.acoustId);
    jstring jLyrics = utf8ToJString(env, meta.lrcLyrics);
    jstring jCover = utf8ToJString(env, meta.coverArtUrl);
    jstring jComment = utf8ToJString(env, meta.comment);

    jobject obj = env->NewObject(
        cls,
        ctor,
        jTitle,
        jArtist,
        jAlbum,
        jAlbumArtist,
        static_cast<jint>(meta.trackNumber),
        static_cast<jint>(meta.totalTracks),
        static_cast<jint>(meta.discNumber),
        jYear,
        jGenre,
        jCat,
        jLabel,
        jCountry,
        jMbId,
        jAcoust,
        jLyrics,
        jCover,
        jComment);

    env->DeleteLocalRef(jTitle);
    env->DeleteLocalRef(jArtist);
    env->DeleteLocalRef(jAlbum);
    env->DeleteLocalRef(jAlbumArtist);
    env->DeleteLocalRef(jYear);
    env->DeleteLocalRef(jGenre);
    env->DeleteLocalRef(jCat);
    env->DeleteLocalRef(jLabel);
    env->DeleteLocalRef(jCountry);
    env->DeleteLocalRef(jMbId);
    env->DeleteLocalRef(jAcoust);
    env->DeleteLocalRef(jLyrics);
    env->DeleteLocalRef(jCover);
    env->DeleteLocalRef(jComment);
    env->DeleteLocalRef(cls);
    return obj;
}

bool extractJavaTrackMetadata(JNIEnv* env, jobject obj, TrackMetadataNative& out) {
    if (!obj) return false;
    jclass cls = env->GetObjectClass(obj);
    if (!cls) return false;

    auto readStrField = [&](const char* name, std::string& dst) {
        jfieldID fid = env->GetFieldID(cls, name, "Ljava/lang/String;");
        if (!fid) return;
        auto jstr = static_cast<jstring>(env->GetObjectField(obj, fid));
        if (jstr) {
            dst = jStringToUtf8(env, jstr);
            env->DeleteLocalRef(jstr);
        }
    };
    auto readIntField = [&](const char* name, int32_t& dst) {
        jfieldID fid = env->GetFieldID(cls, name, "I");
        if (fid) dst = env->GetIntField(obj, fid);
    };

    readStrField("title", out.title);
    readStrField("artist", out.artist);
    readStrField("album", out.album);
    readStrField("albumArtist", out.albumArtist);
    readIntField("trackNumber", out.trackNumber);
    readIntField("totalTracks", out.totalTracks);
    readIntField("discNumber", out.discNumber);
    readStrField("year", out.year);
    readStrField("genre", out.genre);
    readStrField("catalogNumber", out.catalogNumber);
    readStrField("label", out.label);
    readStrField("country", out.country);
    readStrField("musicBrainzReleaseId", out.musicBrainzReleaseId);
    readStrField("acoustId", out.acoustId);
    readStrField("lrcLyrics", out.lrcLyrics);
    readStrField("coverArtUrl", out.coverArtUrl);
    readStrField("comment", out.comment);

    env->DeleteLocalRef(cls);
    return !env->ExceptionCheck();
}

} // namespace

extern "C" {

// ---- Forensic Auditor & Spectrogram ----

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeInitAuditor(
    JNIEnv*, jobject, jint numWorkers) {
    FlacAuditorEngine::instance().init(static_cast<int>(numWorkers));
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeShutdownAuditor(
    JNIEnv*, jobject) {
    FlacAuditorEngine::instance().shutdown();
}

JNIEXPORT jobject JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeAuditFlacFd(
    JNIEnv* env, jobject, jint fd) {
    AuditResultNative res = FlacAuditorEngine::instance().auditFlacFd(static_cast<int>(fd), true);
    return createJavaAuditResult(env, res);
}

JNIEXPORT jobject JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeGenerateSpectrogramFd(
    JNIEnv* env,
    jobject,
    jint fd,
    jint targetTimeBins,
    jint targetFreqBins,
    jintArray outMetaInt4) {
    SpectrogramResultNative res = FlacAuditorEngine::instance().generateSpectrogramFd(
        static_cast<int>(fd),
        static_cast<int>(targetTimeBins),
        static_cast<int>(targetFreqBins),
        true);

    if (!res.data || res.widthBins <= 0 || res.heightBins <= 0) {
        FlacAuditorEngine::freeSpectrogramBuffer(res.data);
        return nullptr;
    }

    if (outMetaInt4 && env->GetArrayLength(outMetaInt4) >= 4) {
        jint meta[4] = {
            static_cast<jint>(res.widthBins),
            static_cast<jint>(res.heightBins),
            static_cast<jint>(res.sampleRate),
            static_cast<jint>(static_cast<uint32_t>(res.durationMs))
        };
        env->SetIntArrayRegion(outMetaInt4, 0, 4, meta);
    }

    const jlong byteSize = static_cast<jlong>(res.widthBins) *
                           static_cast<jlong>(res.heightBins) *
                           static_cast<jlong>(sizeof(float));
    jobject directBuf = env->NewDirectByteBuffer(res.data, byteSize);
    if (!directBuf) {
        FlacAuditorEngine::freeSpectrogramBuffer(res.data);
        return nullptr;
    }
    return directBuf;
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeFreeSpectrogramBuffer(
    JNIEnv* env, jobject, jobject buffer) {
    if (!buffer) return;
    void* ptr = env->GetDirectBufferAddress(buffer);
    if (ptr) {
        FlacAuditorEngine::freeSpectrogramBuffer(static_cast<float*>(ptr));
    }
}

// ---- Chromaprint, TagLib & Lossless CUE Splitter ----

JNIEXPORT jstring JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeComputeChromaprintFd(
    JNIEnv* env, jobject, jint fd, jint maxSeconds) {
    auto fp = FlacMetadataTagEngine::computeChromaprintFd(
        static_cast<int>(fd), static_cast<int>(maxSeconds), true);
    if (!fp.has_value()) return nullptr;
    return utf8ToJString(env, *fp);
}

JNIEXPORT jobject JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeReadFlacTagsFd(
    JNIEnv* env, jobject, jint fd) {
    auto meta = FlacMetadataTagEngine::readFlacTagsFd(static_cast<int>(fd), true);
    if (!meta.has_value()) return nullptr;
    return createJavaTrackMetadata(env, *meta);
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeWriteFlacTagsFd(
    JNIEnv* env, jobject, jint fd, jobject metadata) {
    TrackMetadataNative nativeMeta;
    if (!extractJavaTrackMetadata(env, metadata, nativeMeta)) {
        if (fd >= 0) ::close(static_cast<int>(fd));
        return JNI_FALSE;
    }
    bool ok = FlacMetadataTagEngine::writeFlacTagsFd(static_cast<int>(fd), nativeMeta, true);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeSplitFlacTrackFd(
    JNIEnv* env,
    jobject,
    jint srcFd,
    jint dstFd,
    jlong startSample,
    jlong endSample,
    jobject metadata) {
    TrackMetadataNative nativeMeta;
    if (!extractJavaTrackMetadata(env, metadata, nativeMeta)) {
        if (srcFd >= 0) ::close(static_cast<int>(srcFd));
        if (dstFd >= 0) ::close(static_cast<int>(dstFd));
        return JNI_FALSE;
    }
    bool ok = FlacMetadataTagEngine::splitFlacTrackFd(
        static_cast<int>(srcFd),
        static_cast<int>(dstFd),
        static_cast<int64_t>(startSample),
        static_cast<int64_t>(endSample),
        nativeMeta,
        true);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeExtractFlacArtworkFd(
    JNIEnv* env, jobject, jint fd) {
    if (fd < 0) return nullptr;
    auto art = FlacMetadataTagEngine::extractFlacArtworkFd(static_cast<int>(fd), true);
    if (!art.has_value() || art->empty()) return nullptr;
    const jsize len = static_cast<jsize>(art->size());
    jbyteArray arr = env->NewByteArray(len);
    if (!arr) return nullptr;
    env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(art->data()));
    return arr;
}

// ---- Bit-Perfect Player & USB UAC2 / Oboe Engine ----

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeInitPlayer(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().init();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeShutdownPlayer(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().shutdown();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeConfigureBitPerfectOutput(
    JNIEnv* env,
    jobject,
    jboolean usbConnected,
    jboolean halBitPerfectActive,
    jboolean usbPermissionGranted,
    jint usbFd,
    jint outputDeviceId,
    jint sampleRate,
    jint bitDepth,
    jint androidEncoding,
    jstring dacName) {
    const std::string name = jStringToUtf8(env, dacName);
    BitPerfectPlayerEngine::instance().configureBitPerfectOutput(
        usbConnected == JNI_TRUE,
        halBitPerfectActive == JNI_TRUE,
        usbPermissionGranted == JNI_TRUE,
        static_cast<int32_t>(usbFd),
        static_cast<int32_t>(outputDeviceId),
        static_cast<int32_t>(sampleRate),
        static_cast<int32_t>(bitDepth),
        static_cast<int32_t>(androidEncoding),
        name);
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeSetDefaultStartupVolumePercent(
    JNIEnv*, jobject, jint percent) {
    BitPerfectPlayerEngine::instance().setDefaultStartupVolumePercent(static_cast<int32_t>(percent));
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeLoadTrackFd(
    JNIEnv*,
    jobject,
    jint fd,
    jlong startSample,
    jlong endSample,
    jfloat lufsNormalizeGainDb,
    jboolean isSlotB) {
    bool ok = BitPerfectPlayerEngine::instance().loadTrackFd(
        static_cast<int>(fd),
        static_cast<int64_t>(startSample),
        static_cast<int64_t>(endSample),
        lufsNormalizeGainDb,
        isSlotB == JNI_TRUE);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeLoadAndPlay(
    JNIEnv*,
    jobject,
    jint fd) {
    return BitPerfectPlayerEngine::instance().loadAndPlay(static_cast<int>(fd))
        ? JNI_TRUE
        : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeQueueGaplessNextFd(
    JNIEnv*,
    jobject,
    jint fd,
    jlong startSample,
    jlong endSample,
    jfloat lufsNormalizeGainDb) {
    bool ok = BitPerfectPlayerEngine::instance().queueGaplessNextFd(
        static_cast<int>(fd),
        static_cast<int64_t>(startSample),
        static_cast<int64_t>(endSample),
        lufsNormalizeGainDb);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeSetActiveAbSlot(
    JNIEnv*, jobject, jboolean useSlotB, jfloat targetGainDb) {
    BitPerfectPlayerEngine::instance().setActiveAbSlot(useSlotB == JNI_TRUE, targetGainDb);
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeStartStreamSession(
    JNIEnv*, jobject, jlong totalBytes, jfloat lufsNormalizeGainDb) {
    return BitPerfectPlayerEngine::instance().startStreamSession(
        static_cast<int64_t>(totalBytes), lufsNormalizeGainDb) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativePushStreamChunk(
    JNIEnv* env, jobject, jbyteArray data, jint length) {
    if (!data || length <= 0) return 0;
    const jsize arrLen = env->GetArrayLength(data);
    const jint copyLen = std::min(length, arrLen);
    if (copyLen <= 0) return 0;

    std::array<uint8_t, 65536> stackBuf{};
    std::vector<uint8_t> heapBuf;
    uint8_t* ptr = stackBuf.data();
    if (static_cast<size_t>(copyLen) > stackBuf.size()) {
        heapBuf.resize(static_cast<size_t>(copyLen));
        ptr = heapBuf.data();
    }
    env->GetByteArrayRegion(data, 0, copyLen, reinterpret_cast<jbyte*>(ptr));
    return static_cast<jint>(BitPerfectPlayerEngine::instance().pushStreamChunk(ptr, copyLen));
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeEndStreamSession(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().endStreamSession();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativePlay(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().play();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativePause(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().pause();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeStop(JNIEnv*, jobject) {
    BitPerfectPlayerEngine::instance().stop();
}

JNIEXPORT void JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeSeekToSample(
    JNIEnv*, jobject, jlong sampleFrame) {
    BitPerfectPlayerEngine::instance().seekToSample(static_cast<int64_t>(sampleFrame));
}

JNIEXPORT jboolean JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativePollPlaybackTelemetry(
    JNIEnv* env,
    jobject,
    jintArray outInts,
    jlongArray outLongs,
    jfloatArray outFloats,
    jfloatArray outFftBins512) {
    PlaybackTelemetryNative t{};
    std::array<float, 512> fftBins{};
    const bool hasFftArr = (outFftBins512 != nullptr && env->GetArrayLength(outFftBins512) >= 512);

    if (!BitPerfectPlayerEngine::instance().pollTelemetry(t, hasFftArr ? fftBins.data() : nullptr)) {
        return JNI_FALSE;
    }

    if (outInts && env->GetArrayLength(outInts) >= 16) {
        jint ints[16] = {
            t.isPlaying,
            t.sampleRate,
            t.bitDepth,
            t.channels,
            t.bitrateKbps,
            t.activeTier,
            t.dacLocked,
            t.hwVolumeSupported,
            t.sourceMd5Verified,
            t.activeSlotIsB,
            t.dspBypassed,
            t.oboeExclusive,
            t.oboeFormatCode,
            t.oboeSampleRate,
            t.oboeFramesPerBurst,
            t.halMixerBitPerfect
        };
        env->SetIntArrayRegion(outInts, 0, 16, ints);
    } else if (outInts && env->GetArrayLength(outInts) >= 12) {
        jint ints[12] = {
            t.isPlaying,
            t.sampleRate,
            t.bitDepth,
            t.channels,
            t.bitrateKbps,
            t.activeTier,
            t.dacLocked,
            t.hwVolumeSupported,
            t.sourceMd5Verified,
            t.activeSlotIsB,
            t.dspBypassed,
            t.oboeExclusive
        };
        env->SetIntArrayRegion(outInts, 0, 12, ints);
    }

    if (outLongs && env->GetArrayLength(outLongs) >= 6) {
        jlong longs[6] = {
            static_cast<jlong>(t.positionMs),
            static_cast<jlong>(t.durationMs),
            static_cast<jlong>(t.positionSamples),
            static_cast<jlong>(t.totalSamples),
            static_cast<jlong>(t.gaplessTransitionSeq),
            static_cast<jlong>(t.naturalEofSeq)
        };
        env->SetLongArrayRegion(outLongs, 0, 6, longs);
    } else if (outLongs && env->GetArrayLength(outLongs) >= 4) {
        jlong longs[4] = {
            static_cast<jlong>(t.positionMs),
            static_cast<jlong>(t.durationMs),
            static_cast<jlong>(t.positionSamples),
            static_cast<jlong>(t.totalSamples)
        };
        env->SetLongArrayRegion(outLongs, 0, 4, longs);
    }

    if (outFloats && env->GetArrayLength(outFloats) >= 6) {
        jfloat floats[6] = {
            t.bufferHealthPct,
            t.truePeakLeftDbtp,
            t.truePeakRightDbtp,
            t.hardwareVolumeDb,
            t.lufsNormalizeGainDb,
            0.0f
        };
        env->SetFloatArrayRegion(outFloats, 0, 6, floats);
    }

    if (hasFftArr) {
        env->SetFloatArrayRegion(outFftBins512, 0, 512, fftBins.data());
    }

    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_com_flacsentinel_pro_core_jni_NativeAudioBridge_nativeGetAttachedDacName(
    JNIEnv* env, jobject) {
    return utf8ToJString(env, BitPerfectPlayerEngine::instance().getAttachedDacName());
}

} // extern "C"
