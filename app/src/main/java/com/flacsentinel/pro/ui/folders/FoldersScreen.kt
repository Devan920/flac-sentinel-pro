package com.flacsentinel.pro.ui.folders

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.dashboard.DashboardViewModel
import com.flacsentinel.pro.ui.library.MinimalTrackRow
import com.flacsentinel.pro.ui.player.detectSourceCodecLabel

private val FoldersEmerald = Color(0xFF1ED760)
private val FoldersObsidian = Color(0xFF06080C)

@Immutable
private data class FolderNode(
    val name: String,
    val fullPath: String,
    val trackCount: Int,
    val codecSummary: String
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
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var currentFolderPath by remember { mutableStateOf("") }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                takePersistableTreePermission(context, uri)
                viewModel.addScanRoot(uri)
            }.onFailure { err ->
                onShowMessage("Could not mount folder: ${err.message ?: "Access denied"}")
            }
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
                    .map { detectSourceCodecLabel(it.fileName, it.documentUri) }
                    .distinct()
                    .toList()
                FolderNode(
                    name = name,
                    fullPath = if (currentFolderPath.isEmpty()) name else "$currentFolderPath/$name",
                    trackCount = tracks.size,
                    codecSummary = if (codecs.isEmpty()) "FLAC" else codecs.joinToString(" / ")
                )
            }
        sortedFolders to directTracks
    }

    val rootByDisplayName = remember(state.scanRoots) {
        state.scanRoots.associateBy { it.displayName }
    }

    val allCodecSummary = remember(state.tracks) {
        val codecs = state.tracks.asSequence()
            .map { detectSourceCodecLabel(it.fileName, it.documentUri) }
            .distinct()
            .toList()
        if (codecs.isEmpty()) "FLAC / WAV" else codecs.joinToString(" / ")
    }

    val ambientBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF131F30),
                Color(0xFF080B10),
                FoldersObsidian
            )
        )
    }

    val statusTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ambientBrush)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = statusTopPadding + 14.dp,
                bottom = bottomInsetPadding + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Flagship Top Action Header
            item(key = "folders_top_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (currentFolderPath.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Music Folders",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${state.scanRoots.size} mounted source${if (state.scanRoots.size == 1) "" else "s"} • ${state.tracks.size} lossless files",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.58f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentFolderPath = currentFolderPath.substringBeforeLast('/', "")
                                },
                                shape = CircleShape,
                                color = Color.White.copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Up Folder",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = currentFolderPath.substringAfterLast('/'),
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = currentFolderPath,
                                    fontSize = 11.sp,
                                    color = Color.White.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                runCatching { safFolderLauncher.launch(null) }
                                    .onFailure { onShowMessage("Folder picker unavailable on this device") }
                            },
                            shape = CircleShape,
                            color = FoldersEmerald.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, FoldersEmerald.copy(alpha = 0.45f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    tint = FoldersEmerald,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Add Folder",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = FoldersEmerald
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenSettings()
                            },
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.08f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings",
                                    tint = Color.White,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Folder Cards (when browsing hierarchy)
            if (subFolders.isNotEmpty()) {
                items(
                    items = subFolders,
                    key = { "dir_${it.fullPath}" },
                    contentType = { "folder_item" }
                ) { folder ->
                    val matchingRoot = if (currentFolderPath.isEmpty()) rootByDisplayName[folder.name] else null
                    FolderGlassCard(
                        folderName = folder.name,
                        subtitle = "${folder.trackCount} Lossless ${if (folder.trackCount == 1) "File" else "Files"} • ${folder.codecSummary}",
                        isUsbOtg = matchingRoot?.isUsbOtg == true,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentFolderPath = folder.fullPath
                        },
                        onRescan = matchingRoot?.let { root ->
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                runCatching { Uri.parse(root.treeUri) }.getOrNull()?.let(viewModel::rescanRoot)
                            }
                        },
                        onRemove = matchingRoot?.let { root ->
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                runCatching { Uri.parse(root.treeUri) }.getOrNull()?.let(viewModel::removeScanRoot)
                            }
                        }
                    )
                }
            }

            // 3. Mounted SAF Roots not represented as top-level relative folders
            if (currentFolderPath.isEmpty() && state.scanRoots.isNotEmpty()) {
                val topLevelFolderNames = subFolders.mapTo(HashSet()) { it.name }
                val standaloneRoots = state.scanRoots.filter { it.displayName !in topLevelFolderNames }
                if (standaloneRoots.isNotEmpty()) {
                    item(key = "mounted_sources_label") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "MOUNTED STORAGE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp,
                                color = Color.White.copy(alpha = 0.50f)
                            )
                            Text(
                                text = "Rescan All",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FoldersEmerald,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.rescanAllRoots()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    items(
                        items = standaloneRoots,
                        key = { "root_${it.treeUri}" },
                        contentType = { "root_item" }
                    ) { root ->
                        MountedRootCard(
                            root = root,
                            codecSummary = allCodecSummary,
                            onRescan = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                runCatching { Uri.parse(root.treeUri) }.getOrNull()?.let(viewModel::rescanRoot)
                            },
                            onRemove = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                runCatching { Uri.parse(root.treeUri) }.getOrNull()?.let(viewModel::removeScanRoot)
                            }
                        )
                    }
                }
            }

            // 4. Direct Tracks inside the current folder
            if (tracksInFolder.isNotEmpty()) {
                item(key = "folder_tracks_header") {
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
                        Text(
                            text = "${tracksInFolder.size} tracks",
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.50f)
                        )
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
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.playTrack(track, customQueue = tracksInFolder)
                            onOpenNowPlaying()
                        },
                        onInspectSpectrum = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenSpectrogram(track)
                        }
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
                                text = "Add internal storage, microSD, or USB-C OTG folders containing FLAC, WAV, or AIFF masters.",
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
                                    text = "+ Add Folder",
                                    fontWeight = FontWeight.Bold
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
private fun FolderGlassCard(
    folderName: String,
    subtitle: String,
    isUsbOtg: Boolean = false,
    onClick: () -> Unit,
    onRescan: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(FoldersEmerald.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isUsbOtg) Icons.Rounded.Usb else Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = FoldersEmerald,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = folderName,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.60f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (onRescan != null || onRemove != null) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Folder Options",
                            tint = Color.White.copy(alpha = 0.55f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = Color(0xFF141D2A)
                    ) {
                        if (onRescan != null) {
                            DropdownMenuItem(
                                text = { Text("Rescan Folder", color = Color.White) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        tint = FoldersEmerald
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onRescan()
                                }
                            )
                        }
                        if (onRemove != null) {
                            DropdownMenuItem(
                                text = { Text("Remove Folder", color = Color(0xFFFF4D6D)) },
                                onClick = {
                                    menuExpanded = false
                                    onRemove()
                                }
                            )
                        }
                    }
                }
            }

            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.50f),
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun MountedRootCard(
    root: ScanRootEntity,
    codecSummary: String,
    onRescan: () -> Unit,
    onRemove: () -> Unit
) {
    val labelSuffix = if (root.isUsbOtg) "USB OTG · $codecSummary" else codecSummary
    FolderGlassCard(
        folderName = root.displayName,
        subtitle = "${root.trackCount} Lossless ${if (root.trackCount == 1) "File" else "Files"} • $labelSuffix",
        isUsbOtg = root.isUsbOtg,
        onClick = onRescan,
        onRescan = onRescan,
        onRemove = onRemove
    )
}
