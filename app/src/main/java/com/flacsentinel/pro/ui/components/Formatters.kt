package com.flacsentinel.pro.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.ExportFormat
import com.flacsentinel.pro.core.model.LrcLine
import com.flacsentinel.pro.core.model.TrackUiModel
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIdx = 0
    while (value >= 1024.0 && unitIdx < units.lastIndex) {
        value /= 1024.0
        unitIdx++
    }
    return when {
        unitIdx <= 1 -> String.format(Locale.US, "%.0f %s", value, units[unitIdx])
        unitIdx == 2 -> String.format(Locale.US, "%.1f %s", value, units[unitIdx])
        else -> String.format(Locale.US, "%.2f %s", value, units[unitIdx])
    }
}

fun formatDurationMs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000L
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    return buildString(8) {
        if (hours > 0L) {
            append(hours)
            append(':')
        }
        if (minutes < 10L) append('0')
        append(minutes)
        append(':')
        if (seconds < 10L) append('0')
        append(seconds)
    }
}

fun formatTimePreciseMs(ms: Long): String {
    val safeMs = ms.coerceAtLeast(0L)
    val totalSec = safeMs / 1000L
    val minutes = totalSec / 60L
    val seconds = totalSec % 60L
    val millis = safeMs % 1000L
    return String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
}

fun formatSampleRateKhz(sampleRate: Int): String {
    if (sampleRate <= 0) return "-- kHz"
    val khz = sampleRate / 1000.0
    return if (sampleRate % 1000 == 0) {
        String.format(Locale.US, "%.0f kHz", khz)
    } else {
        String.format(Locale.US, "%.1f kHz", khz)
    }
}

fun formatShortSpec(bitDepth: Int, sampleRate: Int): String {
    if (sampleRate <= 0) return if (bitDepth > 0) "${bitDepth}-bit" else "--"
    val khzStr = if (sampleRate % 1000 == 0) {
        (sampleRate / 1000).toString()
    } else {
        String.format(Locale.US, "%.1f", sampleRate / 1000.0)
    }
    return if (bitDepth > 0) "$bitDepth/$khzStr" else "${khzStr}k"
}

fun formatBitDepthSampleRate(bitDepth: Int, sampleRate: Int): String {
    val bd = if (bitDepth > 0) "$bitDepth-bit" else "--bit"
    return "$bd/${formatSampleRateKhz(sampleRate)}"
}

fun formatFrequencyHz(hz: Float): String {
    return if (hz >= 1000f) {
        val khz = hz / 1000f
        if ((khz * 100f).roundToInt() % 100 == 0) {
            String.format(Locale.US, "%.0f kHz", khz)
        } else if ((khz * 10f).roundToInt() % 10 == 0) {
            String.format(Locale.US, "%.1f kHz", khz)
        } else {
            String.format(Locale.US, "%.2f kHz", khz)
        }
    } else {
        String.format(Locale.US, "%.0f Hz", hz)
    }
}

fun formatSignedDb(db: Float): String {
    return if (db >= 0f) {
        String.format(Locale.US, "+%.1f dB", db)
    } else {
        String.format(Locale.US, "%.1f dB", db)
    }
}

private val LRC_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?]""")

/**
 * Parses standard and multi-timestamp LRC text into sorted [LrcLine] entries.
 */
fun parseLrcLyrics(raw: String): List<LrcLine> {
    if (raw.isBlank()) return emptyList()
    val parsed = ArrayList<LrcLine>()
    raw.lineSequence().forEach { line ->
        val matches = LRC_TAG_REGEX.findAll(line).toList()
        if (matches.isEmpty()) return@forEach
        val lyricText = LRC_TAG_REGEX.replace(line, "").trim()
        for (match in matches) {
            val min = match.groupValues[1].toLongOrNull() ?: continue
            val sec = match.groupValues[2].toLongOrNull() ?: continue
            val fracRaw = match.groupValues[3]
            val millis = when (fracRaw.length) {
                0 -> 0L
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                else -> fracRaw.take(3).toLongOrNull() ?: 0L
            }
            val timestampMs = (min * 60_000L) + (sec * 1_000L) + millis
            parsed.add(LrcLine(timestampMs = timestampMs, text = lyricText.ifEmpty { "···" }))
        }
    }
    return parsed.sortedBy { it.timestampMs }
}

fun takePersistableTreePermission(context: Context, uri: Uri) {
    val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    runCatching {
        context.contentResolver.takePersistableUriPermission(uri, rwFlags)
    }.recoverCatching {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}

fun shareExportedFile(context: Context, file: File, format: ExportFormat): Result<Unit> = runCatching {
    val authority = "${context.packageName}.fileprovider"
    val contentUri = FileProvider.getUriForFile(context, authority, file)
    val mimeType = when (format) {
        ExportFormat.JSON -> "application/json"
        ExportFormat.CSV -> "text/csv"
        ExportFormat.HTML -> "text/html"
    }
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, contentUri)
        putExtra(Intent.EXTRA_SUBJECT, "FLAC Sentinel Pro Audit Report (${format.name})")
        clipData = ClipData.newRawUri("FLAC Sentinel Audit Report", contentUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(sendIntent, "Export Forensic Audit (${format.name})").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}

fun formatAuditCodecDisplay(
    codec: String?,
    fileName: String? = null,
    documentUri: String? = null
): String {
    val norm = codec?.trim().orEmpty().uppercase(Locale.US)
    val inferred = norm.ifBlank {
        val path = (fileName?.ifBlank { null } ?: documentUri.orEmpty()).lowercase(Locale.US)
            .substringBefore('?').substringBefore('#')
        when {
            path.endsWith(".m4a") || path.endsWith(".mp4") -> "ALAC"
            path.endsWith(".wav") || path.endsWith(".wave") -> "WAV"
            path.endsWith(".aiff") || path.endsWith(".aif") -> "AIFF"
            else -> "FLAC"
        }
    }
    return when (inferred) {
        "ALAC" -> "ALAC (Apple Lossless)"
        "AAC" -> "AAC (Lossy M4A)"
        "FLAC" -> "FLAC (Free Lossless)"
        "WAV" -> "WAV (Uncompressed PCM)"
        "AIFF" -> "AIFF (Apple PCM)"
        else -> inferred
    }
}

fun formatDetectedCutoffSummary(track: TrackUiModel): String {
    val nyquist = if (track.sampleRate > 0) track.sampleRate * 0.5f else 22_050f
    val rawRoll = if (track.rollOffHz > 0f) track.rollOffHz else nyquist
    val clampedRoll = rawRoll.coerceIn(0f, nyquist)
    val khzStr = String.format(Locale.US, "%.1f kHz", clampedRoll / 1000f)
    return when (track.verdict) {
        AuditVerdict.VERIFIED_LOSSLESS -> when {
            track.sampleRate >= 88_200 -> "$khzStr (True Hi-Res)"
            clampedRoll >= 20_500f -> "$khzStr (True CD Lossless)"
            else -> "$khzStr (Lossless Master)"
        }
        AuditVerdict.FAKE_HIRES_UPSAMPLE -> "$khzStr (CD Shelf in Hi-Res)"
        AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> "$khzStr (Lossy Cutoff)"
        AuditVerdict.MD5_MISMATCH,
        AuditVerdict.CRC_ERROR,
        AuditVerdict.BROKEN_CUE -> "$khzStr (Stream Warning)"
        AuditVerdict.UNTAGGED -> "$khzStr (True Lossless)"
        AuditVerdict.PENDING -> "Pending Audit"
    }
}

fun formatVerdictInspectorLabel(verdict: AuditVerdict): String = when (verdict) {
    AuditVerdict.VERIFIED_LOSSLESS -> "VERIFIED LOSSLESS"
    AuditVerdict.FAKE_HIRES_UPSAMPLE,
    AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> "UPSAMPLED"
    AuditVerdict.MD5_MISMATCH -> "MD5 MISMATCH"
    AuditVerdict.CRC_ERROR -> "CRC ERROR"
    AuditVerdict.BROKEN_CUE -> "BROKEN CUE"
    AuditVerdict.UNTAGGED -> "VERIFIED LOSSLESS"
    AuditVerdict.PENDING -> "PENDING"
}
