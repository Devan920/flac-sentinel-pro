package com.flacsentinel.pro.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class SentinelTelemetryTypography(
    val displayMetric: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.3).sp
    ),
    val metric: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp
    ),
    val badge: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp
    ),
    val micro: TextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.3.sp
    )
)

val LocalSentinelTelemetryTypography = staticCompositionLocalOf { SentinelTelemetryTypography() }

private val SentinelDarkColorScheme = darkColorScheme(
    primary = SentinelColors.BitPerfectEmerald,
    onPrimary = SentinelColors.DeepBackground,
    primaryContainer = SentinelColors.LosslessBadgeFill,
    onPrimaryContainer = SentinelColors.BitPerfectEmerald,
    secondary = SentinelColors.VerifiedCyan,
    onSecondary = SentinelColors.DeepBackground,
    secondaryContainer = SentinelColors.SurfaceCardElevated,
    onSecondaryContainer = SentinelColors.TextPrimary,
    tertiary = SentinelColors.WarningAmber,
    onTertiary = SentinelColors.DeepBackground,
    background = SentinelColors.DeepBackground,
    onBackground = SentinelColors.TextPrimary,
    surface = SentinelColors.SurfaceCard,
    onSurface = SentinelColors.TextPrimary,
    surfaceVariant = SentinelColors.SurfaceCardElevated,
    onSurfaceVariant = SentinelColors.TextSecondary,
    surfaceContainerLowest = SentinelColors.DeepBackground,
    surfaceContainerLow = SentinelColors.ObsidianDeep,
    surfaceContainer = SentinelColors.SurfaceCard,
    surfaceContainerHigh = SentinelColors.SurfaceCardElevated,
    surfaceContainerHighest = SentinelColors.GlassSurfaceBright,
    outline = SentinelColors.GlassBorderHairline,
    outlineVariant = SentinelColors.GlassBorderSubtle,
    error = SentinelColors.AlertCrimson,
    onError = SentinelColors.DeepBackground
)

private val SentinelMaterialTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp,
        color = SentinelColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        color = SentinelColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        color = SentinelColors.TextPrimary
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = SentinelColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = SentinelColors.TextSecondary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = SentinelColors.TextSecondary
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
        color = SentinelColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        letterSpacing = 0.5.sp,
        color = SentinelColors.TextTertiary
    )
)

object SentinelTheme {
    val telemetry: SentinelTelemetryTypography
        @Composable
        get() = LocalSentinelTelemetryTypography.current
}

@Composable
fun SentinelTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalSentinelTelemetryTypography provides SentinelTelemetryTypography()
    ) {
        MaterialTheme(
            colorScheme = SentinelDarkColorScheme,
            typography = SentinelMaterialTypography,
            content = content
        )
    }
}
