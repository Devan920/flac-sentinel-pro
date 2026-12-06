package com.flacsentinel.pro.domain

import android.content.Context
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.ExportFormat
import com.flacsentinel.pro.core.model.LibrarySummary
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.local.FlacSentinelDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Exports forensic library audit tracks & summary statistics into formatted JSON, CSV,
 * and dark-mode HTML reports stored under `context.cacheDir/exports/` for FileProvider sharing.
 */
class AuditReportExporter(
    private val context: Context,
    private val database: FlacSentinelDatabase
) : ReportExporter {

    private val appContext = context.applicationContext

    override suspend fun exportAuditReport(format: ExportFormat): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val tracks = database.libraryDao().getAllTracksSnapshot().map { it.toUiModel() }
                val summary = computeSummary(tracks)
                val generatedAtIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now())

                val exportDir = File(appContext.cacheDir, "exports").apply { mkdirs() }
                val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
                    .withZone(ZoneOffset.UTC)
                    .format(Instant.now())

                val (extension, content) = when (format) {
                    ExportFormat.JSON -> "json" to formatJson(tracks, summary, generatedAtIso)
                    ExportFormat.CSV -> "csv" to formatCsv(tracks)
                    ExportFormat.HTML -> "html" to formatHtml(tracks, summary, generatedAtIso)
                }

                val outFile = File(exportDir, "flac_sentinel_audit_${stamp}.$extension")
                outFile.writeText(content, Charsets.UTF_8)
                outFile
            }
        }

    @Serializable
    internal data class ExportSummaryDto(
        val totalTracks: Int,
        val totalSizeBytes: Long,
        val averageDr: Float,
        val verifiedLosslessCount: Int,
        val fakeOrTranscodeCount: Int,
        val corruptOrCueCount: Int,
        val untaggedCount: Int
    )

    @Serializable
    internal data class ExportTrackDto(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String,
        val trackNumber: Int,
        val discNumber: Int,
        val year: String,
        val genre: String,
        val fileName: String,
        val relativePath: String,
        val fileSizeBytes: Long,
        val sampleRate: Int,
        val bitDepth: Int,
        val channels: Int,
        val bitrateKbps: Int,
        val durationMs: Long,
        val totalSamples: Long,
        val startSample: Long,
        val endSample: Long,
        val isCueVirtualTrack: Boolean,
        val streaminfoMd5: String,
        val computedMd5: String,
        val md5Match: Boolean,
        val crcErrorCount: Int,
        val rollOffHz: Float,
        val ultrasonicNoiseFloorDb: Float,
        val integratedLufs: Float,
        val truePeakDbtp: Float,
        val drScore: Int,
        val verdict: String
    )

    @Serializable
    internal data class ExportReportDto(
        val generator: String,
        val generatedAtUtc: String,
        val summary: ExportSummaryDto,
        val tracks: List<ExportTrackDto>
    )

    companion object {
        private val prettyJson = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        fun computeSummary(tracks: List<TrackUiModel>): LibrarySummary {
            val drValues = tracks.filter { it.drScore > 0 }.map { it.drScore }
            val avgDr = if (drValues.isEmpty()) 0f else drValues.average().toFloat()
            return LibrarySummary(
                totalTracks = tracks.size,
                totalSizeBytes = tracks.sumOf { it.fileSizeBytes },
                averageDr = avgDr,
                verifiedLosslessCount = tracks.count { it.verdict == AuditVerdict.VERIFIED_LOSSLESS },
                fakeOrTranscodeCount = tracks.count {
                    it.verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE ||
                        it.verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT
                },
                corruptOrCueCount = tracks.count {
                    it.verdict == AuditVerdict.MD5_MISMATCH ||
                        it.verdict == AuditVerdict.CRC_ERROR ||
                        it.verdict == AuditVerdict.BROKEN_CUE
                },
                untaggedCount = tracks.count {
                    it.verdict == AuditVerdict.UNTAGGED ||
                        it.title.isBlank() ||
                        it.artist.isBlank() ||
                        it.artist == "Unknown Artist"
                }
            )
        }

        fun formatJson(
            tracks: List<TrackUiModel>,
            summary: LibrarySummary = computeSummary(tracks),
            generatedAtUtc: String = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
        ): String {
            val dto = ExportReportDto(
                generator = "FLAC Sentinel Pro",
                generatedAtUtc = generatedAtUtc,
                summary = ExportSummaryDto(
                    totalTracks = summary.totalTracks,
                    totalSizeBytes = summary.totalSizeBytes,
                    averageDr = summary.averageDr,
                    verifiedLosslessCount = summary.verifiedLosslessCount,
                    fakeOrTranscodeCount = summary.fakeOrTranscodeCount,
                    corruptOrCueCount = summary.corruptOrCueCount,
                    untaggedCount = summary.untaggedCount
                ),
                tracks = tracks.map { t ->
                    ExportTrackDto(
                        id = t.id,
                        title = t.title,
                        artist = t.artist,
                        album = t.album,
                        albumArtist = t.albumArtist,
                        trackNumber = t.trackNumber,
                        discNumber = t.discNumber,
                        year = t.year,
                        genre = t.genre,
                        fileName = t.fileName,
                        relativePath = t.relativePath,
                        fileSizeBytes = t.fileSizeBytes,
                        sampleRate = t.sampleRate,
                        bitDepth = t.bitDepth,
                        channels = t.channels,
                        bitrateKbps = t.bitrateKbps,
                        durationMs = t.durationMs,
                        totalSamples = t.totalSamples,
                        startSample = t.startSample,
                        endSample = t.endSample,
                        isCueVirtualTrack = t.isCueVirtualTrack,
                        streaminfoMd5 = t.streaminfoMd5,
                        computedMd5 = t.computedMd5,
                        md5Match = t.md5Match,
                        crcErrorCount = t.crcErrorCount,
                        rollOffHz = t.rollOffHz,
                        ultrasonicNoiseFloorDb = t.ultrasonicNoiseFloorDb,
                        integratedLufs = t.integratedLufs,
                        truePeakDbtp = t.truePeakDbtp,
                        drScore = t.drScore,
                        verdict = t.verdict.name
                    )
                }
            )
            return prettyJson.encodeToString(dto)
        }

        fun formatCsv(tracks: List<TrackUiModel>): String {
            val sb = StringBuilder(tracks.size * 180 + 256)
            sb.appendLine(
                "id,title,artist,album,track_number,sample_rate_hz,bit_depth,channels," +
                    "bitrate_kbps,duration_ms,file_size_bytes,dr_score,integrated_lufs," +
                    "true_peak_dbtp,roll_off_hz,ultrasonic_floor_db,md5_match,crc_errors," +
                    "streaminfo_md5,computed_md5,verdict,is_cue_virtual,relative_path"
            )
            for (t in tracks) {
                val cells = listOf(
                    t.id.toString(),
                    escapeCsv(t.title),
                    escapeCsv(t.artist),
                    escapeCsv(t.album),
                    t.trackNumber.toString(),
                    t.sampleRate.toString(),
                    t.bitDepth.toString(),
                    t.channels.toString(),
                    t.bitrateKbps.toString(),
                    t.durationMs.toString(),
                    t.fileSizeBytes.toString(),
                    t.drScore.toString(),
                    "%.2f".format(java.util.Locale.US, t.integratedLufs),
                    "%.2f".format(java.util.Locale.US, t.truePeakDbtp),
                    "%.1f".format(java.util.Locale.US, t.rollOffHz),
                    "%.1f".format(java.util.Locale.US, t.ultrasonicNoiseFloorDb),
                    t.md5Match.toString(),
                    t.crcErrorCount.toString(),
                    escapeCsv(t.streaminfoMd5),
                    escapeCsv(t.computedMd5),
                    escapeCsv(t.verdict.name),
                    t.isCueVirtualTrack.toString(),
                    escapeCsv(t.relativePath)
                )
                sb.appendLine(cells.joinToString(","))
            }
            return sb.toString()
        }

        fun formatHtml(
            tracks: List<TrackUiModel>,
            summary: LibrarySummary = computeSummary(tracks),
            generatedAtUtc: String = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
        ): String {
            val totalMb = summary.totalSizeBytes / (1024.0 * 1024.0)
            return buildString(tracks.size * 320 + 2048) {
                appendLine("<!DOCTYPE html>")
                appendLine("<html lang=\"en\">")
                appendLine("<head>")
                appendLine("<meta charset=\"UTF-8\" />")
                appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\" />")
                appendLine("<title>FLAC Sentinel Pro — Forensic Audit Report</title>")
                appendLine(
                    """
                    <style>
                      :root { color-scheme: dark; }
                      body { margin: 0; padding: 24px; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0B0E14; color: #E6EDF3; }
                      h1 { margin: 0 0 6px; font-size: 22px; color: #F0F6FC; }
                      .meta { color: #8B949E; font-size: 13px; margin-bottom: 20px; }
                      .cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(150px, 1fr)); gap: 12px; margin-bottom: 24px; }
                      .card { background: #131822; border: 1px solid #263042; border-radius: 10px; padding: 14px; }
                      .card-label { font-size: 11px; text-transform: uppercase; letter-spacing: 0.06em; color: #8B949E; }
                      .card-value { font-size: 22px; font-weight: 700; margin-top: 6px; color: #58A6FF; }
                      table { width: 100%; border-collapse: collapse; background: #131822; border: 1px solid #263042; border-radius: 10px; overflow: hidden; font-size: 13px; }
                      th, td { padding: 10px 12px; border-bottom: 1px solid #1E2634; text-align: left; }
                      th { background: #18202C; color: #9FB0C3; font-weight: 600; position: sticky; top: 0; }
                      tr:hover td { background: #18202D; }
                      .badge { display: inline-block; padding: 3px 8px; border-radius: 999px; font-size: 11px; font-weight: 600; }
                      .ok { background: rgba(46, 160, 67, 0.2); color: #56D364; }
                      .warn { background: rgba(210, 153, 34, 0.22); color: #E3B341; }
                      .bad { background: rgba(248, 81, 73, 0.2); color: #FF7B72; }
                      .muted { background: rgba(139, 148, 158, 0.2); color: #8B949E; }
                    </style>
                    """.trimIndent()
                )
                appendLine("</head>")
                appendLine("<body>")
                appendLine("<h1>FLAC Sentinel Pro — Forensic Audio Integrity Report</h1>")
                appendLine("<div class=\"meta\">Generated UTC: ${escapeHtml(generatedAtUtc)}</div>")
                appendLine("<div class=\"cards\">")
                appendCard("Total Tracks", summary.totalTracks.toString())
                appendCard("Total Size", "%.1f MB".format(java.util.Locale.US, totalMb))
                appendCard("Verified Lossless", summary.verifiedLosslessCount.toString())
                appendCard("Fake / Transcode", summary.fakeOrTranscodeCount.toString())
                appendCard("Corrupt / CUE", summary.corruptOrCueCount.toString())
                appendCard("Average DR", "DR%.1f".format(java.util.Locale.US, summary.averageDr))
                appendLine("</div>")
                appendLine("<table>")
                appendLine("<thead><tr><th>Title</th><th>Artist</th><th>Album</th><th>Format</th><th>DR</th><th>LUFS / dBTP</th><th>MD5</th><th>Verdict</th></tr></thead>")
                appendLine("<tbody>")
                for (t in tracks) {
                    val badgeClass = when (t.verdict) {
                        AuditVerdict.VERIFIED_LOSSLESS -> "ok"
                        AuditVerdict.FAKE_HIRES_UPSAMPLE,
                        AuditVerdict.LOSSY_TRANSCODE_SUSPECT,
                        AuditVerdict.UNTAGGED -> "warn"
                        AuditVerdict.MD5_MISMATCH,
                        AuditVerdict.CRC_ERROR,
                        AuditVerdict.BROKEN_CUE -> "bad"
                        AuditVerdict.PENDING -> "muted"
                    }
                    val formatStr = "${t.bitDepth}-bit / ${t.sampleRate} Hz"
                    val loudnessStr = "%.1f LUFS / %.2f dBTP".format(
                        java.util.Locale.US,
                        t.integratedLufs,
                        t.truePeakDbtp
                    )
                    val md5Str = if (t.md5Match) "MATCH" else "FAIL (${t.crcErrorCount} CRC)"
                    append("<tr>")
                    append("<td>${escapeHtml(t.title)}</td>")
                    append("<td>${escapeHtml(t.artist)}</td>")
                    append("<td>${escapeHtml(t.album)}</td>")
                    append("<td>${escapeHtml(formatStr)}</td>")
                    append("<td>DR${t.drScore}</td>")
                    append("<td>${escapeHtml(loudnessStr)}</td>")
                    append("<td>${escapeHtml(md5Str)}</td>")
                    append("<td><span class=\"badge $badgeClass\">${escapeHtml(t.verdict.name)}</span></td>")
                    appendLine("</tr>")
                }
                appendLine("</tbody>")
                appendLine("</table>")
                appendLine("</body>")
                appendLine("</html>")
            }
        }

        private fun StringBuilder.appendCard(label: String, value: String) {
            appendLine("<div class=\"card\"><div class=\"card-label\">${escapeHtml(label)}</div><div class=\"card-value\">${escapeHtml(value)}</div></div>")
        }

        internal fun escapeCsv(value: String): String {
            val needsQuotes = value.contains(',') ||
                value.contains('"') ||
                value.contains('\n') ||
                value.contains('\r')
            if (!needsQuotes) return value
            val escaped = value.replace("\"", "\"\"")
            return "\"$escaped\""
        }

        internal fun escapeHtml(value: String): String {
            return buildString(value.length + 16) {
                for (ch in value) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        '"' -> append("&quot;")
                        '\'' -> append("&#39;")
                        else -> append(ch)
                    }
                }
            }
        }
    }
}
