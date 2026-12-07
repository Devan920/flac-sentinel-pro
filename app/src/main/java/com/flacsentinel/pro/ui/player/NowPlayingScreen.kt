package com.flacsentinel.pro.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.RepeatMode
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.repository.SafLibraryRepository
import com.flacsentinel.pro.ui.components.AddToPlaylistBottomSheet
import com.flacsentinel.pro.ui.components.TrackAuditDetailsDialog
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.springPressScale
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

private val PlayerEmerald = Color(0xFF1ED760)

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
    val queue by viewModel.queue.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val attachedDac by viewModel.attachedDac.collectAsStateWithLifecycle()
    val shuffleEnabled by viewModel.shuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by viewModel.repeatMode.collectAsStateWithLifecycle()

    val track = currentTrack
    val currentQueueIdx = remember(track?.id, track?.documentUri, queue) {
        if (track == null) -1
        else queue.indexOfFirst { it.id == track.id && it.documentUri == track.documentUri }
    }
    val trackKey = "${track?.documentUri.orEmpty()}_$currentQueueIdx"

    var showMoreMenu by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistSheet by remember { mutableStateOf(false) }
    var showAuditDetailsDialog by remember { mutableStateOf(false) }
    var dismissOffsetY by remember { mutableFloatStateOf(0f) }

    val bitDepth = track?.bitDepth?.takeIf { it > 0 } ?: playbackState.bitDepth.takeIf { it > 0 } ?: 24
    val sampleRate = track?.sampleRate?.takeIf { it > 0 } ?: playbackState.sampleRate.takeIf { it > 0 } ?: 96000
    val sourceCodec = track?.codec?.ifBlank {
        detectSourceCodecLabel(track.fileName, track.documentUri)
    } ?: detectSourceCodecLabel(null, null)

    val isUsbExclusiveActive = attachedDac?.let {
        it.isAttached && it.hasPermission && it.isExclusiveClaimed
    } ?: playbackState.usbPermissionGranted
    val lockedSampleRate = playbackState.oboeSampleRate.takeIf { it > 0 } ?: sampleRate
    val rateOneDecimal = String.format(Locale.US, "%.1f kHz", lockedSampleRate / 1000.0)

    val verdict = track?.verdict ?: AuditVerdict.VERIFIED_LOSSLESS
    val isSuspect = verdict == AuditVerdict.FAKE_HIRES_UPSAMPLE || verdict == AuditVerdict.LOSSY_TRANSCODE_SUSPECT
    val isCorrupt = verdict == AuditVerdict.MD5_MISMATCH || verdict == AuditVerdict.CRC_ERROR || verdict == AuditVerdict.BROKEN_CUE

    val badgeTint = when {
        isCorrupt -> Color(0xFFFF6B81)
        isSuspect -> Color(0xFFFFB454)
        else -> PlayerEmerald
    }
    val pillFill = when {
        isCorrupt -> Color(0xFFFF4D6D).copy(alpha = 0.14f)
        isSuspect -> Color(0xFFFFB454).copy(alpha = 0.14f)
        else -> PlayerEmerald.copy(alpha = 0.12f)
    }
    val pillBorder = when {
        isCorrupt -> Color(0xFFFF4D6D).copy(alpha = 0.45f)
        isSuspect -> Color(0xFFFFB454).copy(alpha = 0.42f)
        else -> PlayerEmerald.copy(alpha = 0.42f)
    }

    val pathMode = when {
        isCorrupt -> "CRC WARN"
        isSuspect -> "UPSAMPLED"
        isUsbExclusiveActive -> "EXCLUSIVE"
        else -> "BIT-PERFECT"
    }
    val qualityText = "$sourceCodec • ${bitDepth}-bit / $rateOneDecimal • $pathMode"

    val songTitle = track?.title?.ifBlank { track.fileName } ?: "No Track Selected"
    val artistName = track?.artist?.takeIf { it.isNotBlank() }
        ?: track?.album?.takeIf { it.isNotBlank() }
        ?: "FLAC Sentinel Master Audio"

    // Breathing scale (1.0f when playing, 0.94f when paused) with soft shadow contraction
    val artworkScale by animateFloatAsState(
        targetValue = if (playbackState.isPlaying) 1.0f else 0.94f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
        label = "artworkScale"
    )
    val artworkShadow by animateDpAsState(
        targetValue = if (playbackState.isPlaying) 24.dp else 6.dp,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
        label = "artworkShadow"
    )

    val totalMs = (track?.durationMs?.takeIf { it > 0L } ?: playbackState.durationMs).coerceAtLeast(1L)

    val ambientBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF162436),
                Color(0xFF0B111A),
                Color(0xFF06080C)
            )
        )
    }

    val prevInteraction = remember { MutableInteractionSource() }
    val playInteraction = remember { MutableInteractionSource() }
    val nextInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .offset { IntOffset(0, dismissOffsetY.roundToInt().coerceAtLeast(0)) }
            .background(ambientBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dismissOffsetY > 180f) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onBack()
                        }
                        dismissOffsetY = 0f
                    },
                    onDragCancel = { dismissOffsetY = 0f },
                    onVerticalDrag = { _, delta ->
                        if (dismissOffsetY + delta >= 0f) {
                            dismissOffsetY += delta
                        }
                    }
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. Top Drag Pill + Minimize & Overflow Menu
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
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Minimize",
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }

            if (!track?.album.isNullOrBlank()) {
                Text(
                    text = track?.album.orEmpty(),
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                )
            } else {
                Spacer(Modifier.weight(1f))
            }

            Box {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showMoreMenu = true
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Track Options",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }

                DropdownMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = { showMoreMenu = false },
                    containerColor = Color(0xFF141D2A)
                ) {
                    if (track != null) {
                        DropdownMenuItem(
                            text = { Text("Add to Playlist", color = Color.White) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                    contentDescription = null,
                                    tint = PlayerEmerald
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                showAddToPlaylistSheet = true
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Audit Telemetry", color = Color.White) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Verified,
                                    contentDescription = null,
                                    tint = PlayerEmerald
                                )
                            },
                            onClick = {
                                showMoreMenu = false
                                showAuditDetailsDialog = true
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Inspect KissFFT Spectrogram", color = Color.White) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = PlayerEmerald
                            )
                        },
                        onClick = {
                            showMoreMenu = false
                            onOpenSpectrogram(track)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("View Signal Path & DAC", color = Color.White) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.8f)
                            )
                        },
                        onClick = {
                            showMoreMenu = false
                            onOpenSignalPath()
                        }
                    )
                }
            }
        }

        Spacer(Modifier.weight(0.5f))

        // 2. Keyed Hero Album Artwork with 300ms track crossfade + breathing scale
        AnimatedContent(
            targetState = trackKey to (track?.coverArtUri.orEmpty()),
            transitionSpec = {
                fadeIn(tween(300)) togetherWith fadeOut(tween(300))
            },
            label = "nowPlayingArtworkCrossfade"
        ) { (activeKey, coverUri) ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .graphicsLayer {
                        scaleX = artworkScale
                        scaleY = artworkScale
                    }
                    .shadow(
                        elevation = artworkShadow,
                        shape = RoundedCornerShape(16.dp),
                        ambientColor = Color.Black,
                        spotColor = Color.Black
                    )
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF141B26))
                    .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (coverUri.isNotBlank()) {
                    val resolvedArtUri = remember(activeKey, coverUri) {
                        SafLibraryRepository.resolveNowPlayingArtUri(coverUri)
                    }
                    val request = remember(activeKey, resolvedArtUri) {
                        ImageRequest.Builder(context)
                            .data(resolvedArtUri)
                            .size(800, 800)
                            .crossfade(300)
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
        }

        Spacer(Modifier.height(18.dp))

        // 3. Single Lossless Quality Badge Directly Below Artwork (ALAC / FLAC / WAV)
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

        // 4. Keyed Track Title & Artist Name with 300ms smooth crossfade
        AnimatedContent(
            targetState = trackKey to (songTitle to artistName),
            transitionSpec = {
                fadeIn(tween(300)) togetherWith fadeOut(tween(300))
            },
            label = "nowPlayingTextCrossfade"
        ) { (_, titleArtist) ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start
            ) {
                Text(
                    text = titleArtist.first,
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, velocity = 36.dp)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = titleArtist.second,
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        // 5. Isolated Interactive Scrubbing Slider keyed on current track + index
        IsolatedSeekBarSection(
            positionFlow = viewModel.positionMs,
            durationMs = totalMs,
            trackKey = trackKey.hashCode().toLong(),
            onSeekToMs = { targetMs ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                viewModel.seekToMs(targetMs)
            }
        )

        Spacer(Modifier.weight(0.5f))

        // 6. Pro Tactile Playback Controls with Spring Press Feedback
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
                interactionSource = prevInteraction,
                modifier = Modifier
                    .size(52.dp)
                    .springPressScale(prevInteraction, 0.88f)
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
                interactionSource = playInteraction,
                shape = CircleShape,
                color = Color.White,
                modifier = Modifier
                    .size(72.dp)
                    .springPressScale(playInteraction, 0.90f)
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
                interactionSource = nextInteraction,
                modifier = Modifier
                    .size(52.dp)
                    .springPressScale(nextInteraction, 0.88f)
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

            IconButton(onClick = { showQueueSheet = true }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Playing Queue",
                    tint = Color.White.copy(alpha = 0.75f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }

    if (showQueueSheet) {
        ModalBottomSheet(
            onDismissRequest = { showQueueSheet = false },
            containerColor = Color(0xFF101620),
            contentColor = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Playing Next (${queue.size})",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    TextButton(
                        onClick = {
                            showQueueSheet = false
                            onOpenSpectrogram(track)
                        }
                    ) {
                        Text("Spectrogram", color = PlayerEmerald, fontWeight = FontWeight.Bold)
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(queue, key = { idx, t -> "${idx}_${t.documentUri}" }) { idx, item ->
                        val isCurrent = idx == currentQueueIdx
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isCurrent) PlayerEmerald.copy(alpha = 0.14f)
                                    else Color.White.copy(alpha = 0.04f)
                                )
                                .clickable {
                                    viewModel.playTrack(item)
                                    showQueueSheet = false
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isCurrent) PlayerEmerald else Color.White.copy(alpha = 0.45f),
                                modifier = Modifier.width(26.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title.ifBlank { item.fileName },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isCurrent) PlayerEmerald else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${item.artist} • ${item.codec.ifBlank { detectSourceCodecLabel(item.fileName, item.documentUri) }}",
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.58f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = formatDurationMs(item.durationMs),
                                fontSize = 11.sp,
                                color = Color.White.copy(alpha = 0.55f)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddToPlaylistSheet && track != null) {
        AddToPlaylistBottomSheet(
            targetTrack = track,
            playlists = playlists,
            onSelectPlaylist = { pl -> viewModel.addTrackToPlaylist(pl.id, track.id) },
            onCreateAndAdd = { name -> viewModel.createPlaylistWithTrack(name, track.id) },
            onDismiss = { showAddToPlaylistSheet = false }
        )
    }

    if (showAuditDetailsDialog && track != null) {
        TrackAuditDetailsDialog(
            track = track,
            onInspectSpectrogram = { onOpenSpectrogram(track) },
            onDismiss = { showAuditDetailsDialog = false }
        )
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
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(CircleShape)
            .springPressScale(interactionSource, 0.88f)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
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
        clean.endsWith(".m4a") || clean.endsWith(".mp4") -> "ALAC"
        else -> "FLAC"
    }
}
