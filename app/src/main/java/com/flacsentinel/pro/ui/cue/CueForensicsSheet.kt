package com.flacsentinel.pro.ui.cue

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.CueIssueType
import com.flacsentinel.pro.core.model.CueSheetValidation
import com.flacsentinel.pro.domain.CueWorkflowController
import com.flacsentinel.pro.domain.LibraryRepository
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.takePersistableTreePermission
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import com.flacsentinel.pro.ui.theme.accentColor
import com.flacsentinel.pro.ui.theme.displayLabel
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CueForensicsSheet(
    libraryRepository: LibraryRepository,
    cueWorkflowController: CueWorkflowController,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cueSheets by libraryRepository.observeCueSheets().collectAsStateWithLifecycle(initialValue = emptyList())

    var busyCueUri by remember { mutableStateOf<String?>(null) }
    var pendingSplitCueUri by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var expandedCueUris by remember { mutableStateOf<Set<String>>(emptySet()) }

    val splitOutputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { outputUri: Uri? ->
        val cueUri = pendingSplitCueUri
        pendingSplitCueUri = null
        if (outputUri != null && cueUri != null) {
            takePersistableTreePermission(context, outputUri)
            scope.launch {
                busyCueUri = cueUri
                cueWorkflowController.splitCueAlbumToTracks(cueUri, outputUri)
                    .onSuccess { count ->
                        val msg = "Losslessly split $count FLAC tracks into selected folder"
                        statusBanner = msg
                        onShowMessage(msg)
                    }
                    .onFailure { err ->
                        val msg = "Split failed: ${err.message ?: "Unknown error"}"
                        statusBanner = msg
                        onShowMessage(msg)
                    }
                busyCueUri = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SentinelColors.ObsidianElevated,
        contentColor = SentinelColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CUE SHEET FORENSICS",
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.VerifiedCyan
                    )
                    Text(
                        text = "${cueSheets.size} Discovered Cue Sheets",
                        style = MaterialTheme.typography.titleLarge,
                        color = SentinelColors.TextPrimary
                    )
                }
                val issues = cueSheets.count { it.issueType != CueIssueType.NONE }
                TelemetryBadge(
                    label = if (issues > 0) "$issues ISSUES" else "ALL VALID",
                    accentColor = if (issues > 0) SentinelColors.AlertCrimson else SentinelColors.BitPerfectEmerald
                )
            }

            if (!statusBanner.isNullOrBlank()) {
                LiquidGlassCard(
                    borderColor = SentinelColors.VerifiedCyan.copy(alpha = 0.5f),
                    contentPadding = PaddingValues(10.dp)
                ) {
                    Text(
                        text = statusBanner!!,
                        style = SentinelTheme.telemetry.micro,
                        color = SentinelColors.VerifiedCyan
                    )
                }
            }

            if (cueSheets.isEmpty()) {
                LiquidGlassCard(contentPadding = PaddingValues(20.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Album,
                            contentDescription = null,
                            tint = SentinelColors.TextTertiary,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No .cue sheets found in mounted roots",
                            style = MaterialTheme.typography.titleSmall,
                            color = SentinelColors.TextPrimary
                        )
                        Text(
                            text = "Single-image album rips with accompanying .cue sheets will appear here for encoding repair and lossless splitting.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelColors.TextSecondary
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(
                        items = cueSheets,
                        key = { it.cueUri },
                        contentType = { "cue_sheet_item" }
                    ) { cue ->
                        CueSheetCard(
                            cue = cue,
                            isBusy = busyCueUri == cue.cueUri,
                            isExpanded = cue.cueUri in expandedCueUris,
                            onToggleExpand = {
                                expandedCueUris = if (cue.cueUri in expandedCueUris) {
                                    expandedCueUris - cue.cueUri
                                } else {
                                    expandedCueUris + cue.cueUri
                                }
                            },
                            onAutoRepair = {
                                scope.launch {
                                    busyCueUri = cue.cueUri
                                    cueWorkflowController.autoRepairCueSheet(cue.cueUri)
                                        .onSuccess { repaired ->
                                            val msg = "Repaired ${repaired.cueFileName} (${repaired.issueType.displayLabel()})"
                                            statusBanner = msg
                                            onShowMessage(msg)
                                        }
                                        .onFailure { err ->
                                            val msg = "Auto-repair failed: ${err.message ?: "Error"}"
                                            statusBanner = msg
                                            onShowMessage(msg)
                                        }
                                    busyCueUri = null
                                }
                            },
                            onLosslessSplit = {
                                pendingSplitCueUri = cue.cueUri
                                runCatching { splitOutputLauncher.launch(null) }
                                    .onFailure {
                                        pendingSplitCueUri = null
                                        onShowMessage("Folder picker unavailable on this device")
                                    }
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CueSheetCard(
    cue: CueSheetValidation,
    isBusy: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onAutoRepair: () -> Unit,
    onLosslessSplit: () -> Unit
) {
    val accent = cue.issueType.accentColor()

    LiquidGlassCard(
        borderColor = accent.copy(alpha = 0.45f),
        contentPadding = PaddingValues(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cue.cueFileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = SentinelColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            if (cue.albumTitle.isNotBlank()) append(cue.albumTitle) else append(cue.declaredAudioFile)
                            if (cue.albumPerformer.isNotBlank()) append(" · ${cue.albumPerformer}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                TelemetryBadge(
                    label = cue.issueType.displayLabel(),
                    accentColor = accent
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TelemetryBadge(
                    label = cue.encodingDetected.ifBlank { "UNKNOWN ENC" },
                    accentColor = SentinelColors.VerifiedCyan
                )
                TelemetryBadge(
                    label = "${cue.tracks.size} TRACKS",
                    accentColor = SentinelColors.TextSecondary
                )
                if (cue.discId.isNotBlank()) {
                    TelemetryBadge(label = cue.discId, accentColor = SentinelColors.TextTertiary)
                }
            }

            if (cue.issueDescription.isNotBlank()) {
                Text(
                    text = cue.issueDescription,
                    style = SentinelTheme.telemetry.micro,
                    color = accent
                )
            } else {
                Text(
                    text = "Audio target: ${cue.declaredAudioFile}",
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Expandable Tracklist Preview
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(SentinelColors.ObsidianElevated)
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isExpanded) "Hide Track Indexes" else "Inspect ${cue.tracks.size} CUE Track Indexes",
                    style = SentinelTheme.telemetry.micro,
                    color = SentinelColors.TextSecondary
                )
                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = SentinelColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SentinelColors.OledBlack.copy(alpha = 0.7f))
                        .border(1.dp, SentinelColors.GlassBorderSubtle, RoundedCornerShape(10.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    cue.tracks.forEach { t ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d. %s", t.trackNumber, t.title),
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "IDX01 ${formatDurationMs(t.index01Ms)}",
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.VerifiedCyan
                            )
                        }
                    }
                }
            }

            HairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAutoRepair,
                    enabled = !isBusy && (cue.canAutoRepair || cue.issueType != CueIssueType.NONE),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = SentinelColors.WarningAmber
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            tint = SentinelColors.WarningAmber,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Auto-Repair",
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.WarningAmber,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = onLosslessSplit,
                    enabled = !isBusy && cue.resolvedAudioUri != null && cue.tracks.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SentinelColors.VerifiedCyan,
                        contentColor = SentinelColors.OledBlack
                    ),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCut,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Split Tracks",
                        style = SentinelTheme.telemetry.badge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
