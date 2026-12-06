package com.flacsentinel.pro.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flacsentinel.pro.core.model.RemoteServerConfig
import com.flacsentinel.pro.core.model.RemoteTrackItem
import com.flacsentinel.pro.domain.PlaybackCoordinator
import com.flacsentinel.pro.domain.RemoteLibraryController
import com.flacsentinel.pro.ui.components.HairlineDivider
import com.flacsentinel.pro.ui.components.LiquidGlassCard
import com.flacsentinel.pro.ui.components.LiquidGlassPill
import com.flacsentinel.pro.ui.components.TelemetryBadge
import com.flacsentinel.pro.ui.components.TrackArtworkThumbnail
import com.flacsentinel.pro.ui.components.formatBytes
import com.flacsentinel.pro.ui.components.formatDurationMs
import com.flacsentinel.pro.ui.components.formatShortSpec
import com.flacsentinel.pro.ui.theme.SentinelColors
import com.flacsentinel.pro.ui.theme.SentinelTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteLibrarySheet(
    remoteLibraryController: RemoteLibraryController,
    playbackCoordinator: PlaybackCoordinator,
    onShowMessage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val servers by remoteLibraryController.observeServers().collectAsStateWithLifecycle(initialValue = emptyList())

    var selectedServerId by remember { mutableStateOf<Long?>(null) }
    var remoteTracks by remember { mutableStateOf<List<RemoteTrackItem>>(emptyList()) }
    var isFetchingTracks by remember { mutableStateOf(false) }
    var auditingTrackId by remember { mutableStateOf<String?>(null) }
    var auditReportMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var showAddServerForm by remember { mutableStateOf(false) }

    var serverName by remember { mutableStateOf("Tailscale Plex") }
    var serverUrl by remember { mutableStateOf("http://100.64.0.1:32400") }
    var serverType by remember { mutableStateOf("PLEX") }
    var serverToken by remember { mutableStateOf("") }

    LaunchedEffect(servers) {
        if (selectedServerId == null && servers.isNotEmpty()) {
            val first = servers.first()
            selectedServerId = first.id
            isFetchingTracks = true
            remoteLibraryController.fetchRemoteTracks(first.id)
                .onSuccess { remoteTracks = it }
                .onFailure { onShowMessage("Remote fetch failed: ${it.message ?: "Offline"}") }
            isFetchingTracks = false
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
                        text = "TAILSCALE / PLEX REMOTE LIBRARY",
                        style = SentinelTheme.telemetry.badge,
                        color = SentinelColors.VerifiedCyan
                    )
                    Text(
                        text = "Bit-Perfect Remote Lossless Stream",
                        style = MaterialTheme.typography.titleLarge,
                        color = SentinelColors.TextPrimary
                    )
                }
                LiquidGlassPill(
                    text = if (showAddServerForm) "Cancel" else "Add Server",
                    icon = Icons.Rounded.Add,
                    accentColor = SentinelColors.VerifiedCyan,
                    selected = !showAddServerForm,
                    onClick = { showAddServerForm = !showAddServerForm }
                )
            }

            AnimatedVisibility(visible = showAddServerForm) {
                LiquidGlassCard(
                    borderColor = SentinelColors.VerifiedCyan.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tfColors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SentinelColors.VerifiedCyan,
                            unfocusedBorderColor = SentinelColors.GlassBorderHairline,
                            focusedTextColor = SentinelColors.TextPrimary,
                            unfocusedTextColor = SentinelColors.TextPrimary,
                            focusedLabelColor = SentinelColors.VerifiedCyan,
                            unfocusedLabelColor = SentinelColors.TextSecondary
                        )
                        OutlinedTextField(
                            value = serverName,
                            onValueChange = { serverName = it },
                            label = { Text("Server Label") },
                            singleLine = true,
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it },
                            label = { Text("Tailscale / Plex / HTTP Base URL") },
                            singleLine = true,
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf("PLEX", "NAVIDROME", "HTTP").forEach { type ->
                                LiquidGlassPill(
                                    text = type,
                                    accentColor = SentinelColors.VerifiedCyan,
                                    selected = serverType == type,
                                    onClick = { serverType = type }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = serverToken,
                            onValueChange = { serverToken = it },
                            label = { Text("X-Plex-Token / Bearer Auth Token") },
                            singleLine = true,
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                if (serverUrl.isBlank()) {
                                    onShowMessage("Enter a valid server URL")
                                    return@Button
                                }
                                scope.launch {
                                    val newId = remoteLibraryController.saveServer(
                                        RemoteServerConfig(
                                            name = serverName.ifBlank { "Remote Server" },
                                            baseUrl = serverUrl.trim(),
                                            serverType = serverType,
                                            authToken = serverToken.trim(),
                                            isEnabled = true
                                        )
                                    )
                                    selectedServerId = newId
                                    showAddServerForm = false
                                    isFetchingTracks = true
                                    remoteLibraryController.fetchRemoteTracks(newId)
                                        .onSuccess { remoteTracks = it }
                                        .onFailure { onShowMessage("Connected, fetch error: ${it.message}") }
                                    isFetchingTracks = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SentinelColors.VerifiedCyan,
                                contentColor = SentinelColors.OledBlack
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Save & Connect Server", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (servers.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    servers.forEach { srv ->
                        val active = srv.id == selectedServerId
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            LiquidGlassPill(
                                text = "${srv.name} (${srv.serverType})",
                                icon = Icons.Rounded.Dns,
                                accentColor = SentinelColors.VerifiedCyan,
                                selected = active,
                                onClick = {
                                    selectedServerId = srv.id
                                    scope.launch {
                                        isFetchingTracks = true
                                        remoteLibraryController.fetchRemoteTracks(srv.id)
                                            .onSuccess { remoteTracks = it }
                                            .onFailure { onShowMessage("Fetch failed: ${it.message}") }
                                        isFetchingTracks = false
                                    }
                                }
                            )
                            if (active) {
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            isFetchingTracks = true
                                            remoteLibraryController.fetchRemoteTracks(srv.id)
                                                .onSuccess { remoteTracks = it }
                                                .onFailure { onShowMessage("Refresh failed: ${it.message}") }
                                            isFetchingTracks = false
                                        }
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh Remote Tracks",
                                        tint = SentinelColors.VerifiedCyan,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            remoteLibraryController.deleteServer(srv.id)
                                            if (selectedServerId == srv.id) {
                                                selectedServerId = null
                                                remoteTracks = emptyList()
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete Server",
                                        tint = SentinelColors.AlertCrimson,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (isFetchingTracks) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = SentinelColors.VerifiedCyan)
                }
            } else if (remoteTracks.isEmpty()) {
                LiquidGlassCard(contentPadding = PaddingValues(18.dp)) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cloud,
                            contentDescription = null,
                            tint = SentinelColors.TextTertiary,
                            modifier = Modifier.size(30.dp)
                        )
                        Text(
                            text = if (servers.isEmpty()) "Add a Tailscale, Plex, or HTTP FLAC Endpoint" else "No lossless remote tracks returned",
                            style = MaterialTheme.typography.titleSmall,
                            color = SentinelColors.TextPrimary
                        )
                        Text(
                            text = "Audit remote STREAMINFO headers or stream straight into the bit-perfect native decoder.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SentinelColors.TextSecondary
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(remoteTracks, key = { it.id }) { track ->
                        val headerAudit = auditReportMap[track.id]
                        LiquidGlassCard(contentPadding = PaddingValues(11.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    TrackArtworkThumbnail(
                                        coverArtUri = track.coverUrl,
                                        contentDescription = track.album,
                                        size = 48.dp,
                                        cornerRadius = 10.dp
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = track.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = SentinelColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${track.artist} · ${track.album}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SentinelColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                            TelemetryBadge(
                                                label = formatShortSpec(track.bitDepth, track.sampleRate),
                                                accentColor = SentinelColors.VerifiedCyan
                                            )
                                            TelemetryBadge(
                                                label = formatDurationMs(track.durationMs),
                                                accentColor = SentinelColors.TextSecondary
                                            )
                                            TelemetryBadge(
                                                label = formatBytes(track.fileSizeBytes),
                                                accentColor = SentinelColors.TextTertiary
                                            )
                                        }
                                    }
                                }

                                if (!headerAudit.isNullOrBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(SentinelColors.OledBlack.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                            .border(1.dp, SentinelColors.VerifiedCyan.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                            .padding(8.dp)
                                    ) {
                                        Text(
                                            text = headerAudit,
                                            style = SentinelTheme.telemetry.micro,
                                            color = SentinelColors.VerifiedCyan
                                        )
                                    }
                                }

                                HairlineDivider()

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                auditingTrackId = track.id
                                                remoteLibraryController.auditRemoteTrackHeader(track)
                                                    .onSuccess { report ->
                                                        auditReportMap = auditReportMap + (track.id to report)
                                                    }
                                                    .onFailure { err ->
                                                        onShowMessage("Header audit failed: ${err.message}")
                                                    }
                                                auditingTrackId = null
                                            }
                                        },
                                        enabled = auditingTrackId != track.id,
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        if (auditingTrackId == track.id) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 2.dp,
                                                color = SentinelColors.VerifiedCyan
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.Assessment,
                                                contentDescription = null,
                                                tint = SentinelColors.VerifiedCyan,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = "Audit Header",
                                            style = SentinelTheme.telemetry.badge,
                                            color = SentinelColors.VerifiedCyan
                                        )
                                    }

                                    Button(
                                        onClick = {
                                            scope.launch {
                                                runCatching {
                                                    playbackCoordinator.playRemoteTrack(track)
                                                }.onSuccess {
                                                    onShowMessage("Streaming bit-perfect: ${track.title}")
                                                    onDismiss()
                                                }.onFailure { err ->
                                                    onShowMessage("Stream failed: ${err.message}")
                                                }
                                            }
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = SentinelColors.BitPerfectEmerald,
                                            contentColor = SentinelColors.OledBlack
                                        ),
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Stream Bit-Perfect",
                                            style = SentinelTheme.telemetry.badge,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
