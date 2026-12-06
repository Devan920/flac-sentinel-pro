package com.flacsentinel.pro.ui.lyrics

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.LrcLine
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.player.PlayerViewModel
import com.flacsentinel.pro.ui.theme.SentinelColors
import kotlinx.coroutines.flow.StateFlow

/**
 * Dedicated full-screen Synced Lyrics screen matching the dark Figma design:
 * top track title + artist + outlined play button + thin progress bar, vertically auto-scrolling
 * LRC lines highlighting the active timestamp in crisp bright white/green, and compact bottom controls.
 */
@Composable
fun SyncedLyricsScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    onOpenSpectrogram: (TrackUiModel?) -> Unit,
    onFetchLyricsForTrack: (TrackUiModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentTrack by viewModel.currentTrack.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val parsedLyrics by viewModel.parsedLyrics.collectAsStateWithLifecycle()

    val track = currentTrack
    val totalMs = (playbackState.durationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L).coerceAtLeast(1L)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(SentinelColors.DeepBackground)
            .navigationBarsPadding()
    ) {
        // Top Header: Title/Artist left, Play/Pause outline right, progress bar directly below
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = track?.title ?: "No Track Playing",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = SentinelColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track?.artist?.ifBlank { "Unknown Artist" } ?: "Select a song to view lyrics",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SentinelColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, SentinelColors.TextPrimary, CircleShape)
                        .clickable(onClick = viewModel::togglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = SentinelColors.TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            IsolatedLyricsProgressBar(
                positionFlow = viewModel.positionMs,
                totalMs = totalMs
            )
        }

        // Scrollable Synced / Plain Lyrics Body with soft top/bottom fade
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            when {
                parsedLyrics.isNotEmpty() -> {
                    IsolatedSyncedLyricsBody(
                        parsedLyrics = parsedLyrics,
                        positionFlow = viewModel.positionMs,
                        onSeekToMs = viewModel::seekToMs
                    )
                }

                !track?.lrcLyrics.isNullOrBlank() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = track?.lrcLyrics.orEmpty(),
                            fontSize = 18.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.Medium,
                            color = SentinelColors.TextPrimary.copy(alpha = 0.90f)
                        )
                    }
                }

                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(SentinelColors.SurfaceCard)
                                    .border(1.dp, SentinelColors.GlassBorderHairline, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lyrics,
                                    contentDescription = null,
                                    tint = SentinelColors.TextSecondary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Text(
                                text = "No Synced Lyrics Found",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = SentinelColors.TextPrimary
                            )
                            Text(
                                text = "This track does not contain embedded LRC lyrics tags yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelColors.TextSecondary
                            )
                            if (track != null) {
                                Button(
                                    onClick = { onFetchLyricsForTrack(track) },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SentinelColors.BitPerfectEmerald,
                                        contentColor = SentinelColors.DeepBackground
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Auto-Fetch Lyrics", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // Bottom gradient fade into compact control bar
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, SentinelColors.DeepBackground)
                        )
                    )
            )
        }

        // Compact Bottom Controls Row (Down Chevron, Prev/Play-Pause/Next, Spectral Toggle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SentinelColors.SurfaceCard)
                .border(1.dp, SentinelColors.GlassBorderSubtle)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Close Lyrics",
                    tint = SentinelColors.TextPrimary,
                    modifier = Modifier.size(28.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = viewModel::skipPrevious,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous",
                        tint = SentinelColors.TextPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(SentinelColors.TextPrimary)
                        .clickable(onClick = viewModel::togglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = SentinelColors.DeepBackground,
                        modifier = Modifier.size(24.dp)
                    )
                }

                IconButton(
                    onClick = viewModel::skipNext,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = SentinelColors.TextPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            IconButton(onClick = { onOpenSpectrogram(track) }) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "Open Spectral Graph",
                    tint = SentinelColors.BitPerfectEmerald,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun IsolatedLyricsProgressBar(
    positionFlow: StateFlow<Long>,
    totalMs: Long
) {
    val posMs by positionFlow.collectAsStateWithLifecycle()
    val progress = (posMs.coerceIn(0L, totalMs).toFloat() / totalMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape),
        color = SentinelColors.BitPerfectEmerald,
        trackColor = SentinelColors.SurfaceCardElevated
    )
}

@Composable
private fun IsolatedSyncedLyricsBody(
    parsedLyrics: List<LrcLine>,
    positionFlow: StateFlow<Long>,
    onSeekToMs: (Long) -> Unit
) {
    val posMs by positionFlow.collectAsStateWithLifecycle()
    val activeIndex = remember(parsedLyrics, posMs) {
        if (parsedLyrics.isEmpty()) -1
        else parsedLyrics.indexOfLast { it.timestampMs <= posMs }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (activeIndex >= 0 && parsedLyrics.isNotEmpty()) {
            val targetIdx = (activeIndex - 2).coerceAtLeast(0)
            runCatching { listState.animateScrollToItem(targetIdx) }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 24.dp,
            end = 24.dp,
            top = 18.dp,
            bottom = 40.dp
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        itemsIndexed(
            items = parsedLyrics,
            key = { index, line -> "${index}_${line.timestampMs}" },
            contentType = { _, _ -> "lyric_line" }
        ) { index, line ->
            val isActive = index == activeIndex
            val isPast = activeIndex >= 0 && index < activeIndex
            val lineColor by animateColorAsState(
                targetValue = when {
                    isActive -> SentinelColors.BitPerfectEmerald
                    isPast -> SentinelColors.TextPrimary.copy(alpha = 0.72f)
                    else -> SentinelColors.TextSecondary.copy(alpha = 0.48f)
                },
                label = "lyricColor"
            )
            val scale by animateFloatAsState(
                targetValue = if (isActive) 1.03f else 1.0f,
                animationSpec = spring(),
                label = "lyricScale"
            )

            Text(
                text = line.text,
                fontSize = if (isActive) 22.sp else 19.sp,
                lineHeight = 28.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = lineColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onSeekToMs(line.timestampMs) }
                    .padding(vertical = 2.dp)
            )
        }
    }
}
