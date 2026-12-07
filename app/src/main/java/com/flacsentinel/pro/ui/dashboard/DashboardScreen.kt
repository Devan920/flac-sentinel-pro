package com.flacsentinel.pro.ui.dashboard

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.ExportFormat
import com.flacsentinel.pro.core.model.LibrarySummary
import com.flacsentinel.pro.core.model.ScanProgress
import com.flacsentinel.pro.core.model.TrackFilter
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.data.local.ScanRootEntity
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.LiquidGlassPill
import com.flacsentinel.pro.ui.components.StatusCounterTile
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.components.TrackArtworkThumbnail
import com.flacsentinel.pro.ui.components.TrackAuditDetailsDialog
import com.flacsentinel.pro.ui.components.formatBytes
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.components.shareExportedFile
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import com.flacsentinel.pro.ui.theme.accentColor
import com.flacsentinel.pro.ui.theme.shortLabel
import java.util.Locale

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    currentPlayingTrackId: Long?,
    stagedTrackAId: Long?,
    stagedTrackBId: Long?,
    bottomInsetPadding: androidx.compose.ui.unit.Dp,
    onInspectSpectrogram: (TrackUiModel) -> Unit,
    onSetTrackA: (TrackUiModel) -> Unit,
    onSetTrackB: (TrackUiModel) -> Unit,
    onOpenAbCompare: () -> Unit,
    onOpenCueForensics: () -> Unit,
    onOpenRemoteLibrary: () -> Unit,
    onOpenBatchTagger: (List<TrackUiModel>) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showExportMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showRootsDialog by remember { mutableStateOf(false) }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            takePersistableTreePermission(context, uri)
            viewModel.addScanRoot(uri)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is DashboardEvent.ShowMessage -> onShowMessage(event.message)
                is DashboardEvent.ShareReportFile -> {
                    shareExportedFile(context, event.file, event.format)
                        .onFailure { err ->
                            onShowMessage("Unable to open Share Sheet: ${err.message ?: "Error"}")
                        }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        DashboardTopToolbar(
            state = state,
            showExportMenu = showExportMenu,
            onToggleExportMenu = { showExportMenu = it },
            onAddFolder = {
                runCatching { safFolderLauncher.launch(null) }
                    .onFailure { onShowMessage("Folder picker unavailable on this device") }
            },
            onRescanAll = { viewModel.rescanAllRoots() },
            onOpenRootsDialog = { showRootsDialog = true },
            onOpenCueForensics = onOpenCueForensics,
            onOpenRemoteLibrary = onOpenRemoteLibrary,
            onExportFormat = { format ->
                showExportMenu = false
                viewModel.exportReport(format)
            },
            onRetryEnrichmentQueue = { viewModel.processOfflineEnrichmentQueue() }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 6.dp,
                bottom = bottomInsetPadding + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "telemetry_summary") {
                TelemetrySummaryBar(
                    summary = state.summary,
                    selectedFilter = state.selectedFilter,
                    onStatusCounterClick = viewModel::onStatusCounterClick
                )
            }

            item(key = "scan_banner") {
                AnimatedVisibility(
                    visible = state.scanProgress.isScanning,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    ActiveScanBanner(progress = state.scanProgress)
                }
            }

            item(key = "ab_staged_banner") {
                AnimatedVisibility(
                    visible = stagedTrackAId != null || stagedTrackBId != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    AbQuickBar(
                        hasA = stagedTrackAId != null,
                        hasB = stagedTrackBId != null,
                        onOpenAbCompare = onOpenAbCompare
                    )
                }
            }

            item(key = "search_and_filters") {
                SearchFilterSortPanel(
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    selectedFilter = state.selectedFilter,
                    onFilterSelect = viewModel::onFilterSelect,
                    sortOption = state.sortOption,
                    sortAscending = state.sortAscending,
                    showSortMenu = showSortMenu,
                    onToggleSortMenu = { showSortMenu = it },
                    onSortSelect = viewModel::onSortSelect,
                    isMultiSelectMode = state.isMultiSelectMode,
                    onToggleMultiSelect = {
                        if (state.isMultiSelectMode) viewModel.clearSelection()
                        else viewModel.enterMultiSelect()
                    }
                )
            }

            item(key = "multi_select_bar") {
                AnimatedVisibility(
                    visible = state.isMultiSelectMode,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    MultiSelectActionBar(
                        selectedCount = state.selectedTrackIds.size,
                        pendingQueueCount = state.pendingQueueCount,
                        isProcessing = state.isProcessingEnrichment,
                        onSelectAll = viewModel::selectAllVisible,
                        onClear = viewModel::clearSelection,
                        onBatchTag = {
                            val selected = state.tracks.filter { it.id in state.selectedTrackIds }
                            if (selected.isNotEmpty()) {
                                onOpenBatchTagger(selected)
                            }
                        },
                        onFingerprintSelected = viewModel::fingerprintSelectedTracks,
                        onRetryOfflineQueue = viewModel::processOfflineEnrichmentQueue
                    )
                }
            }

            if (state.tracks.isEmpty()) {
                item(key = "empty_state") {
                    DashboardEmptyState(
                        hasRoots = state.scanRoots.isNotEmpty(),
                        isScanning = state.scanProgress.isScanning,
                        hasFilterOrQuery = state.searchQuery.isNotBlank() || state.selectedFilter != TrackFilter.ALL,
                        onAddFolder = {
                runCatching { safFolderLauncher.launch(null) }
                    .onFailure { onShowMessage("Folder picker unavailable on this device") }
            },
                        onResetFilters = {
                            viewModel.onSearchQueryChange("")
                            viewModel.onFilterSelect(TrackFilter.ALL)
                        }
                    )
                }
            } else {
                items(
                    items = state.tracks,
                    key = { it.documentUri },
                    contentType = { "track_item" }
                ) { track ->
                    TrackAuditCard(
                        track = track,
                        isPlaying = track.id == currentPlayingTrackId,
                        isMultiSelectMode = state.isMultiSelectMode,
                        isSelected = track.id in state.selectedTrackIds,
                        isTrackA = track.id == stagedTrackAId,
                        isTrackB = track.id == stagedTrackBId,
                        onCardClick = {
                            if (state.isMultiSelectMode) {
                                viewModel.toggleTrackSelection(track.id)
                            } else {
                                viewModel.playTrack(track)
                            }
                        },
                        onCardLongClick = {
                            if (!state.isMultiSelectMode) {
                                viewModel.enterMultiSelect(track.id)
                            } else {
                                viewModel.toggleTrackSelection(track.id)
                            }
                        },
                        onPlay = { viewModel.playTrack(track) },
                        onInspectSpectrogram = { onInspectSpectrogram(track) },
                        onSetA = { onSetTrackA(track) },
                        onSetB = { onSetTrackB(track) },
                        onFingerprintAndTag = {
                            viewModel.fingerprintTrack(track.id)
                            onOpenBatchTagger(listOf(track))
                        }
                    )
                }
            }
        }
    }

    if (showRootsDialog) {
        ScanRootsDialog(
            roots = state.scanRoots,
            onDismiss = { showRootsDialog = false },
            onAddFolder = {
                showRootsDialog = false
                runCatching { safFolderLauncher.launch(null) }
                    .onFailure { onShowMessage("Folder picker unavailable on this device") }
            },
            onRescanRoot = { uriStr ->
                runCatching { Uri.parse(uriStr) }.getOrNull()?.let(viewModel::rescanRoot)
            },
            onRemoveRoot = { uriStr ->
                runCatching { Uri.parse(uriStr) }.getOrNull()?.let(viewModel::removeScanRoot)
            }
        )
    }
}

@Composable
private fun DashboardTopToolbar(
    state: DashboardUiState,
    showExportMenu: Boolean,
    onToggleExportMenu: (Boolean) -> Unit,
    onAddFolder: () -> Unit,
    onRescanAll: () -> Unit,
    onOpenRootsDialog: () -> Unit,
    onOpenCueForensics: () -> Unit,
    onOpenRemoteLibrary: () -> Unit,
    onExportFormat: (ExportFormat) -> Unit,
    onRetryEnrichmentQueue: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "FLAC SENTINEL",
                    style = MaterialTheme.typography.titleLarge,
                    color = SentinelColors.TextPrimary,
                    maxLines = 1
                )
                TelemetryBadge(
                    label = "PRO",
                    accentColor = SentinelColors.VerifiedCyan
                )
            }
            Text(
                text = if (state.scanRoots.isEmpty()) {
                    "No storage roots mounted"
                } else {
                    "${state.scanRoots.size} library root${if (state.scanRoots.size == 1) "" else "s"} mounted"
                },
                style = SentinelTheme.telemetry.micro,
                color = SentinelColors.TextTertiary,
                modifier = Modifier.clickable(onClick = onOpenRootsDialog)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (state.pendingQueueCount > 0) {
                IconButton(onClick = onRetryEnrichmentQueue) {
                    BadgedBox(
                        badge = {
                            Badge(
                                containerColor = SentinelColors.WarningAmber,
                                contentColor = SentinelColors.OledBlack
                            ) {
                                Text(state.pendingQueueCount.toString())
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = "Retry offline AcoustID queue",
                            tint = SentinelColors.WarningAmber
                        )
                    }
                }
            }

            IconButton(onClick = onAddFolder) {
                Icon(
                    imageVector = Icons.Rounded.CreateNewFolder,
                    contentDescription = "Add SAF Folder / USB OTG",
                    tint = SentinelColors.VerifiedCyan
                )
            }

            IconButton(onClick = onRescanAll) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Rescan All",
                    tint = SentinelColors.TextPrimary
                )
            }

            IconButton(onClick = onOpenCueForensics) {
                BadgedBox(
                    badge = {
                        if (state.cueIssueCount > 0) {
                            Badge(
                                containerColor = SentinelColors.AlertCrimson,
                                contentColor = SentinelColors.OledBlack
                            ) {
                                Text(state.cueIssueCount.toString())
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Album,
                        contentDescription = "CUE Forensics",
                        tint = if (state.cueIssueCount > 0) SentinelColors.WarningAmber else SentinelColors.TextPrimary
                    )
                }
            }

            IconButton(onClick = onOpenRemoteLibrary) {
                Icon(
                    imageVector = Icons.Rounded.Cloud,
                    contentDescription = "Tailscale / Plex Remote Library",
                    tint = SentinelColors.TextPrimary
                )
            }

            Box {
                IconButton(onClick = { onToggleExportMenu(true) }) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Export Audit Report",
                        tint = SentinelColors.TextPrimary
                    )
                }
                DropdownMenu(
                    expanded = showExportMenu,
                    onDismissRequest = { onToggleExportMenu(false) },
                    containerColor = SentinelColors.ObsidianElevated
                ) {
                    DropdownMenuItem(
                        text = { Text("Export JSON Audit Report", color = SentinelColors.TextPrimary) },
                        onClick = { onExportFormat(ExportFormat.JSON) }
                    )
                    DropdownMenuItem(
                        text = { Text("Export CSV Spreadsheet", color = SentinelColors.TextPrimary) },
                        onClick = { onExportFormat(ExportFormat.CSV) }
                    )
                    DropdownMenuItem(
                        text = { Text("Export HTML Forensic Report", color = SentinelColors.TextPrimary) },
                        onClick = { onExportFormat(ExportFormat.HTML) }
                    )
                    HorizontalDivider(color = SentinelColors.GlassBorderSubtle)
                    DropdownMenuItem(
                        text = { Text("Manage Storage Roots (${state.scanRoots.size})", color = SentinelColors.TextSecondary) },
                        onClick = {
                            onToggleExportMenu(false)
                            onOpenRootsDialog()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetrySummaryBar(
    summary: LibrarySummary,
    selectedFilter: TrackFilter,
    onStatusCounterClick: (TrackFilter) -> Unit
) {
    LiquidGlassCard(
        contentPadding = PaddingValues(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TelemetryKpi(
                    label = "TRACKS AUDITED",
                    value = summary.totalTracks.toString(),
                    accent = SentinelColors.TextPrimary
                )
                TelemetryKpi(
                    label = "LIBRARY SIZE",
                    value = formatBytes(summary.totalSizeBytes),
                    accent = SentinelColors.VerifiedCyan
                )
                TelemetryKpi(
                    label = "AVG DYNAMIC RANGE",
                    value = if (summary.averageDr > 0f) {
                        String.format(Locale.US, "DR%.1f", summary.averageDr)
                    } else {
                        "DR--"
                    },
                    accent = when {
                        summary.averageDr >= 11f -> SentinelColors.BitPerfectEmerald
                        summary.averageDr >= 8f -> SentinelColors.VerifiedCyan
                        summary.averageDr > 0f -> SentinelColors.WarningAmber
                        else -> SentinelColors.TextTertiary
                    }
                )
            }

            HairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusCounterTile(
                    label = "Verified",
                    count = summary.verifiedLosslessCount,
                    accentColor = SentinelColors.VerifiedCyan,
                    selected = selectedFilter == TrackFilter.VERIFIED_LOSSLESS,
                    onClick = { onStatusCounterClick(TrackFilter.VERIFIED_LOSSLESS) },
                    modifier = Modifier.weight(1f)
                )
                StatusCounterTile(
                    label = "Fake/Lossy",
                    count = summary.fakeOrTranscodeCount,
                    accentColor = SentinelColors.AlertCrimson,
                    selected = selectedFilter == TrackFilter.FAKE_OR_TRANSCODE,
                    onClick = { onStatusCounterClick(TrackFilter.FAKE_OR_TRANSCODE) },
                    modifier = Modifier.weight(1f)
                )
                StatusCounterTile(
                    label = "Corrupt/CUE",
                    count = summary.corruptOrCueCount,
                    accentColor = SentinelColors.AlertCrimson,
                    selected = selectedFilter == TrackFilter.CORRUPT_OR_CUE,
                    onClick = { onStatusCounterClick(TrackFilter.CORRUPT_OR_CUE) },
                    modifier = Modifier.weight(1f)
                )
                StatusCounterTile(
                    label = "Untagged",
                    count = summary.untaggedCount,
                    accentColor = SentinelColors.WarningAmber,
                    selected = selectedFilter == TrackFilter.UNTAGGED,
                    onClick = { onStatusCounterClick(TrackFilter.UNTAGGED) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TelemetryKpi(
    label: String,
    value: String,
    accent: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = SentinelColors.TextTertiary
        )
        Text(
            text = value,
            style = SentinelTheme.telemetry.displayMetric,
            color = accent
        )
    }
}

@Composable
private fun ActiveScanBanner(progress: ScanProgress) {
    val total = progress.totalDiscovered.coerceAtLeast(1)
    val fraction = (progress.scannedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)

    LiquidGlassCard(
        borderColor = SentinelColors.VerifiedCyan.copy(alpha = 0.45f),
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(SentinelColors.VerifiedCyan)
                    )
                    Text(
                        text = "FORENSIC SCANNING (${progress.scannedCount}/${progress.totalDiscovered})",
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.VerifiedCyan
                    )
                }
                Text(
                    text = "${(fraction * 100f).toInt()}%",
                    style = SentinelTheme.telemetry.metric,
                    color = SentinelColors.TextPrimary
                )
            }

            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = SentinelColors.VerifiedCyan,
                trackColor = SentinelColors.GlassBorderSubtle
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = progress.currentFileName.ifBlank { "Discovering files..." },
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Cached: ${progress.skippedCachedCount} · Err: ${progress.failedCount}",
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextTertiary
                )
            }

            if (!progress.throttledReason.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(SentinelColors.WarningAmber.copy(alpha = 0.14f))
                        .border(1.dp, SentinelColors.WarningAmber.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Thermostat,
                        contentDescription = null,
                        tint = SentinelColors.WarningAmber,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Throttled: ${progress.throttledReason}",
                        style = SentinelTheme.telemetry.micro,
                        color = SentinelColors.WarningAmber
                    )
                }
            }
        }
    }
}

@Composable
private fun AbQuickBar(
    hasA: Boolean,
    hasB: Boolean,
    onOpenAbCompare: () -> Unit
) {
    LiquidGlassCard(
        borderColor = SentinelColors.BitPerfectEmerald.copy(alpha = 0.45f),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.CompareArrows,
                    contentDescription = null,
                    tint = SentinelColors.BitPerfectEmerald,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (hasA && hasB) {
                        "A/B Pair Ready for Visual & LUFS Compare"
                    } else {
                        "A/B Slot ${if (hasA) "A" else "B"} Staged — Pick ${if (hasA) "Track B" else "Track A"}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = SentinelColors.TextPrimary
                )
            }
            if (hasA && hasB) {
                LiquidGlassPill(
                    text = "COMPARE",
                    accentColor = SentinelColors.BitPerfectEmerald,
                    selected = true,
                    onClick = onOpenAbCompare
                )
            }
        }
    }
}

@Composable
private fun SearchFilterSortPanel(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedFilter: TrackFilter,
    onFilterSelect: (TrackFilter) -> Unit,
    sortOption: TrackSortOption,
    sortAscending: Boolean,
    showSortMenu: Boolean,
    onToggleSortMenu: (Boolean) -> Unit,
    onSortSelect: (TrackSortOption) -> Unit,
    isMultiSelectMode: Boolean,
    onToggleMultiSelect: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiquidGlassCard(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = SentinelColors.TextTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "FTS5 search title, artist, album, catalog...",
                                style = MaterialTheme.typography.bodySmall,
                                color = SentinelColors.TextTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = SentinelColors.TextPrimary
                            ),
                            cursorBrush = SolidColor(SentinelColors.VerifiedCyan),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = SentinelColors.TextSecondary,
                            modifier = Modifier
                                .size(17.dp)
                                .clickable { onSearchQueryChange("") }
                        )
                    }
                }
            }

            Box {
                LiquidGlassPill(
                    text = sortOption.label,
                    icon = if (sortAscending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                    accentColor = SentinelColors.VerifiedCyan,
                    selected = true,
                    onClick = { onToggleSortMenu(true) }
                )
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { onToggleSortMenu(false) },
                    containerColor = SentinelColors.ObsidianElevated
                ) {
                    TrackSortOption.entries.forEach { option ->
                        val isCurrent = option == sortOption
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (isCurrent) {
                                        "${option.label} (${if (sortAscending) "Asc" else "Desc"})"
                                    } else {
                                        option.label
                                    },
                                    color = if (isCurrent) SentinelColors.VerifiedCyan else SentinelColors.TextPrimary
                                )
                            },
                            onClick = {
                                onToggleSortMenu(false)
                                onSortSelect(option)
                            }
                        )
                    }
                }
            }

            LiquidGlassPill(
                text = if (isMultiSelectMode) "Done" else "Select",
                icon = Icons.Rounded.Checklist,
                accentColor = SentinelColors.VerifiedCyan,
                selected = isMultiSelectMode,
                onClick = onToggleMultiSelect
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            items(TrackFilter.entries) { filter ->
                val isSelected = filter == selectedFilter
                val accent = when (filter) {
                    TrackFilter.ALL -> SentinelColors.TextPrimary
                    TrackFilter.VERIFIED_LOSSLESS -> SentinelColors.VerifiedCyan
                    TrackFilter.FAKE_OR_TRANSCODE,
                    TrackFilter.CORRUPT_OR_CUE -> SentinelColors.AlertCrimson
                    TrackFilter.UNTAGGED -> SentinelColors.WarningAmber
                    TrackFilter.HI_RES_24_BIT,
                    TrackFilter.HI_RES_24_192,
                    TrackFilter.HI_RES_24_96 -> SentinelColors.BitPerfectEmerald
                    TrackFilter.CD_16_44 -> SentinelColors.VerifiedCyan
                }
                LiquidGlassPill(
                    text = filter.chipLabel(),
                    accentColor = accent,
                    selected = isSelected,
                    onClick = { onFilterSelect(filter) }
                )
            }
        }
    }
}

private fun TrackFilter.chipLabel(): String = when (this) {
    TrackFilter.ALL -> "ALL"
    TrackFilter.VERIFIED_LOSSLESS -> "VERIFIED LOSSLESS"
    TrackFilter.FAKE_OR_TRANSCODE -> "FAKE / TRANSCODE"
    TrackFilter.CORRUPT_OR_CUE -> "CORRUPT / CUE"
    TrackFilter.UNTAGGED -> "UNTAGGED"
    TrackFilter.HI_RES_24_BIT -> "24-BIT HI-RES"
    TrackFilter.HI_RES_24_192 -> "24/192"
    TrackFilter.HI_RES_24_96 -> "24/96"
    TrackFilter.CD_16_44 -> "16/44.1"
}

@Composable
private fun MultiSelectActionBar(
    selectedCount: Int,
    pendingQueueCount: Int,
    isProcessing: Boolean,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onBatchTag: () -> Unit,
    onFingerprintSelected: () -> Unit,
    onRetryOfflineQueue: () -> Unit
) {
    LiquidGlassCard(
        borderColor = SentinelColors.VerifiedCyan.copy(alpha = 0.5f),
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "$selectedCount SELECTED",
                    style = SentinelTheme.telemetry.badge,
                    color = SentinelColors.VerifiedCyan
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidGlassPill(
                        text = "Select All",
                        icon = Icons.Rounded.SelectAll,
                        onClick = onSelectAll
                    )
                    LiquidGlassPill(
                        text = "Clear",
                        icon = Icons.Rounded.Close,
                        onClick = onClear
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LiquidGlassPill(
                    text = "Batch Tag & Rename",
                    icon = Icons.Rounded.Tag,
                    accentColor = SentinelColors.VerifiedCyan,
                    selected = selectedCount > 0,
                    onClick = onBatchTag
                )
                LiquidGlassPill(
                    text = if (isProcessing) "Fingerprinting..." else "AcoustID Fingerprint",
                    icon = Icons.Rounded.Fingerprint,
                    accentColor = SentinelColors.BitPerfectEmerald,
                    selected = selectedCount > 0,
                    onClick = onFingerprintSelected
                )
                if (pendingQueueCount > 0) {
                    LiquidGlassPill(
                        text = "Retry Offline Queue ($pendingQueueCount)",
                        icon = Icons.Rounded.Sync,
                        accentColor = SentinelColors.WarningAmber,
                        selected = true,
                        onClick = onRetryOfflineQueue
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackAuditCard(
    track: TrackUiModel,
    isPlaying: Boolean,
    isMultiSelectMode: Boolean,
    isSelected: Boolean,
    isTrackA: Boolean,
    isTrackB: Boolean,
    onCardClick: () -> Unit,
    onCardLongClick: () -> Unit,
    onPlay: () -> Unit,
    onInspectSpectrogram: () -> Unit,
    onSetA: () -> Unit,
    onSetB: () -> Unit,
    onFingerprintAndTag: () -> Unit
) {
    val verdictColor = track.verdict.accentColor()
    var showAuditDialog by remember { mutableStateOf(false) }

    LiquidGlassCard(
        selected = isPlaying || isSelected,
        accentColor = if (isSelected) SentinelColors.VerifiedCyan else verdictColor,
        contentPadding = PaddingValues(12.dp),
        onClick = onCardClick,
        onLongClick = onCardLongClick
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                if (isMultiSelectMode) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                        contentDescription = null,
                        tint = if (isSelected) SentinelColors.VerifiedCyan else SentinelColors.TextTertiary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                TrackArtworkThumbnail(
                    coverArtUri = track.coverArtUri,
                    contentDescription = track.album,
                    size = 56.dp,
                    cornerRadius = 12.dp
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (track.trackNumber > 0) {
                            Text(
                                text = String.format(Locale.US, "%02d", track.trackNumber),
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.TextTertiary
                            )
                        }
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isPlaying) SentinelColors.VerifiedCyan else SentinelColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = formatDurationMs(track.durationMs),
                            style = SentinelTheme.telemetry.micro,
                            color = SentinelColors.TextSecondary
                        )
                    }

                    Text(
                        text = "${track.artist} · ${track.album}",
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (track.codec.isNotBlank()) {
                            TelemetryBadge(
                                label = track.codec,
                                accentColor = if (track.codec == "AAC") SentinelColors.WarningAmber else SentinelColors.VerifiedCyan
                            )
                        }
                        TelemetryBadge(
                            label = formatShortSpec(track.bitDepth, track.sampleRate),
                            accentColor = if (track.sampleRate > 48000 || track.bitDepth > 16) {
                                SentinelColors.BitPerfectEmerald
                            } else {
                                SentinelColors.TextSecondary
                            }
                        )
                        if (track.rollOffHz > 0f) {
                            TelemetryBadge(
                                label = String.format(Locale.US, "%.1f kHz", track.rollOffHz / 1000f),
                                accentColor = verdictColor
                            )
                        }
                        if (track.drScore > 0) {
                            TelemetryBadge(
                                label = "DR${track.drScore}",
                                accentColor = when {
                                    track.drScore >= 11 -> SentinelColors.BitPerfectEmerald
                                    track.drScore >= 8 -> SentinelColors.VerifiedCyan
                                    else -> SentinelColors.WarningAmber
                                }
                            )
                        }
                        TelemetryBadge(
                            label = track.verdict.shortLabel(),
                            accentColor = verdictColor
                        )
                        if (track.bitrateKbps > 0) {
                            TelemetryBadge(
                                label = "${track.bitrateKbps}k",
                                accentColor = SentinelColors.TextTertiary
                            )
                        }
                        if (track.isCueVirtualTrack) {
                            TelemetryBadge(
                                label = "CUE",
                                accentColor = SentinelColors.VerifiedCyan
                            )
                        }
                        if (track.verdict == AuditVerdict.VERIFIED_LOSSLESS && track.md5Match) {
                            TelemetryBadge(
                                label = "MD5 OK",
                                accentColor = SentinelColors.BitPerfectEmerald
                            )
                        }
                    }
                }
            }

            HairlineDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackQuickActionChip(
                    label = if (isPlaying) "Playing" else "Play",
                    icon = Icons.Rounded.PlayArrow,
                    accent = if (isPlaying) SentinelColors.BitPerfectEmerald else SentinelColors.TextPrimary,
                    selected = isPlaying,
                    onClick = onPlay
                )
                TrackQuickActionChip(
                    label = "Spectrogram",
                    icon = Icons.Rounded.GraphicEq,
                    accent = SentinelColors.VerifiedCyan,
                    selected = false,
                    onClick = onInspectSpectrogram
                )
                TrackQuickActionChip(
                    label = if (isTrackA) "Slot A ✓" else "Set A",
                    icon = null,
                    accent = SentinelColors.VerifiedCyan,
                    selected = isTrackA,
                    onClick = onSetA
                )
                TrackQuickActionChip(
                    label = if (isTrackB) "Slot B ✓" else "Set B",
                    icon = null,
                    accent = SentinelColors.BitPerfectEmerald,
                    selected = isTrackB,
                    onClick = onSetB
                )
                TrackQuickActionChip(
                    label = "Tag / ID",
                    icon = Icons.Rounded.Fingerprint,
                    accent = SentinelColors.WarningAmber,
                    selected = false,
                    onClick = onFingerprintAndTag
                )
                TrackQuickActionChip(
                    label = "Telemetry",
                    icon = null,
                    accent = verdictColor,
                    selected = false,
                    onClick = { showAuditDialog = true }
                )
            }
        }
    }

    if (showAuditDialog) {
        TrackAuditDetailsDialog(
            track = track,
            onInspectSpectrogram = onInspectSpectrogram,
            onDismiss = { showAuditDialog = false }
        )
    }
}

@Composable
private fun TrackQuickActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.18f) else SentinelColors.ObsidianElevated.copy(alpha = 0.7f))
            .border(
                width = 1.dp,
                color = if (selected) accent.copy(alpha = 0.6f) else SentinelColors.GlassBorderSubtle,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) accent else SentinelColors.TextSecondary,
                modifier = Modifier.size(13.dp)
            )
        }
        Text(
            text = label,
            style = SentinelTheme.telemetry.micro,
            fontWeight = FontWeight.Medium,
            color = if (selected) accent else SentinelColors.TextSecondary
        )
    }
}

@Composable
private fun DashboardEmptyState(
    hasRoots: Boolean,
    isScanning: Boolean,
    hasFilterOrQuery: Boolean,
    onAddFolder: () -> Unit,
    onResetFilters: () -> Unit
) {
    LiquidGlassCard(
        contentPadding = PaddingValues(24.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(SentinelColors.VerifiedCyan.copy(alpha = 0.12f))
                    .border(1.dp, SentinelColors.VerifiedCyan.copy(alpha = 0.35f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (hasFilterOrQuery) Icons.Rounded.Search else Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = SentinelColors.VerifiedCyan,
                    modifier = Modifier.size(26.dp)
                )
            }

            Text(
                text = when {
                    isScanning -> "Scanning Lossless Library..."
                    hasFilterOrQuery -> "No tracks match current filter"
                    hasRoots -> "No FLAC tracks found in mounted folders"
                    else -> "Mount a Lossless Library"
                },
                style = MaterialTheme.typography.titleMedium,
                color = SentinelColors.TextPrimary
            )

            Text(
                text = when {
                    hasFilterOrQuery -> "Clear your search query or select ALL to view every audited file."
                    else -> "Grant SAF folder access to internal storage, microSD, or USB OTG SSDs to run native libFLAC MD5, spectral cutoff, and DR telemetry."
                },
                style = MaterialTheme.typography.bodySmall,
                color = SentinelColors.TextSecondary
            )

            if (hasFilterOrQuery) {
                OutlinedButton(
                    onClick = onResetFilters,
                    border = BorderStroke(1.dp, SentinelColors.VerifiedCyan.copy(alpha = 0.6f))
                ) {
                    Text("Reset Search & Filters", color = SentinelColors.VerifiedCyan)
                }
            } else {
                Button(
                    onClick = onAddFolder,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SentinelColors.VerifiedCyan,
                        contentColor = SentinelColors.OledBlack
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CreateNewFolder,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Select SAF Folder / USB SSD", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ScanRootsDialog(
    roots: List<ScanRootEntity>,
    onDismiss: () -> Unit,
    onAddFolder: () -> Unit,
    onRescanRoot: (String) -> Unit,
    onRemoveRoot: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SentinelColors.ObsidianElevated,
        titleContentColor = SentinelColors.TextPrimary,
        textContentColor = SentinelColors.TextSecondary,
        title = {
            Text("Mounted Storage Roots", style = MaterialTheme.typography.titleLarge)
        },
        text = {
            if (roots.isEmpty()) {
                Text("No folders mounted yet. Add an internal folder or USB OTG SSD via SAF.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    roots.forEach { root ->
                        LiquidGlassCard(contentPadding = PaddingValues(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (root.isUsbOtg) Icons.Rounded.Usb else Icons.Rounded.Storage,
                                    contentDescription = null,
                                    tint = if (root.isUsbOtg) SentinelColors.BitPerfectEmerald else SentinelColors.VerifiedCyan,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = root.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = SentinelColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${root.trackCount} tracks${if (root.isUsbOtg) " · USB OTG" else ""}",
                                        style = SentinelTheme.telemetry.micro,
                                        color = SentinelColors.TextTertiary
                                    )
                                }
                                IconButton(onClick = { onRescanRoot(root.treeUri) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Rescan",
                                        tint = SentinelColors.VerifiedCyan
                                    )
                                }
                                IconButton(onClick = { onRemoveRoot(root.treeUri) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Remove",
                                        tint = SentinelColors.AlertCrimson
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAddFolder) {
                Text("Add Folder", color = SentinelColors.VerifiedCyan)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = SentinelColors.TextSecondary)
            }
        }
    )
}
