package com.flacsentinel.pro.ui.tagger

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.TrackMetadata
import com.flacsentinel.pro.core.model.TrackUiModel
import com.flacsentinel.pro.domain.MetadataEnrichmentController
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.LiquidGlassPill
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchTaggerSheet(
    selectedTracks: List<TrackUiModel>,
    metadataEnrichmentController: MetadataEnrichmentController,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val pendingQueueCount by metadataEnrichmentController.pendingQueueCount.collectAsStateWithLifecycle(initialValue = 0)

    val first = selectedTracks.firstOrNull()
    val isSingle = selectedTracks.size == 1

    var applyTagOverrides by remember(selectedTracks) { mutableStateOf(true) }
    var title by remember(selectedTracks) { mutableStateOf(if (isSingle) first?.title.orEmpty() else "") }
    var artist by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.artist }) }
    var album by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.album }) }
    var albumArtist by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.albumArtist }) }
    var year by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.year }) }
    var genre by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.genre }) }
    var catalogNumber by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.catalogNumber }) }
    var label by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.label }) }
    var country by remember(selectedTracks) { mutableStateOf(commonOrEmpty(selectedTracks) { it.country }) }
    var renamePattern by remember { mutableStateOf("%tracknumber% - %title%") }

    var isBusy by remember { mutableStateOf(false) }

    val tfColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = SentinelColors.VerifiedCyan,
        unfocusedBorderColor = SentinelColors.GlassBorderHairline,
        focusedTextColor = SentinelColors.TextPrimary,
        unfocusedTextColor = SentinelColors.TextPrimary,
        focusedLabelColor = SentinelColors.VerifiedCyan,
        unfocusedLabelColor = SentinelColors.TextSecondary
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SentinelColors.ObsidianElevated,
        contentColor = SentinelColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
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
                        text = "TAGLIB EDITOR & ACOUSTID",
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.VerifiedCyan
                    )
                    Text(
                        text = "${selectedTracks.size} Track${if (selectedTracks.size == 1) "" else "s"} Selected",
                        style = MaterialTheme.typography.titleLarge,
                        color = SentinelColors.TextPrimary
                    )
                }
                if (pendingQueueCount > 0) {
                    TelemetryBadge(
                        label = "QUEUE: $pendingQueueCount",
                        accentColor = SentinelColors.WarningAmber
                    )
                }
            }

            // AcoustID / MusicBrainz Enrichment Card
            LiquidGlassCard(
                borderColor = SentinelColors.BitPerfectEmerald.copy(alpha = 0.4f),
                contentPadding = PaddingValues(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "AcoustID / MusicBrainz Chromaprint",
                        style = MaterialTheme.typography.titleSmall,
                        color = SentinelColors.TextPrimary
                    )
                    Text(
                        text = "Compute native Chromaprint acoustic fingerprints, queue offline lookups, or process pending releases.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SentinelColors.TextSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    isBusy = true
                                    var ok = 0
                                    for (t in selectedTracks) {
                                        if (metadataEnrichmentController.fingerprintAndEnqueueTrack(t.id).isSuccess) {
                                            ok++
                                        }
                                    }
                                    val syncResult = metadataEnrichmentController.processOfflineEnrichmentQueue()
                                    val synced = syncResult.getOrNull() ?: 0
                                    onShowMessage("Fingerprinted $ok tracks · Enriched $synced via MusicBrainz")
                                    isBusy = false
                                }
                            },
                            enabled = !isBusy && selectedTracks.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Fingerprint,
                                contentDescription = null,
                                tint = SentinelColors.BitPerfectEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Fingerprint & Enrich",
                                style = SentinelTheme.telemetry.badge,
                                color = SentinelColors.BitPerfectEmerald
                            )
                        }
                        if (pendingQueueCount > 0) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        isBusy = true
                                        metadataEnrichmentController.processOfflineEnrichmentQueue()
                                            .onSuccess { count ->
                                                onShowMessage("Synced $count queued MusicBrainz matches")
                                            }
                                            .onFailure { err ->
                                                onShowMessage("Offline sync failed: ${err.message}")
                                            }
                                        isBusy = false
                                    }
                                },
                                enabled = !isBusy
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Sync,
                                    contentDescription = null,
                                    tint = SentinelColors.WarningAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Sync ($pendingQueueCount)",
                                    style = SentinelTheme.telemetry.badge,
                                    color = SentinelColors.WarningAmber
                                )
                            }
                        }
                    }
                }
            }

            // Filename Normalizer Card
            LiquidGlassCard(contentPadding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Filename Normalization Pattern",
                        style = MaterialTheme.typography.titleSmall,
                        color = SentinelColors.TextPrimary
                    )
                    OutlinedTextField(
                        value = renamePattern,
                        onValueChange = { renamePattern = it },
                        label = { Text("Pattern") },
                        singleLine = true,
                        colors = tfColors,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "%tracknumber% - %title%",
                            "%discnumber%-%tracknumber% %title%",
                            "%artist% - %title%"
                        ).forEach { preset ->
                            LiquidGlassPill(
                                text = preset,
                                accentColor = SentinelColors.VerifiedCyan,
                                selected = renamePattern == preset,
                                onClick = { renamePattern = preset }
                            )
                        }
                    }
                }
            }

            // Tag Overrides Toggle & Form
            LiquidGlassCard(contentPadding = PaddingValues(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Write Vorbis / FLAC Tag Overrides",
                                style = MaterialTheme.typography.titleSmall,
                                color = SentinelColors.TextPrimary
                            )
                            Text(
                                text = "Blank fields remain unchanged on batch edits",
                                style = SentinelTheme.telemetry.micro,
                                color = SentinelColors.TextTertiary
                            )
                        }
                        Switch(
                            checked = applyTagOverrides,
                            onCheckedChange = { applyTagOverrides = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = SentinelColors.OledBlack,
                                checkedTrackColor = SentinelColors.VerifiedCyan
                            )
                        )
                    }

                    AnimatedVisibility(visible = applyTagOverrides) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isSingle) {
                                OutlinedTextField(
                                    value = title,
                                    onValueChange = { title = it },
                                    label = { Text("Title") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = artist,
                                    onValueChange = { artist = it },
                                    label = { Text("Artist") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = albumArtist,
                                    onValueChange = { albumArtist = it },
                                    label = { Text("Album Artist") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedTextField(
                                value = album,
                                onValueChange = { album = it },
                                label = { Text("Album") },
                                singleLine = true,
                                colors = tfColors,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = year,
                                    onValueChange = { year = it },
                                    label = { Text("Year") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = genre,
                                    onValueChange = { genre = it },
                                    label = { Text("Genre") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = catalogNumber,
                                    onValueChange = { catalogNumber = it },
                                    label = { Text("Catalog #") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = label,
                                    onValueChange = { label = it },
                                    label = { Text("Label") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = country,
                                    onValueChange = { country = it },
                                    label = { Text("Country") },
                                    singleLine = true,
                                    colors = tfColors,
                                    modifier = Modifier.weight(0.8f)
                                )
                            }
                        }
                    }
                }
            }

            HairlineDivider()

            Button(
                onClick = {
                    scope.launch {
                        isBusy = true
                        val override = if (applyTagOverrides) {
                            TrackMetadata(
                                title = if (isSingle) title.trim() else "",
                                artist = artist.trim(),
                                album = album.trim(),
                                albumArtist = albumArtist.trim(),
                                year = year.trim(),
                                genre = genre.trim(),
                                catalogNumber = catalogNumber.trim(),
                                label = label.trim(),
                                country = country.trim()
                            )
                        } else {
                            null
                        }
                        metadataEnrichmentController.applyBatchTagsAndNormalizeFilenames(
                            trackIds = selectedTracks.map { it.id },
                            metadataOverride = override,
                            renamePattern = renamePattern.ifBlank { "%tracknumber% - %title%" }
                        ).onSuccess { updatedCount ->
                            onShowMessage("Updated tags & normalized filenames for $updatedCount tracks")
                            onDismiss()
                        }.onFailure { err ->
                            onShowMessage("Batch tag update failed: ${err.message ?: "Error"}")
                        }
                        isBusy = false
                    }
                },
                enabled = !isBusy && selectedTracks.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SentinelColors.VerifiedCyan,
                    contentColor = SentinelColors.OledBlack
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = SentinelColors.OledBlack
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Tag,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (applyTagOverrides) "Apply Tags & Normalize Filenames" else "Normalize Filenames Only",
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

private inline fun commonOrEmpty(
    tracks: List<TrackUiModel>,
    selector: (TrackUiModel) -> String
): String {
    if (tracks.isEmpty()) return ""
    val firstVal = selector(tracks.first())
    return if (tracks.all { selector(it) == firstVal }) firstVal else ""
}
