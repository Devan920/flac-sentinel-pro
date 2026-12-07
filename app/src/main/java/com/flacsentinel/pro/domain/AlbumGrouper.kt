package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.model.AlbumUiModel
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackUiModel
import java.util.Locale

/**
 * Intelligent album analyzer & grouper:
 * - Normalizes album names and merges multi-disc subfolders (`Disc 1`, `CD 2`) seamlessly.
 * - Falls back to parent folder name when `ALBUM` tags are absent instead of collapsing everything
 *   into one "Unknown Album".
 * - Prevents duplicate album cards caused by differing featuring track artists when `ALBUMARTIST` or
 *   normalized album folder roots match.
 * - Strictly orders tracks inside each album by `discNumber -> trackNumber -> title`.
 */
object AlbumGrouper {

    private val DISC_SUFFIX_REGEX = Regex(
        """(?i)\s*(?:[\(\[\-–—]\s*(?:disc|disk|cd)\s*\d+\s*[\)\]]?|(?:disc|disk|cd)\s*\d+)\s*$"""
    )
    private val DISC_FOLDER_REGEX = Regex("""(?i)^(?:cd|disc|disk)\s*0*(\d+)$""")
    private val DISC_NUMBER_EXTRACT_REGEX = Regex("""(?i)(?:disc|disk|cd)\s*0*(\d+)""")

    fun groupAlbums(tracks: List<TrackUiModel>, smartGrouping: Boolean = true): List<AlbumUiModel> {
        if (tracks.isEmpty()) return emptyList()

        val grouped = if (!smartGrouping) {
            tracks.groupBy { track ->
                val rawAlbum = track.album.takeIf { it.isNotBlank() && !it.equals("Unknown Album", ignoreCase = true) }
                    ?: extractFolderDisplayName(track.relativePath).ifBlank { "Single Tracks" }
                val rawArtist = track.albumArtist.ifBlank { track.artist.ifBlank { "Unknown Artist" } }
                "${rawAlbum.lowercase(Locale.US)}||${rawArtist.lowercase(Locale.US)}"
            }
        } else {
            groupSmartly(tracks)
        }

        return grouped.entries.map { (key, albumTracks) ->
            val sortedTracks = albumTracks.sortedWith(
                compareBy<TrackUiModel>(
                    { inferEffectiveDiscNumber(it) },
                    { if (it.trackNumber > 0) it.trackNumber else Int.MAX_VALUE },
                    { it.title.lowercase(Locale.US) },
                    { it.fileName.lowercase(Locale.US) }
                )
            )
            val rep = sortedTracks.first()
            val displayTitle = sortedTracks
                .mapNotNull { normalizeAlbumTitle(it.album, it.relativePath).takeIf(String::isNotBlank) }
                .firstOrNull()
                ?: rep.album.ifBlank { "Unknown Album" }

            val resolvedAlbumArtist = resolveAlbumArtist(sortedTracks)
            val year = sortedTracks.mapNotNull { it.year.trim().takeIf(String::isNotBlank) }
                .maxOrNull()
                .orEmpty()
            val coverArtUri = sortedTracks.firstOrNull { it.coverArtUri.isNotBlank() }?.coverArtUri.orEmpty()
            val maxSr = sortedTracks.maxOfOrNull { it.sampleRate } ?: 0
            val maxBps = sortedTracks.maxOfOrNull { it.bitDepth } ?: 0
            val primaryCodec = sortedTracks
                .mapNotNull { it.codec.trim().takeIf(String::isNotBlank) }
                .groupingBy { it }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key
                ?: "FLAC"
            val verified = sortedTracks.count { it.verdict == AuditVerdict.VERIFIED_LOSSLESS }

            AlbumUiModel(
                albumKey = key,
                title = displayTitle,
                albumArtist = resolvedAlbumArtist,
                year = year,
                coverArtUri = coverArtUri,
                trackCount = sortedTracks.size,
                totalDurationMs = sortedTracks.sumOf { it.durationMs.coerceAtLeast(0L) },
                maxSampleRate = maxSr,
                maxBitDepth = maxBps,
                primaryCodec = primaryCodec,
                verifiedCount = verified,
                tracks = sortedTracks
            )
        }.sortedWith(
            compareBy<AlbumUiModel>(
                { it.title.lowercase(Locale.US) },
                { it.albumArtist.lowercase(Locale.US) }
            )
        )
    }

    private fun groupSmartly(tracks: List<TrackUiModel>): Map<String, List<TrackUiModel>> {
        // First pass: detect common folder roots where album names match cleanly so featuring artists merge
        val buckets = LinkedHashMap<String, MutableList<TrackUiModel>>()
        for (track in tracks) {
            val baseAlbum = normalizeAlbumTitle(track.album, track.relativePath)
            val normTitleKey = baseAlbum.lowercase(Locale.US)
                .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
                .trim()
            val rootFolder = normalizeAlbumFolderRoot(track.relativePath).lowercase(Locale.US)
            val normArtist = normalizePrimaryArtist(
                track.albumArtist.ifBlank { "" }
            ).lowercase(Locale.US)

            val groupKey = when {
                normArtist.isNotBlank() && normTitleKey.isNotBlank() ->
                    "album::$normTitleKey::$normArtist"
                normTitleKey.isNotBlank() && rootFolder.isNotBlank() ->
                    "folder_album::$rootFolder::$normTitleKey"
                normTitleKey.isNotBlank() ->
                    "title::$normTitleKey::${normalizePrimaryArtist(track.artist).lowercase(Locale.US)}"
                else ->
                    "folder::${rootFolder.ifBlank { track.id.toString() }}"
            }
            buckets.getOrPut(groupKey) { mutableListOf() }.add(track)
        }
        return buckets
    }

    internal fun normalizeAlbumTitle(rawAlbum: String, relativePath: String): String {
        val cleaned = rawAlbum.trim()
        if (cleaned.isNotBlank() && !cleaned.equals("Unknown Album", ignoreCase = true)) {
            val stripped = DISC_SUFFIX_REGEX.replace(cleaned, "").trim()
            return stripped.ifBlank { cleaned }
        }
        return extractFolderDisplayName(relativePath).ifBlank { "Unknown Album" }
    }

    internal fun inferEffectiveDiscNumber(track: TrackUiModel): Int {
        if (track.discNumber > 1) return track.discNumber
        val folderDisc = extractDiscNumberFromPath(track.relativePath)
        if (folderDisc > 1) return folderDisc
        val albumMatch = DISC_NUMBER_EXTRACT_REGEX.find(track.album)
        val albumDisc = albumMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        return maxOf(1, track.discNumber, albumDisc)
    }

    private fun resolveAlbumArtist(tracks: List<TrackUiModel>): String {
        val explicitAlbumArtists = tracks
            .map { it.albumArtist.trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
        if (explicitAlbumArtists.isNotEmpty()) {
            return explicitAlbumArtists.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?: explicitAlbumArtists.first()
        }

        val trackArtists = tracks
            .map { normalizePrimaryArtist(it.artist) }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
        if (trackArtists.isEmpty()) return "Unknown Artist"

        val counts = trackArtists.groupingBy { it.lowercase(Locale.US) }.eachCount()
        val distinctArtists = trackArtists.distinctBy { it.lowercase(Locale.US) }
        if (distinctArtists.size == 1) return distinctArtists.first()

        // If one primary artist dominates (>50% of tracks), choose it instead of "Various Artists"
        val topEntry = counts.maxByOrNull { it.value }
        if (topEntry != null && topEntry.value * 2 > tracks.size) {
            return distinctArtists.firstOrNull { it.equals(topEntry.key, ignoreCase = true) }
                ?: distinctArtists.first()
        }
        return "Various Artists"
    }

    private fun normalizePrimaryArtist(rawArtist: String): String {
        val trimmed = rawArtist.trim()
        if (trimmed.isBlank()) return ""
        return trimmed
            .replace(Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.*$"""), "")
            .trim()
            .ifBlank { trimmed }
    }

    private fun extractFolderDisplayName(relativePath: String): String {
        val segments = relativePath.replace('\\', '/')
            .trim('/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.size <= 1) return ""
        val parent = segments[segments.lastIndex - 1]
        return if (DISC_FOLDER_REGEX.matches(parent) && segments.size >= 3) {
            segments[segments.lastIndex - 2]
        } else {
            parent
        }
    }

    private fun normalizeAlbumFolderRoot(relativePath: String): String {
        val segments = relativePath.replace('\\', '/')
            .trim('/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.size <= 1) return ""
        val dirSegments = segments.dropLast(1).toMutableList()
        while (dirSegments.isNotEmpty() && DISC_FOLDER_REGEX.matches(dirSegments.last())) {
            dirSegments.removeAt(dirSegments.lastIndex)
        }
        return dirSegments.joinToString("/")
    }

    private fun extractDiscNumberFromPath(relativePath: String): Int {
        val segments = relativePath.replace('\\', '/')
            .trim('/')
            .split('/')
            .filter { it.isNotBlank() }
        if (segments.size <= 1) return 1
        val parent = segments[segments.lastIndex - 1]
        val match = DISC_FOLDER_REGEX.matchEntire(parent) ?: return 1
        return match.groupValues.getOrNull(1)?.toIntOrNull() ?: 1
    }
}
