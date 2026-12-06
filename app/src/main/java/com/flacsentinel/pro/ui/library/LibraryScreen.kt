package com.flacsentinel.pro.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel
import com.flacsentinel.pro.ui.theme.SentinelColors
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private val EmeraldAccent = Color(0xFF1ED760)
private val SuspectAmber = Color(0xFFFFB454)
private val CorruptCrimson = Color(0xFFFF4D6D)
private val ObsidianBottom = Color(0xFF06080C)
private val ThumbShape10 = RoundedCornerShape(10.dp)
private val RowCardShape14 = RoundedCornerShape(14.dp)
private val ThumbBgColor = Color(0xFF141B26)
private val HairlineBorderColor = Color(0x1FFFFFFF)
private val PlayingBorderColor = Color(0xB31ED760)
private val RowDarkSurfaceColor = Color(0xE6121216)
private val RowPlayingSurfaceColor = Color(0x1A1ED760)
private val SubtitleWhite60 = Color(0x99FFFFFF)
private val AlbumPlaceholderTint = Color(0x38FFFFFF)

private enum class HomeFilterChip(val label: String, val filter: TrackFilter) {
    ALL("All", TrackFilter.ALL),
    HI_RES("Hi-Res 24-Bit", TrackFilter.HI_RES_24_BIT),
    VERIFIED("Verified", TrackFilter.VERIFIED_LOSSLESS),
    SUSPECT("Suspect / Upscaled", TrackFilter.FAKE_OR_TRANSCODE)
}

@Composable
fun LibraryScreen(
    viewModel: DashboardViewModel,
    currentPlayingTrackId: Long?,
    isAudioPlaying: Boolean = false,
    hasNotificationDot: Boolean = false,
    bottomInsetPadding: Dp,
    onGoToFolders: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenNowPlaying: () -> Unit = {},
    onOpenSpectrogram: (TrackUiModel?) -> Unit = {},
    onOpenDeepAudit: () -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                takePersistableTreePermission(context, uri)
                viewModel.addScanRoot(uri)
            }.onFailure { err ->
                onShowMessage("Could not open folder: ${err.message ?: "Access denied"}")
            }
        }
    }

    val activeFilterChip = when (state.selectedFilter) {
        TrackFilter.HI_RES_24_BIT,
        TrackFilter.HI_RES_24_192,
        TrackFilter.HI_RES_24_96 -> HomeFilterChip.HI_RES
        TrackFilter.VERIFIED_LOSSLESS -> HomeFilterChip.VERIFIED
        TrackFilter.FAKE_OR_TRANSCODE -> HomeFilterChip.SUSPECT
        else -> HomeFilterChip.ALL
    }

    val recentMasters = remember(state.tracks) {
        val hiResVerified = state.tracks.filter {
            (it.bitDepth >= 24 || it.sampleRate >= 88200) &&
                (it.verdict == AuditVerdict.VERIFIED_LOSSLESS || it.verdict == AuditVerdict.UNTAGGED)
        }
        val verified = state.tracks.filter {
            it.verdict == AuditVerdict.VERIFIED_LOSSLESS || it.verdict == AuditVerdict.UNTAGGED
        }
        (hiResVerified.ifEmpty { verified }.ifEmpty { state.tracks }).take(10)
    }

    val ambientBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF131F30),
                Color(0xFF080B10),
                ObsidianBottom
            )
        )
    }

    val statusTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ambientBrush)
    ) {
        if (state.scanProgress.isScanning && state.tracks.isEmpty()) {
            FindingMusicLoadingState(
                scannedCount = state.scanProgress.scannedCount,
                totalCount = state.scanProgress.totalDiscovered,
                bottomInsetPadding = bottomInsetPadding,
                modifier = Modifier.statusBarsPadding()
            )
            return@Box
        }

        val showRecentShelf = recentMasters.isNotEmpty() && state.searchQuery.isBlank()

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = statusTopPadding + 14.dp,
                bottom = bottomInsetPadding + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Apple Music / Spotify Editorial Header Row
            item(key = "home_editorial_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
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
                            text = "Library",
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            letterSpacing = (-0.5).sp
                        )
                        val subtitle = when {
                            state.scanProgress.isScanning -> {
                                val total = state.scanProgress.totalDiscovered.coerceAtLeast(1)
                                "Auditing ${state.scanProgress.scannedCount}/$total • Bit-Perfect"
                            }
                            else -> "${state.summary.verifiedLosslessCount} Verified Masters • Bit-Perfect"
                        }
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = EmeraldAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassHeaderIconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                runCatching { safFolderLauncher.launch(null) }
                                    .onFailure { onShowMessage("Folder picker unavailable on this device") }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CreateNewFolder,
                                contentDescription = "Import Audio Folder",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Box {
                            GlassHeaderIconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenSettings()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            if (hasNotificationDot) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = 2.dp, end = 2.dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(EmeraldAccent)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Apple Music Style Glass Search Bar
            item(key = "home_glass_search") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(19.dp)
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (state.searchQuery.isEmpty()) {
                                Text(
                                    text = "Search tracks, artists, or FLAC...",
                                    fontSize = 14.sp,
                                    color = Color.White.copy(alpha = 0.45f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = state.searchQuery,
                                onValueChange = viewModel::onSearchQueryChange,
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                cursorBrush = SolidColor(EmeraldAccent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (state.searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                tint = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.onSearchQueryChange("")
                                    }
                            )
                        }
                    }
                }
            }

            // 3. Spotify Style Pill Filter Chips Row (LazyRow)
            item(key = "home_filter_chips") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(
                        items = HomeFilterChip.entries,
                        key = { it.name },
                        contentType = { "filter_chip" }
                    ) { chip ->
                        val selected = chip == activeFilterChip
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (selected) Color.White else Color.White.copy(alpha = 0.08f)
                                )
                                .border(
                                    width = if (selected) 0.dp else 1.dp,
                                    color = if (selected) Color.Transparent else Color.White.copy(alpha = 0.10f),
                                    shape = CircleShape
                                )
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.onFilterSelect(chip.filter)
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = chip.label,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) ObsidianBottom else Color.White.copy(alpha = 0.80f),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Active Folder Audit Progress Strip (visible during background library scan)
            item(key = "home_scan_progress") {
                AnimatedVisibility(
                    visible = state.scanProgress.isScanning,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    val total = state.scanProgress.totalDiscovered.coerceAtLeast(1)
                    val pct = (state.scanProgress.scannedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color.White.copy(alpha = 0.06f),
                        border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Auditing library (${state.scanProgress.scannedCount}/${state.scanProgress.totalDiscovered})",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                                Text(
                                    text = "${(pct * 100).roundToInt()}%",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = EmeraldAccent
                                )
                            }
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape),
                                color = EmeraldAccent,
                                trackColor = Color.White.copy(alpha = 0.14f)
                            )
                        }
                    }
                }
            }

            // 4. Featured / Recent Hi-Res Masters Shelf
            if (showRecentShelf) {
                item(key = "home_recent_masters") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent Masters",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "All Tracks",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = EmeraldAccent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val allHeaderIdx = 5
                                        scope.launch {
                                            val safeIdx = allHeaderIdx.coerceAtMost(
                                                (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                            )
                                            listState.animateScrollToItem(safeIdx)
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }

                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(
                                items = recentMasters,
                                key = { "recent_master_${it.documentUri}" },
                                contentType = { "recent_master_card" }
                            ) { track ->
                                RecentMasterCard(
                                    track = track,
                                    isPlaying = track.id == currentPlayingTrackId,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.playTrack(track)
                                        onOpenNowPlaying()
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 5. All Tracks Section Header
            item(key = "home_all_tracks_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (state.searchQuery.isNotBlank()) "Search Results" else "All Tracks",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    if (state.tracks.isNotEmpty()) {
                        Text(
                            text = "${state.tracks.size} tracks",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White.copy(alpha = 0.50f)
                        )
                    }
                }
            }

            if (state.tracks.isEmpty()) {
                item(key = "library_empty") {
                    MinimalLibraryEmptyState(
                        hasQueryOrFilter = state.searchQuery.isNotBlank() || activeFilterChip != HomeFilterChip.ALL,
                        hasScanRoots = state.scanRoots.isNotEmpty(),
                        onResetFilters = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.onSearchQueryChange("")
                            viewModel.onFilterSelect(TrackFilter.ALL)
                        },
                        onPickFolder = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            runCatching { safFolderLauncher.launch(null) }
                                .onFailure { onShowMessage("Folder picker unavailable on this device") }
                        },
                        onRescanAll = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.rescanAllRoots()
                        },
                        onGoToFolders = onGoToFolders
                    )
                }
            } else {
                items(
                    items = state.tracks,
                    key = { it.documentUri },
                    contentType = { "track_item" }
                ) { track ->
                    val playingThis = track.id == currentPlayingTrackId
                    AudiophileTrackRow(
                        track = track,
                        isPlaying = playingThis,
                        isAnimatingEq = playingThis && isAudioPlaying,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.playTrack(track)
                            onOpenNowPlaying()
                        },
                        onInspectSpectrum = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenSpectrogram(track)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassHeaderIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = Modifier.size(40.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

@Composable
private fun RecentMasterCard(
    track: TrackUiModel,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val bitDepth = track.bitDepth.takeIf { it > 0 } ?: 24
    val sampleRate = track.sampleRate.takeIf { it > 0 } ?: 96000
    val rateShort = formatCompactKhz(sampleRate)
    val badgeColor = verdictColor(track.verdict)

    Column(
        modifier = Modifier
            .width(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(148.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141B26))
                .border(
                    width = 1.dp,
                    color = if (isPlaying) EmeraldAccent.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(16.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            val coverUri = track.coverArtUri
            if (coverUri.isNotBlank()) {
                val request = remember(coverUri) {
                    ImageRequest.Builder(context)
                        .data(coverUri)
                        .size(256, 256)
                        .crossfade(150)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = track.album,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.22f),
                    modifier = Modifier.size(48.dp)
                )
            }

            // Tiny Frosted Bottom-Left Hi-Res Pill ("24B/96k")
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
                    .clip(CircleShape)
                    .background(ObsidianBottom.copy(alpha = 0.78f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${bitDepth}B/${rateShort}k",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor,
                    maxLines = 1
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Text(
            text = track.title.ifBlank { track.fileName },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isPlaying) EmeraldAccent else Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = track.artist.ifBlank { "Unknown Artist" },
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White.copy(alpha = 0.55f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AudiophileTrackRow(
    track: TrackUiModel,
    isPlaying: Boolean,
    isAnimatingEq: Boolean,
    onClick: () -> Unit,
    onInspectSpectrum: () -> Unit
) {
    val context = LocalContext.current
    val bitDepth = track.bitDepth.takeIf { it > 0 } ?: 16
    val sampleRate = track.sampleRate.takeIf { it > 0 } ?: 44100
    val subtitleText = remember(track.id, bitDepth, sampleRate, track.artist) {
        val rateKhz = formatCompactKhz(sampleRate)
        val artistLabel = track.artist.ifBlank { "Unknown Artist" }
        "${bitDepth}-BIT / $rateKhz kHz • $artistLabel"
    }
    val dotColor = verdictColor(track.verdict)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(ThumbShape10)
                .background(ThumbBgColor)
                .border(
                    width = 1.dp,
                    color = if (isPlaying) PlayingBorderColor else HairlineBorderColor,
                    shape = ThumbShape10
                ),
            contentAlignment = Alignment.Center
        ) {
            val coverUri = track.coverArtUri
            if (coverUri.isNotBlank()) {
                val request = remember(coverUri) {
                    ImageRequest.Builder(context)
                        .data(coverUri)
                        .size(256, 256)
                        .crossfade(150)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = track.album,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.22f),
                    modifier = Modifier.size(24.dp)
                )
            }

            if (isPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianBottom.copy(alpha = 0.62f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (isAnimatingEq) {
                        AnimatedEqualizerIndicator(tint = EmeraldAccent)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = track.title.ifBlank { track.fileName },
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isPlaying) EmeraldAccent else Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = subtitleText,
                    fontSize = 12.sp,
                    color = SubtitleWhite60,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        IconButton(
            onClick = onInspectSpectrum,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = "Inspect Spectrogram",
                tint = Color.White.copy(alpha = 0.65f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun AnimatedEqualizerIndicator(
    tint: Color,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "eqBars")
    val bar1 by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 360, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.90f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 440, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 310, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar3"
    )

    Row(
        modifier = modifier
            .height(18.dp)
            .width(18.dp),
        horizontalArrangement = Arrangement.spacedBy(2.5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.Bottom
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleY = bar1
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
                .clip(RoundedCornerShape(2.dp))
                .background(tint)
        )
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleY = bar2
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
                .clip(RoundedCornerShape(2.dp))
                .background(tint)
        )
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleY = bar3
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
                .clip(RoundedCornerShape(2.dp))
                .background(tint)
        )
    }
}

/**
 * Shared compact track row used across Folders hierarchy and secondary lists, styled in the
 * flagship obsidian/glass aesthetic.
 */
@Composable
fun MinimalTrackRow(
    track: TrackUiModel,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onInspectSpectrum: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val bitDepth = track.bitDepth.takeIf { it > 0 } ?: 16
    val sampleRate = track.sampleRate.takeIf { it > 0 } ?: 44100
    val subtitleText = remember(track.id, bitDepth, sampleRate, track.documentUri, track.fileName, track.artist) {
        val codec = detectSourceCodecLabel(track.fileName, track.documentUri)
        val rateKhz = formatCompactKhz(sampleRate)
        val artistLabel = track.artist.ifBlank { "Unknown Artist" }
        "${bitDepth}-BIT / $rateKhz kHz • $codec • $artistLabel"
    }
    val dotColor = verdictColor(track.verdict)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RowCardShape14)
            .background(if (isPlaying) RowPlayingSurfaceColor else RowDarkSurfaceColor)
            .border(
                width = 1.dp,
                color = if (isPlaying) PlayingBorderColor else HairlineBorderColor,
                shape = RowCardShape14
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(ThumbShape10)
                .background(ThumbBgColor)
                .border(1.dp, HairlineBorderColor, ThumbShape10),
            contentAlignment = Alignment.Center
        ) {
            val coverUri = track.coverArtUri
            if (coverUri.isNotBlank()) {
                val request = remember(coverUri) {
                    ImageRequest.Builder(context)
                        .data(coverUri)
                        .size(256, 256)
                        .crossfade(150)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = track.album,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.22f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = track.title.ifBlank { track.fileName },
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isPlaying) EmeraldAccent else Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = subtitleText,
                    fontSize = 12.sp,
                    color = SubtitleWhite60,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (onInspectSpectrum != null) {
            IconButton(
                onClick = onInspectSpectrum,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "Inspect Spectrogram",
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.size(20.dp)
                )
            }
        } else {
            Text(
                text = formatShortSpec(bitDepth, sampleRate),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = dotColor
            )
        }
    }
}

private fun formatCompactKhz(sampleRate: Int): String {
    if (sampleRate <= 0) return "44.1"
    return if (sampleRate % 1000 == 0) {
        (sampleRate / 1000).toString()
    } else {
        String.format(Locale.US, "%.1f", sampleRate / 1000.0)
    }
}

private fun verdictColor(verdict: AuditVerdict): Color = when (verdict) {
    AuditVerdict.VERIFIED_LOSSLESS,
    AuditVerdict.UNTAGGED -> EmeraldAccent
    AuditVerdict.FAKE_HIRES_UPSAMPLE,
    AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> SuspectAmber
    AuditVerdict.MD5_MISMATCH,
    AuditVerdict.CRC_ERROR,
    AuditVerdict.BROKEN_CUE -> CorruptCrimson
    AuditVerdict.PENDING -> Color.White.copy(alpha = 0.45f)
}

internal fun simpleQualityBadge(verdict: AuditVerdict): Pair<String, Color>? = when (verdict) {
    AuditVerdict.VERIFIED_LOSSLESS -> "LOSSLESS" to EmeraldAccent
    AuditVerdict.FAKE_HIRES_UPSAMPLE,
    AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> "UPSAMPLED" to SuspectAmber
    AuditVerdict.MD5_MISMATCH,
    AuditVerdict.CRC_ERROR,
    AuditVerdict.BROKEN_CUE -> "CORRUPT" to CorruptCrimson
    AuditVerdict.UNTAGGED -> "LOSSLESS" to EmeraldAccent
    AuditVerdict.PENDING -> null
}

@Composable
private fun FindingMusicLoadingState(
    scannedCount: Int,
    totalCount: Int,
    bottomInsetPadding: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = bottomInsetPadding),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(horizontal = 32.dp)
        ) {
            CircularProgressIndicator(
                color = EmeraldAccent,
                trackColor = Color.White.copy(alpha = 0.12f),
                strokeWidth = 3.dp,
                modifier = Modifier.size(34.dp)
            )
            Text(
                text = "Finding music for you ...",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                textAlign = TextAlign.Center
            )
            if (totalCount > 0) {
                Text(
                    text = "$scannedCount / $totalCount lossless files audited",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.65f)
                )
            }
        }
    }
}

@Composable
private fun MinimalLibraryEmptyState(
    hasQueryOrFilter: Boolean,
    hasScanRoots: Boolean,
    onResetFilters: () -> Unit,
    onPickFolder: () -> Unit,
    onRescanAll: () -> Unit,
    onGoToFolders: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(EmeraldAccent.copy(alpha = 0.14f))
                    .border(1.dp, EmeraldAccent.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (hasQueryOrFilter) Icons.Rounded.Search else Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = EmeraldAccent,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = if (hasQueryOrFilter) "No matching masters" else "Your Library is Empty",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = if (hasQueryOrFilter) {
                    "Try another search term or switch filter pills."
                } else {
                    "Import a folder containing FLAC, WAV, or AIFF files for bit-perfect playback and spectral verification."
                },
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.60f),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(2.dp))
            Button(
                onClick = when {
                    hasQueryOrFilter -> onResetFilters
                    hasScanRoots -> onRescanAll
                    else -> onPickFolder
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldAccent,
                    contentColor = ObsidianBottom
                )
            ) {
                Text(
                    text = when {
                        hasQueryOrFilter -> "Show All Tracks"
                        hasScanRoots -> "Scan Mounted Folders"
                        else -> "Import Audio Folder"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
            if (!hasQueryOrFilter) {
                Text(
                    text = "Browse Folder Hierarchy",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onGoToFolders)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}
