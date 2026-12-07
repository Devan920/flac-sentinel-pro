package com.flacsentinel.pro.ui.folders

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.local.ScanRootEntity
import com.flacsentinel.pro.ui.components.AddToPlaylistBottomSheet
import com.flacsentinel.pro.ui.components.formatBytes
import com.flacsentinel.pro.ui.components.springPressScale
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.library.MinimalTrackRow
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel

private val FoldersEmerald = Color(0xFF1ED760)
private val FoldersObsidian = Color(0xFF06080C)
private val FoldersTopGlow = Color(0xFF131F30)
private val FoldersGlass = Color(0xCC121216)
private val FoldersBorder = Color(0x1FFFFFFF)

private data class FolderNode(
    val name: String,
    val fullPath: String,
    val trackCount: Int,
    val totalSizeBytes: Long,
    val codecSummary: String,
    val tracks: List<TrackUiModel>
)

@Composable
fun FoldersScreen(
    viewModel: DashboardViewModel,
    currentPlayingTrackId: Long?,
    bottomInsetPadding: Dp,
    onShowMessage: (String) -> Unit,
    onOpenNowPlaying: () -> Unit = {},
    onOpenSpectrogram: (TrackUiModel?) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    isAudioPlaying: Boolean = false,
    onEditTrackTags: (TrackUiModel) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current

    var currentFolderPath by remember { mutableStateOf("") }
    var playlistTargetTrack by remember { mutableStateOf<TrackUiModel?>(null) }

    BackHandler(enabled = currentFolderPath.isNotEmpty()) {
        currentFolderPath = currentFolderPath.substringBeforeLast('/', "")
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            takePersistableTreePermission(context, uri)
            viewModel.addScanRoot(uri)
            onShowMessage("Scanning selected folder for lossless audio...")
        }
    }

    val (subFolders, tracksInFolder) = remember(state.tracks, currentFolderPath) {
        val prefix = if (currentFolderPath.isEmpty()) "" else "$currentFolderPath/"
        val folderTracks = linkedMapOf<String, MutableList<TrackUiModel>>()
        val directTracks = mutableListOf<TrackUiModel>()

        for (track in state.tracks) {
            val rel = track.relativePath.trimStart('/')
            if (prefix.isNotEmpty() && !rel.startsWith(prefix)) continue
            val remainder = if (prefix.isEmpty()) rel else rel.removePrefix(prefix)
            val slashIdx = remainder.indexOf('/')
            if (slashIdx < 0) {
                directTracks += track
            } else {
                val childName = remainder.substring(0, slashIdx)
                if (childName.isNotEmpty()) {
                    folderTracks.getOrPut(childName) { mutableListOf() }.add(track)
                }
            }
        }

        val sortedFolders = folderTracks.entries
            .sortedBy { it.key.lowercase() }
            .map { (name, tracks) ->
                val codecs = tracks.asSequence()
                    .map { t -> t.codec.takeIf { it.isNotBlank() } ?: detectSourceCodecLabel(t.fileName, t.documentUri) }
                    .distinct()
                    .toList()
                val sortedFolderTracks = tracks.sortedBy { it.fileName.lowercase() }
                FolderNode(
                    name = name,
                    fullPath = if (currentFolderPath.isEmpty()) name else "$currentFolderPath/$name",
                    trackCount = sortedFolderTracks.size,
                    totalSizeBytes = sortedFolderTracks.sumOf { it.fileSizeBytes.coerceAtLeast(0L) },
                    codecSummary = if (codecs.isEmpty()) "FLAC" else codecs.joinToString(" / "),
                    tracks = sortedFolderTracks
                )
            }
        sortedFolders to directTracks.sortedBy { it.fileName.lowercase() }
    }

    val rootByDisplayName = remember(state.scanRoots) {
        state.scanRoots.associateBy { it.displayName }
    }

    val backdropBrush = remember {
        Brush.verticalGradient(colors = listOf(FoldersTopGlow, FoldersObsidian))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBrush)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = bottomInsetPadding + 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Header Bar
            item(key = "folders_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (currentFolderPath.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentFolderPath = currentFolderPath.substringBeforeLast('/', "")
                                    },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.08f))
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Back",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (currentFolderPath.isEmpty()) {
                                        "Music Folders"
                                    } else {
                                        currentFolderPath.substringAfterLast('/')
                                    },
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (currentFolderPath.isEmpty()) {
                                        "${state.scanRoots.size} source${if (state.scanRoots.size == 1) "" else "s"} • ${state.tracks.size} masters • ${formatBytes(state.summary.totalSizeBytes)}"
                                    } else {
                                        currentFolderPath
                                    },
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.60f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (state.scanRoots.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.rescanAllRoots()
                                        onShowMessage("Rescanning all music folders...")
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Rescan All",
                                        tint = Color.White.copy(alpha = 0.80f),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenSettings()
                                },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.White.copy(alpha = 0.80f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // Prominent Add Music / USB Folder CTA Banner
                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            runCatching { safFolderLauncher.launch(null) }
                                .onFailure { onShowMessage("Folder picker unavailable on this device") }
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = FoldersEmerald.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, FoldersEmerald.copy(alpha = 0.42f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CreateNewFolder,
                                    contentDescription = null,
                                    tint = FoldersEmerald,
                                    modifier = Modifier.size(22.dp)
                                )
                                Column {
                                    Text(
                                        text = "Add Music / USB Folder",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Mount internal storage, microSD, or USB-C OTG storage",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.64f)
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                tint = FoldersEmerald,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    if (state.scanProgress.isScanning) {
                        val total = state.scanProgress.totalDiscovered.coerceAtLeast(1)
                        val progress = (state.scanProgress.scannedCount.toFloat() / total).coerceIn(0f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(CircleShape),
                                color = FoldersEmerald,
                                trackColor = Color.White.copy(alpha = 0.12f)
                            )
                            Text(
                                text = "Auditing ${state.scanProgress.currentFileName.ifBlank { "audio stream" }}...",
                                fontSize = 11.sp,
                                color = FoldersEmerald,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // 2. Folder Cards
            if (subFolders.isNotEmpty()) {
                item(key = "subfolders_label") {
                    Text(
                        text = if (currentFolderPath.isEmpty()) "DIRECTORIES" else "SUBFOLDERS",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = Color.White.copy(alpha = 0.50f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                items(
                    items = subFolders,
                    key = { "dir_${it.fullPath}" },
                    contentType = { "folder_card" }
                ) { folder ->
                    val matchingRoot = if (currentFolderPath.isEmpty()) rootByDisplayName[folder.name] else null
                    FolderGlassCard(
                        folder = folder,
                        matchingRoot = matchingRoot,
                        onOpen = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentFolderPath = folder.fullPath
                        },
                        onPlayFolder = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (folder.tracks.isNotEmpty()) {
                                viewModel.playAll(shuffle = false, overrideTracks = folder.tracks)
                                onOpenNowPlaying()
                            }
                        },
                        onRescanRoot = matchingRoot?.let { root ->
                            {
                                viewModel.rescanRoot(Uri.parse(root.treeUri))
                                onShowMessage("Rescanning ${root.displayName}...")
                            }
                        },
                        onRemoveRoot = matchingRoot?.let { root ->
                            {
                                viewModel.removeScanRoot(Uri.parse(root.treeUri))
                                onShowMessage("Removed folder ${root.displayName}")
                            }
                        }
                    )
                }
            }

            // 3. Standalone Mounted Roots (e.g., empty SAF root without top-level folder match)
            if (currentFolderPath.isEmpty() && state.scanRoots.isNotEmpty()) {
                val topLevelFolderNames = subFolders.mapTo(hashSetOf()) { it.name }
                val standaloneRoots = state.scanRoots.filter { it.displayName !in topLevelFolderNames }
                if (standaloneRoots.isNotEmpty()) {
                    item(key = "mounted_roots_label") {
                        Text(
                            text = "MOUNTED SOURCES",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = Color.White.copy(alpha = 0.50f),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    items(
                        items = standaloneRoots,
                        key = { "root_${it.treeUri}" },
                        contentType = { "mounted_root" }
                    ) { root ->
                        MountedRootCard(
                            root = root,
                            onRescan = {
                                viewModel.rescanRoot(Uri.parse(root.treeUri))
                                onShowMessage("Rescanning ${root.displayName}...")
                            },
                            onRemove = {
                                viewModel.removeScanRoot(Uri.parse(root.treeUri))
                                onShowMessage("Removed ${root.displayName}")
                            }
                        )
                    }
                }
            }

            // 4. Direct Tracks inside this folder
            if (tracksInFolder.isNotEmpty()) {
                item(key = "tracks_in_folder_label") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (currentFolderPath.isEmpty()) "ROOT TRACKS" else "TRACKS IN FOLDER",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = Color.White.copy(alpha = 0.50f)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${tracksInFolder.size} tracks • ${formatBytes(tracksInFolder.sumOf { it.fileSizeBytes.coerceAtLeast(0L) })}",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.50f)
                            )
                            Surface(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.playAll(shuffle = false, overrideTracks = tracksInFolder)
                                    onOpenNowPlaying()
                                },
                                shape = CircleShape,
                                color = FoldersEmerald.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, FoldersEmerald.copy(alpha = 0.40f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Play Folder",
                                        tint = FoldersEmerald,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Play",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FoldersEmerald
                                    )
                                }
                            }
                        }
                    }
                }

                items(
                    items = tracksInFolder,
                    key = { it.documentUri },
                    contentType = { "track_item" }
                ) { track ->
                    MinimalTrackRow(
                        track = track,
                        isPlaying = track.id == currentPlayingTrackId,
                        isAudioPlaying = isAudioPlaying,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.playTrack(track, customQueue = tracksInFolder)
                            onOpenNowPlaying()
                        },
                        onInspectSpectrum = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenSpectrogram(track)
                        },
                        onPlayNext = { viewModel.playNext(track) },
                        onAddToPlaylist = { playlistTargetTrack = track },
                        onEditTags = { onEditTrackTags(track) }
                    )
                }
            }

            // 5. Empty State
            if (subFolders.isEmpty() && tracksInFolder.isEmpty() && state.scanRoots.isEmpty()) {
                item(key = "folders_empty") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = Color.White.copy(alpha = 0.06f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(FoldersEmerald.copy(alpha = 0.14f))
                                    .border(1.dp, FoldersEmerald.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOpen,
                                    contentDescription = null,
                                    tint = FoldersEmerald,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Text(
                                text = "No Music Folders Yet",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "Add internal storage, microSD, or USB-C OTG folders containing FLAC, ALAC (.m4a), WAV, or AIFF masters.",
                                fontSize = 13.sp,
                                color = Color.White.copy(alpha = 0.60f),
                                textAlign = TextAlign.Center
                            )
                            Button(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    runCatching { safFolderLauncher.launch(null) }
                                        .onFailure { onShowMessage("Folder picker unavailable on this device") }
                                },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = FoldersEmerald,
                                    contentColor = FoldersObsidian
                                )
                            ) {
                                Text(
                                    text = "+ Add Music / USB Folder",
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }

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
}

@Composable
private fun FolderGlassCard(
    folder: FolderNode,
    matchingRoot: ScanRootEntity?,
    onOpen: () -> Unit,
    onPlayFolder: () -> Unit,
    onRescanRoot: (() -> Unit)?,
    onRemoveRoot: (() -> Unit)?
) {
    val interactionSource = remember { MutableInteractionSource() }
    val sizeLabel = remember(folder.totalSizeBytes) { formatBytes(folder.totalSizeBytes) }

    Surface(
        onClick = onOpen,
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .springPressScale(interactionSource, pressedScale = 0.985f),
        shape = RoundedCornerShape(14.dp),
        color = FoldersGlass,
        border = BorderStroke(1.dp, FoldersBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(FoldersEmerald.copy(alpha = 0.14f))
                    .border(1.dp, FoldersEmerald.copy(alpha = 0.30f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (matchingRoot?.isUsbOtg == true) Icons.Rounded.Usb else Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = FoldersEmerald,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = folder.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${folder.trackCount} track${if (folder.trackCount == 1) "" else "s"} • $sizeLabel • ${folder.codecSummary}",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.62f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onPlayFolder,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(FoldersEmerald.copy(alpha = 0.16f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play Folder",
                    tint = FoldersEmerald,
                    modifier = Modifier.size(18.dp)
                )
            }

            if (onRescanRoot != null) {
                IconButton(
                    onClick = onRescanRoot,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Rescan Folder",
                        tint = Color.White.copy(alpha = 0.70f),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            if (onRemoveRoot != null) {
                IconButton(
                    onClick = onRemoveRoot,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remove Folder",
                        tint = Color(0xFFFF6B81),
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MountedRootCard(
    root: ScanRootEntity,
    onRescan: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = FoldersGlass,
        border = BorderStroke(1.dp, FoldersBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (root.isUsbOtg) Icons.Rounded.Usb else Icons.Rounded.FolderOpen,
                contentDescription = null,
                tint = FoldersEmerald,
                modifier = Modifier.size(22.dp)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp)
            ) {
                Text(
                    text = root.displayName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${root.trackCount} tracks indexed",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.55f)
                )
            }
            IconButton(onClick = onRescan, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Rescan", tint = Color.White.copy(alpha = 0.78f), modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = Color(0xFFFF6B81), modifier = Modifier.size(18.dp))
            }
        }
    }
}
