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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Biotech
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import com.flacsentinel.pro.core.model.AlbumUiModel
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.PlaylistTrackItemUiModel
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.ui.components.AddToPlaylistBottomSheet
import com.flacsentinel.pro.ui.components.PlaylistMosaicArt
import com.flacsentinel.pro.ui.components.PlaylistNameDialog
import com.flacsentinel.pro.ui.components.TrackAuditDetailsDialog
import com.flacsentinel.pro.ui.components.TrackOverflowDropdownMenu
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.components.springPressScale
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.dashboard.LibraryViewSection
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel
import kotlinx.coroutines.launch
import java.util.Locale

private val EmeraldAccent = Color(0xFF1ED760)
private val SuspectAmber = Color(0xFFFFB454)
private val CorruptCrimson = Color(0xFFFF4D6D)
private val ObsidianBottom = Color(0xFF06080C)
private val TopObsidianGlow = Color(0xFF131F30)
private val ThumbShape10 = RoundedCornerShape(10.dp)
private val RowCardShape14 = RoundedCornerShape(14.dp)
private val ThumbBgColor = Color(0xFF141B26)
private val HairlineBorderColor = Color(0x1FFFFFFF)
private val PlayingBorderColor = Color(0xB31ED760)
private val RowDarkSurfaceColor = Color(0xE6121216)
private val RowPlayingSurfaceColor = Color(0x1A1ED760)
private val SubtitleWhite60 = Color(0x99FFFFFF)
private val AlbumPlaceholderTint = Color(0x38FFFFFF)
private val ModalSheetDark = Color(0xFF111824)

private data class LibraryChipItem(
    val section: LibraryViewSection,
    val label: String
)

private val PrimarySectionChips = listOf(
    LibraryChipItem(LibraryViewSection.ALL_SONGS, "All Songs"),
    LibraryChipItem(LibraryViewSection.ALBUMS, "Albums"),
    LibraryChipItem(LibraryViewSection.PLAYLISTS, "Playlists"),
    LibraryChipItem(LibraryViewSection.HI_RES, "Hi-Res"),
    LibraryChipItem(LibraryViewSection.VERIFIED, "Verified"),
    LibraryChipItem(LibraryViewSection.SUSPECT, "Suspect")
)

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
    onEditTrackTags: (TrackUiModel) -> Unit = {},
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var playlistTargetTrack by remember { mutableStateOf<TrackUiModel?>(null) }
    var selectedAlbumKey by remember { mutableStateOf<String?>(null) }
    var selectedPlaylistId by remember { mutableStateOf<Long?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var renamePlaylistTarget by remember { mutableStateOf<PlaylistUiModel?>(null) }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            takePersistableTreePermission(context, uri)
            viewModel.addScanRoot(uri)
            onShowMessage("Scanning lossless folder...")
        }
    }

    val searchLower = state.searchQuery.trim().lowercase(Locale.US)
    val filteredAlbums = remember(state.albums, searchLower) {
        if (searchLower.isBlank()) state.albums
        else state.albums.filter { album ->
            album.title.lowercase(Locale.US).contains(searchLower) ||
                album.albumArtist.lowercase(Locale.US).contains(searchLower) ||
                album.year.lowercase(Locale.US).contains(searchLower)
        }
    }
    val albumRows = remember(filteredAlbums) { filteredAlbums.chunked(2) }

    val filteredPlaylists = remember(state.playlists, searchLower) {
        if (searchLower.isBlank()) state.playlists
        else state.playlists.filter { pl ->
            pl.name.lowercase(Locale.US).contains(searchLower)
        }
    }

    val selectedAlbum = remember(selectedAlbumKey, state.albums) {
        selectedAlbumKey?.let { key -> state.albums.firstOrNull { it.albumKey == key } }
    }
    val selectedPlaylist = remember(selectedPlaylistId, state.playlists) {
        selectedPlaylistId?.let { id -> state.playlists.firstOrNull { it.id == id } }
    }

    val backdropBrush = remember {
        Brush.verticalGradient(
            colors = listOf(TopObsidianGlow, ObsidianBottom)
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBrush)
    ) {
        val isInitialScanLoading = state.scanProgress.isScanning &&
            state.tracks.isEmpty() &&
            state.selectedSection == LibraryViewSection.ALL_SONGS

        if (isInitialScanLoading) {
            FindingMusicLoadingState(
                scannedCount = state.scanProgress.scannedCount,
                totalCount = state.scanProgress.totalDiscovered,
                bottomInsetPadding = bottomInsetPadding
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
                contentPadding = PaddingValues(
                    top = 12.dp,
                    bottom = bottomInsetPadding + 16.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Flagship Header
                item(key = "library_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Library",
                                fontSize = 27.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                letterSpacing = (-0.4).sp
                            )
                            Text(
                                text = if (state.scanProgress.isScanning) {
                                    "Scanning ${state.scanProgress.scannedCount}/${state.scanProgress.totalDiscovered.coerceAtLeast(1)} audio masters..."
                                } else {
                                    "${state.summary.totalTracks} tracks • ${state.albums.size} albums"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.60f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    runCatching { safFolderLauncher.launch(null) }
                                        .onFailure { onShowMessage("Folder picker unavailable") }
                                },
                                shape = CircleShape,
                                color = EmeraldAccent.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CreateNewFolder,
                                        contentDescription = "Add Music Folder",
                                        tint = EmeraldAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Add",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = EmeraldAccent
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenDeepAudit()
                                },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Biotech,
                                    contentDescription = "Forensic Audio Lab",
                                    tint = Color.White.copy(alpha = 0.85f),
                                    modifier = Modifier.size(21.dp)
                                )
                            }

                            Box {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onOpenSettings()
                                    },
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = "Settings",
                                        tint = Color.White.copy(alpha = 0.85f),
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                                if (hasNotificationDot) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 7.dp, end = 7.dp)
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(EmeraldAccent)
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Active Scan Progress Strip
                item(key = "scan_strip") {
                    AnimatedVisibility(
                        visible = state.scanProgress.isScanning,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val total = state.scanProgress.totalDiscovered.coerceAtLeast(1)
                            val frac = (state.scanProgress.scannedCount.toFloat() / total).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { frac },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape),
                                color = EmeraldAccent,
                                trackColor = Color.White.copy(alpha = 0.12f)
                            )
                        }
                    }
                }

                // 3. Glassmorphic Search Bar
                item(key = "library_search") {
                    GlassSearchInput(
                        query = state.searchQuery,
                        onQueryChange = viewModel::onSearchQueryChange,
                        placeholder = when (state.selectedSection) {
                            LibraryViewSection.ALBUMS -> "Search albums or artists..."
                            LibraryViewSection.PLAYLISTS -> "Search playlists..."
                            else -> "Search songs, artists, albums, ALAC/FLAC..."
                        },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }

                // 4. Quick Filter Chips Row
                item(key = "library_filter_chips") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(PrimarySectionChips, key = { it.section.name }) { chip ->
                            val selected = state.selectedSection == chip.section
                            val countSuffix = when (chip.section) {
                                LibraryViewSection.ALBUMS -> if (state.albums.isNotEmpty()) " (${state.albums.size})" else ""
                                LibraryViewSection.PLAYLISTS -> if (state.playlists.isNotEmpty()) " (${state.playlists.size})" else ""
                                else -> ""
                            }
                            Surface(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.onSectionSelect(chip.section)
                                    scope.launch { listState.animateScrollToItem(0) }
                                },
                                shape = CircleShape,
                                color = if (selected) EmeraldAccent else Color.White.copy(alpha = 0.08f),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) EmeraldAccent else Color.White.copy(alpha = 0.14f)
                                )
                            ) {
                                Text(
                                    text = "${chip.label}$countSuffix",
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) ObsidianBottom else Color.White.copy(alpha = 0.88f),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }

                // 5. Quick Play / Shuffle / New Playlist Action Strip
                item(key = "library_actions") {
                    when (state.selectedSection) {
                        LibraryViewSection.ALBUMS -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${filteredAlbums.size} Album${if (filteredAlbums.size == 1) "" else "s"}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.65f)
                                )
                                if (filteredAlbums.isNotEmpty()) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.Shuffle,
                                        label = "Shuffle Albums",
                                        filled = false,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.playAll(
                                                shuffle = true,
                                                overrideTracks = filteredAlbums.flatMap { it.tracks }
                                            )
                                            onOpenNowPlaying()
                                        }
                                    )
                                }
                            }
                        }
                        LibraryViewSection.PLAYLISTS -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${filteredPlaylists.size} Custom Playlist${if (filteredPlaylists.size == 1) "" else "s"}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.65f)
                                )
                                ActionPillButton(
                                    icon = Icons.Rounded.Add,
                                    label = "New Playlist",
                                    filled = true,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        showCreatePlaylistDialog = true
                                    }
                                )
                            }
                        }
                        else -> {
                            if (state.tracks.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ActionPillButton(
                                        icon = Icons.Rounded.PlayArrow,
                                        label = "Play All",
                                        filled = true,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.playAll(shuffle = false)
                                            onOpenNowPlaying()
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    ActionPillButton(
                                        icon = Icons.Rounded.Shuffle,
                                        label = "Shuffle All",
                                        filled = false,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.playAll(shuffle = true)
                                            onOpenNowPlaying()
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                // 6. Active Section Body
                when (state.selectedSection) {
                    LibraryViewSection.ALBUMS -> {
                        if (albumRows.isEmpty()) {
                            item(key = "albums_empty") {
                                MinimalLibraryEmptyState(
                                    hasQueryOrFilter = searchLower.isNotBlank(),
                                    hasScanRoots = state.scanRoots.isNotEmpty(),
                                    onResetFilters = { viewModel.onSearchQueryChange("") },
                                    onPickFolder = {
                                        runCatching { safFolderLauncher.launch(null) }
                                            .onFailure { onShowMessage("Folder picker unavailable") }
                                    },
                                    onRescanAll = {
                                        viewModel.rescanAllRoots()
                                        onShowMessage("Rescanning folders...")
                                    },
                                    onGoToFolders = onGoToFolders
                                )
                            }
                        } else {
                            items(
                                items = albumRows,
                                key = { row -> row.joinToString("|") { it.albumKey } },
                                contentType = { "album_grid_row" }
                            ) { rowAlbums ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    for (album in rowAlbums) {
                                        AlbumGridCard(
                                            album = album,
                                            isPlaying = album.tracks.any { it.id == currentPlayingTrackId },
                                            onClick = {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                selectedAlbumKey = album.albumKey
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowAlbums.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    LibraryViewSection.PLAYLISTS -> {
                        if (filteredPlaylists.isEmpty()) {
                            item(key = "playlists_empty") {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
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
                                                imageVector = Icons.Rounded.LibraryMusic,
                                                contentDescription = null,
                                                tint = EmeraldAccent,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        }
                                        Text(
                                            text = if (searchLower.isNotBlank()) "No Matching Playlists" else "Create Your First Playlist",
                                            fontSize = 17.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = "Curate lossless listening sessions, DAC reference tests, and hi-res favorites.",
                                            fontSize = 13.sp,
                                            color = Color.White.copy(alpha = 0.62f),
                                            textAlign = TextAlign.Center
                                        )
                                        Button(
                                            onClick = { showCreatePlaylistDialog = true },
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = EmeraldAccent,
                                                contentColor = ObsidianBottom
                                            )
                                        ) {
                                            Text("+ New Playlist", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        } else {
                            items(
                                items = filteredPlaylists,
                                key = { "pl_${it.id}" },
                                contentType = { "playlist_card" }
                            ) { playlist ->
                                PlaylistRowCard(
                                    playlist = playlist,
                                    isPlaying = playlist.tracks.any { it.id == currentPlayingTrackId },
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedPlaylistId = playlist.id
                                    },
                                    onPlay = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (playlist.tracks.isNotEmpty()) {
                                            viewModel.playPlaylist(playlist, shuffle = false)
                                            onOpenNowPlaying()
                                        } else {
                                            onShowMessage("Add tracks to \"${playlist.name}\" first")
                                        }
                                    },
                                    onShuffle = {
                                        if (playlist.tracks.isNotEmpty()) {
                                            viewModel.playPlaylist(playlist, shuffle = true)
                                            onOpenNowPlaying()
                                        }
                                    },
                                    onRename = { renamePlaylistTarget = playlist },
                                    onDelete = {
                                        if (selectedPlaylistId == playlist.id) selectedPlaylistId = null
                                        viewModel.deletePlaylist(playlist.id)
                                    },
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }

                    else -> {
                        if (state.tracks.isEmpty()) {
                            item(key = "tracks_empty") {
                                val hasFilterOrQuery = searchLower.isNotBlank() ||
                                    state.selectedFilter != TrackFilter.ALL ||
                                    state.selectedSection != LibraryViewSection.ALL_SONGS
                                MinimalLibraryEmptyState(
                                    hasQueryOrFilter = hasFilterOrQuery,
                                    hasScanRoots = state.scanRoots.isNotEmpty(),
                                    onResetFilters = {
                                        viewModel.onSearchQueryChange("")
                                        viewModel.onSectionSelect(LibraryViewSection.ALL_SONGS)
                                    },
                                    onPickFolder = {
                                        runCatching { safFolderLauncher.launch(null) }
                                            .onFailure { onShowMessage("Folder picker unavailable") }
                                    },
                                    onRescanAll = {
                                        viewModel.rescanAllRoots()
                                        onShowMessage("Rescanning folders...")
                                    },
                                    onGoToFolders = onGoToFolders
                                )
                            }
                        } else {
                            items(
                                items = state.tracks,
                                key = { it.documentUri },
                                contentType = { "track_row" }
                            ) { track ->
                                MinimalTrackRow(
                                    track = track,
                                    isPlaying = track.id == currentPlayingTrackId,
                                    isAudioPlaying = isAudioPlaying,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.playTrack(track)
                                        onOpenNowPlaying()
                                    },
                                    onInspectSpectrum = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onOpenSpectrogram(track)
                                    },
                                    onPlayNext = { viewModel.playNext(track) },
                                    onAddToPlaylist = { playlistTargetTrack = track },
                                    onEditTags = { onEditTrackTags(track) },
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Album Detail Bottom Sheet
    selectedAlbum?.let { album ->
        AlbumDetailBottomSheet(
            album = album,
            currentPlayingTrackId = currentPlayingTrackId,
            isAudioPlaying = isAudioPlaying,
            onPlayAlbum = { shuffle ->
                viewModel.playAlbum(album, shuffle = shuffle)
                selectedAlbumKey = null
                onOpenNowPlaying()
            },
            onPlayTrack = { track ->
                viewModel.playTrack(track, customQueue = album.tracks)
                selectedAlbumKey = null
                onOpenNowPlaying()
            },
            onPlayNext = { track -> viewModel.playNext(track) },
            onAddToPlaylist = { track -> playlistTargetTrack = track },
            onInspectSpectrum = { track ->
                selectedAlbumKey = null
                onOpenSpectrogram(track)
            },
            onEditTags = { track ->
                selectedAlbumKey = null
                onEditTrackTags(track)
            },
            onDismiss = { selectedAlbumKey = null }
        )
    }

    // Playlist Detail Bottom Sheet (Reorderable + Editable)
    selectedPlaylist?.let { pl ->
        PlaylistDetailBottomSheet(
            playlist = pl,
            currentPlayingTrackId = currentPlayingTrackId,
            isAudioPlaying = isAudioPlaying,
            onPlayPlaylist = { shuffle ->
                if (pl.tracks.isNotEmpty()) {
                    viewModel.playPlaylist(pl, shuffle = shuffle)
                    selectedPlaylistId = null
                    onOpenNowPlaying()
                } else {
                    onShowMessage("Add tracks via any track's ⋮ menu")
                }
            },
            onPlayTrack = { track ->
                viewModel.playTrack(track, customQueue = pl.tracks)
                selectedPlaylistId = null
                onOpenNowPlaying()
            },
            onMoveUp = { idx ->
                if (idx > 0) viewModel.movePlaylistTrack(pl.id, idx, idx - 1)
            },
            onMoveDown = { idx ->
                if (idx < pl.entries.lastIndex) viewModel.movePlaylistTrack(pl.id, idx, idx + 1)
            },
            onRemoveEntry = { entry ->
                viewModel.removeTrackFromPlaylist(entry.entryId)
            },
            onPlayNext = { track -> viewModel.playNext(track) },
            onAddToAnotherPlaylist = { track -> playlistTargetTrack = track },
            onInspectSpectrum = { track ->
                selectedPlaylistId = null
                onOpenSpectrogram(track)
            },
            onRename = { renamePlaylistTarget = pl },
            onDelete = {
                selectedPlaylistId = null
                viewModel.deletePlaylist(pl.id)
            },
            onDismiss = { selectedPlaylistId = null }
        )
    }

    // Add to Playlist Sheet
    playlistTargetTrack?.let { track ->
        AddToPlaylistBottomSheet(
            targetTrack = track,
            playlists = state.playlists,
            onSelectPlaylist = { pl ->
                viewModel.addTracksToPlaylist(pl.id, listOf(track.id))
            },
            onCreateAndAdd = { name ->
                viewModel.createPlaylist(name, listOf(track.id))
            },
            onDismiss = { playlistTargetTrack = null }
        )
    }

    // New Playlist Dialog
    if (showCreatePlaylistDialog) {
        PlaylistNameDialog(
            title = "New Playlist",
            initialName = "",
            confirmLabel = "Create",
            onConfirm = { newName ->
                showCreatePlaylistDialog = false
                viewModel.createPlaylist(newName)
            },
            onDismiss = { showCreatePlaylistDialog = false }
        )
    }

    // Rename Playlist Dialog
    renamePlaylistTarget?.let { target ->
        PlaylistNameDialog(
            title = "Rename Playlist",
            initialName = target.name,
            confirmLabel = "Save",
            onConfirm = { newName ->
                renamePlaylistTarget = null
                viewModel.renamePlaylist(target.id, newName)
            },
            onDismiss = { renamePlaylistTarget = null }
        )
    }
}

@Composable
private fun GlassSearchInput(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.07f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.55f),
                modifier = Modifier.size(18.dp)
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 14.sp,
                        color = Color.White.copy(alpha = 0.42f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    cursorBrush = SolidColor(EmeraldAccent),
                    textStyle = TextStyle(
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    tint = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") }
                )
            }
        }
    }
}

@Composable
private fun ActionPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.springPressScale(interactionSource, pressedScale = 0.95f),
        shape = CircleShape,
        color = if (filled) EmeraldAccent else Color.White.copy(alpha = 0.08f),
        border = BorderStroke(
            1.dp,
            if (filled) EmeraldAccent else Color.White.copy(alpha = 0.16f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (filled) ObsidianBottom else Color.White,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = if (filled) ObsidianBottom else Color.White,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AlbumGridCard(
    album: AlbumUiModel,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val codecLabel = album.primaryCodec.ifBlank { "FLAC" }
    val resTag = if (album.maxBitDepth >= 24 || album.maxSampleRate > 48_000) {
        "$codecLabel • ${formatShortSpec(album.maxBitDepth, album.maxSampleRate)}"
    } else {
        codecLabel
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier.springPressScale(interactionSource, pressedScale = 0.97f),
        shape = RoundedCornerShape(16.dp),
        color = if (isPlaying) RowPlayingSurfaceColor else Color.White.copy(alpha = 0.05f),
        border = BorderStroke(1.dp, if (isPlaying) PlayingBorderColor else HairlineBorderColor)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ThumbBgColor),
                contentAlignment = Alignment.Center
            ) {
                if (album.coverArtUri.isNotBlank()) {
                    val req = remember(album.coverArtUri) {
                        ImageRequest.Builder(context)
                            .data(album.coverArtUri)
                            .size(320, 320)
                            .crossfade(180)
                            .build()
                    }
                    AsyncImage(
                        model = req,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Album,
                        contentDescription = null,
                        tint = AlbumPlaceholderTint,
                        modifier = Modifier.size(48.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xC806080C))
                        .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = resTag,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (album.maxBitDepth >= 24) EmeraldAccent else Color.White.copy(alpha = 0.90f),
                        maxLines = 1
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = album.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPlaying) EmeraldAccent else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(album.albumArtist.ifBlank { "Various Artists" })
                        if (album.year.isNotBlank()) append(" • ${album.year}")
                    },
                    fontSize = 12.sp,
                    color = SubtitleWhite60,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${album.trackCount} track${if (album.trackCount == 1) "" else "s"} • ${formatDurationMs(album.totalDurationMs)}",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.45f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun PlaylistRowCard(
    playlist: PlaylistUiModel,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RowCardShape14,
        color = if (isPlaying) RowPlayingSurfaceColor else RowDarkSurfaceColor,
        border = BorderStroke(1.dp, if (isPlaying) PlayingBorderColor else HairlineBorderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlaylistMosaicArt(
                coverUris = playlist.coverArtUris,
                size = 58.dp,
                cornerRadius = 12.dp
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = playlist.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isPlaying) EmeraldAccent else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${playlist.trackCount} track${if (playlist.trackCount == 1) "" else "s"} • ${formatDurationMs(playlist.totalDurationMs)}",
                    fontSize = 12.sp,
                    color = SubtitleWhite60,
                    maxLines = 1
                )
            }

            IconButton(
                onClick = onPlay,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(EmeraldAccent.copy(alpha = 0.16f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play Playlist",
                    tint = EmeraldAccent,
                    modifier = Modifier.size(18.dp)
                )
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Playlist Options",
                        tint = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = Color(0xFF141D2A)
                ) {
                    DropdownMenuItem(
                        text = { Text("Shuffle Play", color = Color.White) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = EmeraldAccent)
                        },
                        onClick = {
                            menuExpanded = false
                            onShuffle()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename", color = Color.White) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Edit, contentDescription = null, tint = Color.White.copy(alpha = 0.85f))
                        },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete Playlist", color = CorruptCrimson) },
                        leadingIcon = {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = CorruptCrimson)
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumDetailBottomSheet(
    album: AlbumUiModel,
    currentPlayingTrackId: Long?,
    isAudioPlaying: Boolean,
    onPlayAlbum: (shuffle: Boolean) -> Unit,
    onPlayTrack: (TrackUiModel) -> Unit,
    onPlayNext: (TrackUiModel) -> Unit,
    onAddToPlaylist: (TrackUiModel) -> Unit,
    onInspectSpectrum: (TrackUiModel) -> Unit,
    onEditTags: (TrackUiModel) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val distinctDiscs = remember(album.tracks) {
        album.tracks.map { it.discNumber.coerceAtLeast(1) }.distinct()
    }
    val hasMultipleDiscs = distinctDiscs.size > 1
    val codecSpec = "${album.primaryCodec.ifBlank { "FLAC" }} • ${formatShortSpec(album.maxBitDepth, album.maxSampleRate)}"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ModalSheetDark,
        contentColor = Color.White
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "album_sheet_header") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(ThumbBgColor)
                                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (album.coverArtUri.isNotBlank()) {
                                val req = remember(album.coverArtUri) {
                                    ImageRequest.Builder(context)
                                        .data(album.coverArtUri)
                                        .size(320, 320)
                                        .crossfade(160)
                                        .build()
                                }
                                AsyncImage(
                                    model = req,
                                    contentDescription = album.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Album,
                                    contentDescription = null,
                                    tint = AlbumPlaceholderTint,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = album.title,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(album.albumArtist.ifBlank { "Various Artists" })
                                    if (album.year.isNotBlank()) append(" • ${album.year}")
                                },
                                fontSize = 13.sp,
                                color = Color.White.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = EmeraldAccent.copy(alpha = 0.14f),
                                border = BorderStroke(0.8.dp, EmeraldAccent.copy(alpha = 0.45f))
                            ) {
                                Text(
                                    text = "$codecSpec • ${album.trackCount} tracks",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = EmeraldAccent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ActionPillButton(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Play Album",
                            filled = true,
                            onClick = { onPlayAlbum(false) },
                            modifier = Modifier.weight(1f)
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.Shuffle,
                            label = "Shuffle",
                            filled = false,
                            onClick = { onPlayAlbum(true) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            itemsIndexed(
                items = album.tracks,
                key = { _, t -> "alb_${t.id}_${t.documentUri}" }
            ) { idx, track ->
                val disc = track.discNumber.coerceAtLeast(1)
                val prevDisc = if (idx > 0) album.tracks[idx - 1].discNumber.coerceAtLeast(1) else -1
                if (hasMultipleDiscs && disc != prevDisc) {
                    Text(
                        text = "DISC $disc",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        color = Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.padding(top = if (idx == 0) 6.dp else 10.dp, bottom = 2.dp)
                    )
                }

                MinimalTrackRow(
                    track = track,
                    isPlaying = track.id == currentPlayingTrackId,
                    isAudioPlaying = isAudioPlaying,
                    onClick = { onPlayTrack(track) },
                    onInspectSpectrum = { onInspectSpectrum(track) },
                    onPlayNext = { onPlayNext(track) },
                    onAddToPlaylist = { onAddToPlaylist(track) },
                    onEditTags = { onEditTags(track) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistDetailBottomSheet(
    playlist: PlaylistUiModel,
    currentPlayingTrackId: Long?,
    isAudioPlaying: Boolean,
    onPlayPlaylist: (shuffle: Boolean) -> Unit,
    onPlayTrack: (TrackUiModel) -> Unit,
    onMoveUp: (Int) -> Unit,
    onMoveDown: (Int) -> Unit,
    onRemoveEntry: (PlaylistTrackItemUiModel) -> Unit,
    onPlayNext: (TrackUiModel) -> Unit,
    onAddToAnotherPlaylist: (TrackUiModel) -> Unit,
    onInspectSpectrum: (TrackUiModel) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ModalSheetDark,
        contentColor = Color.White
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "pl_sheet_header") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlaylistMosaicArt(
                            coverUris = playlist.coverArtUris,
                            size = 82.dp,
                            cornerRadius = 14.dp
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = playlist.name,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${playlist.trackCount} track${if (playlist.trackCount == 1) "" else "s"} • ${formatDurationMs(playlist.totalDurationMs)}",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.65f)
                            )
                        }
                        IconButton(onClick = onRename) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Rename", tint = Color.White.copy(alpha = 0.80f))
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = CorruptCrimson)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ActionPillButton(
                            icon = Icons.Rounded.PlayArrow,
                            label = "Play",
                            filled = true,
                            onClick = { onPlayPlaylist(false) },
                            modifier = Modifier.weight(1f)
                        )
                        ActionPillButton(
                            icon = Icons.Rounded.Shuffle,
                            label = "Shuffle",
                            filled = false,
                            onClick = { onPlayPlaylist(true) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (playlist.entries.isEmpty()) {
                item(key = "pl_sheet_empty") {
                    Text(
                        text = "No tracks yet. Tap the ⋮ menu on any song in Library or Folders and pick \"Add to Playlist\".",
                        fontSize = 13.sp,
                        color = Color.White.copy(alpha = 0.60f),
                        modifier = Modifier.padding(vertical = 18.dp)
                    )
                }
            } else {
                itemsIndexed(
                    items = playlist.entries,
                    key = { _, entry -> entry.entryId }
                ) { idx, entry ->
                    val track = entry.track
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MinimalTrackRow(
                            track = track,
                            isPlaying = track.id == currentPlayingTrackId,
                            isAudioPlaying = isAudioPlaying,
                            onClick = { onPlayTrack(track) },
                            onInspectSpectrum = { onInspectSpectrum(track) },
                            onPlayNext = { onPlayNext(track) },
                            onAddToPlaylist = { onAddToAnotherPlaylist(track) },
                            onRemoveFromPlaylist = { onRemoveEntry(entry) },
                            modifier = Modifier.weight(1f)
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(
                                onClick = { onMoveUp(idx) },
                                enabled = idx > 0,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = "Move up",
                                    tint = if (idx > 0) Color.White.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.22f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMoveDown(idx) },
                                enabled = idx < playlist.entries.lastIndex,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDownward,
                                    contentDescription = "Move down",
                                    tint = if (idx < playlist.entries.lastIndex) Color.White.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.22f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MinimalTrackRow(
    track: TrackUiModel,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onInspectSpectrum: () -> Unit,
    isAudioPlaying: Boolean = true,
    onPlayNext: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onEditTags: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    var menuExpanded by remember { mutableStateOf(false) }
    var showAuditDetailsDialog by remember { mutableStateOf(false) }

    val codecLabel = track.codec.takeIf { it.isNotBlank() }
        ?: detectSourceCodecLabel(track.fileName, track.documentUri)
    val shortSpec = formatShortSpec(track.bitDepth, track.sampleRate)
    val badge = simpleQualityBadge(track.verdict)
    val titleText = track.title.ifBlank { track.fileName }
    val artistAlbumText = buildString {
        append(track.artist.ifBlank { "Unknown Artist" })
        if (track.album.isNotBlank() && !track.album.equals("Unknown Album", ignoreCase = true)) {
            append(" • ${track.album}")
        }
    }

    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = modifier
            .fillMaxWidth()
            .springPressScale(interactionSource, pressedScale = 0.985f),
        shape = RowCardShape14,
        color = if (isPlaying) RowPlayingSurfaceColor else RowDarkSurfaceColor,
        border = BorderStroke(1.dp, if (isPlaying) PlayingBorderColor else HairlineBorderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(ThumbShape10)
                    .background(ThumbBgColor),
                contentAlignment = Alignment.Center
            ) {
                if (track.coverArtUri.isNotBlank()) {
                    val req = remember(track.coverArtUri) {
                        ImageRequest.Builder(context)
                            .data(track.coverArtUri)
                            .size(160, 160)
                            .crossfade(140)
                            .build()
                    }
                    AsyncImage(
                        model = req,
                        contentDescription = titleText,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Album,
                        contentDescription = null,
                        tint = AlbumPlaceholderTint,
                        modifier = Modifier.size(26.dp)
                    )
                }

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x8A06080C)),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedEqualizerIndicator(active = isAudioPlaying)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 11.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = titleText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isPlaying) EmeraldAccent else Color.White,
                    maxLines = 2,
                    lineHeight = 18.sp,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = artistAlbumText,
                    fontSize = 12.sp,
                    color = SubtitleWhite60,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "$codecLabel • $shortSpec",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (track.bitDepth >= 24 || track.sampleRate > 48_000) {
                            EmeraldAccent
                        } else {
                            Color.White.copy(alpha = 0.65f)
                        },
                        maxLines = 1
                    )
                    if (badge != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(badge.second.copy(alpha = 0.14f))
                                .border(0.6.dp, badge.second.copy(alpha = 0.40f), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = badge.first,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = badge.second
                            )
                        }
                    }
                }
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Track Options",
                        tint = Color.White.copy(alpha = 0.62f),
                        modifier = Modifier.size(19.dp)
                    )
                }

                TrackOverflowDropdownMenu(
                    expanded = menuExpanded,
                    track = track,
                    onDismiss = { menuExpanded = false },
                    onPlayNext = { onPlayNext?.invoke() ?: onClick() },
                    onAddToPlaylist = { onAddToPlaylist?.invoke() },
                    onInspectSpectrum = onInspectSpectrum,
                    onShowAuditDetails = { showAuditDetailsDialog = true },
                    onEditTags = onEditTags,
                    onRemoveFromPlaylist = onRemoveFromPlaylist
                )
            }
        }
    }

    if (showAuditDetailsDialog) {
        TrackAuditDetailsDialog(
            track = track,
            onInspectSpectrogram = onInspectSpectrum,
            onDismiss = { showAuditDetailsDialog = false }
        )
    }
}

@Composable
private fun AnimatedEqualizerIndicator(active: Boolean) {
    if (!active) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = EmeraldAccent,
            modifier = Modifier.size(20.dp)
        )
        return
    }
    val infinite = rememberInfiniteTransition(label = "trackEq")
    val bar1 by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(360, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar1"
    )
    val bar2 by infinite.animateFloat(
        initialValue = 0.90f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(
            animation = tween(420, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar2"
    )
    val bar3 by infinite.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(310, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "eqBar3"
    )

    Row(
        modifier = Modifier.height(16.dp),
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(bar1, bar2, bar3).forEach { heightFraction ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleY = heightFraction
                        transformOrigin = TransformOrigin(0.5f, 1.0f)
                    }
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(EmeraldAccent)
            )
        }
    }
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
                    "Import a folder containing FLAC, ALAC (.m4a), WAV, or AIFF files for bit-perfect playback and spectral verification."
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
