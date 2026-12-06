package com.flacsentinel.pro.ui.onboarding

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.sin

private data class OnboardingStepContent(
    val title: String,
    val description: String,
    val badgeLabel: String
)

private val onboardingSteps = listOf(
    OnboardingStepContent(
        title = "Welcome to FLAC Sentinel",
        description = "Verify true lossless audio quality and inspect spectral integrity.",
        badgeLabel = "24-BIT / 96 kHz • LOSSLESS"
    ),
    OnboardingStepContent(
        title = "Detect Fake Upscaled Files",
        description = "Spot MP3-to-FLAC transcodes with real-time frequency cut-off analysis.",
        badgeLabel = "CUT-OFF CHECK • 16.0 vs 24.0 kHz"
    ),
    OnboardingStepContent(
        title = "Detailed Audio Telemetry",
        description = "Inspect true sample rates, dynamic range, and codec integrity.",
        badgeLabel = "DR14 • -0.2 dBTP • BIT-PERFECT"
    )
)

/**
 * 3-Step Onboarding Carousel matching the Figma layout:
 * top pill dot indicators, peeking left/right showcase cards in HorizontalPager,
 * centered editorial headline + muted subtitle, and high-contrast white pill CTA.
 */
@Composable
fun OnboardingScreen(
    onCompleteOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pagerState = rememberPagerState(pageCount = { onboardingSteps.size })
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val currentStep = onboardingSteps[currentPage]

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SentinelColors.DeepBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 12.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top Bar: Centered elongated dot indicators + right "Skip" button
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(onboardingSteps.size) { index ->
                    val selected = index == currentPage
                    val dotWidth by animateDpAsState(
                        targetValue = if (selected) 24.dp else 7.dp,
                        animationSpec = spring(),
                        label = "dotWidth"
                    )
                    val dotColor by animateColorAsState(
                        targetValue = if (selected) SentinelColors.TextPrimary else SentinelColors.TextSecondary.copy(alpha = 0.45f),
                        label = "dotColor"
                    )
                    Box(
                        modifier = Modifier
                            .width(dotWidth)
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                            .clickable {
                                scope.launch { pagerState.animateScrollToPage(index) }
                            }
                    )
                }
            }

            if (currentPage < onboardingSteps.lastIndex) {
                TextButton(
                    onClick = onCompleteOnboarding,
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    Text(
                        text = "Skip",
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary
                    )
                }
            }
        }

        // Peeking Carousel Artwork Cards
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 46.dp),
            pageSpacing = 16.dp,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
        ) { page ->
            val pageOffset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
                .absoluteValue
                .coerceIn(0f, 1f)
            val cardScale = lerpFloat(0.90f, 1.0f, 1f - pageOffset)
            val cardAlpha = lerpFloat(0.38f, 1.0f, 1f - pageOffset)

            OnboardingVisualCard(
                stepIndex = page,
                badgeLabel = onboardingSteps[page].badgeLabel,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.84f)
                    .graphicsLayer {
                        scaleX = cardScale
                        scaleY = cardScale
                        alpha = cardAlpha
                    }
            )
        }

        // Headline & Muted Description
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = currentStep.title,
                style = MaterialTheme.typography.headlineSmall,
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = SentinelColors.TextPrimary,
                textAlign = TextAlign.Center
            )
            Text(
                text = currentStep.description,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = SentinelColors.TextSecondary,
                textAlign = TextAlign.Center
            )
        }

        // Crisp White Rounded Pill CTA Button ("Next" / "Get Started")
        Button(
            onClick = {
                if (currentPage < onboardingSteps.lastIndex) {
                    scope.launch { pagerState.animateScrollToPage(currentPage + 1) }
                } else {
                    onCompleteOnboarding()
                }
            },
            shape = RoundedCornerShape(28.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = SentinelColors.TextPrimary,
                contentColor = SentinelColors.DeepBackground
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
                .height(54.dp)
        ) {
            Text(
                text = if (currentPage == onboardingSteps.lastIndex) "Get Started" else "Next",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = SentinelColors.DeepBackground
            )
        }
    }
}

@Composable
private fun OnboardingVisualCard(
    stepIndex: Int,
    badgeLabel: String,
    modifier: Modifier = Modifier
) {
    val accent = when (stepIndex) {
        0 -> SentinelColors.BitPerfectEmerald
        1 -> SentinelColors.WarningAmber
        else -> SentinelColors.VerifiedCyan
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        SentinelColors.SurfaceCardElevated,
                        SentinelColors.SurfaceCard
                    )
                )
            )
            .border(
                width = 1.dp,
                color = accent.copy(alpha = 0.28f),
                shape = RoundedCornerShape(24.dp)
            )
            .padding(20.dp)
    ) {
        // Graphic illustration using crisp Compose Canvas
        when (stepIndex) {
            0 -> LosslessShieldIllustration(modifier = Modifier.fillMaxSize())
            1 -> FakeCutoffSpectrumIllustration(modifier = Modifier.fillMaxSize())
            else -> TelemetryConsoleIllustration(modifier = Modifier.fillMaxSize())
        }

        // Top Verification Pill Badge inside card
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .clip(CircleShape)
                .background(SentinelColors.LosslessBadgeFill)
                .border(1.dp, SentinelColors.BitPerfectEmerald.copy(alpha = 0.65f), CircleShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = when (stepIndex) {
                    0 -> Icons.Rounded.VerifiedUser
                    1 -> Icons.Rounded.GraphicEq
                    else -> Icons.Rounded.HighQuality
                },
                contentDescription = null,
                tint = SentinelColors.BitPerfectEmerald,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = badgeLabel,
                style = SentinelTheme.telemetry.micro,
                fontWeight = FontWeight.SemiBold,
                color = SentinelColors.BitPerfectEmerald
            )
        }
    }
}

@Composable
private fun LosslessShieldIllustration(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width * 0.5f, size.height * 0.50f)
        val maxR = size.minDimension * 0.34f

        // Subtle emerald halo rings
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    SentinelColors.BitPerfectEmerald.copy(alpha = 0.22f),
                    Color.Transparent
                ),
                center = center,
                radius = maxR * 1.45f
            ),
            radius = maxR * 1.45f,
            center = center
        )
        drawCircle(
            color = SentinelColors.BitPerfectEmerald.copy(alpha = 0.25f),
            radius = maxR,
            center = center,
            style = Stroke(width = 2.dp.toPx())
        )
        drawCircle(
            color = SentinelColors.VerifiedCyan.copy(alpha = 0.20f),
            radius = maxR * 0.72f,
            center = center,
            style = Stroke(
                width = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))
            )
        )

        // Studio Harmonic Bars
        val barCount = 28
        val barAreaWidth = size.width * 0.76f
        val startX = (size.width - barAreaWidth) * 0.5f
        val barStep = barAreaWidth / barCount
        val baseY = size.height * 0.74f
        for (i in 0 until barCount) {
            val norm = (i.toFloat() / (barCount - 1)) * 2f - 1f
            val env = (1f - norm * norm * 0.7f).coerceAtLeast(0.18f)
            val wave = (0.35f + 0.65f * kotlin.math.abs(sin(i * 0.55f))) * env
            val h = size.height * 0.22f * wave
            val c = lerp(SentinelColors.BitPerfectEmerald, SentinelColors.VerifiedCyan, i.toFloat() / barCount)
            drawRoundRect(
                color = c,
                topLeft = Offset(startX + i * barStep + 2f, baseY - h),
                size = Size((barStep - 4f).coerceAtLeast(3f), h),
                cornerRadius = CornerRadius(4f, 4f)
            )
        }
    }
}

@Composable
private fun FakeCutoffSpectrumIllustration(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val left = size.width * 0.08f
        val right = size.width * 0.92f
        val top = size.height * 0.28f
        val bottom = size.height * 0.84f
        val w = right - left
        val h = bottom - top

        // Grid lines
        for (r in 0..4) {
            val y = top + (h * r / 4f)
            drawLine(
                color = Color.White.copy(alpha = 0.07f),
                start = Offset(left, y),
                end = Offset(right, y),
                strokeWidth = 1.dp.toPx()
            )
        }

        // True Lossless full-spectrum curve (emerald)
        val truePath = Path().apply {
            moveTo(left, top + h * 0.14f)
            cubicTo(
                left + w * 0.35f, top + h * 0.16f,
                left + w * 0.72f, top + h * 0.26f,
                right, top + h * 0.42f
            )
        }
        drawPath(
            path = truePath,
            color = SentinelColors.BitPerfectEmerald,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )

        // Transcode hard brickwall drop around 16 kHz (crimson)
        val shelfX = left + w * 0.56f
        val fakePath = Path().apply {
            moveTo(left, top + h * 0.22f)
            lineTo(shelfX - w * 0.04f, top + h * 0.24f)
            lineTo(shelfX + w * 0.04f, bottom - h * 0.08f)
            lineTo(right, bottom - h * 0.06f)
        }
        drawPath(
            path = fakePath,
            color = SentinelColors.AlertCrimson,
            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        )

        // Vertical shelf detector guide line
        drawLine(
            color = SentinelColors.WarningAmber.copy(alpha = 0.8f),
            start = Offset(shelfX, top),
            end = Offset(shelfX, bottom),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
        )
    }
}

@Composable
private fun TelemetryConsoleIllustration(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(top = 46.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        TelemetryPreviewRow(label = "SAMPLE RATE", value = "96.0 kHz", accent = SentinelColors.BitPerfectEmerald)
        TelemetryPreviewRow(label = "DYNAMIC RANGE", value = "DR 14 • 24-BIT", accent = SentinelColors.VerifiedCyan)
        TelemetryPreviewRow(label = "TRUE PEAK", value = "-0.2 dBTP", accent = SentinelColors.BitPerfectEmerald)
        TelemetryPreviewRow(label = "SIGNAL PATH", value = "HAL BIT-PERFECT", accent = SentinelColors.BitPerfectEmerald)
    }
}

@Composable
private fun TelemetryPreviewRow(
    label: String,
    value: String,
    accent: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SentinelColors.DeepBackground.copy(alpha = 0.72f))
            .border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = SentinelTheme.telemetry.micro,
            color = SentinelColors.TextSecondary
        )
        Text(
            text = value,
            style = SentinelTheme.telemetry.badge,
            color = accent,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float {
    return start + (stop - start) * fraction
}
