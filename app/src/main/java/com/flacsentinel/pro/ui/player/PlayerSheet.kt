package com.flacsentinel.pro.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.PlaybackControlState
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.springPressScale
import kotlinx.coroutines.flow.StateFlow

private val MiniPlayerEmerald = Color(0xFF1ED760)
private val MiniPlayerAmber = Color(0xFFFFB454)
private val MiniPlayerCrimson = Color(0xFFFF4D6D)

/**
 * Persistent glassmorphic Floating Mini-Player Bar docked smoothly above bottom navigation:
 * displays rounded artwork, marquee scrolling track title, artist + format badge,
 * spring-animated Play/Pause & Next controls, swipe gestures, and hairline progress track.
 */
@Composable
fun MiniPlayerBar(
    currentTrack: TrackUiModel,
    playbackState: PlaybackControlState,
    positionFlow: StateFlow<Long>,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit = {},
    onSkipNext: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val trackKey = "${currentTrack.documentUri}_${currentTrack.id}"

    val dur = (playbackState.durationMs.takeIf { it > 0L } ?: currentTrack.durationMs).coerceAtLeast(1L)
    val bitDepth = playbackState.bitDepth.takeIf { it > 0 } ?: currentTrack.bitDepth.takeIf { it > 0 } ?: 24
    val codec = currentTrack.codec.ifBlank {
        detectSourceCodecLabel(currentTrack.fileName, currentTrack.documentUri)
    }

    val isSuspect = currentTrack.verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE ||
        currentTrack.verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT
    val isCorrupt = currentTrack.verdict == AuditVerdict.MD5_MISMATCH ||
        currentTrack.verdict == AuditVerdict.CRC_ERROR ||
        currentTrack.verdict == AuditVerdict.BROKEN_CUE

    val accentColor = when {
        isCorrupt -> MiniPlayerCrimson
        isSuspect -> MiniPlayerAmber
        else -> MiniPlayerEmerald
    }
    val specSubtitle = when {
        isCorrupt -> "${bitDepth}-BIT • CRC WARN"
        isSuspect -> "${bitDepth}-BIT • UPSAMPLED"
        else -> "${bitDepth}-BIT • $codec"
    }

    var dragX by remember(trackKey) { mutableFloatStateOf(0f) }
    var dragY by remember(trackKey) { mutableFloatStateOf(0f) }

    val playInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }

    Surface(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onExpand()
        },
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(trackKey) {
                detectHorizontalDragGestures(
                    onDragStart = { dragX = 0f },
                    onHorizontalDrag = { _, delta -> dragX += delta },
                    onDragEnd = {
                        when {
                            dragX < -75f -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipNext()
                            }
                            dragX > 75f -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipPrevious()
                            }
                        }
                        dragX = 0f
                    }
                )
            }
            .pointerInput(trackKey) {
                detectVerticalDragGestures(
                    onDragStart = { dragY = 0f },
                    onVerticalDrag = { _, delta -> dragY += delta },
                    onDragEnd = {
                        if (dragY < -50f) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onExpand()
                        }
                        dragY = 0f
                    }
                )
            },
        shape = RoundedCornerShape(16.dp),
        color = Color(0xEB12151C),
        border = BorderStroke(1.dp, Color(0x22FFFFFF))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedContent(
                    targetState = trackKey to currentTrack.coverArtUri,
                    transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(200)) },
                    label = "miniArtFade"
                ) { (activeKey, coverUri) ->
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF0E1621))
                            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverUri.isNotBlank()) {
                            val request = remember(activeKey, coverUri) {
                                ImageRequest.Builder(context)
                                    .data(coverUri)
                                    .size(256, 256)
                                    .crossfade(150)
                                    .build()
                            }
                            AsyncImage(
                                model = request,
                                contentDescription = currentTrack.album,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Album,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.28f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = currentTrack.title.ifBlank { currentTrack.fileName },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
                    )
                    Text(
                        text = "${currentTrack.artist.ifBlank { "Unknown Artist" }} • $specSubtitle",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        letterSpacing = 0.3.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTogglePlayPause()
                    },
                    interactionSource = playInteraction,
                    modifier = Modifier
                        .size(40.dp)
                        .springPressScale(playInteraction)
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSkipNext()
                    },
                    interactionSource = nextInteraction,
                    modifier = Modifier
                        .size(36.dp)
                        .springPressScale(nextInteraction)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next Track",
                        tint = Color.White.copy(alpha = 0.90f),
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            IsolatedMiniProgressTrack(
                positionFlow = positionFlow,
                durationMs = dur,
                accentColor = accentColor
            )
        }
    }
}

@Composable
private fun IsolatedMiniProgressTrack(
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    accentColor: Color
) {
    val positionMs by positionFlow.collectAsStateWithLifecycle()
    val progress = (positionMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
    ) {
        drawLine(
            color = Color.White.copy(alpha = 0.10f),
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = size.height
        )
        drawLine(
            color = accentColor,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width * progress, size.height / 2f),
            strokeWidth = size.height
        )
    }
}
