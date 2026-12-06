package com.flacsentinel.pro.domain

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.DocumentsContract
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackMetadata
import com.flacsentinel.pro.data.local.EnrichmentQueueEntity
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.data.local.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Acoustic fingerprinting (Chromaprint), AcoustID + MusicBrainz + Cover Art Archive + LRCLIB
 * metadata enrichment with offline Room retry queueing, plus batch TagLib Vorbis tag writing
 * and SAF filename normalization.
 */
class MetadataEnrichmentManager(
    private val context: Context,
    private val database: FlacSentinelDatabase,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    @Volatile var acoustIdClientKey: String = DEFAULT_ACOUSTID_CLIENT_ID
) : MetadataEnrichmentController {

    private val appContext = context.applicationContext
    private val libraryDao = database.libraryDao()
    private val queueDao = database.enrichmentQueueDao()
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var lastMusicBrainzRequestMs = 0L

    override val pendingQueueCount: Flow<Int> =
        queueDao.observeQueue().map { it.size }

    override suspend fun fingerprintAndEnqueueTrack(trackId: Long): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val track = libraryDao.getTrackById(trackId)
                    ?: throw IllegalArgumentException("Track not found: $trackId")
                if (!NativeAudioBridge.isNativeLoaded) {
                    throw IllegalStateException("Native Chromaprint engine is not loaded")
                }

                val cleanUri = Uri.parse(track.documentUri.substringBefore('#'))
                val fingerprint = appContext.contentResolver.openFileDescriptor(cleanUri, "r")?.use { pfd ->
                    NativeAudioBridge.nativeComputeChromaprintFd(pfd.detachFd(), MAX_FINGERPRINT_SECONDS)
                }?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Chromaprint generation failed for ${track.fileName}")

                libraryDao.upsertTrack(track.copy(chromaprint = fingerprint))

                val durationSec = ((track.durationMs + 500L) / 1000L).toInt().coerceAtLeast(1)
                queueDao.enqueue(
                    EnrichmentQueueEntity(
                        trackId = track.id,
                        chromaprint = fingerprint,
                        durationSec = durationSec,
                        attempts = 0,
                        lastError = null,
                        queuedAtMs = System.currentTimeMillis()
                    )
                )
                fingerprint
            }
        }

    override suspend fun processOfflineEnrichmentQueue(): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!isNetworkAvailable()) {
                    throw IOException("Network offline; enrichment queue preserved for retry")
                }

                val batch = queueDao.getPendingBatch(limit = 20)
                var processedCount = 0

                for (item in batch) {
                    val track = libraryDao.getTrackById(item.trackId)
                    if (track == null) {
                        queueDao.removeByTrackId(item.trackId)
                        continue
                    }

                    try {
                        val enriched = fetchMetadataForTrack(track, item)
                        if (enriched != null) {
                            libraryDao.upsertTrack(enriched)
                        }
                        queueDao.removeByTrackId(item.trackId)
                        processedCount++
                    } catch (e: RateLimitException) {
                        queueDao.markFailed(item.trackId, e.message ?: "HTTP rate limited")
                        delay(2000L)
                    } catch (e: IOException) {
                        queueDao.markFailed(item.trackId, e.message ?: "Network error")
                    } catch (e: Exception) {
                        queueDao.markFailed(item.trackId, e.message ?: "Enrichment error")
                    }
                }
                processedCount
            }
        }

    override suspend fun applyBatchTagsAndNormalizeFilenames(
        trackIds: List<Long>,
        metadataOverride: TrackMetadata?,
        renamePattern: String
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            var updatedCount = 0

            for (trackId in trackIds) {
                val track = libraryDao.getTrackById(trackId) ?: continue
                val mergedMeta = mergeMetadata(track, metadataOverride)

                if (track.isCueVirtualTrack) {
                    // Virtual CUE tracks share an image FLAC; update Room tags cleanly without mangling shared file
                    libraryDao.upsertTrack(
                        track.withMergedMetadata(
                            meta = mergedMeta,
                            newDocumentUri = track.documentUri,
                            newFileName = track.fileName,
                            newRelativePath = track.relativePath,
                            newSize = track.fileSizeBytes,
                            newLastModified = track.lastModifiedMs,
                            newHeaderHash = track.headerHash
                        )
                    )
                    updatedCount++
                    continue
                }

                var currentUri = Uri.parse(track.documentUri)
                var currentFileName = track.fileName
                var currentRelPath = track.relativePath

                if (NativeAudioBridge.isNativeLoaded) {
                    val pfd = appContext.contentResolver.openFileDescriptor(currentUri, "rw")
                        ?: throw IOException("Cannot open file for writing tags: ${track.fileName}")
                    val wrote = pfd.use {
                        NativeAudioBridge.nativeWriteFlacTagsFd(it.detachFd(), mergedMeta)
                    }
                    if (!wrote) {
                        throw IOException("TagLib failed writing tags to ${track.fileName}")
                    }
                }

                if (renamePattern.isNotBlank()) {
                    val targetName = formatNormalizedFilename(renamePattern, mergedMeta, currentFileName)
                    if (targetName.isNotBlank() && targetName != currentFileName) {
                        val renamedUri = runCatching {
                            DocumentsContract.renameDocument(appContext.contentResolver, currentUri, targetName)
                        }.getOrNull()
                        if (renamedUri != null) {
                            currentUri = renamedUri
                            currentFileName = queryDisplayName(renamedUri) ?: targetName
                            val parentRel = currentRelPath.substringBeforeLast('/', "")
                            currentRelPath = if (parentRel.isEmpty()) currentFileName else "$parentRel/$currentFileName"
                        }
                    }
                }

                val (newSize, newMod) = querySizeAndModified(currentUri, track.fileSizeBytes, track.lastModifiedMs)
                val newHeaderHash = computeHeaderSha256Hex(currentUri).ifBlank { track.headerHash }

                libraryDao.upsertTrack(
                    track.withMergedMetadata(
                        meta = mergedMeta,
                        newDocumentUri = currentUri.toString(),
                        newFileName = currentFileName,
                        newRelativePath = currentRelPath,
                        newSize = newSize,
                        newLastModified = newMod,
                        newHeaderHash = newHeaderHash
                    )
                )
                updatedCount++
            }
            updatedCount
        }
    }

    private suspend fun fetchMetadataForTrack(
        track: TrackEntity,
        queueItem: EnrichmentQueueEntity
    ): TrackEntity? {
        val acoustHit = queryAcoustId(queueItem.chromaprint, queueItem.durationSec)
        val mbDetails = acoustHit?.releaseId?.takeIf { it.isNotBlank() }?.let { releaseId ->
            queryMusicBrainzRelease(releaseId, acoustHit.recordingId)
        }

        val resolvedTitle = mbDetails?.trackTitle?.ifBlank { null }
            ?: acoustHit?.recordingTitle?.ifBlank { null }
            ?: track.title
        val resolvedArtist = mbDetails?.trackArtist?.ifBlank { null }
            ?: acoustHit?.artistName?.ifBlank { null }
            ?: track.artist
        val resolvedAlbum = mbDetails?.albumTitle?.ifBlank { null }
            ?: acoustHit?.releaseTitle?.ifBlank { null }
            ?: track.album
        val resolvedDurationSec = ((track.durationMs + 500L) / 1000L).toInt()

        var resolvedCoverUri = track.coverArtUri
        val mbReleaseId = acoustHit?.releaseId.orEmpty().ifBlank { track.musicBrainzReleaseId }
        if (resolvedCoverUri.isBlank() && mbReleaseId.isNotBlank()) {
            resolvedCoverUri = fetchAndCacheCoverArt(mbReleaseId).orEmpty()
        }

        var resolvedLyrics = track.lrcLyrics
        if (resolvedLyrics.isBlank() && resolvedTitle.isNotBlank() && resolvedArtist.isNotBlank()) {
            resolvedLyrics = fetchLrclibLyrics(
                artist = resolvedArtist,
                title = resolvedTitle,
                album = resolvedAlbum,
                durationSec = resolvedDurationSec
            ).orEmpty()
        }

        val newVerdict = if (track.verdict == AuditVerdict.UNTAGGED.name &&
            resolvedTitle.isNotBlank() &&
            resolvedArtist.isNotBlank()
        ) {
            AuditVerdict.VERIFIED_LOSSLESS.name
        } else {
            track.verdict
        }

        return track.copy(
            title = resolvedTitle,
            artist = resolvedArtist,
            album = resolvedAlbum,
            albumArtist = mbDetails?.albumArtist?.ifBlank { null } ?: track.albumArtist,
            trackNumber = mbDetails?.trackNumber?.takeIf { it > 0 } ?: track.trackNumber,
            totalTracks = mbDetails?.totalTracks?.takeIf { it > 0 } ?: track.totalTracks,
            discNumber = mbDetails?.discNumber?.takeIf { it > 0 } ?: track.discNumber,
            year = mbDetails?.year?.ifBlank { null } ?: track.year,
            label = mbDetails?.label?.ifBlank { null } ?: track.label,
            catalogNumber = mbDetails?.catalogNumber?.ifBlank { null } ?: track.catalogNumber,
            country = mbDetails?.country?.ifBlank { null } ?: track.country,
            musicBrainzReleaseId = mbReleaseId,
            acoustId = acoustHit?.acoustId?.ifBlank { null } ?: track.acoustId,
            coverArtUri = resolvedCoverUri,
            lrcLyrics = resolvedLyrics,
            verdict = newVerdict
        )
    }

    private data class AcoustIdMatch(
        val acoustId: String,
        val recordingId: String,
        val recordingTitle: String,
        val artistName: String,
        val releaseId: String,
        val releaseTitle: String
    )

    private fun queryAcoustId(fingerprint: String, durationSec: Int): AcoustIdMatch? {
        val url = "https://api.acoustid.org/v2/lookup".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("client", acoustIdClientKey)
            .addQueryParameter("meta", "recordings+releases+compress")
            .addQueryParameter("duration", durationSec.toString())
            .addQueryParameter("fingerprint", fingerprint)
            .build()

        val body = executeGetString(url.toString()) ?: return null
        val root = json.parseToJsonElement(body).jsonObject
        val status = root["status"]?.jsonPrimitive?.contentOrNull
        if (status != "ok") return null

        val bestResult = root["results"]?.jsonArray
            ?.maxByOrNull { it.jsonObject["score"]?.jsonPrimitive?.doubleOrNull ?: 0.0 }
            ?.jsonObject ?: return null

        val acoustId = bestResult["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val recording = bestResult["recordings"]?.jsonArray?.firstOrNull()?.jsonObject
        val recordingId = recording?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
        val recordingTitle = recording?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()
        val artistName = recording?.get("artists")?.jsonArray
            ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
            ?.joinToString(", ")
            .orEmpty()

        val release = recording?.get("releases")?.jsonArray?.firstOrNull()?.jsonObject
        val releaseId = release?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty()
        val releaseTitle = release?.get("title")?.jsonPrimitive?.contentOrNull.orEmpty()

        return AcoustIdMatch(
            acoustId = acoustId,
            recordingId = recordingId,
            recordingTitle = recordingTitle,
            artistName = artistName,
            releaseId = releaseId,
            releaseTitle = releaseTitle
        )
    }

    private data class MusicBrainzReleaseInfo(
        val albumTitle: String,
        val albumArtist: String,
        val year: String,
        val country: String,
        val label: String,
        val catalogNumber: String,
        val trackTitle: String,
        val trackArtist: String,
        val trackNumber: Int,
        val totalTracks: Int,
        val discNumber: Int
    )

    private suspend fun queryMusicBrainzRelease(
        releaseId: String,
        recordingId: String
    ): MusicBrainzReleaseInfo? {
        val elapsed = System.currentTimeMillis() - lastMusicBrainzRequestMs
        if (elapsed < MUSICBRAINZ_RATE_LIMIT_MS) {
            delay(MUSICBRAINZ_RATE_LIMIT_MS - elapsed)
        }
        lastMusicBrainzRequestMs = System.currentTimeMillis()

        val url = "https://musicbrainz.org/ws/2/release/$releaseId" +
            "?inc=recordings+labels+artist-credits&fmt=json"
        val body = executeGetString(url) ?: return null
        val root = json.parseToJsonElement(body).jsonObject

        val albumTitle = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val rawDate = root["date"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val year = rawDate.take(4)
        val country = root["country"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val albumArtist = extractArtistCredit(root["artist-credit"])

        val labelEntry = root["label-info"]?.jsonArray?.firstOrNull()?.jsonObject
        val catalogNumber = labelEntry?.get("catalog-number")?.jsonPrimitive?.contentOrNull.orEmpty()
        val label = labelEntry?.get("label")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()

        var trackTitle = ""
        var trackArtist = ""
        var trackNumber = 0
        var totalTracks = 0
        var discNumber = 1

        val mediaArray = root["media"]?.jsonArray
        if (mediaArray != null) {
            for (mediumEl in mediaArray) {
                val medium = mediumEl.jsonObject
                val mediumPos = medium["position"]?.jsonPrimitive?.intOrNull ?: 1
                val tracks = medium["tracks"]?.jsonArray ?: continue
                val matched = tracks.firstOrNull { tr ->
                    val recId = tr.jsonObject["recording"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                    recId == recordingId
                }?.jsonObject
                if (matched != null) {
                    discNumber = mediumPos
                    totalTracks = medium["track-count"]?.jsonPrimitive?.intOrNull ?: tracks.size
                    trackNumber = matched["position"]?.jsonPrimitive?.intOrNull
                        ?: matched["number"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                        ?: 0
                    trackTitle = matched["title"]?.jsonPrimitive?.contentOrNull
                        ?: matched["recording"]?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
                        ?: ""
                    trackArtist = extractArtistCredit(matched["artist-credit"])
                        .ifBlank { extractArtistCredit(matched["recording"]?.jsonObject?.get("artist-credit")) }
                    break
                }
            }
        }

        return MusicBrainzReleaseInfo(
            albumTitle = albumTitle,
            albumArtist = albumArtist,
            year = year,
            country = country,
            label = label,
            catalogNumber = catalogNumber,
            trackTitle = trackTitle,
            trackArtist = trackArtist,
            trackNumber = trackNumber,
            totalTracks = totalTracks,
            discNumber = discNumber
        )
    }

    private fun extractArtistCredit(element: JsonElement?): String {
        val arr = (element as? JsonArray) ?: return ""
        return buildString {
            for (item in arr) {
                val obj = item as? JsonObject ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
                    ?: ""
                val joinPhrase = obj["joinphrase"]?.jsonPrimitive?.contentOrNull ?: ""
                append(name)
                append(joinPhrase)
            }
        }.trim()
    }

    private fun fetchAndCacheCoverArt(releaseId: String): String? {
        val coversDir = File(appContext.cacheDir, "covers").apply { mkdirs() }
        val targetFile = File(coversDir, "mb_${releaseId}.jpg")
        if (targetFile.exists() && targetFile.length() > 0L) {
            return Uri.fromFile(targetFile).toString()
        }

        val url = "https://coverartarchive.org/release/$releaseId/front-1200"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bytes = response.body?.bytes() ?: return null
                if (bytes.isEmpty()) return null
                targetFile.writeBytes(bytes)
                Uri.fromFile(targetFile).toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchLrclibLyrics(
        artist: String,
        title: String,
        album: String,
        durationSec: Int
    ): String? {
        val builder = "https://lrclib.net/api/get".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("artist_name", artist)
            .addQueryParameter("track_name", title)
        if (album.isNotBlank()) {
            builder.addQueryParameter("album_name", album)
        }
        if (durationSec > 0) {
            builder.addQueryParameter("duration", durationSec.toString())
        }

        val body = executeGetString(builder.build().toString()) ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun executeGetString(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            if (response.code == 429 || response.code == 503) {
                throw RateLimitException("HTTP ${response.code} from ${request.url.host}")
            }
            if (response.code == 404) return null
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code} from ${request.url.host}")
            }
            return response.body?.string()
        }
    }

    private fun mergeMetadata(track: TrackEntity, override: TrackMetadata?): TrackMetadata {
        if (override == null) {
            return TrackMetadata(
                title = track.title,
                artist = track.artist,
                album = track.album,
                albumArtist = track.albumArtist,
                trackNumber = track.trackNumber,
                totalTracks = track.totalTracks,
                discNumber = track.discNumber,
                year = track.year,
                genre = track.genre,
                catalogNumber = track.catalogNumber,
                label = track.label,
                country = track.country,
                musicBrainzReleaseId = track.musicBrainzReleaseId,
                acoustId = track.acoustId,
                lrcLyrics = track.lrcLyrics,
                coverArtUrl = track.coverArtUri
            )
        }
        return TrackMetadata(
            title = override.title.ifBlank { track.title },
            artist = override.artist.ifBlank { track.artist },
            album = override.album.ifBlank { track.album },
            albumArtist = override.albumArtist.ifBlank { track.albumArtist },
            trackNumber = if (override.trackNumber > 0) override.trackNumber else track.trackNumber,
            totalTracks = if (override.totalTracks > 0) override.totalTracks else track.totalTracks,
            discNumber = if (override.discNumber > 0) override.discNumber else track.discNumber,
            year = override.year.ifBlank { track.year },
            genre = override.genre.ifBlank { track.genre },
            catalogNumber = override.catalogNumber.ifBlank { track.catalogNumber },
            label = override.label.ifBlank { track.label },
            country = override.country.ifBlank { track.country },
            musicBrainzReleaseId = override.musicBrainzReleaseId.ifBlank { track.musicBrainzReleaseId },
            acoustId = override.acoustId.ifBlank { track.acoustId },
            lrcLyrics = override.lrcLyrics.ifBlank { track.lrcLyrics },
            coverArtUrl = override.coverArtUrl.ifBlank { track.coverArtUri },
            comment = override.comment
        )
    }

    private fun TrackEntity.withMergedMetadata(
        meta: TrackMetadata,
        newDocumentUri: String,
        newFileName: String,
        newRelativePath: String,
        newSize: Long,
        newLastModified: Long,
        newHeaderHash: String
    ): TrackEntity = copy(
        documentUri = newDocumentUri,
        fileName = newFileName,
        relativePath = newRelativePath,
        fileSizeBytes = newSize,
        lastModifiedMs = newLastModified,
        headerHash = newHeaderHash,
        title = meta.title,
        artist = meta.artist,
        album = meta.album,
        albumArtist = meta.albumArtist,
        trackNumber = meta.trackNumber,
        totalTracks = meta.totalTracks,
        discNumber = meta.discNumber,
        year = meta.year,
        genre = meta.genre,
        catalogNumber = meta.catalogNumber,
        label = meta.label,
        country = meta.country,
        musicBrainzReleaseId = meta.musicBrainzReleaseId,
        acoustId = meta.acoustId,
        lrcLyrics = meta.lrcLyrics,
        coverArtUri = coverArtUri.ifBlank { meta.coverArtUrl }
    )

    private fun formatNormalizedFilename(
        pattern: String,
        meta: TrackMetadata,
        fallbackFileName: String
    ): String {
        val trackNum = meta.trackNumber.coerceAtLeast(0).toString().padStart(2, '0')
        val discNum = meta.discNumber.coerceAtLeast(1).toString()
        val safeTitle = sanitizeFileComponent(meta.title.ifBlank { fallbackFileName.substringBeforeLast('.') })
        val safeArtist = sanitizeFileComponent(meta.artist.ifBlank { "Unknown Artist" })
        val safeAlbum = sanitizeFileComponent(meta.album.ifBlank { "Unknown Album" })
        val safeAlbumArtist = sanitizeFileComponent(meta.albumArtist.ifBlank { safeArtist })
        val safeYear = sanitizeFileComponent(meta.year)

        val formatted = pattern
            .replace("%tracknumber%", trackNum, ignoreCase = true)
            .replace("%discnumber%", discNum, ignoreCase = true)
            .replace("%title%", safeTitle, ignoreCase = true)
            .replace("%artist%", safeArtist, ignoreCase = true)
            .replace("%album%", safeAlbum, ignoreCase = true)
            .replace("%albumartist%", safeAlbumArtist, ignoreCase = true)
            .replace("%year%", safeYear, ignoreCase = true)
            .trim()
            .trim('-', '_', ' ')

        if (formatted.isBlank()) return fallbackFileName
        val originalDot = fallbackFileName.lastIndexOf('.')
        val targetExt = if (originalDot >= 0) {
            when (val ext = fallbackFileName.substring(originalDot).lowercase()) {
                ".flac", ".wav", ".wave", ".aiff", ".aif" -> ext
                else -> ".flac"
            }
        } else {
            ".flac"
        }
        return if (formatted.endsWith(targetExt, ignoreCase = true)) {
            formatted
        } else {
            "$formatted$targetExt"
        }
    }

    private fun sanitizeFileComponent(raw: String): String {
        return raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(Regex("\\s+"), " ").trim()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }
    }

    private fun querySizeAndModified(
        uri: Uri,
        fallbackSize: Long,
        fallbackModified: Long
    ): Pair<Long, Long> {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val s = if (c.isNull(0)) fallbackSize else c.getLong(0)
                    val m = if (c.isNull(1)) fallbackModified else c.getLong(1)
                    s to m
                } else {
                    fallbackSize to fallbackModified
                }
            } ?: (fallbackSize to fallbackModified)
        } catch (_: Exception) {
            fallbackSize to fallbackModified
        }
    }

    private fun computeHeaderSha256Hex(uri: Uri): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(8192)
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                var total = 0
                while (total < buf.size) {
                    val read = input.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                digest.update(buf, 0, total)
            } ?: return ""
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private class RateLimitException(message: String) : IOException(message)

    companion object {
        private const val USER_AGENT = "FlacSentinelPro/1.0 (Android; BitPerfect FLAC Forensic Suite)"
        private const val DEFAULT_ACOUSTID_CLIENT_ID = "cSpUJKpD"
        private const val MAX_FINGERPRINT_SECONDS = 120
        private const val MUSICBRAINZ_RATE_LIMIT_MS = 1100L

        internal fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
