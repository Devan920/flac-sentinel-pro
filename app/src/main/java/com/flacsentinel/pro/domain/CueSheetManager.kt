package com.flacsentinel.pro.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.flacsentinel.pro.core.jni.NativeAudioBridge
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.CueIssueType
import com.flacsentinel.pro.core.model.CueSheetValidation
import com.flacsentinel.pro.core.model.CueTrackEntry
import com.flacsentinel.pro.core.model.TrackMetadata
import com.flacsentinel.pro.data.local.CueSheetEntity
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import com.flacsentinel.pro.data.local.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * Orchestrates `.cue` sheet forensic validation, virtual CUE track indexing in Room,
 * one-tap SAF non-destructive repair, and lossless sample-accurate CUE-to-FLAC splitting.
 */
class CueSheetManager(
    private val context: Context,
    private val database: FlacSentinelDatabase
) : CueWorkflowController {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    internal data class CueTrackDto(
        val trackNumber: Int,
        val title: String,
        val performer: String,
        val index00Ms: Long? = null,
        val index01Ms: Long,
        val startSample: Long,
        val endSample: Long
    )

    @Serializable
    internal data class CueSheetPayloadDto(
        val albumTitle: String = "",
        val albumPerformer: String = "",
        val genre: String = "",
        val date: String = "",
        val discId: String = "",
        val tracks: List<CueTrackDto> = emptyList()
    )

    data class DirectoryFlacCandidate(
        val documentUri: String,
        val fileName: String,
        val relativePath: String,
        val fileSizeBytes: Long,
        val lastModifiedMs: Long,
        val headerHash: String,
        val sampleRate: Int,
        val bitDepth: Int,
        val channels: Int,
        val totalSamples: Long,
        val bitrateKbps: Int,
        val durationMs: Long,
        val streaminfoMd5: String,
        val computedMd5: String,
        val md5Match: Boolean,
        val crcErrorCount: Int,
        val rollOffHz: Float,
        val ultrasonicNoiseFloorDb: Float,
        val highFreqSlopeDbPerOct: Float,
        val integratedLufs: Float,
        val truePeakDbtp: Float,
        val drScore: Int,
        val drPeakToRmsDb: Float,
        val verdict: String,
        val coverArtUri: String
    )

    data class DiscoveredCueInput(
        val treeUri: String,
        val cueUri: String,
        val cueFileName: String,
        val relativeDir: String,
        val coverArtUri: String
    )

    /**
     * Validates a discovered `.cue` file against the FLAC files in the same directory,
     * persists its [CueSheetEntity], and indexes virtual CUE tracks in the `tracks` table.
     */
    suspend fun validateAndStoreCueSheet(
        input: DiscoveredCueInput,
        directoryFlacs: List<DirectoryFlacCandidate>
    ): CueSheetValidation? = withContext(Dispatchers.IO) {
        val rawBytes = readCueBytes(Uri.parse(input.cueUri)) ?: return@withContext null
        val decoded = CueParser.decodeBytes(rawBytes)
        val parsed = CueParser.parseText(
            text = decoded.text,
            encodingDetected = decoded.encodingDetected,
            hasReplacementChars = decoded.hasReplacementChars
        )

        val resolvedFlac = resolveMatchingFlac(
            cueFileName = input.cueFileName,
            declaredAudioFile = parsed.declaredAudioFile,
            directoryFlacs = directoryFlacs
        )

        val validated = CueParser.validate(
            parsed = parsed,
            sampleRate = resolvedFlac?.sampleRate ?: 44100,
            totalFlacSamples = resolvedFlac?.totalSamples ?: 0L,
            resolvedFileExists = resolvedFlac != null,
            resolvedFileName = resolvedFlac?.fileName
        )

        val payloadJson = encodePayload(parsed, validated.tracks)
        val entity = CueSheetEntity(
            id = database.cueSheetDao().getCueSheetByUri(input.cueUri)?.id ?: 0L,
            treeUri = input.treeUri,
            cueUri = input.cueUri,
            cueFileName = input.cueFileName,
            declaredAudioFile = parsed.declaredAudioFile,
            resolvedAudioUri = resolvedFlac?.documentUri,
            encodingDetected = parsed.encodingDetected,
            issueType = validated.issueType.name,
            issueDescription = validated.issueDescription,
            canAutoRepair = validated.canAutoRepair,
            trackCount = validated.tracks.size,
            rawJsonTracks = payloadJson
        )
        val cueSheetId = database.cueSheetDao().upsertCueSheet(entity)

        syncVirtualTracks(
            cueSheetId = cueSheetId,
            input = input,
            parsed = parsed,
            validated = validated,
            resolvedFlac = resolvedFlac
        )

        CueSheetValidation(
            cueUri = input.cueUri,
            cueFileName = input.cueFileName,
            encodingDetected = parsed.encodingDetected,
            declaredAudioFile = parsed.declaredAudioFile,
            resolvedAudioUri = resolvedFlac?.documentUri,
            albumTitle = parsed.albumTitle,
            albumPerformer = parsed.albumPerformer,
            genre = parsed.genre,
            date = parsed.date,
            discId = parsed.discId,
            issueType = validated.issueType,
            issueDescription = validated.issueDescription,
            canAutoRepair = validated.canAutoRepair,
            tracks = validated.tracks
        )
    }

    override suspend fun autoRepairCueSheet(cueUri: String): Result<CueSheetValidation> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dao = database.cueSheetDao()
                val existing = dao.getCueSheetByUri(cueUri)
                    ?: throw IllegalStateException("CUE sheet not indexed in database: $cueUri")

                val parsedUri = Uri.parse(cueUri)
                val rawBytes = readCueBytes(parsedUri)
                    ?: throw IOException("Unable to read CUE file: $cueUri")
                val decoded = CueParser.decodeBytes(rawBytes)
                val parsed = CueParser.parseText(
                    text = decoded.text,
                    encodingDetected = decoded.encodingDetected,
                    hasReplacementChars = decoded.hasReplacementChars
                )

                val allRootTracks = database.libraryDao().getAllTracksSnapshot()
                    .filter { it.treeUri == existing.treeUri && !it.isCueVirtualTrack }

                val candidates = allRootTracks.map { it.toFlacCandidate() }
                val resolvedTrack = existing.resolvedAudioUri?.let { resolvedUri ->
                    candidates.firstOrNull { it.documentUri == resolvedUri }
                } ?: resolveMatchingFlac(
                    cueFileName = existing.cueFileName,
                    declaredAudioFile = parsed.declaredAudioFile,
                    directoryFlacs = candidates
                )

                val targetFileName = resolvedTrack?.fileName
                    ?: parsed.declaredAudioFile.substringAfterLast('/').substringAfterLast('\\')
                        .let { name ->
                            val dotIdx = name.lastIndexOf('.')
                            val ext = if (dotIdx >= 0) name.substring(dotIdx).lowercase() else ""
                            when (ext) {
                                ".flac", ".wav", ".wave", ".aiff", ".aif" -> name
                                else -> name.substringBeforeLast('.') + ".flac"
                            }
                        }

                val repairedText = CueParser.repairCueText(decoded.text, targetFileName)
                writeTextSafely(parsedUri, repairedText)

                // Re-read & re-validate from disk
                val reDecoded = CueParser.decodeBytes(readCueBytes(parsedUri) ?: repairedText.toByteArray(Charsets.UTF_8))
                val reParsed = CueParser.parseText(
                    text = reDecoded.text,
                    encodingDetected = reDecoded.encodingDetected,
                    hasReplacementChars = reDecoded.hasReplacementChars
                )
                val validated = CueParser.validate(
                    parsed = reParsed,
                    sampleRate = resolvedTrack?.sampleRate ?: 44100,
                    totalFlacSamples = resolvedTrack?.totalSamples ?: 0L,
                    resolvedFileExists = resolvedTrack != null,
                    resolvedFileName = resolvedTrack?.fileName
                )

                val updatedEntity = existing.copy(
                    declaredAudioFile = reParsed.declaredAudioFile,
                    resolvedAudioUri = resolvedTrack?.documentUri,
                    encodingDetected = reParsed.encodingDetected,
                    issueType = validated.issueType.name,
                    issueDescription = validated.issueDescription,
                    canAutoRepair = validated.canAutoRepair,
                    trackCount = validated.tracks.size,
                    rawJsonTracks = encodePayload(reParsed, validated.tracks)
                )
                val savedId = dao.upsertCueSheet(updatedEntity)

                syncVirtualTracks(
                    cueSheetId = savedId,
                    input = DiscoveredCueInput(
                        treeUri = existing.treeUri,
                        cueUri = existing.cueUri,
                        cueFileName = existing.cueFileName,
                        relativeDir = resolvedTrack?.relativePath?.substringBeforeLast('/', "") ?: "",
                        coverArtUri = resolvedTrack?.coverArtUri.orEmpty()
                    ),
                    parsed = reParsed,
                    validated = validated,
                    resolvedFlac = resolvedTrack
                )

                CueSheetValidation(
                    cueUri = existing.cueUri,
                    cueFileName = existing.cueFileName,
                    encodingDetected = reParsed.encodingDetected,
                    declaredAudioFile = reParsed.declaredAudioFile,
                    resolvedAudioUri = resolvedTrack?.documentUri,
                    albumTitle = reParsed.albumTitle,
                    albumPerformer = reParsed.albumPerformer,
                    genre = reParsed.genre,
                    date = reParsed.date,
                    discId = reParsed.discId,
                    issueType = validated.issueType,
                    issueDescription = validated.issueDescription,
                    canAutoRepair = validated.canAutoRepair,
                    tracks = validated.tracks
                )
            }
        }

    override suspend fun splitCueAlbumToTracks(
        cueUri: String,
        outputDirectoryUri: Uri
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (!NativeAudioBridge.isNativeLoaded) {
                throw IllegalStateException("Native audio library is not loaded")
            }

            val existing = database.cueSheetDao().getCueSheetByUri(cueUri)
                ?: throw IllegalStateException("CUE sheet not indexed: $cueUri")
            val sourceAudioUri = existing.resolvedAudioUri
                ?: throw IllegalStateException("CUE sheet does not resolve to an existing audio file")

            val rawBytes = readCueBytes(Uri.parse(cueUri))
                ?: throw IOException("Unable to read CUE file: $cueUri")
            val decoded = CueParser.decodeBytes(rawBytes)
            val parsed = CueParser.parseText(decoded.text, decoded.encodingDetected, decoded.hasReplacementChars)

            val sourceTrackEntity = database.libraryDao().getTrackByUri(sourceAudioUri)
            val sourceTags = readSourceMetadata(Uri.parse(sourceAudioUri))
            val sourceSampleRate = sourceTrackEntity?.sampleRate?.takeIf { it > 0 } ?: 44100
            val sourceTotalSamples = sourceTrackEntity?.totalSamples?.takeIf { it > 0L }
                ?: probeTotalSamples(Uri.parse(sourceAudioUri))

            val validated = CueParser.validate(
                parsed = parsed,
                sampleRate = sourceSampleRate,
                totalFlacSamples = sourceTotalSamples,
                resolvedFileExists = true,
                resolvedFileName = sourceTrackEntity?.fileName
            )
            if (validated.tracks.isEmpty()) {
                throw IllegalStateException("CUE sheet contains no audio tracks to split")
            }

            val parentDocumentUri = resolveParentDocumentUri(outputDirectoryUri)
            val totalTracks = validated.tracks.size
            var splitCount = 0

            for (entry in validated.tracks) {
                val trackNumPadded = entry.trackNumber.toString().padStart(2, '0')
                val safeTitle = sanitizeFileName(entry.title.ifBlank { "Track $trackNumPadded" })
                val fileName = "$trackNumPadded - $safeTitle.flac"

                val dstUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocumentUri,
                    "audio/flac",
                    fileName
                ) ?: throw IOException("Failed to create output document: $fileName")

                val trackMeta = TrackMetadata(
                    title = entry.title,
                    artist = entry.performer.ifBlank { parsed.albumPerformer.ifBlank { sourceTags?.artist.orEmpty() } },
                    album = parsed.albumTitle.ifBlank { sourceTags?.album.orEmpty() },
                    albumArtist = parsed.albumPerformer.ifBlank { sourceTags?.albumArtist.orEmpty() },
                    trackNumber = entry.trackNumber,
                    totalTracks = totalTracks,
                    discNumber = sourceTags?.discNumber ?: 1,
                    year = parsed.date.ifBlank { sourceTags?.year.orEmpty() },
                    genre = parsed.genre.ifBlank { sourceTags?.genre.orEmpty() },
                    catalogNumber = sourceTags?.catalogNumber.orEmpty(),
                    label = sourceTags?.label.orEmpty(),
                    country = sourceTags?.country.orEmpty(),
                    comment = buildString {
                        if (parsed.discId.isNotBlank()) append("DISCID=${parsed.discId}")
                        if (entry.index00Ms != null) {
                            if (isNotEmpty()) append("; ")
                            append("PREGAP_MS=${entry.index00Ms}")
                        }
                    }
                )

                val endSample = if (entry.endSample > entry.startSample) {
                    entry.endSample
                } else {
                    sourceTotalSamples
                }

                val srcPfd = context.contentResolver.openFileDescriptor(Uri.parse(sourceAudioUri), "r")
                    ?: run {
                        runCatching { DocumentsContract.deleteDocument(context.contentResolver, dstUri) }
                        throw IOException("Cannot open source FLAC fd: $sourceAudioUri")
                    }
                val dstPfd = try {
                    context.contentResolver.openFileDescriptor(dstUri, "rw")
                        ?: context.contentResolver.openFileDescriptor(dstUri, "w")
                } catch (e: Exception) {
                    runCatching {
                        context.contentResolver.openFileDescriptor(dstUri, "w")
                    }.getOrNull()
                }

                if (dstPfd == null) {
                    runCatching { srcPfd.close() }
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, dstUri) }
                    throw IOException("Cannot open destination FLAC fd: $dstUri")
                }

                // Ownership of both detached fds transfers directly to C++.
                val success = NativeAudioBridge.nativeSplitFlacTrackFd(
                    srcFd = srcPfd.detachFd(),
                    dstFd = dstPfd.detachFd(),
                    startSample = entry.startSample,
                    endSample = endSample,
                    metadata = trackMeta
                )

                if (!success) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, dstUri) }
                    throw IOException("Native lossless split failed for track ${entry.trackNumber}: ${entry.title}")
                }
                splitCount++
            }
            splitCount
        }
    }

    internal fun entityToValidation(entity: CueSheetEntity): CueSheetValidation {
        val payload = decodePayload(entity.rawJsonTracks)
        return CueSheetValidation(
            cueUri = entity.cueUri,
            cueFileName = entity.cueFileName,
            encodingDetected = entity.encodingDetected,
            declaredAudioFile = entity.declaredAudioFile,
            resolvedAudioUri = entity.resolvedAudioUri,
            albumTitle = payload.albumTitle,
            albumPerformer = payload.albumPerformer,
            genre = payload.genre,
            date = payload.date,
            discId = payload.discId,
            issueType = runCatching { CueIssueType.valueOf(entity.issueType) }
                .getOrDefault(CueIssueType.NONE),
            issueDescription = entity.issueDescription,
            canAutoRepair = entity.canAutoRepair,
            tracks = payload.tracks.map {
                CueTrackEntry(
                    trackNumber = it.trackNumber,
                    title = it.title,
                    performer = it.performer,
                    index00Ms = it.index00Ms,
                    index01Ms = it.index01Ms,
                    startSample = it.startSample,
                    endSample = it.endSample
                )
            }
        )
    }

    private suspend fun syncVirtualTracks(
        cueSheetId: Long,
        input: DiscoveredCueInput,
        parsed: CueParser.ParsedCueSheet,
        validated: CueParser.ValidatedCueResult,
        resolvedFlac: DirectoryFlacCandidate?
    ) {
        val libraryDao = database.libraryDao()
        libraryDao.deleteCueVirtualTracks(cueSheetId)
        if (validated.tracks.isEmpty()) return

        val sampleRate = resolvedFlac?.sampleRate?.takeIf { it > 0 } ?: 44100
        val totalTracks = validated.tracks.size
        val nowMs = System.currentTimeMillis()
        val hasBlockingIssue = validated.issueType == CueIssueType.MISSING_FILE ||
            validated.issueType == CueIssueType.SAMPLE_COUNT_MISMATCH ||
            validated.issueType == CueIssueType.INVALID_INDEX ||
            validated.issueType == CueIssueType.WRONG_EXTENSION

        val virtualEntities = validated.tracks.map { entry ->
            val trackSamples = if (entry.endSample > entry.startSample) {
                entry.endSample - entry.startSample
            } else {
                0L
            }
            val durationMs = if (sampleRate > 0 && trackSamples > 0L) {
                (trackSamples * 1000L) / sampleRate.toLong()
            } else {
                0L
            }

            // Encode unique cue track fragment so unique(document_uri) does not collide
            // with physical FLAC or sibling virtual CUE tracks.
            val baseUri = resolvedFlac?.documentUri ?: input.cueUri
            val virtualDocUri = "${baseUri.substringBefore('#')}#cue=$cueSheetId&track=${entry.trackNumber}"
            val fileName = resolvedFlac?.fileName ?: input.cueFileName
            val relPath = buildString {
                if (input.relativeDir.isNotBlank()) {
                    append(input.relativeDir.trimEnd('/'))
                    append('/')
                }
                append(fileName)
                append(" [Track ")
                append(entry.trackNumber.toString().padStart(2, '0'))
                append("]")
            }

            TrackEntity(
                treeUri = input.treeUri,
                documentUri = virtualDocUri,
                relativePath = relPath,
                fileName = fileName,
                fileSizeBytes = resolvedFlac?.fileSizeBytes ?: 0L,
                lastModifiedMs = resolvedFlac?.lastModifiedMs ?: nowMs,
                headerHash = resolvedFlac?.headerHash.orEmpty(),
                isCueVirtualTrack = true,
                cueSheetId = cueSheetId,
                cueTrackNumber = entry.trackNumber,
                startSample = entry.startSample,
                endSample = entry.endSample,
                title = entry.title,
                artist = entry.performer.ifBlank { parsed.albumPerformer },
                album = parsed.albumTitle.ifBlank { input.cueFileName.substringBeforeLast('.') },
                albumArtist = parsed.albumPerformer,
                trackNumber = entry.trackNumber,
                totalTracks = totalTracks,
                discNumber = 1,
                year = parsed.date,
                genre = parsed.genre,
                coverArtUri = resolvedFlac?.coverArtUri?.ifBlank { input.coverArtUri } ?: input.coverArtUri,
                sampleRate = resolvedFlac?.sampleRate ?: 44100,
                bitDepth = resolvedFlac?.bitDepth ?: 16,
                channels = resolvedFlac?.channels ?: 2,
                totalSamples = trackSamples,
                bitrateKbps = resolvedFlac?.bitrateKbps ?: 0,
                durationMs = durationMs,
                streaminfoMd5 = resolvedFlac?.streaminfoMd5.orEmpty(),
                computedMd5 = resolvedFlac?.computedMd5.orEmpty(),
                md5Match = resolvedFlac?.md5Match ?: false,
                crcErrorCount = resolvedFlac?.crcErrorCount ?: 0,
                rollOffHz = resolvedFlac?.rollOffHz ?: 0f,
                ultrasonicNoiseFloorDb = resolvedFlac?.ultrasonicNoiseFloorDb ?: -120f,
                highFreqSlopeDbPerOct = resolvedFlac?.highFreqSlopeDbPerOct ?: 0f,
                integratedLufs = resolvedFlac?.integratedLufs ?: -14f,
                truePeakDbtp = resolvedFlac?.truePeakDbtp ?: 0f,
                drScore = resolvedFlac?.drScore ?: 0,
                drPeakToRmsDb = resolvedFlac?.drPeakToRmsDb ?: 0f,
                verdict = if (hasBlockingIssue) {
                    AuditVerdict.BROKEN_CUE.name
                } else {
                    resolvedFlac?.verdict ?: AuditVerdict.PENDING.name
                },
                auditedAtMs = nowMs
            )
        }
        libraryDao.upsertTracks(virtualEntities)
    }

    private fun resolveMatchingFlac(
        cueFileName: String,
        declaredAudioFile: String,
        directoryFlacs: List<DirectoryFlacCandidate>
    ): DirectoryFlacCandidate? {
        if (directoryFlacs.isEmpty()) return null
        val declaredBase = declaredAudioFile
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()

        if (declaredBase.isNotEmpty()) {
            directoryFlacs.firstOrNull { it.fileName.equals(declaredBase, ignoreCase = true) }
                ?.let { return it }

            val declaredStem = declaredBase.substringBeforeLast('.')
            directoryFlacs.firstOrNull {
                it.fileName.substringBeforeLast('.').equals(declaredStem, ignoreCase = true)
            }?.let { return it }
        }

        val cueStem = cueFileName.substringBeforeLast('.')
        directoryFlacs.firstOrNull {
            it.fileName.substringBeforeLast('.').equals(cueStem, ignoreCase = true)
        }?.let { return it }

        if (directoryFlacs.size == 1) {
            return directoryFlacs.first()
        }
        return null
    }

    private fun readCueBytes(uri: Uri): ByteArray? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeTextSafely(uri: Uri, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val wrote = try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
                true
            } ?: false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }

        if (!wrote) {
            context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IOException("Unable to open SAF OutputStream for $uri")
        }
    }

    private fun resolveParentDocumentUri(outputDirectoryUri: Uri): Uri {
        return if (DocumentsContract.isDocumentUri(context, outputDirectoryUri)) {
            outputDirectoryUri
        } else if (DocumentsContract.isTreeUri(outputDirectoryUri)) {
            DocumentsContract.buildDocumentUriUsingTree(
                outputDirectoryUri,
                DocumentsContract.getTreeDocumentId(outputDirectoryUri)
            )
        } else {
            outputDirectoryUri
        }
    }

    private fun readSourceMetadata(uri: Uri): TrackMetadata? {
        if (!NativeAudioBridge.isNativeLoaded) return null
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                NativeAudioBridge.nativeReadFlacTagsFd(pfd.detachFd())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun probeTotalSamples(uri: Uri): Long {
        if (!NativeAudioBridge.isNativeLoaded) return 0L
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                NativeAudioBridge.nativeAuditFlacFd(pfd.detachFd()).totalSamples
            } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun encodePayload(parsed: CueParser.ParsedCueSheet, tracks: List<CueTrackEntry>): String {
        val payload = CueSheetPayloadDto(
            albumTitle = parsed.albumTitle,
            albumPerformer = parsed.albumPerformer,
            genre = parsed.genre,
            date = parsed.date,
            discId = parsed.discId,
            tracks = tracks.map {
                CueTrackDto(
                    trackNumber = it.trackNumber,
                    title = it.title,
                    performer = it.performer,
                    index00Ms = it.index00Ms,
                    index01Ms = it.index01Ms,
                    startSample = it.startSample,
                    endSample = it.endSample
                )
            }
        )
        return json.encodeToString(payload)
    }

    private fun decodePayload(rawJson: String): CueSheetPayloadDto {
        if (rawJson.isBlank()) return CueSheetPayloadDto()
        return runCatching {
            json.decodeFromString<CueSheetPayloadDto>(rawJson)
        }.getOrElse {
            // Legacy/fallback array support
            runCatching {
                val tracks = json.decodeFromString<List<CueTrackDto>>(rawJson)
                CueSheetPayloadDto(tracks = tracks)
            }.getOrDefault(CueSheetPayloadDto())
        }
    }

    private fun TrackEntity.toFlacCandidate(): DirectoryFlacCandidate = DirectoryFlacCandidate(
        documentUri = documentUri,
        fileName = fileName,
        relativePath = relativePath,
        fileSizeBytes = fileSizeBytes,
        lastModifiedMs = lastModifiedMs,
        headerHash = headerHash,
        sampleRate = sampleRate,
        bitDepth = bitDepth,
        channels = channels,
        totalSamples = totalSamples,
        bitrateKbps = bitrateKbps,
        durationMs = durationMs,
        streaminfoMd5 = streaminfoMd5,
        computedMd5 = computedMd5,
        md5Match = md5Match,
        crcErrorCount = crcErrorCount,
        rollOffHz = rollOffHz,
        ultrasonicNoiseFloorDb = ultrasonicNoiseFloorDb,
        highFreqSlopeDbPerOct = highFreqSlopeDbPerOct,
        integratedLufs = integratedLufs,
        truePeakDbtp = truePeakDbtp,
        drScore = drScore,
        drPeakToRmsDb = drPeakToRmsDb,
        verdict = verdict,
        coverArtUri = coverArtUri
    )

    private fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "Track" }
    }
}
