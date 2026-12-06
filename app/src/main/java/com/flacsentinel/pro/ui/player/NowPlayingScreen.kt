package com.flacsentinel.pro.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.repository.SafLibraryRepository
import com.flacsentinel.pro.ui.components.formatDurationMs
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenLyrics: () -> Unit = {},
    onOpenSpectrogram: (TrackUiModel?) -> Unit = {},
    onOpenSignalPath: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val attachedDac by viewModel.attachedDac.collectAsStateWithLifecycle()
    val shuffleEnabled by viewModel.shuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()

    val track = currentTrack
    val bitDepth = playbackState.bitDepth.takeIf { it > 0 } ?: track?.bitDepth ?: 24
    val sampleRate = playbackState.sampleRate.takeIf { it > 0 } ?: track?.sampleRate ?: 96000
    val sourceCodec = detectSourceCodecLabel(track?.fileName, track?.documentUri)

    val isUsbExclusiveActive = attachedDac?.let {
        it.isAttached && it.hasPermission && it.isExclusiveClaimed
    } ?: playbackState.usbPermissionGranted
    val lockedSampleRate = playbackState.oboeSampleRate.takeIf { it > 0 } ?: sampleRate
    val rateOneDecimal = String.format(Locale.US, "%.1f kHz", lockedSampleRate / 1000.0)

    val verdict = track?.verdict ?: AuditVerdict.VERIFIED_LOSSLESS
    val isSuspect = verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE || verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT
    val isCorrupt = verdict == AuditVerdict.MD5_MISMATCH || verdict == AuditVerdict.CRC_ERROR || verdict == AuditVerdict.BROKEN_CUE

    val badgeTint = if (isCorrupt) Color(0xFFFF6B81) else Color.White.copy(alpha = 0.88f)
    val pillFill = if (isCorrupt) Color(0xFFFF4D6D).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.08f)
    val pillBorder = if (isCorrupt) Color(0xFFFF4D6D).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.18f)

    val pathMode = when {
        isCorrupt -> "CRC WARN"
        isSuspect -> "UPSAMPLED"
        isUsbExclusiveActive || playbackState.oboeExclusive -> "EXCLUSIVE"
        else -> "BIT-PERFECT"
    }
    val qualityText = "$sourceCodec • ${bitDepth}-bit / $rateOneDecimal • $pathMode"

    val songTitle = track?.title?.ifBlank { track.fileName } ?: "No Track Selected"
    val artistName = track?.artist?.takeIf { it.isNotBlank() } ?: track?.album?.takeIf { it.isNotBlank() } ?: "FLAC Sentinel Master Audio"

    val artworkScale by animateFloatAsState(
        targetValue = if (playbackState.isPlaying) 1.0f else 0.92f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "artworkScale"
    )

    val totalMs = (playbackState.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L).coerceAtLeast(1L)

    val ambientBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF162436),
                Color(0xFF0B111A),
                Color(0xFF06080C)
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ambientBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Sleek Top Sheet Header
        Box(
            modifier = Modifier
                .padding(top = 4.dp, bottom = 10.dp)
                .width(38.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.28f))
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Minimize",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        Spacer(Modifier.weight(0.5f))

        // 2. Hero Album Artwork (1:1 square, 16.dp corners, zero overlays)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer {
                    scaleX = artworkScale
                    scaleY = artworkScale
                }
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141B26))
                .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            val coverUri = track?.coverArtUri.orEmpty()
            if (coverUri.isNotBlank()) {
                val resolvedArtUri = remember(coverUri) {
                    SafLibraryRepository.resolveNowPlayingArtUri(coverUri)
                }
                val request = remember(resolvedArtUri) {
                    ImageRequest.Builder(context)
                        .data(resolvedArtUri)
                        .size(800, 800)
                        .crossfade(150)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = track?.album,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.size(96.dp)
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        // 3. Single Monochrome Lossless Telemetry Pill Directly Below Artwork
        Surface(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (attachedDac?.isAttached == true && attachedDac?.hasPermission == false) {
                    viewModel.requestUsbDacPermission()
                } else {
                    onOpenSignalPath()
                }
            },
            shape = CircleShape,
            color = pillFill,
            border = BorderStroke(1.dp, pillBorder),
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(
                text = qualityText,
                color = badgeTint,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        Spacer(Modifier.height(20.dp))

        // 4. Full-Width Track Title & Artist Name (2-line title wrap, zero marquee)
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = songTitle,
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = artistName,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(18.dp))

        // 5. Isolated Interactive Scrubbing Slider (only this subtree recomposes at 5 Hz)
        IsolatedSeekBarSection(
            positionFlow = viewModel.positionMs,
            durationMs = totalMs,
            trackKey = track?.id ?: -1L,
            onSeekToMs = { targetMs ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.seekToMs(targetMs)
            }
        )

        Spacer(Modifier.weight(0.5f))

        // 6. Pro Tactile Playback Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProToggleIconButton(
                icon = Icons.Rounded.Shuffle,
                contentDescription = "Shuffle",
                active = shuffleEnabled,
                activeColor = badgeTint,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.toggleShuffle()
                }
            )

            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.skipPrevious()
                },
                modifier = Modifier.size(52.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "Previous",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp)
                )
            }

            Surface(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.togglePlayPause()
                },
                shape = CircleShape,
                color = Color.White,
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = Color(0xFF06080C),
                        modifier = Modifier.size(38.dp)
                    )
                }
            }

            IconButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    viewModel.skipNext()
                },
                modifier = Modifier.size(52.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = Color.White,
                    modifier = Modifier.size(38.dp)
                )
            }

            ProToggleIconButton(
                icon = if (repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                contentDescription = "Repeat",
                active = repeatMode != RepeatMode.OFF,
                activeColor = badgeTint,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    viewModel.cycleRepeatMode()
                }
            )
        }

        Spacer(Modifier.weight(0.5f))

        // 7. Glass Pill Bottom Utility Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenSignalPath) {
                Icon(
                    imageVector = Icons.Rounded.Memory,
                    contentDescription = "DAC Signal Path",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(22.dp)
                )
            }

            Surface(
                onClick = onOpenLyrics,
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "LYRICS",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            }

            IconButton(onClick = { onOpenSpectrogram(track) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Queue & Spectrum",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
fun IsolatedSeekBarSection(
    positionFlow: StateFlow<Long>,
    durationMs: Long,
    trackKey: Long,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val livePosMs by positionFlow.collectAsStateWithLifecycle()
    val totalMs = durationMs.coerceAtLeast(1L)
    var isScrubbing by remember(trackKey) { mutableStateOf(false) }
    var scrubMs by remember(trackKey) { mutableLongStateOf(0L) }
    var trackWidthPx by remember { mutableIntStateOf(1) }
    val displayPosMs = if (isScrubbing) scrubMs else livePosMs.coerceIn(0L, totalMs)
    val sliderFraction = (displayPosMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)

    val trackHeight by animateDpAsState(
        targetValue = if (isScrubbing) 6.dp else 3.dp,
        label = "trackHeight"
    )
    val thumbRadiusDp by animateDpAsState(
        targetValue = if (isScrubbing) 7.dp else 0.dp,
        label = "thumbRadius"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .pointerInput(trackKey, totalMs) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        onSeekToMs((frac * totalMs).toLong())
                    }
                }
                .pointerInput(trackKey, totalMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isScrubbing = true
                            val frac = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            scrubMs = (frac * totalMs).toLong()
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val frac = (change.position.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            scrubMs = (frac * totalMs).toLong()
                        },
                        onDragEnd = {
                            val target = scrubMs
                            isScrubbing = false
                            onSeekToMs(target)
                        },
                        onDragCancel = {
                            isScrubbing = false
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
            ) {
                val centerY = size.height / 2f
                val strokePx = trackHeight.toPx()
                val activeX = size.width * sliderFraction
                drawLine(
                    color = Color(0x2EFFFFFF),
                    start = Offset(0f, centerY),
                    end = Offset(size.width, centerY),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = Color.White,
                    start = Offset(0f, centerY),
                    end = Offset(activeX, centerY),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round
                )
                val rPx = thumbRadiusDp.toPx()
                if (rPx > 0.5f) {
                    drawCircle(
                        color = Color.White,
                        radius = rPx,
                        center = Offset(activeX, centerY)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(displayPosMs),
                color = Color(0x99FFFFFF),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "-${formatDurationMs((totalMs - displayPosMs).coerceAtLeast(0L))}",
                color = Color(0x99FFFFFF),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun ProToggleIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    size: Dp = 24.dp
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) activeColor else Color.White.copy(alpha = 0.65f),
            modifier = Modifier.size(size)
        )
        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .size(4.dp)
                .clip(CircleShape)
                .background(if (active) activeColor else Color.Transparent)
        )
    }
}

internal fun detectSourceCodecLabel(fileName: String?, uri: String? = null): String {
    val candidate = (fileName?.takeIf { it.isNotBlank() } ?: uri.orEmpty()).lowercase(Locale.US)
    val clean = candidate.substringBefore('?').substringBefore('#')
    return when {
        clean.endsWith(".wav") || clean.endsWith(".wave") -> "WAV"
        clean.endsWith(".aiff") || clean.endsWith(".aif") -> "AIFF"
        else -> "FLAC"
    }
}
