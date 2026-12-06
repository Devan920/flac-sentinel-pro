package com.flacsentinel.pro.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.CueIssueType
import com.flacsentinel.pro.core.model.PlaybackTier

/**
 * Audiophile dark palette + translucent glass tokens for FLAC Sentinel Pro.
 */
object SentinelColors {
    // Requested Audiophile Palette
    val DeepBackground = Color(0xFF0F1115)
    val SurfaceCard = Color(0xFF161B22)
    val SurfaceCardElevated = Color(0xFF1A1D24)
    val LosslessBadgeFill = Color(0xFF112921)

    // Backwards-compatible semantic surface aliases
    val OledBlack = DeepBackground
    val ObsidianDeep = Color(0xFF12151B)
    val ObsidianElevated = SurfaceCardElevated

    // Monochrome translucent glass & elevated layers
    val GlassSurfacePrimary = Color(0xE0161B22)
    val GlassSurfaceSecondary = Color(0xCC1A1D24)
    val GlassSurfaceBright = Color(0xF01E232D)
    val GlassOverlayDark = Color(0xEB0F1115)

    // Crisp hairline borders & specular highlights
    val GlassBorderHairline = Color.White.copy(alpha = 0.09f)
    val GlassBorderSubtle = Color.White.copy(alpha = 0.06f)
    val GlassBorderStrong = Color.White.copy(alpha = 0.18f)
    val GlassSpecularTop = Color.White.copy(alpha = 0.14f)

    val GlassSpecularBorderBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.18f),
            Color.White.copy(alpha = 0.07f),
            Color.White.copy(alpha = 0.03f)
        )
    )

    val GlassSheenBrush: Brush = Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.045f),
            Color.White.copy(alpha = 0.01f),
            Color.Transparent
        )
    )

    // Semantic forensic & audiophile status tints
    val VerifiedCyan = Color(0xFF52E5FF)
    val WarningAmber = Color(0xFFFFB454)
    val AlertCrimson = Color(0xFFFF4D6D)
    val BitPerfectEmerald = Color(0xFF00E676)
    val NeonGreen = BitPerfectEmerald
    val PendingSlate = Color(0xFF8B949E)

    // Typography hierarchy
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFF8B949E)
    val TextTertiary = Color(0xFF636C76)
}

fun AuditVerdict.accentColor(): Color = when (this) {
    AuditVerdict.VERIFIED_LOSSLESS -> SentinelColors.VerifiedCyan
    AuditVerdict.LOSSY_TRANSCODE_SUSPECT,
    AuditVerdict.UNTAGGED -> SentinelColors.WarningAmber
    AuditVerdict.FAKE_HIRES_UPSAMPLE,
    AuditVerdict.MD5_MISMATCH,
    AuditVerdict.CRC_ERROR,
    AuditVerdict.BROKEN_CUE -> SentinelColors.AlertCrimson
    AuditVerdict.PENDING -> SentinelColors.PendingSlate
}

fun AuditVerdict.shortLabel(): String = when (this) {
    AuditVerdict.PENDING -> "PENDING"
    AuditVerdict.VERIFIED_LOSSLESS -> "VERIFIED"
    AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> "TRANSCODE"
    AuditVerdict.FAKE_HIRES_UPSAMPLE -> "FAKE HI-RES"
    AuditVerdict.MD5_MISMATCH -> "MD5 MISMATCH"
    AuditVerdict.CRC_ERROR -> "CRC ERROR"
    AuditVerdict.BROKEN_CUE -> "BROKEN CUE"
    AuditVerdict.UNTAGGED -> "UNTAGGED"
}

fun CueIssueType.accentColor(): Color = when (this) {
    CueIssueType.NONE -> SentinelColors.BitPerfectEmerald
    CueIssueType.WRONG_EXTENSION,
    CueIssueType.ENCODING_WARNING -> SentinelColors.WarningAmber
    CueIssueType.MISSING_FILE,
    CueIssueType.SAMPLE_COUNT_MISMATCH,
    CueIssueType.INVALID_INDEX -> SentinelColors.AlertCrimson
}

fun CueIssueType.displayLabel(): String = when (this) {
    CueIssueType.NONE -> "VALID"
    CueIssueType.MISSING_FILE -> "MISSING FILE"
    CueIssueType.WRONG_EXTENSION -> "WRONG EXT"
    CueIssueType.SAMPLE_COUNT_MISMATCH -> "SAMPLE MISMATCH"
    CueIssueType.INVALID_INDEX -> "INVALID INDEX"
    CueIssueType.ENCODING_WARNING -> "ENCODING WARN"
}

fun PlaybackTier.displayLabel(): String = when (this) {
    PlaybackTier.USB_UAC2_EXCLUSIVE -> "USB UAC2 Exclusive"
    PlaybackTier.ANDROID_BIT_PERFECT_HAL -> "Android 14 Bit-Perfect HAL"
    PlaybackTier.OBOE_EXCLUSIVE_FALLBACK -> "Oboe Exclusive"
}

fun PlaybackTier.shortTag(): String = when (this) {
    PlaybackTier.USB_UAC2_EXCLUSIVE -> "UAC2 DIRECT"
    PlaybackTier.ANDROID_BIT_PERFECT_HAL -> "HAL BIT-PERFECT"
    PlaybackTier.OBOE_EXCLUSIVE_FALLBACK -> "OBOE EXCL"
}
