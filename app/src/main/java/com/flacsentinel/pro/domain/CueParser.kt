package com.flacsentinel.pro.domain

import com.flacsentinel.pro.core.model.CueIssueType
import com.flacsentinel.pro.core.model.CueTrackEntry
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Pure-Kotlin lossless CUE sheet parser, encoding detector, sample-offset validator,
 * and non-destructive auto-repair formatter.
 *
 * Supports UTF-8 (with/without BOM), UTF-16 LE/BE (with BOM or null-byte heuristic),
 * and Windows-1252 fallback.
 */
object CueParser {

    private const val CD_FRAMES_PER_SECOND = 75L
    private val WINDOWS_1252: Charset = Charset.forName("windows-1252")

    data class DecodedCueText(
        val text: String,
        val encodingDetected: String,
        val hasReplacementChars: Boolean
    )

    data class RawCueTrack(
        val trackNumber: Int,
        val dataType: String,
        val title: String,
        val performer: String,
        val fileName: String,
        val index00Frames: Long?,
        val index01Frames: Long?,
        val hasMalformedTimestamp: Boolean = false
    )

    data class ParsedCueSheet(
        val encodingDetected: String,
        val hasReplacementChars: Boolean,
        val declaredAudioFile: String,
        val declaredAudioFormat: String,
        val albumTitle: String,
        val albumPerformer: String,
        val genre: String,
        val date: String,
        val discId: String,
        val rawTracks: List<RawCueTrack>,
        val hasMalformedGlobalTimestamp: Boolean = false
    )

    data class ValidatedCueResult(
        val parsed: ParsedCueSheet,
        val tracks: List<CueTrackEntry>,
        val issueType: CueIssueType,
        val issueDescription: String,
        val canAutoRepair: Boolean
    )

    /**
     * Detects text encoding of raw `.cue` bytes and decodes into a normalized Kotlin String.
     */
    fun decodeBytes(bytes: ByteArray): DecodedCueText {
        if (bytes.isEmpty()) {
            return DecodedCueText(text = "", encodingDetected = "UTF-8", hasReplacementChars = false)
        }

        // 1. BOM checks
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            val text = decodeStrictUtf8(bytes, 3)
            if (text != null) {
                return DecodedCueText(
                    text = text,
                    encodingDetected = "UTF-8-BOM",
                    hasReplacementChars = text.contains('\uFFFD')
                )
            }
        }

        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            val text = String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            return DecodedCueText(
                text = text,
                encodingDetected = "UTF-16LE",
                hasReplacementChars = text.contains('\uFFFD')
            )
        }

        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            val text = String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            return DecodedCueText(
                text = text,
                encodingDetected = "UTF-16BE",
                hasReplacementChars = text.contains('\uFFFD')
            )
        }

        // 2. Null-byte heuristic for BOM-less UTF-16
        val sampleLen = minOf(bytes.size, 1024)
        if (sampleLen >= 4) {
            var evenZeros = 0
            var oddZeros = 0
            for (i in 0 until sampleLen) {
                if (bytes[i] == 0.toByte()) {
                    if (i % 2 == 0) evenZeros++ else oddZeros++
                }
            }
            val pairs = sampleLen / 2
            if (oddZeros > pairs / 3 && evenZeros < oddZeros / 4) {
                val text = String(bytes, Charsets.UTF_16LE)
                return DecodedCueText(
                    text = text,
                    encodingDetected = "UTF-16LE",
                    hasReplacementChars = text.contains('\uFFFD')
                )
            }
            if (evenZeros > pairs / 3 && oddZeros < evenZeros / 4) {
                val text = String(bytes, Charsets.UTF_16BE)
                return DecodedCueText(
                    text = text,
                    encodingDetected = "UTF-16BE",
                    hasReplacementChars = text.contains('\uFFFD')
                )
            }
        }

        // 3. Strict UTF-8 check
        val utf8Text = decodeStrictUtf8(bytes, 0)
        if (utf8Text != null) {
            return DecodedCueText(
                text = utf8Text,
                encodingDetected = "UTF-8",
                hasReplacementChars = utf8Text.contains('\uFFFD')
            )
        }

        // 4. Fallback to Windows-1252 (standard legacy EAC / Windows CUE encoding)
        val winText = String(bytes, WINDOWS_1252)
        return DecodedCueText(
            text = winText,
            encodingDetected = "Windows-1252",
            hasReplacementChars = winText.contains('\uFFFD')
        )
    }

    private fun decodeStrictUtf8(bytes: ByteArray, offset: Int): String? {
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    /**
     * Parses raw bytes into a [ParsedCueSheet].
     */
    fun parse(bytes: ByteArray): ParsedCueSheet {
        val decoded = decodeBytes(bytes)
        return parseText(
            text = decoded.text,
            encodingDetected = decoded.encodingDetected,
            hasReplacementChars = decoded.hasReplacementChars
        )
    }

    /**
     * Parses already-decoded CUE sheet text.
     */
    fun parseText(
        text: String,
        encodingDetected: String = "UTF-8",
        hasReplacementChars: Boolean = false
    ): ParsedCueSheet {
        var declaredAudioFile = ""
        var declaredAudioFormat = ""
        var currentFile = ""
        var albumTitle = ""
        var albumPerformer = ""
        var genre = ""
        var date = ""
        var discId = ""
        var hasMalformedGlobalTimestamp = false

        val tracks = mutableListOf<RawCueTrack>()
        var currentTrackNumber = -1
        var currentTrackType = "AUDIO"
        var currentTrackTitle = ""
        var currentTrackPerformer = ""
        var currentTrackFile = ""
        var currentIndex00: Long? = null
        var currentIndex01: Long? = null
        var currentTrackMalformed = false

        fun flushCurrentTrack() {
            if (currentTrackNumber >= 0 && currentTrackType.equals("AUDIO", ignoreCase = true)) {
                tracks += RawCueTrack(
                    trackNumber = currentTrackNumber,
                    dataType = currentTrackType,
                    title = currentTrackTitle,
                    performer = currentTrackPerformer.ifBlank { albumPerformer },
                    fileName = currentTrackFile.ifBlank { currentFile },
                    index00Frames = currentIndex00,
                    index01Frames = currentIndex01,
                    hasMalformedTimestamp = currentTrackMalformed
                )
            }
            currentTrackNumber = -1
            currentTrackType = "AUDIO"
            currentTrackTitle = ""
            currentTrackPerformer = ""
            currentTrackFile = ""
            currentIndex00 = null
            currentIndex01 = null
            currentTrackMalformed = false
        }

        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) return@forEach

            val firstSpace = line.indexOfFirst { it.isWhitespace() }
            val cmd = (if (firstSpace < 0) line else line.substring(0, firstSpace)).uppercase()
            val rest = if (firstSpace < 0) "" else line.substring(firstSpace + 1).trim()

            when (cmd) {
                "REM" -> {
                    val remSpace = rest.indexOfFirst { it.isWhitespace() }
                    val remKey = (if (remSpace < 0) rest else rest.substring(0, remSpace)).uppercase()
                    val remVal = if (remSpace < 0) "" else unquote(rest.substring(remSpace + 1).trim())
                    when (remKey) {
                        "GENRE" -> if (genre.isEmpty()) genre = remVal
                        "DATE" -> if (date.isEmpty()) date = remVal
                        "DISCID" -> if (discId.isEmpty()) discId = remVal
                    }
                }
                "FILE" -> {
                    val (fileName, fileType) = parseFileDirective(rest)
                    currentFile = fileName
                    if (declaredAudioFile.isEmpty()) {
                        declaredAudioFile = fileName
                        declaredAudioFormat = fileType
                    }
                }
                "TITLE" -> {
                    val value = unquote(rest)
                    if (currentTrackNumber < 0) {
                        albumTitle = value
                    } else {
                        currentTrackTitle = value
                    }
                }
                "PERFORMER" -> {
                    val value = unquote(rest)
                    if (currentTrackNumber < 0) {
                        albumPerformer = value
                    } else {
                        currentTrackPerformer = value
                    }
                }
                "TRACK" -> {
                    flushCurrentTrack()
                    val tokens = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val num = tokens.getOrNull(0)?.toIntOrNull()
                    if (num != null && num > 0) {
                        currentTrackNumber = num
                        currentTrackType = tokens.getOrNull(1)?.uppercase() ?: "AUDIO"
                        currentTrackFile = currentFile
                    } else {
                        hasMalformedGlobalTimestamp = true
                    }
                }
                "INDEX" -> {
                    val tokens = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val idxNum = tokens.getOrNull(0)?.toIntOrNull()
                    val timeToken = tokens.getOrNull(1)
                    val frames = parseCueTimestampToFrames(timeToken)
                    if (currentTrackNumber >= 0) {
                        if (frames == null) {
                            currentTrackMalformed = true
                        } else {
                            when (idxNum) {
                                0 -> currentIndex00 = frames
                                1 -> currentIndex01 = frames
                            }
                        }
                    } else if (frames == null) {
                        hasMalformedGlobalTimestamp = true
                    }
                }
            }
        }
        flushCurrentTrack()

        return ParsedCueSheet(
            encodingDetected = encodingDetected,
            hasReplacementChars = hasReplacementChars,
            declaredAudioFile = declaredAudioFile,
            declaredAudioFormat = declaredAudioFormat,
            albumTitle = albumTitle,
            albumPerformer = albumPerformer,
            genre = genre,
            date = date,
            discId = discId,
            rawTracks = tracks,
            hasMalformedGlobalTimestamp = hasMalformedGlobalTimestamp
        )
    }

    /**
     * Converts CUE `MM:SS:FF` (75 CD frames/sec) into total CD frames.
     * Returns null if malformed or out of valid range (`SS >= 60` or `FF >= 75`).
     */
    fun parseCueTimestampToFrames(timestamp: String?): Long? {
        if (timestamp.isNullOrBlank()) return null
        val parts = timestamp.trim().split(':')
        if (parts.size != 3) return null
        val mm = parts[0].toLongOrNull() ?: return null
        val ss = parts[1].toLongOrNull() ?: return null
        val ff = parts[2].toLongOrNull() ?: return null
        if (mm < 0 || ss !in 0..59 || ff !in 0..74) return null
        return ((mm * 60L) + ss) * CD_FRAMES_PER_SECOND + ff
    }

    /**
     * Converts CD frames (`75 frames/sec`) to exact PCM sample offset at [sampleRate].
     */
    fun framesToSampleOffset(frames: Long, sampleRate: Int): Long {
        if (frames <= 0L || sampleRate <= 0) return 0L
        return (frames * sampleRate.toLong()) / CD_FRAMES_PER_SECOND
    }

    /**
     * Converts CD frames (`75 frames/sec`) to milliseconds.
     */
    fun framesToMillis(frames: Long): Long {
        if (frames <= 0L) return 0L
        return (frames * 1000L) / CD_FRAMES_PER_SECOND
    }

    /**
     * Cross-references parsed CUE data against the resolved FLAC file properties and produces
     * validated [CueTrackEntry] boundaries and forensic [CueIssueType].
     *
     * @param sampleRate FLAC sample rate (defaults to 44100 if unresolved).
     * @param totalFlacSamples Actual decoded `totalSamples` of the target FLAC (`0` if unknown/missing).
     * @param resolvedFileExists Whether a matching FLAC file was resolved on disk.
     * @param resolvedFileName Actual filename of the resolved FLAC file, if any.
     */
    fun validate(
        parsed: ParsedCueSheet,
        sampleRate: Int,
        totalFlacSamples: Long,
        resolvedFileExists: Boolean,
        resolvedFileName: String?
    ): ValidatedCueResult {
        val effectiveSampleRate = if (sampleRate > 0) sampleRate else 44100
        val rawTracks = parsed.rawTracks

        var invalidIndexReason: String? = null
        if (parsed.hasMalformedGlobalTimestamp) {
            invalidIndexReason = "Malformed TRACK or INDEX timestamp in CUE sheet"
        } else if (rawTracks.isEmpty()) {
            invalidIndexReason = "No AUDIO tracks declared in CUE sheet"
        }

        val entries = mutableListOf<CueTrackEntry>()
        var prevIndex01Frames = -1L

        for (i in rawTracks.indices) {
            val raw = rawTracks[i]
            if (raw.hasMalformedTimestamp || raw.index01Frames == null) {
                if (invalidIndexReason == null) {
                    invalidIndexReason = "Track ${raw.trackNumber} has missing or invalid INDEX 01 timestamp"
                }
            }
            val idx01Frames = raw.index01Frames ?: 0L
            if (idx01Frames < prevIndex01Frames && invalidIndexReason == null) {
                invalidIndexReason = "Track ${raw.trackNumber} INDEX 01 precedes previous track"
            }
            prevIndex01Frames = maxOf(prevIndex01Frames, idx01Frames)

            val startSample = framesToSampleOffset(idx01Frames, effectiveSampleRate)
            val endSample = if (i + 1 < rawTracks.size) {
                val next = rawTracks[i + 1]
                val nextBoundaryFrames = next.index00Frames?.takeIf {
                    it >= idx01Frames && (next.index01Frames == null || it <= next.index01Frames)
                } ?: next.index01Frames ?: idx01Frames
                framesToSampleOffset(nextBoundaryFrames, effectiveSampleRate)
            } else {
                totalFlacSamples
            }

            entries += CueTrackEntry(
                trackNumber = raw.trackNumber,
                title = raw.title.ifBlank { "Track ${raw.trackNumber.toString().padStart(2, '0')}" },
                performer = raw.performer.ifBlank { parsed.albumPerformer },
                index00Ms = raw.index00Frames?.let { framesToMillis(it) },
                index01Ms = framesToMillis(idx01Frames),
                startSample = startSample,
                endSample = endSample
            )
        }

        // Check declared file vs actual resolved FLAC file
        val declared = parsed.declaredAudioFile
        val declaredExt = declared.substringAfterLast('.', "").lowercase()
        val hasWrongExtensionOrName = resolvedFileExists && resolvedFileName != null &&
            (!declared.equals(resolvedFileName, ignoreCase = true) || declaredExt != "flac")

        // Check sample count mismatch against actual FLAC totalSamples
        val hasSampleMismatch = resolvedFileExists && totalFlacSamples > 0L && entries.any { entry ->
            entry.startSample >= totalFlacSamples
        }

        val (issueType, description, canRepair) = when {
            !resolvedFileExists -> Triple(
                CueIssueType.MISSING_FILE,
                if (declared.isBlank()) {
                    "No FILE directive found in CUE sheet"
                } else {
                    "Referenced audio file '$declared' not found in directory"
                },
                false
            )
            hasWrongExtensionOrName -> Triple(
                CueIssueType.WRONG_EXTENSION,
                "CUE references '$declared' instead of '$resolvedFileName'",
                true
            )
            hasSampleMismatch -> Triple(
                CueIssueType.SAMPLE_COUNT_MISMATCH,
                "CUE track indices exceed FLAC totalSamples ($totalFlacSamples samples)",
                false
            )
            invalidIndexReason != null -> Triple(
                CueIssueType.INVALID_INDEX,
                invalidIndexReason,
                false
            )
            parsed.encodingDetected == "Windows-1252" || parsed.hasReplacementChars -> Triple(
                CueIssueType.ENCODING_WARNING,
                "Non-UTF-8 encoding detected (${parsed.encodingDetected}); re-save as UTF-8 recommended",
                true
            )
            else -> Triple(
                CueIssueType.NONE,
                "CUE sheet verified (${entries.size} tracks, ${parsed.encodingDetected})",
                false
            )
        }

        return ValidatedCueResult(
            parsed = parsed,
            tracks = entries,
            issueType = issueType,
            issueDescription = description,
            canAutoRepair = canRepair
        )
    }

    /**
     * Rewrites `FILE "..." ...` directives in [cueText] to point cleanly to [targetFlacFileName]
     * while preserving all `REM`, `TITLE`, `PERFORMER`, `TRACK`, and `INDEX` lines verbatim.
     */
    fun repairCueText(cueText: String, targetFlacFileName: String): String {
        val escapedName = targetFlacFileName.replace("\"", "'")
        val lineSeparator = if (cueText.contains("\r\n")) "\r\n" else "\n"
        val fileRegex = Regex("""^(\s*FILE\s+)(?:"[^"]*"|\S+)(\s+\S+)?\s*$""", RegexOption.IGNORE_CASE)

        val lines = cueText
            .trimStart('\uFEFF')
            .split(Regex("\r?\n"))

        var replacedAny = false
        val repairedLines = lines.map { line ->
            val match = fileRegex.matchEntire(line)
            if (match != null) {
                replacedAny = true
                val prefix = match.groupValues[1]
                "${prefix}\"$escapedName\" WAVE"
            } else {
                line
            }
        }.toMutableList()

        if (!replacedAny && repairedLines.isNotEmpty()) {
            val insertIdx = repairedLines.indexOfFirst {
                it.trimStart().startsWith("TRACK", ignoreCase = true)
            }.let { if (it < 0) repairedLines.size else it }
            repairedLines.add(insertIdx, "FILE \"$escapedName\" WAVE")
        }

        return repairedLines.joinToString(lineSeparator)
    }

    private fun parseFileDirective(rest: String): Pair<String, String> {
        if (rest.isEmpty()) return "" to ""
        return if (rest.startsWith('"')) {
            val closingIdx = rest.indexOf('"', startIndex = 1)
            if (closingIdx > 0) {
                val file = rest.substring(1, closingIdx)
                val type = rest.substring(closingIdx + 1).trim().uppercase()
                file to type
            } else {
                rest.trim('"') to ""
            }
        } else {
            val parts = rest.split(Regex("\\s+"))
            val type = if (parts.size > 1) parts.last().uppercase() else ""
            val file = if (parts.size > 1) parts.dropLast(1).joinToString(" ") else rest
            file to type
        }
    }

    private fun unquote(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
    }
}
