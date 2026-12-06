package com.flacsentinel.pro.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.PlaybackTelemetry
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import com.flacsentinel.pro.ui.theme.shortTag

/**
 * Pure OLED #050507 backdrop with ultra-subtle frosted obsidian refraction behind liquid-glass panels.
 */
@Composable
fun LiquidAmbientBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SentinelColors.OledBlack)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            SentinelColors.VerifiedCyan.copy(alpha = 0.055f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.14f, size.height * 0.08f),
                        radius = size.maxDimension * 0.45f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            SentinelColors.BitPerfectEmerald.copy(alpha = 0.04f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.88f, size.height * 0.78f),
                        radius = size.maxDimension * 0.42f
                    )
                )
            },
        content = content
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    containerColor: Color = Color(0xE6121216),
    borderColor: Color = Color(0x1FFFFFFF),
    selected: Boolean = false,
    accentColor: Color = SentinelColors.VerifiedCyan,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val isInteractive = onClick != null || onLongClick != null
    val resolvedBorder = if (selected) accentColor.copy(alpha = 0.65f) else borderColor
    val resolvedBg = if (selected) Color(0xE618202C) else containerColor

    if (!isInteractive) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(resolvedBg)
                .border(width = 1.dp, color = resolvedBorder, shape = shape)
                .padding(contentPadding),
            content = content
        )
        return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "glassCardScale"
    )
    val clickModifier = when {
        onClick != null && onLongClick != null -> Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick
        )
        else -> Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick!!
        )
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(shape)
            .background(resolvedBg)
            .border(width = 1.dp, color = resolvedBorder, shape = shape)
            .then(clickModifier)
            .padding(contentPadding),
        content = content
    )
}

@Composable
fun LiquidGlassPill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accentColor: Color = SentinelColors.TextSecondary,
    containerColor: Color = SentinelColors.GlassSurfaceSecondary,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val border by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.65f) else SentinelColors.GlassBorderHairline,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pillBorder"
    )
    val bg by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.16f) else containerColor,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pillBg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) accentColor else SentinelColors.TextPrimary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "pillText"
    )

    Surface(
        modifier = modifier
            .clip(CircleShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = text,
                style = SentinelTheme.telemetry.badge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun TelemetryBadge(
    label: String,
    accentColor: Color = SentinelColors.TextSecondary,
    modifier: Modifier = Modifier,
    filledAlpha: Float = 0.12f
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accentColor.copy(alpha = filledAlpha))
            .border(1.dp, accentColor.copy(alpha = 0.34f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = SentinelTheme.telemetry.micro,
            fontWeight = FontWeight.SemiBold,
            color = accentColor,
            maxLines = 1
        )
    }
}

@Composable
fun StatusCounterTile(
    label: String,
    count: Int,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.16f) else SentinelColors.GlassSurfaceSecondary,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "counterBg"
    )
    val border by animateColorAsState(
        targetValue = if (selected) accentColor.copy(alpha = 0.72f) else SentinelColors.GlassBorderHairline,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "counterBorder"
    )

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .background(SentinelColors.GlassSheenBrush)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) accentColor else SentinelColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = count.toString(),
            style = SentinelTheme.telemetry.displayMetric,
            color = SentinelColors.TextPrimary,
            maxLines = 1
        )
    }
}

@Composable
fun HairlineDivider(
    modifier: Modifier = Modifier,
    color: Color = SentinelColors.GlassBorderSubtle
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(color)
    )
}

@Composable
fun SignalPathChip(
    telemetry: PlaybackTelemetry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isBitPerfect = telemetry.dspBypassed && telemetry.lufsNormalizeGainDb == 0f
    val chipColor = when {
        isBitPerfect && telemetry.dacLocked -> SentinelColors.BitPerfectEmerald
        isBitPerfect -> SentinelColors.VerifiedCyan
        else -> SentinelColors.WarningAmber
    }
    val prefix = when {
        isBitPerfect -> "BIT-PERFECT"
        telemetry.lufsNormalizeGainDb != 0f -> "LUFS MATCH"
        else -> telemetry.activeTier.shortTag()
    }
    val spec = "${telemetry.bitDepth}-bit/${formatSampleRateKhz(telemetry.sampleRate).replace(" ", "")}"

    val infiniteTransition = rememberInfiniteTransition(label = "dacPulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(chipColor.copy(alpha = 0.13f))
            .border(1.dp, chipColor.copy(alpha = 0.45f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(
                    if (telemetry.isPlaying && telemetry.dacLocked) {
                        chipColor.copy(alpha = pulseAlpha)
                    } else {
                        chipColor
                    }
                )
        )
        Icon(
            imageVector = if (isBitPerfect) Icons.Rounded.Lock else Icons.Rounded.Speed,
            contentDescription = null,
            tint = chipColor,
            modifier = Modifier.size(12.dp)
        )
        Text(
            text = "$prefix • $spec",
            style = SentinelTheme.telemetry.badge,
            color = chipColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TrackArtworkThumbnail(
    coverArtUri: String,
    contentDescription: String?,
    size: Dp = 54.dp,
    cornerRadius: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val targetPx = remember(size, density) {
        with(density) { size.roundToPx().coerceIn(64, 256) }
    }
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF1A1E28),
                        SentinelColors.ObsidianElevated,
                        SentinelColors.OledBlack
                    )
                )
            )
            .border(1.dp, SentinelColors.GlassBorderHairline, shape),
        contentAlignment = Alignment.Center
    ) {
        // Minimal dark vinyl disc fallback
        Box(
            modifier = Modifier
                .size(size * 0.62f)
                .clip(CircleShape)
                .background(Color(0xFF101218))
                .border(1.dp, Color.White.copy(alpha = 0.08f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Album,
                contentDescription = null,
                tint = SentinelColors.TextTertiary,
                modifier = Modifier.size(size * 0.36f)
            )
        }
        if (coverArtUri.isNotBlank()) {
            val request = remember(coverArtUri, targetPx) {
                ImageRequest.Builder(context)
                    .data(coverArtUri)
                    .size(targetPx, targetPx)
                    .crossfade(150)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun SectionHeaderRow(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = SentinelColors.TextPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextSecondary
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}
