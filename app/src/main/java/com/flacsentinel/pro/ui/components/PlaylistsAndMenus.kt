package com.flacsentinel.pro.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.flacsentinel.pro.core.model.AuditVerdict
import com.flacsentinel.pro.core.model.PlaylistUiModel
import com.flacsentinel.pro.core.model.TrackUiModel
import java.util.Locale

private val EmeraldAccent = Color(0xFF1ED760)
private val SheetSurfaceColor = Color(0xFF111824)
private val ThumbBg = Color(0xFF141B26)

fun Modifier.springPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.92f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1.0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 380f),
        label = "springPressScale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun PlaylistMosaicArt(
    coverUris: List<String>,
    size: Dp,
    cornerRadius: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    val shape: Shape = RoundedCornerShape(cornerRadius)
    val distinctCovers = remember(coverUris) { coverUris.filter { it.isNotBlank() }.distinct().take(4) }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(ThumbBg)
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape),
        contentAlignment = Alignment.Center
    ) {
        when {
            distinctCovers.isEmpty() -> {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = EmeraldAccent.copy(alpha = 0.72f),
                    modifier = Modifier.size(size * 0.44f)
                )
            }
            distinctCovers.size in 1..3 -> {
                ArtTile(uri = distinctCovers.first(), modifier = Modifier.fillMaxSize())
            }
            else -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ArtTile(uri = distinctCovers[0], modifier = Modifier.weight(1f).fillMaxHeight())
                        ArtTile(uri = distinctCovers[1], modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ArtTile(uri = distinctCovers[2], modifier = Modifier.weight(1f).fillMaxHeight())
                        ArtTile(uri = distinctCovers[3], modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtTile(uri: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val request = remember(uri) {
        ImageRequest.Builder(context)
            .data(uri)
            .size(256, 256)
            .crossfade(150)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

@Composable
fun TrackOverflowDropdownMenu(
    expanded: Boolean,
    track: TrackUiModel,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onInspectSpectrum: (() -> Unit)? = null,
    onShowAuditDetails: (() -> Unit)? = null,
    onEditTags: (() -> Unit)? = null,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141D2A)
    ) {
        DropdownMenuItem(
            text = { Text("Play Next", color = Color.White, fontWeight = FontWeight.Medium) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    contentDescription = null,
                    tint = EmeraldAccent
                )
            },
            onClick = {
                onDismiss()
                onPlayNext()
            }
        )
        DropdownMenuItem(
            text = { Text("Add to Playlist", color = Color.White, fontWeight = FontWeight.Medium) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    contentDescription = null,
                    tint = EmeraldAccent
                )
            },
            onClick = {
                onDismiss()
                onAddToPlaylist()
            }
        )
        if (onShowAuditDetails != null) {
            DropdownMenuItem(
                text = { Text("Audit Telemetry", color = Color.White) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Verified,
                        contentDescription = null,
                        tint = EmeraldAccent
                    )
                },
                onClick = {
                    onDismiss()
                    onShowAuditDetails()
                }
            )
        }
        if (onInspectSpectrum != null) {
            DropdownMenuItem(
                text = { Text("Inspect Spectrogram", color = Color.White) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f)
                    )
                },
                onClick = {
                    onDismiss()
                    onInspectSpectrum()
                }
            )
        }
        if (onEditTags != null) {
            DropdownMenuItem(
                text = { Text("Edit Tags & Cover", color = Color.White) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.85f)
                    )
                },
                onClick = {
                    onDismiss()
                    onEditTags()
                }
            )
        }
        if (onRemoveFromPlaylist != null) {
            DropdownMenuItem(
                text = { Text("Remove from Playlist", color = Color(0xFFFF6B81)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = Color(0xFFFF6B81)
                    )
                },
                onClick = {
                    onDismiss()
                    onRemoveFromPlaylist()
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistBottomSheet(
    targetTrack: TrackUiModel,
    playlists: List<PlaylistUiModel>,
    onSelectPlaylist: (PlaylistUiModel) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showCreateDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SheetSurfaceColor,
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Add to Playlist",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                    Text(
                        text = "${targetTrack.title.ifBlank { targetTrack.fileName }} • ${targetTrack.artist}",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.60f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showCreateDialog = true
                    },
                    shape = CircleShape,
                    color = EmeraldAccent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "New",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = EmeraldAccent
                        )
                    }
                }
            }

            if (playlists.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White.copy(alpha = 0.05f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LibraryMusic,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No playlists yet",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Button(
                            onClick = { showCreateDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldAccent,
                                contentColor = Color(0xFF06080C)
                            ),
                            shape = CircleShape
                        ) {
                            Text("Create First Playlist", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(playlists, key = { it.id }) { pl ->
                        Surface(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPlaylist(pl)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.06f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PlaylistMosaicArt(coverUris = pl.coverArtUris, size = 46.dp, cornerRadius = 10.dp)
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = pl.name,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${pl.trackCount} track${if (pl.trackCount == 1) "" else "s"}",
                                        fontSize = 12.sp,
                                        color = Color.White.copy(alpha = 0.58f)
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "Add",
                                    tint = EmeraldAccent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PlaylistNameDialog(
            title = "New Playlist",
            initialName = "",
            confirmLabel = "Create & Add",
            onConfirm = { newName ->
                showCreateDialog = false
                onCreateAndAdd(newName)
                onDismiss()
            },
            onDismiss = { showCreateDialog = false }
        )
    }
}

@Composable
fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String = "Save",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141D2A),
        title = {
            Text(text = title, color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Audiophile Masters", color = Color.White.copy(alpha = 0.45f)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = EmeraldAccent,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                    cursorColor = EmeraldAccent
                )
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = name.trim()
                    if (clean.isNotEmpty()) {
                        onConfirm(clean)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldAccent,
                    contentColor = Color(0xFF06080C)
                )
            ) {
                Text(confirmLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color.White.copy(alpha = 0.75f))
            }
        }
    )
}

@Composable
fun TrackAuditDetailsDialog(
    track: TrackUiModel,
    onInspectSpectrogram: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val verdict = track.verdict
    val verdictText = formatVerdictInspectorLabel(verdict)
    val verdictColor = when (verdict) {
        AuditVerdict.VERIFIED_LOSSLESS,
        AuditVerdict.UNTAGGED -> EmeraldAccent
        AuditVerdict.FAKE_HIRES_UPSAMPLE,
        AuditVerdict.LOSSY_TRANSCODE_SUSPECT -> Color(0xFFFFB454)
        AuditVerdict.MD5_MISMATCH,
        AuditVerdict.CRC_ERROR,
        AuditVerdict.BROKEN_CUE -> Color(0xFFFF6B81)
        AuditVerdict.PENDING -> Color.White.copy(alpha = 0.65f)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF141D2A),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Track Audit Telemetry",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                Text(
                    text = track.title.ifBlank { track.fileName },
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AuditMetricRow(
                    label = "Codec",
                    value = formatAuditCodecDisplay(track.codec, track.fileName, track.documentUri),
                    valueColor = Color.White
                )
                AuditMetricRow(
                    label = "Detected Nyquist Cutoff",
                    value = formatDetectedCutoffSummary(track),
                    valueColor = verdictColor
                )
                AuditMetricRow(
                    label = "Stream Format",
                    value = "${formatBitDepthSampleRate(track.bitDepth, track.sampleRate)} • ${track.channels}ch • ${track.bitrateKbps} kbps",
                    valueColor = Color.White.copy(alpha = 0.90f)
                )
                if (track.sampleRate >= 88_200) {
                    AuditMetricRow(
                        label = "Ultrasonic Floor (>24 kHz)",
                        value = formatSignedDb(track.ultrasonicNoiseFloorDb),
                        valueColor = if (track.ultrasonicNoiseFloorDb >= -105f) EmeraldAccent else Color(0xFFFFB454)
                    )
                }
                AuditMetricRow(
                    label = "Dynamic Range / LUFS",
                    value = buildString {
                        append(if (track.drScore > 0) "DR${track.drScore}" else "DR--")
                        append(String.format(Locale.US, " • %.1f LUFS", track.integratedLufs))
                    },
                    valueColor = Color.White.copy(alpha = 0.88f)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Verdict",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.60f),
                        fontWeight = FontWeight.Medium
                    )
                    Surface(
                        shape = CircleShape,
                        color = verdictColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.50f))
                    ) {
                        Text(
                            text = verdictText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = verdictColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (onInspectSpectrogram != null) {
                Button(
                    onClick = {
                        onDismiss()
                        onInspectSpectrogram()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = Color(0xFF06080C)
                    )
                ) {
                    Text("Spectrogram", fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = Color(0xFF06080C)
                    )
                ) {
                    Text("Close", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            if (onInspectSpectrogram != null) {
                TextButton(onClick = onDismiss) {
                    Text("Close", color = Color.White.copy(alpha = 0.75f))
                }
            }
        }
    )
}

@Composable
private fun AuditMetricRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.56f),
            fontWeight = FontWeight.Medium
        )
        Text(
            text = value,
            fontSize = 13.sp,
            color = valueColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}
