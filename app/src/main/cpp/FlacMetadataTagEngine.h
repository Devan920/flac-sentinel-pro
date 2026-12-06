#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <vector>

namespace flacsentinel {

struct TrackMetadataNative {
    std::string title;
    std::string artist;
    std::string album;
    std::string albumArtist;
    int32_t trackNumber = 0;
    int32_t totalTracks = 0;
    int32_t discNumber = 1;
    std::string year;
    std::string genre;
    std::string catalogNumber;
    std::string label;
    std::string country;
    std::string musicBrainzReleaseId;
    std::string acoustId;
    std::string lrcLyrics;
    std::string coverArtUrl;
    std::string comment;
};

class FlacMetadataTagEngine {
public:
    /**
     * Computes Chromaprint acoustic fingerprint from FLAC fd up to maxSeconds.
     * Takes ownership of fd when closeFd == true.
     */
    static std::optional<std::string> computeChromaprintFd(
        int fd, int maxSeconds = 120, bool closeFd = true);

    /**
     * Reads FLAC Vorbis comments via custom TagLib::IOStream over POSIX fd.
     * Takes ownership of fd when closeFd == true.
     */
    static std::optional<TrackMetadataNative> readFlacTagsFd(
        int fd, bool closeFd = true);

    /**
     * Writes FLAC Vorbis comments in-place via custom TagLib::IOStream over POSIX fd.
     * Takes ownership of fd when closeFd == true.
     */
    static bool writeFlacTagsFd(
        int fd, const TrackMetadataNative& metadata, bool closeFd = true);

    /**
     * Losslessly extracts sample range [startSample, endSample) from srcFd into dstFd
     * with fresh verified STREAMINFO MD5 and full Vorbis comment metadata.
     * Takes ownership of srcFd and dstFd when closeFds == true.
     */
    static bool splitFlacTrackFd(
        int srcFd,
        int dstFd,
        int64_t startSample,
        int64_t endSample,
        const TrackMetadataNative& metadata,
        bool closeFds = true);

    /**
     * Extracts embedded FLAC__METADATA_TYPE_PICTURE artwork (preferring Front Cover) from fd.
     * Takes ownership of fd when closeFd == true.
     */
    static std::optional<std::vector<uint8_t>> extractFlacArtworkFd(
        int fd, bool closeFd = true);
};

} // namespace flacsentinel
