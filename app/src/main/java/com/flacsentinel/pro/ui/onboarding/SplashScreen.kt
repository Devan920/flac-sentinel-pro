package com.flacsentinel.pro.ui.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flacsentinel.pro.ui.theme.SentinelColors
import kotlinx.coroutines.delay

/**
 * Minimalist dark Splash Screen matching the Figma reference:
 * centered bold "FLAC SENTINEL" branding with bottom craft signature,
 * fading cleanly into Onboarding (first launch) or Home.
 */
@Composable
fun SplashScreen(
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnFinished by rememberUpdatedState(onSplashFinished)
    var reveal by remember { mutableStateOf(false) }

    val alphaAnim by animateFloatAsState(
        targetValue = if (reveal) 1f else 0f,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "splashAlpha"
    )
    val scaleAnim by animateFloatAsState(
        targetValue = if (reveal) 1f else 0.94f,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = "splashScale"
    )

    LaunchedEffect(Unit) {
        reveal = true
        delay(1050L)
        latestOnFinished()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SentinelColors.DeepBackground)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            SentinelColors.BitPerfectEmerald.copy(alpha = 0.06f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.46f),
                        radius = size.maxDimension * 0.36f
                    )
                )
            }
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    alpha = alphaAnim
                    scaleX = scaleAnim
                    scaleY = scaleAnim
                },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "FLAC SENTINEL",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                letterSpacing = 1.6.sp,
                color = SentinelColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "BIT-PERFECT LOSSLESS ANALYZER",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                fontSize = 10.sp,
                letterSpacing = 2.0.sp,
                color = SentinelColors.BitPerfectEmerald.copy(alpha = 0.82f)
            )
        }

        Text(
            text = "Crafted By Devanarayanan",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = SentinelColors.TextSecondary.copy(alpha = 0.78f),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer { alpha = alphaAnim }
        )
    }
}
